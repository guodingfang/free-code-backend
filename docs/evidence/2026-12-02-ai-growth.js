// 自成长闭环现状取证（只读）
const out = [];
function p(k, v) { out.push(k + ' = ' + v); }

const M = db.ai_gen_metrics;

p('metrics.total', M.countDocuments());
p('metrics.withLessonIds', M.countDocuments({ lessonIds: { $exists: true, $ne: [] } }));
p('metrics.withVariantIds', M.countDocuments({ variantIds: { $exists: true, $ne: [] } }));
p('metrics.withTraceId', M.countDocuments({ traceId: { $exists: true, $ne: null } }));
p('metrics.withAdoption', M.countDocuments({ adoption: { $exists: true, $ne: null } }));
p('metrics.withPageId', M.countDocuments({ pageId: { $exists: true, $ne: null } }));
p('metrics.withErrorCodes', M.countDocuments({ errorCodes: { $exists: true, $ne: [] } }));
p('metrics.withIssueSignatures', M.countDocuments({ issueSignatures: { $exists: true, $ne: [] } }));

out.push('');
out.push('--- by scene/outcome/source ---');
M.aggregate([
  { $group: { _id: { scene: '$scene', outcome: '$outcome', source: '$source' }, n: { $sum: 1 } } },
  { $sort: { n: -1 } }
]).forEach(function (d) {
  out.push(JSON.stringify(d._id) + ' -> ' + d.n);
});

out.push('');
out.push('--- by day ---');
M.aggregate([
  { $group: {
      _id: { $dateToString: { format: '%Y-%m-%d', date: '$createdAt' } },
      n: { $sum: 1 },
      adopt: { $sum: { $cond: [{ $ne: ['$adoption', null] }, 1, 0] } },
      lesson: { $sum: { $cond: [{ $gt: [{ $size: { $ifNull: ['$lessonIds', []] } }, 0] }, 1, 0] } }
    } },
  { $sort: { _id: 1 } }
]).forEach(function (d) {
  out.push(d._id + '  n=' + d.n + '  adopted=' + d.adopt + '  injected=' + d.lesson);
});

out.push('');
out.push('--- adoption values ---');
M.aggregate([
  { $group: { _id: '$adoption', n: { $sum: 1 } } },
  { $sort: { n: -1 } }
]).forEach(function (d) { out.push(JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('=== ai_quality_items ===');
p('items.total', db.ai_quality_items.countDocuments());
db.ai_quality_items.aggregate([
  { $group: { _id: { status: '$status', type: '$type', source: '$source', verdict: '$verdict' }, n: { $sum: 1 } } },
  { $sort: { n: -1 } }
]).forEach(function (d) { out.push(JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('=== other collections ===');
['ai_quality_candidates', 'ai_gen_samples', 'ai_page_drafts', 'ai_conversations', 'ai_messages'].forEach(function (c) {
  p(c, db.getCollection(c).countDocuments());
});

print(out.join('\n'));
