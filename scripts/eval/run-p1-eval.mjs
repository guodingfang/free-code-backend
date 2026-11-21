#!/usr/bin/env node
/**
 * P1 检索评测运行器。
 *
 * 做的事：导入合成语料 → 触发向量化 → 按评测集逐条调用 /api/knowledge/search →
 * 计算 recall@5 / sectionMatchRate / fallbackRate → 输出 JSON 与终端汇总。
 *
 * 用法（先启动 free-knowledge，默认直连 8084）：
 *   node scripts/eval/run-p1-eval.mjs
 *   node scripts/eval/run-p1-eval.mjs --modes=keyword,hybrid
 *   node scripts/eval/run-p1-eval.mjs --base=http://localhost:8080 --token=<accessToken>
 *   node scripts/eval/run-p1-eval.mjs --purge          # 先删除 p1-eval 语料再重新导入
 *   node scripts/eval/run-p1-eval.mjs --no-import      # 复用已有语料，只跑检索
 *
 * 走网关时需要 --token；直连业务服务时默认用 X-User-Id / X-Username 模拟网关注入身份
 * （业务服务只信任这两个头，绝不要把本脚本暴露到公网）。
 *
 * 输出：scripts/eval/p1-baseline-results.json（不覆盖历史时请用 --out 指定文件名）。
 */
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { fixtures } from './p1-corpus-fixtures.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));

const args = new Map(
  process.argv.slice(2).map((item) => {
    const [key, ...rest] = item.replace(/^--/, '').split('=');
    return [key, rest.length ? rest.join('=') : 'true'];
  })
);

const base = (args.get('base') || 'http://localhost:8084').replace(/\/$/, '');
const token = args.get('token') || '';
const userId = args.get('user') || '1';
const username = args.get('username') || 'admin';
const modes = (args.get('modes') || 'keyword')
  .split(',')
  .map((item) => item.trim())
  .filter(Boolean);
const purge = args.has('purge');
const importCorpus = !args.has('no-import');
const outFile = path.resolve(here, args.get('out') || 'p1-baseline-results.json');
const pageSize = Number(args.get('page-size') || 5);

function headers() {
  const result = { 'Content-Type': 'application/json' };
  if (token) {
    result.Authorization = `Bearer ${token}`;
  } else {
    result['X-User-Id'] = userId;
    result['X-Username'] = username;
  }
  return result;
}

async function post(route, body) {
  const started = Date.now();
  const response = await fetch(`${base}${route}`, {
    method: 'POST',
    headers: headers(),
    body: JSON.stringify(body ?? {})
  });
  const text = await response.text();
  let payload;
  try {
    payload = text ? JSON.parse(text) : {};
  } catch {
    throw new Error(`${route} 返回非 JSON（HTTP ${response.status}）：${text.slice(0, 200)}`);
  }
  if (payload.code !== 0) {
    if (process.env.P1_EVAL_DEBUG) {
      console.error('请求体：', JSON.stringify(body));
      console.error('响应：', text.slice(0, 500));
    }
    throw new Error(`${route} 业务失败：code=${payload.code} message=${payload.message}`);
  }
  return { data: payload.data, latencyMs: Date.now() - started };
}

async function get(route) {
  const response = await fetch(`${base}${route}`, { headers: headers() });
  const text = await response.text();
  const payload = text ? JSON.parse(text) : {};
  if (payload.code !== 0) {
    throw new Error(`${route} 业务失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

async function listAllDocuments() {
  const all = [];
  let page = 1;
  for (;;) {
    const { data } = await post('/api/knowledge/documents/list', {
      page,
      pageSize: 100
    });
    all.push(...(data.list || []));
    if (all.length >= (data.total || 0) || !data.list?.length) {
      return all;
    }
    page += 1;
  }
}

async function syncCorpus() {
  const existing = await listAllDocuments();
  const byTitle = new Map(existing.map((doc) => [doc.title, doc]));

  if (purge) {
    const targets = existing.filter((doc) => fixtures.some((f) => f.title === doc.title));
    for (const doc of targets) {
      await post('/api/knowledge/documents/delete', { id: doc.id });
      byTitle.delete(doc.title);
    }
    console.log(`已删除 ${targets.length} 份旧语料文档`);
  }

  let imported = 0;
  let skipped = 0;
  for (const fixture of fixtures) {
    if (byTitle.has(fixture.title)) {
      skipped += 1;
      continue;
    }
    const { data } = await post('/api/knowledge/documents/import', fixture);
    imported += 1;
    console.log(`导入「${fixture.title}」→ documentId=${data.documentId} chunks=${data.chunkCount}`);
    byTitle.set(fixture.title, { id: data.documentId, title: fixture.title });
  }
  console.log(`语料同步完成：导入 ${imported} 份，复用 ${skipped} 份`);
}

async function ensureEmbedding() {
  const status = await get('/api/knowledge/embedding/status');
  console.log(
    `向量状态：enabled=${status.enabled} configured=${status.configured} ` +
      `embedded=${status.embedded}/${status.chunkTotal} pending=${status.pending} none=${status.none}`
  );
  if (!status.configured) {
    console.log('embedding 未配置，hybrid 将全部降级为 keyword');
    return status;
  }
  const { data } = await post('/api/knowledge/embedding/rebuild', {});
  console.log(
    `向量化完成：scanned=${data.scanned} embedded=${data.embedded} failed=${data.failed} ` +
      `latency=${data.latencyMs}ms${data.message ? ` message=${data.message}` : ''}`
  );
  return get('/api/knowledge/embedding/status');
}

function hitIsRelevant(hit, query) {
  const title = hit.documentTitle || '';
  const heading = hit.headingPath || '';
  const titleHit =
    !query.expectedDocuments?.length ||
    query.expectedDocuments.some((item) => title.includes(item));
  const headingHit =
    !query.expectedHeadings?.length ||
    query.expectedHeadings.some((item) => heading.includes(item));
  return titleHit && headingHit;
}

async function runQueries(queries, mode) {
  const rows = [];
  for (const query of queries) {
    const { data, latencyMs } = await post('/api/knowledge/search', {
      query: query.query,
      mode,
      filters: query.filters || {},
      page: 1,
      pageSize
    });
    const hits = data.list || [];
    const relevant = hits.filter((hit) => hitIsRelevant(hit, query));
    const firstRelevant = relevant[0];
    const sectionMatch = firstRelevant
      ? !query.expectedHeadings?.length ||
        query.expectedHeadings.some((item) => (firstRelevant.headingPath || '').includes(item))
      : false;
    rows.push({
      id: query.id,
      category: query.category,
      mode: data.mode || mode,
      fallback: Boolean(data.fallback),
      vectorUsed: Boolean(data.vectorUsed),
      total: data.total,
      latencyMs,
      top5: hits.map((hit) => ({
        documentTitle: hit.documentTitle,
        headingPath: hit.headingPath,
        score: hit.score
      })),
      relevantCount: relevant.length,
      recallAt5: relevant.length > 0,
      sectionMatch
    });
  }
  return rows;
}

function summarize(rows) {
  const count = rows.length || 1;
  return {
    queries: rows.length,
    recallAt5: Number((rows.filter((row) => row.recallAt5).length / count).toFixed(4)),
    sectionMatchRate: Number((rows.filter((row) => row.sectionMatch).length / count).toFixed(4)),
    fallbackRate: Number((rows.filter((row) => row.fallback).length / count).toFixed(4)),
    avgLatencyMs: Math.round(rows.reduce((sum, row) => sum + row.latencyMs, 0) / count),
    p95LatencyMs: percentile(rows.map((row) => row.latencyMs), 95)
  };
}

function percentile(values, p) {
  if (!values.length) {
    return 0;
  }
  const sorted = [...values].sort((a, b) => a - b);
  const index = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[index];
}

function printTable(rows) {
  const missed = rows.filter((row) => !row.recallAt5);
  console.log('ID   mode     fallback  rel  recall  section  ms    top1');
  for (const row of rows) {
    const top1 = row.top5[0]?.headingPath || row.top5[0]?.documentTitle || '-';
    console.log(
      `${row.id.padEnd(4)} ${row.mode.padEnd(8)} ${String(row.fallback).padEnd(9)} ` +
        `${String(row.relevantCount).padEnd(4)} ${String(row.recallAt5).padEnd(7)} ` +
        `${String(row.sectionMatch).padEnd(8)} ${String(row.latencyMs).padEnd(5)} ${top1}`
    );
  }
  if (missed.length) {
    console.log(`未命中（recall@5=0）：${missed.map((row) => row.id).join(', ')}`);
  }
}

async function main() {
  console.log(`目标：${base}`);
  if (importCorpus) {
    await syncCorpus();
  }
  const embedding = await ensureEmbedding();

  const evaluation = JSON.parse(
    await readFile(path.join(here, 'p1-retrieval-queries.json'), 'utf8')
  );
  const report = {
    generatedAt: new Date().toISOString(),
    base,
    embedding: {
      enabled: embedding.enabled,
      configured: embedding.configured,
      model: embedding.model,
      dimension: embedding.dimension,
      embedded: embedding.embedded,
      chunkTotal: embedding.chunkTotal
    },
    modes: {}
  };

  let hasFailure = false;
  for (const mode of modes) {
    const rows = await runQueries(evaluation.queries, mode);
    const summary = summarize(rows);
    report.modes[mode] = { summary, rows };
    console.log(`\n===== mode=${mode} =====`);
    printTable(rows);
    console.log(
      `recall@5=${summary.recallAt5} sectionMatchRate=${summary.sectionMatchRate} ` +
        `fallbackRate=${summary.fallbackRate} avg=${summary.avgLatencyMs}ms p95=${summary.p95LatencyMs}ms`
    );
    hasFailure ||= summary.recallAt5 < 0.8;
  }

  await writeFile(outFile, `${JSON.stringify(report, null, 2)}\n`, 'utf8');
  console.log(`\n结果已写入 ${outFile}`);
  process.exitCode = hasFailure ? 2 : 0;
}

main().catch((error) => {
  console.error(error.message || error);
  process.exitCode = 1;
});
