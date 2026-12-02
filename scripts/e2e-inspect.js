// 查看 E2E 采集结果：prompt 是否干净、配对是否可信、diff 内容对不对
var ai = db.getSiblingDB('free_ai');
var s = ai.ai_gen_samples.findOne({ messageId: '__MESSAGE_ID__' });
if (!s) { print('NO_SAMPLE'); quit(1); }

print('=== 采集结果 ===');
print('  dedupKey=' + s.dedupKey);
print('  source=' + s.source + '  adoption=' + s.adoption + '  status=' + s.status);
print('  prompt=' + JSON.stringify(String(s.prompt || '')));
print('  含注入文本=' + (String(s.prompt || '').indexOf('[额外要求]') >= 0
        || String(s.prompt || '').indexOf('[本平台已知缺陷') >= 0));
print('  aiElementCount=' + s.aiElementCount + '  finalElementCount=' + s.finalElementCount);
print('  pairingOk=' + s.pairingOk + '  note=' + s.pairingNote);
print('  magnitude=' + s.magnitude);
print('  diffSummary=' + s.diffSummary);

var diff = JSON.parse(s.diffJson || '{}');
print('=== diff 关键项 ===');
print('  typesRemoved=' + JSON.stringify(diff.typesRemoved));
print('  typesAdded=' + JSON.stringify(diff.typesAdded));

var fin = JSON.parse(s.finalFactsJson || '{}');
print('=== 最终版 facts ===');
print('  types=' + JSON.stringify(fin.types));
print('  chartGrids=' + fin.chartGrids + '  dataCardCount=' + fin.dataCardCount);
print('  columnCount=' + fin.columnCount);
