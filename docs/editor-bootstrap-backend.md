# 编辑器启动接口聚合：后端改造说明

> 状态：**已实现**（free-page `GET /api/pages/bootstrap`），本文保留为接口设计记录。
>
> 面向：后端 / 网关开发同学
> 前端侧改动已完成（编辑器启动请求已从 6~9 + N 条降到 5 条），本文只说明「再合并成 1 条」需要后端做什么。

## 1. 背景与目标

编辑器进入 `/editor?pageId=xxx` 时，前端需要拉齐页面、模块、组件配置、样式集、系统设置才能完整渲染画布与左右面板。目前这些数据分散在多个单实体接口上，前端只能串行/并行地拼。

目标：提供 **1 个聚合读接口**，一次返回编辑器首屏所需的全部数据，把启动请求从 5 条降到 1 条。

## 2. 现在还剩哪些请求

前端已经做完的收敛（本轮已完成，后端无需配合）：

| 原来 | 现在 |
| --- | --- |
| 每个样式集一次 `POST /styleSets/detail`（N 条串行） | 1 条 `POST /styleSets/list` |
| `GET /modules/detail` 打两遍（页面上下文 + 样式集） | 1 条 |
| 组合/业务组件页签各拉一次 `POST /components/list` | 懒加载，不点开不请求；首次点开 1 条 |
| 组件配置 / 系统设置重挂载重拉 | 进程内缓存 |

编辑器启动时仍然会发、且**可以合并进聚合接口**的 4 条：

| 请求 | 用途 | 是否阻塞首屏 |
| --- | --- | --- |
| `GET /pages/detail?id=` | 页面工作副本（schema） | 是 |
| `GET /modules/detail?id=` | 页面归属模块：`envs`（地址映射）、`interceptors`（L1）、`name`、`styleSetIds` | 是（必须在 `setPageData` 之前） |
| `POST /styleSets/list` | 样式集目录（主题 token） | 否（只影响主题） |
| `GET /system` | 站点名称 / 主题 / 语言 | 否 |

**不建议**塞进聚合接口的：

- `POST /components/list`（已发布组合/业务组件）：依赖用户操作，前端已懒加载，进页面时并不需要。
- `/dicts/list`、`/variables/list`、`/dataSources/list`：只在页面含「引用模式」的字典/变量/数据源时才请求，依赖页面内容，且是服务端分页语义，见 §7 P2。

## 3. 建议接口

```http
GET /pages/bootstrap?id={pageId}
```

- 只读接口，沿用 `GET /pages/detail?id=` 的风格。
- 如果网关约定详情/读写统一走 `POST` + `IdDTO`，也可改成 `POST /pages/bootstrap`，body `{ "id": 1 }`；前端两行适配。

响应仍走统一信封 `ApiResponse<T>`：`{ code, data, message }`，业务失败 `code != 0`。

### 响应体

```ts
interface PageBootstrapVO {
  page: PageSchema;                  // 同 GET /pages/detail 的返回值
  module: ModuleVO | null;           // 同 GET /modules/detail 的返回值
  styleSets: PgStyleSet[];           // 页面归属模块关联的样式集，按 module.styleSetIds 顺序
  componentConfigs: ComponentConfigVO[];  // 组件面板视图，字段见 §10
  settings: SysSettings | null;      // 同 GET /system
}
```

字段语义：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `page` | 是 | 与 `GET /pages/detail` **完全一致**（含 `pageId`、`pageName`、`moduleId`、`schema` 等）。`schema` 是后端不透明 JSON，原样返回，不要在聚合接口里解析或裁剪。 |
| `module` | 是（可为 `null`） | 页面归属模块详情。`page.moduleId` 为空（未关联模块）、模块已删除时返回 `null`，前端按「无模块」处理。必须包含 `envs`、`interceptors`、`styleSetIds`、`name`。 |
| `styleSets` | 是（可为空数组） | 只返回 `module.styleSetIds` 里存在的样式集，**顺序与 `module.styleSetIds` 一致**；不存在的 id 跳过；`status` 停用的也要返回（前端叠加 token 时会自己跳过停用项）。`module` 为 `null` 时返回 `[]`。 |
| `componentConfigs` | 是（可为空数组） | 全量组件面板（分组 / 禁用 / 子组件限制 / defaultConfig），字段见 §10，不做筛选。 |
| `settings` | 是（可为 `null`） | 与 `GET /system` 一致。取不到时返回 `null`，前端保留默认值。 |

示例：

```json
{
  "code": 0,
  "data": {
    "page": {
      "pageId": "1001",
      "pageName": "设备总览",
      "moduleId": "12",
      "schema": { "elements": [], "elementsMap": {}, "config": {} }
    },
    "module": {
      "id": "12",
      "code": "device",
      "name": "设备模块",
      "status": 1,
      "envs": { "prod": { "baseURL": "https://api.example.com" } },
      "interceptors": {},
      "styleSetIds": [3, 5],
      "defaultDictScopes": {}
    },
    "styleSets": [
      { "id": 3, "code": "energy-blue", "name": "能源蓝", "status": 1, "tokens": {} },
      { "id": 5, "code": "compact", "name": "紧凑密度", "status": 1, "tokens": {} }
    ],
    "componentConfigs": [
      { "id": "1", "type": "Card", "category": "system", "source": "system", "name": "卡片", "icon": "icon-card", "sort": 10, "disabled": 0, "childTypes": null }
    ],
    "settings": { "siteName": "示例站点", "theme": "light", "language": "zh-CN" }
  },
  "message": "ok"
}
```

## 4. 前端依赖的关键语义（不能变）

1. **`module` 必须是页面归属模块**（对应 `page.moduleId`），不能是当前登录用户的默认模块或其它模块。
2. **`styleSetIds` 的顺序就是叠加顺序**：越靠后优先级越高。不要排序、去重或按 id 升序返回。
3. **部分失败策略**（与前端现在的容错一致）：
   - `page` 取不到 → 整个接口业务失败（`code != 0` / `data = null`），前端会回落到演示页；
   - `module` 取不到（含模块被删）→ `module = null`，`page` 照常返回；
   - `styleSets` / `componentConfigs` / `settings` 取不到 → 返回 `[]` / `[]` / `null`，**不要因此让整个接口失败**。主题、组件配置、站点名都不该阻塞页面打开。
4. **权限**：聚合接口对各子资源做与单接口一致的校验。编辑器用户需要页面、模块、样式集、组件配置、系统设置的读权限（`/styleSets/list` 现在编辑器已经在用，若之前只对 admin 开放需要一并放开）。
5. **id 类型**：前端同时接受数字与字符串（`ModuleVO.id` 规格是 string，`PgStyleSet.id` 是 int64）。如果 Long 序列化成字符串，前端已按字符串归一，不影响。

## 5. 实现建议（Spring Cloud）

- 新增 `PageBootstrapVO` + 一个 controller 方法（`page` 域下），service 里复现有查询：
  - `pageService.detail(pageId)` → `page`
  - `moduleService.detail(page.moduleId)` → `module`
  - `styleSetService.listByIds(module.styleSetIds)`（SQL `in` 一次取回，再按 `styleSetIds` 顺序重排）→ `styleSets`
  - `componentConfigService.listAll()` → `componentConfigs`
  - `systemService.get()` → `settings`
- 不要逐个 `styleSetService.detail(id)`，那会把 N+1 原封不动搬进后端。
- 无数据库表结构变更；纯新增读接口，不影响现有调用方（admin / renderer 继续用各自接口）。
- 可选：对 `page + module + styleSets` 加短 TTL 缓存或 `ETag` / `If-None-Match`，编辑器重复进入时可 304。不是必须。

## 6. 分阶段落地（可按风险先后上）

| 阶段 | 接口 | 收益 |
| --- | --- | --- |
| **P0** | `GET /pages/context?id=` → `{ page, module, styleSets }` | 消掉启动时唯一的两段串行链和样式集 N+1；启动 5 → 3 条 |
| **P1** | 扩成 `GET /pages/bootstrap?id=`，加 `componentConfigs`、`settings` | 启动 5 → **1** 条 |
| **P2（可选）** | 聚合 reference 解析：页面里 `source.mode=reference` 的字典/变量/数据源 | 目前是每个来源模块各 3 条请求。需要先设计分页语义（不能把多个模块合并进一次分页查询，会截断结果），建议单独评估 |

## 7. 前端如何切换

前端已经留好单一入口，后端接口就绪后只需要改一个文件：

`apps/editor/src/composables/editorBootstrap.ts`

- `loadEditorBootstrap()`：现在并行调用上面的 5 个接口；改为一次 `getEditorBootstrapApi(pageId)` 即可。
- `applyEditorBootstrap()`：不依赖数据来源，继续按「先模块上下文、后 `setPageData`」写 store（顺序是前端保证的，与后端无关）。

新增 API client 也放在 `apps/editor/src/api/modules/` 下，按现有约定在边界归一 id / status 等字段。

## 8. 顺带的后端缺口（已修复）

1. **`POST /components/list` 支持 `status` / `includeContent`（已实现）**
   请求体新增 `status`（字符串或数字）与 `includeContent`（`1` 时返回 `content`）。
   `PgComponent.status` 与前端字符串的对应关系：

   | 字符串 | integer | 含义 |
   | --- | --- | --- |
   | `draft` | 0 | 草稿 / 停用 |
   | `published` | 1 | 已发布 / 启用 |
   | `offline` | 2 | 已下线 |
   | `deprecated` | 3 | 已废弃 |

   也接受 `"0"`–`"3"`；其它值返回 `1001`。列表默认不返回 `content`（避免列表过大），
   `includeContent=1` 时从 Mongo `component_contents` 批量补；详情接口按类别返回 `content`
   （composite）或整份 `schema` 描述符（system/business，来自 `component_schemas`）。

2. **`/dicts/list` 支持 `dictType` 过滤（已实现）**
   请求体可传 `dictType`（精确匹配）或 `code`（同义别名），二者都传时以 `dictType` 为准。
   非法/不存在的 `dictType` 返回空列表，不报错。

3. **`/styleSets/list` 仍是裸数组、无请求体（维持现状）**
   前端已按「全量目录」使用；样式集数量变大时再考虑加分页 / 关键字参数。

4. **bootstrap 里的字典 / 变量 / 数据源引用解析（未实现）**
   这些引用仍需前端按 id 另行查询或本地匹配；当前 bootstrap 只聚合 `page/module/styleSets/componentConfigs/settings`。
   外部渲染场景改用 `GET /api/pages/published`（见 §11），它一次返回模块全量资源。

## 9. 验收标准

- 进入编辑器（带 `pageId`）后，DevTools 里 `/api/` 只剩 1 条 `pages/bootstrap`（组件配置与系统设置不再单发）。
- 页面未关联模块：`module = null`、`styleSets = []`，编辑器正常打开。
- 模块关联 3 个样式集：返回顺序与 `module.styleSetIds` 完全一致；删除其中一个样式集后，该 id 被跳过、其余顺序不变。
- `module.envs` 与 `module.interceptors` 存在时，首屏自动加载的数据源请求带上对应地址映射与请求头（前端在 `setPageData` 前写入 store）。
- 任一非页面子资源失败（如 `/system` 异常）时，接口仍返回 `code = 0` 与完整 `page`，对应字段为 `null` / `[]`。

## 10. 后端实现说明（已落地）

- 接口：`GET /api/pages/bootstrap?id={pageId}`，位于 free-page。
- `page`：直接复用 `GET /api/pages/detail` 的返回值（扁平原样，不额外包一层 `schema`），保证与现有编辑器 `setPageData` 完全兼容。
- `module`：按 `page.moduleId` 查询；未关联或模块已删除返回 `null`。
- `styleSets`：`StyleSetService.listByIds` 一次 `selectBatchIds` 取回，再按 `module.styleSetIds` 顺序重排；保留重复项、跳过不存在的 id。
- `componentConfigs`：复用 `ComponentConfigService.list()` 全量返回；数据来自统一组件表 `pg_component`（`pg_component_config` 已并入），`defaultConfig` 由 Mongo `component_schemas.schema.config` 批量补齐。响应字段保持旧契约：`type`=组件 code、`source`=system/custom、`category`=system/composite/business、`icon`=组件图标、`disabled`=status≠1。整份描述符（attrs/config/events/slots）不进 bootstrap，选中组件时再调 `GET /api/components/detail?id=` 懒加载。
- `settings`：free-page 通过 Nacos + Spring Cloud LoadBalancer 只读调用 free-system `GET /api/system`（连接/读取超时 500ms/1000ms），失败或非 0 code 时返回 `null`。
- 降级策略与 §4.3 一致：仅 `page` 失败会让整个接口返回业务失败，其余字段失败只降级。
- 主要代码：`PageBootstrapServiceImpl`、`PageBootstrapVO`、`SystemSettingsClient`、`RestTemplateConfig`。

## 11. 外部渲染：匿名公开接口（`GET /api/pages/published`）

编辑器 bootstrap 与公开阅读是**两条独立链路**，不要混用：

| | 编辑器 bootstrap | 公开阅读 |
|---|---|---|
| 路径 | `GET /api/pages/bootstrap?id=` | `GET /api/pages/published?id=&env=` |
| 鉴权 | 需要 token | **免 token**（网关白名单精确匹配） |
| page 来源 | 工作副本 `page_schemas`（可能含未发布修改） | `dev` 读工作副本；`test`/`pre`/`prod` 读**发布快照** `page_schema_versions`（不可变） |
| 资源范围 | `module` + `styleSets` + `componentConfigs` + `settings` | `module` + `styleSets` + `dicts` + `variables` + `dataSources` |

- 环境：`?env=dev|test|pre|prod`（缺省 `prod`）。
  `dev` **始终返回工作副本**，未发布 / 已下线也可读（用于开发预览）；`test` / `pre` / `prod`
  只有 `pg_page_env` 里存在 `(pageId, env)` 指针、且指针指向的版本快照可读时才返回，
  未部署到该环境 / 快照缺失统一 `code=1100`。`prod` 仅在**没有任何环境指针**时回落到旧语义
  （`status=published` + `pg_page.version`）。四种环境都可匿名读取，与登录态无关。
- `page` 结构与 `/detail` 同形；`pageName` / `moduleId` / `version` 用当前 `pg_page` 元数据补齐。
- `module.envs` 只返回 `envs[env]` 这一个配置对象（**不再是按环境分组的 Map**），
  严格匹配环境名，缺失时返回 `{}`；`module.interceptors` 与数据源 `interceptors` 会把
  `valueByEnv[env]` 解析进 `value` 并删除 `valueByEnv`，没有该环境覆盖时保留原 `value` 兜底。
- 拦截器条目（包括 token / authorization 等敏感请求头）按当前 `env` 解析后**原样返回，不做丢弃**；
  其余 `envs` / `interceptors` 字段照常做敏感键脱敏。若某环境的默认 `value` 是真实凭据，
  它会随公开接口下发，请避免在拦截器默认值里存放可用凭据。
- `dicts` / `variables` / `dataSources` 是页面所属模块的**全量实时资源**（按 `pg_module_*`
  关系表取，不分页，也不按页面实际引用裁剪）；变量与数据源仅 `status=1`。
  它们不随发布版本冻结，修改后立即对外生效。
- 变量 `value`、数据源 `params` / `body` / `result` / `mockData` 原样返回——不要把凭据放在这些字段里。
- 主要代码：`PageController#published`、`PagePublicServiceImpl`、`PageAggregationSupport`、
  `PageEnvSupport`、`PublicPayloadSanitizer`、`PublishedPageVO` / `Public*VO`。


