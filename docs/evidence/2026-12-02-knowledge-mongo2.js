const out = [];
const dbk = db.getSiblingDB('free_knowledge');
out.push('--- rq_page_logic ---');
dbk.getCollection('rq_page_logic').find({}, { pageId: 1, pageName: 1, version: 1, updatedAt: 1 }).forEach(function (d) {
  out.push('  ' + JSON.stringify(d));
});

const m = db.getSiblingDB('free_ai').getCollection('ai_gen_metrics');
out.push('');
out.push('--- exemplarHitCount distribution in ai_gen_metrics ---');
m.aggregate([{ $group: { _id: '$exemplarHitCount', n: { $sum: 1 } } }, { $sort: { _id: 1 } }])
  .forEach(function (d) { out.push('  exemplarHitCount=' + JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('--- citationCount distribution ---');
m.aggregate([{ $group: { _id: '$citationCount', n: { $sum: 1 } } }, { $sort: { _id: 1 } }])
  .forEach(function (d) { out.push('  citationCount=' + JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('--- referencePageCount distribution ---');
m.aggregate([{ $group: { _id: '$referencePageCount', n: { $sum: 1 } } }, { $sort: { _id: 1 } }])
  .forEach(function (d) { out.push('  referencePageCount=' + JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('--- component observations ---');
const obs = dbk.getCollection('rq_component_observation');
obs.aggregate([{ $group: { _id: '$componentType', n: { $sum: 1 } } }, { $sort: { n: -1 } }, { $limit: 10 }])
  .forEach(function (d) { out.push('  ' + JSON.stringify(d._id) + ' -> ' + d.n); });

print(out.join('\n'));
