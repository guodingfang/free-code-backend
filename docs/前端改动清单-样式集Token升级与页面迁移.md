# 前端改动清单（后端回复）：样式集 Token 升级与页面迁移

> 日期：2026-12-22
> 对应前端清单：`后端配合清单-样式集Token升级与页面迁移.md`
> 后端状态：**已确认并验证**（free-page 8082 已重建重启）。

---

## 0. 结论（对应清单第三节的 6 个问题）

| # | 事项 | 后端答复 |
|---|---|---|
| 1 | 样式集 create/update 是否对 tokens key 做白名单或格式校验 | **没有白名单**；只校验形状：key 为 `--xxx` 或 `__mode`、值为字符串；任意 CSS 值原样保存（`var()`/`color-mix()`/`rgba()`/`#hex` 均可） |
| 2 | `/styleSets/list`、菜单 `styleSets`、`/pages/published` 是否完整返回 152 个 Token | **完整返回**，不裁剪、不截断；含 `__mode`；实测 152-key 样式集完整往返 |
| 3 | `/pages/update`、`/pages/detail`、`/pages/published` 是否原样保留 `config.style` / `scopeStyle` 中的 CSS 变量 | **原样存取**；`config` 整份 JSON 存取，不做白名单或 CSS 校验 |
| 4 | `styleSetIds: null` 是否为持久化的「跟随模块」语义 | **是**；`null` 持久化为 `null`，详情与发布聚合都返回 `null`，不回填旧数组；`[]` 仍是「显式不使用」，两者不合并 |
| 5 | 46 个页面工作副本的发布方式 | 用既有 `POST /api/pages/publish {id, env}` 发布；**本次未自动发布**（见 §3，等确认目标环境） |
| 6 | 发布后快照与 `/pages/published` 缓存刷新 | **无缓存**（free-page/free-gateway 均无 `@Cacheable`/网关缓存/HTTP 缓存头）；发布后下一次请求立即读到新快照；样式集与模块的 `styleSetIds` 是实时查询 |

---

## 1. Token 原样存取（清单 2.1）

### 1.1 请求校验

`StyleSetServiceImpl` 对 `tokens` 只做形状校验：

- key：`--xxx`（以 `--` 开头、无空白、长度 > 2）或保留键 `__mode`；
- value：必须是字符串；
- **没有 key 白名单**、不校验颜色/CSS 格式、不限制 Token 数量；
- 新增的 24 个 Token（表格 / 输入框 / 浮层弹窗 / 外壳 / 图表 / 卡片）与将来新增的 `--*` 全部原样保存；
- `tokens` 不传（null）时保持原值（更新场景），不置空。

### 1.2 读取返回

- `POST /api/styleSets/list`、`POST /api/styleSets/detail`、`POST /api/styleSets/create|update` 的返回：`tokens` 为完整 Map；
- `GET /api/pages/published/menu` 的 `styleSets[]`：完整 `tokens`（2026-12-22 已随菜单接口上线）；
- `GET /api/pages/published` 的 `styleSets[]` 与 `/api/pages/bootstrap` 的 `styleSets`：同源完整返回；
- `__mode` 作为普通键原样保留；
- 实测：创建 152 个 key 的样式集（含 `--table-header-bg-color`、`--input-border-color`、`--dialog-bg-color`、`--sidebar-bg-color`、`--card-bg-color`、`var()`、`color-mix()`、`rgba()`、`#hex`、`__mode`），创建响应、列表接口、菜单接口均完整返回 152 个 key；
- 请求体大小：152 个 Token 约 5–8KB，远低于当前请求限制（已验证实际创建成功）；后端没有针对 Token 数量的长度上限。

> 注：若某次提交的 `tokens` 里有**非字符串**值（如数字 `123`）或不符合 `--` 前缀的 key，会返回 `1001` 并指出具体 key（这是本轮新增的保护，不是白名单）。

---

## 2. 页面 Schema 原样存取（清单 2.2）

- `POST /api/pages/update { id, schema }`：`config` / `config.style` / `config.scopeStyle` 作为一整份 Map 写入 Mongo，**没有任何 CSS / token 白名单或格式校验**；`var(--x)`、`color-mix(...)`、`#hex`、`rgba()` 原样保存；
- `GET /api/pages/detail`：返回同一份 `config`（`GET /api/pages/bootstrap` 的 `page` 同样）；
- `GET /api/pages/published`：`dev` 读工作副本、`test`/`pre`/`prod` 读发布快照，都是同一份 `config` 原样返回；
- `styleSetIds`：`null` 与 `[]` 语义不同——
  - 请求里 `styleSetIds: null` → Mongo 存 `null` → 详情/发布聚合返回 `null`（跟随模块）；
  - `styleSetIds: []` → 显式不使用模块样式集；
  - 键缺省 → 保留旧值（灰度兼容）；
  - 已有测试 `PageSchemaOverlayContractTest.styleSetIdNormalizationKeepsNullAndEmptyDistinct` 锁定该行为；
- 发布快照通过 `cloneSchema(schema)` 深拷贝工作副本：`config`、`overlays`、`styleSetIds`（含 null）都随快照复制，因此发布后的快照同样包含迁移后的 `var(...)` 样式与 `styleSetIds: null`。

> 说明：本次前端迁移已用 `/pages/update` 保存工作副本并验证 `/pages/published?env=dev` 可读到；后端这段代码未改动，行为保持不变。

---

## 3. 发布与缓存（清单 2.3）

### 3.1 发布方式（建议）

- **生效语义**：只有 `env=dev` 读工作副本；`test` / `pre` / `prod` 读 `pg_page_env` 部署指针指向的**发布快照**。所以本次的 46 个页面改动**只改了工作副本，test 环境尚未生效**，需要发布一次。
- **发布接口（已有）**：

```http
POST /api/pages/publish
{ "id": "<pageId>", "env": "test" }   // env: test | pre | prod；缺省 prod
```

  逐页发布：每页生成一个新版本快照并更新该环境的部署指针、`pg_page.version` 递增、页面状态置 published（会写审计日志；无缓存，发布后立刻生效）。
- **建议做法**：按目标环境统一批量发布（后端用一次性脚本/循环调 `POST /api/pages/publish`，逐页记录成功失败），避免前端在编辑器逐页点 46 次，也避免漏页。
- **2026-12-22 更新**：`POST /pages/publish` 已支持 `envs: ["test","pre","prod"]`（一页一次生成一个版本、原子更新多个环境指针）以及 `version` / `remark`；批量脚本为
  [`scripts/publish-pages.ps1`](../scripts/publish-pages.ps1)，按模块 + `-RequireEnv test` 选中这 46 页（已 dry-run 核对）。页面版本号已语义化为 `1.0.x`（详见
  [`后端配合清单-汇总-回复.md`](./后端配合清单-汇总-回复.md)）。
- **当前数据状态（2026-12-22 后端实际查询）**：
  - 共 47 个页面：新能源-陕西 21 页 + 新能源-山西 26 页；
  - 46 页有 `test` 部署指针（即前端迁移的 46 个页面），1 页（`2133832965929193474`，草稿）没有任何环境指针；
  - 只有 1 页有 `prod` 指针：`2103034169192497154`（营收总览，`long-term-trade/Positon-overview`）。
- **本次没有自动发布**（会改变 test/prod 快照）。前端不需要逐页代发；**若确认发布到 test 的 46 页，可由后端批量代发**（请确认目标环境与时间）；那 1 页 prod 是否一起发布需要单独确认。`dev` 环境不需要发布、无需操作。

### 3.2 缓存

- free-page：没有 `@Cacheable` / `@CacheEvict` / Caffeine / Redis 页面缓存；每次请求直查 MySQL（模块、样式集、部署指针）与 Mongo（工作副本 / 快照）。
- free-gateway：没有响应缓存配置；`/api/pages/**` 直接转发。
- 页面响应没有设置 `Cache-Control` / `ETag`，浏览器/代理默认不缓存。
- 结论：
  - 修改样式集或模块 `styleSetIds` 后，下一次 `/pages/published`、`/pages/published/menu`、`/styleSets/list` 立刻读到新值（父应用保存后重新拉一次接口即可）；
  - 发布某页 `env=test` 后，下一次 `/pages/published?...&env=test` / `menu?env=test` 立刻读到新快照；
  - 不需要手动清缓存。

### 3.3 发布后的快照内容

`publish` 用 `cloneSchema(schema)` 复制工作副本（`config` 深拷贝、`styleSetIds` 保留 null/数组语义），所以迁移后的 `var(--...)`、`color-mix(...)`、`styleSetIds: null` 会原样进入发布快照。`/pages/published?env=test` 读的是该快照。

---

## 4. 服务端默认值（清单 2.4）

- 后端代码与 SQL 中没有默认样式集种子数据、没有默认 Token 词表、没有生成页面 schema 的默认样式模板；`docs`/`scripts` 也未发现需要同步的默认样式集；
- 因此 Token 升级无需改后端常量或种子数据；前端默认值兜底即可。

---

## 5. 相关的前序事项（一并说明）

本轮同时处理了 `后端配合清单-渲染器父应用登录与样式集编辑.md`：
- 样式集写接口与模块更新加权限码（`styleSet:create/update/delete`、`module:update`，SQL V30）、样式集编码唯一/不可改/字段校验、样式集删除清理模块引用、模块关联样式集原子接口 `POST /api/modules/style-sets`。
- 详见 [`前端改动清单-渲染器父应用登录与样式集编辑.md`](./前端改动清单-渲染器父应用登录与样式集编辑.md)。

---

## 6. 验证

- 新建/更新样式集（152 个 Token，含 24 个新 key 与 `var()`/`color-mix()`/`rgba()`/`#hex`）→ 成功，`/styleSets/list` 返回全部 152 个 key；
- 菜单 `styleSets` 在把该样式集临时绑定到模块后完整返回（验证后已删除临时样式集并恢复模块绑定）；
- 页面 `config` 原样存取、`styleSetIds` null/[] 语义由既有测试 `PageSchemaOverlayContractTest` 锁定；
- free-page 全量测试 **119** 条通过。

## 7. 待前端/产品确认

1. 是否由后端把 46 页工作副本**批量发布到 test**（当前 46 页都有 test 指针）；那 1 页 prod 的「营收总览」是否一并发布？
2. 非 admin 角色使用父应用时，是否已在角色管理里勾选 `styleSet:create/update/delete`、`module:update`（刷新登录态后才生效）？
