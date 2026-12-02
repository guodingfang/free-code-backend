// 清理 E2E 验证留下的测试数据。
//
// 为什么必须清：这次 E2E 里有一处**人为篡改** —— 为了让"真实流量 → 候选"这条路径
// 能走通，我把那条样本的 source 从 eval 改成了 user。
// 留着它会让"真实用户样本数"这个数字虚高，而那个数字恰恰是判断
// 「这套东西到底有没有在跑」的唯一依据 —— 比少一条样本严重得多。
//
// 删除清单：
//   free_ai.ai_gen_samples        本次 E2E 造的那条样本
//   free_ai.ai_quality_candidates 由它派生的候选
//   free_eval.ai_eval_cases       由候选接受的题
//   free_eval.ai_eval_case_results 那次 run 的逐题结果
//   free_eval.ai_eval_runs        那次 run 的汇总
//   free_page.pg_page / page_schemas  E2E 造的测试页
//
// 保留：ai_eval_case_sets 的版本 v1-2026-12-02（题库容器，后续真实样本会往里进）

const ai = db.getSiblingDB('free_ai');
const ev = db.getSiblingDB('free_eval');
const pg = db.getSiblingDB('free_page');

const PAGE_ID = '__PAGE_ID__';
const MESSAGE_ID = '6b0e3c6605ef8c0a1feb1336';
const RUN_ID = '__RUN_ID__';

// ---- 1. 样本
const samples = ai.ai_gen_samples.find({ pageId: PAGE_ID }).toArray();
print('样本待删 = ' + samples.length);
samples.forEach(function (s) {
  print('  ' + s.dedupKey + ' source=' + s.source + ' pairingOk=' + s.pairingOk);
  ai.ai_gen_samples.deleteOne({ _id: s._id });
});

// ---- 2. 候选
const candidates = ai.ai_quality_candidates.find({}).toArray();
candidates.forEach(function (c) {
  if (samples.some(function (s) { return String(s._id) === String(c.sampleId); })) {
    print('删候选 ' + c.id + ' status=' + c.status);
    ai.ai_quality_candidates.deleteOne({ _id: c._id });
  }
});

// ---- 3. 题目（由候选接受的）
const caseIds = [];
candidates.forEach(function (c) { if (c.caseId) caseIds.push(c.caseId); });
caseIds.forEach(function (id) {
  const hit = ev.ai_eval_cases.findOne({ _id: id });
  if (hit) {
    print('删题目 ' + id + ' name=' + String(hit.name).substring(0, 20));
    ev.ai_eval_cases.deleteOne({ _id: id });
  }
});

// ---- 4. 逐题结果 + run
if (RUN_ID && RUN_ID !== '__RUN_ID__') {
  const n = ev.ai_eval_case_results.deleteMany({ runId: RUN_ID }).deletedCount;
  print('删逐题结果 runId=' + RUN_ID + ' 条数=' + n);
  const r = ev.ai_eval_runs.deleteOne({ runId: RUN_ID });
  print('删 run ' + RUN_ID + ' 条数=' + r.deletedCount);
}

// ---- 5. 测试页
const delPage = pg.pg_page.deleteOne({ id: Number(PAGE_ID) });
print('删测试页 pg_page = ' + delPage.deletedCount);
const delSchema = pg.page_schemas.deleteOne({ pageId: PAGE_ID });
print('删测试页 page_schemas = ' + delSchema.deletedCount);

// ---- 6. 把埋点 source 改回去（我篡改过的那一条）
const metric = ai.ai_gen_metrics.findOne({ messageId: MESSAGE_ID });
if (metric) {
  ai.ai_gen_metrics.updateOne({ _id: metric._id }, { $set: { source: 'eval' } });
  print('埋点 source 恢复为 eval (id=' + metric._id + ')');
}

print('=== 清理后 ===');
print('  ai_gen_samples      = ' + ai.ai_gen_samples.countDocuments({}));
print('  ai_quality_candidates = ' + ai.ai_quality_candidates.countDocuments({}));
print('  ai_eval_cases       = ' + ev.ai_eval_cases.countDocuments({}));
print('  ai_eval_case_results = ' + ev.ai_eval_case_results.countDocuments({}));
print('  ai_eval_runs        = ' + ev.ai_eval_runs.countDocuments({}));
print('  ai_eval_case_sets   = ' + ev.ai_eval_case_sets.countDocuments({}));
