# free-code 平台技术文档

> **本文性质**：全量技术档案，供架构评审、资料准备、交接使用。
> 所有数字、表结构、接口清单均为 **2026-11-25 实地查证**（连库查询 + 代码扫描），非设计推断。
> 代码与本文冲突时以代码为准；本文只描述现状与设计意图。
>
> 对照文档：
> - 逐模块设计细节 → `SpringCloud后端服务设计文档.md`、`AI与知识域设计文档.md`
> - 前端契约 → `前端对接文档.md`、`Agent前端对接-完整版.md`
> - 生成质量专项 → `生成质量-总体设计.md`
> - 新人读代码路线 → `核心代码导读-AI与知识库.md`

---

## 0. 一页速览

| 维度 | 值 |
| --- | --- |
| 系统定位 | 低代码页面搭建平台 + AI 自然语言生成页面 + 知识库驱动生成 + 生成质量自成长 |
| 后端形态 | Spring Cloud Alibaba 微服务，**7 个 Maven 业务模块**，**6 个可运行 Java 服务** + 2 个独立 Python 服务（Agent / OCR） |
| 技术栈 | Java 17 / Spring Boot 3.2.6 / Spring Cloud 2023 / Nacos / MyBatis-Plus / Spring Data MongoDB / Redis / MySQL 8 |
| 代码规模 | 主代码 **696 文件 / 49,600 行**；测试 **104 文件 / 11,603 行**；测试 **785 个**（Java 677 + Python 108） |
| 数据存储 | MySQL 3 库 **35 表**；MongoDB **4 库 26 集合**（业务 22 + 2 组 GridFS 各 2）；Redis（额度/锁/权限快照）；Qdrant（向量，可选） |
| 接口 | **235 个 REST 端点**（经网关统一 `/api/**` 暴露，含 4 个已废弃的评测端点） |
| 组件资产 | 56 个（system 54 + composite 2） |
| 权限 | 16 个按钮权限码 + 24 个菜单/目录（`sys_menu` 共 40 行） |
| 前端 | 独立仓 `free-code-front`（Vue 3 + Vite），本文不含前端实现 |

---

## 1. 系统架构

### 1.1 服务拓扑

```
                        ┌─────────────────────────┐
   浏览器 ──→ 8080 ────→│  free-gateway           │  Spring Cloud Gateway
                        │  统一鉴权 + 路由 + CORS  │  JWT 校验、X-User-Id 注入
                        └───────────┬─────────────┘
                                    │ lb://（Nacos 服务发现）
      ┌──────────────┬──────────────┼──────────────┬──────────────┐
      ↓              ↓              ↓              ↓              ↓
 free-system    free-page     free-knowledge    free-ai       free-eval
   8081           8082            8084           8083           8087
 用户/角色/     页面/版本/      文档/切块/      AI 生成/        评测/判据/
 菜单/审计      组件/数据源     指标/检索       校验/质量       可用率回归
      │              │              │              │              │
      ↓              ↓              ↓              ↓              ↓
   MySQL          MySQL          MySQL         MongoDB        MongoDB
 free_system    free_page    free_knowledge    free_ai       free_eval
      │              │              │              │
      └──────────────┴──────────────┼──────────────┘
                                    ↓
                    MongoDB free_page / free_knowledge
                    （页面 Schema / 文档正文 / 范例池）
                                    ↓
                                  Redis
                              （额度、流锁、权限快照）
                                    ↓
                            Qdrant（可选，语义检索）

   另有 2 个 Python 服务（free-code-python 仓，不经网关对前端暴露业务接口）：
     free-agent 8085  多步 Agent 编排（ReAct 循环，调 Java 的 /api/**）
     free-ocr   8086  扫描件 / 图片 OCR（Java 侧只做页图渲染与编排）
```

> **`free-eval`（8087）是 2026-11-26 从 free-ai 拆出的独立服务**：
> 用例集 / 判据 / 能力规则 / 运行任务 / 可用率回归 / 执行器 / 渲染烟测都归它，
> 数据在独立库 `free_eval`（6 个 `ai_eval_*` 集合）。
> free-ai 只保留生成域（`ai_gen_metrics` 成长看板、`ai_gen_variants` 变体注入）。
> 拆分的理由：评测是"重跑批处理"，生成是"在线低延迟"，两者的扩缩容节奏与故障影响面完全不同；
> 且评测要能独立部署到带 Chrome 的机器上。

**关键点**：8080 是唯一对外入口。6 个业务服务**不发布宿主机端口**（compose 用 `expose`），
因为它们信任 `X-User-Id` 头 —— 一旦直连即可伪造任意用户身份。

### 1.2 端口与模块

| 模块 | 端口 | 职责 | 数据源 |
| --- | --- | --- | --- |
| `free-gateway` | 8080 | 路由、JWT 校验、身份注入、CORS | Redis（令牌黑名单） |
| `free-system` | 8081 | 用户 / 角色 / 菜单权限 / 系统设置 / 审计日志 / 工作台统计 | MySQL `free_system` |
| `free-page` | 8082 | 页面 / 版本 / 环境部署 / 组件 / 数据源 / 字典 / 变量 / 样式集 / 模板 / 页面 ACL | MySQL `free_page` + Mongo `free_page` |
| `free-knowledge` | 8084 | 知识文档 / 解析 / 切块 / 嵌入 / 指标 / 指标-文档关联 / 页面索引 / 异步任务队列 / 组件能力 | MySQL `free_knowledge` + Mongo `free_knowledge` |
| `free-ai` | 8083 | SSE 生成、场景编排、校验修复、会话、图片、**生成域指标（成长看板 / 变体注入）** | MongoDB `free_ai` + Redis |
| `free-eval` | 8087 | **评测全过程**：用例集 / 判据 / 能力规则 / 运行任务队列 / 执行器 / 渲染烟测 / 可用率回归 | MongoDB `free_eval` |
| `free-agent` | 8085 | 多步 Agent（LangGraph），独立 Python 仓 `free-code-python` | 无（通过 HTTP 调其他服务） |
| `free-ocr` | 8086 | 扫描件 / 图片 OCR，独立 Python 仓 `free-code-python` | 无 |

> `free-agent` / `free-ocr` 不在本仓。agent 走 `/api/agent/**` 路由，网关用 `agent.uri` 直连
> （默认 `http://127.0.0.1:8085`），不走 Nacos 注册；ocr 只被 free-knowledge 内部调用。

#### 评测域 vs 生成域的边界（2026-11-26 拆分）

```text
free-eval 拥有：用例集 / 判据 / 能力规则 / 运行任务 / 可用率回归 / 执行器 / 渲染烟测
free-ai   保留：ai_gen_metrics（每次生成的埋点）/ ai_gen_variants（已采纳的注入变体）
```

两组网关路由的**顺序不能颠倒**（都在 `/api/ai/**` 之前）：

```text
/api/ai/eval/growth/**   → free-ai      （成长看板是生成域数据）
/api/ai/eval/variant/**  → free-ai      （变体注入是生成域动作）
/api/ai/eval/**          → free-eval    （其余评测全部归 eval）
/api/ai/**               → free-ai
```

### 1.3 网关路由表

顺序即优先级（精确路径在前）。**新增路由必须注意顺序**，`/api/logs` 与 `/api/logs/**` 要同时写。

| 路径 | 目标 |
| --- | --- |
| `/api/auth/**` | `lb://free-system` |
| `/api/users/**` | `lb://free-system` |
| `/api/roles/**` | `lb://free-system` |
| `/api/menus/**` | `lb://free-system` |
| `/api/logs`、`/api/logs/**` | `lb://free-system` |
| `/api/system`、`/api/system/**` | `lb://free-system` |
| `/api/dashboard/**` | `lb://free-system` |
| `/api/pages/**` | `lb://free-page` |
| `/api/templates/**` | `lb://free-page` |
| `/api/modules/**` | `lb://free-page` |
| `/api/dataSources/**` | `lb://free-page` |
| `/api/variables/**` | `lb://free-page` |
| `/api/components/**` | `lb://free-page` |
| `/api/dicts/**` | `lb://free-page` |
| `/api/styleSets/**` | `lb://free-page` |
| `/api/demo`、`/api/demo/**` | `lb://free-page` |
| `/api/knowledge/**` | `lb://free-knowledge` |
| `/api/ai/eval/growth/**` | `lb://free-ai` |
| `/api/ai/eval/variant/**` | `lb://free-ai` |
| `/api/ai/eval/**` | `lb://free-eval` |
| `/api/ai/**` | `lb://free-ai` |
| `/api/agent/**` | `${agent.uri}`（默认 `http://127.0.0.1:8085`） |

> ⚠️ **绝不能写 `/api/**` → free-page 这种兜底**：`/api/users`、`/api/roles` 不在
> `/api/system/**` 之下，会被错误兜底到 free-page 并返回 5000。

**内部接口不走网关**：`/internal/**`（如 `/internal/knowledge/retrieve`、`/internal/users/names`）
由服务间直连调用，靠 `KNOWLEDGE_INTERNAL_TOKEN` 之类的共享密钥保护，不经过 JWT。

### 1.4 配置管理（Nacos）

- 每个服务 `bootstrap.yml` 声明 `spring.application.name` 与 Nacos 地址；
- 远端配置在 Nacos 的 Data ID `${app}.${ext}`（如 `free-ai.yml`），**只在 bootstrap 阶段读取**；
- 模板同步维护在 `docs/nacos/*.yml`。
- ⚠️ **远端配置会覆盖本地 `application.yml`**，两处都要改，否则本地改了线上不生效。

### 1.5 本地启动顺序

```bash
# 1) 基础设施（只起中间件，应用在 IDE 里跑）
docker compose up -d mysql redis mongo nacos
# 可选：qdrant（语义检索）、ollama（本地 embedding）
docker compose --profile vector up -d qdrant ollama

# 2) 六个 Java 服务（IDE 或命令行，顺序不强制但建议）
#    gateway 8080 → system 8081 → page 8082 → knowledge 8084 → ai 8083 → eval 8087
# 3) Python 服务（独立仓 free-code-python）
python -m free_agent.main      # 8085  Agent
python -m free_ocr.main        # 8086  OCR（可选，需 docker compose --profile ocr）
```

一键脚本：`scripts/run-dev.ps1`（起 Java 服务）、`scripts/run-free-ai.ps1 -Background`（free-ai fat jar）、
`scripts/run-knowledge-dev.ps1`（knowledge + OCR/语雀/Confluence 环境变量）。

#### 各服务的必需环境变量（漏了会"起来了但功能不可用"）

| 服务 | 变量 | 漏了的症状 |
| --- | --- | --- |
| free-ai | `AI_API_KEY`（或配置里的开发默认值） | `/api/ai/config` 返回 `enabled=false`，所有生成报 `1200: AI 服务未配置密钥` |
| free-ai | `KNOWLEDGE_INTERNAL_TOKEN` | 静默跳过知识检索与范例上报（不报错，只是没引用） |
| free-eval | `EVAL_AI_PASSWORD` | 执行器登录失败，任务领取后立刻 failed |
| free-eval | `EVAL_RENDER_ENABLED=true` + Chrome | **`mode=full` 的任务永远不被领取**，会在队列里静默排队 |
| free-knowledge | `KNOWLEDGE_INTERNAL_TOKEN` | `/internal/**` **拒绝所有请求**（默认安全，但 agent 取不到知识） |
| free-knowledge | `KNOWLEDGE_EMBEDDING_*` / `QDRANT_*` | 向量检索不可用，`search?mode=hybrid` 自动退回 keyword |

⚠️ **Windows 打包顺序**：先停服务 → `mvn package` → 起服务。
jar 被 java 进程占用时 `spring-boot:repackage` 会失败，并把 target 里的 jar 打回「无主清单」的薄 jar，
之后 `java -jar` 直接报「jar 中没有主清单属性」。同理 free-ai 运行中 `mvn clean` 会因无法删除
`target/*.jar` 而失败 —— 那是文件锁不是代码错误。

---

## 2. 认证与权限

### 2.1 认证流程

```
POST /api/auth/login  {username, password}
        ↓ free-system 校验 sys_user（BCrypt）
        ↓ 签发 JWT（含 userId / username / exp）
        ↓ 权限快照写入 Redis：sys:perm:{userId} = 权限码集合
        ↓
   前端持有 token，后续请求 Authorization: Bearer <jwt>
        ↓
free-gateway 校验签名与有效期 → 解析出 userId/username
        ↓ 注入 X-User-Id / X-Username 头
        ↓
业务服务从 UserContext（ThreadLocal）读身份
```

**四个端点**：

| 端点 | 用途 |
| --- | --- |
| `POST /api/auth/login` | 用户名密码登录，返回 JWT |
| `POST /api/auth/refresh` | 续期 |
| `POST /api/auth/logout` | 登出（令牌进黑名单） |
| `POST /api/auth/ticket` | 签发一次性票据，供 iframe / 嵌入场景换取登录态 |
| `POST /api/auth/exchange` | 用票据换 JWT |
| `GET /api/auth/user` | 当前用户信息 + 权限码 |

### 2.2 权限模型

**三级**：用户 → 角色（`sys_user_role`）→ 菜单/按钮（`sys_role_menu` → `sys_menu`）。
`sys_menu.type` 区分 `catalog` 目录 / `menu` 菜单 / `button` 按钮权限码。

**16 个按钮权限码**（实地查库，`sys_menu.type='button'`）：

| 权限码 | 含义 | 所属 |
| --- | --- | --- |
| `page:create` | 新建页面 | free-page |
| `page:update` | 编辑页面 | free-page |
| `page:delete` | 删除页面 | free-page |
| `page:publish` | 发布页面 | free-page |
| `page:rollback` | 回滚页面 | free-page |
| `page:acl` | 页面权限 | free-page |
| `knowledge:doc:upload` | 上传文档 | free-knowledge |
| `knowledge:doc:update` | 编辑文档 | free-knowledge |
| `knowledge:doc:delete` | 删除文档 | free-knowledge |
| `knowledge:doc:acl` | 文档权限 | free-knowledge |
| `knowledge:metric:manage` | 指标管理 | free-knowledge |
| `knowledge:task:view` | 任务中心查看 | free-knowledge |
| `knowledge:task:manage` | 任务中心管理 | free-knowledge |
| `knowledge:ops:manage` | 知识运维（重建索引/嵌入/组件同步） | free-knowledge |
| `ai:eval:run` | 发起/取消评测 | free-ai |
| `ai:eval:manage` | 质量口径/规则/建议/变体裁决 | free-ai |

**校验机制**：`@RequirePerm("code")` + `RequirePermAspect`。

| 场景 | 返回码 | 说明 |
| --- | --- | --- |
| 无 token / token 无效 | `1002` | 网关层拦截 |
| 权限快照缓存未命中 | `1003` | **不查库**，直接拒 |
| 快照有效但无该权限码 | `1004` | |
| 拥有 `*` | — | admin 全量放行 |

⚠️ **缓存未命中直接拒**的后果：新建用户或被改权限的用户，必须**先从 free-system 登录一次**
以写入 Redis 快照，否则任何带 `@RequirePerm` 的接口都返回 1003。
直连业务服务的脚本（如用 `X-User-Id` 模拟身份）也受这条约束。

⚠️ **覆盖不全**：`@RequirePerm` 只标在部分接口上。页面/数据源/字典/指标/关联/检索等大量接口
仍只靠「网关鉴权 + 登录态」保护，**没有细粒度权限校验**。这是已知缺口，不是遗漏。

### 2.3 资源级 ACL

两套 ACL，结构一致、作用域不同：

| 表 | 资源 | 权限取值 |
| --- | --- | --- |
| `pg_page_acl` | 页面 | `view` / `edit` / `publish` / `delete` |
| `rq_document_acl` | 知识文档 | `view` / `edit` |

授权主体是 `subject_type`（`user` / `role`）+ `subject_id`，即可以授给用户或角色。

### 2.4 审计

`@AuditLog` + `AuditAspect`，SpEL 解析 `targetId` / `detail`，落 `sys_log`。

**覆盖范围仅 free-system**：用户/角色/菜单的增删改、重置密码、系统设置更新、票据签发。
`refresh` 刻意不记（噪音）。free-page 的写操作**无审计**，失败的调用也不写日志（只在成功后记录）。

### 2.5 安全边界（改动前必读）

1. **业务服务不得发布端口到宿主机** —— 发布即等于开放 `X-User-Id` 伪造入口。
2. **`X-User-Id` 只能由网关注入** —— 业务服务必须无条件信任它，因此绝不能直连。
3. **`.env` 与 `docker-compose.override.yml` 已 gitignore** —— 前者含 API Key / 内部 token，
   后者含本地端口映射。`.env.example` 是唯一入库的模板。
4. **`ai_*` 集合与 `sys_log` 可能含用户原文** —— 指标表刻意只存哈希与计数，不存 prompt 原文。

---

## 3. 数据模型总览

### 3.1 存储分工原则

| 存储 | 存什么 | 为什么 |
| --- | --- | --- |
| **MySQL** | 需要事务、唯一约束、关联查询、分页的**结构化元数据** | 强一致、可 JOIN、可加唯一索引防重 |
| **MongoDB** | 体积大 / 结构可变 / 整体读写的**文档体**（页面 Schema、文档正文、范例） | 单文档原子写、无需 JOIN、避免 TEXT 大字段拖累 MySQL 表 |
| **Redis** | 额度计数、流锁、权限快照、令牌黑名单 | 高频 + 带 TTL |
| **Qdrant** | 切块与页面的向量 | 语义检索（可选能力） |

**核心约定：MySQL 存"指针 + 摘要"，Mongo 存"全文"**。
`pg_page_version.schema_ref` → Mongo `page_schema_versions._id`，
`rq_document_version.content_ref` → Mongo `rq_doc_contents._id`。
这样 MySQL 表始终轻量，Mongo 文档可以很大。

### 3.2 三个 MySQL 库 / 26 个 Mongo 集合

| 库 | 表/集合数 | 归属服务 | 说明 |
| --- | --- | --- | --- |
| `free_system` | 8 表 | free-system | 用户、权限、审计 |
| `free_page` | 14 表 | free-page | 页面、组件、资产 |
| `free_knowledge` | 13 表 | free-knowledge | 文档、切块、指标、任务 |
| （Mongo）`free_page` | 5 集合 | free-page | 页面 Schema 快照、组件描述符、模板 |
| （Mongo）`free_knowledge` | 4 + 2 GridFS | free-knowledge | 文档正文、范例池、页面逻辑、组件观测、原件 |
| （Mongo）`free_ai` | **7 + 2 GridFS** | free-ai | 会话、消息、**生成指标**、变体、建议、图片 |
| （Mongo）`free_eval` | **6 集合** | free-eval | 用例集、判据、能力规则、任务、结果、基线 |

> Mongo 的 4 个集合是 **GridFS 内部集合**（`<bucket>.files` 存元数据 / `<bucket>.chunks` 存分块），
> 由驱动管理，不手工写入：`ai_images`（AI 图片）与 `rq_doc_originals`（知识文档原件）各一组。

⚠️ **`free_ai` 里已无 `ai_eval_*`**（2026-11-26 清理，7 个集合搬到 `free_eval`）。
两库零重名 —— 曾经两库各存一份评测数据，导致"改了一边另一边不生效"，
且 `_class` 字段还指向已删的 `com.free.ai.model.document.*` 类，读取必炸。

### 3.3 当前数据量（2026-11-27 实测）

> 下表用 **`COUNT(*)` 精确统计**（含 `deleted=0` 过滤），不是 `information_schema.table_rows`。
> 后者是 InnoDB 采样估算，实测偏差可达数十倍（`pg_page` 估 182、实际 199），不能用来判断数据量。

| 表/集合 | 活跃行数 | 总行数（含软删） | 说明 |
| --- | --- | --- | --- |
| `rq_chunk` | 5,886 | 5,886 | 知识切块，主要检索单元 |
| `rq_metric_suggestion` | 4,637 | — | 自动识别的待建指标候选（**消化速度远低于产出**） |
| `rq_document` | 365 | 400 | 知识文档主档 |
| `rq_document_version` | 365 | 404 | 文档版本（与文档近似 1:1，说明反复导入少） |
| `sys_log` | 353 | 353 | 审计日志 |
| `pg_page` | **5**（1 已发布） | 204 | 页面。**199 个在回收站**（`deleted=1`） |
| `rq_doc_metric_link` | 183 | — | 文档↔指标关联 |
| `rq_job` | 139 | — | 旧版任务记录（已被 `rq_task` 取代） |
| `pg_component` | 56 | — | 组件（54 system + 2 composite） |
| `rq_component_capability` | 56 | — | 组件能力物化（与组件 1:1） |
| `sys_menu` | 40 | 40 | 3 目录 + 21 菜单 + **16 按钮权限码** |
| `sys_role_menu` | 31 | 31 | 角色授权 |
| `pg_page_version` | 16 | 16 | 页面版本快照 |
| `stat_visit` | 19 | 19 | 按天访问统计 |
| `rq_metric` | 6 | 11 | 指标定义 |
| `pg_page_env` | 5 | 5 | 环境部署指针 |
| `pg_module` / `pg_data_source` / `pg_dict` / `pg_variable` / `pg_template` | 5 / **2** / 3 / **0** / 4 | — | 资产（⚠️ 见下文第 4 条） |
| `pg_style_set` | 8 | — | 样式集 |
| `rq_doc_page_link` | 7 | — | 文档↔页面关联 |
| `rq_task` | 4 | 4 | 异步任务队列 |
| `rq_metric_datasource` | 3 | — | 指标↔数据源绑定 |
| `rq_document_acl` | 1 | 1 | 文档 ACL |
| `pg_page_acl` | 0 | 0 | 页面 ACL（未启用） |
| `rq_page_index` | **1** | — | 页面索引（**只有 1 个已发布页面**，不是故障） |
| （Mongo）`ai_messages` | 901 | — | 会话消息 |
| （Mongo）`ai_conversations` | 451 | — | 会话 |
| （Mongo）`ai_gen_metrics` | 433 | — | 生成指标（评测流量已隔离） |
| （Mongo）`page_schemas` | 205 | — | 页面 Schema（含回收站页面的，便于恢复） |
| （Mongo）`rq_doc_contents` | 394 | — | 文档正文 |
| （Mongo）`rq_component_observation` | 294 | — | 组件契约偏差观测样本 |
| （Mongo）`rq_gen_exemplar` | 164 | — | 范例池（**去重后仅 48 种场景，且集中在营收域**） |
| （Mongo）`component_schemas` | 54 | — | 组件描述符 |
| （Mongo）`page_schema_versions` | 30 | — | 页面版本快照 |
| （Mongo）`ai_page_drafts` | 11 | — | 规划草稿 |
| （Mongo）`ai_images` | 29 | — | 图片（7 天 TTL） |
| （Mongo）`rq_page_logic` | 7 | — | 页面逻辑摘要 |
| （Mongo）`ai_gen_variants` | 5 | — | Prompt 变体（1 adopted / 2 retired / 1 rejected / 1 draft） |
| （Mongo）`ai_quality_suggestions` | 1 | — | 质量建议（pending，`effectValue` 从未回写） |
| （Mongo）`templates` / `component_contents` | 4 / 2 | — | |
| （Mongo·**free_eval**）`ai_eval_runs` | 34 | — | 评测报告 |
| （Mongo·**free_eval**）`ai_eval_run_tasks` | 31 | — | 评测任务队列 |
| （Mongo·**free_eval**）`ai_eval_baselines` | 16 | — | 结构基线（仅服务 dry-run） |
| （Mongo·**free_eval**）`ai_eval_case_sets` | 2 | — | 用例集（1 个 active，11 条题） |
| （Mongo·**free_eval**）`ai_eval_policy` / `ai_eval_capability_rules` | 1 / 1 | — | 判据 / 能力规则（单例） |

**从数据量能看出的四个事实**：

1. **`pg_page` 只有 5 个活跃页面（1 已发布），199 个在回收站** —— 这是评测反复跑留下的：
   回收站里最新的一批都是 `营收分析` / `营收对比` / `营收总览` 这类用例名。
   **评测会真实创建页面**（因为要验证"生成的页面能发布"），跑完删掉但不物理删除。
   生产环境必须配回收站定期物理清理，否则 `pg_page` + `page_schemas` 会持续膨胀。
2. **`rq_metric_suggestion` 4,637 条待处理，而 `rq_metric` 只有 6 条** ——
   自动识别产出是人工消化能力的数百倍。候选池需要批量归档策略，否则会无限膨胀。
3. **`ai_gen_metrics` 433 条 vs `ai_messages` 901 条** —— 约 1:2（一问一答），
   说明每次生成都记了指标，没有漏采。
4. ⚠️ **素材侧才是当前的质量瓶颈**（2026-11-27 核对）：
   `pg_data_source` 只有 2 个且 **`contract` 都为空**、`pg_variable` 为 **0**、
   `rq_page_index` 只有 1 行。
   评测里 11 条用例不可用的 5 条中，**4 条是 `hasDataSource` 硬失败**
   （`0/1`、`0/4`、`0/2`、`0/2` 个数据组件有来源）——
   不是"生成得不像"，而是"没有任何可绑定的数据源契约"。
   注意区分：`hasDataSource` 认四种来源（页面内 `api.apiId` / `api.dictType` /
   全局 `api.dataSourceCode` / 静态 `dataList` / 变量插值），
   所以补素材要分清楚是缺全局数据源，还是缺"页面内 apis 的定义与引用"（后者由模型生成，靠范例学习）。

> `pg_page_acl` / `sys_settings` / `pg_module_variable` 当前 0 行 ——
> 功能已实现但尚未产生数据（ACL 未启用、设置未改过），**不是死代码**。

---

## 4. MySQL 表详解

### 4.0 全局约定（所有表通用）

| 约定 | 说明 |
| --- | --- |
| 主键 `id BIGINT` | 雪花 ID，应用侧生成，非自增 |
| `deleted TINYINT` | 逻辑删除 `0` 正常 / `1` 已删。**查询必须带 `deleted=0`** |
| `created_at` / `updated_at` | `CURRENT_TIMESTAMP` 自动填充 |
| 唯一约束形如 `uk_xxx_active` | **函数索引**：只对 `deleted=0` 的行生效。这样删掉后可以用同一个 code 重建 |
| `author_id` / `operator_id` / `owner_id` | **逻辑引用** `sys_user.id`，不建外键（跨库 + 避免锁） |
| 冗余快照字段 | 如 `owner_name`、`data_source_code`：写时快照，用于列表展示与漂移检测，允许与源不一致 |

> ⚠️ `uk_xxx_active` 这类索引在 `information_schema.statistics` 里列名显示 `NULL`，
> 因为它是表达式索引（`UNIQUE KEY uk_code_active ((IF(deleted=0, code, NULL)))`）。
> 这是全库统一的"软删后仍可复用编码"方案。

---

### 4.1 free_system（8 表）

#### `sys_user` — 用户表

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | 雪花 ID |
| `username` | varchar(50) NOT NULL | 唯一（`uk_username`），登录名 |
| `password` | varchar(100) NOT NULL | BCrypt 哈希 |
| `nickname` | varchar(50) NOT NULL | 显示名 |
| `status` | tinyint | 1 启用 / 0 停用 |
| `deleted` | tinyint | 逻辑删除 |
| `created_at` / `updated_at` | datetime | |

#### `sys_role` — 角色表

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(50) NOT NULL | 唯一（`uk_code`） |
| `name` | varchar(50) NOT NULL | |
| `description` | varchar(255) | |
| `is_builtin` | tinyint | 1 = 内置角色，不可删 |
| `deleted` | tinyint | |

#### `sys_menu` — 菜单与权限码

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `parent_id` | bigint | 父菜单，0 = 根 |
| `code` | varchar(50) NOT NULL | 唯一（`uk_code`）。**既是菜单标识，也是权限码** |
| `label` | varchar(50) NOT NULL | 显示名 |
| `icon` | varchar(100) | |
| `path` | varchar(200) | 前端路由 |
| `sort` | int | 排序 |
| `visible` | tinyint | 1 显示 |
| `type` | varchar(20) NOT NULL | `catalog` 目录 / `menu` 菜单 / `button` 按钮权限码 |

> **设计要点**：菜单与按钮权限**共用一张表**，靠 `type` 区分。
> 好处是角色授权只需一张 `sys_role_menu`；坏处是权限码和菜单项语义混在一起，
> 查询时必须显式过滤 `type='button'` 才拿到权限码。

#### `sys_role_menu` / `sys_user_role` — 关联表

| 表 | 主键 | 说明 |
| --- | --- | --- |
| `sys_role_menu` | `(role_id, menu_id)` 联合主键 | 角色↔菜单/权限 |
| `sys_user_role` | `(user_id, role_id)` 联合主键 | 用户↔角色 |

#### `sys_settings` — 系统设置（单行表）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | tinyint PK | 恒为 1（`sys_settings.id=1` 单行模式） |
| `site_name` / `logo` / `footer` / `icp` / `theme` / `language` | | 站点信息 |
| `enable_register` / `enable_review` | tinyint | 开关 |

> 单行表是刻意设计：设置项固定且全局唯一，用 `id=1` 约束比每次查最新行更简单。

#### `sys_log` — 审计日志

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `operator` | varchar(50) | 用户名快照 |
| `operator_id` | bigint | 用户 ID |
| `action` | varchar(50) | 动作码（如 `user.create`） |
| `action_label` | varchar(100) | 中文标签 |
| `target_type` | varchar(50) | 目标类型（`user` / `role` / `menu`…） |
| `target_id` | varchar(64) | 目标 ID（字符串，兼容非数字主键） |
| `detail` | varchar(500) | 变更摘要 |
| `ip` | varchar(50) | 来源 IP |

#### `stat_visit` — 访问统计

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `date` | date PK | 按天聚合，主键即日期 |
| `visits` | int | 访问次数 |

> 用 `date` 做主键：一天一行，天然幂等（重复写用 `ON DUPLICATE KEY UPDATE` 累加）。

---

### 4.2 free_page（14 表）

#### 核心：页面与版本

##### `pg_page` — 页面元数据

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `name` | varchar(100) NOT NULL | 页面名 |
| `description` | varchar(255) | |
| `status` | varchar(20) | `draft` 草稿 / `published` 已发布 / `offline` 已下线 |
| `version` | int | 当前版本号（与 `pg_page_version.version` 对应） |
| `author` / `author_id` | | 创建者 |
| `preview_img` | varchar(500) | 预览图 URL |
| `module_id` | bigint | 所属模块 |
| `deleted` | tinyint | 逻辑删除（回收站靠它） |

> **注意**：`pg_page` 只存元数据，**Schema 正文在 Mongo `page_schemas`**。
> `status` 与 `version` 是"当前指针"，历史快照在 `pg_page_version`。

##### `pg_page_version` — 页面版本快照

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `page_id` | bigint NOT NULL | |
| `version` | int NOT NULL | 版本号，`uk_page_version(page_id, version)` |
| `operator` / `operator_id` | | 操作人 |
| `remark` | varchar(255) | 版本备注 |
| `schema_ref` | varchar(100) | **Mongo `page_schema_versions._id`** |

> 每次发布/保存产生一条。回滚 = 把旧版本的 schema 重新指向当前。

##### `pg_page_env` — 环境部署指针

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `page_id` | bigint NOT NULL | |
| `env` | varchar(20) NOT NULL | `test` / `pre` / `prod` |
| `version` | int NOT NULL | 当前指向的版本号 |
| `schema_ref` | varchar(100) | Mongo 快照 `_id`（冗余自 `pg_page_version`） |
| `operator` / `operator_id` | | 部署人 |
| `deployed_at` | datetime | 部署时间 |

> **设计要点（关键）**：`uk_page_env(page_id, env)` 保证「一个页面在一个环境只有一条指针」。
> 同一份 Schema 快照可以被多个环境同时指向，**切环境只改指针，不复制 Schema**。
> 这是"多环境部署"能便宜实现的原因。

#### 组件与资产

##### `pg_component` — 组件资产

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(100) | 组件编码（软删唯一） |
| `type` | varchar(20) NOT NULL | `system` 系统基础 / `composite` 组合自定义 / `business` 业务组件 |
| `name` | varchar(100) NOT NULL | |
| `description` | varchar(255) | |
| `group_name` | varchar(50) | 编辑器组件面板分组 |
| `icon` | varchar(255) | 图标名或 URL |
| `status` | tinyint | 1 启用 |
| `sort` | int NOT NULL | 面板排序 |
| `child_types` | json | 允许包含的子组件类型（容器类组件用） |
| `schema_ref` | varchar(100) | **Mongo `component_schemas._id`**（system/business 组件描述符） |
| `version` / `author` / `author_id` | | |
| `content_ref` | varchar(100) | **Mongo `component_contents._id`**（composite 组件的实现） |

> `schema_ref` 与 `content_ref` 是**二选一的存在**：
> - system / business 组件有 `schema_ref`（描述符：props / events / slots）
> - composite 组件有 `content_ref`（由基础组件拼装出的内容）
>
> 当前实际数据：54 个 system + 2 个 composite。

##### `pg_data_source` — 数据源

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(50) | |
| `name` | varchar(100) NOT NULL | |
| `source_type` | varchar(20) | `api` / `static` / `expression` |
| `url` / `method` | | HTTP 配置 |
| `headers` / `params` / `body` | json | 请求配置 |
| `result` | json | 响应样例 |
| `mock_data` | json | 模拟数据 |
| `interceptors` | json | 拦截器 |
| `contract` | json | **数据契约**：request / responseData 样例与字段类型 |

> `contract` 是 AI 生成的关键输入 —— 模型需要知道"这个接口返回什么字段"，
> 否则会猜字段名，导致页面绑定失败。

##### `pg_dict` — 字典

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `dict_type` | varchar(50) NOT NULL | 字典类型（软删唯一） |
| `dict_type_name` | varchar(100) | 显示名 |
| `items` | json | 字典项数组 |
| `remark` | varchar(255) | |

##### `pg_variable` — 模块变量

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(50) | 变量编码（软删唯一） |
| `name` | varchar(100) NOT NULL | |
| `value_type` | varchar(20) | `string` / `number` / `boolean` / `object` / `array` |
| `value` | json | 默认值 |
| `status` / `description` | | |

#### 模块与关联

##### `pg_module` — 模块

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(50) NOT NULL | 唯一（`uk_code`） |
| `name` | varchar(100) NOT NULL | |
| `description` / `leader` / `icon` | | |
| `envs` | json | 该模块拥有的环境列表 |
| `style_set_ids` | json | 绑定的样式集 |
| `default_dict_scopes` | json | 默认字典作用域 |
| `interceptors` | json | 模块级拦截器 |
| `extensions` | json | 已启用的可选扩展能力 id 数组（`date-switch` 等）；NULL 按 `[]` |
| `extension_configs` | json | 模块级扩展能力默认配置（按能力 id 索引）；NULL 按 `{}` |

##### 三张模块关联表

| 表 | 主键 | 语义 |
| --- | --- | --- |
| `pg_module_data_source` | `(module_id, data_source_id)` | 模块可用的数据源 |
| `pg_module_dict` | `(module_id, dict_id)` | 模块可用的字典 |
| `pg_module_variable` | `(module_id, variable_id)` | 模块可用的变量 |

> 这三张表是 AI 生成时「资源约束」的来源：模型只能引用当前模块已授权的数据源/字典/变量，
> 否则生成出来的页面在运行时会取不到数据。

##### `pg_style_set` — 样式集

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(50) NOT NULL | 唯一 |
| `name` / `description` | | |
| `tokens` | json | 设计令牌（颜色/间距/字号） |

##### `pg_template` — 模板

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `name` / `description` / `preview_img` | | |
| `author` / `author_id` | | |
| `schema_ref` | varchar(100) | **Mongo `templates._id`** |

##### `pg_page_acl` — 页面 ACL

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `page_id` | bigint NOT NULL | |
| `subject_type` | varchar(16) NOT NULL | `user` / `role` |
| `subject_id` | bigint NOT NULL | 用户 ID 或角色 ID |
| `permission` | varchar(16) NOT NULL | `view` / `edit` / `publish` / `delete` |
| `created_by` | varchar(64) | |

> `uk_page_acl_subject(page_id, subject_type, subject_id, permission)` —— 一人一权一条，天然去重。

---

### 4.3 free_knowledge（13 表）

这个库是四个库中最复杂的，分三条主线：
**① 文档入库链**（document → version → chunk）**② 指标知识图谱**（metric + 4 张关联表）
**③ 生成辅助**（component_capability / page_index）**④ 任务队列**（task / job）

#### 主线 ①：文档入库链

##### `rq_document` — 知识文档主档

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(64) NOT NULL | 文档编码，导入时生成，**创建后不可改**（软删唯一） |
| `title` | varchar(255) NOT NULL | |
| `doc_type` | varchar(32) NOT NULL | `requirement` 需求 / `design` 设计 / `metric` 指标说明 / `other` |
| `source_type` | varchar(20) NOT NULL | `manual` 粘贴 / `api` 接口写入 / `upload` 文件上传 / `confluence` 页面同步 / `yuque` 语雀 |
| `source_ref` | varchar(255) | 来源定位：upload=原始文件名 / confluence=pageId / yuque=docSlug |
| `source_space` | varchar(64) | Confluence spaceKey / 语雀 bookId |
| `source_version` | varchar(64) | 来源版本：confluence=页面版本号 / upload=文件 sha256 前 16 位 |
| `module_id` | bigint | 归属模块，NULL = 全局 |
| `status` | varchar(20) NOT NULL | `draft` / `active` / `archived` |
| `sensitivity` | varchar(20) NOT NULL | `public` / `internal` / `confidential` 密级 |
| `owner_id` / `owner_name` | | 所有者（姓名是快照） |
| `tags` | json | 标签数组 |
| `current_version` | int NOT NULL | 当前版本号 |

**索引**：`uk_code_active(code)`、`idx_source(source_type, source_ref)`、`idx_source_space(source_type, source_space)`、
`idx_module_status(module_id, status)`、`idx_doc_type`、`idx_owner(owner_id)`

> `idx_source` 与 `idx_source_space` 是外部同步的定位入口：
> 每次同步都先按 `(source_type, source_ref)` 查是否已导入，决定新建还是更新。
> 语雀用 `source_space` 存 bookId，因为同一 docSlug 可能跨书重名。

##### `rq_document_version` — 文档版本

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `document_id` | bigint NOT NULL | |
| `version` | int NOT NULL | `uk_document_version(document_id, version)` |
| `content_ref` | varchar(100) | **Mongo `rq_doc_contents._id`** |
| `content_hash` | char(64) NOT NULL | `sha256(rawText + parserVersion + chunkerVersion)` |
| `char_count` / `heading_count` / `chunk_count` / `page_count` | int | 统计量 |
| `parser_version` | varchar(32) NOT NULL | 默认 `md-v1` |
| `chunker_version` | varchar(32) NOT NULL | 默认 `chunk-v1` |
| `original_ref` | varchar(100) | **GridFS 原件 id**（bucket `rq_doc_originals`） |
| `original_size` / `original_sha256` | | 原件字节数 / 哈希（OCR 缓存与去重键） |
| `ingest_status` | varchar(20) NOT NULL | `pending` / `chunked` / `embedded` / `failed` |
| `error_message` | varchar(1000) | |
| `operator_id` / `operator` | | |

**索引**：`uk_document_version(document_id, version)`、`uk_document_hash(document_id, content_hash)`、
`idx_content_hash`、`idx_ingest_status`

> **两个唯一约束各有用途**：
> - `uk_document_hash` —— 内容没变就不产生新版本（重复同步幂等）
> - `idx_content_hash`（非唯一）—— 跨文档查"同样的内容被导入过几次"
>
> `content_hash` 把 `parserVersion` 与 `chunkerVersion` 也算进哈希：
> **换解析器或换切块策略必须产生新版本**，否则旧切块会被误认为有效。

##### `rq_chunk` — 文档切块（检索单元）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `document_id` | bigint NOT NULL | |
| `version` | int NOT NULL | 属于哪个文档版本 |
| `chunk_no` | int NOT NULL | 版本内序号，从 1 开始 |
| `chunk_type` | varchar(32) NOT NULL | `requirement` / `metric_def` / `acceptance` / `table` / `narrative` |
| `heading_path` | varchar(500) | 标题路径，如「2. 指标定义 > 2.1 合约电量」 |
| `page_start` / `page_end` | int | 页码（1 起），非 OCR 文档为 NULL |
| `text` | mediumtext NOT NULL | 切块正文 |
| `text_len` | int NOT NULL | |
| `module_id` | bigint | |
| `page_ids` | json | 关联页面 ID 数组 |
| `metric_codes` | json | 关联指标编码数组 |
| `tags` | json | |
| `sensitivity` | varchar(20) NOT NULL | 继承文档密级 |
| `content_hash` | char(64) | |
| `embedding_status` | varchar(20) NOT NULL | `none` / `pending` / `embedded` / `failed` |
| `embedding_model` / `embedding_dim` | | 嵌入模型与维度 |
| `vector_id` | varchar(100) | **Qdrant point id** |
| `deleted` | tinyint NOT NULL | |

**索引**：`uk_doc_version_chunk(document_id, version, chunk_no)`、`idx_doc_version`、
`idx_doc_page(document_id, version, page_start)`、`idx_chunk_type`、`idx_embedding_status`、
`idx_module`、**`ft_heading_text(heading_path, text)` 全文索引**

> `chunk_type` 是分层检索的基础：`metric_def` 块优先喂给"指标解析"场景，
> `requirement` 块优先喂给"页面生成"。
> 全文索引让关键词检索不必依赖 Qdrant —— **Qdrant 是可选增强，不是必需依赖**。

#### 主线 ②：指标知识图谱

##### `rq_metric` — 指标定义

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `code` | varchar(64) NOT NULL | 指标编码，唯一且**创建后不可改**（软删唯一） |
| `name` | varchar(200) NOT NULL | |
| `definition` | text | 口径描述 |
| `unit` | varchar(32) | `MWh` / `元/MWh` / `%` |
| `calc_mode` | varchar(32) NOT NULL | `remote` 三方接口 / `local` 本地公式（**平台暂不执行**）/ `metric_service` 指标服务 |
| `formula_ref` | text | 公式文本或外部引用 |
| `granularity` | varchar(20) | `day` / `month` / `year` |
| `dimensions` | json | `["month","tradeType","region"]` |
| `module_id` / `owner_id` / `owner_name` | | |
| `status` | varchar(20) NOT NULL | `active` / `archived` |

**索引**：`uk_metric_code_active(code)`、`ft_name_definition(name, definition)`、`idx_module`、`idx_status`

##### `rq_metric_datasource` — 指标与数据源绑定

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `metric_id` | bigint NOT NULL | |
| `data_source_id` | bigint NOT NULL | 指向 free-page 的 `pg_data_source.id`（**跨库逻辑引用**） |
| `data_source_code` | varchar(64) | 冗余快照，便于展示与漂移检测 |
| `field_mapping` | json | `{"x":"month","y":"balance"}`，字段必须来自数据源 `result` |
| `field_mappings` | json | 数组形式 `[{sourcePath, metricField, transform}]` |
| `env` | varchar(20) NOT NULL | `test` / `pre` / `prod` |
| `priority` | int NOT NULL | 多数据源时的优先级 |
| `status` | tinyint NOT NULL | |

**索引**：`uk_metric_ds_env_active`（指标+数据源+环境，软删唯一）、`idx_metric`、`idx_data_source`

> **跨库引用是刻意的**：指标在 knowledge，数据源在 page。
> 不建外键，靠 `data_source_code` 冗余 + 定时漂移检测（"绑定的数据源被删了"能被发现）。

##### `rq_metric_suggestion` — 待建指标候选

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `document_id` | bigint NOT NULL | 来源文档 |
| `doc_version` / `chunk_id` | | 来源版本与切块（`rq_chunk.id`） |
| `name` | varchar(200) NOT NULL | 候选指标名（原文） |
| `normalized_name` | varchar(200) NOT NULL | 归一化名称，**用于去重** |
| `unit_hint` | varchar(32) | 按后缀猜的单位 |
| `definition_snippet` | text | 证据上下文（≤500 字） |
| `confidence` | decimal(5,4) | 识别置信度 0–1 |
| `frequency` | int NOT NULL | 同一文档内出现次数 |
| `status` | varchar(20) NOT NULL | `pending` 待建 / `created` 已建 / `ignored` 已忽略 |
| `metric_id` | bigint | `created` 后指向 `rq_metric.id` |
| `source` | varchar(20) NOT NULL | `auto` 自动识别 / `manual` 人工 |

**索引**：`uk_doc_name_active(document_id, normalized_name)`、`idx_status`、`idx_document`、`idx_metric`

> 当前 **4,637 条 `pending`**，是全库第二大的表 —— 自动识别产出远超人工消化速度（`rq_metric` 只有 6 条）。
> 这是产品问题不是技术问题：候选池需要批量处理界面（已提供 `batch-create` / `batch-delete`）。

##### `rq_doc_metric_link` / `rq_doc_page_link` — 文档关联

| 表 | 关键字段 | 说明 |
| --- | --- | --- |
| `rq_doc_metric_link` | `document_id`、`metric_id`、`relation_type`（`defines` 定义 / `uses` 使用 / `acceptance` 验收）、`evidence_chunk_id`、`confidence`、`source`（manual/auto）、`status`（suggested/confirmed/rejected） | 文档↔指标 |
| `rq_doc_page_link` | `document_id`、`page_id`、`relation_type`（`implements` 实现 / `mentions` 提及 / `affects` 影响）、`confidence`、`source` | 文档↔页面 |

**唯一约束**：`uk_doc_metric_rel_active`、`uk_doc_page_rel_active`（软删唯一，防重复关联）

> `evidence_chunk_id` 是这套关联的价值所在：**每条关联都能溯源到具体段落**。
> 没有它，关联就只是"据说有关"，无法验证也无法纠错。

#### 主线 ③：生成辅助

##### `rq_component_capability` — 组件能力物化

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `type` | varchar(64) NOT NULL | **组件 code**，对应 PageSchema 的 `element.type` |
| `name` / `group_name` | | |
| `source` | varchar(20) | `system` / `composite` / `business` |
| `semantic_desc` | text | **语义描述，给模型看** |
| `use_when` | text | 适用场景 |
| `contract` | json | 机器可读契约：`{props,events,slots,binding,styleDefaults,examples}` |
| `child_types` | json | |
| `schema_version` | varchar(20) NOT NULL | 默认 1.0 |
| `schema_source` | varchar(20) | `registry` / `derived` / `manual` |
| `confidence` | decimal(5,4) | |
| `synced_at` | datetime | |

**索引**：`uk_type_active(type)`、`ft_capability(name, semantic_desc, use_when)`、`idx_group`

> **为什么要有这张表**：组件描述符在 Mongo（`component_schemas`），但 AI 需要的是
> "这个组件能干什么"的自然语言 + 机器可读契约。这张表是**面向检索的物化视图**：
> 可以全文检索、可以算置信度、可以被人工修正。
> `schema_source` 区分三态：官方注册 / 从描述符派生 / 人工编写。

##### `rq_page_index` — 页面逻辑摘要索引

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | |
| `page_id` | bigint NOT NULL | `uk_page(page_id)` |
| `page_name` / `module_id` / `published_version` | | |
| `schema_ref` | varchar(100) | **Mongo `rq_page_logic._id`** |
| `schema_hash` | char(64) | 用于判断是否需要重建 |
| `summary` | text | **可检索摘要** |
| `element_types` / `api_codes` / `dict_types` / `variable_codes` / `data_source_codes` | json | 从 Schema 派生的特征 |
| `component_count` | int NOT NULL | |
| `last_indexed_at` | datetime | |

**索引**：`uk_page(page_id)`、`ft_page_summary(page_name, summary)`、`idx_module`、`idx_schema_hash`

> 这是「参考已有页面生成新页面」的基础：AI 生成前先检索相似页面，
> 拿它们的结构当范例。`schema_hash` 让"页面改了要重建索引"这件事可自动判定。

#### 主线 ④：任务队列

##### `rq_task` — 异步任务队列（现行）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | bigint PK | 雪花 ID |
| `task_type` | varchar(64) NOT NULL | `document_ocr` / `document_reindex` / `embedding_rebuild` / `page_index_rebuild` |
| `biz_id` | bigint | 业务对象 ID（文档/页面） |
| `module_id` | bigint | 可选，用于按模块限流/过滤 |
| `payload_json` | longtext | 任务参数（运行时原样传给 handler） |
| `status` | varchar(20) NOT NULL | `queued` / `running` / `succeeded` / `failed` / `cancelled` |
| `priority` | int NOT NULL | 越大越先被领取 |
| `attempts` / `max_attempts` | int NOT NULL | 已尝试 / 上限（超限置 failed） |
| `next_run_at` | datetime NOT NULL | 最早可执行时间（失败重试时后移） |
| `lease_owner` | varchar(64) | 租约持有者（runner 实例标识） |
| `lease_until` | datetime | **租约到期时间：过期后可被其他实例接管** |
| `last_error` | varchar(500) | |
| `idempotency_key` | varchar(128) NOT NULL | **唯一**：`task_type + biz_id + payload 摘要` |
| `created_by` / `operator` | | |
| `progress` | int NOT NULL | 进度百分比 0–100（逐条上报，不是心跳） |
| `stage` | varchar(64) | 当前阶段描述（如「识别第 3/8 页」） |
| `cancel_requested` | tinyint NOT NULL | 1 = 请求取消，handler 在检查点自行退出 |
| `finished_at` | datetime | 终态时间 |

**索引**：`uk_rq_task_idempotency(idempotency_key)`、`idx_rq_task_claim(status, next_run_at, priority)`、
`idx_rq_task_lease(status, lease_until)`、`idx_rq_task_biz(task_type, biz_id)`

> **这张表是整个平台最值得学的设计**，四个机制缺一不可：
> 1. **幂等键**：重复入队返回已有任务，不新建（`POST /tasks/enqueue` 返回 `deduplicated=true`）
> 2. **乐观领取**：`idx_rq_task_claim` 让"取一条待跑任务"是一次索引扫描
> 3. **租约**：runner 崩溃后 `lease_until` 过期，别的实例能接管，任务不会永久卡死
> 4. **取消标记**：不做强制中断，而是让 handler 在检查点自己退出 —— 因为强杀可能留下半成品
>
> `progress` 与 `stage` 是**逐条上报**，不是心跳。心跳另有一张表（free-ai 的 `ai_eval_run_tasks`）。

##### `rq_job` — 旧版任务记录

字段与 `rq_task` 高度重叠，但没有租约/幂等键，是 `rq_task` 的前身。
当前 135 行历史数据，**新功能不应再写入这张表**。

| 关键差异 | `rq_job` | `rq_task` |
| --- | --- | --- |
| 租约 | 无 | `lease_owner` + `lease_until` |
| 幂等 | 无 | `idempotency_key` 唯一索引 |
| 取消 | 无 | `cancel_requested` |
| 进度 | 无 | `progress` + `stage` |

---

### 4.4 跨库一致性约定

| 场景 | 做法 |
| --- | --- |
| 跨库引用（`rq_metric_datasource.data_source_id` → `pg_data_source.id`） | **不建外键**，存 ID + 冗余 code；靠漂移检测发现失效 |
| 跨库引用（`data_source_code` / `owner_name`） | 写时快照，允许与源不一致（列表展示用） |
| MySQL ↔ Mongo（`schema_ref` / `content_ref`） | 单向引用：MySQL 指向 Mongo；Mongo 不反向引用 |
| 删除 | **一律逻辑删除**（`deleted=1`）。Mongo 文档体保留（便于恢复），由定时任务或人工清理 |
| 事务 | 单库事务。跨库不做分布式事务，改为**先写 MySQL 元数据、再写 Mongo 内容**，
失败时元数据标记 `ingest_status=failed` 并记录 `error_message`，由重试任务补齐 |

---

## 5. MongoDB 集合详解

### 5.0 为什么这些内容不放 MySQL

| 判据 | 例子 |
| --- | --- |
| 单文档整体读写、不需要 JOIN | 页面 Schema、文档正文 |
| 结构可变（不同场景字段不同） | 切块 blocks、评测 payload |
| 体积可能很大（几十 KB 到几 MB） | `page_schemas`、`rq_doc_contents` |
| 只按主键或少数几个键查询 | 几乎所有集合 |

Mongo 文档里的**大字段用 `Object`/`Map` 存**（如 `page_schemas.config`），
因为 Schema 的形状由前端编辑器定义，后端不应重复建模。

> **一个踩过的坑**：Spring Data 不能直接把 `ObjectNode` 映射成文档字段，
> 所以库里凡"结构化 JSON"的地方存的其实是 **JSON 字符串**（如 `AiEvalCaseSet.samplesJson`、
> `AiGenVariant.baselineMetricJson`）。**存储细节不应泄漏到 API** —— controller 层要解析成对象再返回。

### 5.1 free_page（5 集合）

#### `page_schemas` — 页面当前 Schema（205 条）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `_id` | String | Mongo ID |
| `pageId` | String | 对应 `pg_page.id` |
| `pageName` | String | 冗余页面名 |
| `moduleId` | String | |
| `config` | Map | 页面级配置（布局、主题） |
| `events` | List\<Map\> | 页面级事件 |
| `apis` | Map | 页面引用的接口定义 |
| `variables` | List\<Map\> | 页面变量 |
| `elements` | List\<Map\> | **组件树（数组形式）** |
| `elementsMap` | Map | **组件树（id → 组件 的映射形式）** |
| `dicts` | Object | 字典引用 |
| `overlays` | Object | 弹层/浮层定义 |
| `styleSetIds` | List\<String\> | 绑定的样式集 |
| `version` | Integer | 版本号 |
| `updatedAt` | LocalDateTime | |

> **`elements` 与 `elementsMap` 同时存在**是为了两种访问模式：
> 渲染器按树遍历用 `elements`，按 id 找组件用 `elementsMap`。
> 两者必须保持一致 —— 归一化阶段会重建 `elementsMap`。

#### `page_schema_versions` — 页面版本快照（30 条）

| 字段 | 说明 |
| --- | --- |
| `pageId` / `version` | 定位 |
| `schema` | **完整 Schema 快照**（Map） |
| `operator` / `operatorId` / `remark` | 操作信息 |

> 与 `pg_page_version.schema_ref` 配对：MySQL 存指针，这里存内容。
> 只保留最近若干个版本（当前 30 条 vs 199 个页面总数，说明版本保留有清理策略）。

#### `component_schemas` — 组件描述符（54 条）

| 字段 | 说明 |
| --- | --- |
| `componentId` | 对应 `pg_component.id` |
| `schema` | 描述符：`props` / `events` / `slots` / `binding` / `styleDefaults` |

> 这是「组件能配什么」的唯一真源。`rq_component_capability.contract` 由它派生。

#### `component_contents` — 组合组件内容（2 条）

| 字段 | 说明 |
| --- | --- |
| `componentId` | 对应 `pg_component.id` |
| `content` | 组合组件由哪些基础组件拼成（Map） |

#### `templates` — 模板 Schema（4 条）

| 字段 | 说明 |
| --- | --- |
| `templateId` | 对应 `pg_template.id` |
| `schema` | 模板 Schema |

### 5.2 free_knowledge（6 集合）

#### `rq_doc_contents` — 文档正文（394 条）

| 字段 | 说明 |
| --- | --- |
| `documentId` / `version` | 定位（与 `rq_document_version` 对应） |
| `format` | 归一化后格式（通常是 Markdown） |
| `sourceFormat` | 原始格式（`pdf` / `docx` / `md` / `html` / `image`） |
| `rawText` | **归一化后的全文** |
| `blocks` | 结构化块数组（标题/段落/表格/图片） |
| `outline` | 标题大纲 |
| `contentHash` / `parserVersion` | 与 MySQL 版本表一致 |

#### `rq_gen_exemplar` — 范例池（164 条，去重后仅 48 种场景）

| 字段 | 说明 |
| --- | --- |
| `prompt` | 原始需求（生成这条范例的用户输入） |
| `moduleId` / `scene` / `sourceRunId` | 来源 |
| `summary` | 范例摘要 |
| `elementTypes` / `apiCodes` / `dictTypes` / `variableCodes` / `dataSourceCodes` | **检索特征** |
| `componentCount` | 组件数 |
| `schema` | **完整 Schema（作为 few-shot 范例）** |
| `schemaHash` | 去重键 |
| `quality` | 质量评分（决定是否入选） |
| `lastHitAt` | 最近被引用时间（用于淘汰冷门范例） |

> 范例池是「越用越好」的载体：生成质量高的结果回流成范例，
> 下次生成时按特征检索相似范例塞进 prompt。
> `lastHitAt` + `quality` 共同决定淘汰 —— 只按质量淘汰会让范例池固化。

#### `rq_page_logic` — 页面逻辑摘要（7 条）

| 字段 | 说明 |
| --- | --- |
| `pageId` / `version` / `schemaHash` | 定位 |
| `summary` | 可读摘要（给模型看） |
| `elements` / `apis` / `dicts` / `variables` / `bindings` / `events` | 从 Schema 提取的逻辑要素 |

> 与 MySQL `rq_page_index` 配对：那边存可检索的摘要与特征码，这边存完整逻辑结构。

#### `rq_component_observation` — 组件契约偏差观测（294 条）

| 字段 | 说明 |
| --- | --- |
| `componentType` | 组件 code |
| `propPath` | 属性路径 |
| `typeCounts` | `Map<String,Integer>` 各类型出现次数 |
| `sampleCount` | 样本总数 |
| `declaredType` | 描述符声明的类型 |
| `dominantType` | **实际观测到的主导类型** |
| `firstObservedAt` / `lastObservedAt` | |

> **这张表解决的是"契约说错了还是模型写错了"**：
> - `declaredType ≠ dominantType` 且样本多 → **描述符写错了**（契约派错）
> - 模型写的类型五花八门（`typeCounts` 分散） → **模型理解错了**（生成问题）
>
> 没有实际观测数据，这两种情况无法区分，只能一律怪模型。

#### `rq_doc_originals.files` / `.chunks` — GridFS 原件存储

GridFS bucket `rq_doc_originals`，存上传的原始文件（PDF / DOCX / 图片）。
`rq_document_version.original_ref` 指向它。当前 0 条（原件已清理或未启用保留）。

### 5.3 free_ai（7 业务集合 + 1 组 GridFS）

#### 会话与消息

##### `ai_conversations` — 会话（397 条）

| 字段 | 说明 |
| --- | --- |
| `userId` | 归属用户 |
| `title` | 会话标题（首条消息摘要） |
| `scene` | 场景 |
| `pageId` | 关联页面（编辑页内的会话） |
| `lastMessagePreview` | 最后一条消息预览（列表页展示） |
| `deletedAt` | **软删时间**（用时间而非布尔，便于"最近删除"排序与清理） |
| `createdAt` / `updatedAt` / `lastMessageAt` | 三个时间语义不同：创建 / 任意更新 / 最后一条消息 |

##### `ai_messages` — 消息（793 条）

| 字段 | 说明 |
| --- | --- |
| `conversationId` / `userId` / `role` | 归属与角色（user/assistant） |
| `scene` | 场景 |
| `content` | 文本内容 |
| `explanation` | 模型的解释性说明（与结果分开展示） |
| `imageIds` | **引用的图片 ID 数组**（多模态输入） |
| `status` / `finishReason` | 状态与结束原因 |
| `model` / `upstreamModel` / `promptVersion` | 三层版本信息 |
| `promptTokens` / `completionTokens` / `totalTokens` / `usageEstimated` | token 用量（`estimated` 标记是否估算） |
| `schemaHash` / `resultSchemaBytes` / `resultType` | 结果特征（不存 Schema 本体，避免消息表膨胀） |
| `truncated` | 是否被截断 |
| `reasoningChars` | 推理内容字符数（不存推理原文） |
| `errorCode` / `errorMessage` | |

> **消息表刻意不存 Schema 本体**，只存 `schemaHash` 与字节数。
> Schema 存在 `page_schemas` 或草稿里 —— 否则一条消息可能几 MB，列表查询会被拖死。

##### `ai_page_drafts` — 页面生成草稿（30 条）

| 字段 | 说明 |
| --- | --- |
| `userId` / `conversationId` / `pageId` | 归属 |
| `message` | 需求原文 |
| `planJson` / `parentPlanId` / `round` | **多轮规划**：每轮生成一个 plan，串成树 |
| `answersJson` | 对模型追问的回答 |
| `feedback` / `basePlanJson` | 用户反馈与基于哪个 plan 修改 |
| `status` | |
| `expiresAt` | **草稿有 TTL** |

> 这是「先规划后生成」的落点：`parentPlanId` + `round` 让多轮修改可追溯。
> `expiresAt` 防止草稿无限堆积。

##### `ai_images` — 图片（29 条）

| 字段 | 说明 |
| --- | --- |
| `userId` / `filename` / `contentType` / `size` | 元数据 |
| `sha256` | 内容哈希（去重） |
| `width` / `height` | 尺寸 |
| `gridFsId` | **GridFS 实际存储 id**（bucket `ai_images`） |
| `expiresAt` | **7 天过期** |

> 图片走 GridFS 而非直接存文档：Mongo 单文档上限 16MB，且大二进制会拖累集合。
> `expiresAt` 是硬要求 —— 用户上传的截图含敏感信息，不能永久保留。

#### 生成指标与质量

##### `ai_gen_metrics` — 生成指标（433 条）

**这是整个质量体系的原始数据源**，27 个字段：

| 字段 | 说明 |
| --- | --- |
| `scene` / `userId` | 维度 |
| `outcome` | 结果：`success` / `timeout` / `empty` / `error` / `cancelled` |
| `source` | **`user` 真实用户 / `eval` 评测流量**（隔离靠它） |
| `errorMessage` | |
| `errorCount` / `warningCount` | 校验错误/警告数 |
| `errorCodes` / `warningCodes` | 去重后的错误码列表 |
| `issuePaths` | **问题定位明细**，如 `PROP_TYPE /elementsMap/x/config/props/configField` |
| `repairRounds` | 结构校验失败后自动修复的轮数 |
| `parseRepaired` | JSON 解析失败后是否重试过 |
| `conversationId` / `messageId` / `traceId` | **三层定位**：会话 → 消息 → 上游追踪 |
| `adoption` | 采用结果：`asIs` / `edited` / `discarded` |
| `editedRatio` | 改动比例 0~1（仅 `edited` 时有意义） |
| `citationCount` / `exemplarHitCount` | **知识传导链**：引用了多少知识/范例 |
| `truncated` / `latencyMs` / `totalTokens` | 耗时与 token |
| `fingerprint` / `model` / `promptVersion` | **环境指纹**：把指标变化归因到具体变量 |

> **三个设计要点**：
> 1. `source=eval` 让评测流量默认不计入线上聚合 —— 否则跑一次评测会"污染"真实指标
> 2. `issuePaths` 存路径而非只存错误码：只存 code 时统计能说"有 PROP_TYPE"，
>    但说不出**是哪个组件哪个属性**，改提示词只能靠猜
> 3. `citationCount` / `exemplarHitCount` 是"知识库有没有用"的唯一证据 ——
>    没有它，"知识库提升了质量"永远只是信仰

#### 采用率的口径（2026-11-27 修正，两次）

**这是唯一能回答"质量行不行"的信号**：结构合法只说明能编译，只有人真的用了才说明有用。
前端在「保存页面成功」时调 `POST /api/ai/quality/adoption`，后端按
`traceId`（Agent 的 runId）→ `messageId` → `conversationId` 顺序定位那一次生成。

```text
reported          = asIs + edited + discarded        有采用结论的生成数
reportingCoverage = reported / successCount          覆盖率（数据完整度，单列）
adoptedRate       = (asIs + edited) / reported       采用率，**分母是 reported**
asIsRate          = asIs / reported
```

**修正一：分母从 `successCount` 改成 `reported`**

```text
旧：adoptedRate = (asIs + edited) / successCount
    实测 6/293 = 0.0205 → 显示「采用率 2.05%」，读起来像质量灾难
    真实含义只是「2% 的生成带采用数据」

新：分母用 reported，覆盖率单列
    同一批数据读出 adoptedRate=1.0、reportingCoverage=0.0205 —— 这才是两个数想说的话
```

失真是**双向加剧**的：埋点接得越全、用户越少保存（直接关页面拿不到结论），旧算法越偏低。
于是它永远回答不了"质量好不好"，只会变成"上报接得全不全"。

**修正二：`reported = 0` 时三个字段全给 `null`（不是 0）**

```text
null = "这条管道还没跑"      0 = "判断过，且全部没采用"
```

实测 `reported=0` 的窗口确实存在（11-21 / 11-23 / 11-25）。
给 `0.0` 会让趋势图在那三天画出「覆盖率 0%」的坑，看起来像两次暴跌。

**三个可直接验算的派生关系**（判断口径是否对上，看关系而非记数字）：

```text
adoptedRate = 1 - discardedCount / reported      丢弃率与采用率互补
reportingCoverage × successCount = reported
旧口径值 = (asIs + edited) / successCount
        = adoptedRate × reportingCoverage        历史趋势点可精确还原
```

> ⚠️ **看采用率前必须先看覆盖率**。覆盖率低时样本有偏（愿意保存的人 ≠ 直接关掉的人）。
> 且覆盖率**天然只适合短窗口**：埋点 11-27 才接上，`days=7/30` 会被埋点前的历史稀释到 2.7%，
> 而 `days=1` 是 87.5%。同一接口换窗口差 30 倍，长窗口读数没有信息量。
>
> `asIs` 的语义取决于前端是否「每次保存都重报」：当前实现是重报，
> 所以 `asIs` = 「**最近一次**保存时仍与应用那刻一致」，已接近"最终采用"。
> 早期（只在首次保存报）= 「首次保存即原样」，会高估 —— 后续大改不上报。

##### `ai_quality_suggestions` — 质量改进建议（1 条）

| 字段 | 说明 |
| --- | --- |
| `type` | 建议类型（如 `PROMPT_FIX`） |
| `dedupKey` | 去重键 |
| `title` / `evidence` / `action` / `actionPayload` | 内容 |
| `targetDimension` | **目标指标维度**（效果回写要对比这个） |
| `baselineValue` / `effectValue` | 改前 / 改后值 |
| `verdict` | 判定（有效/无效） |
| `status` / `decidedBy` / `decidedAt` | 人工裁决 |
| `effectDueAt` / `effectCheckedAt` | **7 天后检查效果** |

> 闭环的最后一环：建议实施后，7 天到了自动对比 `targetDimension` 的前后值，
> 差值 ≥2 个百分点才算"有效"。没有 `baselineValue` 就没有闭环 —— 只能提建议，无法验证建议。

#### 变体自治

##### `ai_gen_variants` — Prompt 变体（5 条）

| 字段 | 说明 |
| --- | --- |
| `scope` | 作用域（如 `PROMPT_FRAGMENT`） |
| `content` | **变体正文**（会被拼进每次生成的 prompt） |
| `status` | `draft` / `testing` / `adopted` / `rejected` / `retired` |
| `reason` | 提出理由 |
| `baselineMetricJson` / `candidateMetricJson` / `deltaJson` | **A/B 两臂指标（JSON 字符串）** |
| `version` / `decidedBy` / `decidedAt` / `lastEvaluatedAt` | |

> **只有 `adopted` 会注入生成**（`GenVariantInjector` 每次生成都读 adopted 列表）。
> 这意味着：`testing` / `draft` / `rejected` / `retired` 对生成行为完全等价 —— 都是"不注入"。
>
> 所以 A/B 的实现是：基线臂置 `testing`（不注入）→ 跑 → 候选臂置 `adopted`（注入）→ 跑 →
> **无条件恢复 `testing`** → 按指标自动裁决。
> 「无条件恢复」是唯一不能省的一步：流程崩了而变体停在 `adopted`，
> 一条没验证过的要求会永久注入所有生产生成，且没人知道。
>
> ⚠️ **两臂必须串行**（`EvalExecutorService.executeAb` 的实际顺序）：
> ```java
> variantClient.decide(variantId, "test", runId);
> baseline  = runArm(samples, runId);          // 基线臂跑完
> variantClient.decide(variantId, "adopt", runId);
> candidate = runArm(samples, runId);          // 才开始候选臂
> finally { variantClient.decide(variantId, "test", runId); }   // 无条件回退
> ```
> 并发跑两臂会让基线臂中途读到 `adopted`，测出来的差异是"混了注入"，不是变体效果。

### 5.4 **free_eval**（6 集合，独立服务 8087）

> **2026-11-26 从 `free_ai` 拆出**。拆分理由：评测是"重跑批处理"，生成是"在线低延迟"，
> 扩缩容节奏与故障影响面完全不同；且 full 模式要部署到带 Chrome 的机器上。
> 拆分时**网关路径逐字保留**，前端零改动。
>
> ⚠️ `free_ai` 里**已无 `ai_eval_*`**，两个库零重名。曾经的"两库各存一份"
> 导致改了这边那边不生效，且 `_class` 指向已删的 `com.free.ai.model.document.*`，读取必炸。

#### `ai_eval_runs` — 评测运行结果（34 条）

| 字段 | 说明 |
| --- | --- |
| `runId` | 业务 ID（如 `2026-11-27-145952`） |
| `generatedAt` / `publishedBy` / `publishedAt` | |
| `payloadJson` | **整个评测报告的 JSON 字符串**（逐用例结果、漂移、归因、四个版本号） |

> 用"一个大 JSON"而不是拆成多张表：评测报告是**只写不查**的产物，
> 前端只按 `runId` 取整份。拆表会让写入变复杂而无收益。
>
> 结构：`{runId, schema:{cases:[{id, name, schemaValid, passed, usable, failed,
> observations, latencyMs, failedHardChecks, renderStatus, checks, validation}]}}`
> —— 注意 `failed` 里**混着观察项**，硬失败要看 `failedHardChecks`
> 或 `failed - observations`；整体成败只看 `usable`。

#### `ai_eval_run_tasks` — 评测任务队列（31 条，20 字段）

| 字段 | 说明 |
| --- | --- |
| `taskId` / `status` | `queued` / `running` / `succeeded` / `failed` / `cancelled` |
| `mode` | `struct` / `full` / `ab` |
| `caseIdsJson` / `repeat` | 本次跑的用例（空 = 全集）× 轮次 |
| `variantId` | **仅 `mode=ab` 必填**（要验证哪条变体） |
| `runId` | 产出报告的 ID（领取后生成） |
| `total` / `done` / `progress` | 进度（**必须逐条上报**，只在轮末报会让界面看起来卡死） |
| `stage` / `stageText` | 见下方 stage 枚举说明 |
| `currentCase` | 正在跑的用例 ID |
| `leaseOwner` / `leaseUntil` | 租约：持有者 + 到期时间（**8 分钟**） |
| `cancelRequested` | 取消标记（queued 立即终态；running 由 runner 下次心跳放弃） |
| `error` / `createdBy` / `createdAt` / `startedAt` / `finishedAt` | |

**三条硬约束**（都在服务端）：

```text
互斥：同一时刻只允许一个 queued/running（一次全量约 20 万 token，并发没有意义）
幂等：同参数 10 分钟内复用已有任务（响应 reused=true）
租约：running 的 leaseUntil 过期可被接管（否则进程崩一次任务永久卡住）
```

> ⚠️ **租约必须大于单条用例最长耗时**：`LEASE_MINUTES=8`，
> 而 `P2-G11` 单条实测约 182 秒、生成上限 300 秒。
> 早期设 2 分钟导致同一条用例被两个进程各跑一遍 —— 改小这个值前先看这条。

**`stage` 是 8 值稳定枚举，中文走 `stageText`**（2026-11-26 拆分）：

```text
queued / generate / render / ab_baseline / ab_candidate / ab_decide / done / cancelled
```

| 字段 | 谁读 | 用途 |
| --- | --- | --- |
| `stage` | 前端代码 | 稳定枚举，决定图标/文案/进度分段的映射，**不要用它做展示文字** |
| `stageText` | 人 | 中文展示文案（如「渲染 P2-G03」「臂A（基线，不注入）」） |

> 早期 `stage` 同时承担英文码与中文文案（`"生成中"` 这种直接写进去），
> 前端只能字符串匹配，改一个字的文案就断。
> 老数据可能缺 `stageText`，此时前端按 `GET /api/ai/eval/runs/stages` 返回的清单自行映射。
> `EvalStage.normalize()` 会把漂移时代的 `drift` 折叠成 `generate`、`apply`/`publish` 折叠成 `done`。

#### `ai_eval_case_sets` — 用例集（2 条，1 个 active / 11 条题）

| 字段 | 说明 |
| --- | --- |
| `version` | 如 `p2-2026-11-24` |
| `purpose` / `environmentJson` / `judgingJson` / `knownGapsJson` | 元信息 |
| `samplesJson` | **用例数组的 JSON 字符串** |
| `sampleCount` / `active` | |
| `importedBy` / `createdAt` / `updatedAt` | |

> 用例集存库而非 JSON 文件，是为了让"这次评测用的是哪版用例"可追溯（`caseSetVersion` 落进 run）。
> 种子在 `free-eval/src/main/resources/eval/golden-set.json`，由 `EvalCaseSeeder`
> 在**库为空时**自动播种 —— 已有数据绝不覆盖（否则重启一次就把线上调过的题冲回初始版本）。
>
> ⚠️ **`expect` 键在写入侧严格、读取侧宽容**（2026-11-27）：
> `POST /cases/save|import` 遇未知键返回 `1001` + 拼写候选（`requiredTpyes` → 「是不是 requiredTypes？」），
> 但运行时 `ExpectAssertions.translate` 只忽略不报错。
> 理由：写错键名会让断言**永不执行且看板全绿**（最难发现的失败），所以写入时必须拒；
> 但运行期抛错会让整次评测失败（老数据、直接改库都可能带旧键），代价太大。
> 已废弃的 4 个键（`mustValidate` / `mustApply` / `allowNoData` / `requiredMetrics`）会给出"为什么不能用"。

#### `ai_eval_policy` — 质量判据（L2，1 条，版本化）

| 字段 | 说明 |
| --- | --- |
| `version` / `active` | 如 `policy-2026-11-24` |
| `usableChecks` | **哪些检查算"页面可用"**（当前 9 个：`sse` / `parseOk` / `schema` / `validated` / `errors` / `truncated` / `hasDataSource` / `forbidInventedApis` / `applySmoke`） |
| `schemaChecks` | 哪些检查算"结构合法" |
| `dataComponentTypes` | 哪些组件类型必须绑数据源 |
| `minUsableRate` | 可用率门槛（当前 0.9） |
| `apiUrlPrefixes` | 合法接口前缀（当前 `["/api/newEnergyShaanxi/"]`）；为空时该断言**判通过** |
| `allowedUnusableCases` | 允许不可用的用例白名单 |
| `defaultMaxWarnings` | 警告上限 |

> 判据从代码搬到库，是为了"改判定标准不用发版"。
> 但 **L1 平台契约（Schema 合法性本身）仍在代码里** —— 那是 SRE 底线，不能被配置改掉。
>
> ⚠️ `usableChecks` 决定"硬失败 vs 观察项"：不在这个集合里的检查项失败**不影响可用率**。
> 实测一条 run 的 `type:` / `api:` / `field:` 全是 soft，只有 `parseOk` / `validated` /
> `errors` / `truncated` / `hasDataSource` 是 hard。

#### `ai_eval_capability_rules` — 能力规则（L3，1 条，版本化）

| 字段 | 说明 |
| --- | --- |
| `version` / `active` | 如 `cap-2026-11-24` |
| `rulesJson` | 规则数组：`{capability, assertions:[{verb, ...}]}` |
| `note` / `updatedBy` | |

> **「规则在库，动词在代码」**：规则是配置（当前 10 个标签：`filter` / `kpi` / `trend` /
> `table` / `pagination` / `tabs` / `ranking` / `dataBound` / `noExtra` / `minimal`），
> 但动词只有 20 个（`hasType` / `minTypeCount` / `hasBinding` / `minColumns` /
> `apiContains` / `hasDict` / `hasVariable` / `maxChartGrids` / `hasStyleKey` /
> `forbidInventedApis`…），在 `CapabilityRuleEngine` 里实现。
>
> 关键安全设计：**遇到未知动词必须判失败（FAIL），绝不能静默通过** ——
> 否则一次拼写错误会让所有能力断言形同虚设。
>
> `hasType`（有没有，按类型数）与 `minTypeCount`（有几个，按元素数）**语义不同，别混**。

#### `ai_eval_baselines` — 结构基线（16 条，仅服务 dry-run）

| 字段 | 说明 |
| --- | --- |
| `runId` / `caseSetVersion` / `generatedAt` | 来源 |
| `schemasJson` | 每个用例的 Schema 摘要（用于漂移比对） |
| `caseCount` | **合并后的总用例数**（不是本次跑的条数） |
| `mergedFromRunId` / `savedBy` | |

> **`caseCount` 是合并结果**：跑 2 条子集时，基线仍然是全量 10 条 ——
> 其余用例的参照不会被抹掉。没有这个合并逻辑，每次跑子集都会把基线毁掉。
>
> ⚠️ 2026-11-26 起 **`drift` / `baseline` / `alert` 三组接口已删除**，
> 其路径由 `DeprecatedEvalController` 返回 **1100 + 迁移指引**；
> 可用率回归（`/regression/*`）取代了结构漂移，不需要基线快照。
> 这个集合因此只剩 dry-run 在用，**不要再往里加东西**。
>
> 同理 `ai_eval_baseline_approvals` 是已清理的孤儿集合（基线变更审批，随 drift 一起废弃），
> 新环境不要再建。

#### 评测域与生成域的一句话边界

```text
free-eval（本服务）：用例集 / 判据 / 能力规则 / 任务队列 / 执行器 / 渲染烟测 / 可用率回归
free-ai（生成域）  ：ai_gen_metrics（每次生成的埋点）/ ai_gen_variants（已采纳的注入变体）
```

**"用不用得上"的判断标准**：这个数据是否**只与评测动作有关**（跑一次产生一份）？
是 → free_eval；否（生成时就产生）→ free_ai。

---

## 6. 存储容量与清理策略

| 数据 | 增长原因 | 现有策略 | 建议 |
| --- | --- | --- | --- |
| `ai_messages` | 每次生成 2 条 | 无 | 按 `conversation.deletedAt` 级联清理 |
| `ai_gen_metrics` | 每次生成 1 条 | 无 | 按天聚合后归档（原始保留 90 天） |
| `ai_eval_runs.payloadJson` | 每次评测 1 份，几十 KB | 无 | 保留最近 50 次，更早的只留摘要 |
| `rq_chunk` | 每篇文档几十到几百块 | 跟随文档版本 | 旧版本的切块应随版本清理 |
| `rq_metric_suggestion` | 4,637 行且持续增长 | 有 batch 处理接口 | 需定期归档 `ignored` |
| `ai_images` + GridFS | 每次上传截图 | **`expiresAt` 7 天** | 已有 TTL，需确认清理任务在跑 |
| `ai_page_drafts` | 每次规划 1 条 | `expiresAt` | 已有 |
| `sys_log` | 每次写操作 1 条 | 无 | 按 90 天滚动删除 |
| `pg_page_version` + `page_schema_versions` | 每次发布 1 份 | 当前 16 / 30 份 vs 199 页面 | 保留最近 20 个版本 |

> **Mongo 的 TTL 索引需要显式创建**（`expiresAt` 上建 `expireAfterSeconds: 0`），
> 否则字段存在也不会自动清理。部署新环境后要确认这一点。

---

## 7. 核心业务链路

### 7.1 页面生成（`POST /api/ai/chat/stream`）—— 系统最核心的链路

入口：`AiChatServiceImpl.stream(ChatStreamDTO, Long userId)`（`free-ai`，约 1,230 行）。
协议：**SSE**（`text/event-stream`），单向流式回传。

#### 7.1.1 端到端流程

```
前端 ──POST /api/ai/chat/stream──→ 网关（JWT → X-User-Id）
                                        ↓
                                   free-ai: stream()
                                        ↓
┌─────────────────────── 1. 前置检查与准备 ───────────────────────┐
│  · 配额与并发流锁（Redis）                                        │
│      锁：ai:lock:stream:{userId}       （同一用户同时只允许一路流） │
│      请求数：ai:quota:req:{userId}:{day}                          │
│      token：ai:quota:tok:{userId}:{day}                           │
│  · 场景解析（SceneRegistry）→ 得到该场景的 prompt 模板与校验策略    │
│  · 会话与历史（HistoryBuilder）→ 组装多轮上下文                    │
│  · 上下文准备（ChatContextPreparer）                              │
└───────────────────────────────────────────────────────────────┘
                                        ↓
┌─────────────────────── 2. 语义注入（Prompt 组装）───────────────┐
│  按顺序叠加，每一层都可能改变生成结果：                            │
│                                                                  │
│  ① 组件目录（ComponentCatalogEnricher）                          │
│     把 54 个 system 组件的 props/events/slots 摘要塞进 prompt，    │
│     让模型知道「有哪些组件可用、每个能配什么」                       │
│                                                                  │
│  ② 参考页面（ReferencePageClient → rq_page_index 检索）          │
│     找结构相似的已有页面当范例（few-shot）                         │
│     ⚠️ exemplarHitCount 必须在此刻记下（收尾时 context 已改，数不准）│
│                                                                  │
│  ③ 已采纳变体（GenVariantInjector）                              │
│     只读 status=adopted 的变体正文，追加到 message 末尾            │
│     无变体时原样返回 → 不改变既有行为                              │
│                                                                  │
│  ④ 字典 / 数据源 / 指标补全（SemanticContextEnricher）            │
│     从 plan 里提取引用了哪些 dictType / dataSourceCode / metric，   │
│     再补齐它们的**实际定义与契约**（不从模型猜，从库查）             │
│     三段落：L64 字典 / L116 数据源 / L246 指标                     │
│                                                                  │
│  ⑤ 参考图（多模态）                                              │
│     把最后一条 user 消息换成 image + text（imageIds 为空时跳过）    │
│                                                                  │
│  ⑥ 捕获跨线程状态                                               │
│     评测标记（EvalContext）与 traceId 必须在**请求线程**捕获，      │
│     因为收尾在另一个线程执行，读不到 ThreadLocal                    │
└───────────────────────────────────────────────────────────────┘
                                        ↓
┌─────────────────────── 3. 调上游模型 ──────────────────────────┐
│  ChatProvider（WebClient）→ 上游 OpenAI 兼容接口                 │
│  · 流式读 chunk，边转 SSE 边累计                                  │
│  · 心跳（AiStreamHeartbeat）→ 长时间无数据时保活连接                │
│  · 超时 / 截断 / 上游错误 → UpstreamErrorMapper 映射成业务错误码    │
└───────────────────────────────────────────────────────────────┘
                                        ↓
┌─────────────────────── 4. 解析与修复（最多 N 轮）──────────────┐
│  ① 解析（ResultParser）                                          │
│     · JSON 不合法 → ParseRepairService：把错误回给模型要求重出      │
│       （parseRepaired 标记，受 repairBudgetRatio 时间预算约束）    │
│                                                                  │
│  ② 归一化（顺序固定，不能换）                                     │
│     · SchemaTreeNormalizer      → 树结构修正（如根节点归一 PageContainer）│
│     · BindingNormalizer         → 数据绑定规范化                  │
│     · PageStyleNormalizer       → 页面级样式                     │
│     · ComponentStyleNormalizer  → 组件级样式                     │
│                                                                  │
│  ③ 校验 + 结构修复循环（L591 while）                              │
│     while (!truncated && rounds < maxRounds && needsRepair) {     │
│         预算检查（elapsed >= budgetDeadline 就停）                 │
│         PageRepairService.repair(...)   ← 只修「值得修」的问题      │
│         safeValidate(parsed)            ← PageSchemaValidator     │
│     }                                                             │
│                                                                  │
│     needsRepair 的判据见 RepairPolicy：                            │
│       可修警告码 = {PROP_TYPE, UNKNOWN_PROP}                      │
│       结构错误（errors）需要修；只有这两类警告也值得修              │
└───────────────────────────────────────────────────────────────┘
                                        ↓
┌─────────────────────── 5. 收尾（finalize）─────────────────────┐
│  · 落库 ai_messages（不存 Schema 本体，只存 schemaHash + 字节数）  │
│  · 记录 ai_gen_metrics（27 字段，含 outcome/错误码/issuePaths/     │
│    修复轮数/citationCount/exemplarHitCount/fingerprint）          │
│    ⚠️ source=eval 时默认不计入线上聚合                             │
│  · 范例回写（ExemplarReporter）→ 质量达标的 Schema 进范例池        │
│  · 释放 Redis 流锁                                                │
│  · 推送 SSE 终态（done 事件，含 result / validation / usage）      │
└───────────────────────────────────────────────────────────────┘
```

#### 7.1.2 关键设计说明

**① 为什么校验和修复要循环，而不是一次校验**

模型输出经常差一点：`propType` 拼错、用了未声明的属性。直接报错给用户是最差体验，
所以走「校验 → 把错误反馈给模型 → 重出 → 再校验」，最多 `maxRounds` 轮。
但**必须有时间预算**（`repairBudgetRatio`），否则一次修复可能吃掉整个请求超时。

**② 为什么归一化顺序固定**

`SchemaTreeNormalizer` 会重建 `elementsMap`，`BindingNormalizer` 依赖树结构找绑定，
样式归一化依赖前两者已稳定。换顺序会产生"绑定找不到组件"这类隐蔽 bug。

**③ 为什么 `exemplarHitCount` 和评测标记要提前捕获**

收尾在异步线程执行。`ThreadLocal`（`EvalContext` / `TraceContext`）在那个线程里是空的。
必须在请求线程取值、塞进 `StreamState` 带过去。这是踩过的坑：
之前没捕获，导致所有评测流量都被算成线上流量。

**④ 关键错误码**

| 码 | 含义 | 来源 |
| --- | --- | --- |
| `1100` | 图片过期/不存在 | free-ai |
| `1002` | token 无效或过期 | 网关 |
| `1003` | 权限快照缓存未命中 | `RequirePermAspect` |
| `1004` | 无该权限码 | `RequirePermAspect` |
| `1200` | 业务校验失败（如状态不允许） | 各服务 |
| `1001` | 参数错误 | 各服务 |
| `5000` | 服务端未知异常 | 全局兜底 |

> ⚠️ **`5000` 是兜底，不是正常返回**。参数问题应该被显式捕获并返回 `1001`。
> 曾经因为没捕获 `IllegalArgumentException`，前端把「你没选变体」当成后端故障去重试。

#### 7.1.3 五个 AI 场景

| 场景 | 用途 | 入口 |
| --- | --- | --- |
| `page_generate` | 自然语言直接生成页面 | `/api/ai/chat/stream` |
| `page_generate_from_plan` | 基于已确认的 plan 生成 | 同上 |
| `page_modify` | 修改已有页面（需 `basePageId`） | 同上 |
| `page_plan` | 只出计划，不生成 Schema | `/api/ai/page/plan` |
| `page_repair` | 修复不合法的 Schema | `/api/ai/page/repair`（内部） |

> 「先规划后生成」的价值：`page_plan` 让用户先看模型的理解，确认后再生成。
> 避免直接生成一个方向完全错的页面（token 成本高、用户等待久）。

---

### 7.2 知识入库链路

支持 4 类来源：**粘贴 / 文件上传（含 OCR）/ Confluence / 语雀**。

```
┌── 来源 ─────────────────────────────────────────────┐
│ manual     POST /documents/import     直接给 Markdown │
│ upload     POST /documents/upload     PDF/DOCX/图片    │
│ confluence POST /documents/confluence/import          │
│ yuque      POST /documents/yuque/import               │
└───────────────────────┬─────────────────────────────┘
                        ↓
        ① 定位（按 source_type + source_ref 查已有文档）
            已存在 → 新建版本；不存在 → 新建文档
                        ↓
        ② 解析（Parser SPI，按格式选实现）
            · Markdown / HTML → commonmark
            · PDF → 文本层提取（无文本层则转 OCR）
            · DOCX → POI
            · 图片 → OCR（rapidocr-onnxruntime，pp-ocrv4）
            ⚠️ 语雀 Markdown 标题带 <font> 标签，必须先归一化，
              否则 TextContentRenderer 会原样保留进正文
                        ↓
        ③ 版本化（rq_document_version）
            content_hash = sha256(rawText + parserVersion + chunkerVersion)
            · 内容没变（hash 相同）→ 不产生新版本，直接返回
            · 原件存 GridFS（original_ref），供原页预览与 OCR 缓存
                        ↓
        ④ 切块（rq_chunk）
            按标题层级切，标注 chunk_type：
              requirement / metric_def / acceptance / table / narrative
            保留 heading_path 与 page_start/page_end（OCR 文档有页码）
                        ↓
        ⑤ 嵌入（可选，Qdrant）
            embedding_status: none → pending → embedded / failed
            · Qdrant 未启用时保持 none，检索走 MySQL 全文索引
                        ↓
        ⑥ 派生（异步任务）
            · 指标识别 → rq_metric_suggestion（4,637 条候选的来源）
            · 页面索引 → rq_page_index + rq_page_logic
            · 组件能力物化 → rq_component_capability
```

**关键设计**：

| 设计 | 原因 |
| --- | --- |
| `content_hash` 含 parser/chunker 版本 | 换解析器或切块策略必须产生新版本，否则旧切块被误认为有效 |
| 原件存 GridFS | 原页预览（OCR 文档的页码溯源）需要原图；也便于重新解析 |
| 空正文返回 200 记 `skipped` 而非 `failed` | 语雀纯画板文档 `/markdown` 返回 200 + 空正文。判 `failed` 会导致 `archiveMissing` 永久阻断 |
| 切块保留 `heading_path` | 检索命中后能告诉用户"这句话在第几节"，而不只是一段文本 |

---

### 7.3 页面版本与环境部署

```
       ┌──────────────────────────────────────────────┐
       │  编辑（draft）                                │
       │  pg_page.status=draft                         │
       │  Mongo page_schemas（当前工作副本）             │
       └───────────────┬──────────────────────────────┘
                       │ POST /api/pages/publish
                       ↓
       ┌──────────────────────────────────────────────┐
       │  发布一个版本                                  │
       │  ① Mongo page_schema_versions 写入快照         │
       │  ② pg_page_version 插入 (page_id, version,     │
       │     schema_ref → 快照 _id)                     │
       │  ③ pg_page.status=published, version=N         │
       └───────────────┬──────────────────────────────┘
                       │ POST /api/pages/deploy {env}
                       ↓
       ┌──────────────────────────────────────────────┐
       │  部署到环境                                    │
       │  pg_page_env 更新指针 (page_id, env) → version │
       │  ★ 不复制 Schema，只改指针                     │
       └───────────────┬──────────────────────────────┘
                       ↓
     渲染端按 (pageId, env) 取 pg_page_env.version
                → pg_page_version.schema_ref
                → Mongo page_schema_versions.schema
```

**两个操作的区别**：

| 操作 | 语义 | 影响 |
| --- | --- | --- |
| `publish` | 产生新版本 | 只改 `pg_page`，**线上不受影响** |
| `deploy` | 把某版本指向某环境 | 改 `pg_page_env`，**该环境立即生效** |
| `rollback` | 把指针指回旧版本 | 改 `pg_page_env`，不产生新版本 |
| `offline` | 下线 | `pg_page.status=offline` |

> **为什么 deploy 只是改指针**：同一份快照可以被 test / pre / prod 同时指向。
> 复制 Schema 会导致"三个环境各有一份，改了一个另两个不知道"。

---

### 7.4 评测链路（生成质量）

> ⚠️ **2026-11-26 起评测整体迁入 `free-eval`（8087）**：
> 不再有 Node runner 进程、不再有 Windows 计划任务、不再有 `scripts/eval/*.mjs`。
> **执行器内建在服务里**（`EvalExecutorService`，`@Scheduled` 每 20 秒轮询）。
> 保留"队列 + 租约 + 拉模式"是为了进程重启后不重复跑、以及同一时刻只跑一个。

```
页面「跑评测」                         free-eval 内建执行器（@Scheduled 20s）
POST /api/ai/eval/runs/start                 │
  {mode: struct|full|ab,                     │  每 20 秒轮询
   caseIds?, repeat?, variantId?}             │  claim(runnerId, null)
        ↓                                     │       ↓
  ai_eval_run_tasks 插入                      │  领到任务（租约 8 分钟）
  status=queued, total=用例数×repeat(×2 if ab) │       ↓
        ↓                                     │  读取用例集 / 判据 / 能力规则
  互斥检查（已有活动任务则拒绝，              │       ↓
   同参数 10 分钟内返回已有任务 reused）      │  逐条生成（带 X-Eval-Run-Id）
        ↓                                     │       ↓
  等执行器领取 ─────────────────────────────→ │  逐条上报 done + currentCase
                                              │       ↓
                                              │  EvalJudge 判定（SchemaFacts 抽事实 +
                                              │   CapabilityRuleEngine 20 个动词）
                                              │       ↓
                                              │  full 模式再跑渲染烟测（CDP + 无头 Chrome）
                                              │       ↓
                                              │  写 ai_eval_runs，上报终态
                                              ↓
                            ai_eval_runs（payloadJson 存整份报告）
                            ai_eval_baselines（结构基线，按 caseCount 合并，仅 dry-run 用）
```

**两个容易踩的领取问题**：

```text
① 必须先 claim(runnerId, null)（只给非 full），无任务且启用渲染时再 claim(runnerId, "full")
   只调 claim(…, "full") 会只认 full，struct 任务反而永远领不到
② claim 返回 {task: view(task)}，执行器要解一层才能拿到任务体
```

**`mode=full` 的前提**：`eval.render.enabled=true` + 本机有 Chrome。
未启用时 full 任务**不会被领取**（启动日志有明确提示）——
否则任务会静默排队，还会被 hint 误导成"执行器没运行"。

**已删除的接口（勿再调用）**：

```text
/eval/drift/*     /eval/baseline/*     /eval/alert/*
```

这三组在 2026-11-26 随"结构漂移"一起删除，路径由 `DeprecatedEvalController` 返回
**1100 + 迁移指引**。不加这个 Controller 会掉进 `NoHandlerFoundException` → 5000，
前端会以为是服务故障去查状态。
**结构漂移已被"可用率回归"取代**（`/api/ai/eval/regression/*`）：
比的是可用率本身与退步用例，不需要基线快照。

**成本预告（`GET /runs/estimate`）必须支持 `mode`**：

```jsonc
// GET /api/ai/eval/runs/estimate?mode=ab
{ "generations": 22,        // 11 题 × 2 臂
  "minutes": 22,
  "tokens": 396000,
  "mode": "ab",
  "needsBrowser": false,
  "arms": 2,
  "note": "A/B 两臂：基线（变体不注入）+ 候选（变体注入），跑完自动裁决" }
```

```text
mode=struct（缺省）→ 单臂，无 arms
mode=full          → needsBrowser=true
mode=ab            → generations/minutes/tokens 全部 ×2，带 arms=2 + note
未知 mode          → 按 struct 兜底，不报错
```

> 2026-11-27 修：原先 `estimate()` 的签名里没有 `mode`，传了被 Spring 当未知参数忽略，
> 永远返回单臂；而 `totalOf` / `estimateMap` 里的 ab 分支早写好了，只是走不到
> （`arms` 不可达）。判断依据就在这：若本不打算支持，那两处分支不会存在。
> 同时修了 `minutes` 返回字符串的类型缺陷（`Math.round` 返回 `long`，
> 而 `JacksonConfig` 把 `Long` 全局序列化成字符串，导致同响应里
> `generations:22` 与 `minutes:"22"` 类型不一致）。

**四个必须对的数字**（错一个页面就会明显不对）：

| 字段 | 正确值 | 错了会怎样 |
| --- | --- | --- |
| `total` | 用例数 × repeat，A/B 再 ×2 | 进度永远走不到 100% |
| `done` | 逐条上报（每条用例前后各一次） | 10 分钟里进度恒为 0，像卡死 |
| `leaseUntil` | now + 8 分钟 | G11 单条 182 秒，2 分钟会被别的 runner 接管重跑 |
| `caseCount`（基线） | 合并后的全量条数 | 跑 2 条子集会把全量基线毁成 2 条 |

**评测流量隔离**：生成请求带 `X-Eval-Run-Id` → `EvalContext` → `AiGenMetric.source=eval`，
聚合默认排除。已实测：跑一轮前后 `sampleCount` 都是 286。

**质量归因（6 个互斥桶）**：

| 桶 | 判定依据 | 优先级 |
| --- | --- | --- |
| `resource` | 数据源/字典/接口取不到 | 1（最高） |
| `contract` | 组件契约与描述符不符 | 2 |
| `structure` | Schema 结构非法 | 3 |
| `requirement` | 需求本身矛盾/缺失 | 4 |
| `timeout` | 超时 | 5 |
| `random` | 模型随机性（同输入不同输出） | 6 |

> **归因必须互斥**：一个用例只落一个桶。否则「结构问题」和「契约问题」会同时计数，
> 加起来超过总数，看板自相矛盾。
>
> 优先级的意义：资源取不到时结构必然也不对，但**根因是资源**，
> 报成结构问题会让所有人去改提示词，白费功夫。

---

### 7.5 变体自治闭环

```
① 提出候选          POST /api/ai/eval/variant/propose
   {scope, content, reason}  →  status=draft
   ⚠️ 内容必须含可读字符（中文/字母/数字），否则 1001
        ↓
② 发起 A/B          POST /api/ai/eval/runs/start {mode:'ab', variantId, caseIds(≥5)}
        ↓
③ runner 执行两臂
   ├─ 臂 A（基线）：variant → testing（**不注入**）→ 跑一遍 → 记 errorCount/warningCount
   ├─ 臂 B（候选）：variant → adopted（**注入**）  → 跑一遍 → 记 errorCount/warningCount
   ├─ **无条件恢复** variant → testing
   └─ 候选臂结束后先查状态：已被人改动 → 跳过自动裁决（人的决定优先）
        ↓
④ 自动裁决          POST /api/ai/eval/variant/ab-result {baseline, candidate, autoDecide}
   判据（刻意保守）：
     errorDelta   = baseline.errorCount   - candidate.errorCount
     warningDelta = baseline.warningCount - candidate.warningCount
     · 任一为负（变差）           → rejected
     · 任一 ≥ 阈值(默认1)且无变差  → adopted
     · 提升未达阈值               → rejected
     · 内容不可读                 → rejected（哪怕指标达标）
        ↓
⑤ 生效             adopted 变体由 GenVariantInjector 注入**每一次**生成
```

**为什么阈值是"≥1 且无变差"而不是"综合得分"**：

一个不会让系统变差的机制，才敢常开。综合得分会让"错误少了 1 个但警告多了 5 个"被判为改进，
而警告多了最终会变成错误。宁可错过，也不要引入回退。

**为什么 A/B 至少要 5 条用例**：实测 2 条时两臂各有输赢、完全对称 ——
那是模型随机性，不是变体效果。门槛在服务端强制，任何调用方绕不过去。

**唯一的不可逆风险点**：`adopted` 会立即注入所有生产生成。
所以「恢复 testing」是无条件执行的（catch + finally 路径），
且**不能把 `process.exit()` 写在恢复之前** —— 它会跳过 finally。

---

### 7.6 Agent 链路（free-agent，Python）

独立服务，走 LangGraph 状态机，不是单次生成。

```
前端 POST /api/agent/conversations  →  创建会话
        ↓
POST /api/agent/stream {goal, pageId?, mode: create|modify}
        ↓
   AgentState（含 runId）
        ↓
   ┌─────────────────────────────────────┐
   │  规划 → 工具调用 → 观察 → 再规划      │  循环
   │  工具：读写页面、查组件、查知识…       │
   └─────────────────────────────────────┘
        ↓
   SSE 流式回传（思考过程 + 最终结果）
        ↓
   由 Agent 调 free-ai / free-page 完成实际写入
```

**与 free-ai 的关系**：Agent 是"编排者"，free-ai 是"生成器"。
Agent 可以多次调 free-ai、多次改页面，而 free-ai 单次只产出一份 Schema。

**追踪链**：Agent 把 `runId` 作为 `X-Trace-Id` 传给下游，
这样一次 Agent 会话里的多次生成能被串起来（`AiGenMetric.traceId`）。

> Agent 侧的踩坑：`httpx.Headers.items()` 会把 key 转小写，取值要用 `.get()`；
> `trace_id` 用 `contextvars` 而非函数参数传递，否则所有现有调用点都要改签名。

---

## 8. 接口清单（235 个）

调用约定：
- 全部经网关 `http://<host>:8080`，路径以 `/api/` 开头
- 除 `/api/auth/login` 外都要 `Authorization: Bearer <jwt>`
- 统一响应 `{code, message, data}`，`code=0` 成功
- 分页参数通常是 `pageNum` / `pageSize`，列表类接口部分用 POST 传查询体

### 8.1 free-system（32）

```
认证
  POST /api/auth/login              用户名密码登录 → JWT
  POST /api/auth/refresh            续期
  POST /api/auth/logout             登出（令牌进黑名单）
  POST /api/auth/ticket             签发一次性票据（iframe/嵌入场景）
  POST /api/auth/exchange           用票据换 JWT
  GET  /api/auth/user               当前用户 + 权限码
用户
  POST /api/users/list | create | update | delete | reset-password
  GET  /api/users/detail
角色
  POST /api/roles/list | create | update | delete
  GET  /api/roles/detail
菜单与权限
  POST /api/menus/list | create | update | delete
  GET  /api/menus/detail
系统设置
  GET  /api/system                  读设置
  POST /api/system                  改设置
审计与统计
  POST /api/logs/list               审计日志分页
  GET  /api/dashboard/stats         工作台统计
  GET  /api/dashboard/trend         趋势
  POST /api/dashboard/visit         记录访问
内部（不走网关）
  POST /internal/audit/log          其他服务写审计
  POST /internal/users/names        批量查用户名
  POST /internal/users/roles        查用户角色
```

### 8.2 free-page（60）

```
页面
  POST /api/pages/list | create | update | delete | copy
  GET  /api/pages/detail
  GET  /api/pages/bootstrap         编辑器初始化（一次性拿模块/组件/字典/数据源）
  POST /api/pages/publish           发布一个版本
  POST /api/pages/deploy            部署到环境（改指针）
  POST /api/pages/rollback          回滚到旧版本
  POST /api/pages/offline           下线
  POST /api/pages/restore           从回收站恢复
  POST /api/pages/versions          版本列表
  GET  /api/pages/published         渲染端取已发布 Schema
  POST /api/pages/module            按模块筛页面
页面 ACL
  POST /api/pages/acl/grant | list | revoke
  GET  /api/pages/acl/mine          我有哪些页面的权限
模板
  POST /api/templates/list | create | update | delete | create-page
  GET  /api/templates/detail
模块
  POST /api/modules/list | create | update | delete
  GET  /api/modules/detail
数据源
  POST /api/dataSources/list | create | update | delete
  GET  /api/dataSources/detail
组件
  POST /api/components/list | create | update | delete | import
  GET  /api/components/detail
  GET  /api/components/catalog      组件面板目录（含分组与排序）
字典
  POST /api/dicts/list | create | update | delete
  GET  /api/dicts/detail
变量
  POST /api/variables/list | create | update | delete
  GET  /api/variables/detail
样式集
  POST /api/styleSets/list | create | update | delete | detail
演示
  GET  /api/demo
```

### 8.3 free-knowledge（73）

```
文档
  POST /api/knowledge/documents/list | import | update | delete | reindex | upload
  GET  /api/knowledge/documents/detail | content | original | ocr/status
  POST /api/knowledge/documents/chunks        切块列表
  POST /api/knowledge/documents/versions      版本列表
文档 ACL
  POST /api/knowledge/documents/acl/grant | list | revoke
来源同步
  POST /api/knowledge/documents/confluence/import | sync
  GET  /api/knowledge/documents/confluence/status
  POST /api/knowledge/documents/yuque/import | sync
  GET  /api/knowledge/documents/yuque/status
检索
  POST /api/knowledge/search                  关键词/混合检索
  POST /api/knowledge/requirements/list       需求类文档
指标
  POST /api/knowledge/metrics/list | create | update | delete
  GET  /api/knowledge/metrics/detail
指标候选（待建）
  POST /api/knowledge/metrics/suggestions/list | create | delete | ignore | rebuild
  POST /api/knowledge/metrics/suggestions/batch-create | batch-delete
关联
  POST /api/knowledge/links/list | metric | metric/batch | page | data-source | delete
页面索引
  POST /api/knowledge/page-index/list | rebuild
  GET  /api/knowledge/page-index/detail
组件能力
  POST /api/knowledge/components/list | sync | observations/ingest
  GET  /api/knowledge/components/detail | observations/stats
  GET  /api/knowledge/components/knowledge/stats | conflicts
  POST /api/knowledge/components/knowledge/reconcile      ⚠️ 会改系统行为，需二次确认
范例池
  GET  /api/knowledge/exemplars/search | stats
  POST /api/knowledge/exemplars/set-enabled
嵌入与运维
  GET  /api/knowledge/embedding/status
  POST /api/knowledge/embedding/probe | rebuild          需 knowledge:ops:manage
任务队列
  POST /api/knowledge/tasks/list | enqueue | retry | cancel | cleanup
  GET  /api/knowledge/tasks/detail | stats
  POST /api/knowledge/jobs/list                            旧版任务表
  GET  /api/knowledge/jobs/detail
内部（不走网关）
  POST /internal/knowledge/retrieve            切块检索（free-ai 调用）
  POST /internal/knowledge/metrics/resolve     指标定义解析
  POST /internal/knowledge/pages/index         页面索引写入
  POST /internal/knowledge/pages/reference     参考页面检索
  POST /internal/knowledge/exemplars/ingest    范例写入
```

### 8.4 free-ai（29）

> 只列**生成域**端点。评测域（用例集/判据/能力规则/任务/结果）已迁到 free-eval，见 §8.5。

```
生成
  POST /api/ai/chat/stream           ★ 核心：SSE 流式生成
  GET  /api/ai/config                可用性探测（enabled / 模型名 / 场景 token 上限 / 流控参数）
  POST /api/ai/page/plan             只出计划（先规划后生成）
  POST /api/ai/page/plan/confirm     确认计划
  POST /api/ai/page/plan/reject      拒绝计划
  POST /api/ai/page/generate         按已确认 Plan 生成整页（SSE）
会话
  POST /api/ai/conversations/list | delete | rename
  GET  /api/ai/conversations/detail
图片
  POST /api/ai/images/upload         multipart，拿 imageId（7 天 TTL，仅本人可见）
  GET  /api/ai/images/detail | raw
质量总览与闭环
  GET  /api/ai/quality/overview                      总览（采用率/结构率/失败构成/知识传导）
  POST /api/ai/quality/adoption                      采用率上报（traceId|runId / messageId / conversationId）
  GET  /api/ai/quality/suggestions | suggestions/stats
  POST /api/ai/quality/suggestions/generate | decide | writeback
成长趋势（生成域数据）
  GET  /api/ai/eval/growth/summary | growth/trend
变体自治（生成域动作）
  GET  /api/ai/eval/variant/list | detail | stats
  POST /api/ai/eval/variant/propose | decide | ab-result
```

**关键端点说明**：

| 端点 | 要点 |
| --- | --- |
| `chat/stream` | SSE 六类事件：`meta` / `reasoning` / `delta` / `ping`(15s) / `done` / `error`。`messageId` 在 `meta` 与 `done` 里**同一个值** |
| `quality/adoption` | `action` ∈ `asIs`/`edited`/`discarded`；幂等（last-wins）；匹配不到返回 `updated=false` **不报错**（埋点不能打扰保存）；传了 `traceId`/`messageId` 却没命中**不降级**（降级会把采用挂到另一次生成上） |
| `page/plan` | 带 `planId` 即"补充信息后重新规划"，旧草稿置 `superseded` |
| `page/generate` | 传 `planId` 要求草稿已 `confirmed`，否则 1200 |

---

### 8.5 free-eval（41）

> 2026-11-26 从 free-ai 拆出。**网关路径与迁移前逐字一致，前端零改动。**

```
评测任务
  GET  /api/ai/eval/runs/estimate                    预估（须带 mode=struct|full|ab；ab 时 arms=2、数字×2）
  GET  /api/ai/eval/runs/stages                      stage 枚举清单（前端映射图标/文案）
  POST /api/ai/eval/runs/start                       发起（mode: struct|full|ab；ab 需 variantId 且用例≥5）
  GET  /api/ai/eval/runs/{taskId} | runs/list        查进度（含 stage/stageText/hint/currentCase）
  POST /api/ai/eval/runs/{taskId}/cancel             取消（queued 立即终态；running 由执行器下次心跳放弃）
  POST /api/ai/eval/runs/claim                       执行器领取（拉模式，租约 8 分钟）
  POST /api/ai/eval/runs/{taskId}/report             执行器上报进度/终态
评测结果
  GET  /api/ai/eval/regression/latest | cases        可用率回归（取代结构漂移）
用例集
  GET  /api/ai/eval/cases/active | list | detail
  POST /api/ai/eval/cases/save | import | activate | delete
       ⚠️ save/import 校验 expect 键：未知键返回 1001 + 拼写候选（运行时则忽略，见 §5.4）
质量判据（L2）
  GET  /api/ai/eval/policy/active | list
  POST /api/ai/eval/policy/save | activate
能力规则（L3）
  GET  /api/ai/eval/capability-rules/active | list | detail | verbs
  POST /api/ai/eval/capability-rules/save | activate | dry-run
已废弃（返回 1100 + 迁移指引，勿再调用）
  POST /api/ai/eval/drift/publish                     ← 已删除
  GET  /api/ai/eval/drift/latest | detail | runs | trend | status   ← 已删除
  GET  /api/ai/eval/baseline/latest | list | detail   ← 已删除
  POST /api/ai/eval/baseline/save                     ← 已删除
  GET  /api/ai/eval/alert/config                      ← 已删除
  POST /api/ai/eval/alert/run | test                  ← 已删除
```

**三条硬约束**（都在服务端，前端只能等提示）：

```text
互斥：同一时刻只允许一个 queued/running（一次全量约 20 万 token）
幂等：同参数 10 分钟内复用已有任务（响应 reused=true，别傻等它变 running）
租约：running 的 leaseUntil 过期可被接管（进程崩了不会永久卡住）
```

**`mode=ab` 的三个前提**（缺一个直接 failed，不是警告）：

```text
① 必须带 variantId（要验证哪条变体）
② 用例数 ≥ 5（少于 5 条两臂差异是模型随机性，实地验证过）
③ 两臂必须串行（变体的 adopted 是全局状态，并发会让基线臂中途读到注入）
```

**按权限码分组**（前端按钮显隐依据）：

| 权限码 | 覆盖接口 |
| --- | --- |
| `ai:eval:run` | `runs/start`、`runs/{id}/cancel`、`runs/claim`、`runs/{id}/report` |
| `ai:eval:manage` | `capability-rules/*`、`policy/*`、`suggestions/decide`、`variant/decide`、`variant/propose` |
| `knowledge:task:view` | `tasks/list`、`tasks/detail`、`tasks/stats` |
| `knowledge:task:manage` | `tasks/enqueue`、`retry`、`cancel`、`cleanup` |
| `knowledge:ops:manage` | `embedding/rebuild`、`embedding/probe`、`page-index/rebuild`、`components/sync` |
| `page:create` / `page:update` / `page:delete` / `page:publish` / `page:rollback` / `page:acl` | 对应页面操作 |
| `knowledge:doc:upload` / `update` / `delete` / `acl` | 对应文档操作 |
| `knowledge:metric:manage` | `metrics/*` |

---

## 9. 运维手册

### 9.1 健康检查

```powershell
# 六个 Java 服务（gateway 8080 是唯一对外入口，其余只内网可达）
foreach ($p in 8080,8081,8082,8083,8084,8087) {
  try { $r = Invoke-WebRequest "http://127.0.0.1:$p/health" -TimeoutSec 4 -UseBasicParsing
        "$p → $($r.StatusCode)" } catch { "$p → DOWN" }
}
# 两个 Python 服务（另仓 free-code-python）
foreach ($p in 8085,8086) {
  try { $r = Invoke-WebRequest "http://127.0.0.1:$p/health" -TimeoutSec 4 -UseBasicParsing
        "$p → $($r.StatusCode)" } catch { "$p → DOWN" }
}
```

`/health` 是唯一对外暴露的 actuator 端点（`include: health,info`）。
刻意不暴露 `env` / `heapdump` / `configprops` —— 它们会泄漏配置与密钥。

### 9.2 重启单个服务

```powershell
# free-ai（fat jar 启动，改代码后必做）
$c = Get-NetTCPConnection -State Listen -LocalPort 8083 -ErrorAction SilentlyContinue
if ($c) { Stop-Process -Id $c.OwningProcess -Force; Start-Sleep 3 }
mvn -o -B -pl free-ai -am -DskipTests package
.\scripts\run-free-ai.ps1 -Background

# free-eval（同样 fat jar，需 EVAL_AI_PASSWORD；full 模式另需 EVAL_RENDER_ENABLED + Chrome）
$c = Get-NetTCPConnection -State Listen -LocalPort 8087 -ErrorAction SilentlyContinue
if ($c) { Stop-Process -Id $c.OwningProcess -Force; Start-Sleep 3 }
mvn -o -B -pl free-eval -DskipTests package
$env:EVAL_AI_PASSWORD='admin123'
Start-Process java -ArgumentList '-jar','free-eval\target\free-eval-0.0.1-SNAPSHOT.jar'
```

⚠️ **顺序不能反**：先停 → 再打包 → 最后起。
jar 被占用时 repackage 会失败并把 jar 打回薄 jar。

### 9.3 评测执行器（不再是计划任务）

> ⚠️ **2026-11-26 已删除**：Windows 计划任务 `free-code-eval-runner`、
> `scripts/run-eval-runner.ps1`、`scripts/eval/*.mjs` 全部移除。
> **执行器内建在 free-eval 进程里**（`@Scheduled` 每 20 秒轮询），不需要单独启任何东西。

```powershell
# 确认执行器在工作（看日志有没有领取动作）
Get-Content logs\fe.out.log -Tail 50 | Select-String 'claim|领取|stage'

# 看有没有卡住的任务（queued 很久 = 没人领；running 但 leaseUntil 过期 = 可被接管）
docker exec free-mongodb mongosh --quiet free_eval --eval "
db.ai_eval_run_tasks.find({status:{\$in:['queued','running']}})
  .forEach(function(t){ print(t.taskId+'  '+t.status+'  stage='+t.stage+'  lease='+t.leaseUntil); });"
```

**三个只有当"评测不动"时才需要查的点**：

```text
① mode=full 的任务永远不被领取 → eval.render.enabled=false 或本机无 Chrome
   启动日志会明确提示「渲染烟测未启用」
② 任务 queued 但不被领       → 检查 free-eval 进程是否活着、Nacos 里是否注册
③ running 但进度不动          → 看 leaseUntil 是否过期（过期会被别的实例接管重跑）
```

**轮询节奏**：执行器每 20 秒拉一次，所以"点了跑评测到真正开始"最多等 20 秒。
这不是卡住。

### 9.4 数据库操作

```powershell
# MySQL（注意：必须用 cmd 传原始字节，否则 PowerShell 按 GBK 读 UTF-8 会写出乱码）
cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\Vxx.sql"

# Mongo
docker exec -it free-mongodb mongosh free_ai
```

**SQL 版本脚本**（`sql/`，按 V1..V24 顺序执行）：

| 版本 | 内容 |
| --- | --- |
| V1 | 建库（page / system） |
| V2–V12 | 模块关系、缺失字段、环境部署、组件图标、ACL、指标关联、按钮权限 |
| V13–V18 | 页面 ACL、按钮权限、文档 ACL、乱码修复、任务队列、任务进度 |
| V19 | 知识运维权限 |
| V20–V22 | OCR 原件、切块页码、标签页子类型 |
| V23 | **AI 评测权限**（`ai:eval:run` / `ai:eval:manage`） |
| V24 | **修复并补全表/字段注释**（幂等，修历史数据卷的二次编码乱码） |

⚠️ **V19 的坑**：字典序 `V19` 早于 `V1__init_*`（`9` < `_`），全新数据卷上 `sys_menu` 还不存在，
脚本必须先查 `information_schema` 再决定是否执行。

⚠️ **中文 label 不要写直字面量**：PS 5.1 用 `Get-Content -Raw | docker exec -i mysql`
会以 GBK 读 UTF-8 文件，写入双重编码乱码。一律写 `CONVERT(0xE4BB... USING utf8mb4)`，
且不要把 `0x...` 赋给变量再 `CONCAT` 进 PREPARE（那是 binary，拼出来是原始字节）。

### 9.5 常见故障定位

| 现象 | 先查什么 | 常见原因 |
| --- | --- | --- |
| 接口全 503 | 目标服务 `/health` | 服务没起 / Nacos 未注册 |
| 接口 1002 | token | 过期（15 分钟） |
| 接口 1003 | Redis `sys:perm:{userId}` | 缓存未命中，需重新登录一次 |
| 接口 1004 | `sys_role_menu` | 角色确实没有该权限码 |
| 生成一直无输出 | `ai_gen_metrics` 的 `outcome` | 上游超时 / 空响应 |
| 评测进度不动 | `ai_eval_run_tasks.currentCase` | runner 没在跑，或 token 过期导致上报失败 |
| 评测任务永远 running | `leaseUntil` | 上报失败 → 租约过期 → 但没 runner 接管 |
| 打包后服务起不来 | jar 大小 | repackage 失败，jar 被打回薄 jar |
| 日志乱码 | 写日志的方式 | PS `>>` 写 UTF-16LE，与 node 的 UTF-8 混写 |

### 9.6 日志

| 位置 | 内容 |
| --- | --- |
| `logs/*.log` | 各服务 stdout（fat jar 启动时，如 `fa.out.log` / `fe.out.log`） |
| `logs/*.err.log` | 各服务错误输出（异常栈、启动失败原因） |
| Mongo `ai_gen_metrics` | 比日志更结构化的"生成发生了什么" |
| Mongo `free_eval.ai_eval_run_tasks` | 评测进度与 stage（比日志更准） |
| MySQL `sys_log` | 审计（仅 free-system 写操作） |

> ⚠️ 已无 `logs/eval-runner.*.log` —— 那是已删除的 Node runner 时代的产物。
> 评测日志现在就在 free-eval 自己的 `logs/fe.*.log` 里。

---

## 10. 已知限制与窟窿（不是 bug，但要知道）

### 10.1 权限覆盖不全

`@RequirePerm` 只标了约 30 个接口，集中在页面/文档/任务/指标/评测。
**其余大量接口只靠「网关鉴权 + 登录态」保护**，任何登录用户都能调用。
这是有意为之的取舍（先跑通再收紧），但**上生产前必须评估**。

### 10.2 并发控制未落地

- free-page **无** Redisson、无 `tryLock`、无 `setIfAbsent`
- `MybatisPlusConfig` **未注册** `OptimisticLockerInnerInterceptor` → 页面保存的乐观锁是待办
- free-ai 的配额/单用户流锁是 Redis Lua（`SET NX PX` + compare-and-delete），只在 AI 范围内
- 渲染缓存 / 页面热缓存 / 网关限流 **均未实现**

详见 `并发安全与分布式锁设计文档.md`。核心结论：**绝大多数"并发问题"不该用分布式锁解**
（该用单命令原子化 / 唯一索引 / 乐观锁），真正需要分布式锁的只有 2 项且都在 free-page。

### 10.3 未实现的闭环环节

| 环节 | 现状 | 缺什么 |
| --- | --- | --- |
| 契约回滚 undo | 未实现 | 需要 free-knowledge 的契约历史表 |
| 用例飞轮 | 未实现 | 建议队列能生成"提变体"建议，但内容仍需人写 |
| 规则飞轮 | 未实现 | 能力规则需人工编写 |
| 效果回写自动判定 | 部分 | `effectDueAt` 7 天后对比，但只有 1 条建议样本 |
| `applyAvailable` | 恒 `false` | 没有跑 `full` 模式的机器（需 Chrome + 编辑器） |
| `stability` | 多为 `null` | 需 `repeat>=2` 才有波动数据 |

### 10.4 数据质量问题

| 项 | 状态 |
| --- | --- |
| `rq_metric_suggestion` 4,637 条待处理 | 自动识别产出远超人工消化，需批量归档策略 |
| `rq_job` 139 条历史 | 旧版任务表，新功能不应再写入 |
| `ai_gen_variants` 有 2 条 `retired` | 一条是垃圾数据（33 个 `?`），一条实测指标变差 |
| 用例种子曾含明文账号 | 已删除，但**已进 git 历史** → 建议轮换该账号密码 |
| **素材侧不足（2026-11-27 新增）** | 见下方 |

**素材侧不足的具体表现**（这是当前"页面不可用"的头号原因，不是模型问题）：

```text
pg_data_source   2 个，且 contract 都为空   → 模型不知道能绑什么、字段叫什么
pg_variable      0 个                      → 模型没有任何变量可引用
rq_page_index    1 行                      → 参考页面只有 1 个样本
rq_gen_exemplar  164 条，去重仅 48 种场景    → 且全集中在"营收/持仓/交易单元"一域
```

实测：11 条评测用例里不可用的 5 条，**4 条是 `hasDataSource` 硬失败**
（`0/1`、`0/4`、`0/2`、`0/2` 个数据组件有来源）。

⚠️ 但**要分清缺哪一种来源** —— `hasDataSource` 认四种：

```text
全局：api.dataSourceCode（pg_data_source）
页面内：api.apiId（schema.apis 里定义的接口引用）
页面内：api.dictType（字典）
静态：props.dataList
变量：{{ vars.x }} 插值
```

那 4 条的 `expect` 要求并不相同：只有 G03 要 `requiredDataSources`（全局），
G05/G07 要 `requiredApis`（**页面内 apis 的定义与引用**，由模型在 schema 里生成，
靠范例页面学习，补全局数据源对它没用）。

> 结论：**补素材要分清楚是缺全局数据源（补 `contract` 即可见效），
> 还是缺"页面内 apis 怎么写"（要靠发布更多不同业务域的页面作为范例）。**

### 10.5 前端接入现状（2026-11-27 更新）

**早期这一节写的是「前端只有 'mark test' 空转、未解析 currentCase/hint、未用 abRunning、未接可用率回归」。**
现状已变，其中采用率这条已经端到端打通：

| 功能 | 后端状态 | 前端状态 |
| --- | --- | --- |
| 采用率上报 | ✅ 接口 + 精确匹配 + 输入容忍 | ✅ **已接并跑通**（11-27 12:15 首条真实流量） |
| Agent 的 `runId` → `X-Trace-Id` 透传 | ✅ python 仓 `46f22f5` 已提交 | ✅ 用 `runId` 作 traceId 上报 |
| `messageId` 统一 | ✅ `meta`/`done`/`error` 三处同名 | ✅ 已改 `AiMeta` / `AiStreamError` |
| 变体 A/B 发起 | ✅ 已实现并实测 | 未见调用（后端 `executeAb` 逻辑完备，需前端接按钮） |
| `task.currentCase` / `hint` / `stage` | ✅ 已返回 | 待确认（`stage` 枚举已提供 `/runs/stages` 供映射） |
| 可用率回归 | ✅ `/eval/regression/latest` 可用 | 待确认 |
| `estimate` 的 `mode` 参数 | ✅ 已支持（ab 返回 `arms=2`） | 待前端改为传 `mode` 并删掉自算 ×2 |

**已确认的前端实现质量**（读前端源码核对，不是推测）：

```text
· 只在「保存页面成功」才报（只应用不保存什么都不报 —— 用户可能还在改）
· asIs / edited 用「应用那一刻」的快照做基线，不用 pageDirty 的保存基线
  （因为应用本身就会让它变脏）
· reportAdoptionOnSave() 在 markPageClean() 之前调用（否则基线被刷新后判不出有没有改过）
· 失败全静默：不 toast、不阻断保存、不重试
· 唯一「把 AI 结果应用到画布」的入口是 AgentPanel，无遗漏旁路
  （AiAssistantDialog 只是它的懒加载壳；AiInlineAssistant 只被 AI 诊断用，不写画布）
```

**仍未闭环的三个数据侧问题**（不是代码问题）：

```text
① A/B 执行器 0 次使用（mode=ab 任务数=0）—— 5 个变体全人工裁决
② 建议队列 1 条 pending，effectValue 从未回写
③ fingerprint 7 天变 21 次 → 趋势不可比，"变好了"这个结论暂时无法证明
```

---

## 11. 附录

### 11.1 关键配置项

**free-ai（`docs/nacos/free-ai.yml`）**

| 配置 | 说明 |
| --- | --- |
| `ai.enabled` | 总开关，`false` 时 `/api/ai/config` 返回不可用 |
| `ai.api-key` / `api-base` / `model` | 上游 OpenAI 兼容接口 |
| `ai.validation.max-rounds` | 结构修复最大轮数 |
| `ai.validation.repair-budget-ratio` | 修复时间预算占总超时的比例 |
| `ai.stream.timeout` | SSE 总超时（`mvc.async.request-timeout` 默认 300000） |
| `ai.variants.enabled` | 变体注入总开关 |
| `ai.variants.max-adopted` | 最多注入几条已采纳变体 |
| `ai.variants.adopt-threshold` | A/B 自动采纳阈值（默认 1） |
| `ai.quota.*` | 每日请求数 / token 上限 |

**free-knowledge（`docs/nacos/free-knowledge.yml`）**

| 配置 | 说明 |
| --- | --- |
| `knowledge.embedding.enabled` / `model` / `dim` | 嵌入（Ollama bge-m3，1024 维） |
| `knowledge.embedding.base-url` / `read-timeout` | 嵌入服务地址与超时 |
| `qdrant.enabled` / `url` / `api-key` | 向量库 |
| `knowledge.ocr.enabled` / `base-url` / `api-key` | OCR |
| `knowledge.yuque.enabled` / `cookie` / `host-allowlist` | 语雀同步 |
| `knowledge.confluence.enabled` / `base-url` / `token` | Confluence 同步 |
| `knowledge.upload.max-file-size` | 单文件上限（默认 50MB） |

### 11.2 脚本清单

| 脚本 | 用途 | 谁用 |
| --- | --- | --- |
| `scripts/run-dev.ps1` | 一键起 Java 服务 | 开发 |
| `scripts/run-free-ai.ps1` | free-ai fat jar 启动（`-Background` 后台） | 开发/部署 |
| `scripts/run-knowledge-dev.ps1` | knowledge + OCR/语雀/Confluence 环境变量 | 开发 |
| `scripts/verify-adoption.ps1` | **采用率上报端到端验证（11 项断言）** | 开发/联调 |
| `scripts/verify-trace-id.ps1` | **X-Trace-Id 全链路验证（3 项断言）** | 开发/联调 |
| `scripts/ingest-exemplars.py` | 范例池入库 | 维护 |
| `scripts/mine-component-observations.py` | 组件观测挖掘（三步固定 sync→ingest→reconcile） | 维护 |
| `scripts/check-reference-selection.py` | 参考页面选样验证（依赖 MySQL ngram 索引，无单测替代） | 维护 |

> ⚠️ **已删除的脚本（2026-11-26，勿再找）**：
> `scripts/run-eval-runner.ps1`、`scripts/eval/*.mjs`（`run-p2-generation-eval.mjs` /
> `import-cases.mjs` / `ab-variant.mjs` / `apply-smoke.mjs` / `drift-lib.mjs`）全部移除。
> 能力已迁入 free-eval 服务：执行器内建、用例导入走 `/cases/import`、
> A/B 走 `mode=ab`、浏览器烟测内建在 `EvalRenderService`。
> **不要再按 Node 脚本那套方式加功能。**
| `scripts/check-java-style.mjs` | Java 风格 lint（行尾空格、`) {` 同行） | 通用 |

### 11.3 测试

```powershell
# 全量（推荐；不要用 clean，free-ai 运行时会因 jar 占用失败）
mvn -o test

# 单模块
mvn -o -pl free-ai test
mvn -o -pl free-ai -am test        # 连 free-common 一起

# Python
cd free-code-python
.venv\Scripts\python.exe -m pytest services/agent/tests services/ocr/tests -q
```

当前：**Java 677 个 + Python 108 个 = 785 个测试全通过**（2026-11-27 实测）。

Java 明细（`mvn -o test` 逐模块）：

```text
free-common      5
free-gateway     0（无测试类，纯路由配置）
free-system     19
free-page       12
free-knowledge 339
free-ai        213
free-eval       89
            ─────
             677
```

> 改过 `free-common` 后，只跑 `-pl free-ai test` 会因本地仓库 jar 过期报「找不到符号」。
> 先 `-pl free-common -DskipTests install`，或直接加 `-am`。
>
> ⚠️ **Windows 上 `mvn test` 通过 ≠ 代码正确**：残留的 `target/*.class` 会掩盖已删类的引用断裂。
> 删过类的改动必须**停服务后跑一次 `clean test`** 才算验证 ——
> 实测踩过：三处断裂在 `mvn test` 全绿的情况下存在，`clean test` 才暴露。

### 11.4 关键文件索引

| 关注点 | 文件 |
| --- | --- |
| 生成主流程 | `free-ai/.../service/impl/AiChatServiceImpl.java`（1,230 行） |
| 语义注入 | `free-ai/.../semantic/SemanticContextEnricher.java` |
| 组件目录注入 | `free-ai/.../semantic/ComponentCatalogEnricher.java` |
| Schema 校验 | `free-ai/.../validation/PageSchemaValidator.java` |
| 修复策略 | `free-ai/.../validation/RepairPolicy.java` |
| 能力断言引擎 | `free-ai/.../support/CapabilityRuleEngine.java`（12 个动词） |
| Schema 事实提取 | `free-ai/.../support/SchemaFacts.java` |
| 度量与归因 | `free-ai/.../support/GenMetricAttribution.java`、`EvalCheckAttribution.java` |
| 评测任务 | `free-ai/.../service/impl/EvalRunTaskServiceImpl.java` |
| 变体自治 | `free-ai/.../service/impl/GenVariantServiceImpl.java` |
| 评测执行器 | `scripts/eval/run-p2-generation-eval.mjs` |
| 任务队列（知识） | `free-knowledge/.../task/TaskWorker.java`、`service/impl/TaskServiceImpl.java` |
| 文档入库 | `free-knowledge/.../service/impl/DocumentServiceImpl.java` |
| 页面发布 | `free-page/.../service/impl/PageServiceImpl.java` |
| 权限切面 | `free-common/.../security/RequirePermAspect.java` |
| 网关路由 | `free-gateway/.../config/RouteConfig.java` |

### 11.5 术语表

| 术语 | 含义 |
| --- | --- |
| **Schema** | 页面结构定义（config/elements/apis/dicts/variables），存 Mongo |
| **元素（element）** | Schema 里的一个组件实例，有 `type` 与 `props` |
| **`elementsMap`** | `id → 组件` 的映射，与 `elements` 树保持一致 |
| **契约（contract）** | 组件的 props/events/slots 声明，或数据源的请求/响应格式 |
| **能力标签** | 用例期望页面具备的能力（如 `trend_chart`），由 L3 规则断言 |
| **判据（policy）** | 哪些检查算"可用"/"结构合法"，版本化存库（L2） |
| **归因（attribution）** | 把失败分到 6 个互斥桶，定位根因 |
| **漂移（drift）** | 本次 Schema 与基线的结构差异 |
| **采用率（adoption）** | 用户保存/编辑生成结果的比例，唯一能验证"质量行不行"的指标 |
| **基线（baseline）** | 用于漂移比对的结构快照，按用例合并 |
| **变体（variant）** | 一段会注入 prompt 的额外要求，需 A/B 验证后才生效 |
| **runner** | 独立 Node 进程，拉取并执行评测任务 |
| **租约（lease）** | runner 对任务的有时限占用，过期可被接管 |

---

**文档维护**：改数据表结构、接口签名、核心链路时同一次提交内回写本文。
所有数字（表数、接口数、代码行数、测试数）都可在文中方法重新实测校验。



