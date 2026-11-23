#!/usr/bin/env node
/**
 * 把仓库里的题库文件导入数据库，让它成为「当前生效的评测用例」。
 *
 * 为什么需要这个脚本：
 *   评测执行器默认从接口读取用例（`GET /api/ai/eval/cases/active`），
 *   所以**只改 `p2-generation-golden-set.json` 是不生效的** —— 库里还是旧题。
 *   这个脚本把「改文件 → 入库」补成一条命令。
 *
 * 用法：
 *   node scripts/eval/import-cases.mjs                 用文件里的 version 覆盖导入并生效
 *   node scripts/eval/import-cases.mjs --bump           自动把 version 改成今天日期（推荐）
 *   node scripts/eval/import-cases.mjs --dry-run        只校验，不入库
 *   node scripts/eval/import-cases.mjs --file=其他.json
 *
 * 凭据只从环境变量读：
 *   FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD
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
const filePath = args.get('file')
  ? path.resolve(process.cwd(), args.get('file'))
  : path.join(here, 'p2-generation-golden-set.json');
const dryRun = args.get('dry-run') === 'true';
const bump = args.get('bump') === 'true';

/**
 * 校验题目本身是否可用。
 *
 * 为什么值得校验：这些题是评测的判定标准，写错一条会让整轮评测的结论失真
 * （比如漏了 requiredTypes，该失败的用例会误判通过）。导入前拦住比事后排查便宜。
 */
function validate(set) {
  const errors = [];
  const warnings = [];
  if (!set || typeof set !== 'object') {
    return { errors: ['文件内容不是 JSON 对象'], warnings };
  }
  if (!set.version) {
    errors.push('缺少 version');
  }
  const samples = set.samples;
  if (!Array.isArray(samples) || !samples.length) {
    errors.push('samples 必须是非空数组');
    return { errors, warnings };
  }

  const seen = new Set();
  samples.forEach((sample, index) => {
    const where = `第 ${index + 1} 条（${sample && sample.id ? sample.id : '无 id'}）`;
    if (!sample || typeof sample !== 'object') {
      errors.push(`${where}: 不是对象`);
      return;
    }
    if (!sample.id) {
      errors.push(`${where}: 缺少 id`);
    } else if (seen.has(sample.id)) {
      errors.push(`${where}: id 重复`);
    } else {
      seen.add(sample.id);
    }
    // 需求原文是喂给模型的唯一输入，空了就测不出任何东西
    if (!sample.prompt || !String(sample.prompt).trim()) {
      errors.push(`${where}: prompt（需求原文）为空`);
    }
    if (!sample.expect || typeof sample.expect !== 'object') {
      errors.push(`${where}: 缺少 expect（断言）`);
      return;
    }
    const expect = sample.expect;
    // 一条断言都没有 = 只要生成出来就算过，这种题没有判别力
    const assertionKeys = Object.keys(expect).filter((key) => key !== 'scene' && key !== 'category');
    if (!assertionKeys.length) {
      errors.push(`${where}: expect 里没有任何断言`);
    }
    if (expect.maxErrors == null) {
      warnings.push(`${where}: 未设 maxErrors，默认按 0 处理`);
    }
    if (sample.scene === 'page_modify' && !sample.basePageId) {
      errors.push(`${where}: scene=page_modify 但缺少 basePageId`);
    }
  });
  return { errors, warnings };
}

async function login() {
  const user = process.env.FREE_AGENT_TEST_USER;
  const password = process.env.FREE_AGENT_TEST_PASSWORD;
  if (!user || !password) {
    throw new Error('需要 FREE_AGENT_TEST_USER / FREE_AGENT_TEST_PASSWORD 换取 token');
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

function todayVersion() {
  const d = new Date();
  const pad = (n) => String(n).padStart(2, '0');
  return `p2-${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

async function main() {
  const raw = await readFile(filePath, 'utf8');
  const set = JSON.parse(raw);

  console.log(`文件: ${filePath}`);
  console.log(`版本: ${set.version}  |  题目数: ${(set.samples || []).length}`);

  const { errors, warnings } = validate(set);
  for (const w of warnings) {
    console.log(`  ⚠️  ${w}`);
  }
  if (errors.length) {
    console.error('\n校验未通过，未导入：');
    for (const e of errors) {
      console.error(`  ❌ ${e}`);
    }
    process.exit(2);
  }
  console.log('  校验通过');

  if (bump) {
    const next = todayVersion();
    if (next !== set.version) {
      console.log(`  版本号 ${set.version} → ${next}（历史成绩可按版本追溯）`);
      set.version = next;
    }
  }

  if (dryRun) {
    console.log('\n--dry-run：未入库');
    return;
  }

  const token = await login();
  const response = await fetch(`${gateway}/api/ai/eval/cases/import?activate=true`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify(set),
    signal: AbortSignal.timeout(60000)
  });
  const body = await response.json();
  if (body.code !== 0) {
    console.error(`\n导入失败：code=${body.code} ${body.message}`);
    process.exit(1);
  }
  const data = body.data || {};
  console.log(`\n✅ 已导入并生效`);
  console.log(`   版本 ${data.version}  |  ${data.sampleCount} 条  |  ${data.created ? '新建' : '覆盖原有版本'}`);
  console.log('\n下一步：跑评测让新题产生成绩（约 15 分钟）');
  console.log('   node scripts/eval/run-p2-generation-eval.mjs');
}

main().catch((error) => {
  console.error('IMPORT CASES ERROR', error.message);
  process.exit(1);
});
