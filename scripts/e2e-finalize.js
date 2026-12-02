// E2E 收尾：删掉测试页、把题库版本的计数归零。
var pg = db.getSiblingDB('free_page');
var ev = db.getSiblingDB('free_eval');

var PAGE = '__PAGE_ID__';

print('pg_page 该页存在 = ' + (pg.pg_page.findOne({ id: NumberLong(PAGE) }) ? 'Y' : 'N'));
var del = pg.pg_page.deleteOne({ id: NumberLong(PAGE) });
print('删 pg_page = ' + del.deletedCount);

var schemas = pg.page_schemas.deleteMany({ pageId: PAGE }).deletedCount;
print('删 page_schemas = ' + schemas);

// 题库容器保留（后续真实样本会往里进），但计数归零
ev.ai_eval_case_sets.updateOne(
  { version: 'v1-2026-12-02' },
  { $set: { caseCount: 0 } }
);
var set = ev.ai_eval_case_sets.findOne({ version: 'v1-2026-12-02' });
print('case set: version=' + set.version + ' active=' + set.active + ' caseCount=' + set.caseCount);
