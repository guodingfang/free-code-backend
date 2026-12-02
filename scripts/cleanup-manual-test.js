// 清理我为验证「登记为考题 + 指定版本入库」造的测试数据。
//
// 必须回滚的三件事：
//   1. 我把前端登记的真实候选 6b0faffe（「营收总览」）accept 进了测试版 v2，
//      要退回 candidate 状态，并删掉它产生的题
//   2. 我删掉测试版 v2（我造的，含一道题）
//   3. 我重新登记了页面 2122590711893897217，**覆盖了前端原本填的需求原文** ——
//      原文已无法恢复，只能把这条恢复到 observed 并清掉 prompt，
//      让人重新登记一次（留着错的 prompt 更糟：它会被当成真的题面）

var ai = db.getSiblingDB('free_ai');
var ev = db.getSiblingDB('free_eval');

// ---- 1. 前端那条真实候选退回 candidate
var real = ai.ai_quality_candidates.findOne({ _id: ObjectId('6b0faffe446fb22404f91387') });
if (real) {
  print('回退候选 ' + real._id + ' accepted -> candidate（caseId=' + real.caseId + '）');
  print('  保留 prompt=' + JSON.stringify(String(real.prompt || '')));
  ai.ai_quality_candidates.updateOne(
    { _id: real._id },
    { $set: { status: 'candidate', caseId: null, decidedAt: null, decidedBy: null } }
  );
  // 它派生自的样本也要退回
  ai.ai_gen_samples.updateOne(
    { _id: ObjectId('6b0fadb8446fb22404f91386') },
    { $set: { status: 'candidate' } }
  );
  print('  样本 6b0fadb8446fb22404f91386 status -> candidate');
}

// ---- 2. 删掉它被我 accept 产生的题（在 v2 里）
var caseId = real ? real.caseId : null;
if (caseId) {
  var removed = ev.ai_eval_cases.deleteOne({ _id: caseId });
  print('删测试题 ' + caseId + ' = ' + removed.deletedCount);
}

// ---- 3. 删掉我造的候选 + 把它派生的样本恢复
var mine = ai.ai_quality_candidates.findOne({ _id: ObjectId('6b0fb5f2360c5a64fbb0d4c3') });
if (mine) {
  ai.ai_quality_candidates.deleteOne({ _id: mine._id });
  print('删我造的候选 ' + mine._id);
}
ai.ai_gen_samples.updateOne(
  { _id: ObjectId('6b0fadaa446fb22404f91385') },
  {
    $set: {
      status: 'observed',
      candidateId: null,
      // prompt 是我编的，留着会变成一道假题面。清空，等人重新登记。
      prompt: null,
      promptHash: null
    }
  }
);
print('样本 6b0fadaa446fb22404f91385 -> observed，prompt 已清空（等我方重新登记）');

// ---- 4. 删测试版 v2
var v2 = ev.ai_eval_case_sets.findOne({ version: 'v2-2026-12-02' });
if (v2) {
  var n = ev.ai_eval_cases.deleteMany({ setVersion: 'v2-2026-12-02' }).deletedCount;
  ev.ai_eval_case_sets.deleteOne({ _id: v2._id });
  print('删测试版 v2-2026-12-02（含 ' + n + ' 道题）');
}

print('=== 清理后 ===');
print('  case sets = ' + ev.ai_eval_case_sets.countDocuments({}));
ev.ai_eval_case_sets.find({}).forEach(function (s) {
  print('    ' + s.version + ' active=' + s.active + ' caseCount=' + s.caseCount);
});
print('  cases     = ' + ev.ai_eval_cases.countDocuments({}));
print('  samples   = ' + ai.ai_gen_samples.countDocuments({}));
ai.ai_gen_samples.find({}).forEach(function (s) {
  print('    pageId=' + s.pageId + ' status=' + s.status
        + ' prompt=' + JSON.stringify(String(s.prompt || '')));
});
print('  candidates = ' + ai.ai_quality_candidates.countDocuments({}));
ai.ai_quality_candidates.find({}).forEach(function (c) {
  print('    ' + c._id + ' status=' + c.status + ' prompt=' + JSON.stringify(String(c.prompt || '')));
});
