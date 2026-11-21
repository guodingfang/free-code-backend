#!/usr/bin/env node
/**
 * ⚠️ 已失效，请勿使用（保留仅为存档，待确认后删除）。
 *
 * 失效原因（两层）：
 *   1. 依赖缺失：本脚本 spawn 的 run-p2-apply-smoke.mjs / drift.mjs / ci-gate.mjs
 *      已随 scripts/eval 清理一并删除，跑到应用烟测那步就会中断；
 *   2. 链路过时：它走 /api/ai/chat/stream + scene=page_generate，
 *      而 Agent 实际走 page_generate_from_plan，用它跑出的结论对不上真实链路。
 *
 * 替代方案：scripts/eval/run-p2-generation-eval.mjs
 *   —— 取库里的用例 → 生成 → 与库里的基线比对漂移 → publish 结果与基线，一条命令走完。
 *
 * P2 live 全量门禁（历史说明）：
 *   生成 11 条 Schema → 11 条应用烟测 → 汇总 → 跑 CI gate。
 *
 * 用法：
 *   node scripts/eval/live-gate.mjs                      # 输出到 scripts/eval/live/<日期-时分秒>，自动以上一次为基线
 *   node scripts/eval/live-gate.mjs --cases=P2-G01,P2-G05
 *   node scripts/eval/live-gate.mjs --dry-run
 *   node scripts/eval/live-gate.mjs --drift=false        # 不跑漂移（只看结构 + 应用烟测 + gate）
 *   node scripts/eval/live-gate.mjs --publish=false      # 不把结果 POST 到 free-ai（默认会传）
 *
 * 产物落在 scripts/eval/live/<runId>/ 下，并默认 POST 到 free-ai 的
 * /api/ai/eval/drift/publish 落 Mongo ai_eval_runs —— 看板优先读库，
 * 所以部署机不挂 scripts/eval/live 也能看到数据。
 *
 * 需要本机/runner 已有 free-page(8082)、free-ai(8083)、free-knowledge(8084)、编辑器(9538)。
 */
import { spawn } from 'node:child_process';
import { mkdir, readdir, readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const liveRoot = path.join(here, 'live');

/** 默认 runId：<yyyy-MM-dd>-<HHmmss>，同一天多次运行也能按名字排序 */
function defaultRunId(now = new Date()) {
  const pad = (value) => String(value).padStart(2, '0');
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
    + `-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
}

const outDir = args.get('out-dir')
  ? path.resolve(args.get('out-dir'))
  : path.join(liveRoot, defaultRunId());
const gateway = args.get('gateway') || 'http://192.168.9.147:8080';
const ai = args.get('ai') || 'http://127.0.0.1:8083';
const editor = args.get('editor') || 'http://192.168.9.123:9538';
const dryRun = args.get('dry-run') === 'true';
const apply = args.get('apply') !== 'false';
const gate = args.get('gate') !== 'false';
const timeout = args.get('timeout') || '300000';
// 基线：显式 --baseline-dir 优先；否则在 main 里取 liveRoot 下最近一次跑过的 schemas。
const explicitBaselineDir = args.get('baseline-dir')
  ? path.resolve(args.get('baseline-dir'))
  : null;
const driftEnabled = args.get('drift') !== 'false';
// 跑完把产物 POST 到 free-ai 落 Mongo（看板不依赖挂载）；CI 里可 --publish=false 关掉
const publish = args.get('publish') !== 'false';
const driftFailOn = args.get('drift-fail-on') || 'none';
const alert = args.get('alert') === 'true';
const driftPolicyPath = args.get('drift-policy')
  ? path.resolve(args.get('drift-policy'))
  : path.join(here, 'p2-drift-policy.json');
let driftPolicy = { threshold: 0.35, allowBreakingCases: [], maxWarningCases: 9 };
try {
  driftPolicy = { ...driftPolicy, ...JSON.parse(await readFile(driftPolicyPath, 'utf8')) };
} catch {
  // 没有策略文件时用默认值
}

/** 在 liveRoot 下找最近一次带 schemas/*.json 的 run（排除本次 outDir）；找不到返回 null */
async function findLatestBaseline() {
  let names = [];
  try {
    names = (await readdir(liveRoot, { withFileTypes: true }))
      .filter((entry) => entry.isDirectory())
      .map((entry) => entry.name)
      .sort();
  } catch {
    return null;
  }
  const self = path.resolve(path.join(outDir, 'schemas'));
  for (let i = names.length - 1; i >= 0; i -= 1) {
    const dir = path.join(liveRoot, names[i], 'schemas');
    if (path.resolve(dir) === self) {
      continue;
    }
    try {
      const files = await readdir(dir);
      if (files.some((file) => file.endsWith('.json'))) {
        return dir;
      }
    } catch {
      // 没有 schemas 目录，继续往前找
    }
  }
  return null;
}

const golden = JSON.parse(await readFile(path.join(here, 'p2-generation-golden-set.json'), 'utf8'));
const allCases = (golden.samples || []).map((item) => item.id);
const cases = (args.get('cases') || allCases.join(','))
  .split(',').map((item) => item.trim()).filter(Boolean);

function command(script, extra) {
  return [process.execPath, [path.join(here, script), ...extra]];
}

function run(label, script, extra) {
  const [file, argv] = command(script, extra);
  console.log(`\n[${label}] node ${path.basename(script)} ${argv.slice(1).join(' ')}`);
  if (dryRun) return Promise.resolve(0);
  return new Promise((resolve) => {
    const child = spawn(file, argv, { stdio: 'inherit' });
    child.on('exit', (code) => resolve(code ?? 1));
    child.on('error', () => resolve(1));
  });
}

async function health(url, label) {
  if (dryRun) {
    console.log(`[health] ${label} ${url} (dry-run skip)`);
    return;
  }
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(4000) });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    console.log(`[health] ${label} OK`);
  } catch (error) {
    throw new Error(`${label} 不可达 ${url}: ${error.message}`);
  }
}

async function buildApplySummary() {
  const summaryCases = [];
  let classWarnings = 0;
  let echartsWarnings = 0;
  let dataEngineErrors = 0;
  for (const id of cases) {
    const file = path.join(outDir, 'apply-' + id.toLowerCase() + '.json');
    try {
      const result = JSON.parse(await readFile(file, 'utf8'));
      const apply = result.apply || {};
      const known = apply.knownWarnings || {};
      classWarnings += (known.classInheritance || []).length;
      echartsWarnings += (known.echartsLayout || []).length;
      dataEngineErrors += (known.dataEngine || []).length;
      summaryCases.push({
        caseId: result.caseId,
        pageId: result.pageId,
        scene: result.generated?.scene,
        validated: result.generated?.validated,
        errors: result.generated?.errors,
        components: apply.componentCount,
        canvas: apply.canvasCount,
        canvasExpected: apply.canvasExpected,
        passed: apply.passed,
        classWarnings: (known.classInheritance || []).length,
        echartsWarnings: (known.echartsLayout || []).length,
        dataEngineErrors: (known.dataEngine || []).length
      });
    } catch {
      summaryCases.push({ caseId: id, passed: false, missing: true });
    }
  }
  const summary = {
    generatedAt: new Date().toISOString(),
    total: summaryCases.length,
    passed: summaryCases.filter((item) => item.passed).length,
    frontendFixes: { classWarnings, echartsWarnings, dataEngineErrors },
    cases: summaryCases
  };
  const file = path.join(outDir, 'apply-summary.json');
  await writeFile(file, JSON.stringify(summary, null, 2), 'utf8');
  return file;
}

async function main() {
  await mkdir(outDir, { recursive: true });
  const baselineDir = driftEnabled ? (explicitBaselineDir || await findLatestBaseline()) : null;
  console.log('P2 live gate');
  console.log('out=' + outDir);
  console.log('baseline=' + (baselineDir || '(none)'));
  console.log('cases=' + cases.join(','));

  await health(`${ai}/health`, 'free-ai');
  await health('http://127.0.0.1:8082/health', 'free-page');
  await health('http://127.0.0.1:8084/health', 'free-knowledge');
  await health(editor, 'editor');

  const schemaResults = path.join(outDir, 'schema-results.json');
  const schemaExit = await run('schema', 'run-p2-generation-eval.mjs',
    ['--only=' + cases.join(','), '--timeout=' + timeout,
      '--out=' + schemaResults, '--dump-dir=' + path.join(outDir, 'schemas')]);
  // runner 退出码 2 = 有用例失败，但结果文件仍完整；交给 gate 判定
  if (schemaExit !== 0 && schemaExit !== 2) {
    console.error('Schema runner 执行失败，终止');
    process.exit(schemaExit);
  }
  if (schemaExit === 2) {
    console.warn('Schema runner 有用例失败，继续跑应用烟测并由 gate 判定');
  }

  let applySummary = path.join(here, 'p2-apply-smoke-summary.json');
  if (apply) {
    for (const id of cases) {
      await run('apply-' + id, 'run-p2-apply-smoke.mjs', [
        '--case=' + id,
        '--out=' + path.join(outDir, 'apply-' + id.toLowerCase() + '.json'),
        '--screenshot=' + path.join(outDir, 'apply-' + id.toLowerCase() + '.png')
      ]);
    }
    applySummary = await buildApplySummary();
  }

  let driftBreaking = 0;
  let knownBreaking = 0;
  if (baselineDir) {
    const driftDir = path.join(outDir, 'drift');
    await mkdir(driftDir, { recursive: true });
    const driftCases = [];
    const allow = new Set(driftPolicy.allowBreakingCases || []);
    for (const id of cases) {
      const baseline = path.join(baselineDir, id + '.json');
      const current = path.join(outDir, 'schemas', id + '.json');
      const report = path.join(driftDir, id + '.json');
      try {
        await readFile(baseline);
        await readFile(current);
      } catch {
        driftCases.push({ caseId: id, missing: true, stable: false });
        continue;
      }
      const exit = await run('drift-' + id, 'drift.mjs', [
        '--baseline=' + baseline,
        '--current=' + current,
        '--out=' + report,
        '--fail-on=' + driftFailOn,
        '--threshold=' + driftPolicy.threshold
      ]);
      try {
        const data = JSON.parse(await readFile(report, 'utf8'));
        const breaking = (data.breaking || []).length;
        const allowed = driftFailOn === 'none' && allow.has(id);
        if (allowed) {
          knownBreaking += breaking;
        } else {
          driftBreaking += breaking;
        }
        driftCases.push({
          caseId: id,
          driftScore: data.driftScore,
          breaking,
          effectiveBreaking: allowed ? 0 : breaking,
          allowedBreaking: allowed,
          warnings: (data.warnings || []).length,
          stable: data.stable,
          passed: exit === 0
        });
      } catch {
        driftCases.push({ caseId: id, missing: true, stable: false });
      }
    }
    const driftSummary = {
      generatedAt: new Date().toISOString(),
      baselineDir,
      threshold: driftPolicy.threshold,
      total: driftCases.length,
      stable: driftCases.filter((item) => item.stable).length,
      breaking: driftBreaking,
      knownBreaking,
      warningCases: driftCases.filter((item) => (item.warnings || 0) > 0).length,
      cases: driftCases
    };
    await writeFile(path.join(outDir, 'drift-summary.json'), JSON.stringify(driftSummary, null, 2), 'utf8');
    console.log(`\n[drift] stable=${driftSummary.stable}/${driftSummary.total} breaking=${driftSummary.breaking} knownBreaking=${driftSummary.knownBreaking} warningCases=${driftSummary.warningCases}`);
  } else if (driftEnabled) {
    console.log('\n[drift] 跳过：live 下没有更早的 schemas 可作为基线（首次运行属正常），'
      + '下次运行会自动以本次为基线');
  }

  let gateExit = 0;
  if (gate) {
    gateExit = await run('gate', 'ci-gate.mjs', [
      '--results=' + schemaResults,
      '--apply=' + applySummary,
      '--out=' + path.join(outDir, 'gate-report.json')
    ]);
    console.log('\nGATE_EXIT=' + gateExit);
    if (alert) {
      try {
        const runId = path.basename(outDir);
        const response = await fetch(`${ai}/api/ai/eval/alert/run`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'X-User-Id': '1', 'X-Username': 'live-gate' },
          body: JSON.stringify({ runId }),
          signal: AbortSignal.timeout(8000)
        });
        const payload = await response.json();
        console.log('[alert] ' + JSON.stringify(payload.data || payload));
      } catch (error) {
        console.warn('[alert] 发送失败: ' + error.message);
      }
    }
  }

  // 先 publish 再 exit：失败也要让看板看得见（gate 挂了同样入库）
  await publishRun();
  const driftExit = driftFailOn !== 'none' && driftBreaking > 0 ? 1 : 0;
  printHint();
  process.exit(gateExit || driftExit);
}

/** 把本次产物 POST 到 free-ai 落 Mongo，看板就不依赖部署机挂载 live 目录 */
async function publishRun() {
  if (!publish) {
    console.log('\n[publish] 已按 --publish=false 跳过');
    return;
  }
  const readJson = async (file) => {
    try {
      return JSON.parse(await readFile(file, 'utf8'));
    } catch {
      return null;
    }
  };
  const schema = await readJson(path.join(outDir, 'schema-results.json'));
  const apply = await readJson(path.join(outDir, 'apply-summary.json'));
  const gateReport = await readJson(path.join(outDir, 'gate-report.json'));
  const drift = await readJson(path.join(outDir, 'drift-summary.json'));

  const cases = {};
  try {
    for (const file of await readdir(path.join(outDir, 'drift'))) {
      if (!file.endsWith('.json')) {
        continue;
      }
      const data = await readJson(path.join(outDir, 'drift', file));
      if (data) {
        cases[path.basename(file, '.json')] = data;
      }
    }
  } catch {
    // 没跑漂移（--drift=false 或首次运行）就没有用例明细
  }

  if (!schema && !apply && !gateReport && !drift) {
    console.warn('\n[publish] 没有可发布的结果，跳过');
    return;
  }
  const body = {
    runId: path.basename(outDir),
    generatedAt: (drift && drift.generatedAt) || new Date().toISOString(),
    schema,
    apply,
    gate: gateReport,
    drift,
    cases
  };
  try {
    const response = await fetch(`${ai}/api/ai/eval/drift/publish`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-User-Id': '1', 'X-Username': 'live-gate' },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(15000)
    });
    const payload = await response.json();
    if (payload && payload.code === 0) {
      console.log('\n[publish] 已入库: runId=' + body.runId + '（/admin/ai-quality 不再依赖挂载）');
    } else {
      console.warn('\n[publish] 入库失败: ' + JSON.stringify(payload && payload.message ? payload.message : payload));
    }
  } catch (error) {
    console.warn('\n[publish] 调用失败（看板将只读磁盘目录）: ' + error.message);
  }
}

function printHint() {
  console.log('\n结果目录: ' + outDir);
  console.log('看板读取: 已 publish 到 Mongo ai_eval_runs，不依赖挂载；'
    + '磁盘目录 ' + liveRoot + ' 只作历史保底（未配 AI_EVAL_LIVE_ROOT 时也能显示）');
}

main().catch((error) => {
  console.error('LIVE GATE ERROR', error.message);
  process.exit(1);
});
