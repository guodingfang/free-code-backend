const out = [];
function p(k, v) { out.push(k + ' = ' + v); }
const dbk = db.getSiblingDB('free_knowledge');
out.push('--- collections ---');
dbk.getCollectionNames().sort().forEach(function (n) {
  out.push('  ' + n + ' : ' + dbk.getCollection(n).countDocuments());
});

out.push('');
out.push('--- rq_gen_exemplar ---');
const ex = dbk.getCollection('rq_gen_exemplar');
if (ex) {
  p('exemplar.total', ex.countDocuments());
  ex.aggregate([{ $group: { _id: { enabled: '$enabled', quality: '$quality' }, n: { $sum: 1 } } }])
    .forEach(function (d) { out.push('  ' + JSON.stringify(d._id) + ' -> ' + d.n); });
  ex.find({}, { prompt: 1, componentCount: 1, hitCount: 1, enabled: 1 }).limit(5).forEach(function (d) {
    out.push('  sample: ' + JSON.stringify({ prompt: (d.prompt || '').substring(0, 50), count: d.componentCount, hit: d.hitCount, en: d.enabled }));
  });
}

out.push('');
out.push('--- page_logic ---');
const pl = dbk.getCollection('page_logic');
p('page_logic.total', pl ? pl.countDocuments() : 'n/a');

out.push('');
out.push('--- document_contents ---');
const dc = dbk.getCollection('document_contents');
p('document_contents.total', dc ? dc.countDocuments() : 'n/a');

print(out.join('\n'));
