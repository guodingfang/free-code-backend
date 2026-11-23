#!/usr/bin/env node
/**
 * P2 生成质量黄金集 runner。
 *
 * 一条命令走完（用例只从库里取，无文件回落）：
 *   读库里的用例集 → 逐条生成校验 → 与库里的结构基线比对漂移
 * → publish 结果落库 → 把本次结构存为新基线。
 *
 * 用法：
 *   node scripts/eval/run-p2-generation-eval.mjs
 *   node scripts/eval/run-p2-generation-eval.mjs --only=P2-G01,P2-G02
 *   node scripts/eval/run-p2-generation-eval.mjs --limit=3 --out=out.json
 *   node scripts/eval/run-p2-generation-eval.mjs --drift=false --publish=false
 *   node scripts/eval/run-p2-generation-eval.mjs --apply-report=apply-report.json
 *
 * ⚠️ 基线只允许**全量运行**保存。用 `--only` 跑单条时服务端会拒绝覆盖整集基线
 *    （子集基线会让其余用例的漂移比对静默跳过）。确实要存子集基线：
 *   `--save-baseline=force`。完全跳过保存：`--save-baseline=false`。
 *
 * 默认直接调 free-ai 的 /api/ai/chat/stream（page_generate）；
 * page_modify 会先按 basePageId 从 free-page /api/pages/published 取当前 schema。
 *
 * 注意：真实调用上游模型，会消耗 token；11 条约 10–20 分钟。
 */
import { writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { computeDrift, summarizeDrift, DEFAULT_DRIFT_THRESHOLD, DEFAULT_ALLOWED_BREAKING } from './drift-lib.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(
  process.argv.slice(2).map((item) => {
    const [key, ...rest] = item.replace(/^--/, '').split('=');
    return [key, rest.length ? rest.join('=') : 'true'];
  })
);

const aiBase = (args.get('ai') || 'http://127.0.0.1:8083').replace(/\/$/, '');
const pageBase = (args.get('page-base') || 'http://127.0.0.1:8082').replace(/\/$/, '');
const agentBase = (args.get('agent') || 'http://127.0.0.1:8085').replace(/\/$/, '');
/** 仅在 target=agent 自动登录时用到（free-agent 需要真 Bearer token） */
const gatewayBase = (args.get('gateway') || 'http://192.168.9.147:8080').replace(/\/$/, '');
/**
 * 走哪条链路：
 *   legacy  free-ai /api/ai/chat/stream（scene=page_generate，单次调用，最快）
 *   plan    free-ai plan → confirm → generate（与 Agent 同源，少一次编排决策）
 *   agent   free-agent /api/agent/stream（真链路，含意图识别与工具选择）
 */
const target = args.get('target') || 'legacy';
const token = args.get('token') || '';
const userId = args.get('user') || '1';
const username = args.get('username') || 'admin';
const only = (args.get('only') || '').split(',').filter(Boolean);
const limit = Number(args.get('limit') || 0);
/**
 * --out 解析规则：带路径分隔符的按**当前工作目录**解析（`--out=out/x.json`），
 * 纯文件名才落在脚本目录（保持旧默认行为）。
 * 之前一律按脚本目录解析，导致 `--out=out/x` 变成 `<脚本目录>/out/x`。
 */
function resolveOut(value, fallbackName) {
  const raw = value || fallbackName;
  if (path.isAbsolute(raw)) {
    return raw;
  }
  return raw.includes('/') || raw.includes('\\')
    ? path.resolve(process.cwd(), raw)
    : path.resolve(here, raw);
}

const outFile = resolveOut(args.get('out'), 'p2-generation-baseline-results.json');
const dumpDir = args.get('dump-dir') ? path.resolve(args.get('dump-dir')) : null;
const timeoutMs = Number(args.get('timeout') || 300000);
/**
 * 漂移判定口径来自 `drift-lib.mjs` 的常量（策略常量在 drift-lib.mjs）。
 * 可用 `--drift-threshold=<数>` 临时覆盖。
 */
const driftThreshold = Number(args.get('drift-threshold') || DEFAULT_DRIFT_THRESHOLD);

/** 已知豁免 breaking 的用例（来源见 drift-lib.mjs 的说明） */
function allowedBreakingCases() {
  if (DEFAULT_ALLOWED_BREAKING.length) {
    console.log(`[drift] 已知豁免 breaking 的用例：${DEFAULT_ALLOWED_BREAKING.join(',')}`);
  }
  return DEFAULT_ALLOWED_BREAKING;
}

/**
 * agent 目标必须带真 Bearer token：free-agent 不接受 X-User-Id 模拟身份
 * （它按 `Authorization` 判断登录态）。没有 --token 时用环境变量凭据经网关登录换取。
 * 凭据只从环境读，不写进仓库。
 */
async function resolveAgentToken() {
  if (token) {
    return token;
  }
  const user = process.env.FREE_AGENT_TEST_USER;
  const password = process.env.FREE_AGENT_TEST_PASSWORD;
  if (!user || !password) {
    throw new Error(
      'target=agent 需要 Bearer token：传 --token=<jwt>，或设 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD 让脚本自动登录'
    );
  }
  const response = await fetch(`${gatewayBase}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: user, password }),
    signal: AbortSignal.timeout(20000)
  });
  const payload = await response.json();
  if (payload.code !== 0 || !payload.data || !payload.data.token) {
    throw new Error(`登录失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data.token;
}

function headers() {
  const result = { 'Content-Type': 'application/json', Accept: 'application/json' };
  if (token) {
    result.Authorization = `Bearer ${token}`;
  } else {
    result['X-User-Id'] = userId;
    result['X-Username'] = username;
  }
  return result;
}

function emptyPageSchema() {
  return {
    pageId: '',
    pageName: '',
    config: {},
    events: [],
    apis: {},
    variables: [],
    elements: [],
    elementsMap: {},
    dicts: {},
    version: 1
  };
}

/**
 * 一条断言的严重级别。
 *
 * `hard`（默认）失败 → 整个用例失败；
 * `soft` 失败 → 只记录，不影响通过判定。
 *
 * 为什么需要分级：模型「自由命名」的东西不该当成平台契约来卡。
 *  - `api:`  旧版按 urlContains 断言，但现在页面按 dataSourceCode 绑定，
 *            URL 在 pg_data_source.contract 里，schema 中根本没有 → 必然全灭，是误报；
 *  - `field:` 响应字段名由模型按语义自由命名，平台不强制；
 *  - `metric:` 指标码只在 Plan 里出现，页面 schema 不保证带；
 *  - `style:` 样式键同理，属建议而非契约；
 *  - `var:`  变量名（searchParams / overviewData）也是模型自取的，
 *            只要绑定一致页面就能跑，不构成契约。
 * 这些都是**有则更好、无则不失败**的信号，硬卡只会让报告全红、失去诊断价值。
 */
// applySmoke:skipped 是「还没做应用烟测」，属于待办不是失败，所以标 soft；
// 真正跑过之后的 applySmoke 仍是 hard（渲染不出来就是不行）
const SOFT_PREFIXES = ['api:', 'field:', 'metric:', 'style:', 'metrics', 'var:', 'applySmoke:skipped'];

function severityOf(name) {
  return SOFT_PREFIXES.some((prefix) => name.startsWith(prefix)) ? 'soft' : 'hard';
}

async function fetchPublishedSchema(basePageId) {
  const response = await fetch(
    `${pageBase}/api/pages/published?id=${encodeURIComponent(basePageId)}&env=prod`,
    { headers: headers(), signal: AbortSignal.timeout(30000) }
  );
  const text = await response.text();
  let payload;
  try {
    payload = JSON.parse(text);
  } catch {
    throw new Error(`published 返回非 JSON（HTTP ${response.status}）`);
  }
  if (payload.code !== 0 || !payload.data) {
    throw new Error(`读取页面失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

/**
 * 读取一条 SSE 响应，抽出 done / error 事件。
 * 三个 target（legacy / plan / agent）共用。
 */
async function readSse(response, started, mode) {
  const contentType = response.headers.get('content-type') || '';
  if (!contentType.includes('text/event-stream')) {
    const text = await response.text();
    let payload = {};
    try { payload = JSON.parse(text); } catch { /* 非 JSON（网关错误页 / 空 body） */ }
    // 带上 HTTP 状态与 content-type：额度用尽 / 网关超时 / 空 body 的现象长得很像，
    // 只报 "-1: " 完全无法定位（实测踩过一次：当日 AI 额度用完，11 条全报 sse 失败）。
    const detail = payload.message
      || (text ? text.slice(0, 300) : `空响应（HTTP ${response.status}，content-type=${contentType || '无'}）`);
    return {
      done: null,
      error: { code: payload.code ?? -1, message: detail, httpStatus: response.status },
      totalMs: Date.now() - started,
      mode
    };
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let done = null;
  let error = null;

  const consume = (block) => {
    const lines = block.split('\n');
    let event = 'message';
    const dataLines = [];
    for (const line of lines) {
      if (line.startsWith('event:')) {
        event = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }
    if (!dataLines.length) {
      return;
    }
    let payload;
    try { payload = JSON.parse(dataLines.join('\n')); } catch { return; }
    // agent 走 run.completed，其余走 done；两者都当终态处理
    if (event === 'done' || event === 'run.completed') {
      done = payload;
    } else if (event === 'error' || event === 'run.failed') {
      error = payload;
    }
  };

  while (true) {
    const { value, done: streamDone } = await reader.read();
    if (value) {
      // sse-starlette（free-agent）用 CRLF 行尾，free-ai 用 LF；
      // 统一成 LF 再按空行分块，否则 agent 流一条事件都解析不出来
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, index);
        buffer = buffer.slice(index + 2);
        consume(block);
      }
    }
    if (streamDone) {
      break;
    }
  }
  if (buffer.trim()) {
    consume(buffer);
  }
  return { done, error, totalMs: Date.now() - started, mode };
}

/**
 * 把 free-agent 的 run.completed 结果映射成与 free-ai done 一致的形状。
 * <p>
 * Agent 的产出在 `result.agent.artifacts.{schema,validation}`，
 * 评测这边统一按 `result.{schema,validation}` 读，所以这里做一次投影，
 * 断言代码不用关心走的是哪条链路。
 */
function normalizeAgentRun(done) {
  const data = done && done.data ? done.data : done;
  const agent = (data && data.result && data.result.agent) || {};
  const artifacts = agent.artifacts || {};
  const validation = artifacts.validation || {};
  const errors = validation.errors || [];
  // free-agent 的 artifacts.validation 只有 errors/warnings，没有 validated 字段，
  // 这里按「零错误」推导，口径与 free-ai 的 validated 保持一致
  const validated = validation.validated === true || (validation.validated == null && errors.length === 0);
  return {
    ...data,
    result: {
      parseOk: Boolean(artifacts.schema),
      schema: artifacts.schema || null,
      validation,
      kind: agent.kind,
      summary: agent.summary || null
    },
    validated,
    truncated: false
  };
}

async function generateLegacy(sample) {
  let pageSchema = emptyPageSchema();
  let pageId = sample.basePageId || '';
  if (sample.scene === 'page_modify') {
    if (!sample.basePageId) {
      throw new Error('page_modify 缺少 basePageId');
    }
    pageSchema = await fetchPublishedSchema(sample.basePageId);
  }
  const body = {
    scene: sample.scene || 'page_generate',
    message: sample.prompt,
    context: {
      pageSchema,
      moduleId: sample.moduleId,
      pageId: pageId || undefined,
      locale: 'zh-CN'
    }
  };
  const started = Date.now();
  const response = await fetch(`${aiBase}/api/ai/chat/stream`, {
    method: 'POST',
    headers: { ...headers(), Accept: 'text/event-stream' },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs)
  });
  return readSse(response, started, 'legacy');
}

/**
 * plan → confirm → generate，与 Agent 同源但不经过 Agent 编排。
 * 比 agent 快（少一次 ReAct 决策调用），用来在不启动 free-agent 时测生成质量。
 */
async function generatePlan(sample) {
  const planResponse = await fetch(`${aiBase}/api/ai/page/plan`, {
    method: 'POST',
    headers: { ...headers() },
    body: JSON.stringify({
      message: sample.prompt,
      context: { moduleId: sample.moduleId, locale: 'zh-CN' }
    }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  const planPayload = await planResponse.json();
  if (planPayload.code !== 0 || !planPayload.data || !planPayload.data.planId) {
    return {
      done: null,
      error: { code: planPayload.code ?? -1, message: `plan 失败：${planPayload.message || ''}` },
      totalMs: 0,
      mode: 'plan'
    };
  }
  const planId = planPayload.data.planId;
  const confirmResponse = await fetch(`${aiBase}/api/ai/page/plan/confirm`, {
    method: 'POST',
    headers: { ...headers() },
    body: JSON.stringify({ planId, plan: planPayload.data.plan }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  const confirmPayload = await confirmResponse.json();
  if (confirmPayload.code !== 0) {
    return {
      done: null,
      error: { code: confirmPayload.code ?? -1, message: `plan/confirm 失败：${confirmPayload.message || ''}` },
      totalMs: 0,
      mode: 'plan'
    };
  }

  const started = Date.now();
  const response = await fetch(`${aiBase}/api/ai/page/generate`, {
    method: 'POST',
    headers: { ...headers(), Accept: 'text/event-stream' },
    body: JSON.stringify({ planId, locale: 'zh-CN' }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  return readSse(response, started, 'plan');
}

/**
 * 走 Agent 真链路（goal → plan/confirm/generate），覆盖编排行为。
 * <p>
 * 直连 free-agent（不经网关）时要自己模拟网关的注入行为：
 * `Authorization` 用于过「必须登录」这一关，`X-User-Id` 才是 free-agent 认可的身份来源
 * （它只信任网关注入的头，`Authorization` 只是开发期兜底且默认关闭）。
 */
async function generateAgent(sample) {
  const agentToken = await resolveAgentToken();
  const started = Date.now();
  const response = await fetch(`${agentBase}/api/agent/stream`, {
    method: 'POST',
    headers: {
      ...headers(),
      Authorization: `Bearer ${agentToken}`,
      'X-User-Id': userId,
      'X-Username': username,
      Accept: 'text/event-stream'
    },
    body: JSON.stringify({
      goal: sample.prompt,
      pageId: sample.basePageId || undefined,
      mode: sample.scene === 'page_modify' ? 'modify' : 'create'
    }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  const raw = await readSse(response, started, 'agent');
  if (raw.done && !raw.error) {
    raw.done = normalizeAgentRun(raw.done);
  }
  return raw;
}

async function generate(sample) {
  if (target === 'plan') {
    return generatePlan(sample);
  }
  if (target === 'agent') {
    return generateAgent(sample);
  }
  return generateLegacy(sample);
}

function collectStrings(node, output) {
  if (node == null) {
    return;
  }
  if (typeof node === 'string') {
    output.push(node);
    return;
  }
  if (Array.isArray(node)) {
    for (const item of node) {
      collectStrings(item, output);
    }
    return;
  }
  if (typeof node === 'object') {
    for (const value of Object.values(node)) {
      collectStrings(value, output);
    }
  }
}

function schemaIndex(schema) {
  const elements = Object.values(schema.elementsMap || {}).filter((item) => item && typeof item === 'object');
  const types = new Set(elements.map((item) => item.type).filter(Boolean));
  const typeById = new Map(elements.map((item) => [item.id, item.type]));
  const apis = Object.values(schema.apis || {}).filter((item) => item && typeof item === 'object');
  const urls = apis.map((api) => api.url || '').filter(Boolean);
  const dataSources = new Set();
  const dicts = new Set();
  const variables = new Set();
  const fields = [];
  const seriesTypes = [];
  let chartGrids = 0;
  let dataCards = 0;
  let tableColumns = 0;
  /**
   * 有选项来源的筛选下拉个数。
   *
   * 「有来源」= `config.api.apiId`（绑数据源）或 `config.api.dictType`（绑平台字典）非空。
   * 刻意不指定用哪一种：同一个筛选维度往往既有对应接口、也有平台字典
   * （实测「交易类型」既可绑 `schedule_select_tree` 接口，也可绑 `trade_cycle` 字典），
   * 硬指定其中一种会把合法实现判成失败。真正该保证的是「点开不是空的」。
   */
  let selectWithOptions = 0;

  for (const api of apis) {
    if (api.dataSourceCode) {
      dataSources.add(api.dataSourceCode);
    }
    if (api.code) {
      dataSources.add(api.code);
    }
  }
  const schemaDicts = schema.dicts;
  if (Array.isArray(schemaDicts)) {
    for (const item of schemaDicts) {
      if (item && item.dictType) {
        dicts.add(item.dictType);
      }
    }
  } else if (schemaDicts && typeof schemaDicts === 'object') {
    for (const key of Object.keys(schemaDicts)) {
      dicts.add(key);
    }
  }
  const schemaVariables = schema.variables;
  if (Array.isArray(schemaVariables)) {
    for (const item of schemaVariables) {
      if (item && (item.name || item.code)) {
        variables.add(item.name || item.code);
      }
    }
  } else if (schemaVariables && typeof schemaVariables === 'object') {
    for (const key of Object.keys(schemaVariables)) {
      variables.add(key);
    }
  }

  for (const element of elements) {
    const config = element.config || {};
    const props = config.props || {};
    if (element.type === 'DataCard') {
      dataCards++;
    }
    if (element.type === 'Select') {
      // apiId 或 dictType 任一非空即算有来源；空字符串 / null 都不算
      const api = config.api || {};
      const hasApi = typeof api.apiId === 'string' && api.apiId.trim() !== '';
      const hasDict = typeof api.dictType === 'string' && api.dictType.trim() !== '';
      if (hasApi || hasDict) {
        selectWithOptions++;
      }
    }
    if (element.type === 'TablePro' && Array.isArray(props.columns)) {
      tableColumns = Math.max(tableColumns, props.columns.length);
    }
    if (config.api && config.api.dataSourceCode) {
      dataSources.add(config.api.dataSourceCode);
    }
    if (config.api && config.api.dictType) {
      dicts.add(config.api.dictType);
    }
    const chartProps = ['ChartPro', 'BarChart', 'ColumnChart', 'LineChart'].includes(element.type)
      ? props : null;
    if (chartProps) {
      const grids = Array.isArray(chartProps.grids) ? chartProps.grids : [];
      if (element.type === 'ChartPro') {
        chartGrids += grids.length;
      }
      for (const grid of grids) {
        for (const series of grid.series || []) {
          if (series && series.type) {
            seriesTypes.push(series.type);
          }
        }
      }
      for (const series of chartProps.series || []) {
        if (series && series.type) {
          seriesTypes.push(series.type);
        }
      }
    }
    collectStrings(config, fields);
  }
  collectStrings(schema.apis, fields);
  collectStrings(schema.variables, fields);

  return {
    elements, types, typeById, apis, urls, dataSources, dicts, variables, fields,
    seriesTypes, chartGrids, dataCards, tableColumns, selectWithOptions
  };
}

function hasField(fields, name) {
  return fields.some((value) => typeof value === 'string' && value.includes(name));
}

function evaluate(sample, run, applyReport) {
  const checks = [];
  const add = (name, ok, detail) => checks.push({ name, ok, detail, severity: severityOf(name) });
  if (run.error) {
    add('sse', false, `${run.error.code}: ${run.error.message}`);
    return { passed: false, checks };
  }
  if (!run.done) {
    add('sse', false, '没有收到 done 事件');
    return { passed: false, checks };
  }
  const done = run.done;
  const result = done.result || {};
  const schema = result.schema;
  const validation = result.validation || {};
  const expect = sample.expect || {};
  add('parseOk', result.parseOk === true, `parseOk=${result.parseOk}`);
  if (!schema || typeof schema !== 'object') {
    add('schema', false, 'result.schema 为空');
    return { passed: false, checks };
  }
  add('validated', result.validated === true, `validated=${result.validated}`);
  add('errors', (validation.errors || []).length <= (expect.maxErrors ?? 0),
    `errors=${(validation.errors || []).length}, max=${expect.maxErrors ?? 0}`);
  add('warnings', (validation.warnings || []).length <= (expect.maxWarnings ?? 99),
    `warnings=${(validation.warnings || []).length}, max=${expect.maxWarnings ?? 99}`);
  add('truncated', done.truncated === false, `truncated=${done.truncated}`);

  const index = schemaIndex(schema);
  for (const type of expect.requiredTypes || []) {
    add(`type:${type}`, index.types.has(type), index.types.has(type) ? '存在' : '缺失');
  }
  for (const group of expect.requiredAnyTypes || []) {
    add(`anyType:${group.join('|')}`, group.some((type) => index.types.has(type)),
      group.filter((type) => index.types.has(type)).join(','));
  }
  for (const type of expect.forbiddenTypes || []) {
    add(`forbidden:${type}`, !index.types.has(type), index.types.has(type) ? '出现了' : '未出现');
  }
  if (expect.minDataCards != null) {
    add('minDataCards', index.dataCards >= expect.minDataCards, `${index.dataCards} >= ${expect.minDataCards}`);
  }
  if (expect.maxDataCards != null) {
    add('maxDataCards', index.dataCards <= expect.maxDataCards, `${index.dataCards} <= ${expect.maxDataCards}`);
  }
  if (expect.minTableColumns != null) {
    add('minTableColumns', index.tableColumns >= expect.minTableColumns, `${index.tableColumns} >= ${expect.minTableColumns}`);
  }
  if (expect.minSelectOptions != null) {
    // 「筛选下拉必须有选项来源」：只数 Select 里有 apiId / dictType 的，不指定用哪种来源
    add('minSelectOptions', index.selectWithOptions >= expect.minSelectOptions,
      `${index.selectWithOptions} 个带选项来源 >= ${expect.minSelectOptions}`);
  }
  if (expect.maxTableColumns != null) {
    add('maxTableColumns', index.tableColumns <= expect.maxTableColumns, `${index.tableColumns} <= ${expect.maxTableColumns}`);
  }
  for (const api of expect.requiredApis || []) {
    if (api.urlContains) {
      add(`api:${api.urlContains}`, index.urls.some((url) => url.includes(api.urlContains)), api.urlContains);
    }
  }
  for (const code of expect.requiredDataSources || []) {
    add(`ds:${code}`, index.dataSources.has(code), code);
  }
  for (const dict of expect.requiredDicts || []) {
    add(`dict:${dict}`, index.dicts.has(dict), dict);
  }
  for (const variable of expect.requiredVariables || []) {
    add(`var:${variable}`, index.variables.has(variable), variable);
  }
  for (const field of expect.requiredFields || []) {
    add(`field:${field}`, hasField(index.fields, field), field);
  }
  for (const type of expect.requiredSeriesTypes || []) {
    add(`series:${type}`, index.seriesTypes.includes(type), index.seriesTypes.join(','));
  }
  for (const type of expect.forbiddenSeriesTypes || []) {
    add(`forbiddenSeries:${type}`, !index.seriesTypes.includes(type), index.seriesTypes.join(','));
  }
  if (expect.maxChartGrids != null) {
    add('maxChartGrids', index.chartGrids <= expect.maxChartGrids, `${index.chartGrids} <= ${expect.maxChartGrids}`);
  }
  for (const rule of expect.childRules || []) {
    const parents = index.elements.filter((element) => element.type === rule.parentType);
    let matched = false;
    if (rule.forbidden) {
      matched = parents.every((parent) =>
        index.elements.filter((element) => element.parentId === parent.id)
          .every((child) => child.type !== rule.childType));
    } else {
      matched = parents.some((parent) =>
        index.elements.some((element) => element.parentId === parent.id && element.type === rule.childType));
    }
    add(`child:${rule.parentType}>${rule.childType}${rule.forbidden ? '!=forbidden' : ''}`, matched,
      `${parents.length} 个父级`);
  }
  if (expect.forbidInventedApis) {
    const invented = index.urls.filter((url) => !url.startsWith('/api/newEnergyShaanxi/'));
    add('forbidInventedApis', invented.length === 0, invented.join(','));
  }
  if (expect.requiredStyleKeys) {
    const styles = index.elements.map((element) => (element.config && element.config.style) || {});
    for (const key of expect.requiredStyleKeys) {
      add(`style:${key}`, styles.some((style) => style[key] != null && style[key] !== ''),
        styles.map((style) => style[key]).filter(Boolean).slice(0, 2).join(','));
    }
  }
  if (expect.requiredMetrics) {
    if (run.mode === 'direct') {
      add('metrics', true, 'direct 模式未验证 Plan metricCodes（跳过）');
    } else {
      const metricsText = JSON.stringify(done);
      add('metrics', expect.requiredMetrics.every((code) => metricsText.includes(code)),
        expect.requiredMetrics.join(','));
    }
  }
  if (expect.mustApply) {
    // 「必须可应用」只有真渲染过才算数。结果来自 apply-smoke.mjs（无头浏览器渲染一遍）。
    // ⚠️ 没有报告时**不能默认通过** —— 那等于把这条断言变成永远成立的空话，
    // 之前 applySmoke 恒为 true 就是这么来的。这里判失败但标 soft：
    // 不用两阶段也能跑主评测，但报告里能清楚看到「应用烟测没做」。
    const applied = applyReport && applyReport[sample.id];
    if (applied && applied.inconclusive) {
      // 编辑器自身抛异常 → 无结论，判 soft（不把前端未保存的改动算成页面质量问题）
      add('applySmoke:skipped', false, `无结论：${applied.reason || '编辑器自身异常'}`);
    } else if (applied) {
      add('applySmoke', applied.passed === true,
        applied.passed
          ? `渲染通过（canvas=${applied.canvasCount}）`
          : `渲染失败：${applied.reason || (applied.hardErrors || [])[0] || '见 apply 报告'}`);
    } else {
      add('applySmoke:skipped', false,
        '未执行应用烟测：先跑 apply-smoke.mjs --schemas=<dir>，再用 --apply-report=<file> 带上结果');
    }
  }
  return {
    passed: checks.every((check) => check.ok || check.severity === 'soft'),
    checks
  };
}

/**
 * 载入评测用例集。
 *
 * **只从库里读**（`GET /api/ai/eval/cases/active` → Mongo `ai_eval_case_sets`）。
 *
 * 为什么不做文件回落：回落会让「到底在用哪一版用例」变得不可确定 ——
 * 库里有新题、文件是旧的，跑到一半回落文件，结论就对不上前端看到的题。
 * 数据只有一份真源，出错就报错，不要去猜。
 *
 * 要改题：改 `p2-generation-golden-set.json` 后执行
 * `node scripts/eval/import-cases.mjs --bump` 导入库（该文件只是导入源的种子）。
 */
/**
 * 读取应用烟测报告（`apply-smoke.mjs --out=` 产出的那个）。
 *
 * 为什么用文件而不是直接内联：烟测必须在**独立的 Chrome 会话**里跑，
 * 与生成/校验流程耦合在一起会让主评测变脆（浏览器崩了整轮评测就废）。
 * 两阶段的好处：主评测照常跑，烟测单独跑、单独重跑。
 *
 * 没传 `--apply-report` 时返回 null —— 此时 mustApply 断言判「未执行」并标 soft，
 * 不会让整轮失败，但报告里看得出来这条没验证。
 */
async function loadApplyReport() {
  const file = args.get('apply-report');
  if (!file) {
    return null;
  }
  try {
    const raw = JSON.parse(await readFile(path.resolve(process.cwd(), file), 'utf8'));
    const map = {};
    for (const item of raw.cases || []) {
      if (item && item.caseId) {
        map[item.caseId] = item.apply || {};
      }
    }
    console.log(`应用烟测报告：${Object.keys(map).length} 条（来自 ${file}）`);
    return map;
  } catch (error) {
    console.warn(`应用烟测报告读取失败，按未执行处理: ${error.message}`);
    return null;
  }
}

async function loadGoldenSet() {
  const token = await loginForPublish();
  if (!token) {
    console.error('无法读取用例集：没有可用 token。'
      + '请设置 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD，或传 --token=<jwt>');
    process.exit(2);
  }
  let set;
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/cases/active`, {
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(15000)
    });
    const body = await response.json();
    if (body.code !== 0) {
      console.error(`读取用例集失败：code=${body.code} ${body.message}`);
      process.exit(2);
    }
    set = body.data;
  } catch (error) {
    console.error(`读取用例集失败（接口不可达）：${error.message}`);
    process.exit(2);
  }
  if (!set || !Array.isArray(set.samples) || !set.samples.length) {
    console.error('库里没有生效的用例集。'
      + '请先执行：node scripts/eval/import-cases.mjs --bump');
    process.exit(2);
  }
  console.log(`用例集：${set.version}（${set.samples.length} 条，来自数据库）`);
  return {
    version: set.version,
    purpose: set.purpose,
    environment: set.environment,
    judging: set.judging,
    knownGaps: set.knownGaps,
    samples: set.samples
  };
}

async function main() {
  const data = await loadGoldenSet();
  const applyReport = await loadApplyReport();
  let samples = data.samples || [];
  if (only.length) {
    samples = samples.filter((sample) => only.includes(sample.id));
  }
  if (limit > 0) {
    samples = samples.slice(0, limit);
  }
  const results = [];
  for (const sample of samples) {
    process.stdout.write(`${sample.id} ${sample.name} ... `);
    let run;
    let evaluation;
    try {
      run = await generate(sample);
      evaluation = evaluate(sample, run, applyReport);
    } catch (error) {
      run = { error: { code: -1, message: error.message }, mode: 'direct' };
      evaluation = { passed: false, checks: [{ name: 'runner', ok: false, detail: error.message }] };
    }
    const failed = evaluation.checks.filter((check) => !check.ok);
    const hardFailed = failed.filter((check) => check.severity !== 'soft');
    const softFailed = failed.filter((check) => check.severity === 'soft');
    // 软失败不影响通过判定，但必须显示出来，否则「PASS」会掩盖真实偏差
    const softNote = softFailed.length ? ` ｜ 软偏差 ${softFailed.length} 项` : '';
    console.log(evaluation.passed
      ? `PASS${softNote}`
      : `FAIL (${hardFailed.map((item) => item.name).join(', ')})${softNote}`);
    let schemaPath = null;
    if (dumpDir && run.done && run.done.result && run.done.result.schema) {
      await mkdir(dumpDir, { recursive: true });
      schemaPath = path.join(dumpDir, sample.id + '.json');
      await writeFile(schemaPath, JSON.stringify(run.done.result.schema, null, 2), 'utf8');
    }
    results.push({
      id: sample.id,
      name: sample.name,
      scene: sample.scene,
      prompt: sample.prompt,
      passed: evaluation.passed,
      failed: failed.map((item) => item.name),
      checks: evaluation.checks,
      usage: run.done ? run.done.usage : null,
      latencyMs: run.totalMs,
      // 两个字段含义不同，都要记：
      //   parseRepairRounds = 模型输出的 JSON 解析失败后重试了几次
      //   repairRounds      = 结构校验失败后自动修复跑了几轮（这才对应「多轮修复」能力）
      // 早期只记了前者，导致报告里永远是 0，看起来像「修复从没跑过」。
      parseRepairRounds: run.done && run.done.result ? (run.done.result.parseRepairRounds ?? 0) : 0,
      repairRounds: run.done && run.done.result ? (run.done.result.repairRounds ?? 0) : 0,
      validation: run.done && run.done.result ? (run.done.result.validation || null) : null,
      finishReason: run.done ? run.done.finishReason : null,
      truncated: run.done ? run.done.truncated : null,
      content: evaluation.passed ? undefined : (run.done && run.done.result ? run.done.result.content : null),
      schemaPath,
      error: run.error || null,
      // schema 一律保留：漂移比对与基线快照都要用它。
      // 写盘时由 stripSchemas() 剔掉，避免产物 JSON 膨胀到几十 MB。
      schema: run.done && run.done.result ? (run.done.result.schema || null) : null
    });
  }
  const summary = {
    version: data.version,
    generatedAt: new Date().toISOString(),
    total: results.length,
    passed: results.filter((item) => item.passed).length,
    failed: results.filter((item) => !item.passed).length,
    results
  };
  // 写盘时剥掉 schema：产物是给人看/给 CI 存档的，几十 MB 的 schema 不适合进 JSON。
  // 需要单条 schema 时用 --dump-dir 落盘，或从库里取基线。
  const onDisk = {
    ...summary,
    results: summary.results.map(({ schema, ...rest }) => rest)
  };
  await writeFile(outFile, JSON.stringify(onDisk, null, 2), 'utf8');
  console.log(`\n通过 ${summary.passed}/${summary.total}，结果：${outFile}`);

  await publishRun(summary, data.version);
  process.exit(summary.failed ? 2 : 0);
}

/**
 * 把结果 POST 到 free-ai 落 Mongo（`ai_eval_runs`），让前端看板能读到。
 *
 * 为什么默认要发：磁盘目录是**进程工作目录相对路径**解析的，
 * `java -jar` 从仓库根启动时会指到仓库外（实测 `free/scripts/eval/live` 不存在），
 * 于是「跑过一次评测却在前端看不到」。落库才是可靠路径，磁盘只作历史保底。
 */
async function publishRun(summary, version) {
  if (args.get('publish') === 'false') {
    console.log('[publish] 已按 --publish=false 跳过入库');
    return;
  }
  const publishToken = await loginForPublish();
  if (!publishToken) {
    console.warn('[publish] 没有可用 token，跳过入库（设 FREE_AGENT_TEST_USER/PASSWORD 或传 --token）');
    return;
  }
  // runId 用「日期-时分秒」，与历史磁盘产物的目录命名保持一致，便于两端对得上
  const stamp = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  const runId = `${stamp.getFullYear()}-${pad(stamp.getMonth() + 1)}-${pad(stamp.getDate())}`
    + `-${pad(stamp.getHours())}${pad(stamp.getMinutes())}${pad(stamp.getSeconds())}`;

  const currentSchemas = collectSchemas(summary);
  const drift = await compareWithBaseline(summary, currentSchemas, publishToken, version);

  const payload = {
    runId,
    generatedAt: summary.generatedAt,
    // schema 段是看板的主要数据源：passed/total 与逐用例明细都从这里读
    schema: {
      version,
      generatedAt: summary.generatedAt,
      total: summary.total,
      passed: summary.passed,
      failed: summary.failed,
      cases: summary.results.map((item) => ({
        id: item.id,
        name: item.name,
        passed: item.passed,
        failed: item.failed,
        latencyMs: item.latencyMs,
        repairRounds: item.repairRounds,
        usage: item.usage,
        // 校验明细必须一起入库：否则事后只能看到「这条没过」，
        // 查不出「哪个属性、哪个码」——改提示词或修契约就只能靠猜。
        validation: item.validation,
        // 只存失败断言的名字，快速看出「因为哪几条没过」
        failedChecks: (item.checks || [])
          .filter((check) => !check.ok)
          .map((check) => check.name)
      }))
    }
  };
  if (drift) {
    payload.drift = drift.summary;
    // cases 段放逐用例漂移明细，看板点开单条用例时读它
    payload.cases = drift.cases;
  }
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/drift/publish`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${publishToken}` },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(30000)
    });
    const body = await response.json();
    if (body.code === 0) {
      console.log(`[publish] 已入库 runId=${runId}（前端看板优先读库，不依赖磁盘挂载）`);
    } else {
      console.warn(`[publish] 入库失败: code=${body.code} ${body.message}`);
    }
  } catch (error) {
    console.warn(`[publish] 入库调用失败（看板将只读磁盘目录）: ${error.message}`);
  }

  // 先把本次存成新基线，下次就有对照。
  // 顺序很重要：必须在比对**之后**保存，否则会拿自己比自己（漂移恒为 0）。
  if (args.get('save-baseline') !== 'false' && Object.keys(currentSchemas).length) {
    await saveBaseline(runId, version, summary.generatedAt, currentSchemas,
      summary.total, publishToken);
  }
}

/**
 * 收集本次生成的完整 PageSchema。
 *
 * 不按「断言是否通过」过滤：漂移衡量的是**结构变化**，
 * 一条用例断言失败（比如少了个图表系列）它仍然有可比较的结构，
 * 把这类排除掉会让漂移只盯着"本来就通过"的用例，漏掉真正变形的那些。
 * 只排除拿不到 schema 的（模型输出非法 JSON / 流中断）。
 */
function collectSchemas(summary) {
  const schemas = {};
  for (const item of summary.results) {
    if (!item.schema) {
      continue;
    }
    schemas[item.id] = item.schema;
  }
  return schemas;
}

/**
 * 与库里的基线做逐用例漂移比对。
 *
 * 基线来源是 `ai_eval_baselines`（上一次 run 的结构快照），不再是磁盘目录 ——
 * 磁盘路径相对进程工作目录解析，`java -jar` 从仓库根启动会指到仓库外，
 * 导致「跑完评测却在看板看不到漂移」。
 *
 * @returns {summary, cases} 或 null（没有基线 / 关闭了比对）
 */
async function compareWithBaseline(summary, currentSchemas, publishToken, version) {
  if (args.get('drift') === 'false') {
    console.log('[drift] 已按 --drift=false 跳过漂移比对');
    return null;
  }
  if (!Object.keys(currentSchemas).length) {
    console.log('[drift] 本次没有成功用例，跳过漂移比对');
    return null;
  }
  const baseline = await fetchBaseline(publishToken);
  if (!baseline || !baseline.schemas) {
    console.log('[drift] 库里还没有基线，本次跳过比对（已把本次存为新基线）');
    return null;
  }
  const allowedBreaking = allowedBreakingCases();
  const results = [];
  for (const item of summary.results) {
    const current = currentSchemas[item.id];
    const before = baseline.schemas[item.id];
    if (!current || !before) {
      continue;
    }
    try {
      const report = computeDrift(before, current, driftThreshold);
      results.push({ caseId: item.id, report, passed: item.passed });
    } catch (error) {
      console.warn(`[drift] ${item.id} 比对失败: ${error.message}`);
    }
  }
  if (!results.length) {
    console.log('[drift] 基线与本次没有交集用例（可能用例集换了版本），跳过');
    return null;
  }
  const driftSummary = summarizeDrift(
    results, baseline.runId, driftThreshold, allowedBreaking, version
  );
  console.log(`[drift] 基线=${baseline.runId} 比对 ${results.length} 条：`
    + `stable=${driftSummary.stable}/${driftSummary.total} `
    + `breaking=${driftSummary.breaking}（已知豁免 ${driftSummary.knownBreaking}）`
    + ` 告警用例=${driftSummary.warningCases}`);
  if (baseline.caseSetVersion && version && baseline.caseSetVersion !== version) {
    console.warn(`[drift] 注意：基线用例集版本 ${baseline.caseSetVersion} ≠ 本次 ${version}，可比性有限`);
  }
  const cases = {};
  for (const item of results) {
    cases[item.caseId] = {
      caseId: item.caseId,
      driftScore: item.report.driftScore,
      stable: item.report.stable,
      breaking: item.report.breaking,
      warnings: item.report.warnings,
      info: item.report.info
    };
  }
  return { summary: driftSummary, cases };
}

async function fetchBaseline(publishToken) {
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/baseline/latest`, {
      headers: { Authorization: `Bearer ${publishToken}` },
      signal: AbortSignal.timeout(20000)
    });
    const body = await response.json();
    return body.code === 0 ? body.data : null;
  } catch (error) {
    console.warn(`[drift] 读取基线失败: ${error.message}`);
    return null;
  }
}

/**
 * 保存本次结构为新基线。
 *
 * 传 expectedCaseCount（本次运行的**用例数**，不是成功数）让服务端判断是不是全集：
 * 用 `--only=P2-G09` 只跑一条就覆盖整集基线，会让其余 10 条在下次全量跑时找不到对照，
 * 漂移比对**静默跳过** —— 这种坏数据不报错，只让结论失去意义。服务端会拒绝，
 * 真需要存子集基线时加 `--save-baseline=force`。
 */
async function saveBaseline(runId, version, generatedAt, schemas, expectedCaseCount, publishToken) {
  const allowPartial = args.get('save-baseline') === 'force';
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/baseline/save`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${publishToken}` },
      body: JSON.stringify({
        runId,
        caseSetVersion: version,
        generatedAt,
        expectedCaseCount,
        allowPartial,
        schemas
      }),
      signal: AbortSignal.timeout(30000)
    });
    const body = await response.json();
    if (body.code === 0) {
      console.log(`[baseline] 已保存本次结构为基线 runId=${runId}`
        + `（${Object.keys(schemas).length} 条结构 / ${expectedCaseCount} 条用例）`);
    } else {
      // 子集运行被拒是**预期行为**，不是故障：明确告诉人怎么处理，别让人以为评测挂了
      console.warn(`[baseline] 未保存为基线: ${body.message}`);
      if (String(body.message || '').includes('不能覆盖整集基线')) {
        console.warn('[baseline] 本次是子集运行，基线保持上一次的整体版本'
          + '（这是对的：子集基线会让其余用例的漂移比对失效）');
      }
    }
  } catch (error) {
    console.warn(`[baseline] 保存调用失败: ${error.message}`);
  }
}

/** 入库用的 token：--token 优先，其次用测试账号经网关登录换取 */
async function loginForPublish() {
  if (args.get('token')) {
    return args.get('token');
  }
  const user = process.env.FREE_AGENT_TEST_USER;
  const password = process.env.FREE_AGENT_TEST_PASSWORD;
  if (!user || !password) {
    return null;
  }
  try {
    const response = await fetch(`${gatewayBase}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: user, password }),
      signal: AbortSignal.timeout(20000)
    });
    const body = await response.json();
    return body.code === 0 && body.data ? body.data.token : null;
  } catch {
    return null;
  }
}
main().catch((error) => {
  console.error(error);
  process.exit(1);
});
