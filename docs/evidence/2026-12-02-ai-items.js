const out = [];
db.ai_quality_items.find({}, {
  type: 1, source: 1, status: 1, verdict: 1, text: 1, targetCodes: 1,
  injectionCount: 1, effectSamples: 1, baselineRate: 1, effectRate: 1,
  effectiveStreak: 1, createdAt: 1, activatedAt: 1, retiredReason: 1, autoManaged: 1
}).sort({ createdAt: 1 }).forEach(function (d) {
  out.push('--- ' + d._id);
  out.push('  type=' + d.type + ' source=' + d.source + ' status=' + d.status + ' verdict=' + d.verdict);
  out.push('  text=' + (d.text || '').substring(0, 90));
  out.push('  targetCodes=' + JSON.stringify(d.targetCodes || []));
  out.push('  inject=' + (d.injectionCount === undefined ? 'undefined' : d.injectionCount)
    + ' effectSamples=' + (d.effectSamples === undefined ? '-' : d.effectSamples)
    + ' base=' + (d.baselineRate === undefined ? '-' : d.baselineRate)
    + ' eff=' + (d.effectRate === undefined ? '-' : d.effectRate)
    + ' streak=' + (d.effectiveStreak === undefined ? '-' : d.effectiveStreak));
  out.push('  created=' + d.createdAt + ' activated=' + d.activatedAt + ' retiredReason=' + d.retiredReason);
});

out.push('');
out.push('=== candidates ===');
db.ai_quality_candidates.find({}).forEach(function (d) {
  out.push(JSON.stringify({ type: d.type, status: d.status, kind: d.kind, text: (d.text || '').substring(0, 60) }));
});

out.push('');
out.push('=== samples ===');
db.ai_gen_samples.find({}, { pageId: 1, scene: 1, adoption: 1, magnitude: 1, pairingOk: 1, status: 1, prompt: 1 }).forEach(function (d) {
  out.push(JSON.stringify({ pageId: d.pageId, scene: d.scene, adoption: d.adoption, magnitude: d.magnitude, pairingOk: d.pairingOk, status: d.status, prompt: (d.prompt || '').substring(0, 60) }));
});

out.push('');
out.push('=== user traffic metrics (source=user) ===');
db.ai_gen_metrics.find({ source: 'user' }, { scene: 1, outcome: 1, traceId: 1, lessonIds: 1, adoption: 1, createdAt: 1, errorCount: 1, warningCount: 1 }).sort({ createdAt: 1 }).forEach(function (d) {
  out.push(JSON.stringify({ at: d.createdAt, scene: d.scene, outcome: d.outcome, trace: d.traceId, lessons: d.lessonIds, adoption: d.adoption, err: d.errorCount, warn: d.warningCount }));
});

print(out.join('\n'));
