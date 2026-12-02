// E2E 验证脚本：把 AI 初稿原样写进一个新页面，再模拟"人的修改"。
// 用法：mongosh --file seed-e2e.js --eval "var pageId='...'"
// 这里 pageId 从环境读不到，所以用占位符替换的方式由 PowerShell 注入。

var ai = db.getSiblingDB('free_ai');
var p = db.getSiblingDB('free_page');

var PAGE = '__PAGE_ID__';
var MSG = '__MESSAGE_ID__';

var m = ai.ai_messages.findOne({ _id: ObjectId(MSG) });
if (!m) {
  print('NO_MESSAGE ' + MSG);
  quit(1);
}
var draft = JSON.parse(m.content).schema;

// 1) 原样写入 page_schemas（= 生成后什么都没改的状态）
var existing = p.page_schemas.findOne({ pageId: PAGE });
var base = {
  config: draft.config || {},
  events: draft.events || [],
  apis: draft.apis || {},
  variables: draft.variables || [],
  elements: draft.elements || [],
  elementsMap: draft.elementsMap || {},
  dicts: draft.dicts || {},
  updatedAt: new Date()
};
if (!existing) {
  base.pageId = PAGE;
  base.pageName = 'E2E采集验证页';
  base.overlays = [];
  base.version = 1;
  base._class = 'com.free.page.model.document.PageSchemaDoc';
  p.page_schemas.insertOne(base);
} else {
  p.page_schemas.updateOne({ pageId: PAGE }, { $set: base });
}

var after = p.page_schemas.findOne({ pageId: PAGE });
var types = {};
Object.keys(after.elementsMap || {}).forEach(function (k) {
  var t = after.elementsMap[k].type;
  if (t) types[t] = (types[t] || 0) + 1;
});
print('=== 写入初稿后 ===');
print('  elementsMap=' + Object.keys(after.elementsMap || {}).length);
print('  types=' + JSON.stringify(types));
