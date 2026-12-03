const out = [];
const e = db.getSiblingDB('free_eval');

out.push('--- policy doc ---');
const pol = e.ai_eval_policy.findOne({});
out.push(JSON.stringify(pol, null, 1));

out.push('');
out.push('--- case set ---');
out.push(JSON.stringify(e.ai_eval_case_sets.findOne({}), null, 1).substring(0, 800));

out.push('');
out.push('--- case result doc ---');
out.push(JSON.stringify(e.ai_eval_case_results.findOne({}), null, 1).substring(0, 1500));

out.push('');
out.push('--- run doc keys ---');
const run = e.ai_eval_runs.findOne({});
out.push(Object.keys(run).join(', '));
out.push('runId=' + run.runId + ' createdAt=' + run.createdAt);
const txt = JSON.stringify(run);
out.push('run size bytes = ' + txt.length);
out.push(txt.substring(0, 1200));

print(out.join('\n'));
