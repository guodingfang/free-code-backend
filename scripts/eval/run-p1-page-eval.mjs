#!/usr/bin/env node
/**
 * P1 页面评测运行器（Plan → 确认 → 生成）。
 *
 * 对 `scripts/eval/p1-page-golden-samples.json` 逐条执行：
 *   1) POST /api/ai/page/plan
 *   2) POST /api/ai/page/plan/confirm（把 Plan 原样回传）
 *   3) POST /api/ai/page/generate（SSE，等到 done / error）
 * 记录校验通过率、资源缺失、修复轮数、截断、耗时与 token，输出 JSON 汇总。
 *
 * 用法（先启动 free-ai / free-page / free-knowledge）：
 *   node scripts/eval/run-p1-page-eval.mjs
 *   node scripts/eval/run-p1-page-eval.mjs --limit=3
 *   node scripts/eval/run-p1-page-eval.mjs --base=http://localhost:8080 --token=<accessToken>
 *
 * ⚠️ 会真实调用上游模型并消耗配额；默认每条样例 1 次 Plan + 1 次生成（必要时自动修复 1 轮）。
 */
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));

const args = new Map(
  process.argv.slice(2).map((item) => {
    const [key, ...rest] = item.replace(/^--/, '').split('=');
    return [key, rest.length ? rest.join('=') : 'true'];
  })
);

const base = (args.get('base') || 'http://localhost:8083').replace(/\/$/, '');
const token = args.get('token') || '';
const userId = args.get('user') || '1';
const username = args.get('username') || 'admin';
const limit = Number(args.get('limit') || 0);
const outFile = path.resolve(here, args.get('out') || 'p1-page-baseline-results.json');
const requestTimeoutMs = Number(args.get('timeout') || 300000);
const only = (args.get('only') || '').split(',').filter(Boolean);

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

async function postJson(route, body) {
  const started = Date.now();
  const response = await fetch(`${base}${route}`, {
    method: 'POST',
    headers: headers(),
    body: JSON.stringify(body ?? {}),
    signal: AbortSignal.timeout(requestTimeoutMs)
  });
  const text = await response.text();
  let payload;
  try {
    payload = text ? JSON.parse(text) : {};
  } catch {
    throw new Error(`${route} 返回非 JSON（HTTP ${response.status}）：${text.slice(0, 200)}`);
  }
  if (payload.code !== 0) {
    throw new Error(`${route} 业务失败：code=${payload.code} message=${payload.message}`);
  }
  return { data: payload.data, latencyMs: Date.now() - started };
}

/** 读取 SSE，返回 { done, error, firstByteMs, totalMs } */
async function postSse(route, body) {
  const started = Date.now();
  const response = await fetch(`${base}${route}`, {
    method: 'POST',
    headers: { ...headers(), Accept: 'text/event-stream' },
    body: JSON.stringify(body ?? {}),
    signal: AbortSignal.timeout(requestTimeoutMs)
  });
  const contentType = response.headers.get('content-type') || '';
  if (!contentType.includes('text/event-stream')) {
    const text = await response.text();
    let payload = {};
    try {
      payload = JSON.parse(text);
    } catch {
      // 忽略
    }
    return {
      done: null,
      error: {
        code: payload.code ?? -1,
        message: payload.message || text.slice(0, 300) || `HTTP ${response.status}`
      },
      firstByteMs: null,
      totalMs: Date.now() - started
    };
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let firstByteMs = null;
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
    let data;
    try {
      data = JSON.parse(dataLines.join('\n'));
    } catch {
      return;
    }
    if (event === 'done') {
      done = data;
    } else if (event === 'error') {
      error = data;
    }
  };

  for (;;) {
    const { value, done: finished } = await reader.read();
    if (finished) {
      break;
    }
    if (firstByteMs == null) {
      firstByteMs = Date.now() - started;
    }
    buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
    let index;
    while ((index = buffer.indexOf('\n\n')) >= 0) {
      const block = buffer.slice(0, index);
      buffer = buffer.slice(index + 2);
      consume(block);
    }
  }
  if (buffer.trim()) {
    consume(buffer);
  }
  return { done, error, firstByteMs, totalMs: Date.now() - started };
}

function validationOf(done) {
  return done?.result?.validation || {};
}

function collectElementTypes(schema) {
  const types = new Set();
  const walk = (node) => {
    if (!node || typeof node !== 'object') {
      return;
    }
    if (Array.isArray(node)) {
      node.forEach(walk);
      return;
    }
    if (typeof node.type === 'string') {
      types.add(node.type);
    }
    Object.values(node).forEach(walk);
  };
  walk(schema);
  return [...types];
}

async function runSample(sample) {
  const row = { id: sample.id, name: sample.name, category: sample.category };
  try {
    const plan = await postJson('/api/ai/page/plan', {
      message: sample.prompt,
      context: { locale: 'zh-CN' }
    });
    row.plan = {
      code: 0,
      planId: plan.data.planId,
      latencyMs: plan.latencyMs,
      warnings: plan.data.warnings || [],
      mode: plan.data.mode,
      vectorUsed: plan.data.vectorUsed,
      fallback: plan.data.fallback,
      citations: Array.isArray(plan.data.citations) ? plan.data.citations.length : 0,
      hasPlan: Boolean(plan.data.plan)
    };
    if (!plan.data.plan) {
      throw new Error('Plan 返回不含 plan 对象');
    }

    await postJson('/api/ai/page/plan/confirm', {
      planId: plan.data.planId,
      plan: plan.data.plan
    });

    const stream = await postSse('/api/ai/page/generate', { planId: plan.data.planId });
    if (stream.error) {
      row.generate = {
        ok: false,
        errorCode: stream.error.code,
        errorMessage: stream.error.message,
        totalMs: stream.totalMs
      };
      return row;
    }
    if (!stream.done) {
      row.generate = { ok: false, errorMessage: 'SSE 结束但未收到 done / error', totalMs: stream.totalMs };
      return row;
    }

    const done = stream.done;
    const validation = validationOf(done);
    const errors = validation.errors || [];
    const types = collectElementTypes(done.result?.schema);
    row.generate = {
      ok: true,
      validated: Boolean(done.result?.validated),
      validationErrors: errors.length,
      validationErrorCodes: [...new Set(errors.map((item) => item.code))],
      missingResource: errors.some((item) => item.code === 'MISSING_RESOURCE'),
      warnings: done.result?.warnings || [],
      catalogCoverage: validation.catalogCoverage,
      repairRounds: done.result?.repairRounds ?? 0,
      truncated: Boolean(done.truncated),
      totalMs: stream.totalMs,
      firstByteMs: stream.firstByteMs,
      durationMs: done.durationMs,
      totalTokens: done.usage?.totalTokens ?? 0,
      model: done.model,
      elementTypes: types,
      expectedComponents: sample.expectedComponents || [],
      missingExpectedComponents: (sample.expectedComponents || []).filter(
        (item) => !types.includes(item)
      )
    };
  } catch (error) {
    row.error = error.message || String(error);
  }
  return row;
}

function percentile(values, p) {
  if (!values.length) {
    return 0;
  }
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1)];
}

function summarize(rows) {
  const generated = rows.filter((row) => row.generate?.ok);
  const planned = rows.filter((row) => row.plan);
  const totalMs = generated.map(
    (row) => (row.plan?.latencyMs || 0) + (row.generate.totalMs || 0)
  );
  const passed = generated.filter(
    (row) => row.generate.validated && row.generate.validationErrors === 0
  );
  const noMissing = generated.filter((row) => !row.generate.missingResource);
  return {
    samples: rows.length,
    planSuccess: planned.length,
    generateSuccess: generated.length,
    validationPassRate: generated.length
      ? Number((passed.length / generated.length).toFixed(4))
      : 0,
    resourcePassRate: generated.length
      ? Number((noMissing.length / generated.length).toFixed(4))
      : 0,
    avgRepairRounds: generated.length
      ? Number(
          (
            generated.reduce((sum, row) => sum + (row.generate.repairRounds || 0), 0) /
            generated.length
          ).toFixed(2)
        )
      : 0,
    truncatedCount: generated.filter((row) => row.generate.truncated).length,
    avgTotalTokens: generated.length
      ? Math.round(
          generated.reduce((sum, row) => sum + (row.generate.totalTokens || 0), 0) /
            generated.length
        )
      : 0,
    p50TotalMs: percentile(totalMs, 50),
    p95TotalMs: percentile(totalMs, 95),
    avgPlanMs: planned.length
      ? Math.round(planned.reduce((sum, row) => sum + row.plan.latencyMs, 0) / planned.length)
      : 0
  };
}

function printTable(rows) {
  console.log('ID   plan   planMs  warn  validated  errs  repair  trunc  genMs  tokens  missing');
  for (const row of rows) {
    if (row.error) {
      console.log(`${row.id.padEnd(4)} ERROR ${row.error}`);
      continue;
    }
    const g = row.generate || {};
    console.log(
      `${row.id.padEnd(4)} ${String(row.plan?.planId ? 'ok' : '-').padEnd(6)} ` +
        `${String(row.plan?.latencyMs ?? '-').padEnd(6)} ` +
        `${String(row.plan?.warnings?.length ?? '-').padEnd(5)} ` +
        `${String(g.validated ?? '-').padEnd(10)} ${String(g.validationErrors ?? '-').padEnd(5)} ` +
        `${String(g.repairRounds ?? '-').padEnd(7)} ${String(g.truncated ?? '-').padEnd(6)} ` +
        `${String(g.totalMs ?? '-').padEnd(6)} ${String(g.totalTokens ?? '-').padEnd(7)} ` +
        `${(g.missingExpectedComponents || []).join(',') || '-'}`
    );
  }
}

async function main() {
  console.log(`目标：${base}`);
  const evaluation = JSON.parse(
    await readFile(path.join(here, 'p1-page-golden-samples.json'), 'utf8')
  );
  let samples = evaluation.samples || [];
  if (only.length) {
    samples = samples.filter((sample) => only.includes(sample.id));
  }
  if (limit > 0) {
    samples = samples.slice(0, limit);
  }
  console.log(`样例数：${samples.length}`);

  const rows = [];
  for (const sample of samples) {
    console.log(`\n[${sample.id}] ${sample.name}`);
    const row = await runSample(sample);
    rows.push(row);
    if (row.error) {
      console.log(`  失败：${row.error}`);
    } else if (row.generate?.ok) {
      console.log(
        `  Plan ${row.plan.latencyMs}ms；生成 ${row.generate.totalMs}ms，` +
          `validated=${row.generate.validated}，errors=${row.generate.validationErrors}，` +
          `repair=${row.generate.repairRounds}，tokens=${row.generate.totalTokens}`
      );
    } else {
      console.log(`  生成失败：${row.generate?.errorMessage || row.generate?.errorCode}`);
    }
  }

  const summary = summarize(rows);
  const report = {
    generatedAt: new Date().toISOString(),
    base,
    model: rows.find((row) => row.generate?.ok)?.generate?.model || null,
    summary,
    rows
  };
  await writeFile(outFile, `${JSON.stringify(report, null, 2)}\n`, 'utf8');

  console.log('\n===== 汇总 =====');
  printTable(rows);
  console.log(JSON.stringify(summary, null, 2));
  console.log(`结果已写入 ${outFile}`);
  process.exitCode = summary.validationPassRate >= 0.9 && summary.truncatedCount === 0 ? 0 : 2;
}

main().catch((error) => {
  console.error(error.message || error);
  process.exitCode = 1;
});
