/**
 * 评测数据迁移：free_ai → free_eval（B 方案）
 *
 * 只迁**评测自有**的集合。生成域的两张表刻意不迁：
 *   ai_gen_metrics   每次生成的埋点，产品看板在用，写方是 free-ai
 *   ai_gen_variants  prompt 变体，生成链路会注入
 * 迁走它们会让 free-ai 的生成链路断掉数据来源。
 *
 * 用法（mongosh，源库与目标库在同一个 mongod 实例里）：
 *   docker exec -i free-mongodb mongosh --quiet free_ai < scripts/migrate-eval-data.js
 *
 * 幂等：目标集合已存在同 _id 的记录会被跳过（用 replaceOne upsert 保证重复执行结果一致）。
 * 安全：**不删除源库数据**。先双写/双读观察一段，确认无误再手工清理 free_ai 里的旧集合。
 */

const SOURCE_DB = 'free_ai';
const TARGET_DB = 'free_eval';

const COLLECTIONS = [
  'ai_eval_case_sets',
  'ai_eval_policy',
  'ai_eval_capability_rules',
  'ai_eval_runs',
  'ai_eval_run_tasks',
  'ai_eval_baselines',
  'ai_eval_baseline_approvals',
];

const source = db.getSiblingDB(SOURCE_DB);
const target = db.getSiblingDB(TARGET_DB);

print(`迁移 ${SOURCE_DB} → ${TARGET_DB}`);
print('');

let totalRead = 0;
let totalWritten = 0;

for (const name of COLLECTIONS) {
  if (!source.getCollectionNames().includes(name)) {
    print(`  ${name.padEnd(30)} 源库没有这个集合，跳过`);
    continue;
  }
  const docs = source.getCollection(name).find({}).toArray();
  if (docs.length === 0) {
    print(`  ${name.padEnd(30)} 源库为空`);
    continue;
  }
  const dest = target.getCollection(name);
  let written = 0;
  for (const doc of docs) {
    // upsert by _id：重复执行不会产生重复数据，也不会覆盖目标侧的新写入
    const result = dest.replaceOne({ _id: doc._id }, doc, { upsert: true });
    written += result.upsertedCount + result.modifiedCount;
  }
  totalRead += docs.length;
  totalWritten += written;
  print(`  ${name.padEnd(30)} 读 ${String(docs.length).padStart(4)} 条，写入/更新 ${String(written).padStart(4)} 条`);
}

print('');
print(`合计：读 ${totalRead} 条，写入/更新 ${totalWritten} 条`);
print('');

// 迁完立刻核对：逐集合对比条数，任何不一致都要当场看见
print('核对（源 / 目标）：');
let mismatch = 0;
for (const name of COLLECTIONS) {
  if (!source.getCollectionNames().includes(name)) {
    continue;
  }
  const fromCount = source.getCollection(name).countDocuments({});
  const toCount = target.getCollection(name).countDocuments({});
  const ok = fromCount === toCount;
  if (!ok) {
    mismatch++;
  }
  print(`  ${name.padEnd(30)} ${String(fromCount).padStart(4)} / ${String(toCount).padStart(4)} ${ok ? 'OK' : '❌ 不一致'}`);
}
print('');
if (mismatch === 0) {
  print('✓ 全部一致。源库数据未删除，确认看板正常后再手工清理 free_ai 里的旧集合。');
} else {
  print(`✗ ${mismatch} 个集合条数不一致，先别切流。`);
}
