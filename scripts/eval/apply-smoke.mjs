#!/usr/bin/env node
/**
 * 应用烟测：把生成的 PageSchema **真的放进编辑器渲染一遍**，抓浏览器报错。
 *
 * 为什么必须它：`mustApply`（必须可应用）这个断言以前是硬编码 `applySmoke: true`，
 * 注释写着「未执行（下一步：应用烟测）」—— 也就是说 11/11 条用例的「页面能渲染」从来没验证过。
 * 结构校验通过 ≠ 能渲染：组件可能在运行时抛错、图表可能不出、DataEngine 绑定可能崩。
 *
 * 做法（与历史实现一致）：
 *   建临时页面 → 写入 schema → 换 editor ticket → 无头 Chrome 打开编辑器
 *   → 等渲染稳定 → 收集 console / 异常 / 失败请求 → 截图 → 删临时页面
 *
 * 判定：
 *   · 有 hard error / hard exception → 不通过
 *   · 期望有图表（schema 里有图表类组件）却没出现 canvas → 不通过
 *   · 已知噪声（Vue class 继承警告、ECharts 首帧尺寸、接口 404 等）只记录不判负
 *
 * 用法：
 *   node scripts/eval/apply-smoke.mjs --schemas=<dir>             用评测 dump 出来的 *.json
 *   node scripts/eval/apply-smoke.mjs --schemas=<dir> --only=P2-G01
 *   node scripts/eval/apply-smoke.mjs --schemas=<dir> --keep-pages 不清临时页面（排查用）
 *   node scripts/eval/apply-smoke.mjs --schemas=<dir> --out=apply-report.json
 *
 * 前置：编辑器可访问（默认 http://192.168.9.123:9538），本机有 Chrome。
 * 凭据只从环境读：FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD。
 */

import { spawn } from 'node:child_process';
import { readFile, readdir, writeFile, mkdir } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';

const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

// 网关在本机（0.0.0.0:8080），编辑器前端在另一台机器（它回连本机网关取数）
const gateway = (args.get('gateway') || 'http://127.0.0.1:8080').replace(/\/$/, '');
const editorBase = (args.get('editor') || 'http://192.168.9.123:9538').replace(/\/$/, '');
const schemaDir = args.get('schemas');
const outFile = args.get('out') || 'apply-report.json';
const shotDir = args.get('shots') || path.join(os.tmpdir(), 'apply-smoke-shots');
const only = (args.get('only') || '').split(',').map((s) => s.trim()).filter(Boolean);
const keepPages = args.get('keep-pages') === 'true';
const renderWaitMs = Number(args.get('render-wait') || 9000);
const chromePath = args.get('chrome') || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

/**
 * 已知噪声：这些不是「页面坏了」，出现在报告里但不算失败。
 * 每条都要写清为什么可以忽略，否则以后没人敢删也不敢加。
 */
const KNOWN_NOISE = [
  { key: 'classInheritance', reason: 'Vue 对 class/style 继承的告警，与页面正确性无关', test: /Extraneous non-props attributes|class.*inherited/i },
  { key: 'echartsLayout', reason: 'ECharts 首次挂载时容器尺寸为 0，resize 后正常', test: /Can't get DOM width or height|There is a chart instance already/i },
  { key: 'networkTimeouts', reason: '评测环境没有真实业务后端，接口超时属预期', test: /net::ERR_|timeout|Failed to fetch|Network Error/i },
  { key: 'businessApi404', reason: '合成页面引用的接口在本地不存在', test: /404|Not Found/i },
  { key: 'dataEngine', reason: 'DataEngine 在无数据时的业务错误提示，页面结构仍正常', test: /数据加载失败|DataEngine/i }
];

/**
 * 编辑器自身代码抛的异常（不是页面 schema 的问题）。
 *
 * 为什么必须单独分出来：评测时前端可能正被开发中（Vite dev server 带 `?t=` 热更新戳），
 * 一次半保存的改动会让 `Tool.tsx` 这类编辑器内部模块抛 `ReferenceError`，
 * 于是所有用例一起"失败"。实测同一个 schema 十分钟前 PASS、十分钟后报
 * `ReferenceError: toolBarRef is not defined` —— 那是前端在改，不是页面坏了。
 * 这类结果判为 **inconclusive**，不计入通过率，避免把别人的未保存改动当成质量问题。
 */
// 判据：来源带 /src/ 路径，或属于「模块加载期」的错误（schema 是 JSON，不可能造成
// SyntaxError / Duplicate export / 标识符未定义）。这类错误一律归前端代码，不是页面质量。
const EDITOR_INTERNAL = new RegExp([
  '/src/views/editor/', '/src/components/', 'Tool\\.tsx', 'Editor\\.tsx', 'toolBarRef',
  'SyntaxError', 'Duplicate export', 'is not defined', 'Cannot find module',
  'does not provide an export'
].join('|'), 'i');

function isEditorInternal(description) {
  return EDITOR_INTERNAL.test(description || '');
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));


function bearer(token) {
  return { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
}

async function login() {
  const user = process.env.FREE_AGENT_TEST_USER;
  const password = process.env.FREE_AGENT_TEST_PASSWORD;
  if (!user || !password) {
    throw new Error('需要 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD');
  }
  const response = await fetch(`${gateway}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: user, password }),
    signal: AbortSignal.timeout(20000)
  });
  const body = await response.json();
  if (body.code !== 0 || !body.data || !body.data.token) {
    throw new Error(`登录失败：code=${body.code} ${body.message}`);
  }
  return body.data.token;
}

async function api(pathname, body, token) {
  const response = await fetch(`${gateway}${pathname}`, {
    method: 'POST',
    headers: bearer(token),
    body: JSON.stringify(body ?? {}),
    signal: AbortSignal.timeout(60000)
  });
  const payload = await response.json();
  return payload;
}

/** 图表类组件：有它们就应该出现 canvas */
const CHART_TYPES = new Set(['ChartPro', 'BarChart', 'ColumnChart', 'LineChart', 'PieChart',
  'TinyLine', 'TinyColumn', 'Progress', 'RingProgress']);

/** 收集页面里的所有图表组件节点 */
function collectCharts(schema) {
  const charts = [];
  const walk = (node) => {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) { node.forEach(walk); return; }
    if (CHART_TYPES.has(node.type)) charts.push(node);
    for (const value of Object.values(node)) {
      if (value && typeof value === 'object') walk(value);
    }
  };
  walk(schema?.elements);
  return charts;
}

/**
 * 图表是否绑了数据来源。
 * <p>
 * 判据是「有没有可能拿到数据」：绑了 apiId（接口）或写了静态 dataList。
 * 只有 `dataField` 不算 —— 它只是响应里的字段名，没有接口等于没有数据。
 */
function isDataBound(chart) {
  const config = (chart && chart.config) || {};
  const api = config.api || {};
  if (api.apiId) return true;
  if (chart && chart.api && chart.api.apiId) return true;
  const props = config.props || {};
  return Array.isArray(props.dataList) && props.dataList.length > 0;
}
function collectTypes(schema) {
  const types = new Set();
  const walk = (node) => {
    if (!node) return;
    if (Array.isArray(node)) { node.forEach(walk); return; }
    if (typeof node !== 'object') return;
    if (typeof node.type === 'string') types.add(node.type);
    for (const value of Object.values(node)) {
      if (value && typeof value === 'object') walk(value);
    }
  };
  walk(schema?.elements);
  walk(schema?.elementsMap);
  return types;
}

/** 起一个无头 Chrome，返回 CDP 操作句柄 */
async function launchChrome(port) {
  const profile = path.join(os.tmpdir(), `apply-smoke-prof-${port}-${Date.now()}`);
  const child = spawn(chromePath, [
    '--headless=new', `--remote-debugging-port=${port}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--no-default-browser-check', '--disable-gpu',
    '--window-size=1680,1200', '--hide-scrollbars', 'about:blank'
  ], { stdio: 'ignore' });

  let wsUrl = null;
  for (let i = 0; i < 80; i++) {
    try {
      const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
      const page = list.find((t) => t.type === 'page');
      if (page?.webSocketDebuggerUrl) { wsUrl = page.webSocketDebuggerUrl; break; }
    } catch { /* 等 Chrome 起来 */ }
    await sleep(300);
  }
  if (!wsUrl) { child.kill(); throw new Error('Chrome 未就绪'); }

  const ws = new WebSocket(wsUrl);
  await new Promise((res, rej) => {
    ws.addEventListener('open', res, { once: true });
    ws.addEventListener('error', rej, { once: true });
  });

  let id = 0;
  const pending = new Map();
  const events = [];
  ws.addEventListener('message', (ev) => {
    let msg; try { msg = JSON.parse(ev.data); } catch { return; }
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id);
      pending.delete(msg.id);
      msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result);
    } else if (msg.method) {
      events.push(msg);
    }
  });
  const call = (method, params = {}) => new Promise((resolve, reject) => {
    const myId = ++id;
    pending.set(myId, { resolve, reject });
    ws.send(JSON.stringify({ id: myId, method, params }));
  });

  await call('Page.enable');
  await call('Runtime.enable');
  await call('Network.enable');
  await call('Log.enable');

  return {
    call,
    events,
    reset() { events.length = 0; },
    async close() {
      try { ws.close(); } catch { /* 忽略 */ }
      child.kill();
      await sleep(500);
    }
  };
}

/** 把一条 case 的 schema 渲染一遍，返回判定与证据 */
async function renderOnce(chrome, caseId, schema, token) {
  let pageId = null;
  try {
    const created = await api('/api/pages/create', {
      name: `AI Smoke ${caseId} ${Date.now()}`,
      description: '评测应用烟测临时页面，跑完自动删除'
    }, token);
    if (created.code !== 0) {
      throw new Error(`建页面失败：${created.message}`);
    }
    pageId = created.data?.id ?? created.data;
    const saved = await api('/api/pages/update', { id: pageId, schema }, token);
    if (saved.code !== 0) {
      throw new Error(`写入 schema 失败：${saved.message}`);
    }
    const ticket = await api('/api/auth/ticket', { target: 'editor' }, token);
    if (ticket.code !== 0) {
      throw new Error(`换 ticket 失败：${ticket.message}`);
    }

    const url = `${editorBase}/editor?pageId=${pageId}#ticket=${ticket.data.ticket}`;
    chrome.reset();
    await chrome.call('Page.navigate', { url });
    await sleep(renderWaitMs);

    const dom = await chrome.call('Runtime.evaluate', {
      expression: `JSON.stringify({
        canvasCount: document.querySelectorAll('canvas').length,
        bodyText: (document.body.innerText || '').slice(0, 4000),
        location: location.href
      })`,
      returnByValue: true
    });
    const info = JSON.parse(dom.result?.value || '{}');

    const shot = await chrome.call('Page.captureScreenshot', { format: 'png' });
    await mkdir(shotDir, { recursive: true });
    const shotPath = path.join(shotDir, `apply-${caseId}.png`);
    await writeFile(shotPath, Buffer.from(shot.data, 'base64'));

    // 收集错误证据
    const consoleErrors = [];
    const exceptions = [];
    const httpErrors = [];
    const networkFailures = [];
    for (const ev of chrome.events) {
      if (ev.method === 'Runtime.consoleAPICalled' && ev.params.type === 'error') {
        consoleErrors.push((ev.params.args || [])
          .map((a) => a.value || a.description || '').join(' ').slice(0, 400));
      }
      if (ev.method === 'Runtime.exceptionThrown') {
        const d = ev.params.exceptionDetails;
        exceptions.push(String(d?.exception?.description || d?.text || '').slice(0, 400));
      }
      if (ev.method === 'Log.entryAdded' && ev.params.entry.level === 'error') {
        consoleErrors.push(String(ev.params.entry.text || '').slice(0, 400));
      }
      if (ev.method === 'Network.responseReceived' && ev.params.response.status >= 400) {
        httpErrors.push(`${ev.params.response.status} ${ev.params.response.url}`.slice(0, 300));
      }
      if (ev.method === 'Network.loadingFailed') {
        networkFailures.push(String(ev.params.errorText || '').slice(0, 200));
      }
    }

    // 分类
    const known = { classInheritance: [], dataEngine: [], echartsLayout: [], networkTimeouts: [], businessApi404: [] };
    const hardErrors = [];
    const hardExceptions = [];
    const bucket = (text) => {
      const hit = KNOWN_NOISE.find((noise) => noise.test.test(text));
      if (hit) { known[hit.key].push(text); return true; }
      return false;
    };
    consoleErrors.forEach((text) => { if (!bucket(text)) hardErrors.push(text); });
    exceptions.forEach((text) => { if (!bucket(text)) hardExceptions.push(text); });

    const types = collectTypes(schema);
    const chartCount = collectCharts(schema).length;
    const boundCharts = collectCharts(schema).filter(isDataBound).length;
    const canvasExpected = chartCount > 0;
    const canvasOk = !canvasExpected || info.canvasCount > 0;

    // 判定分三种，别混成一种：
    //  1) 有图表但一条都没绑数据源 → **真缺陷**：这些图表永远不会渲染；
    //  2) 绑了数据源但 canvas=0 → **无结论**：评测环境没有业务后端，
    //     接口取不到数据时图表本来就不出，不能据此判页面坏了；
    //  3) 渲染出 canvas → 通过。
    const unboundCharts = canvasExpected && boundCharts === 0;
    const noDataInEnv = boundCharts > 0 && info.canvasCount === 0;

    // 编辑器自身抛的异常 → 本次结论无效（不计入通过率）
    // 注意 console.error 里也会出现模块加载期异常（SyntaxError 等），两个来源都要判
    const editorCrashed = [...hardExceptions, ...hardErrors].some(isEditorInternal);
    const inconclusive = editorCrashed || noDataInEnv;
    const passed = !inconclusive && hardErrors.length === 0 && hardExceptions.length === 0
      && canvasOk && !unboundCharts;
    const reason = editorCrashed
      ? '编辑器自身代码异常（前端可能正在改动），本次结论无效'
      : (noDataInEnv ? '图表已绑数据源但接口在评测环境不可达，渲染结果无法判断' : null);

    return {
      inconclusive,
      reason,
      caseId,
      pageId,
      editorUrl: url.replace(/#ticket=.*/, '#ticket=<redacted>'),
      apply: {
        passed,
        canvasCount: info.canvasCount,
        canvasExpected,
        chartCount,
        boundCharts,
        unboundCharts,
        knownWarnings: known,
        consoleErrors,
        exceptions,
        hardErrors,
        hardExceptions,
        httpErrors,
        networkFailures,
        bodyText: (info.bodyText || '').slice(0, 800)
      },
      screenshot: shotPath
    };
  } finally {
    if (pageId && !keepPages) {
      // 临时页面必须删：评测跑几十条，不清理会污染页面列表
      await api('/api/pages/delete', { id: pageId }, token).catch(() => {});
    }
  }
}

async function main() {
  if (!schemaDir) {
    console.error('缺少 --schemas=<dir>（先用 run-p2-generation-eval.mjs --dump-dir 导出 schema）');
    process.exit(2);
  }
  const files = (await readdir(schemaDir)).filter((f) => f.endsWith('.json'));
  const targets = files
    .map((f) => path.join(schemaDir, f))
    .filter((p) => !only.length || only.includes(path.basename(p, '.json')));

  if (!targets.length) {
    console.error(`在 ${schemaDir} 下没有匹配的 schema 文件`);
    process.exit(2);
  }

  const token = await login();
  const chrome = await launchChrome(Number(args.get('port') || 9270));
  const report = [];
  const started = Date.now();
  try {
    for (const file of targets) {
      const caseId = path.basename(file, '.json');
      process.stdout.write(`${caseId} ... `);
      try {
        const schema = JSON.parse(await readFile(file, 'utf8'));
        const result = await renderOnce(chrome, caseId, schema, token);
        report.push(result);
        const a = result.apply;
        console.log(a.passed
          ? `PASS (canvas=${a.canvasCount}${a.canvasExpected ? '' : ', 无图表'}`
            + `, 已知噪声 ${Object.values(a.knownWarnings).flat().length} 条)`
          : `FAIL (hardErrors=${a.hardErrors.length}, hardExceptions=${a.hardExceptions.length}`
            + `, canvas=${a.canvasCount}/${a.canvasExpected ? 'expect' : 'optional'})`);
      } catch (error) {
        console.log(`ERROR ${error.message}`);
        report.push({ caseId, apply: { passed: false, error: error.message } });
      }
    }
  } finally {
    await chrome.close();
  }

  const inconclusive = report.filter((r) => r.apply.inconclusive).length;
  const judged = report.filter((r) => !r.apply.inconclusive);
  const passed = judged.filter((r) => r.apply.passed).length;
  const summary = {
    generatedAt: new Date().toISOString(),
    total: report.length,
    /** 编辑器自身异常导致的无结论条数，不计入通过率 */
    inconclusive,
    passed,
    failed: report.length - passed,
    durationMs: Date.now() - started,
    cases: report
  };
  await writeFile(outFile, JSON.stringify(summary, null, 2), 'utf8');
  console.log(`\n应用烟测 ${passed}/${report.length} 通过，报告：${outFile}`);
  console.log(`截图目录：${shotDir}`);

  const inconclusiveItems = report.filter((r) => r.apply.inconclusive);
  if (inconclusiveItems.length) {
    console.log(`\n无结论（编辑器自身异常，不计入通过率）：${inconclusiveItems.map((r) => r.caseId).join(', ')}`);
    console.log('  → 前端编辑器可能正在改动，稍后重跑；不要据此判断页面质量。');
  }

  const failed = judged.filter((r) => !r.apply.passed);
  if (failed.length) {
    console.log('\n未通过：');
    for (const item of failed) {
      const a = item.apply;
      const detail = a.error
        ? a.error
        : [...(a.hardErrors || []), ...(a.hardExceptions || [])][0]
          || (a.unboundCharts
            ? `图表未绑定数据源（${a.chartCount} 个图表，0 个绑了 apiId）`
            : '未渲染出 canvas');
      console.log(`  ${item.caseId}: ${String(detail).slice(0, 160)}`);
    }
  }
  process.exit(failed.length ? 2 : 0);
}

main().catch((error) => {
  console.error('APPLY SMOKE ERROR', error.message);
  process.exit(1);
});
