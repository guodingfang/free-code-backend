// E2E 第二步：模拟"人的修改"。
//
// 改什么（刻意选这三样，让三类断言都能被验证到）：
//   1. 删掉 Pagination         → 应该派生出 forbiddenTypes: ["Pagination"]
//   2. 加一个 DataCard         → 应该派生出 requiredAnyTypes: [DataCard, MetricCard]
//   3. 加一个 ChartPro         → 同上（图表族）
//
// 这样能一次验证「负向断言来自 diff、正向断言来自最终版」两条主路径。

var p = db.getSiblingDB('free_page');
var PAGE = '__PAGE_ID__';

var doc = p.page_schemas.findOne({ pageId: PAGE });
if (!doc) {
  print('NO_PAGE ' + PAGE);
  quit(1);
}
var map = doc.elementsMap || {};

// ---- 1. 删掉 Pagination
var removed = [];
Object.keys(map).forEach(function (key) {
  if (map[key].type === 'Pagination') {
    removed.push(key);
    delete map[key];
  }
});

// ---- 2. 加 DataCard + ChartPro
map['e2e_card'] = {
  id: 'e2e_card',
  type: 'DataCard',
  name: '持仓总电费',
  parentId: 'PageContainer_e2e',
  config: {
    props: { title: '持仓总电费', value: 0 },
    api: { apiId: 'api_sum', dataSourceCode: 'ds_trade' }
  }
};
map['e2e_chart'] = {
  id: 'e2e_chart',
  type: 'ChartPro',
  name: '量价趋势',
  parentId: 'PageContainer_e2e',
  config: {
    props: { grids: [{}], series: [{ type: 'bar', field: 'qty' }] },
    api: { apiId: 'api_trend' }
  }
};

// 兜底：确认有一个 PageContainer 当父级，否则父子关系断言会缺
var hasContainer = Object.keys(map).some(function (k) { return map[k].type === 'PageContainer'; });
if (hasContainer && map['e2e_card'].parentId === 'PageContainer_e2e') {
  Object.keys(map).forEach(function (k) {
    if (map[k].type === 'PageContainer') {
      map['e2e_card'].parentId = k;
      map['e2e_chart'].parentId = k;
    }
  });
}

p.page_schemas.updateOne({ pageId: PAGE }, {
  $set: { elementsMap: map, updatedAt: new Date() }
});

var after = p.page_schemas.findOne({ pageId: PAGE });
var types = {};
Object.keys(after.elementsMap || {}).forEach(function (k) {
  var t = after.elementsMap[k].type;
  if (t) types[t] = (types[t] || 0) + 1;
});
print('=== 模拟修改后 ===');
print('  删掉的 id=' + JSON.stringify(removed));
print('  elementsMap=' + Object.keys(after.elementsMap || {}).length);
print('  types=' + JSON.stringify(types));
