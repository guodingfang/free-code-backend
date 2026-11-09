# 知识文档上传与 Confluence 导入（P2）

## 1. 目标与链路

free-knowledge 原先只接受 `POST /api/knowledge/documents/import` 的 JSON `contentMd`（人工先转 Markdown）。
P2 增加「各种来源 → 规范 Markdown」的解析层，再复用原有入库链路：

```
multipart 文件 / Confluence Storage XHTML
        │
        ▼
DocumentTypeDetector（扩展名 + magic bytes + 来源）
        ▼
DocumentParser（markdown | text | pdf | docx | confluence）→ 规范 Markdown
        ▼
DocumentService.importMarkdown
  ├─ MarkdownParser → MarkdownChunker（切块）
  ├─ ContentHash（markdown + parserVersion + 切块参数）→ 幂等判定
  ├─ rq_document / rq_document_version / rq_chunk
  └─ Mongo rq_doc_contents（format=markdown，sourceFormat=parserId）
```

**只保存转换后的 Markdown**，不保存原始文件（不落 MySQL / Mongo / MinIO / 磁盘）。
切块仍以 `embedding_status=none` 入库，后续由 `EmbeddingAutoTask` 或手动 `embedding/rebuild` 补齐向量。

## 2. 接口

统一 `POST`、`R<T>`、HTTP 200，业务成败看 `code`。上传接口是 multipart，其余是 JSON。

### 2.1 文件上传

`POST /api/knowledge/documents/upload`
`Content-Type: multipart/form-data`

| part | 必填 | 说明 |
| --- | --- | --- |
| `file` | 是 | `.md` / `.markdown` / `.txt` / `.pdf` / `.docx` |
| `documentId` | 否 | 追加版本到已有文档 |
| `title` | 否 | 缺省顺序见下；**追加版本时优先保留原标题** |
| `moduleId` / `docType` / `sensitivity` | 否 | 同 `documents/import` 语义；追加时**不传即保留原值** |
| `tags` | 否 | 重复 part 或逗号分隔（`,` / `，`）；不传时新建为 `[]`、追加保留原标签 |

`title` 缺省顺序：

1. 显式传入的 `title`；
2. **传了 `documentId` 时：已有文档标题**（只更新内容不应意外改标题）；
3. 解析器标题线索（PDF 大标题 / DOCX 标题样式 / Markdown 一级标题）；
4. 文件名去扩展名；
5. `未命名文档`。

传 `documentId` 时，`moduleId` / `docType` / `sensitivity` / `tags` 未传一律保留原值
（`moduleId` 的「不传 = 全局」只适用于新建文档）。

响应 `R<ImportResultVO>`，新增字段：

| 字段 | 说明 |
| --- | --- |
| `sourceType` | `upload` |
| `sourceRef` | 原始文件名（净化后，最长 255） |
| `sourceSpace` | 上传为 `null`；Confluence 为 spaceKey |
| `sourceVersion` | 文件 SHA-256 前 16 位 |
| `unchanged` | 内容 hash 未变时为 `true`，不创建新版本 |

```bash
curl -s -X POST 'http://localhost:8084/api/knowledge/documents/upload' \
  -H 'X-User-Id: 1' -H 'X-Username: tester' \
  -F 'file=@D:/tmp/需求.pdf;type=application/pdf' \
  -F 'title=需求文档' -F 'moduleId=100' -F 'docType=requirement' \
  -F 'tags=需求' -F 'tags=指标'
```

`unchanged=true` 只在**传了 `documentId`** 且转换后的 Markdown 与已有版本 `contentHash` 一致时出现：
不建版本、不重新切块、不记 `ingest` 任务，只更新来源追踪（标题仅在显式传 `title` 时才改）；
不传 `documentId` 时永远新建文档。
归档（`archived`）文档在再次成功导入正文（新建版本或命中 `unchanged`）时会自动恢复为 `active`。

### 2.2 Confluence 单页导入

`POST /api/knowledge/documents/confluence/import`

```json
{
  "pageUrl": "https://confluence.example.com/pages/123456/Requirement",
  "pageId": null,
  "moduleId": 100,
  "docType": "requirement",
  "tags": ["需求"],
  "sensitivity": "internal"
}
```

- `pageUrl` / `pageId` 二选一；`pageId` 必须是纯数字。
- 实际请求永远打到配置的 `knowledge.confluence.base-url`，`pageUrl` 只用于提取 pageId。
- 按 `source_type=confluence + source_ref=pageId` 定位已有文档并追加版本；标题取页面标题。
- 相同内容重复导入返回 `unchanged=true`；页面版本未变时空间同步会直接跳过正文拉取。
- Confluence 未启用 / 未配置 base-url、token、host-allowlist → **1201**；
  上游 401/403/404、超时、页面无正文、响应解析失败 → **1202**；
  `pageUrl` 不合法 / host 不在白名单 / 无法提取 pageId → 1001。
- 非 Confluence 链接会被**先行识别**并返回 1001（即使 Confluence 未配置）：
  语雀 `yuque.com`、飞书 `feishu.cn` / `larksuite.com`、Notion `notion.so` / `notion.site`、
  腾讯文档 `docs.qq.com`、石墨 `shimo.im`、金山 `kdocs.cn`、WPS `wps.cn`。
  message 明确指出平台，并引导导出 Markdown / Word / PDF 后走 `documents/upload`。
- 其余 1001 文案也带具体原因：host 不在白名单时列出实际域名与允许域名；
  提取不到 pageId 时给出支持的链接格式；`pageId` 非数字时给出当前值（截断到 64 字符）。

### 2.3 Confluence 空间同步

`POST /api/knowledge/documents/confluence/sync`

```json
{
  "spaceKey": "ENG",
  "label": null,
  "limit": 50,
  "start": 0,
  "moduleId": 100,
  "docType": "requirement",
  "tags": ["需求"],
  "sensitivity": "internal",
  "failFast": false,
  "archiveMissing": false
}
```

- `limit` 缺省 50，上限 `knowledge.confluence.max-pages-per-sync`（默认 200）；超上限返回 1001，不静默截断。
- `start` 是空间列表的**起始偏移**（0 起，默认 0）。`limit` 是「从 start 起最多扫描多少页」。
  空间大于一次 `limit` 时，响应 `truncated=true` 并给出 `nextStart`；下一次同步把它原样传回即可续扫。
  不带 `start` 的请求行为与之前一致（从 0 开始）。
- 列表按 `spaceKey + type=page + status=current` 分页；`label` 可选。
- 单页失败默认记入 `errors`（最多 50 条，`errorsTruncated=true`）并继续；`failFast=true` 立即中断，
  异常 message 带已处理页数（新建 / 更新 / 未变 / 失败）。
- 同一 `spaceKey` 同一时间只允许一轮同步：Redis 租约 `knowledge:confluence:sync:{spaceKey}`，
  默认 TTL 30 分钟（`knowledge.confluence.sync-lock-ttl`），正常结束主动释放；
  并发请求返回 **1103**「该空间已有同步任务正在执行」。Redis 异常时 fail-open（不阻塞同步）。
- `archiveMissing=true` 时，只有「完整同步」（`start=0`、无 label、未截断、无失败）才把该 space 下
  本次未出现的 Confluence 文档置为 `archived`（只改元数据，不删版本/切块）。默认 false。
  带 `start` 的续扫不会归档。
- 已归档的 Confluence 文档如果再次被同步到（新建版本或内容未变），会自动恢复为 `active`，
  并相应计入 `updated` / `unchanged`。

响应 `ConfluenceSyncResultVO`：

| 字段 | 说明 |
| --- | --- |
| `spaceKey` / `scanned` | 空间与本次扫描页数 |
| `created` / `updated` / `unchanged` / `failed` | 分类计数 |
| `archived` | 本次归档数 |
| `truncated` | 列表还有下一页（达到 limit） |
| `nextStart` | 续扫游标；`truncated=true` 时传给下一次的 `start`，否则为 null |
| `errors` / `errorsTruncated` | 失败明细（pageId: 原因，已脱敏） |
| `jobId` / `costMs` | 汇总任务与耗时 |

`code=0` 只代表列表拉取成功，可能有单页失败（看 `failed` / `errors`）；
列表拉取失败或 `failFast` 中断返回非 0（1202 / 1200），且已处理页面已各自提交、不会回滚。

> 空间同步整体记一条 `rq_job(jobType=confluence_sync)`；逐页默认不记 `ingest` 任务
> （`record-page-jobs=false`）。上传与单页导入仍记 `ingest`。

### 2.4 Confluence 可用性探测

`GET /api/knowledge/documents/confluence/status`

只读返回配置状态，**不发起上游请求**，也不返回 token：

```json
{
  "enabled": true,
  "configured": true,
  "reason": null,
  "baseUrlHost": "confluence.example.com",
  "allowedHosts": ["confluence.example.com"]
}
```

`configured=false` 时 `reason` 给出中文原因（未启用 / 未配置 base-url / 未配置 token /
base-url 配置不合法 / 未配置 host-allowlist / host 不在白名单），前端据此禁用入口并展示原因，
不要引导用户重试。

## 3. 解析规则与限制

| 解析器 | parserId | parserVersion | 说明 |
| --- | --- | --- | --- |
| Markdown | `markdown` | `md-v1` | 原样直通，仅统一换行；与 JSON import 共用 parserVersion |
| 纯文本 | `text` | `text-v1` | 空行分段，行首 `#` / `>` / 列表 / 代码围栏等转义 |
| PDF | `pdf` | `pdf-v1` | PDFBox 3，按字号推断标题、删除页眉页脚与页码 |
| DOCX | `docx` | `docx-v1` | POI XWPF，标题样式/大纲级别、GFM 表格、粗斜体、链接、图片占位 |
| Confluence | `confluence` | `confluence-v1` | Storage XHTML → Markdown（jsoup，不加载外部资源） |

`parserVersion` 参与 `ContentHash`：解析规则或库版本变化会改变输出时必须 bump，否则幂等判定会失真。

判定规则：

- 扩展名优先，magic bytes 交叉校验；浏览器上报的 Content-Type 只作为无扩展名时的线索。
- `.doc` 直接返回 1001：「不支持旧版 .doc 文件，请另存为 .docx 后重试」。
- PDF 前 1024 字节必须含 `%PDF-`；DOCX 必须是 ZIP 且含 `[Content_Types].xml` 与 `word/document.xml`；
  文本拒绝 NUL 与高比例控制字符（UTF-16 BOM 除外）。
- 编码：UTF-8（去 BOM）→ UTF-16 BOM → GB18030 回退。

已知限制：

- PDF：只提取文本层，**不做 OCR**（扫描件返回 1200）；表格按文本流提取、多栏可能交错；
  缺少 ToUnicode 的 CJK PDF 可能乱码。
- DOCX：只支持 `.docx`；合并单元格、有序列表编号、修订痕迹、文本框/页眉页脚做近似或忽略。
- Confluence：不做子页面/附件递归；未知宏有 rich-text-body 就渲染，否则丢弃并记 warning。

## 4. 数据与迁移

`rq_document` 新增：

| 列 | 说明 |
| --- | --- |
| `source_ref` | upload=文件名 / confluence=pageId |
| `source_space` | confluence=spaceKey |
| `source_version` | confluence=页面版本号 / upload=文件 sha256 前 16 位 |
| `idx_source (source_type, source_ref)` | 来源定位 |
| `idx_source_space (source_type, source_space)` | 空间同步/归档 |

- `sql/V8__init_knowledge.sql` 已包含上述列与索引（全新数据卷）。
- 已有数据卷手工执行：`docker exec -i free-mysql mysql -uroot -proot < sql/V12__document_source.sql`。
- 初始化脚本按文件名字典序执行，`V10` / `V11` / `V12` 都**先于** `V1__*`（字符 `0`/`1`/`2` < `_`）。
  V12 会先建库并用 `information_schema` 判断表/列/索引是否存在，可重复执行；V10/V11 同理。
  它们的效果已写进 `V1__init_page.sql` / `V1__init_system.sql`，因此全新数据卷不依赖早期 V1x 脚本。
  该顺序已用空数据卷 MySQL 容器实测通过。
- 不建 `(source_type, source_ref)` 唯一索引：上传文件名允许重复；Confluence 并发重复由服务层
  `findSource` 兜底。

Mongo `rq_doc_contents` 新增 `sourceFormat`（markdown/text/pdf/docx/confluence），`format` 仍为 `markdown`；
旧文档该字段为 null。`documents/detail`、`documents/list`、`import`/`upload` 响应均带来源字段。

## 5. 配置

两处 yml 必须同时改：`free-knowledge/src/main/resources/application.yml` 与
`docs/nacos/free-knowledge.yml`。

```yaml
spring:
  servlet:
    multipart:
      enabled: true
      max-file-size: ${KNOWLEDGE_UPLOAD_MAX_FILE_SIZE:50MB}
      max-request-size: ${KNOWLEDGE_UPLOAD_MAX_REQUEST_SIZE:55MB}
      file-size-threshold: 1MB

knowledge:
  upload:
    max-file-bytes: ${KNOWLEDGE_UPLOAD_MAX_BYTES:52428800}
    max-pdf-pages: ${KNOWLEDGE_UPLOAD_MAX_PDF_PAGES:500}
    allowed-extensions: md,markdown,txt,pdf,docx
  confluence:
    enabled: ${KNOWLEDGE_CONFLUENCE_ENABLED:false}
    base-url: ${KNOWLEDGE_CONFLUENCE_BASE_URL:}
    token: ${KNOWLEDGE_CONFLUENCE_TOKEN:}
    username: ${KNOWLEDGE_CONFLUENCE_USERNAME:}
    host-allowlist: ${KNOWLEDGE_CONFLUENCE_HOST_ALLOWLIST:}
    connect-timeout: ${KNOWLEDGE_CONFLUENCE_CONNECT_TIMEOUT:3s}
    read-timeout: ${KNOWLEDGE_CONFLUENCE_READ_TIMEOUT:15s}
    page-size: ${KNOWLEDGE_CONFLUENCE_PAGE_SIZE:50}
    max-pages-per-sync: ${KNOWLEDGE_CONFLUENCE_MAX_PAGES:200}
    max-page-chars: ${KNOWLEDGE_CONFLUENCE_MAX_PAGE_CHARS:5000000}
    fail-fast: ${KNOWLEDGE_CONFLUENCE_FAIL_FAST:false}
    record-page-jobs: ${KNOWLEDGE_CONFLUENCE_RECORD_PAGE_JOBS:false}
    sync-lock-ttl: ${KNOWLEDGE_CONFLUENCE_SYNC_LOCK_TTL:30m}
```

网关（`free-gateway/src/main/resources/application.yml` 与 `docs/nacos/free-gateway.yml`）：

```yaml
spring:
  codec:
    max-in-memory-size: ${GATEWAY_CODEC_MAX_IN_MEMORY_SIZE:60MB}
```

Spring Cloud Gateway 默认 256KB 内存缓冲，不放大时 50MB 上传会在网关层直接失败。
前置 Nginx/SLB 还需 `client_max_body_size 55m`，并放大 Confluence 同步接口的读超时。

## 6. 安全边界

- Confluence `base-url` / `token` / `username` **只从环境变量或 Nacos 注入**，不接受请求传入，
  不写日志、不进入错误文案。
- `host-allowlist` 启用时必填且必须包含 base-url 的 host；`pageUrl` 的 host 必须命中白名单；
  `pageId` 必须纯数字；`_links.next` 必须同源、端口一致、路径以 `/rest/api/content` 开头；3xx 不跟随。
- 上传文件不落盘、不执行、不解析外部实体；DOCX 解析设置 zip bomb 防护阈值。
- 网关与业务服务的边界不变：业务服务仍只 `expose`，不发布宿主机端口。

## 7. 错误码

| 场景 | code |
| --- | --- |
| 缺文件 / 空文件 / 超限 / `.doc` / 扩展名与内容不符 / 加密 PDF / 损坏 DOCX / 无法解码 / `pageId` 非数字 / `pageUrl` 不合法 / host 不在白名单 / `limit` 超上限 | 1001 |
| 正文为空（扫描件、空文档）；`failFast` 中断 | 1200 |
| Confluence 未启用 / 未配置 base-url、token、host-allowlist / base-url host 不在白名单 | 1201 |
| Confluence 上游失败：401/403/404、超时、页面无正文、响应解析失败、列表拉取失败、分页链接不合法 | 1202 |
| `documentId` 不存在 | 1100 |
| 同一 spaceKey 已有同步任务在执行 | 1103 |

**前端分流建议**：1001 校验请求参数不要原样重试；1201 是配置问题（禁用入口，不提示重试）；
1202 可提示「稍后重试」并保留已处理进度；1103 提示「该空间正在同步，请稍后」并禁用按钮；
1200 的 `failFast` 中断可展示 message（含已处理页数）后决定是否续扫。

⚠️ `code=0` 不代表全部页面成功：空间同步可能有 `failed > 0`，前端必须同时检查 `errors`。

## 8. 验证清单

1. 上传 md / pdf / docx → `documents/detail` 检查 `parserVersion`、来源字段、切块预览；
   `ImportResultVO` 含 `sourceType/sourceRef/sourceSpace/sourceVersion/unchanged`。
2. 重复上传同一文件（带 `documentId`）→ `unchanged=true`，版本号不变；不传 `documentId` 时新建标题
   优先取已有文档标题（追加场景）。
3. 等自动向量化一轮（默认 5 分钟）或手动 `embedding/rebuild` → `search?mode=hybrid` 有命中。
4. Mongo `rq_doc_contents`：`format=markdown`、`sourceFormat` 正确、`rawText` 为 Markdown，无二进制字段。
5. MySQL 检查 `source_type/source_ref/source_space/source_version` 与 `idx_source`。
6. `jobs/list`：上传/单页为 `ingest`；空间同步一条 `confluence_sync`（默认无逐页 ingest）。
7. 空 MySQL 数据卷起 compose，确认 V12 在 V8 之前执行不报错，最终三列两索引存在。
8. 失败场景：`.doc`、改名伪装、超限（不能是 5000）、加密 PDF、无文本层 PDF、损坏 DOCX、
   Confluence 未配置（1201）/ 白名单拒绝（1001）/ 302 / 404（1202）、单页失败不影响整批。
9. `GET documents/confluence/status`：未配置时 `configured=false` 且有 `reason`，不返回 token。
10. 游标续扫：空间页数 > `limit` 时 `truncated=true` 且 `nextStart` 有值；把 `nextStart` 作为 `start`
    再调一次，`scanned` 与首次不重叠，且不会触发归档。
11. 并发：同一 `spaceKey` 并行两次同步，第二次返回 1103；Redis 不可用时仍能执行（fail-open）。
12. 归档复活：把某篇 Confluence 文档手工置 `archived`，再同步该页 → 状态回到 `active`。
13. `documents/list` 传 `sourceType=confluence` 只返回该来源；传非法值返回 1001；不传返回全部。
