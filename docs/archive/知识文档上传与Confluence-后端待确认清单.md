# 知识文档上传与 Confluence 导入：后端待确认清单

> 2026-11-06 · 提出方：管理端前端
> 依据契约：[`前端对接-知识文档上传与Confluence.md`](../前端对接-知识文档上传与Confluence.md)（下称「对接文档」）
> 范围：`/api/knowledge/documents/**` 的上传、Confluence 单页导入、空间同步、列表 / 详情 / 任务记录

前端 P2 已按现有契约实现完毕。下面 12 项是契约没有覆盖、或者契约内部自相矛盾的地方。
**第 1 节（6 项）会直接影响实现正确性，建议联调前给出书面结论**；其余可以在联调中确认。
每项都写了「前端现状」，即当前的临时假设——契约确定后前端会把对应的兜底删掉。

## 0. 结论速览

> **后端已于 2026-11-06 逐项书面答复，并已改代码 + 契约文档。详细结论见 §6。**
> 前端可以删除 §4 中的兜底逻辑（1.1 / 1.2 / 1.4 / 1.5 / 1.6 均可简化）。
>
> 📄 **可直接分发给前端的答复稿**：
> [`前端对接-知识文档上传与Confluence-后端答复.md`](./前端对接-知识文档上传与Confluence-后端答复.md)
> （含结论速览、前端待办清单、变更清单与联调环境说明）。

| #   | 主题                                            | 需要的动作                                | 优先级 | 后端结论 |
| --- | ----------------------------------------------- | ----------------------------------------- | ------ | -------- |
| 1   | 追加版本时未传的 metadata 是保留还是重置        | 定语义 + 更新对接文档 §2.1                | P0     | ✅ 保留原值 |
| 2   | `title` 缺省顺序会让追加版本覆盖原标题          | 定语义（建议 append 优先已有标题）        | P0     | ✅ 已改为优先原标题 |
| 3   | `ImportResultVO` 是否包含 `sourceSpace`         | 二选一，统一 §2.2 / §3 / §9               | P0     | ✅ 已新增字段 |
| 4   | 1200 同时表示「功能不可用」与「上游失败」       | 拆码或提供可判别字段                      | P0     | ✅ 拆为 1201 / 1202 |
| 5   | `failFast` 中断 / 列表拉取失败时的错误响应      | 明确已处理页面是否落库 + 带部分统计       | P0     | ✅ 已落库，message 带进度 |
| 6   | `truncated` 的推进语义（断点还是重扫）          | 明确分页排序与再次同步的推进方式          | P0     | ✅ 新增 `start` / `nextStart` 游标 |
| 7   | 已归档的 Confluence 文档重新出现时的状态        | 明确恢复策略                              | P1     | ✅ 自动恢复 `active` |
| 8   | 同一 `spaceKey` 的并发保护                      | 明确行为与错误码                          | P1     | ✅ Redis 租约，冲突 1103 |
| 9   | 能否提供 Confluence 可用性探测                  | 提供查询接口或配置下发                    | P1     | ✅ 新增 `GET confluence/status` |
| 10  | 超时链路：网关 / Nginx / SLB 是否已放大         | 运维确认 + 给出最坏耗时                   | P1     | ⚠️ 网关不限时，Nginx/SLB 待运维确认 |
| 11  | 网关拒绝大文件（413 / 空 body）的响应形态       | 确认是否返回可解析信封                    | P1     | ⚠️ 网关层超限不是标准信封，业务层超限是 1001 |
| 12  | 列表默认是否过滤 `archived`、是否支持按来源筛选 | 产品口径 + 是否需要新增 `sourceType` 筛选 | P2     | ✅ 默认不过滤（保持），新增 `sourceType` 筛选 |

---

## 1. 需要书面答复（P0）

### 1.1 追加版本时，未传的 metadata 是「保留原值」还是「回落默认值」？

**契约现状**：对接文档 §2.1 只对 `tags` 明确了「不传时：新建为 `[]`，更新**保留原标签**」，
`title` / `moduleId` / `docType` / `sensitivity` 在传了 `documentId` 时的语义没有写。

**问题**：`moduleId` 的既有语义是「不传表示全局」，它与「保留原值」互斥。
如果后端实际按「不传 = 全局」处理，那么一次追加版本就会把文档从归属模块里踢出去，
而前端和用户都无从察觉。

**需要确认**：

- 传 `documentId` 时，四个字段不传分别是保留原值还是回落默认值？
- 特别是 `moduleId`：不传 = 全局，还是不传 = 保留原模块？
- 如果坚持「不传 = 默认值」，请明确告知——前端需要在 payload 里全量回传现有值。

**前端现状**：`DocumentUploadDialog` 的追加模式（`mode="append"`）已经把文档现有的
`title / moduleId / docType / sensitivity / tags` **全部显式回传**，以免依赖未写明的默认行为。
副作用是用户无法在追加时只改内容、不改 metadata。

**建议**：append 场景统一为「不传 = 保留原值」，并补进 §2.1。这样前端的 payload 可以精简。

### 1.2 `title` 缺省顺序会让追加版本覆盖原标题

**契约现状**：§2.1 的 `title` 缺省顺序为
「解析器给出的标题线索 → 文件名去扩展名 → 已有文档标题（传了 `documentId` 时）→ `未命名文档`」。

**问题**：按这个顺序，追加时上传 `需求说明书.pdf`，若 PDF 解析不出标题，
标题会被改成 `需求说明书`，覆盖原文档标题。用户的感知是「只是更新内容，标题却被改了」。

**需要确认**：

- 传 `documentId` 时，「已有文档标题」是否应该排在「文件名」之前？
- 或者约定：传 `documentId` 时默认不改标题，只有显式传 `title` 才改。

**前端现状**：同 1.1，追加模式显式回传原标题，绕过了这个问题。

### 1.3 `ImportResultVO` 是否包含 `sourceSpace`？

**契约现状自相矛盾**：

- §3 写「响应同样是 `ImportResultVO`，`sourceType=confluence`、`sourceRef=pageId`、**`sourceSpace=spaceKey`**、`sourceVersion=页面版本号`」；
- §2.2 的字段表里没有 `sourceSpace`；
- §9 的 `ImportResultVO` TS 类型里也没有。

**需要确认**：Confluence 单页导入的响应到底返不返 `sourceSpace`？

**建议**：若返回，补进 §2.2 与 §9，并注明 `manual` / `upload` 下为 `null`；若不返回，修正 §3 的表述。

**前端现状**：按 §9 建的类型，**未声明也未消费** `sourceSpace`（列表与详情里另外有该字段，不受影响）。

### 1.4 1200 同时承载「功能不可用」与「上游失败」，前端只能靠文案猜测

**契约现状**：以下场景全部返回 1200：

| 场景                                               | 前端应有的行为                       |
| -------------------------------------------------- | ------------------------------------ |
| Confluence 未启用 / 未配置 base-url / 未配置白名单 | **隐藏或禁用入口**，不能引导用户重试 |
| Confluence 上游 401 / 403 / 404 / 超时             | 展示脱敏提示，**允许重试**           |
| 上传或 Confluence 页面正文为空（扫描件）           | 提示「扫描件请先 OCR」               |

三类行为完全不同，但 `code` 一样。前端目前只能对 message 做正则匹配
（`/未启用|未配置|白名单|allow-?list/i`）来区分第一类和后两类——**后端一改文案就会失效**。

**建议（任选其一，按可行性排序）**：

1. **拆码**（首选）：
   - `1201` = Confluence 不可用（未启用 / 未配置 base-url / 未配置 host-allowlist）
   - `1202` = Confluence 上游失败（401/403/404/超时 / 正文为空）
   - `1200` 保留给其它可重试的业务失败
2. **信封增加判定字段**：如 `data.reason = "confluence_disabled" | "confluence_upstream"`。
3. **兜底方案**：约定不可用类错误的 message 使用固定前缀（如 `CONFLUENCE_DISABLED: `），
   并把「未启用」「未配置 base-url」「未配置 host-allowlist（启用时必须显式配置）」
   三条最终文案固定下来，前端按前缀锚定判定。

**需要确认**：采用哪种方案；若采用方案 3，请给出三条最终文案。

**前端现状**：采用方案 3 的思路（正则），且**只在命中时才禁用入口**，
避免把「上游 404」误判成「功能不可用」而永久隐藏入口。

### 1.5 `failFast=true` 中断 / 列表拉取失败时，前端拿不到进度

**契约现状**：§4 写「只有列表拉取失败或 `failFast=true` 中断时，才返回非 0（1200），且该次任务记为失败」。

**需要确认**：

- 在中断之前已经 `created / updated` 的页面是否已经落库？（按语义应该是已落库的）
- 失败响应里能否带上部分统计（`scanned / created / updated / failed`）？

**建议**：错误信封的 `data` 里带一份与 `ConfluenceSyncResultVO` 同构的部分统计，
或至少在 message 里给出「已处理 N 页，新建 X、更新 Y」。否则用户点完同步只看到一句报错，
不知道内部到底跑到哪一步，会倾向于立刻重跑。

**前端现状**：失败时只展示 message，并追加一句「同步可能仍在后台执行，请刷新列表或到任务记录查看」。

### 1.6 `truncated=true` 之后，再次同步是断点续传还是重扫？

**契约现状**：§4 写「`truncated=true` 表示空间还有下一页未处理，可再次同步」，
但没写遍历顺序和推进机制。

**问题**：如果每次同步都从第一页开始扫，靠「页面版本相同则跳过正文拉取」来推进，
那么当同步期间有新页面不断创建、或排序不稳定时，可能出现**永远扫不到尾部**的情况。
前端目前提示「已同步前 N 个，可再次同步」，但如果推进不单调，这个提示会误导用户。

**需要确认**：

- 空间分页的排序依据是什么（`createdAt` / `updatedAt` / pageId）？是否稳定？
- 每次同步的 `limit` 是「前 limit 页」还是「未处理的 limit 页」？
- 长期跑下来，一次完整的空间能否保证在有限次同步内收敛？

---

## 2. 需要确认的边界与配置（P1）

### 2.1 已归档的 Confluence 文档，页面重新出现时是否自动恢复 `active`？

**契约现状**：§4 只写了 `archiveMissing=true` 且满足完整同步条件时，把本次未出现的文档
置为 `archived`（只改状态，不删版本与切块）。**反向行为没有写**。

**问题**：用户看到文档是「已归档」，但同步结果里它又被计为 `updated`——状态与统计对不上。

**需要确认**：再次同步到已归档页面时，是否会恢复为 `active`？恢复是否计 `updated`？
如果恢复需要显式操作，请说明前端应该如何提示。

### 2.2 同一 `spaceKey` 的并发保护

前端已经在同步期间锁住弹窗、禁用按钮，但两个管理员（或两个标签页）可能同时发起。

**需要确认**：已有一轮同步在执行时，第二轮请求会怎样——

- 拒绝？请给出明确错误码（例如 1100 或新增的冲突码），前端据此提示「已有同步在进行」；
- 排队？
- 还是并发执行、两边同时写同一批文档？

### 2.3 能否提供 Confluence 可用性探测？

前端目前只能在**第一次调用失败**后才能发现「Confluence 未启用」，
之后在本次会话内禁用入口（刷新页面后又会重新尝试一次）。

**建议**：提供一个只读的可用性接口，例如：

```http
GET /api/knowledge/documents/confluence/status
→ R<{ enabled: boolean; baseUrlHosts: string[]; allowlist?: string[] }>
```

或者把 `enabled` 与允许的 host 列表下发给有权限的角色。
这样前端在打开弹框时就能禁用并说明原因，也能对用户粘贴的 `pageUrl` 做 host 预校验
（目前只能等后端返回 1001「pageUrl host 不在白名单内」）。

### 2.4 超时链路是否已经同步放大（需运维确认）

前端各接口的超时设置：

| 接口                                | 前端超时 |
| ----------------------------------- | -------- |
| `POST /documents/upload`            | 300s     |
| `POST /documents/confluence/import` | 180s     |
| `POST /documents/confluence/sync`   | 600s     |

**需要确认**：

- 网关 / Nginx / SLB 的读超时是否都不小于 600s？否则前端等得到结果，代理先断。
- 同步的最大耗时大概是什么量级？（50 页 × 每页独立拉取 + 切块入库）
- 50 页全量最坏情况下，600s 是否足够？如果不够，是调整 `max-pages-per-sync` 还是调超时？

### 2.5 网关拒绝大文件时的响应形态

对接文档 §8 提到：网关 / Nginx 拒绝大文件时「可能返回 413 或空 body」。

**需要确认**：实际返回的是哪一种？如果是空 body，前端无法解析信封，只能按传输错误兜底。
请确认以下配置已经生效，并告知超限时的真实响应：

- 网关 `spring.codec.max-in-memory-size` ≥ 60MB
- 前置 Nginx `client_max_body_size` ≥ 55m
- 上传上限 `knowledge.upload.max-file-bytes` = 50MB

---

## 3. 产品口径（需一起定）

### 3.1 文档列表默认是否过滤 `archived`

对接文档 §5 明确：`status` 不传时**不过滤状态**，归档文档也会出现在列表里。

**问题**：管理端默认视图会混入已归档文档，用户可能误以为它们还在生效。

**需要确定**：管理端默认视图只看 `active`，还是「全部状态」？
这需要前端传不同的参数，属于产品口径，请后端一并确认是否有其它调用方依赖「不传 = 全部」。

### 3.2 是否需要支持按来源（`sourceType`）筛选

对接文档 §5 明确：`DocumentListDTO` 没有 `sourceType` 筛选，传了会被忽略。

**问题**：接入上传与 Confluence 之后，「只看某一来源的文档」是自然的运营诉求。
前端做客户端过滤在分页下是错的（只能过滤当前页）。

**需要确认**：是否计划在 `DocumentListDTO` 增加 `sourceType` 筛选？
若要加，给出枚举值与是否多选。

---

## 4. 前端目前的兜底逻辑（供后端评估影响）

| #   | 前端假设                                        | 前端行为                                                       | 契约确定后可简化 |
| --- | ----------------------------------------------- | -------------------------------------------------------------- | ---------------- |
| 1.1 | 追加时未传 metadata 可能被重置                  | 全量回传现有 `title / moduleId / docType / sensitivity / tags` | ✅ 可删          |
| 1.2 | 追加时 `title` 可能被文件名覆盖                 | 显式回传原标题                                                 | ✅ 可删          |
| 1.3 | `ImportResultVO` 无 `sourceSpace`               | 不声明、不消费                                                 | 取决于结论       |
| 1.4 | 1200 未配置类错误文案含「未启用/未配置/白名单」 | 正则匹配后才禁用入口                                           | ✅ 拆码后可删    |
| 1.5 | 同步失败时无进度信息                            | 提示用户去任务记录确认，不自动重跑                             | ✅ 可增强        |
| 1.6 | 无法判断是否收敛                                | 提示「已同步前 N 个，可再次同步」                              | ✅ 可增强        |

---

## 5. 联调验证项（已对齐、无需答复）

以下行为按对接文档实现，联调时会逐条验证：

- [ ] 上传 `.md` / `.pdf` / `.docx`：`sourceType=upload`，`sourceRef` 为文件名，`sourceVersion` 为 16 位 hash
- [ ] 带 `documentId` 再传同一文件：`unchanged=true`，版本号不变；不带则新建第二个文档
- [ ] `.doc`、伪装扩展名的文件、超 50MB：返回 1001，不是 5000
- [ ] 扫描版 PDF：返回 1200，message 可读
- [ ] Confluence 单页导入两次：第二次 `unchanged=true`
- [ ] 空间同步 `failed>0` 时展示「部分成功」；`truncated=true` 时提示可再次同步
- [ ] 任务列表可按 `jobType=confluence_sync` 过滤；`stage=synced_partial` 的任务 `status=succeeded`
- [ ] 列表来源列对 `manual / upload / confluence` 三种来源显示正确

---

## 附：建议的错误码草案

供 1.4 讨论时参考，命名可调整：

| code   | 含义                                                          | 前端处理                 |
| ------ | ------------------------------------------------------------- | ------------------------ |
| `0`    | 成功（同步接口可能内含单页失败，见 `failed` / `errors`）      | 按结果渲染               |
| `1001` | 参数 / 文件问题（保持现状）                                   | 展示 message，让用户修正 |
| `1100` | 资源不存在（`documentId` 不存在，保持现状）                   | 刷新后重选               |
| `1201` | **新增**：Confluence 不可用（未启用 / 未配置 / 白名单未配置） | 禁用入口，不提示重试     |
| `1202` | **新增**：Confluence 上游失败（401/403/404/超时 / 正文为空）  | 展示脱敏提示，允许重试   |
| `1200` | 其它可重试的业务失败（保持现状）                              | 展示 message             |
| `5000` | 服务端异常（保持现状）                                        | 通用错误提示             |

> 若新增错误码会破坏既有调用方，方案 3（固定 message 前缀）同样可以接受，
> 只需把三条「不可用」文案的最终版本固定下来。

---

## 6. 后端书面答复（2026-11-06）

> 结论均已落到代码与契约文档：
> [`前端对接-知识文档上传与Confluence.md`](../前端对接-知识文档上传与Confluence.md) 与
> [`知识文档上传与Confluence导入.md`](../知识文档上传与Confluence导入.md)。
> 前端可删除 §4 中对应兜底。

### 6.1 追加版本时未传的 metadata：**保留原值**

传了 `documentId` 时：

| 字段 | 不传时的行为 |
| --- | --- |
| `title` | 保留已有文档标题（见 6.2） |
| `moduleId` | **保留原归属**；「不传 = 全局」只适用于新建文档 |
| `docType` | 保留原值（不会回落 `other`） |
| `sensitivity` | 保留原值（不会回落 `internal`） |
| `tags` | 保留原标签（不会清空为 `[]`） |

- 新建文档时才是：`moduleId` 不传 = 全局；`docType` 默认 `other`；`sensitivity` 默认 `internal`；`tags` 默认 `[]`。
- 目前 **没有「清空 moduleId / 清空 tags」的表达**（`null` 一律视为保留）。如果产品需要「移回全局」或「清空标签」，
  请提需求，我们再补显式字段（例如 `moduleId: 0` 或单独的清空动作），不要用空字符串绕过。
- 前端的追加模式可以只回传 `documentId` + `file`，metadata 只在用户主动修改时才传。

### 6.2 `title` 缺省顺序：**追加时优先保留原标题**

最终顺序（`documents/upload`）：

1. 显式传入的 `title`；
2. 传了 `documentId` → **已有文档标题**；
3. 解析器标题线索（PDF 大标题 / DOCX 标题样式 / Markdown 一级标题）；
4. 文件名去扩展名；
5. `未命名文档`。

Confluence 单页导入 / 空间同步是例外：标题固定取 **Confluence 页面标题**（页面改标题后再次导入会同步更新），
因为没有「用户指定标题」的入口。

### 6.3 `ImportResultVO`：**包含 `sourceSpace`**

- 已新增字段 `sourceSpace`：`upload` / `manual` 为 `null`，`confluence` 为 spaceKey。
- 对接文档 §2.2 字段表、§9 TS 类型、后端文档 §2.1 均已同步。
- 前端需要把它加进 `ImportResultVO` 类型（不消费也不影响，但别再标成「后端不返回」）。

### 6.4 错误码：**拆分 1201 / 1202**

采用你方建议的方案 1（拆码）：

| code | `ResultCode` | 含义 | 前端处理 |
| --- | --- | --- | --- |
| `1201` | `CONFLUENCE_UNAVAILABLE` | Confluence 未启用 / 未配置 base-url、token、host-allowlist / base-url host 不在白名单 | **禁用或隐藏入口，不引导重试** |
| `1202` | `CONFLUENCE_UPSTREAM` | 上游 401/403/404、超时、页面无正文、响应解析失败、列表拉取失败、分页链接不合法 | 展示脱敏提示，**可以重试** |
| `1200` | `BUSINESS_ERROR` | 上传正文为空（扫描件）、`failFast` 中断、其它业务失败 | 展示 `message` |
| `1001` | `PARAM_ERROR` | `pageUrl` / `pageId` / host 白名单 / `limit` / `start` / 枚举非法 | 让用户修正参数 |
| `1103` | `CONFLICT` | 同一 spaceKey 已有同步任务 | 提示稍后，禁用按钮 |

- 1201 的 `message` 直接可用，例如「Confluence 未启用」「Confluence 未配置 base-url」
  「Confluence 未配置 host-allowlist（启用时必须显式配置）」「Confluence base-url host 不在白名单内」。
- 1202 的 `message` 已脱敏（不含 token / 响应体），可直接展示。
- 注意 `pageUrl` 的 host 不在白名单仍属 **1001**（请求参数问题），不是 1201（配置问题）。
- **非 Confluence 链接有专门提示**：语雀 / 飞书 / Notion / 腾讯文档 / 石墨 / 金山 / WPS 等链接会在
  「Confluence 是否配置」校验之前被识别，返回 1001，message 直接给出平台名称与替代方案
  （导出 Markdown / Word / PDF 后走上传接口），不会再得到笼统的「未配置」或「提取 pageId 失败」。
- 其他 1001 文案也补全了上下文：host 不在白名单时列出实际域名与允许域名；无法提取 pageId 时
  给出支持的链接格式；`pageId` 非数字时回显当前值（最多 64 字符）。
- 前端之前对 1200 message 的正则匹配可以删掉，改为按 code 分流。

### 6.5 `failFast` / 列表拉取失败：**已处理页面各自提交，不回滚；message 带进度**

- 逐页调用 `importMarkdown`，每页一个独立事务：中断前已新建 / 已更新的页面**已落库**，不会回滚。
- `failFast=true` 中断返回 **1200**，message 形如：
  `Confluence 同步中断（已处理 7 页：新建 3、更新 2、未变 1、失败 1）：<脱敏原因>`。
- 列表拉取失败返回 **1202**，message 形如 `Confluence 列表拉取失败：<脱敏原因>`。
- 错误响应是标准 `R.fail`，**`data` 为 null，不提供结构化的部分统计**。前端直接用 `message` 展示即可；
  需要精确数字时刷新文档列表，或查 `jobs/list?jobType=confluence_sync` 的任务记录。
  （如果确实需要 `data` 里返回同构统计，请单独提需求，属于契约变更。）

### 6.6 `truncated`：**游标续扫，不再「每次从 0 重扫」**

新增请求字段 `start`（默认 0）与响应字段 `nextStart`：

- `limit` 现在是「从 `start` 起最多扫描多少页」，不是「前 limit 页」。
- 空间大于一次 `limit` 时：`truncated=true` 且 `nextStart` 有值；下一次请求把 `nextStart` 作为 `start` 传回。
- 循环直到 `truncated=false` 即完成一轮完整扫描。
- `nextStart` 优先取 Confluence `_links.next` 里的 `start` 参数，取不到时按 `start + 已收集页数` 推算；
  前端**不要自己用 `start + limit` 累加**（服务端过滤 / 跳过空 id 时可能不一致）。
- 排序由 Confluence REST 的 `start` 偏移决定，我们不做二次排序；同步期间如果有页面被删除 / 新建，
  偏移可能轻微漂移，属于上游分页的固有限制。建议把 `limit` 调大（默认 50、上限 200）减少轮次。
- 单次扫描最多跟 100 次上游分页（防死循环）；超出返回 1202「Confluence 分页次数超过上限」。
- **归档只发生在完整同步**：`archiveMissing=true` 且 `start=0`、`label` 为空、`truncated=false`、`failed=0`。
  带 `start` 的续扫永不归档，避免把「这次没扫到的页」误判为消失。

### 6.7 归档文档重新出现：**自动恢复 `active`**

- 单页导入 / 空间同步中页面版本变化 → 走正文导入，导入链路会把 `archived` 恢复为 `active`。
- 空间同步中页面版本未变（跳过正文）但文档是 `archived` → 现在也会主动恢复为 `active`（本次新增）。
- 计数口径：内容未变仍记 `unchanged`，内容变化记 `updated`；「恢复状态」本身不单独计数、
  也不影响 `created`。前端看到「已归档」文档出现在 `unchanged` 里是正常的。

### 6.8 同一 spaceKey 并发：**拒绝，返回 1103**

- 使用 Redis 租约 `knowledge:confluence:sync:{spaceKey}`（`SET NX PX`），默认 TTL 30 分钟
  （`knowledge.confluence.sync-lock-ttl`），正常结束主动释放（Lua compare-and-delete）。
- 第二个并发请求返回 **1103**「该空间已有同步任务正在执行，请稍后重试」，不排队、不并发写。
- Redis 不可用时 **fail-open**（与项目其它租约一致）：同步继续执行，此时并发保护失效。
- 配置校验（1201）在抢锁之前，所以「未配置」永远返回 1201，不会因为锁返回 1103。

### 6.9 Confluence 可用性探测：**已提供**

`GET /api/knowledge/documents/confluence/status`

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

- 不发起上游请求、不返回 token；`configured=false` 时 `reason` 是中文原因。
- 打开弹框 / 页面初始化时调用一次即可；`configured=false` 时禁用入口并把 `reason` 放进 tooltip。
- `allowedHosts` 可做 `pageUrl` 的前置提示，但最终判定以服务端 1001 为准。

### 6.10 超时链路

| 环节 | 现状 |
| --- | --- |
| 网关 | `/api/knowledge/**` **未设置响应超时**（只有 `/api/ai/**` 路由放宽到 240s），不会在网关侧按 600s 切断；连接超时默认 45s（仅建连） |
| free-knowledge | Confluence 单次上游读超时默认 15s；逐页顺序处理，无整体超时 |
| Nginx / SLB | 仓库内无法配置，**需运维确认**读超时 ≥ 900s、`client_max_body_size 55m` |

最坏耗时估算（50 页、全部上游超时）：`50 × 15s ≈ 750s`，**600s 可能不够**。建议二选一：

- 前端同步超时提到 **900s**；或
- `limit` 设为 30，用 `nextStart` 循环（每次约 ≤450s），体验上也更容易展示进度。

`failFast=true` 时遇到第一个失败就中断，最坏耗时显著下降，但会中断整批。

### 6.11 网关拒绝大文件

- **业务层超限**（文件已到达 free-knowledge，超过 `knowledge.upload.max-file-bytes` = 50MB）→ 标准信封 **1001**。
- **网关层超限**（超过 `spring.codec.max-in-memory-size`，默认 60MB）→ Spring Cloud Gateway 抛
  `DataBufferLimitException`，返回 **500 + 非标准 body（通常为空）**，拿不到业务 code。
- **Nginx 层超限**（`client_max_body_size` 小于文件）→ 通常是 **413 + HTML**，同样不是信封。
- 结论：前端必须把「非 2xx 或 body 不是 JSON」统一按「文件过大 / 传输失败」处理。
  正常路径下 60MB 网关缓冲 > 55MB 请求上限 > 50MB 业务上限，用户会先拿到 1001。
  这三层配置已在仓库内生效（`GATEWAY_CODEC_MAX_IN_MEMORY_SIZE=60MB`、
  `KNOWLEDGE_UPLOAD_MAX_BYTES=52428800`），Nginx 参数需运维确认。

### 6.12 列表默认状态与来源筛选

- **默认不过滤 `archived`（保持现状）**：后端无其它内部调用方依赖该接口（知识检索、页面索引、组件同步
  都不走 `documents/list`），所以改默认值不会影响后端；但这是对外契约变更，
  建议**管理端自己显式传 `status: "active"`**，后端继续保持「不传 = 全部」。
- 补充：归档文档不会被检索命中（`search` 与内部 `/internal/knowledge/retrieve` 只取 `active`），
  所以列表里看到不等于「仍生效」。
- **新增 `sourceType` 筛选**：`DocumentListDTO.sourceType`，单值 `manual` / `api` / `upload` / `confluence`，
  不传 = 全部，非法值返回 1001。**不支持多选**；确实需要多选时前端分多次请求，或再提需求扩展为数组。

