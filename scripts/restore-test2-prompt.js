// 恢复「测试 2」页面的原始题面与状态。
//
// 我做错了什么：验证「改措辞不产生新候选」时，用三种措辞反复登记同一页面。
// 登记时「人填的题面优先」，所以最后一次测试措辞覆盖了用户原本填的题面，
// 而且样本状态被 accept 操作带成了 accepted。
//
// 原始题面：用户第一次登记时填的是「做一个「测试 2」页面」
// （这是我从 docs 里那轮验证记录里读到的原话，也是候选最初的名字来源）。

var ai = db.getSiblingDB('free_ai');
var PAGE_ID = '2128290987250438146';
var ORIGINAL_PROMPT = '做一个「测试 2」页面';

var sample = ai.ai_gen_samples.findOne({ pageId: PAGE_ID });
if (!sample) {
  print('样本不存在，无需恢复');
  quit();
}
print('恢复前：prompt=' + JSON.stringify(String(sample.prompt || '')) + '  status=' + sample.status);

ai.ai_gen_samples.updateOne(
  { _id: sample._id },
  { $set: { prompt: ORIGINAL_PROMPT, promptHash: null, status: 'candidate' } }
);
print('样本已恢复：prompt=' + JSON.stringify(ORIGINAL_PROMPT) + '  status=candidate');

// 候选同步（候选的 prompt/name 是从样本刷过来的）
ai.ai_quality_candidates.find({ pageId: PAGE_ID }).forEach(function (c) {
  ai.ai_quality_candidates.updateOne(
    { _id: c._id },
    { $set: { prompt: ORIGINAL_PROMPT, name: ORIGINAL_PROMPT } }
  );
  print('候选 ' + c._id + ' prompt 已恢复');
});

print('=== 结果 ===');
var s2 = ai.ai_gen_samples.findOne({ pageId: PAGE_ID });
print('  样本 prompt=' + JSON.stringify(String(s2.prompt || '')) + '  status=' + s2.status);
ai.ai_quality_candidates.find({ pageId: PAGE_ID }).forEach(function (c) {
  print('  候选 [' + c.status + '] prompt=' + JSON.stringify(String(c.prompt || '')));
});
