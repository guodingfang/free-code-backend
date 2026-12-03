// 排查：「agent 生成 + 手动改」的页面被当成「手搭页面」
//
// 要确认三件事：
//   1. 最近手动登记的样本，aiFactsJson 是不是都被置空了
//   2. 这些 pageId 在 ai_gen_metrics / ai_messages 里有没有对应的 AI 生成记录
//   3. 如果有，说明 registerManual 的「手搭页面」判断是错的

var ai = db.getSiblingDB('free_ai');

print('=== 最近 10 条样本 ===');
ai.ai_gen_samples.find({}).sort({ createdAt: -1 }).limit(10).toArray().forEach(function (s) {
  print('  pageId=' + s.pageId + '  source=' + s.source + '  scene=' + s.scene);
  print('    prompt=' + JSON.stringify(String(s.prompt || '').slice(0, 50)));
  print('    hasAiFacts=' + (s.aiFactsJson ? 'YES' : 'NO')
        + '  messageId=' + (s.messageId || 'null')
        + '  aiElementCount=' + s.aiElementCount);
});

print('=== 每个样本的 pageId 是否有 AI 生成记录 ===');
ai.ai_gen_samples.find({}).toArray().forEach(function (s) {
  if (!s.pageId) return;
  var metrics = ai.ai_gen_metrics.find({ pageId: s.pageId }).toArray();
  var convs = ai.ai_conversations.find({ pageId: s.pageId }).toArray();
  print('  pageId=' + s.pageId);
  print('    ai_gen_metrics(pageId 命中) = ' + metrics.length
        + (metrics.length ? '  messageIds=' + JSON.stringify(metrics.map(function (m) { return m.messageId; })) : ''));
  print('    ai_conversations(pageId 命中) = ' + convs.length);
});

print('=== ai_gen_metrics 里有 pageId 的记录（近 20 条）===');
ai.ai_gen_metrics.find({ pageId: { $exists: true, $ne: null, $nin: ['', null] } })
  .sort({ createdAt: -1 }).limit(20).toArray().forEach(function (m) {
    print('  pageId=' + m.pageId + '  messageId=' + m.messageId
          + '  scene=' + m.scene + '  source=' + m.source + '  adoption=' + m.adoption);
  });

print('=== 「测试 2」相关页面（按名字找）===');
var pg = db.getSiblingDB('free_page');
pg.pg_page.find({ name: /测试/ }).limit(10).toArray().forEach(function (p) {
  print('  id=' + p.id + '  name=' + p.name + '  deleted=' + p.deleted);
});
