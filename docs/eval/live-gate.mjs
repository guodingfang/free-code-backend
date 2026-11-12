#!/usr/bin/env node
/**
 * P2 live 全量门禁：
 *   生成 11 条 Schema → 11 条应用烟测 → 汇总 → 跑 CI gate。
 *
 * 用法：
 *   node docs/eval/live-gate.mjs
 *   node docs/eval/live-gate.mjs --cases=P2-G01,P2-G05
 *   node docs/eval/live-gate.mjs --dry-run
 *
 * 需要本机/runner 已有 free-page(8082)、free-ai(8083)、free-knowledge(8084)、编辑器(9538)。
 */
import { spawn } from 'node:child_process';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import os from 'node:os';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const outDir = args.get('out-dir')
  ? path.resolve(args.get('out-dir'))
  : path.join(os.tmpdir(), 'p2-live-eval-' + Date.now());
const gateway = args.get('gateway') || 'http://192.168.9.147:8080';
const ai = args.get('ai') || 'http://127.0.0.1:8083';
const editor = args.get('editor') || 'http://192.168.9.123:9538';
const dryRun = args.get('dry-run') === 'true';
const apply = args.get('apply') !== 'false';
const gate = args.get('gate') !== 'false';
const timeout = args.get('timeout') || '300000';
const baselineDir = args.get('baseline-dir')
  ? path.resolve(args.get('baseline-dir'))
  : null;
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
  console.log('P2 live gate');
  console.log('out=' + outDir);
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
  }

  if (gate) {
    const gateExit = await run('gate', 'ci-gate.mjs', [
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
    const driftExit = driftFailOn !== 'none' && driftBreaking > 0 ? 1 : 0;
    process.exit(gateExit || driftExit);
  }
}

main().catch((error) => {
  console.error('LIVE GATE ERROR', error.message);
  process.exit(1);
});
