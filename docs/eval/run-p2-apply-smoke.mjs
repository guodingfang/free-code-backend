#!/usr/bin/env node
/**
 * P2 应用烟测：
 *   生成 P2-G01 → 创建临时页面 → 写入 Schema → 签发票据 → 打开编辑器 →
 *   收集 console / ECharts / 未捕获异常 / 截图 → 删除临时页面。
 *
 * 用法：
 *   node docs/eval/run-p2-apply-smoke.mjs
 *   node docs/eval/run-p2-apply-smoke.mjs --gateway=http://192.168.9.147:8080
 *   node docs/eval/run-p2-apply-smoke.mjs --case=P2-G01 --keep-page
 */
import { spawn } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import http from 'node:http';
import path from 'node:path';
import fs from 'node:fs';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const gateway = (args.get('gateway') || 'http://192.168.9.147:8080').replace(/\/$/, '');
const aiBase = (args.get('ai') || 'http://127.0.0.1:8083').replace(/\/$/, '');
const editorBase = (args.get('editor') || 'http://192.168.9.123:9538').replace(/\/$/, '');
const caseId = args.get('case') || 'P2-G01';
const keepPage = args.has('keep-page');
const chromePath = args.get('chrome') || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const screenshotPath = path.resolve(here, args.get('screenshot') || 'p2-apply-smoke.png');
const outPath = path.resolve(here, args.get('out') || 'p2-apply-smoke-results.json');
const timeoutMs = Number(args.get('timeout') || 300000);

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function postJson(url, body, token, extraHeaders = {}) {
  const headers = { 'Content-Type': 'application/json', ...extraHeaders };
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(url, {
    method: 'POST',
    headers,
    body: JSON.stringify(body ?? {}),
    signal: AbortSignal.timeout(30000)
  });
  const text = await response.text();
  let payload;
  try { payload = text ? JSON.parse(text) : {}; } catch {
    throw new Error(`${url} 返回非 JSON：${text.slice(0, 200)}`);
  }
  if (payload.code !== 0) {
    throw new Error(`${url} 业务失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

async function login() {
  return postJson(`${gateway}/api/auth/login`, { username: 'admin', password: 'admin123' });
}

async function getPageSchema(pageId, token) {
  const response = await fetch(`${gateway}/api/pages/detail?id=${encodeURIComponent(pageId)}`, {
    headers: { Authorization: `Bearer ${token}` },
    signal: AbortSignal.timeout(30000)
  });
  const payload = await response.json();
  if (payload.code !== 0 || !payload.data) {
    throw new Error(`读取基础页面失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

async function generateSchema(sample, pageId, baseSchema) {
  const body = {
    scene: sample.scene || 'page_generate',
    message: sample.prompt,
    context: {
      pageSchema: baseSchema || {
        pageId: '', pageName: '', config: {}, events: [], apis: {}, variables: [],
        elements: [], elementsMap: {}, dicts: {}, version: 1
      },
      moduleId: sample.moduleId,
      pageId,
      locale: 'zh-CN'
    }
  };
  const response = await fetch(`${aiBase}/api/ai/chat/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'X-User-Id': '1',
      'X-Username': 'smoke'
    },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs)
  });
  if (!(response.headers.get('content-type') || '').includes('text/event-stream')) {
    throw new Error(`生成接口非 SSE：${await response.text()}`);
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let done = null;
  let error = null;
  const consume = (block) => {
    const lines = block.split('\n');
    let event = 'message';
    const data = [];
    for (const line of lines) {
      if (line.startsWith('event:')) event = line.slice(6).trim();
      else if (line.startsWith('data:')) data.push(line.slice(5).trimStart());
    }
    if (!data.length) return;
    let payload;
    try { payload = JSON.parse(data.join('\n')); } catch { return; }
    if (event === 'done') done = payload;
    else if (event === 'error') error = payload;
  };
  while (true) {
    const { value, done: streamDone } = await reader.read();
    if (value) {
      buffer += decoder.decode(value, { stream: true });
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        consume(buffer.slice(0, index));
        buffer = buffer.slice(index + 2);
      }
    }
    if (streamDone) break;
  }
  if (buffer.trim()) consume(buffer);
  if (error) throw new Error(`生成失败：${error.code} ${error.message}`);
  if (!done || !done.result || !done.result.schema) throw new Error('生成没有返回 schema');
  if (done.truncated) throw new Error('生成结果被截断');
  return { schema: done.result.schema, result: done.result, usage: done.usage };
}

function getJson(port, urlPath) {
  return new Promise((resolve, reject) => {
    http.get({ host: '127.0.0.1', port, path: urlPath }, (res) => {
      let data = '';
      res.on('data', (chunk) => (data += chunk));
      res.on('end', () => {
        try { resolve(JSON.parse(data)); } catch (e) { reject(e); }
      });
    }).on('error', reject);
  });
}

async function runBrowser(editorUrl, canvasExpected) {
  const port = 9236;
  const chrome = spawn(chromePath, [
    '--headless=new', '--disable-gpu', '--no-sandbox', '--no-first-run',
    '--no-proxy-server', '--proxy-bypass-list=*',
    '--remote-debugging-port=' + port, '--remote-allow-origins=*',
    '--user-data-dir=' + process.env.TEMP + '\\p2-apply-smoke-' + Date.now(),
    'about:blank'
  ], { stdio: 'ignore' });

  let version;
  for (let i = 0; i < 60; i++) {
    try { version = await getJson(port, '/json/version'); break; } catch { await sleep(250); }
  }
  if (!version) {
    chrome.kill();
    throw new Error('Chrome CDP 未就绪');
  }
  const targets = await getJson(port, '/json/list');
  const page = targets.find((item) => item.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  const pending = new Map();
  const events = [];
  let nextId = 1;
  ws.onmessage = (event) => {
    const msg = JSON.parse(event.data);
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id);
      pending.delete(msg.id);
      if (msg.error) reject(new Error(JSON.stringify(msg.error))); else resolve(msg.result);
    } else if (msg.method) {
      events.push(msg);
    }
  };
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = nextId++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
  const evaluate = async (expression) => {
    const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    return result.result ? result.result.value : undefined;
  };

  await send('Page.enable');
  await send('Runtime.enable');
  await send('Log.enable');
  await send('Network.enable');
  await send('Page.navigate', { url: editorUrl });
  await sleep(30000);

  const location = await evaluate('location.href');
  const bodyText = await evaluate('document.body.innerText');
  const canvasCount = await evaluate("document.querySelectorAll('canvas').length");
  const consoleMessages = [];
  const exceptions = [];
  const httpErrors = [];
  const failures = [];
  for (const event of events) {
    if (event.method === 'Runtime.consoleAPICalled') {
      const argsText = (event.params.args || [])
        .map((arg) => arg.value ?? arg.description ?? '')
        .join(' ');
      consoleMessages.push({ type: event.params.type, text: argsText });
    } else if (event.method === 'Runtime.exceptionThrown') {
      exceptions.push(event.params.exceptionDetails?.exception?.description
        || event.params.exceptionDetails?.text || 'unknown exception');
    } else if (event.method === 'Log.entryAdded') {
      const entry = event.params.entry || {};
      if (entry.level === 'error') exceptions.push(entry.text || 'log error');
    } else if (event.method === 'Network.responseReceived') {
      const status = event.params.response.status;
      if (status >= 400) httpErrors.push({ status, url: event.params.response.url });
    } else if (event.method === 'Network.loadingFailed') {
      if (!event.params.canceled) failures.push({ error: event.params.errorText, type: event.params.type });
    }
  }

  const consoleErrors = consoleMessages.filter((item) =>
    item.type === 'error'
    || /Extraneous non-props attributes|Unknown series|\[ECharts\]|Unhandled error|Cannot read properties/i.test(item.text));
  const knownClassWarning = consoleErrors.filter((item) =>
    /Extraneous non-props attributes/i.test(item.text));
  const knownDataEngine = consoleErrors.filter((item) =>
    /\[DataEngine\]/i.test(item.text));
  const knownEchartsLayout = consoleErrors.filter((item) =>
    /\[ECharts\].*DOM width or height/i.test(item.text));
  const otherData404 = httpErrors.filter((item) =>
    /\/api\/newEnergyShaanxi\//.test(item.url));
  const hardErrors = consoleErrors.filter((item) =>
    !/Extraneous non-props attributes/i.test(item.text)
    && !/\[DataEngine\]/i.test(item.text)
    && !/\[ECharts\].*DOM width or height/i.test(item.text));
  const hardExceptions = exceptions.filter((text) =>
    !/Failed to load resource.*(404|ERR_CONNECTION_TIMED_OUT)/i.test(text));
  const networkTimeouts = exceptions.filter((text) =>
    /Failed to load resource.*ERR_CONNECTION_TIMED_OUT/i.test(text));
  const componentMatch = (bodyText || '').match(/组件\s*(\d+)/);
  const componentCount = componentMatch ? Number(componentMatch[1]) : 0;
  const applied = componentCount >= 2
    && (!canvasExpected || canvasCount > 0)
    && hardErrors.length === 0
    && hardExceptions.length === 0
    && !/编辑器加载中/.test(bodyText || '');
  const screenshot = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(screenshotPath, Buffer.from(screenshot.data, 'base64'));

  chrome.kill();
  return {
    location,
    bodyText: (bodyText || '').slice(0, 2000),
    canvasCount,
    canvasExpected,
    componentCount,
    consoleErrors,
    exceptions,
    httpErrors,
    failures,
    knownWarnings: {
      classInheritance: knownClassWarning,
      dataEngine: knownDataEngine,
      echartsLayout: knownEchartsLayout,
      networkTimeouts,
      businessApi404: otherData404
    },
    hardErrors,
    hardExceptions,
    applied
  };
}

async function main() {
  const golden = JSON.parse(await readFile(path.join(here, 'p2-generation-golden-set.json'), 'utf8'));
  const sample = golden.samples.find((item) => item.id === caseId);
  if (!sample) throw new Error(`找不到用例 ${caseId}`);

  const auth = await login();
  const token = auth.token;
  const pageName = `AI Smoke ${caseId} ${Date.now()}`;
  let pageId = null;
  try {
    const page = await postJson(`${gateway}/api/pages/create`, {
      name: pageName,
      description: `apply smoke ${caseId}`
    }, token);
    pageId = page.id;

    const baseSchema = sample.scene === 'page_modify' && sample.basePageId
      ? await getPageSchema(sample.basePageId, token)
      : null;
    const generated = await generateSchema(sample, pageId, baseSchema);
    const schema = generated.schema;
    schema.pageId = String(pageId);
    schema.pageName = pageName;
    await writeFile(path.resolve(here, 'p2-apply-smoke-schema.json'), JSON.stringify(schema, null, 2), 'utf8');
    await postJson(`${gateway}/api/pages/update`, { id: pageId, schema }, token);

    const ticket = await postJson(`${gateway}/api/auth/ticket`, { target: 'editor' }, token);
    const editorUrl = `${editorBase}/editor?pageId=${pageId}#ticket=${ticket.ticket}`;
    const chartTypes = new Set(['ChartPro', 'BarChart', 'ColumnChart', 'LineChart']);
    const hasChart = Object.values(schema.elementsMap || {})
      .some((element) => chartTypes.has(element && element.type));
    const hasTabs = Object.values(schema.elementsMap || {})
      .some((element) => element && element.type === 'Tabs');
    // Tabs 里的图表可能在未激活页签，不强制首屏 canvas
    const canvasExpected = hasChart && !hasTabs;
    const browser = await runBrowser(editorUrl, canvasExpected);

    const applied = browser.applied;
    const result = {
      caseId,
      pageId,
      pageName,
      editorUrl,
      generated: {
        scene: sample.scene || 'page_generate',
        basePageId: sample.basePageId || null,
        validated: generated.result.validated,
        errors: (generated.result.validation?.errors || []).length,
        warnings: (generated.result.validation?.warnings || []).length,
        usage: generated.usage
      },
      apply: {
        passed: applied,
        canvasCount: browser.canvasCount,
        canvasExpected: browser.canvasExpected,
        componentCount: browser.componentCount,
        location: browser.location,
        consoleErrors: browser.consoleErrors,
        exceptions: browser.exceptions,
        hardErrors: browser.hardErrors,
        hardExceptions: browser.hardExceptions,
        knownWarnings: browser.knownWarnings,
        httpErrors: browser.httpErrors,
        networkFailures: browser.failures,
        bodyText: browser.bodyText
      },
      screenshot: screenshotPath
    };
    await writeFile(outPath, JSON.stringify(result, null, 2), 'utf8');
    console.log(`APPLY ${applied ? 'PASS' : 'FAIL'} case=${caseId} pageId=${pageId} components=${browser.componentCount} canvas=${browser.canvasCount}`);
    if (!applied) {
      console.log('consoleErrors=' + JSON.stringify(browser.consoleErrors).slice(0, 1000));
      console.log('exceptions=' + JSON.stringify(browser.exceptions).slice(0, 1000));
    }
    console.log('screenshot=' + screenshotPath);
    console.log('result=' + outPath);
    process.exitCode = applied ? 0 : 2;
  } finally {
    if (pageId && !keepPage) {
      try { await postJson(`${gateway}/api/pages/delete`, { id: pageId }, token); } catch (e) {
        console.warn('清理临时页面失败: ' + e.message);
      }
    }
  }
}

main().catch((error) => {
  console.error('APPLY SMOKE ERROR', error);
  process.exit(1);
});
