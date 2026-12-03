// 第二轮回填：候选的 sampleId 悬空（早期清样本时留下的），改按 prompt 文本匹配样本。
//
// 为什么按 prompt 匹配是可靠的：
//   候选的题面与它派生自的样本题面**同源**（deriveCandidate 直接拷 sample.prompt），
//   而 prompt 是人工登记的原文，重复概率极低。
//   匹配到多条时取最新那条（人可能重新登记过，最新的是当前认定）。

var ai = db.getSiblingDB('free_ai');

print('=== 当前样本（含 pageId）===');
ai.ai_gen_samples.find({}).toArray().forEach(function (s) {
  print('  ' + s._id + '  pageId=' + s.pageId + '  status=' + s.status);
  print('    prompt=' + JSON.stringify(String(s.prompt || '')));
});

print('=== 候选 ===');
ai.ai_quality_candidates.find({}).toArray().forEach(function (c) {
  print('  ' + c._id + '  status=' + c.status + '  sampleId=' + c.sampleId + '  pageId=' + (c.pageId || '(无)'));
  print('    prompt=' + JSON.stringify(String(c.prompt || '')));
});

print('=== 回填 ===');
var filled = 0;
ai.ai_quality_candidates.find({}).toArray().forEach(function (c) {
  if (c.pageId) return;
  // 1) 先试 sampleId（样本可能还在）
  var s = c.sampleId ? ai.ai_gen_samples.findOne({ _id: c.sampleId }) : null;
  // 2) 样本不在就按 prompt 精确匹配
  if (!s && c.prompt) {
    s = ai.ai_gen_samples.find({ prompt: c.prompt }).sort({ createdAt: -1 }).limit(1).toArray()[0] || null;
  }
  if (!s) {
    print('  ' + c._id + ' 无法定位样本');
    return;
  }
  var patch = { pageId: s.pageId, sampleId: String(s._id) };
  ai.ai_quality_candidates.updateOne({ _id: c._id }, { $set: patch });
  filled++;
  print('  ' + c._id + ' -> pageId=' + s.pageId + '  sampleId=' + s._id);
});
print('  回填 ' + filled + ' 条');

print('=== 按页面合并重复 ===');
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
  print('  页面 ' + pageId + ' 有 ' + list.length + ' 条：');
  list.forEach(function (c) {
    print('    [' + c.status + '] ' + c._id + '  caseId=' + (c.caseId || 'null'));
  });
  var accepted = list.filter(function (c) { return c.status === 'accepted'; });
  var keeper = accepted.length > 0 ? accepted[0] : list[list.length - 1];
  print('    保留 ' + keeper._id);
  list.forEach(function (c) {
    if (String(c._id) === String(keeper._id)) return;
    if (c.status === 'accepted') return;   // 多道已进题库的题不擅自删
    ai.ai_quality_candidates.deleteOne({ _id: c._id });
    deleted++;
    print('    删 ' + c._id + '（' + c.status + '）');
  });
});
print('  共删除 ' + deleted + ' 条');

print('=== 结果 ===');
ai.ai_quality_candidates.find({}).toArray().forEach(function (c) {
  print('  [' + c.status + '] pageId=' + (c.pageId || '(无)') + '  caseId=' + (c.caseId || 'null'));
});
