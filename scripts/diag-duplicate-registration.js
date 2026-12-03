// 排查「同一页面被反复登记 → 多条候选 → 多次进题库」
//
// 候选表的去重键是 promptHash，不是 pageId。所以：
//   同一页面，题面措辞改一下 → promptHash 变了 → 又生成一条新候选 → 又可以进题库一次
// 后果：
//   1. 题库里同一页面出现两道题，评测时重复消耗
//   2. 通过率被同一页面重复计入，统计失真
//   3. 人误以为"这是两道不同的题"

var ai = db.getSiblingDB('free_ai');
var ev = db.getSiblingDB('free_eval');

print('=== 候选 → 样本 → 页面 的映射 ===');
var byPage = {};
ai.ai_quality_candidates.find({}).sort({ createdAt: 1 }).toArray().forEach(function (c) {
  var s = ai.ai_gen_samples.findOne({ _id: c.sampleId });
  var pageId = s ? s.pageId : '(样本已删)';
  if (!byPage[pageId]) byPage[pageId] = [];
  byPage[pageId].push({
    id: String(c._id),
    status: c.status,
    caseId: c.caseId || null,
    prompt: String(c.prompt || '').slice(0, 40),
    promptHash: c.promptHash
  });
});

Object.keys(byPage).forEach(function (pageId) {
  var list = byPage[pageId];
  var flag = list.length > 1 ? '  ⚠ 重复 ' + list.length + ' 条' : '';
  print('  pageId=' + pageId + flag);
  list.forEach(function (c) {
    print('    [' + c.status + '] ' + c.id + '  caseId=' + c.caseId);
    print('      prompt=' + JSON.stringify(c.prompt) + '  hash=' + c.promptHash);
  });
});

print('');
print('=== 题库里的题是否重复对应同一页面 ===');
ev.ai_eval_cases.find({}).toArray().forEach(function (c) {
  var prov = null;
  try { prov = JSON.parse(c.provenanceJson || 'null'); } catch (e) { }
  var sampleId = prov ? prov.sampleId : null;
  var s = sampleId ? ai.ai_gen_samples.findOne({ _id: sampleId }) : null;
  print('  case ' + c._id + '  pageId=' + (s ? s.pageId : '(未知)') + '  status=' + c.status);
  print('    name=' + String(c.name || '').slice(0, 40));
});

print('');
print('=== 汇总 ===');
print('  候选总数 = ' + ai.ai_quality_candidates.countDocuments({}));
print('  不同页面数 = ' + Object.keys(byPage).length);
print('  题库题目数 = ' + ev.ai_eval_cases.countDocuments({}));
