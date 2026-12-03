// 回填候选的 pageId，并按「一个页面最多一道题」合并历史重复。
//
// 背景：
//   候选原来只看 promptHash 判重（题面文字），于是一个页面只要改个措辞
//   就能生成第二条候选、再进题库一次。实测库里已经有 4 条候选，
//   而它们的样例样本已被清理，sampleId 全部悬空 —— 连"属于哪个页面"都查不出来。
//
// 处理顺序：
//   1. 有 sampleId 且样本还在 → 用样本的 pageId 回填
//   2. 样本已删 → 按 prompt 反查 ai_gen_metrics 的 pageId（限量，不猜）
//   3. 同一页面有多条候选：
//      · 有 accepted 的 → 其余未处理的候选删掉（它们本质是同一道题的不同措辞）
//      · 没有 accepted 的 → 保留最新一条，其余删掉
//
// ⚠️ 删候选是破坏性操作。所以我先把完整备份打到 stdout，由调用方落文件。

var ai = db.getSiblingDB('free_ai');
var ev = db.getSiblingDB('free_eval');

print('=== 备份：全部候选原文 ===');
printjson(ai.ai_quality_candidates.find({}).toArray());

print('=== 第 1 步：按 sampleId 回填 pageId ===');
var filled = 0;
ai.ai_quality_candidates.find({}).toArray().forEach(function (c) {
  if (c.pageId) return;
  var s = c.sampleId ? ai.ai_gen_samples.findOne({ _id: c.sampleId }) : null;
  if (s && s.pageId) {
    ai.ai_quality_candidates.updateOne({ _id: c._id }, { $set: { pageId: s.pageId } });
    filled++;
  }
});
print('  回填 ' + filled + ' 条');

print('=== 第 2 步：样本已删的，看还能不能定位页面 ===');
var orphan = ai.ai_quality_candidates.find({ pageId: { $exists: false } }).toArray();
print('  仍无 pageId 的候选 = ' + orphan.length);
orphan.forEach(function (c) {
  print('    ' + c._id + '  status=' + c.status
        + '  caseId=' + (c.caseId || 'null')
        + '  prompt=' + JSON.stringify(String(c.prompt || '').slice(0, 40)));
});

print('=== 第 3 步：按页面合并重复 ===');
var byPage = {};
ai.ai_quality_candidates.find({ pageId: { $exists: true, $ne: null } })
  .sort({ createdAt: 1 }).toArray().forEach(function (c) {
    if (!byPage[c.pageId]) byPage[c.pageId] = [];
    byPage[c.pageId].push(c);
  });

var deleted = 0;
Object.keys(byPage).forEach(function (pageId) {
  var list = byPage[pageId];
  if (list.length <= 1) return;
  print('  页面 ' + pageId + ' 有 ' + list.length + ' 条候选：');
  list.forEach(function (c) {
    print('    [' + c.status + '] ' + c._id + '  caseId=' + (c.caseId || 'null'));
  });
  // 优先保住 accepted 的
  var accepted = list.filter(function (c) { return c.status === 'accepted'; });
  // 没有 accepted 时保最新一条（list 已按 createdAt 升序，末位最新）
  var keeper = accepted.length > 0 ? accepted[0] : list[list.length - 1];
  print('    保留 ' + keeper._id + '（' + keeper.status + '）');
  list.forEach(function (c) {
    if (String(c._id) === String(keeper._id)) return;
    if (c.status === 'accepted' && keeper.status !== 'accepted') return;
    // 已进题库的题不删，只删候选记录
    ai.ai_quality_candidates.deleteOne({ _id: c._id });
    deleted++;
    print('    删除 ' + c._id + '（' + c.status + '）');
  });
});
print('  共删除 ' + deleted + ' 条重复候选');

print('=== 结果 ===');
print('  候选总数 = ' + ai.ai_quality_candidates.countDocuments({}));
ai.ai_quality_candidates.find({}).toArray().forEach(function (c) {
  print('    [' + c.status + '] pageId=' + (c.pageId || '(无)')
        + '  caseId=' + (c.caseId || 'null')
        + '  ' + JSON.stringify(String(c.prompt || '').slice(0, 30)));
});
print('  题库题目 = ' + ev.ai_eval_cases.countDocuments({}));
