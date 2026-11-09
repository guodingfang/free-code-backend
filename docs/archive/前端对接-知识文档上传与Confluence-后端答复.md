# 知识文档上传与 Confluence：前端待确认清单 · 后端答复

> 2026-11-06 · 后端 → 管理端前端
> 对应前端提问：[`知识文档上传与Confluence-后端待确认清单.md`](./知识文档上传与Confluence-后端待确认清单.md)
> 契约全文：[`前端对接-知识文档上传与Confluence.md`](../前端对接-知识文档上传与Confluence.md)
> 结论落地形态：**代码 + 契约文档 + OpenAPI 快照三处已对齐**，本文是可直接分发的答复。

## 0. 一句话结论

12 项**全部有书面结论**，其中 10 项已改代码、2 项（超时链路 / 网关大文件）属于运维配置，仓库内已尽力但需运维确认。
前端在 §4 里列的兜底逻辑，除 1.3 需要补一个类型字段外，**其余都可以删掉**。

| # | 主题 | 结论 | 前端要做什么 |
| --- | --- | --- | --- |
| 1.1 | 追加版本时未传的 metadata | **保留原值** | 追加模式只需传 `documentId` + `file`，metadata 改动时再传 |
| 1.2 | `title` 缺省顺序 | **追加时优先保留原标题** | 删掉「显式回传原标题」的兜底 |
| 1.3 | `ImportResultVO.sourceSpace` | **返回** | 类型里补 `sourceSpace: string \| null` |
| 1.4 | 1200 一码多义 | **拆为 1201 / 1202** | 删掉 message 正则，改为按 code 分流 |
| 1.5 | `failFast` / 列表失败无进度 | **已处理页已落库，message 带进度** | 直接展示 message，不需要自动重跑 |
| 1.6 | `truncated` 推进语义 | **新增 `start` / `nextStart` 游标续扫** | 用 `nextStart` 循环，别自己 `start + limit` |
| 2.1 | 归档文档重新出现 | **自动恢复 `active`** | 无需额外操作，刷新列表即可 |
| 2.2 | 同 `spaceKey` 并发 | **拒绝，返回 1103** | 1103 时禁用按钮并提示「该空间正在同步」 |
| 2.3 | Confluence 可用性探测 | **新增 `GET /documents/confluence/status`** | 打开弹框时调一次，`configured=false` 隐藏入口 |
| 2.4 | 超时链路 | 网关不限时；最坏 ≈750s，**600s 可能不够** | 同步超时建议提到 **900s**，或 `limit=30` + 续扫 |
| 2.5 | 网关拒大文件 | 业务层 `1001`；网关层 `500+空body`；Nginx `413+HTML` | 「非 2xx 或非 JSON」统一按传输失败处理 |
| 3.1 | 列表默认是否过滤 `archived` | **默认不过滤**（保持现状） | 需要只看正常文档时显式传 `"status":"active"` |
| 3.2 | 按来源筛选 | **新增 `sourceType` 服务端筛选** | 用下拉框筛来源，别在前端分页后过滤 |

---

## 1. P0 六项详解

### 1.1 追加版本时未传的 metadata：保留原值

传了 `documentId` 时：

| 字段 | 不传时的行为 |
| --- | --- |
| `title` | 保留已有文档标题（见 1.2） |
| `moduleId` | **保留原归属**；「不传 = 全局」只适用于新建文档 |
| `docType` | 保留原值（不会回落 `other`） |
| `sensitivity` | 保留原值（不会回落 `internal`） |
| `tags` | 保留原标签（不会清空为 `[]`） |

- 新建文档时才是：`moduleId` 不传 = 全局；`docType` 默认 `other`；`sensitivity` 默认 `internal`；`tags` 默认 `[]`。
- **目前没有「清空 moduleId / 清空 tags」的表达**（`null` 一律视为保留）。
  如果产品需要「移回全局」或「清空标签」，请提需求，后端再补显式字段（例如 `moduleId: 0` 或单独的清空动作），
  不要用空字符串绕过。
- **前端可以简化**：追加模式只传 `documentId` + `file`，用户主动改了哪项才传哪项。

### 1.2 `title` 缺省顺序：追加时优先保留原标题

`POST /documents/upload` 的最终顺序：

1. 显式传入的 `title`；
2. 传了 `documentId` → **已有文档标题**；
3. 解析器标题线索（PDF 大标题 / DOCX 标题样式 / Markdown 一级标题）；
4. 文件名去扩展名；
5. `未命名文档`。

Confluence 单页导入 / 空间同步是例外：标题固定取 **Confluence 页面标题**（页面改标题后再导入会同步更新），
因为没有「用户指定标题」的入口。

**前端可以删掉**追加模式下显式回传 `title` 的兜底。

### 1.3 `ImportResultVO` 包含 `sourceSpace`

- `upload` / `manual` 为 `null`；`confluence` 为 spaceKey。
- 契约文档 §2.2 字段表、§9 TS 类型已同步。

```ts
export interface ImportResultVO {
  // ...原有字段
  sourceType: SourceType
  sourceRef: string | null
  sourceSpace: string | null   // ← 新增
  sourceVersion: string | null
  unchanged: boolean
}
```

不消费也不影响，但别再把它标成「后端不返回」。

### 1.4 错误码拆分为 1201 / 1202

采用前端建议的方案 1（拆码）：

| code | `ResultCode` | 含义 | 前端处理 |
| --- | --- | --- | --- |
| `1201` | `CONFLUENCE_UNAVAILABLE` | Confluence 未启用 / 未配置 base-url、token、host-allowlist / base-url host 不在白名单 | **禁用或隐藏入口，不引导重试** |
| `1202` | `CONFLUENCE_UPSTREAM` | 上游 401/403/404、超时、页面无正文、响应解析失败、列表拉取失败、分页链接不合法 | 展示脱敏提示，**可以重试** |
| `1200` | `BUSINESS_ERROR` | 上传正文为空（扫描件）、`failFast` 中断、其它业务失败 | 展示 `message` |
| `1001` | `PARAM_ERROR` | `pageUrl` / `pageId` / host 白名单 / `limit` / `start` / 枚举非法 | 让用户修正参数 |
| `1103` | `CONFLICT` | 同一 spaceKey 已有同步任务 | 提示稍后，禁用按钮 |

- 1201 的 `message` 可直接展示（「Confluence 未启用」「未配置 token」等）。
- 1202 的 `message` 已脱敏（不含 token / 响应体）。
- `pageUrl` 的 host 不在白名单仍属 **1001**（请求参数问题），不是 1201（配置问题）。
- **前端之前的 message 正则匹配可以删掉**，改为按 code 分流。

### 1.5 `failFast` / 列表拉取失败：已处理页面各自提交，message 带进度

- 逐页调用 `importMarkdown`，每页一个独立事务：中断前已新建 / 已更新的页面**已落库，不会回滚**。
- `failFast=true` 中断返回 **1200**，message 形如：
  `Confluence 同步中断（已处理 7 页：新建 3、更新 2、未变 1、失败 1）：<脱敏原因>`。
- 列表拉取失败返回 **1202**，message 形如 `Confluence 列表拉取失败：<脱敏原因>`。
- 错误响应是标准 `R.fail`，**`data` 为 null，不提供结构化的部分统计**。
  前端直接用 `message` 展示即可；需要精确数字时刷新文档列表，或查 `jobs/list?jobType=confluence_sync`。
  （如需 `data` 里返回同构统计，请单独提需求，属于契约变更。）

### 1.6 `truncated`：游标续扫

新增请求字段 `start`（默认 0）与响应字段 `nextStart`：

- `limit` 现在是「从 `start` 起最多扫描多少页」，不是「前 limit 页」。
- 空间大于一次 `limit` 时：`truncated=true` 且 `nextStart` 有值；下一次请求把 `nextStart` 作为 `start` 传回。
- 循环直到 `truncated=false` 即完成一轮完整扫描。
- `nextStart` 优先取 Confluence `_links.next` 的 `start` 参数，取不到时按 `start + 已收集页数` 推算。
  **前端不要自己用 `start + limit` 累加**（服务端过滤 / 跳过空 id 时可能不一致）。
- 排序由 Confluence REST 的 `start` 偏移决定，后端不做二次排序；同步期间页面增删会有轻微漂移，
  属于上游分页的固有限制。建议把 `limit` 调大（默认 50、上限 200）减少轮次。
- 单次扫描最多跟 100 次上游分页（防死循环）；超出返回 1202「Confluence 分页次数超过上限」。
- **归档只发生在完整同步**：`archiveMissing=true` 且 `start=0`、`label` 为空、`truncated=false`、`failed=0`。
  **带 `start` 的续扫永不归档**。

---

## 2. P1 / P2 六项详解

### 2.1 归档文档重新出现：自动恢复 `active`

- 单页导入 / 空间同步中页面版本变化 → 走正文导入，导入链路会把 `archived` 恢复为 `active`。
- 空间同步中页面版本未变（跳过正文）但文档是 `archived` → **现在也会主动恢复为 `active`**。
- 计数口径：内容未变仍记 `unchanged`，内容变化记 `updated`；「恢复状态」本身不单独计数、
  也不影响 `created`。前端看到「已归档」文档出现在 `unchanged` 里是正常的。

### 2.2 同一 spaceKey 并发：拒绝，返回 1103

- Redis 租约 `knowledge:confluence:sync:{spaceKey}`（`SET NX PX`），默认 TTL 30 分钟
  （`knowledge.confluence.sync-lock-ttl`），正常结束主动释放（Lua compare-and-delete）。
- 第二个并发请求返回 **1103**「该空间已有同步任务正在执行，请稍后重试」，不排队、不并发写。
- Redis 不可用时 **fail-open**：同步继续执行，此时并发保护失效。
- 配置校验（1201）在抢锁之前，所以「未配置」永远返回 1201，不会因为锁返回 1103。

### 2.3 Confluence 可用性探测：已提供

`GET /api/knowledge/documents/confluence/status`（无参数）

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "enabled": true,
    "configured": true,
    "reason": null,
    "baseUrlHost": "confluence.example.com",
    "allowedHosts": ["confluence.example.com"]
  }
}
```

- 不发起上游请求、不返回 token；`configured=false` 时 `reason` 是中文原因
  （未启用 / 未配置 base-url / 未配置 token / base-url 配置不合法 / 未配置 host-allowlist / host 不在白名单）。
- 打开弹框 / 页面初始化时调用一次；`configured=false` 时禁用入口并把 `reason` 放进 tooltip。
- `allowedHosts` 可做 `pageUrl` 的前置提示，但最终判定以服务端 1001 为准。

> 当前开发环境实测：`{"enabled":false,"configured":false,"reason":"Confluence 未启用","baseUrlHost":null,"allowedHosts":[]}`

### 2.4 超时链路

| 环节 | 现状 |
| --- | --- |
| 网关 | `/api/knowledge/**` **未设置响应超时**（只有 `/api/ai/**` 放宽到 240s），不会按 600s 切断；连接超时默认 45s（仅建连） |
| free-knowledge | Confluence 单次上游读超时默认 15s；逐页顺序处理，无整体超时 |
| Nginx / SLB | 仓库内无法配置，**需运维确认**读超时 ≥ 900s、`client_max_body_size 55m` |

最坏耗时估算（50 页、全部上游超时）：`50 × 15s ≈ 750s`，**600s 可能不够**。建议二选一：

- 前端同步超时提到 **900s**；或
- `limit` 设为 30，用 `nextStart` 循环（每次约 ≤450s），体验上也更容易展示进度。

`failFast=true` 时遇到第一个失败就中断，最坏耗时显著下降，但会中断整批。

### 2.5 网关拒绝大文件

- **业务层超限**（文件已到达 free-knowledge，超过 `knowledge.upload.max-file-bytes` = 50MB）→ 标准信封 **1001**。
- **网关层超限**（超过 `spring.codec.max-in-memory-size`，默认 60MB）→ `DataBufferLimitException`，
  返回 **500 + 非标准 body（通常为空）**，拿不到业务 code。
- **Nginx 层超限**（`client_max_body_size` 小于文件）→ 通常 **413 + HTML**，同样不是信封。
- 结论：前端把「非 2xx 或 body 不是 JSON」统一按「文件过大 / 传输失败」处理。
  正常路径下 60MB 网关缓冲 > 55MB 请求上限 > 50MB 业务上限，用户会先拿到 1001。
  这三层配置仓库内已生效（`GATEWAY_CODEC_MAX_IN_MEMORY_SIZE=60MB`、`KNOWLEDGE_UPLOAD_MAX_BYTES=52428800`），
  Nginx 参数需运维确认。

### 2.6 列表默认状态与来源筛选

- **默认不过滤 `archived`（保持现状）**：后端无其它内部调用方依赖该接口。建议**管理端显式传 `status: "active"`**，
  后端继续保持「不传 = 全部」。
- 归档文档不会被检索命中（`search` 与内部 `/internal/knowledge/retrieve` 只取 `active`），
  所以列表里看到不等于「仍生效」。
- **新增 `sourceType` 筛选**：`DocumentListDTO.sourceType`，单值 `manual` / `api` / `upload` / `confluence`，
  不传 = 全部，非法值返回 1001。**不支持多选**；确实需要多选时前端分多次请求，或再提需求扩展为数组。

---

## 3. 额外补充：更具体的错误提示

> 对应「不能导入的内容要有具体错误提示」的要求。

### 3.1 非 Confluence 链接会被先行识别

即使 Confluence 未配置，也会先识别平台并返回 **1001**，不会再得到笼统的「未配置」或「提取 pageId 失败」：

| 域名 | 平台 |
| --- | --- |
| `yuque.com` | 语雀 |
| `feishu.cn` / `larksuite.com` | 飞书 |
| `notion.so` / `notion.site` | Notion |
| `docs.qq.com` | 腾讯文档 |
| `shimo.im` | 石墨文档 |
| `kdocs.cn` | 金山文档 |
| `wps.cn` | WPS 文档 |

message 形如：

> 该链接是语雀文档（fxcktc.yuque.com），当前接口仅支持 Confluence 页面。
> 请将文档导出为 Markdown / Word(.docx) / PDF 后，通过 /api/knowledge/documents/upload 上传。

前端直接展示即可，不需要自己判断平台。

### 3.2 其它 1001 文案也补全了上下文

- host 不在白名单：列出**实际域名 + 允许域名**（含 `allowedHosts` 为空时的「未配置」说明）。
- 无法提取 pageId：给出支持的链接格式（`/pages/{id}/Title` 或 `?pageId={id}`，或直接填 pageId）。
- `pageId` 非数字：回显当前值（最多 64 字符）。

### 3.3 上传侧错误文案

| 场景 | message |
| --- | --- |
| 空文件 | `上传文件为空（文件大小为 0）` |
| 不支持的扩展名 | `不支持的文件类型 .xlsx，仅支持 .md / .markdown / .txt / .pdf / .docx` |
| PDF 伪装 | `文件扩展名是 .pdf，但内容不是有效的 PDF（请确认没有仅修改后缀）` |
| DOCX 伪装 | `文件扩展名是 .docx，但内容不是有效的 Word 文档（请确认没有仅修改后缀）` |
| 无正文 | `未提取到正文（解析器 pdf）：文档可能为空，或内容仅为图片 / 不支持的格式` |
| 缺 part | `缺少上传参数: 'file'` |

---

## 4. 前端待办清单

### 4.1 必改

- [ ] `ImportResultVO` 类型补 `sourceSpace: string | null`
- [ ] 错误分流改为按 **code**：1201 禁用入口 / 1202 可重试 / 1200 展示 message / 1103 禁用按钮；
      删除基于 message 的正则匹配
- [ ] 空间同步接入 `start` / `nextStart` 续扫；**不要**用 `start + limit` 累加
- [ ] 打开 Confluence 弹框时调用 `GET /documents/confluence/status`，`configured=false` 时禁用入口并展示 `reason`
- [ ] 空间同步请求超时提到 **900s**（或改用 `limit=30` 续扫）
- [ ] 「非 2xx 或 body 非 JSON」统一按「文件过大 / 传输失败」处理

### 4.2 可删的兜底

- [ ] 1.1 追加模式不必再全量回传 `title / moduleId / docType / sensitivity / tags`
- [ ] 1.2 不必再显式回传原标题
- [ ] 1.4 message 正则匹配删掉

### 4.3 建议

- [ ] 列表「来源」列按 `sourceType` / `sourceRef` / `sourceSpace` 展示
      （`upload`=文件名、`confluence`=spaceKey/pageId、`manual`=「手动导入」）
- [ ] 需要隐藏归档文档时显式传 `status: "active"`
- [ ] 来源筛选改用服务端 `sourceType`，不要在前端分页后过滤
- [ ] `failed > 0` 展示「部分成功」，`truncated === true` 提示可继续同步并传入 `nextStart`
- [ ] `unchanged=true` 提示语用「内容未变化，已保留版本 vN」，不要写「上传成功」

---

## 5. 变更清单（后端已上线）

### 5.1 新增接口

| 接口 | 说明 |
| --- | --- |
| `POST /api/knowledge/documents/upload` | multipart 上传（`.md/.markdown/.txt/.pdf/.docx`） |
| `POST /api/knowledge/documents/confluence/import` | Confluence 单页导入 |
| `POST /api/knowledge/documents/confluence/sync` | 空间同步（支持 `start` / `nextStart`） |
| `GET /api/knowledge/documents/confluence/status` | 可用性探测 |

### 5.2 新增字段

- `ImportResultVO`：`sourceType` / `sourceRef` / `sourceSpace` / `sourceVersion` / `unchanged`
- `DocumentVO` / `DocumentDetailVO`：`sourceRef` / `sourceSpace` / `sourceVersion`（`sourceType` 原已有）
- `ConfluenceSyncResultVO`：`nextStart`
- `DocumentListDTO`：`sourceType`
- `ConfluenceSyncDTO`：`start`

### 5.3 新增枚举值

- `sourceType`：`upload` / `confluence`（原有 `manual` / `api`）
- `jobType`：`confluence_sync`
- `job.stage`：`synced` / `synced_partial`
- `ResultCode`：1201 `CONFLUENCE_UNAVAILABLE`、1202 `CONFLUENCE_UPSTREAM`

### 5.4 未变的部分

- 旧 `POST /api/knowledge/documents/import`（JSON `contentMd`）契约完全不变，只新增响应字段
- `documents/list`、`documents/detail` 只新增字段，不删不改既有字段
- 其余知识域接口未动

---

## 6. 联调环境说明

- 服务已按最新构建重启（free-knowledge 8084）。
- **当前环境 Confluence 未启用**（`enabled=false`），所以：
  - `confluence/status` 返回 `configured=false` + `reason="Confluence 未启用"`，这是预期行为；
  - 任何 Confluence 导入都会得到 **1201**；
  - 语雀 / 飞书 / Notion 等链接会得到上面 §3.1 的 **1001** 平台提示（已实测）。
- 要真正联调 Confluence，需要配置 `KNOWLEDGE_CONFLUENCE_ENABLED` / `BASE_URL` / `TOKEN` / `HOST_ALLOWLIST`
  并重启 free-knowledge。
- OpenAPI 快照已重新导出（127 paths / 128 operations），见 [`docs/openapi/free-code-api.json`](../openapi/free-code-api.json)。

## 7. 仍需运维确认（不阻塞前端开发）

1. 前置 Nginx / SLB：`client_max_body_size 55m`，同步接口读超时 ≥ 900s
2. Confluence 上游可达性（compose 内 free-knowledge 需能访问目标 Confluence）
