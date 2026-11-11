#!/usr/bin/env node
/**
 * P2 CI 门禁：读取最新 Schema 基线 + 应用烟测汇总，按策略判定是否放行。
 *
 * 用法：
 *   node docs/eval/ci-gate.mjs
 *   node docs/eval/ci-gate.mjs --results=... --apply=... --policy=...
 *
 * 默认只读已提交的结果文件，不调模型、不启动浏览器，适合 PR 快速门禁。
 */
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const resultsPath = args.get('results')
  ? path.resolve(args.get('results'))
  : path.join(here, 'p2-generation-baseline-results.json');
const applyPath = args.get('apply')
  ? path.resolve(args.get('apply'))
  : path.join(here, 'p2-apply-smoke-summary.json');
const policyPath = args.get('policy')
  ? path.resolve(args.get('policy'))
  : path.join(here, 'p2-gate-policy.json');
const outPath = args.get('out')
  ? path.resolve(args.get('out'))
  : path.join(here, 'p2-gate-report.json');

const policy = JSON.parse(await readFile(policyPath, 'utf8'));
const results = JSON.parse(await readFile(resultsPath, 'utf8'));
const apply = JSON.parse(await readFile(applyPath, 'utf8'));

const checks = [];
function check(code, ok, detail, severity = 'error') {
  checks.push({ code, ok, detail, severity });
}

const total = results.total || 0;
const passed = results.passed || 0;
const parseOk = (results.results || []).filter((item) =>
  (item.checks || []).some((c) => c.name === 'parseOk' && c.ok)).length;
const parseRate = total ? parseOk / total : 0;
const validationErrors = (results.results || []).reduce((sum, item) => {
  const errors = (item.checks || []).find((c) => c.name === 'errors');
  if (!errors) return sum;
  const match = /errors=(\d+)/.exec(errors.detail || '');
  return sum + (match ? Number(match[1]) : 0);
}, 0);
const latencies = (results.results || []).map((item) => item.latencyMs || 0).filter((n) => n > 0)
  .sort((a, b) => a - b);
const p95 = latencies.length
  ? latencies[Math.min(latencies.length - 1, Math.ceil(latencies.length * 0.95) - 1)]
  : 0;
const tokens = (results.results || []).map((item) => item.usage && item.usage.totalTokens)
  .filter((n) => typeof n === 'number' && n > 0);
const avgTokens = tokens.length ? Math.round(tokens.reduce((a, b) => a + b, 0) / tokens.length) : 0;
const applyPassed = apply.passed || 0;
const applyTotal = apply.total || 0;

check('SCHEMA_PASS', passed >= policy.minSchemaPass,
  `${passed}/${total} >= ${policy.minSchemaPass}`, 'error');
check('PARSE_OK_RATE', parseRate >= policy.minParseOkRate,
  `${(parseRate * 100).toFixed(1)}% >= ${(policy.minParseOkRate * 100).toFixed(1)}%`, 'error');
check('VALIDATION_ERRORS', validationErrors <= policy.maxValidationErrors,
  `${validationErrors} <= ${policy.maxValidationErrors}`, 'error');
check('APPLY_PASS', applyPassed >= policy.minApplyPass,
  `${applyPassed}/${applyTotal} >= ${policy.minApplyPass}`, 'error');
check('P95_LATENCY', p95 <= policy.maxP95LatencyMs,
  `${p95}ms <= ${policy.maxP95LatencyMs}ms`, 'warning');
check('AVG_TOKENS', avgTokens <= policy.maxAvgTokens,
  `${avgTokens} <= ${policy.maxAvgTokens}`, 'warning');

const failures = checks.filter((item) => !item.ok && item.severity === 'error');
const warnings = checks.filter((item) => !item.ok && item.severity !== 'error');
const report = {
  checkedAt: new Date().toISOString(),
  policy,
  metrics: {
    schemaPassed: passed,
    schemaTotal: total,
    parseOk,
    parseRate: Number(parseRate.toFixed(3)),
    validationErrors,
    applyPassed,
    applyTotal,
    p95LatencyMs: p95,
    avgTokens
  },
  checks,
  passed: failures.length === 0
};
await writeFile(outPath, JSON.stringify(report, null, 2), 'utf8');

console.log(`P2 GATE ${report.passed ? 'PASS' : 'FAIL'}`);
for (const item of checks) {
  console.log(`${item.ok ? 'PASS' : (item.severity === 'error' ? 'FAIL' : 'WARN')} ${item.code}: ${item.detail}`);
}
if (warnings.length) {
  console.log(`warnings=${warnings.length}`);
}
console.log('report=' + outPath);
process.exit(report.passed ? 0 : 1);
