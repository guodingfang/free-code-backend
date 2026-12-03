const out = [];
function p(k, v) { out.push(k + ' = ' + v); }
const e = db.getSiblingDB('free_eval');

out.push('--- collections ---');
e.getCollectionNames().sort().forEach(function (n) {
  out.push('  ' + n + ' : ' + e.getCollection(n).countDocuments());
});

out.push('');
out.push('--- ai_eval_cases by status/source ---');
e.ai_eval_cases.aggregate([{ $group: { _id: { status: '$status', source: '$source', setVersion: '$setVersion' }, n: { $sum: 1 } } }])
  .forEach(function (d) { out.push('  ' + JSON.stringify(d._id) + ' -> ' + d.n); });

out.push('');
out.push('--- cases by scene ---');
e.ai_eval_cases.aggregate([{ $group: { _id: '$scene', n: { $sum: 1 } } }, { $sort: { n: -1 } }])
  .forEach(function (d) { out.push('  ' + d._id + ' -> ' + d.n); });

out.push('');
out.push('--- cases list (active) ---');
e.ai_eval_cases.find({ status: 'active' }, { name: 1, category: 1, scene: 1, prompt: 1, source: 1, expectJson: 1 }).forEach(function (c) {
  out.push('  ' + c.name + ' | ' + c.category + ' | ' + c.scene + ' | ' + c.source + ' | ' + (c.prompt || '').substring(0, 40));
});

out.push('');
out.push('--- ai_eval_runs ---');
p('runs.total', e.ai_eval_runs.countDocuments());
e.ai_eval_runs.find({}, { runId: 1, createdAt: 1 }).sort({ createdAt: -1 }).limit(10).forEach(function (r) {
  out.push('  ' + r.runId + ' @ ' + r.createdAt);
});

out.push('');
out.push('--- run tasks ---');
e.ai_eval_run_tasks.find({}, { taskId: 1, status: 1, mode: 1, lessonMode: 1, total: 1, done: 1, stage: 1, createdAt: 1, error: 1 }).sort({ createdAt: -1 }).limit(15).forEach(function (t) {
  out.push('  ' + JSON.stringify({ id: t.taskId, st: t.status, mode: t.mode, lm: t.lessonMode, total: t.total, done: t.done, stage: t.stage, at: t.createdAt, err: t.error }));
});

out.push('');
out.push('--- policies ---');
e.ai_eval_policies.find({}).forEach(function (p2) {
  out.push('  ' + JSON.stringify(p2).substring(0, 400));
});

out.push('');
out.push('--- case results ---');
p('case_results.total', e.ai_eval_case_results.countDocuments());
e.ai_eval_case_results.aggregate([{ $group: { _id: '$status', n: { $sum: 1 } } }])
  .forEach(function (d) { out.push('  ' + JSON.stringify(d._id) + ' -> ' + d.n); });

print(out.join('\n'));
