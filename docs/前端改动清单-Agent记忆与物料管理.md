# 前端改动清单：Agent 记忆（陕西 20 页训练）+ 物料按模块接入

> 日期：2026-12-18
> 范围：这次「Agent 记忆（用已迁移页面提升）」「物料管理统一接入 Agent」两个需求。
> 后端已全部完成并上线（8080 / 8082 / 8083 / 8087 均已重启验证）。
> 评测页可读性（也是本次 Agent 记忆的一部分）单独见 [`前端改动清单-评测页可读性.md`](./前端改动清单-评测页可读性.md)。

---

## 0. 结论：前端要做的事

| # | 事项 | 必要性 | 涉及文件 |
|---|---|---|---|
| 1 | 模块关联空间改用模块级接口（`modules/detail.materialSpaceIds` + `modules/material-spaces`） | 建议（前端已多选，可切换） | 模块详情 → 关联空间 |
| 2 | `spaces/list { moduleId }` 直接按模块过滤 | 可选 | 模块详情 / 物料选择器 |
| 3 | 物料列表按模块筛选 `moduleId` | 可选；口径已改（见下方） | 物料列表页 |
| 4 | Agent 对话：`list_materials` 步骤 + `kind=materials` 结果 | 建议（否则显示英文/未知） | Agent 对话页的「工具名映射」与「结果渲染」 |
| 5 | 页面编辑器/渲染器确认支持 `Tabs > Tab` | 核对（无协议变更） | 页面编辑器、渲染器 |
| 6 | 评测页可读性（题名/失败原因/生成失败区分） | 建议 | 见单独清单 |

**不需要前端改**：规则、题库、评测集是数据（页面自动读取）；生成时物料注入对前端透明（页面 schema 里物料就是普通 URL）；Agent 记忆台账页已无需改（4 条 `auto-eval` 文案后端已区分）。

---

## 1. Agent 记忆这次改了什么（前端可感知的部分）

### 1.1 数据（无需前端改动，界面自动显示）

- **规则**：23 条种子入库；12 条先启用；其余 10 条种子后续已启用（只剩 R21 因文案仍是 TabPanelPage 暂缓），
  详见设计文档 §10。
- **评测题**：新建并激活 `v2-2026-12-18`，共 9 道（E1–E9），`moduleId=2112373170365976578`；旧 `v1-2026-12-02` 保留。
- **参考页**：`rq_page_index` / `rq_page_logic` 覆盖 20 页（生成时检索用的那套，前端无感）。
- **评测页可读性**：`regression/latest`、`regression/cases`、`regression/compare`、`cases/keys`、`runs` 新增字段（见单独清单）。

### 1.2 标签页契约：`Tabs > Tab`（需核对编辑器/渲染器）

- 生成结果里的标签页固定为 **`Tabs` > `Tab` > 内容**：`Tab` 是运行期结构节点，**不再展开删除**；
  页签标题在 `Tab.config.props.label`（可选 `name` / `lazy` / `disabled` / `closable`）。
- 兼容：已有的 `TabPanelPage` 只能留在 `Tab` 内，并保留 `config.props.title`。
- 影响：`page-generate` / `page-generate-from-plan` / `page-modify` / 修复的结果里会稳定出现 `Tab` 节点；
  `PageSchemaValidator` 也允许 `Tab`。
- 迁移过去的 20 个页面本身就是这个结构，如果编辑器和渲染器已能正常显示这些页面，**不需要改**；
  只需要确认新建页面（AI 生成）里的 `Tab` 能正常编辑（页签标题来自 `config.props.label`）和渲染。

### 1.3 记忆台账页

- 无需改。评测失败自动生成的 4 条 `auto-eval` pending 项，文案已按检查码区分
  （`validated` / `errors` / `parseOk` / `schema` 各有独立说明），刷新即可看到。

---

## 2. 物料管理：按模块映射（核心新增）

### 2.1 字段与接口（后端已就绪）

| 接口 | 变化 |
|---|---|
| `GET /api/modules/detail` | 新增 `materialSpaceIds: string[]`（该模块关联的空间，不含默认空间） |
| `POST /api/modules/material-spaces` | 新增：`{moduleId, spaceIds}` 全量替换关联空间（原子），返回更新后的模块 |
| `POST /api/modules/update` | 支持可选 `materialSpaceIds`（不传不改） |
| `POST /api/materials/spaces/list` | 支持可选 `moduleId`：只返回关联到该模块的空间（不含默认空间） |
| `POST /api/materials/list` | `moduleId` 口径改为**只含关联空间**（不含默认空间）；不传 = 全部空间 |

字段定义与错误码见 [`前端对接-物料管理.md`](./前端对接-物料管理.md) §2 / §3.1 / §3.6 / §4.1。

### 2.2 前端改动

1. **关联空间已经在模块详情维护**：保存时可改用 `POST /api/modules/material-spaces` 一次原子完成
   （也可继续用 `spaces/update` 逐个改）——详见
   [`前端改动清单-模块关联物料空间与页面必选模块.md`](./前端改动清单-模块关联物料空间与页面必选模块.md)。
2. **物料列表**：`moduleId` 不再包含默认空间；默认空间不可关联（`1200`）。
3. **新建页面**：`POST /api/pages/create` 现在必须带 `moduleId`（缺失/不存在返回 `1001`）。

> AI 生成页面时后端会自动按模块取物料并注入（`platformResources.materials`），
> 前端不需要传 moduleId，也不需要新组件协议：物料 URL 就是普通 `src`/`icon`/`backgroundImage` 等字段的值。

### 2.3 物料接 Agent 对话（需核对 Agent 对话页）

- 新增只读工具 **`list_materials`**（查询物料库，图片 / 图标 / JSON；不支持上传/修改）。
- 步骤 `tool` 新增 `list_materials` → 前端工具名映射加「查询物料」；未知 tool 原样显示也能兜底。
- Run 结果新增 `agent.kind = "materials"`，`summary = { total, items }`；
  `items` 最多 20 条，每条 `{name, type, url, tags}`（`type` 为 `image` / `icon` / `json`）。
  前端可把它渲染成素材列表（缩略图用 `url`），或只显示总数。
- 证据/契约文档：[`Agent前端对接-完整版.md`](./Agent前端对接-完整版.md) §1.4 / §5.8 / §9.1 / §9.4（已更新）。

---

## 3. 交给前端的文件

| 文件 | 给前端看什么 |
|---|---|
| **本文** [`前端改动清单-Agent记忆与物料管理.md`](./前端改动清单-Agent记忆与物料管理.md) | 总清单（先看这个） |
| [`前端对接-物料管理.md`](./前端对接-物料管理.md) | 物料接口完整契约（重点 §3.1 `moduleId`、§3.6 空间、§4.1 按模块绑定/筛选） |
| [`Agent前端对接-完整版.md`](./Agent前端对接-完整版.md) | Agent Run 契约（新增 `list_materials` / `kind=materials`，§5.8 / §9.1 / §9.4） |
| [`前端对接-生成质量-完整版.md`](./前端对接-生成质量-完整版.md) | Agent 记忆页 + 评测页唯一现行契约（§5.2 / §5.3 / §5.6 已同步本次字段） |
| [`前端改动清单-评测页可读性.md`](./前端改动清单-评测页可读性.md) | 评测页具体改动（必改 5 个文件，按文件列） |

> 前 4 份是「契约」，最后 1 份是「改动步骤」；建议前端按「本文 → 评测页清单 → 两份契约」的顺序看。

---

## 4. 验收

- 模块详情返回 `materialSpaceIds`；`POST /api/modules/material-spaces` 可一次关联多个空间/解除关联。
- `spaces/list { moduleId }` 只返回关联空间；`materials/list { moduleId }` 只返回这些空间的物料。
- `POST /api/pages/create` 不带 `moduleId` 返回 `1001`；带有效 `moduleId` 创建页面归属该模块。
- Agent 对话里查物料：步骤显示「查询物料」，结果为 `kind=materials`；能列出 `summary.items`（至少名称/链接）。
- AI 生成含标签页的页面：结构是 `Tabs > Tab > 内容`，页签标题取自 `Tab.config.props.label`，
  编辑器能正常编辑、渲染器能正常显示。
- 评测页可读性按 [`前端改动清单-评测页可读性.md`](./前端改动清单-评测页可读性.md) §3 验收。

---

## 5. 后端当前状态（供联调）

- 服务：gateway 8080 / free-page 8082 / free-ai 8083 / free-knowledge 8084 / free-eval 8087 均 UP。
- 当前模块：`2112373170365976578`（新能源-陕西，slug `new-energy-shaanxi`）；
  空间「风行测控」已绑定该模块，默认空间为共享。
- 实测：`POST /api/materials/list {moduleId: 2112373170365976578}` → 277 条；不存在的模块 → 0 条。
- 评测集：`v2-2026-12-18`，9 题已激活；最近对照 run：`off 2026-12-18-150241` vs `auto 2026-12-18-151443`
  （usable 7/9 → 8/9，需求符合率 0.879 → 0.932）。
