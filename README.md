# free-code 后端

低代码页面搭建平台的后端服务集合：除了页面、模板、组件、数据源等基础管理能力外，还包含 **AI 生成页面**、**知识库检索**、**生成质量评测**、**Agent 编排**与**物料库**。

前端仓库同名 `free-code`（Vue3 + TypeScript），生产环境页面以 `PageSchema JSON`（`elements` + `elementsMap`）描述。本仓库负责管理端与编辑器所需的全部 API，并保证与前端历史 mock 契约兼容。

## 整体架构

```
浏览器
  │  Authorization: Bearer <JWT>
  ▼
free-gateway :8080           统一入口：路由、JWT 校验、CORS、白名单
  ├── free-system   :8081    认证 / 用户 / 角色 / 菜单 / 日志 / 系统设置 / 看板
  ├── free-page     :8082    页面 / 模板 / 模块 / 组件 / 数据源 / 字典 / 变量 / 样式集 / 物料
  ├── free-ai       :8083    AI 对话、页面规划与生成、质量记忆（Agent 记忆）
  ├── free-knowledge:8084    知识文档、检索、指标、页面索引、组件能力
  ├── free-eval     :8087    评测用例 / 策略 / 任务 / 回归
  └── /api/agent/**          转发到外部 Python Agent 服务 :8085
```

- 出网关的唯一对外端口是 **8080**；业务服务只 `expose`、不向宿主机发布端口。业务服务信任网关注入的 `X-User-Id` / `X-Username` / `X-Token-Jti`，所以不要把业务服务直接暴露出去。
- 业务服务之间不做共享表访问，需要数据时走 HTTP（经 Nacos 服务发现 + LoadBalancer）。
- 每个服务都暴露 `GET /health`，Actuator 只开 `health` / `info`。
- 配套的 Python 服务在另一个仓库 `free-code-python`：
  - `free-agent`（8085）：Agent 编排，调用 free-ai / free-knowledge 完成 plan → generate → 修复；
  - `free-ocr`（8086）：OCR 引擎，由 free-knowledge 调用，处理扫描件 / 图片入库。

## 服务职责

| 模块 | 端口 | 存储 | 职责 |
| --- | --- | --- | --- |
| `free-common` | — | — | 公共库：`R` / `PageResult` / 业务异常 / 统一响应码 / 用户上下文 / `@RequirePerm` / 健康检查 / Jackson 配置 |
| `free-gateway` | 8080 | Redis | WebFlux 网关：有序路由表、JWT 验签、黑名单、注入用户头、CORS；白名单仅放行匿名只读资源 |
| `free-system` | 8081 | MySQL `free_system` + Redis | 登录 / 刷新令牌 / 登出、用户 / 角色 / 菜单 / 权限码、审计日志、系统设置、看板 |
| `free-page` | 8082 | MySQL `free_page` + Mongo `free_page` + Redis | 页面 CRUD、版本快照、多环境部署（test/pre/prod）、页面 ACL；模板、模块、组件（结构存 Mongo）、数据源、字典、变量、样式集；**物料库** |
| `free-ai` | 8083 | Mongo `free_ai` + Redis | AI 对话 SSE、页面规划 / 生成 / 修复、会话历史、参考图、生成质量指标与「Agent 记忆」 |
| `free-knowledge` | 8084 | MySQL + Mongo `free_knowledge` + Redis + Qdrant | 文档解析与入库、OCR / 语雀 / Confluence 来源、切块检索（关键词 / 向量混合）、指标、关联、页面索引、组件能力、任务队列 |
| `free-eval` | 8087 | Mongo `free_eval` + Redis | 评测用例、策略、批量评测任务、生成结果回归检查 |

### 核心能力说明

**页面域（free-page）**
- 页面 Schema 与大 JSON（模板、组件描述符 / 组合内容）存 MongoDB，元数据在 MySQL。
- 页面发布生成版本快照，`pg_page_env` 维护版本到环境（test / pre / prod）的指针；`published` 接口可按环境匿名读取已部署页面。
- 页面级 ACL 支持按用户 / 角色授予 `view/edit/publish/delete`；无 ACL 记录时保持登录可访问。
- **物料库**：上传图片、图标（含 SVG / ICO）、JSON 配置、任意通用文件，元数据在 `pg_material`，二进制在 Mongo GridFS bucket `page_materials`（与 AI 参考图 `ai_images` 隔离）。物料按**空间**（一级容器，默认空间兜底、历史物料启动自动回填）归属，用**标签**（最多 10 个）横向筛选。组件里只保存物料 URL（`/api/materials/asset?key=...`，随机 key、匿名可读），移动空间或改标签不影响已引用页面。软删除保留文件与 URL，避免已上线页面裂图。

**AI 域（free-ai）**
- 15 个场景：`page_generate`、`page_modify`、`page_plan`、`page_generate_from_plan`、`page_repair`，以及 10 个结构化场景（接口 / 结构 / Mock / 契约 / 文案 / 动作 / 变量 / 字典 / 诊断 / 样式）。
- 页面生成走「规划 → 确认 → 生成」链路，失败时自动校验并最多修复一轮；Plan 草稿落 Mongo 带 7 天 TTL。
- 上游为 OpenAI 兼容的标准对话接口（`/chat/completions`），支持任意兼容厂商与模型；`/api/ai/chat/stream` 用 SSE 流式返回，是统一响应体格式的唯一例外。
- AI 参考图：`POST /api/ai/images/upload` 拿 `imageId` 后随请求传入，仅给模型理解需求，**不进 PageSchema**，7 天过期。
- 生成质量（对外页面名「Agent 记忆」）：埋点记录生成 / 评测 / 人工采纳，自动沉淀规则、范例、变体；规则在 plan / act / reason 分层注入，有关联的 A/B 与采用率口径。

**知识域（free-knowledge）**
- 文档来源：Markdown / 文本 / PDF / DOCX / 图片 / 扫描件 OCR / 语雀 / Confluence；统一先转规范 Markdown 再切块入库。
- 解析器按格式组成链，PDF 优先文本层，无文本才走 `free-ocr`；大扫描件转异步任务。
- 检索支持 `keyword`（MySQL ngram 全文）与 `hybrid`（关键词 + 向量 + Qdrant，RRF 融合，缺向量能力时自动回退 keyword）。
- 指标与数据源 / 页面 / 文档关联；页面发布回调重建页面索引；组件能力目录定时同步。
- 任务中心记录导入 / 重建 / 向量化 / OCR 等执行日志与异步队列。

**评测域（free-eval）**
- 管理评测用例、策略与能力规则，批量执行生成并校验期望；结果落 Mongo，`free-ai` 侧提供生成质量看板与入选候选的入口。

## 技术栈

| 项 | 版本 / 选型 |
| --- | --- |
| 语言 | Java 17 |
| 框架 | Spring Boot 3.2.6、Spring Cloud 2023.0.2、Spring Cloud Alibaba 2023.0.1.2 |
| 网关 | Spring Cloud Gateway（WebFlux，独立于 `free-common`） |
| 持久化 | MySQL 8.0（MyBatis-Plus 3.5.5）、MongoDB 7（Spring Data MongoDB）、Redis 7 |
| 服务发现 / 配置 | Nacos 2.3.2（`bootstrap.yml` 读远端配置） |
| 检索 | Qdrant 1.12（向量）、MySQL FULLTEXT + ngram（关键词） |
| 文档处理 | PDFBox 3、Apache POI、commonmark、jsoup |
| 认证 | JWT（auth0 java-jwt，HS256）+ Redis 刷新令牌 / 黑名单 |
| 接口文档 | Knife4j 4.4 / OpenAPI 3 |
| 对象映射 | MapStruct 1.6.3、Lombok |

## 仓库结构

```
free-code/
├── free-common/          公共模块（servlet 栈、被业务服务依赖）
├── free-gateway/         网关
├── free-system/          系统域
├── free-page/            页面域（含物料）
├── free-knowledge/       知识域
├── free-ai/              AI 域
├── free-eval/            评测域
├── sql/                  MySQL 初始化与增量迁移脚本（V1…）
├── docs/                 设计 / 前端对接文档与 Nacos 配置模板（nacos/）
├── scripts/              本地启动与运维脚本
├── docker-compose.yml    基础设施 + 全部服务编排
├── .env.example          环境变量模板（复制为 .env，真实密钥不要提交）
└── CLAUDE.md             仓库开发约定（改代码前值得读）
```

## 快速开始

### 前置条件

- JDK 17、Maven 3.9+
- Docker（本地基础设施：MySQL 3306、MongoDB 27017、Redis 6379、Nacos 8848）
- 可选：Ollama（本地 embedding，默认模型 `bge-m3`）、Qdrant（向量检索）

### 1. 启动基础设施

```bash
cp .env.example .env        # 按需填写 AI_API_KEY 等
docker compose up -d mysql mongodb redis nacos
# 需要向量检索时：
docker compose up -d qdrant ollama
docker exec free-ollama ollama pull bge-m3
```

初始化 SQL 在 `sql/` 下，按文件名顺序执行。已有数据卷不会自动重跑增量脚本，需要手工执行对应 `Vxx__*.sql`（例如物料库的 `V27__page_material.sql`、空间标签的 `V28__material_space_tag.sql`）。

### 2. 构建与运行

```bash
# 全量构建（包含可执行 fat jar）
mvn clean package -DskipTests

# 只构建某个服务及其依赖
mvn -pl free-page -am clean package -DskipTests

# 本地起 5 个服务（system / page / knowledge / ai / gateway）
pwsh -File scripts/run-dev.ps1
pwsh -File scripts/run-dev.ps1 -Only system,page

# free-ai 单独启动前先确认 .env 里有 AI_API_KEY，脚本会校验 /api/ai/config
pwsh -File scripts/run-free-ai.ps1

# free-eval 需要评测账号密码
pwsh -File scripts/run-free-eval.ps1
```

也可以直接用 Docker Compose 全量启动：

```bash
docker compose up -d --build
```

⚠️ 每个服务都有 `application.yml` 与 `docs/nacos/<服务>.yml` 两份配置，**Nacos 会覆盖本地**，涉及配置的改动两处都要改并发布到 Nacos。常用环境变量见 `.env.example`。

### 3. 验证

```bash
mvn test                    # 全量单元测试，不依赖外部服务
mvn -pl free-page -am test  # 只跑页面域测试
mvn -pl free-ai -am test    # 只跑 AI 域测试
```

服务启动后访问 `http://localhost:8080/health`（网关）或各服务自己的 `/health`。登录走 `POST /api/auth/login`，其余接口携带 `Authorization: Bearer <token>`。

## 接口约定

- 统一响应：`{ "code": 0, "data": ..., "message": "成功" }`；业务成败看 `code`，HTTP 状态码基本恒为 200。
- 只用 `GET` 和 `POST`；不带路径参数：
  - 列表：`POST /api/xxx/list`（分页、筛选放 body）
  - 详情：`GET /api/xxx/detail?id=`
  - 写入：`POST /api/xxx/create|update|delete|publish|...`
- 主要业务码：`0` 成功、`1001` 参数错误、`1002` 未认证、`1003` 权限缓存未同步（重登）、`1004` 无权限、`1100` 不存在、`1101` 已存在、`1102` 存在关联引用、`1103` 资源冲突、`1200` 业务校验失败、`1201-1206` 外部能力不可用 / 上游失败、`5000` 服务端异常。
- 时间统一返回 `yyyy-MM-dd HH:mm:ss`（北京时间）；雪花 ID 序列化为字符串。
- 特殊接口：`POST /api/ai/chat/stream` 成功时返回 SSE（`text/event-stream`）；`GET /api/materials/asset?key=` 等二进制接口直接返回文件字节，不走 `R`。

### 主要路由前缀

| 前缀 | 归属 | 说明 |
| --- | --- | --- |
| `/api/auth`、`/api/users`、`/api/roles`、`/api/menus`、`/api/logs`、`/api/system`、`/api/dashboard` | free-system | 认证、权限、系统管理 |
| `/api/pages`、`/api/templates`、`/api/modules`、`/api/components`、`/api/dataSources`、`/api/dicts`、`/api/variables`、`/api/styleSets` | free-page | 页面与资源管理 |
| `/api/materials` | free-page | 物料、空间、标签；`/api/materials/asset` 匿名可读 |
| `/api/knowledge` | free-knowledge | 文档、检索、指标、任务等 |
| `/api/ai` | free-ai / free-eval | `/api/ai/eval/**` 评测路由到 free-eval（growth / variant / candidates 仍在 free-ai），其余到 free-ai |
| `/api/agent` | free-agent（Python） | Agent 编排，需 JWT |

## 数据存储约定

- MySQL：`free_system`（用户 / 权限 / 菜单 / 审计 / 设置）、`free_page`（页面元数据、组件注册、数据源、字典、变量、物料）、`free_knowledge`（文档、切块、指标、关联、索引、任务）。
- MongoDB：`free_page`（页面 Schema、模板 Schema、组件描述符、物料 GridFS）、`free_ai`（会话、消息、Plan 草稿、参考图 `ai_images`、生成质量数据）、`free_knowledge`（文档内容、页面逻辑快照、原件 GridFS）、`free_eval`（评测用例 / 运行结果）。
- GridFS bucket：`ai_images`（AI 参考图，7 天 TTL）、`rq_doc_originals`（知识库原件）、`page_materials`（物料，永久）。
- Redis：令牌 / 权限快照 / 字典缓存、AI 配额与并发位、任务锁等；具体 key 定义见各服务 `application.yml` 与设计文档。

## 开发注意

- **不要直接暴露业务服务端口**，网关负责鉴权，业务服务信任 `X-User-Id`。
- 业务配置改动需同步 `application.yml` 与 `docs/nacos/`。
- `.env`、真实密钥不要提交；`AI_API_KEY` 等生产前必须替换并在上游轮换。
- 新增接口遵循「只用 GET/POST、统一 `R`、详情 query 参数」约定，并更新对应前端对接文档。
- 数据库脚本用 `V<编号>__<说明>.sql` 命名；全新数据卷用 `V1__init_*.sql`，已有数据卷手工执行增量脚本。

## 文档

- 设计与全量档案：`docs/SpringCloud后端服务设计文档.md`、`docs/free-code-项目技术文档.md`、`docs/AI与知识域设计文档.md`
- 前端对接：`docs/前端对接文档.md`、`docs/前端对接-物料管理.md`、`docs/前端对接-图片识别.md` 等
- 文档索引：`docs/README.md`；开发约定：`CLAUDE.md`
