// 清掉我在早前验证里造的测试题「做一个「Agent对比测试页-1794900036」页面」。
//
// 它是我用造的测试页面 accept 进题库的，不是人真正认可的题。
// 留着会让题库里有一道假题：它没有对应页面（pageId 悬空），
// 也无法被"一个页面最多一道题"的判重覆盖到 —— 因为连页面都定位不了。
//
// 顺带把它那条 accepted 候选也删掉（同一次测试的产物）。

var ev = db.getSiblingDB('free_eval');
var ai = db.getSiblingDB('free_ai');

var CASE_ID = 'C-1796196311988';
var CANDIDATE_ID = '6b0fbef5360c5a64fbb0d4c4';

var c = ev.ai_eval_cases.findOne({ _id: CASE_ID });
if (c) {
  print('删测试题 ' + CASE_ID + '  name=' + String(c.name || '').slice(0, 40));
  ev.ai_eval_cases.deleteOne({ _id: CASE_ID });
  // 该题如果有逐题结果也一并清（它们是同一批测试产生的）
  var results = ev.ai_eval_case_results.deleteMany({ caseId: CASE_ID });
  print('  连带删逐题结果 ' + results.deletedCount + ' 条');
} else {
  print('题目不存在（可能已删）');
}

var cand = ai.ai_quality_candidates.findOne({ _id: ObjectId(CANDIDATE_ID) });
if (cand) {
  ai.ai_quality_candidates.deleteOne({ _id: cand._id });
  print('删测试候选 ' + CANDIDATE_ID);
}

// caseCount 同步
ev.ai_eval_case_sets.find({}).forEach(function (set) {
  var n = ev.ai_eval_cases.countDocuments({ setVersion: set.version });
  ev.ai_eval_case_sets.updateOne({ _id: set._id }, { $set: { caseCount: n } });
  print('版本 ' + set.version + ' caseCount -> ' + n);
});

print('=== 最终状态 ===');
print('题库题目 = ' + ev.ai_eval_cases.countDocuments({}));
print('候选 = ' + ai.ai_quality_candidates.countDocuments({}));
ai.ai_quality_candidates.find({}).forEach(function (x) {
  print('  [' + x.status + '] pageId=' + (x.pageId || '(无)')
        + '  ' + JSON.stringify(String(x.prompt || '').slice(0, 30)));
});
print('样本 = ' + ai.ai_gen_samples.countDocuments({}));
ai.ai_gen_samples.find({}).forEach(function (s) {
  print('  pageId=' + s.pageId + '  hasAiDraft=' + (s.aiFactsJson ? 'YES' : 'NO')
        + '  ' + JSON.stringify(String(s.prompt || '').slice(0, 30)));
});
