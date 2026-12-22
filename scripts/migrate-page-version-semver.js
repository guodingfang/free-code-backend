// 页面版本号语义化（1.0.x）的 Mongo 侧迁移：与 sql/V31__page_semver_version.sql 配套。
//
// 迁移前：
//   free_page.page_schemas.version = 14（整数）
//   free_page.page_schema_versions.version = 14（外层的版本号，回滚 / 发布按它查）
//   free_knowledge.rq_page_logic.version = 14（页面逻辑快照，知识检索派生数据）
// 迁移后：
//   以上全部为字符串 "1.0.14"（与 MySQL 的 pg_page.version / pg_page_version.version 一致）
//
// 幂等：只处理「整数」或「纯数字字符串」的 version，已迁移的 1.0.N 不会被二次拼接。
// 执行（本机 docker 环境示例）：
//   docker cp scripts/migrate-page-version-semver.js free-mongodb:/tmp/x.js
//   docker exec free-mongodb sh -c "mongosh --quiet --file /tmp/x.js"
// 顺序：先停 free-page 旧服务 → 跑 V31 SQL → 跑本脚本 → 起新服务。

var page = db.getSiblingDB('free_page');
var knowledge = db.getSiblingDB('free_knowledge');

function migrate(coll, label) {
  var total = coll.countDocuments({});
  var migrated = 0;
  // 1) 数字（历史 int）→ 1.0.N
  coll.find({ version: { $type: 'number' } }).forEach(function (doc) {
    coll.updateOne({ _id: doc._id }, { $set: { version: '1.0.' + String(doc.version) } });
    migrated++;
  });
  // 2) 纯数字字符串（旧接口或手工导入留下的）→ 1.0.N
  coll.find({ version: { $type: 'string', $regex: /^[0-9]+$/ } }).forEach(function (doc) {
    coll.updateOne({ _id: doc._id }, { $set: { version: '1.0.' + doc.version } });
    migrated++;
  });
  var remainingNumeric = coll.countDocuments({ version: { $type: 'number' } });
  var sample = coll.findOne({}, { version: 1 });
  print(label + ': total=' + total + ', migrated=' + migrated
    + ', remainingNumeric=' + remainingNumeric
    + ', sampleVersion=' + (sample ? JSON.stringify(sample.version) : 'null'));
}

migrate(page.page_schemas, 'free_page.page_schemas');
migrate(page.page_schema_versions, 'free_page.page_schema_versions');
migrate(knowledge.rq_page_logic, 'free_knowledge.rq_page_logic');

print('done');
