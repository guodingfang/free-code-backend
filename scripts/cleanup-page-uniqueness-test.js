// 清理我为验证「一个页面最多一道题」造的测试数据。
//
// 我做的操作：
//   1. 把候选 6b10bfb89af1526fe562c915 accept 进了题库（caseId=C-1796262384057）
//   2. 用三种不同措辞反复登记同一页面，验证都能复用同一候选
//   3. 造了一句测试题面「再登记一次试试」—— 但被 already_in_library 挡住了，没落库
//
// 要回滚 1：那道题是我为了测"已在题库会被拒"而 accept 的，不是人真正认可的题。
// 留着它会让题库里多一道测试题，而且那个页面会被永久锁住（无法重新登记）。
//
// 保留 2 的结论：d 数据上确实只复用了一条候选（这是修复生效的证据）。

var ai = db.getSiblingDB('free_ai');
var ev = db.getSiblingDB('free_eval');

var CASE_ID = 'C-1796262384057';
var CANDIDATE_ID = '6b10bfb89af1526fe562c915';
var PAGE_ID = '2128290987250438146';

print('=== 清理前 ===');
print('  题库题目数 = ' + ev.ai_eval_cases.countDocuments({}));
var c = ev.ai_eval_cases.findOne({ _id: CASE_ID });
if (c) {
  print('  待删题目：' + c._id + '  name=' + String(c.name || '').slice(0, 40));
}

// 1) 删掉我 accept 的那道题
if (c) {
  ev.ai_eval_cases.deleteOne({ _id: CASE_ID });
  print('  已删题 ' + CASE_ID);
}

// 2) 候选撤回 candidate 状态，解除页面的锁定
var cand = ai.ai_quality_candidates.findOne({ _id: ObjectId(CANDIDATE_ID) });
if (cand) {
  ai.ai_quality_candidates.updateOne(
    { _id: cand._id },
    { $set: { status: 'candidate', caseId: null, decidedAt: null, decidedBy: null } }
  );
  print('  候选 ' + CANDIDATE_ID + ' 已撤回 candidate（caseId 清空）');
}

// 3) 样本状态也退回 candidate
var s = ai.ai_gen_samples.findOne({ pageId: PAGE_ID });
if (s) {
  print('  样本 prompt = ' + JSON.stringify(String(s.prompt || '')));
  print('  样本 status = ' + s.status);
}

// 4) 题库版本的 caseCount 同步
ev.ai_eval_case_sets.find({}).forEach(function (set) {
  var n = ev.ai_eval_cases.countDocuments({ setVersion: set.version });
  ev.ai_eval_case_sets.updateOne({ _id: set._id }, { $set: { caseCount: n } });
  print('  版本 ' + set.version + ' caseCount -> ' + n);
});

print('=== 清理后 ===');
print('  题库题目数 = ' + ev.ai_eval_cases.countDocuments({}));
print('  候选：');
ai.ai_quality_candidates.find({}).forEach(function (x) {
  print('    [' + x.status + '] pageId=' + (x.pageId || '(无)')
        + '  caseId=' + (x.caseId || 'null'));
});
