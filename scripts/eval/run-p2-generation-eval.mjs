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
import os from 'node:os';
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
 * 重复轮次：≥1。多轮是**唯一能区分"改进"与"运气"的办法**——
 * 实测同一份代码 3 轮跑出 4/11、9/11、7/11，单次数字直接拿来判断改进会得出相反结论。
 * 可被 `--claim` 领到的任务参数覆盖。
 */
let repeatTimes = Math.max(1, Math.min(Number(args.get('repeat') || 1), 10));

/**
 * 评测器版本：**改动"什么算通过"时必须 +1**。
 *
 * 为什么需要它：判据（L2）和能力规则（L3）已经版本化了，但"怎么算分"这件事
 * 在脚本里——比如把 passed 从"业务断言全过"改成"结构合法"。口径一变，
 * 新旧 run 的比率画在同一条线上就会看起来像质量突变。
 * 有了版本号，回看历史能知道"那次用的是哪套算法"。
 *
 * v1 = passed 绑死单一业务域；
 * v2 = 拆成 schemaValid（结构）与 usable（可用：结构+数据来源+真渲染）；
 * v3 = 补 apply/gate 段落库、能力规则 L3、四版本号落库。
 */
const EVALUATOR_VERSION = 'eval-3.0.0';

/**
 * 本次评测的 runId（`日期-时分秒`，与历史磁盘产物的目录命名一致）。
 *
 * **必须在脚本启动时就定下来**，不能等到 publish 时再算：它会作为
 * `X-Eval-Run-Id` 请求头随每一次生成请求发出，服务端据此把埋点标成
 * `source=eval`。算晚了，前面那几十次生成已经被当成真实用户流量记进线上指标了。
 *
 * 同一个值也会写进 `ai_eval_runs.runId`，于是"这批观测属于哪一次评测"可以对上。
 */
const evalRunId = (() => {
  const stamp = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  return `${stamp.getFullYear()}-${pad(stamp.getMonth() + 1)}-${pad(stamp.getDate())}`
    + `-${pad(stamp.getHours())}${pad(stamp.getMinutes())}${pad(stamp.getSeconds())}`;
})();
console.log(`[eval] runId=${evalRunId}（生成请求将带 X-Eval-Run-Id，埋点标 source=eval）`);

/**
 * 漂移判定口径的**唯一来源是判据（库）**。
 *
 * 阈值与豁免名单原来写死在 `drift-lib.mjs` 里，问题不是"改起来麻烦"，
 * 而是没人知道有这份名单、历史结论也无法复现（三个月前用的哪套口径？）。
 * 现在优先级：命令行 > 判据（库）> 代码兜底。
 *
 * 算法本身（怎么算这个比例）仍留在 `drift-lib.mjs`：它需要单测与 review，
 * 不属于"改一次不该发版"的东西。
 */
let runtimePolicy = null;

/**
 * 能力规则版本（L3）。和能力规则本身一样进库，随结果落库用于复现。
 * 读不到给 null 而不是报错：能力规则是新增能力，老环境没有它也该能跑评测。
 */
let capabilityRuleVersion = null;

/** 读取生效的能力规则版本；失败只告警，不阻断评测 */
async function loadCapabilityRuleVersion(token) {
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/capability-rules/active`, {
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(15000)
    });
    const payload = await response.json();
    if (payload.code === 0 && payload.data) {
      capabilityRuleVersion = payload.data.version || null;
      console.log(`能力规则：${capabilityRuleVersion}（来源 ${payload.data.source}）`
        + `｜能力 ${payload.data.capabilities ?? 0} 个`);
    }
  } catch (error) {
    console.warn(`[capability] 读取能力规则失败（不影响结构结论）：${error.message}`);
  }
}

function resolveDriftThreshold() {
  const fromArg = args.get('drift-threshold');
  if (fromArg != null) {
    return Number(fromArg);
  }
  const fromPolicy = runtimePolicy ? runtimePolicy.driftThreshold : null;
  if (fromPolicy != null && Number.isFinite(Number(fromPolicy))) {
    return Number(fromPolicy);
  }
  return DEFAULT_DRIFT_THRESHOLD;
}

function resolveAllowedBreaking() {
  const fromArg = args.get('allowed-breaking');
  if (fromArg != null) {
    // 传空字符串表示"这次不豁免任何用例"，与"没传"必须区分开
    return fromArg === '' ? [] : fromArg.split(',').map((s) => s.trim()).filter(Boolean);
  }
  const fromPolicy = runtimePolicy ? runtimePolicy.allowedBreaking : null;
  if (Array.isArray(fromPolicy)) {
    return fromPolicy;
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
  // 评测流量标记：服务端据此把 ai_gen_metrics.source 记成 eval，
  // 线上指标聚合默认排除。**不能**改塞进 context —— 那会被序列化进 prompt，
  // 改变生成行为，评测就不再测线上那条链路了。
  result['X-Eval-Run-Id'] = evalRunId;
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
/**
 * 判据从**库里**读，不在代码里写死。
 *
 * 为什么：判据会变（今天「有数据来源」算可用，明天可能要求「必须能渲染」；
 * 现在豁免某条用例，修好后要取消豁免）。写死在代码里意味着改判据要改代码 + 提交 + 部署，
 * 而且历史结论无法复现 —— 没人记得三个月前用的是哪套判据。
 * 进库后：改判据只改数据，每次评测还能记下用的是哪一版。
 *
 * 读不到就**直接退出**，不用默认值兜底：判据是评测的前提，猜一个出来
 * 只会让报告看起来正常、实际口径不明 —— 那比跑不起来更糟。
 */
async function loadPolicy(token) {
  let payload;
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/policy/active`, {
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(15000)
    });
    payload = await response.json();
  } catch (error) {
    console.error(`读取质量判据失败（接口不可达）：${error.message}`);
    process.exit(2);
  }
  if (payload.code !== 0 || !payload.data) {
    console.error(`读取质量判据失败：code=${payload.code} ${payload.message}`);
    process.exit(2);
  }
  const policy = payload.data;
  if (!Array.isArray(policy.usableChecks) || !policy.usableChecks.length) {
    console.error('质量判据里 usableChecks 为空：任何结果都会被判为可用，拒绝继续。'
      + '请先调用 POST /api/ai/eval/policy/save 写一份判据。');
    process.exit(2);
  }
  console.log(`质量判据：${policy.version}（来源 ${policy.source}）`
    + `｜可用项 ${policy.usableChecks.length} 个`
    + `｜漂移阈值 ${policy.driftThreshold ?? '未设（用兜底）'}`
    + `｜漂移豁免 ${(policy.allowedBreaking || []).join(',') || '无'}`
    + (policy.allowedUnusableCases && policy.allowedUnusableCases.length
      ? `｜可用豁免 ${policy.allowedUnusableCases.join(',')}` : ''));
  return {
    version: policy.version,
    source: policy.source,
    usableChecks: new Set(policy.usableChecks),
    schemaChecks: new Set(policy.schemaChecks && policy.schemaChecks.length
      ? policy.schemaChecks : policy.usableChecks),
    dataComponentTypes: new Set(policy.dataComponentTypes || []),
    minUsableRate: policy.minUsableRate == null ? null : Number(policy.minUsableRate),
    allowedUnusableCases: new Set(policy.allowedUnusableCases || []),
    // 漂移口径也在判据里：阈值 + 豁免名单，改它们不该发版
    driftThreshold: policy.driftThreshold == null ? null : Number(policy.driftThreshold),
    allowedBreaking: Array.isArray(policy.allowedBreaking) ? policy.allowedBreaking : null,
    defaultMaxWarnings: policy.defaultMaxWarnings == null
      ? null : Number(policy.defaultMaxWarnings)
  };
}

function severityOf(name, policy) {
  return policy.usableChecks.has(name) ? 'hard' : 'soft';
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

function schemaIndex(schema, policy) {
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
  /** 需要数据的组件总数，以及其中「绑了来源」的个数（可用性判据：不能全是空壳） */
  let dataComponents = 0;
  let boundDataComponents = 0;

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
    if (policy.dataComponentTypes.has(element.type)) {
      dataComponents++;
      const api = config.api || {};
      const hasApi = typeof api.apiId === 'string' && api.apiId.trim() !== '';
      const hasDict = typeof api.dictType === 'string' && api.dictType.trim() !== '';
      const hasStatic = Array.isArray(props.dataList) && props.dataList.length > 0;
      // 变量插值也算有来源（静态页可以写 {{ vars.xxx }}）
      const hasVar = JSON.stringify(element).includes('{{ vars.');
      if (hasApi || hasDict || hasStatic || hasVar) {
        boundDataComponents++;
      }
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
    seriesTypes, chartGrids, dataCards, tableColumns, selectWithOptions,
    dataComponents, boundDataComponents
  };
}

// 需要数据来源的组件类型由判据（库）提供：改动它不该改代码。

function hasField(fields, name) {
  return fields.some((value) => typeof value === 'string' && value.includes(name));
}

/**
 * 告警上限：用例自定义 > 判据默认 > 代码兜底。
 *
 * 原来每条用例各写一个 12 这类魔数，改口径要改 11 处；现在统一由判据给默认值，
 * 用例只在确实需要例外时覆盖。
 */
function defaultMaxWarnings(expect, policy) {
  if (expect.maxWarnings != null) {
    return expect.maxWarnings;
  }
  if (policy && policy.defaultMaxWarnings != null) {
    return policy.defaultMaxWarnings;
  }
  return 99;
}

function evaluate(sample, run, applyReport, policy) {
  const checks = [];
  const add = (name, ok, detail) =>
    checks.push({ name, ok, detail, severity: severityOf(name, policy) });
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
  add('warnings', (validation.warnings || []).length <= defaultMaxWarnings(expect, policy),
    `warnings=${(validation.warnings || []).length}, max=${defaultMaxWarnings(expect, policy)}`);
  add('truncated', done.truncated === false, `truncated=${done.truncated}`);

  const index = schemaIndex(schema, policy);
  // 可用性判据：页面有数据组件时，至少要有一个真的拿到了数据来源，否则用户打开是空壳
  add('hasDataSource',
    index.dataComponents === 0 || index.boundDataComponents > 0,
    index.dataComponents === 0
      ? '无数据组件（静态页）'
      : `${index.boundDataComponents}/${index.dataComponents} 个数据组件有数据来源`);
  // 部分组件没绑来源：不算不可用（页面还能看），但要能看出退化趋势，所以单列一个观察项
  if (index.dataComponents > 0) {
    add('dataBinding', index.boundDataComponents === index.dataComponents,
      `${index.boundDataComponents}/${index.dataComponents} 个数据组件有来源`);
  }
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

/**
 * 任务队列模式（`--claim`）：从页面发起的任务里领一条来跑，跑完上报。
 *
 * 为什么要有这个模式：页面上点「跑评测」只是排进 `ai_eval_run_tasks`，
 * 真正执行必须落在有浏览器、能访问编辑器的机器上（浏览器烟测的硬依赖）。
 * 于是 runner 在那边轮询，领到就跑 —— 应用侧只依赖 Mongo，不需要起进程。
 *
 * 只领到任务才跑；没有任务就正常退出（退出码 0），方便放进 while 循环或计划任务。
 */
async function claimTask(token, runnerId) {
  // 不传 --mode 时**不发 mode**（而不是默认 struct）：
  // 发 struct 会让 runner 永远领不到 ab 任务 —— A/B 恰好也不需要浏览器，
  // 和 struct 是同一台机器能干的活。后端把"未声明能力"解释为「只接不需要浏览器的任务」。
  // 要跑 full（浏览器烟测）必须显式传 --mode=full。
  const requestedMode = args.get('mode');
  const body = { runnerId };
  if (requestedMode) {
    body.mode = requestedMode;
  }
  const response = await fetch(`${gatewayBase}/api/ai/eval/runs/claim`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(15000)
  });
  const payload = await response.json();
  if (payload.code !== 0) {
    throw new Error(`领取任务失败：code=${payload.code} ${payload.message}`);
  }
  return payload.data && payload.data.task ? payload.data.task : null;
}

/** 上报进度或终态；失败只告警，不能让一次上报失败把整轮结果丢掉 */
/**
 * 当前有效的登录 token。
 *
 * 为什么需要模块级缓存：JWT 15 分钟就过期，而一次全量 / A/B 要跑 20+ 分钟。
 * 只在启动时登录一次的话，后半程所有调用（进度上报、变体状态切换、ab-result）
 * 都会 `1002 token 无效或已过期`，而且**没有任何一处会自己恢复**。
 * 所以统一走这里：拿不到就用环境凭据重登，成功后缓存。
 */
let cachedToken = null;

/** 取当前 token；cachedToken 为空时用 claimToken 兜底（首次已登录过） */
async function authToken(fallback) {
  if (cachedToken) {
    return cachedToken;
  }
  if (fallback) {
    cachedToken = fallback;
    return cachedToken;
  }
  cachedToken = await loginForPublish();
  return cachedToken;
}

/** 强制重新登录（token 被拒时调用） */
async function refreshAuthToken() {
  cachedToken = await loginForPublish();
  return cachedToken;
}

/**
 * 上报进度或终态。
 *
 * 返回 `{ ok, task }`：**调用方必须看 `ok`**。
 * 早期只 warn 不返回，于是日志里打印「已上报终态」而实际上请求失败了，
 * 任务状态仍是 running → 租约过期后被下一个 runner 领走 → 同样的 11 条白跑一遍。
 * 「打印了」不等于「成功了」。
 *
 * <b>token 过期必须自动重登并重试</b>：实测 16:58 启动的任务跑到 17:13 token 就失效，
 * 之后所有上报全 `1002` —— 表现是**进度条卡住不动**、**租约无法续期**
 * （会被别的 runner 接管重跑）、**终态上报失败**（任务永远停 running）。
 */
async function reportTask(token, taskId, runnerId, body, retried = false) {
  const effective = await authToken(token);
  if (!effective) {
    console.warn('[task] 没有可用 token，跳过上报');
    return { ok: false, task: null };
  }
  try {
    const response = await fetch(`${gatewayBase}/api/ai/eval/runs/${taskId}/report`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${effective}` },
      body: JSON.stringify({ ...body, runnerId }),
      signal: AbortSignal.timeout(15000)
    });
    const payload = await response.json();
    if ((payload.code === 1002 || payload.code === 1003) && !retried) {
      // token 过期 / 权限快照失效：重新登录一次再试。只重试一次，避免凭据真错时死循环。
      console.warn('[task] 上报被拒（token 失效），重新登录后重试');
      const fresh = await refreshAuthToken();
      if (fresh) {
        return reportTask(fresh, taskId, runnerId, body, true);
      }
      return { ok: false, task: null };
    }
    if (payload.code !== 0) {
      console.warn(`[task] 上报失败：code=${payload.code} ${payload.message}`);
      return { ok: false, task: null };
    }
    return { ok: true, task: payload.data };
  } catch (error) {
    console.warn(`[task] 上报异常：${error.message}`);
    return { ok: false, task: null };
  }
}

/**
 * 变体 A/B：同题跑两臂，自动裁决。
 *
 * ```
 * 阶段 1  变体置 testing（不注入）→ 跑一遍 → 基线指标
 * 阶段 2  变体置 adopted（注入）  → 跑一遍 → 候选指标
 * 阶段 3  强制恢复 testing → 调 ab-result 自动裁决 → adopted / rejected
 * ```
 *
 * <b>为什么必须把「恢复 testing」放在 finally</b>：
 * `adopted` 状态会**立即注入所有生产生成**。脚本中途崩了、或者 ab-result 调用失败，
 * 变体就会停在 adopted —— 一条没验证过的要求从此一直生效，而且没人知道。
 * 这是本流程唯一的不可逆风险点，所以恢复动作无条件执行。
 *
 * <b>指标口径</b>：累计 `errors` / `warningCount`，与 `ab-variant.mjs` 的 `runArm` 一致。
 * 但生成走 runner 自己的 `generate()`（带 `X-Eval-Run-Id`），
 * 所以 A/B 的生成**不会混进线上真实用户指标** —— 老脚本没带这个头，这点比它好。
 */
async function runAbTask(task, token, runnerId, data) {
  const variantId = task.variantId;
  if (!variantId) {
    console.error('[ab] 任务缺少 variantId，无法执行');
    await reportTask(token, task.taskId, runnerId, {
      status: 'failed', stage: 'done', error: '任务缺少 variantId'
    });
    process.exit(1);
  }
  const wanted = only.length ? only : null;
  let samples = data.samples || [];
  if (wanted) {
    samples = samples.filter((sample) => wanted.includes(sample.id));
    const missing = wanted.filter((id) => !samples.some((sample) => sample.id === id));
    if (missing.length) {
      console.error(`[ab] 用例集里没有这些 id：${missing.join(',')}`);
      await reportTask(token, task.taskId, runnerId, {
        status: 'failed', stage: 'done',
        error: `用例集里没有这些 id：${missing.join(',')}`
      });
      process.exit(2);
    }
  }
  if (!samples.length) {
    console.error('[ab] 没有可跑的用例');
    await reportTask(token, task.taskId, runnerId, {
      status: 'failed', stage: 'done', error: '没有可跑的用例'
    });
    process.exit(2);
  }

  const perArm = samples.length * repeatTimes;
  const totalCount = perArm * 2;
  let doneCount = 0;
  console.log(`[ab] 变体 ${variantId} ｜ 用例 ${samples.length} 条 × ${repeatTimes} 次`
    + ` = 每臂 ${perArm} 次生成，总计 ${totalCount} 次`);

  /** 跑一臂，返回与 ab-result 口径一致的指标 */
  const runArm = async (label, armPrefix) => {
    let errorCount = 0;
    let warningCount = 0;
    let invalid = 0;
    let failed = 0;
    for (let round = 1; round <= repeatTimes; round++) {
      for (const sample of samples) {
        // 每条开始前上报：进度 + 当前臂/用例 + 取消检测
        const started = await reportTask(token, task.taskId, runnerId, {
          done: doneCount,
          total: totalCount,
          stage: 'generate',
          currentCase: `${armPrefix}:${sample.id}`
        });
        if (started.task && started.task.status === 'cancelled') {
          console.log('\n[ab] 任务已被取消，停止执行');
          process.exit(0);
        }
        process.stdout.write(`[${label}] ${sample.id} ... `);
        let run;
        try {
          run = await generate(sample);
        } catch (error) {
          run = { error: { code: -1, message: error.message }, mode: 'direct' };
        }
        if (run.error) {
          failed++;
          warningCount += 0;
          console.log(`生成失败 (${run.error.code}: ${run.error.message})`);
        } else {
          const result = (run.done && run.done.result) || {};
          const validation = result.validation || {};
          const errors = (validation.errors || []).length;
          const warnings = (validation.warnings || []).length;
          errorCount += errors;
          warningCount += warnings;
          if (result.validated !== true) {
            invalid++;
          }
          console.log(`errors=${errors} warnings=${warnings}`
            + ` validated=${result.validated === true}`);
        }
        doneCount++;
        const reported = await reportTask(token, task.taskId, runnerId, {
          done: doneCount,
          total: totalCount,
          stage: 'generate'
        });
        if (reported.task && reported.task.status === 'cancelled') {
          console.log('\n[ab] 任务已被取消，停止执行');
          process.exit(0);
        }
      }
    }
    const caseCount = samples.length * repeatTimes;
    const metrics = { errorCount, warningCount, caseCount, invalid, failed };
    console.log(`[ab] ${label}臂汇总：errors=${errorCount} warnings=${warningCount}`
      + ` 未通过校验=${invalid} 生成失败=${failed} / ${caseCount} 次`);
    return metrics;
  };

  /**
   * 带 token 自愈的 gateway POST / GET。
   *
   * 为什么单独抽出来：A/B 一次跑 20+ 分钟，JWT 15 分钟就过期。
   * `decideVariant`（切变体状态）与 `ab-result`（自动裁决）都在**跑完之后**才调用，
   * 那时 token 必然过期。而这两个动作恰恰是最不能失败的：
   * 前者负责把变体从 adopted 退回 testing（否则一条未验证的要求永久生效），
   * 后者决定最终采纳/淘汰。
   *
   * ⚠️ 局部变量必须叫 `tk` 而不是 `token`：`token` 是 runAbTask 的参数，
   * 在闭包里再 `let token = ...` 会把它遮蔽进 TDZ，报
   * `ReferenceError: Cannot access 'token' before initialization`。
   */
  const gatewayCall = async (method, path, payload, label) => {
    const send = async (tk) => {
      const init = {
        method,
        headers: { Authorization: `Bearer ${tk}` },
        signal: AbortSignal.timeout(20000)
      };
      if (payload !== undefined) {
        init.headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(payload);
      }
      const response = await fetch(`${gatewayBase}${path}`, init);
      return response.json();
    };
    let tk = await authToken(token);
    let result = await send(tk);
    if (result.code === 1002 || result.code === 1003) {
      console.warn(`[ab] ${label} 被拒（token 失效），重新登录后重试`);
      tk = await refreshAuthToken();
      if (!tk) {
        throw new Error(`${label} 失败：无法重新登录`);
      }
      result = await send(tk);
    }
    if (result.code !== 0) {
      throw new Error(`${label} 失败：code=${result.code} ${result.message}`);
    }
    return result.data;
  };

  const gatewayPost = (path, body, label) => gatewayCall('POST', path, body, label);
  const gatewayGet = async (path) => {
    try {
      return await gatewayCall('GET', path, undefined, `GET ${path}`);
    } catch (error) {
      console.warn(`[ab] ${error.message}`);
      return null;
    }
  };

  /** 调变体状态机；失败要抛出，因为状态没切对，后面的跑批就没有意义 */
  const decideVariant = (action) =>
    gatewayPost('/api/ai/eval/variant/decide', { id: variantId, action },
      `variant/decide(${action})`);

  let baseline;
  let candidate;
  let failure = null;
  try {
    console.log('\n[ab] 臂 A（基线）：变体置 testing（不注入）');
    await decideVariant('test');
    baseline = await runArm('基线', '基线');

    console.log('\n[ab] 臂 B（候选）：变体置 adopted（注入）');
    await decideVariant('adopt');
    candidate = await runArm('候选', '候选');
  } catch (error) {
    failure = error;
    console.error(`[ab] 执行中断：${error.message}`);
  }

  // 候选臂跑完后、回退之前，先确认状态没被人动过。
  // <p>
  // 为什么必须有这一步：候选臂期间变体状态**本来就是 adopted**（注入所需），
  // 页面看起来像"已采纳"，人可能在这期间手动裁决。如果这里无条件 `test` 回退，
  // 会把人的决定抹成 testing，然后 ab-result 再按指标判一遍 —— 人的操作白费。
  // 所以：状态已不是 adopted 就说明有人动过，直接跳过回退与自动裁决，按现状收尾。
  const current = await gatewayGet(`/api/ai/eval/variant/detail?id=${encodeURIComponent(variantId)}`);
  const humanDecided = current && current.status && current.status !== 'adopted';

  if (humanDecided) {
    console.log(`\n[ab] 变体已被人工裁决为「${current.status}」（${current.decidedBy || 'manual'}），`
      + '跳过自动裁决 —— 人的决定优先');
  } else {
    // 恢复 testing：这是唯一不能省的善后。
    // adopted 会立即注入所有生产生成，一旦流程中断而停在 adopted，
    // 一条没验证过的要求会永久生效且无人知晓。
    await decideVariant('test').catch((restoreError) => {
      console.error(`[ab] ⚠️ 恢复变体 ${variantId} 为 testing 失败，`
        + `请在页面手工置为「测试中」：${restoreError.message}`);
    });
  }

  if (failure) {
    await reportTask(token, task.taskId, runnerId, {
      status: 'failed', stage: 'done', error: failure.message
    });
    process.exit(1);
  }

  if (humanDecided) {
    await reportTask(token, task.taskId, runnerId, {
      status: 'failed', stage: 'done',
      error: `两臂已跑完，但变体期间已被人工裁决为「${current.status}」，未执行自动裁决。`
        + `指标：基线 errors=${baseline.errorCount}/warnings=${baseline.warningCount}，`
        + `候选 errors=${candidate.errorCount}/warnings=${candidate.warningCount}`
    });
    process.exit(0);
  }

  // 走 ab-result 自动裁决：阈值与保守判据都在服务端，脚本不复制一份
  console.log('\n[ab] 提交两臂指标，由服务端按阈值裁决');
  let decideResult = null;
  try {
    decideResult = (await gatewayPost('/api/ai/eval/variant/ab-result',
      { id: variantId, baseline, candidate, autoDecide: true }, 'ab-result')) || {};
    console.log(`[ab] 裁决结果：decision=${decideResult.decision}`
      + (decideResult.why ? `（${decideResult.why}）` : ''));
  } catch (error) {
    console.error(`[ab] ab-result 调用失败：${error.message}`);
    await reportTask(token, task.taskId, runnerId, {
      status: 'failed', stage: 'done',
      error: `两臂已跑完，但自动裁决失败：${error.message}（变体已退回 testing，可手工裁决）`
    });
    process.exit(1);
  }

  const decision = decideResult.decision || 'unknown';
  await reportTask(token, task.taskId, runnerId, {
    status: 'succeeded',
    done: totalCount,
    total: totalCount,
    stage: 'done',
    error: null
  });
  console.log(`\n[ab] 完成：${decision === 'adopted'
    ? '候选更好，已自动采纳（后续生成会带这条额外要求）'
    : '未通过，已自动淘汰（行为保持基线）'}`);
  process.exit(0);
}

async function main() {
  const runnerId = args.get('runner-id') || `runner-${os.hostname()}-${process.pid}`;
  const claimMode = args.get('claim') === 'true';
  let claimedTask = null;
  let claimToken = null;

  if (claimMode) {
    claimToken = await loginForPublish();
    if (!claimToken) {
      console.error('--claim 需要登录凭据：设 FREE_AGENT_TEST_USER / PASSWORD，或传 --token');
      process.exit(2);
    }
    claimedTask = await claimTask(claimToken, runnerId);
    if (!claimedTask) {
      console.log('[task] 没有待执行的评测任务，退出');
      process.exit(0);
    }
    console.log(`[task] 领到任务 ${claimedTask.taskId}：mode=${claimedTask.mode}`
      + ` total=${claimedTask.total} repeat=${claimedTask.repeat}`);
    // 任务参数覆盖命令行：页面点的是"跑哪几条"，不该被本地默认值盖掉
    if (Array.isArray(claimedTask.caseIds) && claimedTask.caseIds.length) {
      only.length = 0;
      only.push(...claimedTask.caseIds);
    }
    if (claimedTask.repeat && Number(claimedTask.repeat) > 1) {
      repeatTimes = Number(claimedTask.repeat);
    }
  }

  const data = await loadGoldenSet();

  // ── 变体 A/B：走单独流程 ────────────────────────────────────────────
  // 为什么在这里分叉而不是在下面复用：
  // A/B 要的是「同一批题，注入 vs 不注入」的**累计 errors/warnings 差异**，
  // 不需要判据、能力规则、漂移比对（那些是"这次够不够好"，不是"哪个更好"）。
  // 强行复用会让两臂都跑一遍完整断言，既慢又偏离 ab-result 的裁决口径。
  if (claimedTask && claimedTask.mode === 'ab') {
    await runAbTask(claimedTask, claimToken, runnerId, data);
    return;
  }

  // 判据必须在跑之前拿到：它决定哪些检查算「可用」
  const policyToken = await loginForPublish();
  if (!policyToken) {
    console.error('无法读取质量判据：没有可用 token。'
      + '请设置 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD，或传 --token=<jwt>');
    process.exit(2);
  }
  const policy = await loadPolicy(policyToken);
  // 漂移口径也在判据里，拿到判据后立即生效（见 resolveDriftThreshold / resolveAllowedBreaking）
  runtimePolicy = policy;
  await loadCapabilityRuleVersion(policyToken);
  const applyReport = await loadApplyReport();
  let samples = data.samples || [];
  if (only.length) {
    samples = samples.filter((sample) => only.includes(sample.id));
  }
  if (limit > 0) {
    samples = samples.slice(0, limit);
  }
  /**
   * 多轮：同一份代码单次通过率实测波动 5 条（4/11、9/11、7/11），
   * 所以**单次数字不能用来判断改进**。多轮跑之后取中位数与极差，
   * 才知道"这次比上次好"是真的还是运气。
   *
   * 保留每一轮的通过数，最后一轮的明细作为 `results`（兼容既有消费方）。
   */
  const rounds = [];
  let results = [];
  /**
   * 全轮累计完成条数（跨轮累计，不是单轮）。
   * <p>
   * 为什么要在**每条用例之后**上报，而不是每轮结束上报一次：
   * 11 条全量要跑 10+ 分钟，只在轮末报意味着这 10 分钟里 `done` 恒为 0，
   * 前端进度条一直停在起点 —— 用户看到的就是「点了没反应，卡在开始」。
   * 这正是本字段存在的唯一理由。
   */
  let doneCount = 0;
  const totalCount = repeatTimes * samples.length;
  for (let round = 1; round <= repeatTimes; round++) {
    if (repeatTimes > 1) {
      console.log(`\n=== 第 ${round} / ${repeatTimes} 轮 ===`);
    }
    results = [];
    for (const sample of samples) {
      // 开跑前先报"正在跑哪条"：全量里 G11 单条要 3 分钟，
      // 这段时间 done 不会动，只靠百分比用户会以为卡死。
      // 这一次上报同时完成"取消检测"（响应里带 status）。
      if (claimedTask && claimToken) {
        const started = await reportTask(claimToken, claimedTask.taskId, runnerId, {
          done: doneCount,
          total: totalCount,
          stage: 'generate',
          currentCase: sample.id
        });
        if (started.task && started.task.status === 'cancelled') {
          console.log('\n[task] 任务已被取消，停止执行（已跑的用例结果不入库）');
          process.exit(0);
        }
      }
      process.stdout.write(`${sample.id} ${sample.name} ... `);
    let run;
    let evaluation;
    try {
      run = await generate(sample);
      evaluation = evaluate(sample, run, applyReport, policy);
    } catch (error) {
      run = { error: { code: -1, message: error.message }, mode: 'direct' };
      evaluation = { passed: false, checks: [{ name: 'runner', ok: false, detail: error.message }] };
    }
    const failed = evaluation.checks.filter((check) => !check.ok);
    const hardFailed = failed.filter((check) => check.severity !== 'soft');
    const softFailed = failed.filter((check) => check.severity === 'soft');
    // 观察项不影响可用判定，但必须显示出来，否则「可用」会把细节退化藏起来
    const softNote = softFailed.length ? ` ｜ 观察项未达 ${softFailed.length} 项` : '';
    console.log(evaluation.passed
      ? `可用${softNote}`
      : `不可用 (${hardFailed.map((item) => item.name).join(', ')})${softNote}`);
    let schemaPath = null;
    if (dumpDir && run.done && run.done.result && run.done.result.schema) {
      await mkdir(dumpDir, { recursive: true });
      schemaPath = path.join(dumpDir, sample.id + '.json');
      await writeFile(schemaPath, JSON.stringify(run.done.result.schema, null, 2), 'utf8');
    }
    // 两个指标分开记，不能混：
    //   schemaValid = 结构/引用合法（Schema 校验通过）—— 基线漂移看的是这个
    //   usable      = 用户拿到能不能用（结构合法 + 有数据来源 + 真渲染通过）
    // 早期只有一个 passed：把「可用」塞进「Schema 通过率」会让漂移看板显示错数。
    const schemaValid = evaluation.checks
      .filter((check) => policy.schemaChecks.has(check.name))
      .every((check) => check.ok);
    results.push({
      id: sample.id,
      name: sample.name,
      scene: sample.scene,
      prompt: sample.prompt,
      // passed 保留「结构合法」语义（漂移看板依赖它）
      passed: schemaValid,
      schemaValid,
      usable: evaluation.passed,
      failed: failed.map((item) => item.name),
      observations: softFailed.map((item) => item.name),
      // 渲染三态：not_run / passed / failed / inconclusive（前端自身异常或环境取不到数据）
      renderStatus: (() => {
        const applied = applyReport && applyReport[sample.id];
        if (!applied) return 'not_run';
        if (applied.inconclusive) return 'inconclusive';
        return applied.passed ? 'passed' : 'failed';
      })(),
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
      // 每跑完一条就上报：进度条才有东西可动。
      // 同时借这次响应的 status 感知「用户已取消」——一条用例一次请求，
      // 既报了进度又当了取消检查点，不多花一次往返。
      if (claimedTask && claimToken) {
        doneCount++;
        const reported = await reportTask(claimToken, claimedTask.taskId, runnerId, {
          done: doneCount,
          total: totalCount,
          stage: 'generate'
        });
        if (reported.task && reported.task.status === 'cancelled') {
          console.log('\n[task] 任务已被取消，停止执行（已跑的用例结果不入库）');
          process.exit(0);
        }
      }
    }
    rounds.push({
      round,
      total: results.length,
      passed: results.filter((item) => item.schemaValid).length,
      usable: results.filter((item) => item.usable).length,
      passedCases: results.filter((item) => item.schemaValid).map((item) => item.id),
      failedCases: results.filter((item) => !item.schemaValid).map((item) => item.id),
      // 累计告警码：这是判断"有没有变好"最稳的依据。
      // 单次通过率受随机性影响 ±2 条，而多轮累计的错误码计数稳定得多。
      errorCodes: (() => {
        const codes = {};
        for (const item of results) {
          const validation = item.validation || {};
          for (const issue of [...(validation.errors || []), ...(validation.warnings || [])]) {
            if (issue && issue.code) {
              codes[issue.code] = (codes[issue.code] || 0) + 1;
            }
          }
        }
        return codes;
      })()
    });
    if (claimedTask && claimToken) {
      // 轮末不再单独上报：进度已经逐条报过了（见内层循环），
      // 这里再报一次只会重复计数、让 done 原地跳一下。
      console.log(`[task] 第 ${round} 轮完成（累计 ${doneCount}/${totalCount}）`);
    }
  }

  /**
   * 稳定性：多轮之间的波动 + **每条用例的 flip 率**。
   * <p>
   * 为什么必须有 per-case：只给整体的 `spread` 只能回答"这次稳不稳"，
   * 回答不了"哪条用例不稳"。而后者才是行动依据——实测 G03（图表系列类型）
   * 是长期顽疾，G08/G01 是"改好规则后就消失"的偶发，两者修法完全不同。
   * <p>
   * `flakyCases` = 多轮里既有通过又有失败的用例；`alwaysFailedCases` = 全败。
   * 这两个集合比"通过率 7/11"有用得多。
   */
  const stability = repeatTimes > 1 ? (() => {
    const roundPassCounts = rounds.map((item) => item.passed);
    // 每条用例在几轮里过了几次
    const perCase = new Map();
    for (const round of rounds) {
      const passed = new Set(round.passedCases || []);
      for (const id of [...(round.passedCases || []), ...(round.failedCases || [])]) {
        const slot = perCase.get(id) || { pass: 0, total: 0 };
        slot.total += 1;
        if (passed.has(id)) {
          slot.pass += 1;
        }
        perCase.set(id, slot);
      }
    }
    const flakyCases = [];
    const alwaysFailedCases = [];
    const cases = [];
    for (const [caseId, slot] of perCase) {
      const flaky = slot.pass > 0 && slot.pass < slot.total;
      if (flaky) {
        flakyCases.push(caseId);
      }
      if (slot.pass === 0) {
        alwaysFailedCases.push(caseId);
      }
      cases.push({ caseId, passed: slot.pass, total: slot.total, flaky });
    }
    // 多轮累计告警码：判断改进应主要看它，而不是单次通过率
    const errorCodes = {};
    for (const round of rounds) {
      for (const [code, count] of Object.entries(round.errorCodes || {})) {
        errorCodes[code] = (errorCodes[code] || 0) + count;
      }
    }
    return {
      repeat: repeatTimes,
      rounds: rounds.map((item) => `${item.passed}/${item.total}`),
      min: Math.min(...roundPassCounts),
      max: Math.max(...roundPassCounts),
      spread: Math.max(...roundPassCounts) - Math.min(...roundPassCounts),
      median: [...roundPassCounts].sort((a, b) => a - b)[Math.floor(roundPassCounts.length / 2)],
      flakyCases,
      alwaysFailedCases,
      errorCodes,
      cases
    };
  })() : null;
  // passed 现在等于「可用」：只有 USABILITY_CHECKS 里那几项算数。
  // observations 统计观察项（组件选型 / 具体接口 / 字段名 …）未达的条数 ——
  // 它是趋势参考，不参与成败判定，避免用例换了业务域就整片变红。
  const observationGaps = results.reduce((sum, item) => sum
    + (item.checks || []).filter((check) => check.severity === 'soft' && !check.ok).length, 0);
  const observationCases = results.filter((item) => (item.checks || [])
    .some((check) => check.severity === 'soft' && !check.ok)).length;
  const renderInconclusive = results.filter((item) => item.renderStatus === 'inconclusive').length;
  const usable = results.filter((item) => item.usable).length;
  const schemaValidCount = results.filter((item) => item.schemaValid).length;
  const usableRate = results.length ? Number((usable / results.length).toFixed(4)) : null;

  /**
   * 应用烟测段：只有**真渲染过**的用例进分母。
   * <p>
   * 没跑烟测时 total=0，看板显示「—」而不是 0%——
   * 0/0 的真实含义是"没测"，显示成 0% 会被读成"测了 11 条全失败"，那是完全相反的信号。
   */
  const applySegment = (() => {
    const ran = results.filter((item) =>
      item.renderStatus === 'passed' || item.renderStatus === 'failed');
    const passed = results.filter((item) => item.renderStatus === 'passed').length;
    return {
      generatedAt: new Date().toISOString(),
      total: ran.length,
      passed,
      failed: ran.length - passed,
      inconclusive: renderInconclusive,
      notRun: results.filter((item) => item.renderStatus === 'not_run').length,
      cases: results
        .filter((item) => item.renderStatus !== 'not_run')
        .map((item) => ({ caseId: item.id, status: item.renderStatus }))
    };
  })();

  /**
   * 发布门槛：判据在库里（usableChecks / minUsableRate / allowedUnusableCases），不在代码里。
   * <p>
   * 为什么必须发布这个段：看板与告警都读 `gatePassed`。不发的话它恒为 false，
   * 于是 `unhealthy = !gatePassed || ...` **永远为真** —— 配了 webhook 就会每次告警，
   * 告警因"永远不健康"被彻底忽略，等于没有告警。
   */
  const gateSegment = (() => {
    const blocked = results.filter((item) => !item.usable && !policy.allowedUnusableCases.has(item.id));
    const rateOk = policy.minUsableRate == null || (usableRate ?? 0) >= policy.minUsableRate;
    return {
      passed: blocked.length === 0 && rateOk,
      usableRate,
      minUsableRate: policy.minUsableRate,
      policyVersion: policy.version,
      blockedCases: blocked.map((item) => item.id),
      allowedUnusableCases: [...policy.allowedUnusableCases]
    };
  })();

  const summary = {
    version: data.version,
    generatedAt: new Date().toISOString(),
    total: results.length,
    passed: schemaValidCount,
    failed: results.length - schemaValidCount,
    usable,
    usableRate,
    apply: applySegment,
    gate: gateSegment,
    // 多轮才有：单次数字不能用来判断改进（实测波动 5 条）
    rounds,
    stability,
    observationGaps,
    observationCases,
    renderInconclusive,
    /**
     * 指标口径版本。改了「什么算通过」就 +1，前端据此断开趋势线。
     * v1（旧）= passed 是「业务断言全过」，绑死单一业务域；
     * v2 = 拆成 schemaValid（结构）与 usable（可用：结构+有数据来源+真渲染）；
     * v3 = 补 apply/gate、能力规则 L3、多轮 stability、四版本号。
     * 不标记的话，新旧 run 的比率会画在同一条线上，看起来像质量突变。
     */
    metricVersion: 3,
    results
  };
  // 写盘时剥掉 schema：产物是给人看/给 CI 存档的，几十 MB 的 schema 不适合进 JSON。
  // 需要单条 schema 时用 --dump-dir 落盘，或从库里取基线。
  const onDisk = {
    ...summary,
    results: summary.results.map(({ schema, ...rest }) => rest)
  };
  await writeFile(outFile, JSON.stringify(onDisk, null, 2), 'utf8');
  const rate = summary.usableRate == null ? '-' : `${(summary.usableRate * 100).toFixed(1)}%`;
  console.log(`\n可用 ${summary.usable}/${summary.total}（可用率 ${rate}）`
    + `｜ 结构合法 ${summary.passed}/${summary.total}`);
  console.log(`观察项未达 ${summary.observationGaps} 条，分布在 ${summary.observationCases}/${summary.total} 条用例`
    + '（组件选型 / 具体接口 / 字段名等，只作趋势参考，不决定成败）');
  console.log(`结果：${outFile}`);

  await publishRun(summary, data.version);
  if (claimedTask && claimToken) {
    // 终态必须上报，且**必须确认成功**：不报的话任务永远停在 running，
    // 页面进度条一直转；更糟的是租约过期后又被下一个 runner 领走，
    // 同样的 11 条白跑一遍（实测发生过：14:38 那次"上报"其实失败了，14:58 又被领走）。
    // 所以这里重试 3 次（间隔递增），失败时把话说明白，不假装成功。
    const terminal = {
      status: summary.failed ? 'failed' : 'succeeded',
      done: summary.total * repeatTimes,
      total: summary.total * repeatTimes,
      stage: 'done',
      runId: evalRunId,
      error: summary.failed ? `${summary.failed} 条用例未通过结构校验` : null
    };
    let reported = { ok: false, task: null };
    for (let attempt = 1; attempt <= 3; attempt++) {
      reported = await reportTask(claimToken, claimedTask.taskId, runnerId, terminal);
      if (reported.ok) {
        break;
      }
      if (attempt < 3) {
        const waitMs = attempt * 2000;
        console.warn(`[task] 终态上报失败（第 ${attempt}/3 次），${waitMs / 1000}s 后重试`);
        await new Promise((resolve) => setTimeout(resolve, waitMs));
      }
    }
    if (reported.ok) {
      console.log(`[task] 终态已入库 taskId=${claimedTask.taskId} runId=${evalRunId}`
        + `（${terminal.status}）`);
    } else {
      // 说清后果：任务停在 running → 租约到期后会被重跑，白烧一次 token
      console.error(`[task] ⚠️ 终态上报 3 次全部失败，taskId=${claimedTask.taskId} 会停在 running；`
        + '租约到期后可能被重新领走重跑。请到页面取消该任务，或手工改状态');
    }
  }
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
  // 复用启动时定下的 evalRunId：埋点的 source=eval 标记就是按它打的，
  // 这里再算一次会让"哪批观测属于哪次评测"对不上。
  const runId = evalRunId;

  const currentSchemas = collectSchemas(summary);
  const drift = await compareWithBaseline(summary, currentSchemas, publishToken, version);

  const payload = {
    runId,
    generatedAt: summary.generatedAt,
    // 四个版本号：历史结论可复现的前提（"当时用的是哪套口径"）
    policyVersion: runtimePolicy ? runtimePolicy.version : null,
    capabilityRuleVersion,
    caseSetVersion: version,
    evaluatorVersion: EVALUATOR_VERSION,
    // apply / gate 两段以前**从来不发**，后果是两个：
    //  ① 看板「应用通过率」恒为「—」，即使烟测跑过也没有数；
    //  ② gatePassed 恒 false → 告警的 unhealthy 条件永远成立 → 配了 webhook 就每次告警，
    //     告警因"永远不健康"被忽略，等于没有告警。
    apply: summary.apply,
    gate: summary.gate,
    // schema 段是看板的主要数据源：passed/total 与逐用例明细都从这里读
    schema: {
      version,
      generatedAt: summary.generatedAt,
      total: summary.total,
      // passed = 结构/引用合法数（漂移看板的「Schema 通过率」读它）
      passed: summary.passed,
      failed: summary.failed,
      // usable = 用户拿到能不能用（结构合法 + 有数据来源 + 真渲染通过）
      usable: summary.usable,
      usableRate: summary.usableRate,
      metricVersion: summary.metricVersion,
      renderInconclusive: summary.renderInconclusive,
      // 多轮稳定性：单次通过率不可用于判断改进，页面要显示"波动 ±N"
      rounds: summary.rounds,
      stability: summary.stability,
      // 观察项：组件选型 / 具体接口 / 字段名等，只作趋势，不参与成败
      observationGaps: summary.observationGaps,
      observationCases: summary.observationCases,
      cases: summary.results.map((item) => ({
        id: item.id,
        name: item.name,
        passed: item.passed,
        schemaValid: item.schemaValid,
        usable: item.usable,
        failed: item.failed,
        observations: item.observations,
        latencyMs: item.latencyMs,
        repairRounds: item.repairRounds,
        usage: item.usage,
        // 校验明细必须一起入库：否则事后只能看到「这条没过」，
        // 查不出「哪个属性、哪个码」——改提示词或修契约就只能靠猜。
        validation: item.validation,
        // 只存失败断言的名字，快速看出「因为哪几条没过」。
        // ⚠️ 包含 soft 观察项（api: / field: / metric: 等）：它们"未达"不代表用例失败。
        // 所以归因**不能**用它判断"哪些用例失败了"，否则会出现
        // 「schema 2/2 全过、归因却说 2 条失败」这种自相矛盾的看板。
        failedChecks: (item.checks || [])
          .filter((check) => !check.ok)
          .map((check) => check.name),
        // 硬失败断言（severity !== soft）才是"这条用例为什么没过"。
        // 归因优先读这个字段；老 run 没有它时退回 failedChecks。
        failedHardChecks: (item.checks || [])
          .filter((check) => !check.ok && check.severity !== 'soft')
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
  const allowedBreaking = resolveAllowedBreaking();
  const driftThreshold = resolveDriftThreshold();
  console.log(`[drift] 口径：threshold=${driftThreshold}`
    + `｜豁免 ${allowedBreaking.length ? allowedBreaking.join(',') : '（无）'}`
    + `｜来源 ${args.get('drift-threshold') != null || args.get('allowed-breaking') != null
      ? '命令行覆盖' : '判据（库）'}`);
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
