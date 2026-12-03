// 造一个「回调失败留下的孤儿候选」，用来验证 reset 接口的成功路径。
//
// 真实故障形态：
//   free-eval 删题 → 回调 free-ai 失败（token 未配 / 服务不可用）
//   → 候选仍是 accepted + 挂着已不存在的 caseId
//   → 该页面被永久锁死
//
// 正常环境造不出这个状态（删题会自动解绑），所以手工构造一条，
// 验证完立刻还原。

var ai = db.getSiblingDB('free_ai');

var CANDIDATE_ID = '__CANDIDATE_ID__';
var FAKE_CASE_ID = 'C-ORPHAN-E2E-NOT-EXIST';

var c = ai.ai_quality_candidates.findOne({ _id: ObjectId(CANDIDATE_ID) });
if (!c) {
  print('NO_CANDIDATE');
  quit(1);
}
print('构造前: status=' + c.status + ' caseId=' + (c.caseId || 'null') + ' pageId=' + c.pageId);

ai.ai_quality_candidates.updateOne(
  { _id: c._id },
  {
    $set: {
      status: 'accepted',
      caseId: FAKE_CASE_ID,
      decidedAt: new Date(),
      decidedBy: 'orphan-simulation'
    }
  }
);
var after = ai.ai_quality_candidates.findOne({ _id: c._id });
print('构造后: status=' + after.status + ' caseId=' + after.caseId);
print('（这是一个指向不存在题目的孤儿候选，模拟回调失败）');
