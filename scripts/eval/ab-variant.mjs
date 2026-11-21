/**
 * 变体 A/B：自动跑两臂并把真实指标喂给裁决。
 *
 * 这是「自治闭环」缺的最后一环：`/api/ai/eval/variant/ab-result` 本身不跑生成，
 * 只接受指标；本脚本负责把两臂真的跑出来。
 *
 * 原理（利用既有状态机）：
 *   testing  状态**不注入** prompt  → 这一臂就是基线
 *   adopted  状态**注入** prompt    → 这一臂就是候选
 *
 * 另有一个不可省略的约束：**用例数要够**。
 * 实测 2 条用例时，变体开启/关闭各通过一条（完全对称）——
 * 那不是变体效果，是模型随机性。默认要求 ≥5 条，可用 --cases 显式指定。
 *
 * 用法（凭据只从环境读）：
 *   set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD
 *   node scripts/eval/ab-variant.mjs --id=<变体id>                       // 全量 11 条
 *   node scripts/eval/ab-variant.mjs --id=<id> --cases=P2-G03,P2-G07,P2-G08 --repeat=2
 *   node scripts/eval/ab-variant.mjs --id=<id> --dry-run                 // 只看会跑什么
 */

import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const gateway = (args.get('gateway') || 'http://192.168.9.147:8080').replace(/\/$/, '');
const ai = (args.get('ai') || 'http://127.0.0.1:8083').replace(/\/$/, '');
const variantId = args.get('id');
const repeat = Math.max(1, Number(args.get('repeat') || 1));
const timeoutMs = Number(args.get('timeout') || 300000);
const dryRun = args.get('dry-run') === 'true';
const minCases = 5;

if (!variantId) {
  console.error('缺少 --id=<变体id>');
  process.exit(2);
}

const user = process.env.FREE_AGENT_TEST_USER;
const password = process.env.FREE_AGENT_TEST_PASSWORD;
if (!user || !password) {
  console.error('set FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD first');
  process.exit(2);
}

async function login() {
  const response = await fetch(`${gateway}/api/auth/login`, {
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

async function decide(token, action) {
  const response = await fetch(`${gateway}/api/ai/eval/variant/decide`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ id: variantId, action }),
    signal: AbortSignal.timeout(20000)
  });
  const payload = await response.json();
  if (payload.code !== 0) {
    throw new Error(`decide(${action}) 失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

/** 读 SSE，返回 done 载荷；CRLF 归一（free-ai 用 LF，但保持与其它脚本一致的健壮性） */
async function generateOnce(caseId, sample, token) {
  const empty = {
    pageId: '', pageName: '', config: {}, events: [], apis: {},
    variables: [], elements: [], elementsMap: {}, dicts: {}, version: 1
  };
  const started = Date.now();
  const response = await fetch(`${ai}/api/ai/chat/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'X-User-Id': '1',
      'X-Username': user
    },
    body: JSON.stringify({
      scene: sample.scene || 'page_generate',
      message: sample.prompt,
      context: { pageSchema: empty, moduleId: sample.moduleId, locale: 'zh-CN' }
    }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  const contentType = response.headers.get('content-type') || '';
  if (!contentType.includes('text/event-stream')) {
    const text = await response.text();
    return { error: text.slice(0, 200), totalMs: Date.now() - started };
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let done = null;
  while (true) {
    const chunk = await reader.read();
    if (chunk.value) {
      buffer += decoder.decode(chunk.value, { stream: true }).replace(/\r\n/g, '\n');
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, index);
        buffer = buffer.slice(index + 2);
        for (const line of block.split('\n')) {
          if (!line.startsWith('data:')) continue;
          try {
            const payload = JSON.parse(line.slice(5).trimStart());
            if (payload && payload.result) done = payload;
          } catch { /* 非终态事件，忽略 */ }
        }
      }
    }
    if (chunk.done) break;
  }
  if (!done) {
    return { error: '没有收到 done 事件', totalMs: Date.now() - started };
  }
  const validation = done.validation || (done.result && done.result.validation) || {};
  return {
    errors: (validation.errors || []).length,
    warnings: (validation.warnings || []).length,
    validated: done.validated === true || (done.result && done.result.validated) === true,
    totalMs: Date.now() - started
  };
}

async function runArm(label, cases, token) {
  let errors = 0;
  let warnings = 0;
  let invalid = 0;
  let failed = 0;
  const details = [];
  for (const sample of cases) {
    for (let round = 1; round <= repeat; round++) {
      let result;
      try {
        result = await generateOnce(sample.id, sample, token);
      } catch (error) {
        result = { error: error.message };
      }
      if (result.error) {
        failed++;
        details.push(`${sample.id}#${round} 生成失败: ${result.error}`);
        continue;
      }
      errors += result.errors || 0;
      warnings += result.warnings || 0;
      if (!result.validated) invalid++;
      details.push(`${sample.id}#${round} errors=${result.errors} warnings=${result.warnings}`
        + ` validated=${result.validated} ${Math.round(result.totalMs / 1000)}s`);
    }
  }
  const caseCount = cases.length * repeat;
  console.log(`\n[${label}] 用例 ${caseCount} 次：累计 errors=${errors} warnings=${warnings}`
    + ` 未通过校验=${invalid} 生成失败=${failed}`);
  for (const line of details) {
    console.log('   ' + line);
  }
  return { errorCount: errors, warningCount: warnings, caseCount, invalid, failed };
}

async function main() {
  const golden = JSON.parse(await readFile(path.join(here, 'p2-generation-golden-set.json'), 'utf8'));
  const only = (args.get('cases') || '').split(',').map((item) => item.trim()).filter(Boolean);
  const cases = only.length
    ? golden.samples.filter((sample) => only.includes(sample.id))
    : golden.samples;

  if (cases.length < minCases) {
    console.error(`用例数 ${cases.length} 少于 ${minCases}。`
      + '实测 2 条时两臂的差异是模型随机性，不能据此采纳变体；'
      + '请用 --cases 指定至少 5 条，或去掉 --cases 跑全量。');
    process.exit(2);
  }

  console.log(`变体 ${variantId} ｜ 用例 ${cases.length} 条 × 重复 ${repeat} 次`
    + ` = 每臂 ${cases.length * repeat} 次生成`);
  console.log(`用例：${cases.map((sample) => sample.id).join(',')}`);
  if (dryRun) {
    console.log('\n--dry-run：未执行');
    return;
  }

  const token = await login();

  console.log('\n臂 A（基线）：变体置 testing（不注入）');
  await decide(token, 'test');
  const baseline = await runArm('基线', cases, token);

  console.log('\n臂 B（候选）：变体置 adopted（注入）');
  await decide(token, 'adopt');
  const candidate = await runArm('候选', cases, token);

  const response = await fetch(`${gateway}/api/ai/eval/variant/ab-result`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({
      id: variantId,
      baseline,
      candidate,
      autoDecide: true
    }),
    signal: AbortSignal.timeout(20000)
  });
  const payload = await response.json();
  console.log('\n裁决:', JSON.stringify(payload.data ?? payload, null, 2));
  if (payload.code !== 0) {
    process.exit(1);
  }
  const decision = (payload.data || {}).decision;
  console.log(decision === 'adopted'
    ? '\n结论：候选更好，已自动采纳（后续生成会带这条额外要求）'
    : '\n结论：未通过，已自动淘汰（行为保持基线）');
}

main().catch((error) => {
  console.error('AB VARIANT ERROR', error.message);
  process.exit(1);
});
