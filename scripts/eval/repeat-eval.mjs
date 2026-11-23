#!/usr/bin/env node
/**
 * 多轮评测：同一个配置跑 N 次，看**每条用例的稳定性**，而不是单次的通过率。
 *
 * 为什么需要：单次 11 条用例的通过率波动很大 —— 实测同一份代码两次跑出 9/11 与 7/11，
 * 失败用例还不一样（一次 G01/G03，另一次 G02/G06/G08）。只看一次的数字，
 * 会把模型随机性当成"改好了 / 改坏了"。
 *
 * 做法：每轮用 `--publish=false --save-baseline=false` 调用主执行器（不污染库与基线），
 * 汇总出「每条用例 N 轮里过了几次」，flip 率高的用例说明判定本身不稳定。
 *
 * 用法：
 *   node scripts/eval/repeat-eval.mjs --times=3                    全量 11 条 × 3 轮
 *   node scripts/eval/repeat-eval.mjs --times=3 --only=P2-G11      只测一条
 *   node scripts/eval/repeat-eval.mjs --times=2 --limit=5          只测前 5 条
 *
 * 成本：token 消耗 × times，全量一轮约 15 分钟，3 轮约 45 分钟。
 */

import { spawnSync } from 'node:child_process';
import { readFile, rm } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const runner = path.join(here, 'run-p2-generation-eval.mjs');

const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const times = Math.max(2, Math.min(Number(args.get('times') || 3), 10));
// 把这些参数原样转发给主执行器（其余参数如 --repeat/--times 由本脚本消费）
const FORWARD = ['only', 'limit', 'target', 'gateway', 'ai', 'token', 'timeout',
  'drift-threshold', 'dump-dir', 'drift'];
const forwarded = [];
for (const key of FORWARD) {
  if (args.has(key)) {
    forwarded.push(`--${key}=${args.get(key)}`);
  }
}

const rounds = [];
for (let round = 1; round <= times; round++) {
  const outFile = path.join(os.tmpdir(), `repeat-eval-round-${round}-${process.pid}.json`);
  console.log(`\n══════ 第 ${round}/${times} 轮 ══════`);
  const result = spawnSync(process.execPath, [
    runner,
    '--publish=false',
    '--save-baseline=false',
    `--out=${outFile}`,
    ...forwarded
  ], { stdio: 'inherit' });

  if (result.status !== 0 && result.status !== 2) {
    // 2 是「有用例没通过」，属于正常结果；其他退出码才是真的跑挂了
    console.error(`第 ${round} 轮异常退出 code=${result.status}，中止`);
    process.exit(1);
  }
  try {
    rounds.push(JSON.parse(await readFile(outFile, 'utf8')));
  } catch (error) {
    console.error(`第 ${round} 轮结果读不出来（${error.message}），中止`);
    process.exit(1);
  }
  await rm(outFile, { force: true });
}

// ---------------- 汇总 ----------------
const byCase = new Map();
for (const round of rounds) {
  for (const item of round.results || []) {
    if (!byCase.has(item.id)) {
      byCase.set(item.id, { name: item.name, pass: 0, total: 0, codes: new Map() });
    }
    const slot = byCase.get(item.id);
    slot.total += 1;
    if (item.passed) {
      slot.pass += 1;
    }
    const validation = item.validation || {};
    for (const issue of [...(validation.errors || []), ...(validation.warnings || [])]) {
      if (issue && issue.code) {
        slot.codes.set(issue.code, (slot.codes.get(issue.code) || 0) + 1);
      }
    }
  }
}

console.log(`\n══════ ${times} 轮汇总 ══════`);
console.log('用例'.padEnd(10) + '名称'.padEnd(22) + '通过'.padEnd(10) + '告警码');
let flaky = 0;
let alwaysFail = 0;
for (const [id, slot] of byCase) {
  const part = slot.pass === slot.total ? '全过' : (slot.pass === 0 ? '全败' : '**不稳定**');
  if (slot.pass > 0 && slot.pass < slot.total) {
    flaky += 1;
  }
  if (slot.pass === 0) {
    alwaysFail += 1;
  }
  const codes = [...slot.codes.entries()].map(([code, n]) => `${code}x${n}`).join(',') || '-';
  console.log(String(id).padEnd(10) + String(slot.name || '').slice(0, 20).padEnd(22)
    + `${slot.pass}/${slot.total}`.padEnd(10) + codes
    + (part === '**不稳定**' ? '   ← 不稳定' : ''));
}

const roundSummary = rounds.map((round, index) => `第${index + 1}轮 ${round.passed}/${round.total}`);
console.log(`\n各轮通过：${roundSummary.join('  |  ')}`);
const passCounts = rounds.map((round) => round.passed);
const spread = Math.max(...passCounts) - Math.min(...passCounts);
console.log(`通过数区间：${Math.min(...passCounts)} ~ ${Math.max(...passCounts)}（波动 ${spread}）`);
console.log(`不稳定用例：${flaky} 条，全败用例：${alwaysFail} 条`);

const allCodes = new Map();
for (const round of rounds) {
  for (const item of round.results || []) {
    const validation = item.validation || {};
    for (const issue of [...(validation.errors || []), ...(validation.warnings || [])]) {
      if (issue && issue.code) {
        allCodes.set(issue.code, (allCodes.get(issue.code) || 0) + 1);
      }
    }
  }
}
if (allCodes.size) {
  console.log(`\n${times} 轮累计告警码：`
    + [...allCodes.entries()].sort((a, b) => b[1] - a[1])
      .map(([code, n]) => `${code}x${n}`).join(', '));
  console.log('（这个合计值比单次通过率稳定得多，判断改进应主要看它）');
}

if (spread >= 2) {
  console.log(`\n⚠️ 波动 ${spread} 条：单次运行不足以判断改进，请以多轮合计与「不稳定用例」为准。`);
}
