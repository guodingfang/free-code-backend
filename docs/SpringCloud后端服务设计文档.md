# Spring Cloud 后端服务设计文档

> 2026-09-08 · 低代码页面搭建平台 · 服务端架构设计
> 对应前端仓库 `free-code`（Vue3 + TS），本文档定义其正式后端服务（替代现有 Nitro mock server）。

---

## 1. 项目概述

### 1.1 背景

前端 `free-code` 是一个低代码页面搭建平台（Vue3 + Vite，pnpm + turborepo monorepo），包含：

- `apps/editor` — 可视化拖拽编辑器（核心应用，设计时）
- `apps/admin` — PC 管理端（用户·角色 RBAC / 页面管理 / 模板 / 看板 / 日志 / 设置）
- `apps/renderer` — 渲染器 demo（运行时）
- `apps/mock-server` — 当前数据来源：Nitro mock server（端口 4000，提供全部 `/api/*`）

平台的前端页面由「编辑器产出 JSON 结构（PageSchema：elements 树 + elementsMap + 配置）」，渲染器运行时消费该结构渲染真实 Web 页面。**管理端 + 编辑器的资源管理（页面/模板/模块/组件/用户/权限）需要正式后端。**

现状 `apps/mock-server` 为单进程 JSON 文件持久化 + 伪 JWT（base64 编码无签名），仅用于开发联调。本文档定义**基于 Java + Spring Cloud 的生产级后端**。

### 1.2 系统边界

```text
┌────────────────────────────────────────────────────────────────┐
│                         前端应用（Vue3）                          │
│   apps/editor（编辑器）   apps/admin（管理端）   apps/renderer    │
│                  apps/component-playground（演练场）              │
└───────────────────────────────┬────────────────────────────────┘
                                │ HTTP /api/*
                                ▼
                        ┌───────────────┐
                        │  API Gateway   │  ← 路由 + 统一鉴权 + 限流
                        └───────┬───────┘
             ┌──────────────────┼──────────────────┐
             ▼                  ▼                  ▼
      ┌──────────────┐  ┌──────────────┐  ┌──────────────┐
      │  page-service │  │ system-service│  │    (预留)     │
      │ 页面/模板/模块 │  │ 用户/角色/权限 │  │ 组件/渲染服务   │
      │ 数据源/组件    │  │ 菜单/日志/设置 │  │              │
      └──────┬───────┘  └──────┬───────┘  └──────────────┘
             │                 │
      ┌──────┴───────┐  ┌──────┴───────┐
      │   MongoDB    │  │    MySQL     │
      │ PageSchema   │  │ 结构化数据     │
      │ 组件大JSON   │  │  (主库)       │
      └──────────────┘  └──────────────┘
             ┌─────────── Redis（缓存/Token）──────────┐
             │  Nacos（注册中心 + 配置中心）              │
             └──────────────────────────────────────┘
```

### 1.3 设计目标

| 目标          | 说明                                                          |
| ----------- | ----------------------------------------------------------- |
| **接口对齐**    | 全部 `/api/*` 路径、方法、请求/响应体与现有 mock 一致，前端仅需切换 baseURL 即可联调     |
| **统一响应**    | `ApiResponse<T> = { code, data, message }`；code=0 成功，非 0 失败 |
| **前后端契约稳定** | 字段命名与 `packages/types` 保持一致                                 |
| **可拆分演进**   | 轻量拆分起步，后续可按领域继续拆独立服务                                        |
| **生产可用**    | 认证（JWT+RBAC+@RequirePerm）、审计日志（@AuditLog）、统一软删除、版本快照、幂等播种                             |

---

## 2. 微服务架构设计

### 2.1 服务拆分（轻量版）

四个业务服务 + 基础设施，DB 独立且**不共享表**。常规业务互不调用；唯一例外是 free-page 的编辑器 bootstrap 聚合读接口，通过 Nacos + Spring Cloud LoadBalancer 只读调用 free-system `GET /api/system` 获取系统设置（超时降级为 `null`，不阻塞首屏）。其它跨服务读仍走 OpenFeign 或网关聚合。free-ai 不调用 free-page：编辑器每次请求把当前（含未保存修改的）PageSchema 一起上传，AI 只返回候选 schema，保存仍走 free-page。

| 服务 | 模块名 | 职责 | 数据库 |
| --- | --- | --- | --- |
| `free-gateway` | 基础设施 | 统一入口、路由转发、JWT 鉴权过滤、限流、CORS | Redis |
| `free-system` | 业务 | 认证登录、跨应用登录票据、用户、角色、菜单权限、审计日志、系统设置、看板统计 | MySQL + Redis |
| `free-page` | 业务 | 页面 CRUD/发布/回滚/复制、模板、模块、数据源、字典、样式集、组件资产、组件配置、变量 | MySQL + MongoDB |
| `free-ai` | 业务 | 编辑器 AI：页面生成/修改 + 10 个结构化场景、SSE 流式输出、会话历史、日配额/并发控制 | MongoDB + Redis |
| `free-common` | 公共库 | 统一响应/异常/实体基类/常量/工具，各服务依赖 | — |
| `free-api`（可选） | 接口聚合 | OpenFeign 客户端接口定义（跨服务调用时使用） | — |

> **拆分边界决策**：用户/角色/权限/日志/设置 与页面业务相对独立，且是**各应用共用**的基础域 → `free-system`；页面及其配置类资源（模板/模块/数据源/字典/组件/样式集）紧密耦合「页面 Schema 存储」→ `free-page`。未来若 renderer 需要独立扩缩容，可再从 `free-page` 拆出渲染/发布服务。AI 调用是长连接、有独立密钥与成本配额，和页面事务无关 → 独立 `free-ai`，避免上游模型慢/超时拖垮页面服务。

### 2.2 技术选型

| 类别      | 技术                             | 版本建议           | 说明                                                                                                                                       |
| ------- | ------------------------------ | -------------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| 语言/框架   | Java                           | 17（LTS）        | 与 Spring Boot 3 配套                                                                                                                       |
| 基础框架    | Spring Boot                    | 3.2.x          |                                                                                                                                          |
| 微服务     | Spring Cloud                   | 2023.0.x       |                                                                                                                                          |
| 注册/配置中心 | Nacos                          | 2.3.x          | 注册中心 + 配置中心共用                                                                                                                            |
| 网关      | Spring Cloud Gateway           | 随 Spring Cloud | WebFlux 响应式，非阻塞                                                                                                                          |
| 负载均衡    | Spring Cloud LoadBalancer      | 随 Spring Cloud | 替代 Ribbon                                                                                                                                |
| 声明式调用   | OpenFeign                      | 随 Spring Cloud | 预留；当前 free-page bootstrap 使用 Spring Cloud LoadBalancer + RestTemplate 调用 free-system                                  |
| ORM     | MyBatis-Plus                   | 3.5.5+         | 分页插件、逻辑删除、字段自动填充                                                                                                                         |
| 文档数据库   | Spring Data MongoDB            | 随 Boot         | 存储 PageSchema / 组件 content                                                                                                               |
| 缓存      | Spring Data Redis              | 随 Boot         | Token 黑名单 / 权限缓存 / 字典缓存 / 页面热缓存                                                                                                          |
| 安全      | Spring Security Crypto（BCrypt） | 随 Boot         | 网关验签 JWT + 黑名单过滤；下游服务从网关注入的请求头 `X-User-Id` / `X-Username` / `X-Token-Jti` 构建 UserContext，通过 `@RequirePerm` 注解做细粒度权限校验 |
| AI 上游调用 | WebClient（reactor-netty）        | 随 Boot         | free-ai 调用标准对话接口网关；服务本身仍是 Servlet MVC，用 `SseEmitter` 输出 SSE，不引入 Spring AI / 官方 SDK |
| JWT 库   | java-jwt (auth0)               | 4.4.x          | HS256 签发/验证                                                                                                                                  |
| 参数校验    | spring-boot-starter-validation | 随 Boot         |                                                                                                                                          |
| 接口文档    | Knife4j（springdoc）             | 4.4.x          | OpenAPI3 聚合各服务文档                                                                                                                         |
| 分库工具    | dynamic-datasource（可选）         | —              | 读多写少时扩展读写分离                                                                                                                              |
| 构建      | Maven                          | 3.9+           | 多模块父子工程                                                                                                                                  |
| 部署      | Docker Compose（开发 + 生产暂用）      | —              | 暂不引入 K8s，生产亦以 Compose 编排，后续按需演进到 K8s                                                                                                     |

**版本配套（Boot 3.2 ↔ Spring Cloud 2023.0.x）需保持一致**，建议统一用 BOM 管理。

### 2.3 架构约定

- **统一响应体**：每个接口返回 `ApiResponse<T>`（`free-common` 提供 `R.ok(data)` / `R.fail(code, msg)`）。前端 `HttpClient` 已按 `{ code, data, message }` 解析。
- **统一异常**：`BusinessException`（业务码 + 文案），全局 `@RestControllerAdvice` 捕获转 `R.fail`。HTTP 状态码统一 200，业务成败看 `code`（与 mock 一致）。
- **请求链路**：`Gateway AuthGlobalFilter（校验 JWT + 黑名单，注入 X-User-Id/X-Username/X-Token-Jti）→ 业务服务 UserContextInterceptor（构建 UserContext ThreadLocal）→ Controller → @RequirePerm 权限校验 → Service → Mapper/Repository`。
- **服务间不共享表**；跨服务主键统一雪花 ID（MyBatis-Plus `ASSIGN_ID`）。
- **审计**：写操作在 Service 层通过 AOP 注解 `@AuditLog(action, actionLabel, targetType, targetId)` 统一落 `sys_log` 表（对齐 mock `writeLog` 行为）。
- **多环境**：配置走 Nacos（通过 `NACOS_NAMESPACE` 环境变量切换命名空间区分 dev/stg/prd），日志通过 `logback-spring.xml` 的 `<springProfile>` 区分格式；前端模块 env（dev/stg/prd）概念对应后端 profile。

---

## 3. 数据库设计

### 3.1 存储策略总览

| 数据类别                                                    | 存储                           | 原因                       |
| ------------------------------------------------------- | ---------------------------- | ------------------------ |
| 用户/角色/菜单/页面元数据/模板元数据/模块/数据源/组件元数据/字典/样式集/日志/设置          | MySQL                        | 关系、事务、分页查询、外键约束          |
| PageSchema（elements + elementsMap + apis/events/config） | MongoDB `page_schemas`       | 大型嵌套 JSON，结构可演进，避免宽表/反范式 |
| 组件 schema（system/business 描述符）                               | MongoDB `component_schemas` | attrs/config/events/slots 整份存储 |
| 组件 content（composite 组合结构）                                  | MongoDB `component_contents` | 同 PageSchema，大 JSON 文档   |
| 页面 Schema 热读（渲染器）                                       | Redis                        | 缓存发布版 schema，降低 DB 压力    |
| AI 会话 / 消息（free-ai）                                    | MongoDB `free_ai` 库          | 会话历史、模型输出、用量；独立库，不与页面库混用 |
| AI 日配额 / 单用户流锁                                        | Redis                        | 跨实例计数与互斥，TTL 自动清理       |
| JWT 状态 / 权限码 / 字典项 / 一次性登录票据 / 刷新令牌与会话代际                                | Redis                        | 短生命周期 / 高频读取             |

### 3.2 MySQL 表设计（主库）

约定：`id` 为 BIGINT 雪花（前端仍用字符串透传）；`created_at/updated_at` DATETIME；**逻辑删除统一使用 `deleted` TINYINT（0/1）**，系统域与页面域均通过 MyBatis-Plus `@TableLogic` 全局配置生效。

#### 3.2.1 用户域（free-system 库）

**sys_user（用户）** — 对齐 `UserItem`

| 列 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| id | BIGINT | PK | 雪花 |
| username | VARCHAR(50) | UK, NOT NULL | 登录名 |
| password | VARCHAR(100) | NOT NULL | BCrypt 哈希 |
| nickname | VARCHAR(50) | NOT NULL | 昵称 |
| status | TINYINT | DEFAULT 1 | 1 启用 / 0 停用 |
| deleted | TINYINT | DEFAULT 0 | 逻辑删除 |
| created_at / updated_at | DATETIME | NOT NULL | |

**sys_role（角色）** — 对齐 `RoleItem`

| 列 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| id | BIGINT | PK | 雪花 |
| code | VARCHAR(50) | UK, NOT NULL | 角色编码（如 admin / user） |
| name | VARCHAR(50) | NOT NULL | 角色名 |
| description | VARCHAR(255) | | 描述 |
| is_builtin | TINYINT | DEFAULT 0 | 内置角色不可删 |
| created_at / updated_at | DATETIME | NOT NULL | |

**sys_user_role（用户-角色关联）**

| 列 | 类型 | 说明 |
| --- | --- | --- |
| user_id | BIGINT | 联合 UK(user_id, role_id) |
| role_id | BIGINT | |

**sys_menu（菜单/权限点）** — 对齐 `MenuItem` + 权限码来源

| 列 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| id | BIGINT | PK | |
| parent_id | BIGINT | DEFAULT 0 | 父菜单，0=根 |
| code | VARCHAR(50) | UK, NOT NULL | 权限码（如 `pages`、`users`），admin 特殊码 `*` |
| label | VARCHAR(50) | NOT NULL | 菜单名 |
| icon | VARCHAR(100) | | 图标 |
| path | VARCHAR(200) | | 前端路由 |
| sort | INT | DEFAULT 0 | 排序 |
| visible | TINYINT | DEFAULT 1 | 是否可见 |
| type | VARCHAR(20) | DEFAULT 'menu' | `catalog` 目录 / `menu` 菜单 / `button` 按钮（权限点）；V11 起由 TINYINT 迁移，接口兼容旧值 1=menu、2=button |
| created_at / updated_at | DATETIME | | |

**sys_role_menu（角色-菜单关联）** — 对齐 `RoleItem.menuCodes`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| role_id | BIGINT | 联合 UK(role_id, menu_id) |
| menu_id | BIGINT | |

> mock 中角色存 `menuCodes: string[]`，实际即角色拥有的菜单 code。admin 角色返回特殊 `*` 表示全量权限（后端判断 code=`*` 直接放行）。**存储模型用关联表，API 契约仍返回 code 数组以对齐前端。**

**sys_log（审计日志）** — 对齐 `LogItem`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| operator | VARCHAR(50) | 操作人 |
| action | VARCHAR(50) | 动作码（如 CREATE_USER） |
| action_label | VARCHAR(100) | 动作中文 |
| target_type | VARCHAR(50) | 目标类型（user/page/…） |
| target_id | VARCHAR(64) | 目标 id |
| detail | VARCHAR(500) | 详情 |
| ip | VARCHAR(50) | 来源 IP |
| created_at | DATETIME | |

**sys_settings（系统设置，单行表）** — 对齐 `SystemSettings`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | TINYINT | PK，恒为 1 |
| site_name | VARCHAR(100) | |
| logo | VARCHAR(500) | |
| footer | VARCHAR(500) | |
| enable_register | TINYINT | |
| enable_review | TINYINT | |
| theme | VARCHAR(20) | |
| language | VARCHAR(20) | |
| icp | VARCHAR(100) | |
| updated_at | DATETIME | |

**stat_visit（访问统计）** — 支撑 dashboard 统计

| 列 | 类型 | 说明 |
| --- | --- | --- |
| date | DATE | UK，按天 |
| visits | INT | 访问量 |
| updated_at | DATETIME | |

#### 3.2.2 页面域（free-page 库）

**pg_page（页面元数据）** — 对齐 `PageMeta`。大 Schema 不在本表。

| 列 | 类型 | 约束 | 说明 |
| --- | --- | --- | --- |
| id | BIGINT | PK | |
| name | VARCHAR(100) | NOT NULL | 页面名 |
| description | VARCHAR(255) | | |
| status | VARCHAR(20) | DEFAULT 'draft' | draft / published / offline |
| version | VARCHAR(20) | DEFAULT '1.0.0' | 语义化版本号（1.0.x）；历史整数已按 1.0.N 迁移，发布默认补丁位 +1 |
| author | VARCHAR(50) | | 作者 |
| preview_img | VARCHAR(500) | | 预览图 |
| module_id | BIGINT | | 所属模块（可空） |
| path | VARCHAR(255) | | 访问路径原文（保留大小写），空 = 只能用 `/<pageId>` |
| path_norm | VARCHAR(255) | | 规范化路径（小写 / 去首尾斜杠 / 合并连续斜杠），唯一索引与匹配都走它 |
| path_key | VARCHAR(300) | UK（`uk_page_module_path`） | 生成列：`deleted=0 且有 path_norm` → `CONCAT(COALESCE(module_id,0),':',path_norm)`，否则 NULL |
| deleted | TINYINT | DEFAULT 0 | 逻辑删除（0正常 1已删） |
| created_at / updated_at | DATETIME | NOT NULL | |

**pg_page_version（页面版本快照）** — 对齐 `PageVersionRecord`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| page_id | BIGINT | UK(page_id, version) |
| version | VARCHAR(20) | 语义化版本号（1.0.x） |
| operator | VARCHAR(50) | 发布人 |
| remark | VARCHAR(255) | |
| schema_ref | VARCHAR(100) | MongoDB schema 快照 _id（或直接冗余 schema 字段，见下） |
| created_at | DATETIME | |

> **版本快照两种方案**：
> ① 引用式（推荐）：快照存 MongoDB `page_schema_versions`，pg_page_version 存 ref；页面 Schema 也在 Mongo，备份成本低、利于按版本恢复。
> ② 冗余式：version 字段直接存整段 schema JSON（MySQL JSON 列）。实现简单但页多版本多时表膨胀。
> 方案①下 `page_versions` 的 schema 用 Mongo collection `page_schema_versions { _id, pageId, version, schema, createdAt }`。

**pg_page_env（页面环境部署指针）** — 对齐 `PgPageEnv`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| page_id | BIGINT | UK(page_id, env) |
| env | VARCHAR(16) | `test` / `pre` / `prod` |
| version | VARCHAR(20) | 指向 `pg_page_version.version`（语义化 1.0.x），**不新建版本** |
| schema_ref | VARCHAR(100) | 冗余对应快照 `_id`，省一次解析 |
| operator | VARCHAR(50) | 部署人 |
| deployed_at | DATETIME | 最近一次部署时间 |
| created_at / updated_at | DATETIME | |

> **为什么用指针表**：同一份快照可以被 test / pre / prod 同时指向，也可以在环境间前后移动而不再产生版本记录。
> `dev` 不写入指针表：它始终读取 Mongo 工作副本，用于未发布预览。
> 发布（`publish`）仍生成新版本并顺带把目标环境指过去；部署（`deploy`）只改指针。
> `pg_page.status` / `pg_page.version` 仍保留为「最近一次发布」的汇总视图；生产环境在新表无记录时
> 回落到旧语义（`status=published` 且读 `pg_page.version` 的快照），保证未跑 `V4__add_page_env.sql` 的库照常可读。


**pg_template（模板）** — 对齐 `TemplateItem`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| name | VARCHAR(100) | NOT NULL |
| description | VARCHAR(255) | |
| preview_img | VARCHAR(500) | |
| author | VARCHAR(50) | |
| schema_ref | VARCHAR(100) | Mongo schema _id |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

**pg_module（模块）** — 对齐 `ModuleItem`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| code | VARCHAR(50) | UK |
| slug | VARCHAR(120) | UK（`uk_module_slug`）；URL 段（kebab），不传按 code 自动生成，如 `newEnergyShaanxi` → `new-energy-shaanxi` |
| name | VARCHAR(100) | NOT NULL |
| description | VARCHAR(255) | |
| status | TINYINT | 1 启用 / 0 停用 |
| leader | VARCHAR(50) | 负责人 |
| icon | VARCHAR(100) | |
| envs | JSON | 每环境配置（如 `{ "dev": {...interceptors...} }`）|
| style_set_ids | JSON | 关联样式集 id 数组 |
| default_dict_scopes | JSON | 默认字典作用域 |
| interceptors | JSON | 模块级拦截器配置（数组，结构同数据源 L3 拦截器）|
| extensions | JSON | 已启用的可选扩展能力 id 数组（如 `["date-switch"]`）；NULL / 缺省按 `[]` 读取；不校验能力是否已安装 |
| extension_configs | JSON | 模块级扩展能力默认配置（按能力 id 索引的 JSON 对象，如 `{"date-switch":{"segments":[...]}}`）；NULL / 缺省按 `{}` 读取；内部结构原样存取 |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

> `envs / styleSetIds / defaultDictScopes / interceptors` 是复杂结构，用 MySQL JSON 列（MySQL 5.7.8+ / 8.x）存整段，读取时序列化对象返回，保持 API 契约与 mock 完全一致。若后续要按 envs 内字段检索再考虑子表。

**pg_data_source（数据源/接口定义）** — 对齐 `DataSource`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| code | VARCHAR(50) | |
| name | VARCHAR(100) | NOT NULL |
| status | TINYINT | 1 启用 / 0 停用 |
| source_type | VARCHAR(20) | api / static / expression |
| url | VARCHAR(500) | 仅 sourceType=api |
| method | VARCHAR(10) | GET/POST… |
| headers | JSON | |
| params | JSON | |
| body | JSON | |
| result | JSON | 响应解析配置（code/data/msg 路径） |
| mock_data | JSON | 兜底 mock |
| interceptors | JSON | 本数据源 L3 拦截器（before/after 规则数组） |
| config_field / … | JSON | 扩展配置 |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

**pg_variable（模块变量）** — 对齐 `ModuleVariable`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| code | VARCHAR(50) | |
| name | VARCHAR(100) | NOT NULL |
| value_type | VARCHAR(20) | string/number/boolean/object/array |
| value | JSON | 变量默认值 |
| description | VARCHAR(255) | |
| status | TINYINT | |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

**pg_component（统一组件表：注册表 + 组件资产）**

> V6 起 `pg_component_config` 已并入本表。所有组件（系统基础 / 组合自定义 / 业务）都在这里，
> 用 `type` 区分类别；`code` 对应 PageSchema 的 `element.type`。

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| code | VARCHAR(100) | 组件类型编码，未删除记录唯一（函数唯一索引 `IF(deleted=0, code, NULL)`） |
| type | VARCHAR(20) | 组件类别：system / composite / business |
| name | VARCHAR(100) | NOT NULL，展示名 |
| group_name | VARCHAR(50) | 编辑器组件面板分组（Layouts/FormItems/…） |
| icon | VARCHAR(255) | 组件图标：图标名或 URL（V7 新增，可空） |
| description | VARCHAR(255) | |
| status | TINYINT | 0 停用 / 1 启用 / 2 下线 / 3 废弃 |
| sort | INT | 面板排序 |
| version | VARCHAR(20) | 版本号 |
| child_types | JSON | 可含子组件类型列表 |
| schema_ref | VARCHAR(100) | MongoDB `component_schemas._id`：system / business 的组件描述符 |
| content_ref | VARCHAR(100) | MongoDB `component_contents._id`：composite 的组合结构 |
| author / author_id | VARCHAR(50) / BIGINT | 创建者名称快照 + 稳定 ID |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

内容分工（二选一，由 `type` 决定）：

- `system` / `business`：整份前端组件描述符（`*Schema.ts` 的 `{attrs, config, events, slots}`）存 Mongo `component_schemas`，`schema_ref` 引用；不存组合结构。
- `composite`：只存由基础组件搭出的结构（同 PageSchema 的子树快照），存 Mongo `component_contents`，`content_ref` 引用；没有 `attrs` 描述符。

> 旧 `/api/component-configs/*` 已移除：组件管理统一走 `/api/components/*`（详情返回整份 `schema`）；
> 编辑器组件面板改由 `GET /api/pages/bootstrap` 的 `componentConfigs` 提供（投影字段：`type`=code、
> `source`=system/custom、`disabled`=status≠1、`defaultConfig`=Mongo `schema.config`，另返回 `category`）。

**pg_dict（字典）** — 对齐 `DictItem`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| dict_type | VARCHAR(50) | |
| dict_type_name | VARCHAR(100) | |
| items | JSON | `[{label, value}]` |
| remark | VARCHAR(255) | |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

**模块关联表（N:M，物理删除）** — `pg_module_variable` / `pg_module_data_source` / `pg_module_dict`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| module_id | BIGINT | 复合主键之一 |
| variable_id / data_source_id / dict_id | BIGINT | 复合主键之一，分别指向对应资源 |
| — | — | 复合主键 `(module_id, 资源_id)`；资源 id 单列普通索引 |

**pg_style_set（样式集）** — 对齐 `StyleSet`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| id | BIGINT | PK |
| code | VARCHAR(50) | UK |
| name | VARCHAR(100) | NOT NULL |
| description | VARCHAR(255) | |
| status | TINYINT | |
| tokens | JSON | 设计令牌 |
| deleted | TINYINT | DEFAULT 0（逻辑删除） |
| created_at / updated_at | DATETIME | |

### 3.3 MongoDB Collection（free-page 库文档数据）

**page_schemas** — 页面 Schema 主档

```js
{
  _id: ObjectId,
  pageId: String,        // 对应 pg_page.id
  pageName: String,
  moduleId: String,
  config: { ... },       // 页面级配置（含 interceptors / request 等）
  events: [ ... ],       // 页面事件
  apis: { ... },         // 页面接口定义（每 key 为一个 ApiDefinition）
  variables: [ ... ],    // 页面变量
  elements: [ ... ],     // 组件树
  elementsMap: { ... },  // 组件扁平 map
  dicts: { ... },        // 页面字典（结构由前端定义，后端原样存取）
  version: Number,       // 当前编辑版本
  updatedAt: Date
}
```

**page_schema_versions** — 发布版本快照

```js
{
  _id: ObjectId,
  pageId: String,
  version: Number,       // 与 pg_page.version 对应
  schema: { ... },       // 完整 PageSchema 快照（深拷贝）
  operator: String,
  remark: String,
  createdAt: Date
}
```

**templates**（或引用到 MySQL pg_template 的 schema_ref）— 模板 Schema：

```js
{
  _id: ObjectId,
  templateId: String,
  schema: { ... }        // 完整 PageSchema
}
```

**component_contents** — composite 组件的组合结构

```js
{
  _id: ObjectId,
  componentId: String,
  content: { ... }       // 由基础组件搭出的结构（同 PageSchema 子树）
}
```

**component_schemas** — system / business 组件的描述符

```js
{
  _id: ObjectId,
  componentId: String,   // UK
  schema: {              // 整份前端 *Schema.ts 默认导出
    attrs: [ ... ],      // 属性面板控件描述
    config: { props, style },  // 默认属性与样式
    events: [ { value, name } ],
    slots: [ { name, virtual, props } ]
  },
  createdAt, updatedAt
}
```

**free-ai（独立库 `free_ai`）**

`ai_conversations` — 会话：

```js
{
  _id: String,           // ObjectId hex 字符串
  userId: String,
  title: String,         // 首条消息前 30 字，可改名
  scene: String,         // page_generate / page_modify
  pageId: String,
  lastMessagePreview: String,
  messageCount: Number,
  promptTokens: Number, completionTokens: Number, totalTokens: Number,
  deleted: Number,       // 0/1，软删；消息保留
  deletedAt: Date,
  createdAt: Date, updatedAt: Date, lastMessageAt: Date
}
```

`ai_messages` — 消息：

```js
{
  _id: String,
  conversationId: String, userId: String,
  role: String,          // user / assistant
  scene: String,
  content: String,       // user 原文；assistant 模型输出（页面场景是 JSON 文本）
  explanation: String,   // assistant 对修改的说明
  status: String,        // final / failed / cancelled
  model: String, upstreamModel: String, promptVersion: String, finishReason: String,
  promptTokens: Number, completionTokens: Number, totalTokens: Number,
  usageEstimated: Boolean,
  schemaHash: String, resultSchemaBytes: Number, resultType: String, // full / raw
  truncated: Boolean, reasoningChars: Number,
  errorCode: Number, errorMessage: String,
  createdAt: Date, completedAt: Date
}
```

> free-ai 不保存输入 PageSchema，只保存 pageId 与输出；输入 schema 的完整内容在请求里，避免重复存大 JSON。`reasoning_content` 不落库，只记字符数；需要回放时再单独加集合/开关。索引由 `AiMongoIndexInitializer` 显式创建：会话 `{userId,deleted,lastMessageAt}`、`{userId,pageId,lastMessageAt}`，消息 `{conversationId,createdAt}`。

> **存取边界约定**：pg_page（MySQL）存**元数据与状态**（name/status/version/author），便于按名称/状态分页查询、列表展示；**完整可编辑 schema 只进 Mongo**。编辑器「打开页面」= MySQL 取元数据 + Mongo 取 schema 组装返回；「保存」= 更新 Mongo schema + 更新 MySQL updatedAt。

### 3.4 Redis Key 设计

| Key | 类型 | Value | 过期 | 说明 |
| --- | --- | --- | --- | --- |
| `auth:token:blacklist:{jti}` | String | 1 | 随 token 剩余时间 | 登出/改密后拉黑 |
| `auth:refresh:{sha256(rt)}` | String(JSON) | `{"userId","username","jti","familyId","epoch","issuedAt","expireAt","status":"active\|rotated","successor"}` | 剩余**绝对**有效期（7d） | 刷新令牌（F-3）。值**只存 sha256**，不存明文；旋转 = `GETDEL` + `SET` 单脚本原子完成；`expireAt` **不随旋转重置** |
| `auth:refresh:family:revoked:{familyId}` | String | 1 | 7d | 复用检测命中 → 吊销该 family（**不踢该用户其它会话**，见 F-3 §3.4） |
| `auth:session:epoch:{userId}` | String(整数) | epoch | 长 | **仅**用于登出/改密的用户级广播：签发 refresh 时写入当前值，刷新时比对，不一致即拒 |
| `auth:ticket:{ticket}` | String(JSON) | `{"userId","target","jti"}` | 60s | 跨应用一次性登录票据；兑换即删——`GETDEL` 原子取删（Redis ≥ 6.2，低版本用 Lua 保证原子），单次性是正确性命门 |
| `sys:perm:{userId}` | String(JSON) | 逗号分隔权限码 | 2h | 用户权限缓存，`/api/auth/user` 时刷新 |
| `sys:dict:{dictType}` | String(JSON) | 字典项数组 | 1h | 字典缓存 |
| `page:schema:published:{pageId}` | String(JSON) | 发布版 Schema | 发布变更删 | 渲染器热读 |
| `page:meta:{pageId}` | String(JSON) | PageMeta | 10min | 可选 |
| `ai:quota:req:{userId}:{yyyyMMdd}` | String(整数) | 当日请求数 | 次日 +2h | 每次流开始 `INCR`，Lua 原子检查 |
| `ai:quota:tok:{userId}:{yyyyMMdd}` | String(整数) | 当日 token 数（含 reasoning） | 次日 +2h | 流结束时 `INCRBY`，优先用上游 usage |
| `ai:lock:stream:{userId}` | ZSet(token → 过期时间戳) | 并发生成位 | 120s（心跳续期，按 member 过期） | 单用户最多 3 条并发（`ai.limits.max-streams-per-user`）；`ZREM` 只删自己的 token |
| `sys:settings` | String(JSON) | SystemSettings | 修改删 | 单行设置缓存 |

---

### 3.5 表关系说明

本设计共 21 张表/集合，跨三个存储域，关系逻辑可归为四条主线。

**主线一 · 用户域 RBAC 三角（free-system 库内）**

- `sys_user` N:M `sys_role`（经 `sys_user_role`）；`sys_role` N:M `sys_menu`（经 `sys_role_menu`）。
- `sys_menu.parent_id` 自引用成树（0=根）；权限码取 `menu.code`，admin=`*` 全量放行。
- `sys_log.operator` / `sys_log.target_id` 仅字符串弱关联，删用户不清日志。
- `sys_settings`（单行 id=1）、`stat_visit`（按天 UK）独立无关联。

**主线二 · 页面域 module 聚合（free-page 库内）**

- `pg_module` 为模块级聚合根：`pg_page` 挂 `module_id`（多对一，可空=全局/未归属）；`pg_component` 不归属模块（组件是全局注册表）；`pg_data_source` / `pg_variable` / `pg_dict` 通过 `pg_module_data_source` / `pg_module_variable` / `pg_module_dict` 与模块多对多（关联表物理删除）；`pg_module.style_set_ids`（JSON 数组）内嵌引用 `pg_style_set`。
- `pg_page_version.page_id` 1:N 关联 `pg_page`。
- `pg_template` / `pg_component` / `pg_style_set` 为独立主数据，被页面 schema 经 type/code 字符串引用（非外键）。

**主线三 · 页面 schema 分存与版本（MySQL ↔ MongoDB）**

- `pg_page`(MySQL 元数据) ↔ `page_schemas`(Mongo 工作副本) 经 `pageId` 1:1。
- `pg_page` ↔ `page_schema_versions`(Mongo 快照) 经 `pageId` 1:N；`pg_page_version`(MySQL) 经 `schema_ref` / `(page_id,version)` 与快照对齐。
- `pg_template` ↔ `templates`、`pg_component` ↔ `component_schemas`（system/business）/ `component_contents`（composite）分别经 `schema_ref` / `content_ref` 1:1。
- 操作语义：编辑保存=覆写 `page_schemas` + 更新 `pg_page.updatedAt`（不记版本）；发布=`pg_page.version+1` + 深拷贝进 `page_schema_versions` + 写 `pg_page_version` + 清 Redis；回滚=从快照取回写 `page_schemas`；存模板=`pg_page→pg_template`（反向可由模板建页）。

**主线四 · 跨库弱关联（system → page，无外键）**

- `pg_page.author` = `sys_user.username`；`sys_log.operator` = `sys_user.username`。仅逻辑对应，不做级联。

**逻辑删除落地**

所有经 API `/delete` 的实体均落软删除标记：`deleted` TINYINT（0=正常，1=已删），系统域与页面域统一。MyBatis-Plus 全局配置 `logic-delete-field: deleted` 自动生效。`sys_user_role` / `sys_role_menu`（关联表）、`sys_log` / `sys_settings` / `stat_visit`（无独立删除接口，随主实体级联）不单列标记列。

```mermaid
erDiagram
    SYS_USER ||--o{ SYS_USER_ROLE : "拥有"
    SYS_ROLE ||--o{ SYS_USER_ROLE : "拥有"
    SYS_ROLE ||--o{ SYS_ROLE_MENU : "拥有"
    SYS_MENU ||--o{ SYS_ROLE_MENU : "拥有"
    SYS_MENU ||--o{ SYS_MENU : "parent_id 树"
    SYS_USER ||..o{ SYS_LOG : "operator(弱)"
    SYS_USER ||..o{ PG_PAGE : "author(弱)"
    PG_MODULE ||--o{ PG_PAGE : module_id
    PG_MODULE }o--o{ PG_DATA_SOURCE : "pg_module_data_source"
    PG_MODULE }o--o{ PG_VARIABLE : "pg_module_variable"
    PG_MODULE ||--o{ PG_COMPONENT : module_id
    PG_MODULE }o--o{ PG_DICT : "pg_module_dict"
    PG_MODULE }o--o{ PG_STYLE_SET : "style_set_ids(JSON)"
    PG_PAGE ||--o{ PG_PAGE_VERSION : page_id
    PG_PAGE ||--|| PAGE_SCHEMAS : "pageId 1:1"
    PG_PAGE ||--o{ PAGE_SCHEMA_VERSIONS : pageId
    PG_PAGE_VERSION ||--|| PAGE_SCHEMA_VERSIONS : "schema_ref"
    PG_TEMPLATE ||--|| TEMPLATES : schema_ref
    PG_COMPONENT ||--|| COMPONENT_CONTENTS : content_ref
```

---

## 4. API 接口契约

### 4.1 通用约定

- **HTTP 方法约定**：本系统接口**仅使用 GET 与 POST 两种方法**，且**路由（path）上不携带任何参数**（路径变量一律改为 query / body）；语义映射为 **GET = 仅「按 ID 获取单条详情」**，**POST = 所有列表查询（参数放请求体）+ 所有写操作（新增 / 更新 / 删除 / 状态变更 / 动作）**。不使用 PUT / DELETE / PATCH。细化规则：① 列表接口统一以 `POST /api/xxx/list` 暴露，分页 / 筛选条件写在请求体（不挂 query）；② 按 ID 取详情用 `GET /api/xxx/detail`，目标 id 及其他条件走 **query params**（如 `GET /api/users/detail?id=1`、`GET /api/pages/detail?id=1` 打开工作副本）；③ 非列表、非按 ID 详情的单例 / 计算型读取（如 `auth/me`、`system` 设置读取、`dashboard` 统计与趋势）维持 GET 不变。理由：统一方法便于网关路由与前端封装；列表改用 POST + body 可承载复杂筛选、规避 URL 长度限制与 GET 缓存歧义。前端 `src/api/*` 函数签名不变，仅内部统一以 POST 发送写请求与列表请求（列表参数走 body）。④ 更新 / 删除 / 业务动作接口**均不带路径参数**：更新 `POST /api/xxx/update`、删除 `POST /api/xxx/delete`、动作 `POST /api/xxx/action`（如 `publish`/`offline`/`rollback`/`copy`/`template`/`module`/`reset-password`/`create-page`），id 与各参数一律写在**请求体**；⑤ **新建统一 `POST /api/xxx/create`**（users / roles / menus / pages / templates / modules / components / dataSources / dicts / variables / styleSets），不再使用裸 `POST /api/xxx`。例外：`POST /api/system` 是系统设置更新，不是新建。
- **删除约定**：**所有删除默认走软删除（逻辑删除）**，统一通过 `deleted` TINYINT（0=正常，1=已删）标记，系统域与页面域一致，MyBatis-Plus 全局配置自动生效；列表默认过滤已删除项（body 传 `deleted: 1` 查回收站）。不提供常规物理删除接口（仅运维 `force=true` 例外，谨慎启用）。
- **Base Path**：全部接口挂 `/api`，前端各应用 baseURL 不变（默认 `/api`），由网关按**有序路由表**转发（精确路径优先、首匹配生效）：

  | 优先级 | 断言路径（Predicate） | 目标服务 |
  | --- | --- | --- |
  | 1 | `/api/auth/**` | free-system |
  | 2 | `/api/users/**` | free-system |
  | 3 | `/api/roles/**` | free-system |
  | 4 | `/api/menus/**` | free-system |
  | 5 | `/api/logs` | free-system |
  | 6 | `/api/system` | free-system |
  | 7 | `/api/dashboard/**` | free-system |
  | 8 | `/api/pages/**` | free-page |
  | 9 | `/api/templates/**` | free-page |
  | 10 | `/api/modules/**` | free-page |
  | 11 | `/api/dataSources/**` | free-page |
  | 12 | `/api/variables/**` | free-page |
  | 13 | `/api/components/**` | free-page |
  | 14 | `/api/dicts/**` | free-page |
  | 15 | `/api/styleSets/**` | free-page |
  | 16 | `/api/demo` | free-page（白名单，免鉴权） |
  | 17 | `/api/ai/**` | free-ai（必须过 JWT，路由级超时放宽到 240s） |

  > ⚠️ 切勿写成 `/api/system/** → free-system` + `/api/** → free-page` 的兜底式路由——`/api/users`、`/api/roles` 等并不在 `/api/system/**` 下，会被错误兜底到 free-page。必须按上表逐路径显式声明，且精确路径排在兜底之前。
- **统一响应**：`ApiResponse<T> = { code: number, data: T | null, message: string }`。`code=0` 成功；非 0 失败（业务码见 4.9）。
- **认证头**：`Authorization: Bearer <JWT>`。白名单接口除外（清单见 §5.2）。
- **分页**：请求 `page, pageSize`；列表响应 `{ list: [], total }` 或 `{ rows, total }`（users 已用 rows，保持现状）。
- **字段命名**：与 `packages/types` 及 mock 返回完全一致（驼峰）。

### 4.2 认证 Auth（free-system）

| 方法/路径 | 说明 | 请求 | 响应 data |
| --- | --- | --- | --- |
| POST `/api/auth/login` | 登录 | `{ username, password }` | `{ token, expiresIn, refreshToken, user: { id, username, nickname, roleIds } }` |
| POST `/api/auth/refresh` | 刷新令牌（F-3），**白名单免鉴权** | `{ refreshToken }` | `{ token, expiresIn, refreshToken }`（旋转后的一对新令牌，**不含 user**） |
| POST `/api/auth/logout` | 登出（**白名单免鉴权**，F-3 起） | `{ refreshToken? }` | null |
| GET `/api/auth/user` | 当前用户+权限 | - | `{ user, permissions: string[] }` |
| POST `/api/auth/ticket` | 签发跨应用一次性票据，**需鉴权**（见 §5.3） | `{ target: 'editor' \| 'renderer' }` | `{ ticket, expiresIn: 60 }` |
| POST `/api/auth/exchange` | 票据兑换 token，**白名单免鉴权**（见 §5.3） | `{ ticket }` | `{ token, expiresIn, refreshToken, user }`（刻意与 login 同形，**含 F-3 的两个新字段**） |

> **`refresh` / `logout` 为什么必须免鉴权**：调用它们时 access token 往往**已经过期**（前者是必然，后者是用户点"退出登录"的常见时机）。要求 Bearer 有效等于"过期就再也刷不了、也退不出去"。
>
> **`logout` 的安全边界**（免鉴权 + 会改状态，必须按序）：① 凭 `refreshToken` 定位用户 → 提升 `auth:session:epoch:{userId}`；② 否则凭仍有效的 Bearer 定位用户 → 同样提升；③ **两者都无效 → 返回 1002 且不做任何状态变更**。少了第 ③ 条，任何人都能构造请求把任意用户踢下线（DoS 面）。
>
> **`refresh` 不写 `sys_log`**：每端每 15min 一条、三端约 300 条/天，会把审计表刷成噪音。这是对 §4.2 各变更接口记审计的**显式豁免**，其余接口照旧。

### 4.3 用户 Users（free-system）

| 方法/路径                                 | 说明     | 请求                                                   | 响应 data                   |
| ------------------------------------- | ------ | ---------------------------------------------------- | ------------------------- |
| POST `/api/users/list`                | 列表     | body: `page?, pageSize?, keyword?, status?, roleId?` | `{ rows: User[], total }` |
| POST `/api/users/create`              | 新建     | `{ username, nickname, password, roleIds, status }`  | User                      |
| GET `/api/users/detail`            | 详情     | params: `id`                                                    | User（无 password）          |
| POST `/api/users/update`              | 更新     | body: `{ id, ...Partial<User> }`                     | User                      |
| POST `/api/users/delete`              | 删除（软删） | body: `{ id }`                                       | null                      |
| POST `/api/users/reset-password` | 重置密码   | body: `{ id, newPassword }`                                    | null                      |

> User 返回体剔除 password；密码仅存 BCrypt 哈希，永不回传。

### 4.4 角色 Roles（free-system）

| 方法/路径 | 说明 | 请求 | 响应 data |
| --- | --- | --- | --- |
| POST `/api/roles/list` | 列表 | body: `{ keyword? }` | Role[] |
| POST `/api/roles/create` | 新建 | `{ code, name, description?, menuCodes }` | Role |
| GET `/api/roles/detail` | 详情 | params: `id` | Role |
| POST `/api/roles/update` | 更新 | body: `{ id, ...Partial<Role> }` | Role |
| POST `/api/roles/delete` | 删除（软删） | body: `{ id }` | null（被引用则拒绝）|

> `menuCodes` 存储为关联表，返回/接收 code 数组（对齐 mock）。

### 4.5 菜单 Menus（free-system）

| 方法/路径 | 说明 | 请求 | 响应 data |
| --- | --- | --- | --- |
| POST `/api/menus/list` | 菜单树 | body: `{}`(可带 `roleId?`) | Menu[] |
| POST `/api/menus/create` | 新建 | `{ parentId?, code, label, icon?, path?, sort?, visible?, type? }` | Menu |
| GET `/api/menus/detail` | 详情 | params: `id` | Menu |
| POST `/api/menus/update` | 更新 | body: `{ id, ...Partial<Menu> }` | Menu |
| POST `/api/menus/delete` | 删除（软删） | body: `{ id }` | null |

> `type` 为字符串枚举：`catalog` 只做分组（通常有子节点、不对应路由），`menu` 对应前端路由，
> `button` 是按钮级权限点。缺省 `menu`；为兼容旧前端，请求仍接受数字 `1`（menu）/ `2`（button），
> 响应一律返回字符串。V11 迁移会把「有子节点的旧菜单」升级为 `catalog`。

### 4.6 日志 / 系统设置 / 看板（free-system）

| 方法/路径 | 说明 | 请求 | 响应 data |
| --- | --- | --- | --- |
| POST `/api/logs/list` | 日志分页 | body: `page?, pageSize?, keyword?, action?` | `{ list: Log[], total }` |
| GET `/api/system` | 读设置 | - | SystemSettings |
| POST `/api/system` | 写设置 | `Partial<SystemSettings>` | SystemSettings |
| GET `/api/dashboard/stats` | 看板统计 | - | `{ pageCount, publishedCount, templateCount, userCount, todayVisits, totalVisits }` |
| GET `/api/dashboard/trend` | 趋势 | query: `days?`(默认30) | `[{ date, visits }]` |
| POST `/api/dashboard/visit` | 上报访问 | - | null |

### 4.7 页面域 Pages（free-page）— 核心

页面采用「元数据 + schema 分存」，编辑器各动作的请求/响应对齐 mock：

| 方法/路径                           | 说明          | 响应 data / 说明                                                                                             |
| ------------------------------- | ----------- | -------------------------------------------------------------------------------------------------------- |
| POST `/api/pages/list`                | 列表          | body: `page?, pageSize?, keyword?, status?, moduleId?, path?, deleted?`；返回 `{ list: PageMeta[], total }`；按 updatedAt 倒序。`path` 按 `path_norm` 模糊匹配（大小写 / 首尾斜杠不敏感）。每项额外带 `path`（原文，可空）与 `envs: PageEnvVO[]`（test→pre→prod 顺序，未部署的环境不出现），用于列表展示各环境版本 |
| POST `/api/pages/create`        | 新建          | `{ name, description?, moduleId }`；`moduleId` 必填（缺失/不存在 → 1001）；建 meta（draft, version=1.0.0，带 moduleId）+ 空 schema（带 moduleId）→ PageMeta                           |
| GET `/api/pages/detail`       | 打开页面（取工作副本） | params: `id`；直接返回 **PageSchema**（含 elements/elementsMap/config/apis/events…）                                          |
| GET `/api/pages/bootstrap`    | 编辑器启动聚合 | params: `id`；返回 `{ page, module, styleSets, componentConfigs, settings }`。`page` 与 `/detail` 完全一致；page 取不到则整体失败，其余子资源失败分别降级为 `null/[]/[]/null` |
| GET `/api/pages/published`    | 页面内容聚合（支持环境） | params **二选一**：`id`，或 `moduleSlug` + `path`；另有 `env?`（`dev`/`test`/`pre`/`prod`，缺省 `prod`）。返回 `{ page, module, styleSets, dicts, variables, dataSources }`。`dev` 返回**工作副本**（未发布 / 已下线也可读）；`test`/`pre`/`prod` 返回**发布快照**，要求该环境存在部署指针，否则 1100；均可**匿名读取**。按路径访问时：slug 无模块 → 1404，该路径无页面 → 1405，`path` 按 `path_norm` 匹配（大小写不敏感）；**两种寻址返回的内容逐字相同**。其余为页面所属模块的实时资源。`module.envs` / `interceptors` 与数据源 `interceptors` 按当前 `env` 解析（详见下方 published 聚合说明） |
| GET `/api/pages/published/menu` | 模块页面菜单（渲染器父应用） | params `moduleSlug`（必填）+ `env?`（缺省 `prod`）；返回 `{ module: {id,slug,name,styleSetIds}, styleSets: [PgStyleSet], pages: [{id,name,path,sort,microAppEnabled}] }`；`styleSets` 为模块关联的样式集（含完整 `tokens`/`__mode`，按 `module.styleSetIds` 顺序，弱依赖失败降级 `[]`）。环境语义同 `/api/pages/published`（prod 已部署页面、dev 全部工作副本页面、test/pre 对应部署指针）；`prod` 匿名，`dev`/`test`/`pre` 需登录（未登录 1002）；模块不存在 1404。不返回任何页面内容；`path` 为原文（非 `path_norm`），`sort` 暂为 null（按 path 升序、无路径最后返回），`microAppEnabled` 取对应版本 `config.microApp.enabled`（缺失 null） |
| POST `/api/pages/path`        | 设置访问路径 | body `{ id, path }`；`path` 传空串 / null 表示清空。格式非法 1001、未归属模块 1406、同模块重复 1407（message 带冲突页面名）。保存页面时若 `schema.config.props.path` 存在，也走同一套校验 |
| POST `/api/pages/update`      | 保存工作副本      | body `{ id, schema: PageSchema }`；同步 meta.name=pageName、updatedAt → PageMeta；**不记版本**。若 `schema.config.props.path` 键存在（含 null）则同步路径列并校验 1406/1407 |
| POST `/api/pages/delete`   | 删除（软删）      | 置 deleted=1；body `{ id, force?: boolean }`；`force=true` 运维物理删除（禁连带 schema/版本清理，谨慎）→ null                                                  |
| POST `/api/pages/publish`  | 发布          | body `{ id, env?, envs?, version?, remark? }`；`envs` 非空时一次更新多个环境（优先于 `env`）；env 缺省 `prod`；`version` 缺省补丁位 +1，传了须为 `主.次.补丁` 且同页不重复（1101）；状态→published、写版本快照、把全部目标环境指针指向新版本 → PageMeta（顶层 `version` 字符串 + `deployedEnvs` + 全部环境指针 `envs`） |
| POST `/api/pages/offline`  | 下线          | body `{ id, env? }`；指定 `env` 只移除该环境指针（另一环境不受影响；若已无任何环境指针则同时把状态置为 offline，防止旧回落语义复活）；不传 `env` 移除全部指针并把状态→offline → PageMeta                                                                                    |
| POST `/api/pages/deploy`   | 部署已有版本到环境 | body `{ id, version, env }`；`version` 为字符串 `1.0.x`（兼容旧整数 14 → 1.0.14）；把已有版本绑定到 `test`/`pre`/`prod`，**不产生新版本、不改工作副本** → PageEnv                                                                   |
| POST `/api/pages/restore`  | 恢复          | body `{ id }`；置 deleted=0 → PageMeta                                                                                   |
| POST `/api/pages/rollback` | 回滚          | body `{ id, version }`；`version` 为字符串 `1.0.x`（兼容旧整数）；按 `(pageId, version)` 精确找快照恢复工作副本，**页面状态置为 draft**，环境指针不变 → schema                                                                      |
| POST `/api/pages/copy`     | 复制          | body `{ id, name? }`；深拷贝+新 id → PageMeta                                                                  |
| POST `/api/pages/template` | 存为模板        | body `{ id, name, description? }` → TemplateItem                                                          |
| POST `/api/pages/module`   | 归属模块        | body `{ id, moduleId }` → PageMeta                                                                                |
| POST `/api/pages/versions`  | 版本列表 | body: `{ id, page?, pageSize? }` | PageVersionRecord[]；`version` 为字符串 `1.0.x`；**按 `createdAt desc` 排序**（不按版本号字符串排）；不分页、返回全部；每项 `envs` 表示当前指向该版本的环境（`["test"]` / `["test","prod"]` / `[]`）                                                      |

> **GET 详情返回 PageSchema 直接作为工作副本**：Mongo `page_schemas` 存当前工作副本；MySQL pg_page 存 meta。GET 详情 = 取 Mongo 文档返回（即 mock 的 page_schemas 语义）；POST 保存 = 覆写 Mongo 文档 + 更新 pg_page 的 name/updatedAt。发布 = 复制工作副本到 `page_schema_versions` 并 version+1。
>
> **bootstrap 聚合**：`page` 直接复用 `/detail` 的扁平原样，不再包一层 `schema`；`module` 按 `page.moduleId` 查询；`styleSets` 按 `module.styleSetIds` 的顺序批量取回（不去重、不排序、跳过不存在项）；`componentConfigs` 全量返回；`settings` 由 free-page 内部调用 free-system `GET /api/system`，任何子资源异常只降级对应字段，不让整个接口失败。
>
> **published 聚合（按环境）**：`env` 决定从哪里取内容——`dev` **始终读 Mongo 工作副本**（未发布 / 已下线也可读，不使用部署指针）；`test` / `pre` / `prod` 先查 `pg_page_env` 中 `(page_id, env)` 指针，按指针的 `version` / `schema_ref` 读 `page_schema_versions`；`prod` **仅在完全没有环境指针时**回落到旧语义（`pg_page.status='published'` 且读 `pg_page.version`）。除 `dev` 外**不回落到工作副本**。四种环境**均可匿名读取**，`test`/`pre`/`prod` 未部署统一 1100；网关白名单仍会做可选身份注入，但不参与放行判定。`pageName` / `moduleId` / `version` 用当前 `pg_page` 元数据补齐（改名 / 换模块即时生效；`dev` 的 `version` 为工作副本版本）。`module` / `styleSets` / `dicts` / `variables` / `dataSources` 为模块级**实时数据**，不随发布版本冻结；资源范围为页面所属模块的全部关联资源（按 `pg_module_*` 关系表全量取，不分页、不按页面实际引用裁剪）。变量与数据源只返回 `status=1`；字典没有 status 字段。**按环境取值**由 `PageEnvSupport` 完成：`module.envs` 只返回 `envs[targetEnv]` 这一个配置对象（严格匹配，不做 `prd`→`prod` 别名，缺失为 `{}`，**不再是按环境分组的 Map**）；模块与数据源的 `interceptors` 把条目里的 `valueByEnv[targetEnv]` 覆盖进 `value`，随后删除 `valueByEnv`，该环境没有覆盖时保留原 `value` 兜底。拦截器条目（包括 token 等敏感请求头）**原样保留、不做丢弃**——如果某环境兜底到真实字面量凭据，它会随公开接口下发，请避免在拦截器默认值里存放可用凭据。其余 `envs` / `interceptors` / `headers` 仍做敏感键脱敏（键名含 authorization/cookie/token/api-key/apikey/secret/password/credential 的整键移除；**例外 1**：值是 `{{ ... }}` 模板占位时保留该键，模板由浏览器解析、不含凭据，删掉就发不出鉴权头；**例外 2**：`env=dev` 整体不做脱敏，字面量 token 也原样下发，供本地联调，但 `?env=dev` 同样匿名可读，dev 数据里不要放生产凭据），变量 `value` 与数据源 `params` / `body` / `result` / `mockData` 原样返回——**不要在公开字段里存放凭据**。模块未关联或已删除时 `module=null`、四个资源数组为 `[]`。**写操作**（`publish` / `deploy` / `offline`）只接受 `test` / `pre` / `prod`，传 `dev` 返回 1001（`dev` 无需指针）。

> **页面路径（模块 + 路径）**：页面除了 `/<pageId>`，还可以按 `/<模块slug>/<路径>` 访问，语义对齐原手写项目。
>
> | 位置 | 规则 |
> | --- | --- |
> | `pg_page.path` | 路径**原文**，保留大小写（`Positon-overview`），用于展示与生成链接；空 = 只能用 `/<pageId>` |
> | `pg_page.path_norm` | 规范化值：`trim → 小写 → 合并连续 / → 去首尾 /`，唯一索引与查询都走它；规则与前端 `normalizePagePath` 逐字一致 |
> | `pg_page.path_key` | MySQL 生成列：`deleted=0 且有 path_norm` 时取 `CONCAT(COALESCE(module_id,0),':',path_norm)`，否则 NULL；唯一索引 `uk_page_module_path(path_key)` |
> | `pg_module.slug` | 模块 URL 段（kebab，`newEnergyShaanxi` → `new-energy-shaanxi`），由后端权威生成；唯一索引 `uk_module_slug` |
>
> **为什么用生成列**：MySQL 没有 partial index（不能写 `WHERE deleted=0`），且 NULL 不参与唯一判定——直接建 `(module_id, path_norm)` 会漏掉「未归属模块」的重复。生成列把这些情况折叠成 NULL / 一个真实字符串，一条普通唯一索引同时满足「模块内唯一」「软删即释放」「未归属也兜住」。
>
> **校验与边界**：路径非空但页面 `moduleId` 为空 → 1406（没有模块就没有合法 URL）；同模块规范化后重复 → 1407（message 带冲突页面名，**不清空原路径**）；改归属模块按**新模块**重校验，冲突则报错让用户先改路径；解绑模块 / 删除模块 → 清空该页面路径（避免「有路径但无模块」的非法状态）；复制页面**不继承路径**；软删页面的 `path_key` 变 NULL，路径立即可被同模块其它页占用；恢复时若路径已被占用，唯一索引拒绝并翻译成 1407。路径字符限 `a-z0-9 - _ . /`、长度 1–255、禁止 `.` / `..` 段。
>
> **存量数据**：`path` / `path_norm` 保持 NULL，继续走 `/<pageId>`，不做强制迁移；模块 `slug` 由 `ModuleSlugBackfillRunner` 在启动时按 code 回填（幂等，冲突跳过并告警），读取侧还有一层懒回填兜底。

> **版本号语义化（2026-12-22）**：`pg_page.version` / `pg_page_version.version` / `pg_page_env.version` / `rq_page_index.published_version` 与 Mongo `page_schemas` / `page_schema_versions` / `rq_page_logic` 的 `version` 全部为字符串 `1.0.x`（历史整数按补丁位平移，如 `14 → 1.0.14`；新建页面初始 `1.0.0`）。`publish` 默认补丁位 +1，`version` 可手填（`^\d+\.\d+\.\d+$`，同页重复 1101）；`deploy` / `rollback` 接受字符串与旧整数；`/pages/versions` 按 `createdAt desc`（不按版本字符串）；`rollback` 后页面状态为 `draft`；`envs` 支持一次发布到多个环境。上线顺序：停 free-page / free-knowledge → 执行 `sql/V31__page_semver_version.sql` → 执行 `scripts/migrate-page-version-semver.js` → 启动新服务（V31 文件名字典序早于 V4/V8，已做表存在性守卫）。

### 4.8 其它页面域资源（free-page）

> **编码约定**：所有 `@RequestBody` 参数均使用有意义的 DTO 类（`XxxCreateDTO` / `XxxUpdateDTO`），不使用 `Map<String, Object>`。`UpdateDTO extends CreateDTO`，仅增加 `@NotNull Long id` 字段。DTO 类带 `@Schema` 中文描述和 `@NotBlank`/`@NotNull` 校验注解。

**模板 /api/templates**：列表(`POST /list`，`GenericListDTO` 含 page/pageSize/keyword/moduleId)、新建(`POST /create`，`TemplateCreateDTO` 含 name/schema)、详情(`GET /detail`，params 含 id，含 schema)、更新(`POST /update`，`TemplateUpdateDTO`)、删除(`POST /delete`，`IdDTO`)、`POST /create-page`（`TemplateCreatePageDTO` 含 id/name → PageMeta）。

**模块 /api/modules**：列表(`POST /list`)、新建(`POST /create`，`ModuleCreateDTO`)、详情(`GET /detail`，params 含 id)、更新(`POST /update`，`ModuleUpdateDTO`，需 `module:update`)、删除(`POST /delete`，`IdDTO`)、设置关联物料空间(`POST /material-spaces`，`{moduleId, spaceIds}`，需 `module:update`)、设置关联样式集(`POST /style-sets`，`{moduleId, styleSetIds}`，需 `module:update`)。字段含 `envs/styleSetIds/defaultDictScopes/extensions`；`ModuleVO` 新增 `materialSpaceIds`（字符串数组），`ModuleCreateDTO/UpdateDTO` 可传 `materialSpaceIds` 全量替换（不传不改）。`style-sets` 原子全量替换：顺序即优先级、去重保序、校验样式集存在（1100），返回含 `styleSetIds` 的模块；`/modules/update` 仍支持只传 `{id, styleSetIds}` 局部更新。
`extensions`（2026-12-23）：模块启用的可选扩展能力 id 字符串数组（首个 `date-switch`）；仅接受字符串数组、去重并忽略空值、不校验能力是否已安装；create 不传写 `[]`，update 不传/传 null 不修改、传 `[]` 清空。`ModuleVO` / `PublicModuleVO` 恒返回 `extensions`（存量 NULL 按 `[]`），`/modules/list`、`/modules/detail`、`/pages/bootstrap` 的 `module`、`/pages/published` 的 `module` 均携带；`/pages/published/menu` 暂不返回。页面 `config.extensions` / 元素 `config.extensions` 仍随 schema 原样存取，无新增页面字段或接口。DB 迁移 `sql/V32__module_extensions.sql`。
`extensionConfigs`（2026-12-23 同日增补）：模块级扩展能力默认配置，按能力 id 索引的普通 JSON 对象（如 `{"date-switch":{"segments":[...]}}`），后端只原样存取、不解析内部结构；顶层仅接受 JSON 对象（数组/字符串→1001），未知能力 id 照存；create 不传写 `{}`，update 不传/传 null 不修改、传 `{}` 清空。读取接口与 `extensions` 相同，存量 NULL 按 `{}` 返回。DB 迁移 `sql/V33__module_extension_configs.sql`；`/pages/published/menu` 暂不返回。

**数据源 /api/dataSources**：列表(`POST /list`，`GenericListDTO` 含 page/pageSize/keyword/moduleId/moduleIds)、新建(`POST /create`，`DataSourceCreateDTO` 含 code/name/moduleIds/sourceType/url/method/headers/params/body/result/mockData/interceptors)、详情(`GET /detail`，params 含 id)、更新(`POST /update`，`DataSourceUpdateDTO`)、删除(`POST /delete`，`IdDTO`)。

**变量 /api/variables**：列表(`POST /list`，`GenericListDTO` 含 page/pageSize/keyword/moduleId/moduleIds)、新建(`POST /create`，`VariableCreateDTO` 含 code/name/moduleIds/valueType/value/description/status)、详情(`GET /detail`，params 含 id)、更新(`POST /update`，`VariableUpdateDTO`)、删除(`POST /delete`，`IdDTO`)。

**组件 /api/components**：统一组件表 `pg_component` 的 CRUD。列表(`POST /list`，`ComponentListDTO` 含 page/pageSize/keyword/type/groupName/status/includeContent)、新建(`POST /create`，`ComponentCreateDTO` 含 code/name/type/groupName/icon/description/status/sort/version/childTypes/schema/content)、详情(`GET /detail`，params 含 id)、更新(`POST /update`，`ComponentUpdateDTO`)、删除(`POST /delete`，`IdDTO`)。
`type` 为组件类别 system/composite/business（缺省 composite）；列表 `type` 三选一精确过滤，不传则返回全部类别（前端通常按类别分页签展示）；`code` 在未删除记录中唯一，重复返回 1101，更新时不允许修改 code，也不允许在 composite 与 system/business 之间转换。
内容按类别二选一：system/business 必须提供 `schema`（整份前端描述符，存 Mongo `component_schemas`，返回 `schemaRef`）；composite 使用 `content`（组合结构，存 Mongo `component_contents`，返回 `contentRef`）。二者混传返回 1001。
列表 `status` 接受 `draft`/`published`/`offline`/`deprecated` 或 `0`–`3`（映射 0 草稿/1 已发布/2 已下线/3 已废弃，其它值 1001）；`includeContent=1` 时才从 Mongo 批量补 `content`，详情额外返回 `schema`。
列表 `type=system` 时按 `sort asc, id asc` 稳定排序（同秒批量导入不乱序），其它类别或不传 `type` 保持 `updatedAt desc, id desc`。
`childTypes` 在 create/update/import 做最小校验：`null`/`[]` 表示不限制；去首尾空格、去重、忽略空串；`__none__` 不能与其它类型共存；其余必须是未删除组件的 `code` 或结构节点 `Tab`（没有 `pg_component` 行）；只校验存在、不要求启用，不做环检测。import 的校验包含本批所有组件 code（同批互相引用合法）。不合法返回 1001 并指明类型。

**组件批量导入 /api/components/import**：`ComponentImportDTO.items[]` 含 code/name/type/groupName/description/status/disabled/sort/version/childTypes/schema/content，按 code upsert（system/business 写 `component_schemas`，composite 写 `component_contents`），返回 `{total,created,updated,items[]}`，整批同一事务。
更新已有 structured 组件且入参提供了 `schema` 时：若 `schema.config` 缺少 `loadingPlaceholder` 键，保留旧 Mongo 描述符里的该字段；显式给出（包括删字段走 `/components/update`）则以入参为准。此兜底只用于 import。

> 旧的 `/api/component-configs/*` 已移除，网关也不再路由该前缀。组件管理统一走 `/api/components/*`；
> 编辑器组件面板由 `GET /api/pages/bootstrap` 的 `componentConfigs` 提供（`type`=组件 code、
> `source`=system/custom、`category`=system/composite/business、`disabled`=status≠1、`defaultConfig`=Mongo `schema.config`）。

**字典 /api/dicts**：列表(`POST /list`，`DictListDTO` 含 page/pageSize/keyword/moduleId/moduleIds/dictType/code)、新建(`POST /create`，`DictCreateDTO` 含 dictType/dictTypeName/moduleIds/items/remark)、详情(`GET /detail`，params 含 id)、更新(`POST /update`，`DictUpdateDTO`)、删除(`POST /delete`，`IdDTO`)。
列表 `dictType` 精确匹配；`code` 为同义别名，二者都传时以 `dictType` 为准。

**样式集 /api/styleSets**：列表(`POST /list`)、新建(`POST /create`，`StyleSetCreateDTO` 含 code/name/description/status/tokens，需 `styleSet:create`)、详情(`POST /detail`，`IdDTO`)、更新(`POST /update`，`StyleSetUpdateDTO`，需 `styleSet:update`；局部更新，code 创建后不可改)、删除(`POST /delete`，`IdDTO`，需 `styleSet:delete`；会清理所有模块的 `styleSetIds` 引用)。
样式集校验：code 唯一（重复 1101）、≤50 且 `[A-Za-z0-9._-]`（字母数字开头），name ≤100，description ≤255，status 0/1；`tokens` 原样存取（key 为 `--xxx` 或 `__mode`，值为字符串；无 key 白名单、不限 CSS 值格式）。权限码种子见 `sql/V30__renderer_style_set_permissions.sql`。

**演示 /api/demo**：`GET` → 完整 PageSchema（编辑器默认 mock 页）。

### 4.8.1 AI（free-ai）

所有接口从网关注入的 `X-User-Id` 取用户，禁止信任请求体里的 userId；会话只能被所属用户读写。

| 方法/路径 | 说明 |
| --- | --- |
| `GET /api/ai/config` | 探测是否启用、可用模型、15 个场景、流参数、限额；不返回密钥 |
| `POST /api/ai/chat/stream` | SSE；请求体 `{conversationId?, scene, message, pageId?, context}`。页面场景要求 `context.pageSchema`，10 个结构化场景不要求 |
| `POST /api/ai/conversations/list` | 当前用户会话分页 `{page,pageSize,scene?,pageId?}` → `PageResult<ConversationVO>` |
| `GET /api/ai/conversations/detail?id=` | 会话 + 最近 200 条消息（`hasMore`） |
| `POST /api/ai/conversations/rename` | `{id,title}`，标题最长 100 字 |
| `POST /api/ai/conversations/delete` | `{id}`，软删会话 |

SSE 事件：`meta` →（`reasoning` / `delta`）* → `ping`（每 15s）→ `done` 或 `error`。流开始前的校验/归属/配额/未配置错误返回普通 JSON `R`；发出 `meta` 后的上游错误与**总超时**用 SSE `error`（超时 `retryable=true`），不再发 `done`。`done.result` 为 `{type:"full", schema, explanation, warnings, parseOk, validated:false}`：页面场景 `schema` 是 PageSchema，结构化场景是场景对象（`mock_generate` 可为数组）。**后端不校验业务结构，前端应用前必须校验**。细节见 `docs/AI与知识域设计文档.md`。

### 4.9 统一响应/业务码

| code | 含义                  |
| ---- | ------------------- |
| 0    | 成功                  |
| 1001 | 参数校验失败              |
| 1002 | 未认证 / token 无效或过期   |
| 1003 | 权限缓存未同步（`sys:perm` 未命中，重登自愈） |
| 1004 | 无该功能权限 / 资源 ACL 拒绝（重登无用）    |
| 1100 | 资源不存在               |
| 1101 | 资源已存在（如用户名重复）       |
| 1102 | 存在关联引用（如删除被用户引用的角色） |
| 1200 | 业务校验失败（message 带原因） |
| 1404 | 按模块 slug 访问页面时，slug 没有对应模块 |
| 1405 | 模块存在，但该路径下没有页面（老链接用 `/<pageId>`） |
| 1406 | 保存访问路径时页面未归属模块 |
| 1407 | 同模块内访问路径（规范化后）重复 |
| 1408 | 模块 slug 重复 |
| 5000 | 服务端未知异常             |

> **票据兑换失败**：`/api/auth/exchange` 失败一律返回 `1002`，且**只有同一句文案**（票据不存在 / 已用过 / 已过期不区分），避免被探测。不用 `1200`——该码的定义是「message 带原因」，与统一文案相悖。前端**不得**把该失败接入「会话失效 → 登出 / 跳登录」的分流：editor / renderer 兑换失败必须照常启动（见 `docs/F1票据登录态实施方案.md` §7）。

> ⚠️ **`1002` 是双语义的（F-3 关键约束）**：同一个码在不同 URL 上要求前端做**相反**的事——
>
> | 出现位置 | 含义 | 前端必须 |
> | --- | --- | --- |
> | `/api/auth/exchange` | 兑换失败（票据不存在 / 已用过 / 已过期） | **绝不刷新**，照常启动（上一段） |
> | 其他业务接口、`GET /api/auth/user` | access token 无效或过期 | **刷新令牌**，成功则重放原请求 |
> | `/api/auth/refresh` 自身失败 | 刷新令牌也不可用了（不存在 / 已过期 / 已复用 / 已登出） | 清凭据，按未登录处理 |
>
> 因此前端的分流依据是**请求 URL 的排除名单**，不是 code 本身（`packages/utils/src/authRefresh.ts` 的 `REFRESH_EXCLUDED_URLS`）。**任何一端都不允许按 `code === 1002` 无条件触发刷新**——那会把 editor / renderer 的对外分享轨带坏。

---

## 5. 认证与授权

### 5.1 认证流程（Spring Security Resource Server + JWT）

```text
用户登录
  │  POST /api/auth/login  →  free-system 校验 BCrypt
  ▼
签发 JWT（payload: { sub=userId, username, jti }，HS256，有效期 15min）
  │  同时签发 refresh token（不透明随机串，7d，入 Redis）
  ▼
前端存储 token + refreshToken，后续请求带 Authorization: Bearer <jwt>
  │
  ▼
Gateway 全局过滤器：解析 JWT → 校验签名/有效期/黑名单 → 向请求头注入
  X-User-Id / X-Username / X-Token-Jti → 放行到下游服务
  │
  ▼
业务服务从请求头取用户上下文（无状态信任网关），必要时做权限点校验
```

- **签发**：登录成功用 auth0 `java-jwt` 生成 HS256 JWT，Redis 可选存 `jti`；同一会话的 refresh token 按 §3.4 存 Redis。
- **校验**：Gateway 过滤器只做签名+有效期+黑名单校验，不查库（无状态）；权限码校验在下游服务按需用 `@RequirePerm("xxx")` 自定义注解（切面从 Redis 缓存读取权限码校验）。
- **登出/改密**：① 把 `jti` 写入 Redis 黑名单（TTL=剩余有效期）；② **提升 `auth:session:epoch:{userId}`**，使该用户**全部** refresh token 立即失效（用户级广播）。
- **续期（F-3）**：access token 过期 → `POST /api/auth/refresh` 换一对新令牌（旋转 + 复用检测 + 30s 宽限窗口）。**刷新不换 `jti`**，否则登出黑名单、票据的 jti 绑定、会话单独吊销三条同时被削弱。完整实现见 `docs/F3刷新令牌实施方案.md`。
- **无需每次查库**：用户权限码缓存 `sys:perm:{userId}`，改角色/菜单时主动清缓存。

> **有效期为什么是 15min（而不是原来的 2h）**：网关无状态、不查库，**看不到"用户已登出"**——登出后的残留可用窗口就等于 access token 的剩余寿命。缩到 15min 是把这个窗口压小的唯一手段（零窗口备选见 F-3 §2.3）。
>
> **代价必须写清楚**：刷新从"边缘路径"变成"常态"（每端每天约 96 次）。因此刷新请求的**单飞**（并发共享同一次刷新）与**旋转的原子性**不是优化项，而是这条决策的前提——不做单飞就会连打 refresh，触发复用检测把用户自己踢下线。

> 跨应用登录态（一次性票据换 token）见 §5.3。

### 5.2 RBAC 模型

```text
用户  N ── M  角色    角色  N ── M  菜单/权限点（menu.code = 权限码）
         sys_user_role                sys_role_menu
```

- 权限码取 `menu.code`（如 `pages`、`users`、`settings`）；内置 admin 角色返回 code=`*`，网关/服务判断为全量放行。
- **鉴权点划分**：
  - 网关（`AuthGlobalFilter`）：仅认证（JWT 签名+有效期+黑名单校验），注入 `X-User-Id` / `X-Username` / `X-Token-Jti` 头（**先剥离入站同名 `X-*` 头再注入**，防客户端伪造身份或 jti），不做细粒度权限（避免网关膨胀）。
  - 业务服务（`@RequirePerm` 切面）：从 Redis 缓存读取用户权限码校验。admin 角色权限码 `*` 全量放行。示例：`@RequirePerm("users")`、`@RequirePerm("pages")`。
- **公开接口白名单**：`/api/auth/login`、`/api/auth/refresh`、`/api/auth/logout`、`/api/auth/exchange`、`/api/demo`、`/api/pages/published`（匿名读取已发布页面的发布快照 + 模块资源）。`/api/auth/user` 与 `/api/auth/ticket` **不在**白名单（它们的语义就是"验一下当前凭证"）。`/api/pages/published` 必须精确匹配，**不要**扩成 `/api/pages/**`——`/detail`、`/bootstrap` 返回工作副本且不校验发布状态。
- **白名单的「可选身份」语义**：白名单**不再是直接透传**。网关先剥离入站 `X-User-Id` / `X-Username` / `X-Token-Jti`（防伪造），再尽力解析 `Authorization`：token 有效且不在黑名单时注入真实身份，否则按匿名放行（Redis 异常也按匿名，保证公开页可用）。该接口本身对所有环境都匿名开放（`test` / `pre` / `prod` 只要已部署即可读），可选身份注入仅用于后续扩展，不参与放行判定。

### 5.3 跨应用登录态：一次性票据换 token

admin / editor / renderer 是三个独立源（9539 / 9538 / 9540），登录态无法靠同源 `localStorage` 共享，而 token 又不能经 URL query 传递（会进 access log 与 `Referer`）。做法：**由一个已登录的应用签发一次性票据，另一个应用在启动时兑换成自己的 token**。

```text
admin 点「编辑」（同步开占位窗）
  │  POST /api/auth/ticket { target: 'editor' }        ← 需鉴权
  ▼
SETEX auth:ticket:<t> 60s，值 { userId, target, jti }
  │  占位窗口跳转 …/editor?pageId=x#ticket=<t>          ← 票据只进 fragment
  ▼
editor 启动时 POST /api/auth/exchange { ticket }       ← 白名单，免鉴权
  │  服务端 GETDEL 原子取删（单次）→ 签发新 JWT
  ▼
{ token, expiresIn, refreshToken, user } → editor 写入自己的 localStorage → 抹掉 hash → 挂载应用
```

适用边界：**内部三个打开入口带票据**（admin→editor、admin→renderer、editor→renderer）；**对外分享链接不带**——票据 60s 且一次性，复制出去的链接必然失效。详见 `docs/F1票据登录态实施方案.md` §1.3。

| 接口 | 鉴权 | 请求 | 响应 data |
| --- | --- | --- | --- |
| `POST /api/auth/ticket` | 需鉴权（Bearer） | `{ target: 'editor' \| 'renderer' }` | `{ ticket, expiresIn: 60 }` |
| `POST /api/auth/exchange` | 白名单（免鉴权） | `{ ticket }` | `{ token, expiresIn, refreshToken, user }`（刻意与 login 同形，**含 F-3 的两个新字段**） |

两者均为 POST + body、无路径参数，符合 §4.1 的方法约定。`ticket` **必须是 POST**：它会写 Redis 并产出一份一次性凭证，走 GET 会进缓存、日志与 `Referer`。

**Redis**：`auth:ticket:{ticket}` → `{"userId","target","jti"}`，TTL 60s，兑换时 **`GETDEL` 原子取删**（Redis ≥ 6.2，低版本用 Lua）。**单次性是正确性命门**——非原子实现下，同一张票据并发兑换两次会换出两个有效 token。

**签发**：兑换时**独立签发新 JWT**（同 `sub`、新 `jti`、HS256、有效期与 §5.1 一致，**F-3 之后为 15min**），使该会话可单独审计与吊销；不直接复制发起方的 token。

> ⚠️ **兑换响应必须同批带上 `expiresIn` / `refreshToken`**（F-3 §3.1）：「与 login 同形」现在意味着四件套。漏掉 `refreshToken` 的后果不是"少个字段"，而是 editor 拿到的 token **没有续期能力且本地无 RT**——前端会按"存量用户"直接清凭据，15 分钟后静默掉线，比不做续期更难排查。

**与 jti 黑名单衔接**：票据值里带发起会话的 `jti`；发起方登出 → 该 `jti` 入黑名单（§5.1 登出/改密）→ **未兑换的票据立即失效**。因此 `/api/auth/ticket` 必须拿到调用方的 `jti`——由网关注入 `X-Token-Jti`（§5.2）；该头缺失时**直接返回 `1002`，不得当作默认值**。（备选：不做 jti 绑定，只靠"一次性 + 60s TTL"兜底——窗口同样很小，属取舍而非对错。）

**安全边界（必须明确）**：`target` **只用于审计与受众标记，不是访问控制**——`exchange` 是白名单接口，无从验证"调用方到底是哪个应用"，拿到票据的任何人都能兑换。真正的防线是三条叠加：**一次性**（原子取删）+ **60s TTL** + **只出现在 URL fragment**（不进日志与 `Referer`）。

**审计**：签发记一条 `sys_log`（`userId` / `target`）；**票据明文一律不入日志**。

> 与「组件调外部接口带什么凭证」是两件事：本节的票据解决的是**平台身份**（人是谁），后者见 `docs/组件数据源凭证传递方案.md`。

---

## 6. 部署架构

### 6.1 工程结构（Maven 多模块）

```text
free-server/                    # 后端仓库（建议独立）
├── pom.xml                     # 父 POM：Spring Boot 3.2 + Spring Cloud 2023.0 + 依赖版本管理
├── free-common/                # 公共库：R/异常/实体基类/常量/工具/UserContext/鉴权注解
│   └── src/main/java/com/free/common/
│       ├── base/               # BaseEntity
│       ├── config/             # JacksonConfig, WebMvcConfig
│       ├── constant/           # ResultCode
│       ├── controller/         # HealthController
│       ├── core/               # R, PageResult
│       ├── dto/                # IdDTO
│       ├── exception/          # BusinessException, GlobalExceptionHandler
│       └── security/           # UserContext, UserContextInterceptor, RequirePerm, RequirePermAspect
├── free-system/                # 系统服务（用户/角色/菜单/日志/设置/看板）
│   ├── free-system-api/        # 暴露给下游的 Feign 接口（可选）
│   └── src/main/java/com/free/system/
├── free-page/                  # 页面域服务
│   ├── free-page-api/          # 可选
│   └── src/main/java/com/free/page/
├── free-ai/                    # AI 服务（15 个场景，SSE，Mongo 会话 + Plan 草稿）
│   └── src/main/java/com/free/ai/
│       ├── controller/         # /api/ai/config、/chat/stream、/conversations/*
│       ├── client/             # 标准对话接口 WebClient（不引 Spring AI）
│       ├── scene/              # 页面场景 + 结构化场景注册（12 个）
│       ├── prompt/             # prompt 加载 + 历史窗口
│       ├── service/            # SSE 生命周期、配额、会话、结果解析
│       ├── repository/         # Mongo Repository
│       ├── model/              # document / dto / vo
│       └── config/             # AiProperties / WebClient / 索引初始化
├── free-gateway/               # 网关
│   └── src/main/java/com/free/gateway/
└── sql/                        # 初始化脚本（DDL + 种子数据，幂等）
    ├── V1__init_system.sql
    └── V1__init_page.sql
```

free-ai **没有 MySQL/MyBatis**，也不建 SQL：会话与消息只进 Mongo 的 `free_ai` 库，配额与流锁在 Redis。
它不直接读写页面数据——当前 PageSchema 由前端随请求上传，AI 返回的候选 schema 由前端校验后走 free-page 保存。

**每服务包分层**（以 free-page 为例）：

```text
com.free.page
├── PageApplication.java        # @SpringBootApplication + @ComponentScan("com.free.page", "com.free.common")
├── controller/       # REST 层，@Tag + @Operation（Knife4j 中文文档），返回 R<T>
├── service/          # 业务层（+ impl）
├── mapper/           # MyBatis-Plus Mapper（MySQL）
├── repository/       # MongoDB Repository
├── model/
│   ├── entity/       # MySQL 实体（@TableName, @TableLogic）
│   ├── document/     # Mongo 文档（@Document）
│   ├── dto/          # 请求 DTO：CreateDTO + UpdateDTO（extends CreateDTO，仅加 @NotNull id）
│   └── vo/           # 视图对象（@Schema 描述）
├── config/           # 配置类
└── aspect/           # @AuditLog 审计切面
```

### 6.2 开发环境（Docker Compose）

```text
docker-compose.yml
├── mysql     (3306)   # 主库，初始化挂载 sql/ 脚本
├── mongodb   (27017)  # 文档库
├── redis     (6379)   # 缓存
├── nacos     (8848)   # 注册中心+配置中心
├── free-gateway (8080)  # 应用服务（依赖基础设施健康检查通过后启动）
├── free-system   (8081)
├── free-page     (8082)
└── free-ai       (8083)  # 业务服务一律 expose，不发布端口
```

启动方式：

```bash
# 仅启动基础设施（本地开发，IDE 启动应用）
docker compose up -d mysql mongodb redis nacos

# 全部启动（需先 mvn package）
mvn clean package -DskipTests
docker compose up -d --build
```

前端各 app 的 `VITE_BASE_URL` 指向网关 `http://localhost:8080` 即可无缝对接（原 mock 4000 端口作为可切换项保留）。

**Nacos 配置导入**：

- 命名空间：`1406c240-110c-4b5a-834b-91e9d1f18450`（开发环境）
- 配置文件位于 `docs/nacos/`，通过 Nacos 控制台导入（详见 `docs/nacos/README.md`）
- 各服务 `application.yml` 中 `NACOS_NAMESPACE` 环境变量指向该命名空间

**健康检查**：所有服务暴露 `GET /health` 端点，Docker Compose 通过该端点判断服务就绪状态，确保启动顺序正确。

**日志配置**：各服务通过 `logback-spring.xml` 区分环境——开发环境彩色控制台输出，生产/ Docker 环境 JSON 格式输出（便于 ELK/Loki 采集）。

### 6.3 生产环境（Docker Compose 部署，暂不入 K8s）

- Nacos 集群（注册中心 + 配置中心）+ MySQL 主从 + MongoDB 副本集 + Redis 哨兵/集群，均用 Compose 编排（单机/单节点起步，后续可换托管服务）。
- 每服务以 Compose `service` 形式部署，网关通过宿主机端口或前置 Nginx 反向代理暴露 `api.free.example.com`。
- **配置外置**：DB/Redis/Mongo 连接串、JWT 密钥、环境标识全部走 Nacos 配置中心或 `.env` / Compose 环境变量，不进镜像。通过 `NACOS_NAMESPACE` 环境变量区分 dev/stg/prd 命名空间。
- **可观测**：日志走 filebeat → ELK/Loki（JSON 格式）；可选接入 Spring Boot Actuator + Micrometer → Prometheus + Grafana。
- **扩缩容**：free-page（编辑器/渲染器核心）无状态，可多副本；free-system 同理。有状态组件仅 DB/缓存。后续规模增长再演进到 K8s。free-ai 也可多副本，但配额/流锁在 Redis，跨副本有效；其上游模型网关需自行承担并发与配额。
- **SSE 链路**：free-ai 的 `/api/ai/chat/stream` 是长连接（默认 180s，最长 300s）。前置 Nginx / SLB 必须关闭响应缓冲并放大读超时（`proxy_buffering off`、`proxy_read_timeout 300s`、`X-Accel-Buffering: no`），否则前端会收到一次性整包而不是逐 token。网关侧只有 `/api/ai/**` 路由把 `response-timeout` 放宽到 240s，业务服务请求超时 60s；不要把全局超时改短。
- **密钥与数据合规**：`AI_API_KEY` 只通过环境变量/Nacos 注入，不写入镜像、仓库与日志；页面内容会发送到内网 LLM 网关，需确认数据合规要求（详见 `docs/AI与知识域设计文档.md`）。

---

## 7. 开发计划（里程碑）

| 阶段                       | 范围                                                          | 验收                        | 状态 |
| ------------------------ | ----------------------------------------------------------- | ------------------------- | --- |
| **M1 基础设施**              | 父工程 + common + Nacos + gateway（路由/鉴权过滤器）+ Docker Compose 环境 | 网关能路由到空服务，登录接口打通          | ✅ |
| **M2 system 服务**         | 登录/登出/user、用户、角色、菜单、日志、系统设置、看板                               | admin 端登录 + 用户/角色管理全通     | ✅ |
| **M3 page 服务·资源域**       | 页面列表/新建/元数据、模板、模块、数据源、变量、组件、字典、样式集                          | admin/editor 资源管理全通       | ✅ |
| **M4 page 服务·schema 核心** | Mongo schema 存取、发布/下线/回滚/复制、版本快照、预览缓存                       | editor 全流程（编辑→保存→发布）走真实后端 | ✅ |
| **M5 打磨**                | 审计切面全量、权限点收口、接口文档 Knife4j、种子数据幂等                            | 全接口对齐 mock、可演示            | ✅ |
| **M6 部署**                | Docker Compose 生产部署 + 可观测 + 日志配置                     | 生产可用                      | ✅ |
| **M7 令牌续期（F-3）** | access token 缩短至 15min + refresh token（旋转/宽限/复用检测）+ 用户级登出广播 + 网关白名单两处 | 过期不再掉线、登出跨端生效；见 `docs/F3刷新令牌实施方案.md` | 🚧 前端与 mock 已落地，待后端实现 |
| **M8 AI 服务（free-ai）** | 页面生成/修改 + 10 个结构化场景（SSE）+ 会话持久化（Mongo）+ 日配额/单用户 3 并发生成 + 网关路由 | 直连与网关均能流式生成 PageSchema / 场景 JSON；断连/配额/截断/超时行为符合文档 | ✅ 见 `docs/AI与知识域设计文档.md` |

---

## 附录 A：与 mock 的差异 & 前端适配点

| 项           | mock（现状）                           | 正式后端              | 前端影响                |
| ----------- | ---------------------------------- | ----------------- | ------------------- |
| Token       | `base64(username).expiresAt.jti` 伪 token（**已校验过期**，见 `apps/mock-server/utils/auth.ts`） | JWT（HS256）        | 无：仅透传 header        |
| 刷新令牌（F-3）   | `.data/refresh.json` + 串行队列近似原子旋转                      | Redis + Lua/`GETDEL` 原子旋转 | 无：契约一致即可           |
| 密码          | 明文比对                               | BCrypt            | 无                   |
| 持久化         | JSON 文件（.data/）                    | MySQL/Mongo/Redis | 无                   |
| 端口          | 4000                               | 网关 8080           | `VITE_BASE_URL` 切换  |
| 跨库页面 schema | 单 JSON 文件表                         | pg_page + Mongo   | 编辑器 GET 详情返回体拼装保持一致 |
| 审计          | 每变更接口手动 writeLog                   | `@AuditLog` AOP    | 无                   |
| 分页字段        | users 用 rows、pages 用 list          | 对齐现状              | 无                   |

> 落地原则：**接口路径、方法、请求/响应 JSON 结构与 mock 逐一对齐**，前端 `src/api/*` 函数体无需改签名即可切换真实后端（与 CLAUDE.md 约定一致）。

---

## 附录 B：功能模块与接口总览

> 2026-11-10 由原 `功能模块与接口总览.md` 并入本文。依据各服务 `*/controller/*Controller.java` 的
> `@RequestMapping` / `@Get/PostMapping`（2026-11-09 核对）；前端页面映射未逐页核对前端源码，
> 若与前端实际路由不一致以接口为准。字段契约看 `前端对接文档.md` 与 `openapi/free-code-api.json`；
> 跨服务边界见 `../CLAUDE.md`。新增模块时同步更新本附录的两张映射表。

### 1. 服务与模块

30 个业务模块，分属 5 个服务。

| 服务 | 端口 | 模块数 | 职责 |
| --- | --- | --- | --- |
| free-gateway | 8080 | — | 统一入口：有序路由、JWT 鉴权、身份头注入、CORS |
| free-system | 8081 | 8 | 系统域：认证 / 用户 / 角色 / 菜单 / 日志 / 设置 / 看板 |
| free-page | 8082 | 9 | 页面域：页面全生命周期与编辑器资源 |
| free-knowledge | 8084 | 10 | 知识域：文档来源、检索、指标、关联、索引、向量化 |
| free-ai | 8083 | 3 | AI：对话流、会话历史、先规划后生成 |

### 2. free-system（系统域，8081）

| 模块 | 前缀 | 接口 | 说明 |
| --- | --- | --- | --- |
| 认证管理 | `/api/auth` | `POST login`、`POST refresh`、`POST logout`、`GET user`、`POST ticket`、`POST exchange` | 签发 / 验签配套；refresh 原子旋转 + 复用检测；ticket 为跨应用一次性票据（60s，GETDEL） |
| 用户管理 | `/api/users` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete`、`POST reset-password` | 删除 / 停用 / 改角色会提升会话 epoch，旧 refresh token 永久失效 |
| 角色管理 | `/api/roles` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | 角色-菜单 / 权限点关联，权限快照缓存 `sys:perm:{userId}` |
| 菜单管理 | `/api/menus` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | `type` 为 `catalog` / `menu` / `button`，接口兼容旧值 `1` / `2` |
| 操作日志 | `/api/logs` | `POST list` | `@AuditLog` 落 `sys_log`，只覆盖本服务写操作 |
| 系统设置 | `/api/system` | `GET`（读取）、`POST`（更新） | 单例全局配置，`POST` 是更新不是新建 |
| 看板统计 | `/api/dashboard` | `GET stats`、`GET trend`、`POST visit` | 首页统计、访问趋势、访问上报 |
| 内部-用户 | `/internal/users` | `POST names` | 服务间批量查用户名；`X-Internal-Token` 保护，不经网关 |

### 3. free-page（页面域，8082）

| 模块 | 前缀 | 接口 | 说明 |
| --- | --- | --- | --- |
| 页面管理 | `/api/pages` | `POST list`、`POST create`、`GET detail`、`GET bootstrap`、`GET published`、`POST update`、`POST delete`、`POST publish`、`POST offline`、`POST deploy`、`POST restore`、`POST rollback`、`POST copy`、`POST template`、`POST module`、`POST versions` | 版本线 + 环境指针（`pg_page_env`）；Schema JSON 在 Mongo |
| 模板管理 | `/api/templates` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete`、`POST create-page` | 从模板创建页面 |
| 模块管理 | `/api/modules` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | 组织页面与资源 |
| 组件资产管理 | `/api/components` | `GET catalog`、`POST list`、`POST import`、`POST create`、`GET detail`、`POST update`、`POST delete` | 列表支持 `includeContent` / `includeSchema`；`catalog` 供编辑器面板与 AI |
| 数据源管理 | `/api/dataSources` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | `contract` 只在详情返回 |
| 变量管理 | `/api/variables` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | 全局变量，含环境值 |
| 字典管理 | `/api/dicts` | `POST list`、`POST create`、`GET detail`、`POST update`、`POST delete` | 列表支持 `dictType`（`code` 为别名） |
| 样式集管理 | `/api/styleSets` | `POST list`、`POST create`、`POST detail`、`POST update`、`POST delete` | 设计 Token；详情走 POST |
| Demo | `/api/demo` | 演示数据 | 网关白名单，匿名可访问 |

**页面状态机**：`draft` → `publish`（建版本 + 部署到环境）→ `offline`（摘环境指针）；
`deploy` 只改指针不建版本；`rollback` 回退到指定版本；`published?env=dev|test|pre|prod` 读取对应环境内容。

### 4. free-knowledge（知识域，8084）

| 模块 | 前缀 | 接口 | 说明 |
| --- | --- | --- | --- |
| 知识文档 | `/api/knowledge/documents` | `POST list`、`POST upload`（multipart）、`POST import`、`POST confluence/import`、`POST confluence/sync`、`GET confluence/status`、`GET detail`、`GET content`、`POST chunks`、`POST versions`、`POST update`、`POST delete`、`POST reindex` | 解析器 SPI；`content` 返回指定版本的规范 Markdown 全文 |
| 需求文档 | `/api/knowledge/requirements` | `POST list` | 等价 `docType=requirement` 的文档列表 |
| 知识检索 | `/api/knowledge/search` | `POST search` | `keyword`（ngram FULLTEXT）与 `hybrid`（关键词 + 向量 RRF）；向量不可用自动降级 |
| 知识指标 | `/api/knowledge/metrics` | `POST list`、`POST create`、`POST update`、`GET detail`、`POST delete`、`POST suggestions/list|create|batch-create|ignore|delete|batch-delete|rebuild` | 指标定义；待建候选从文档自动抽取，支持批量创建与移除 |
| 知识关联 | `/api/knowledge/links` | `POST data-source`、`POST page`、`POST metric`、`POST metric/batch`、`POST list`、`POST delete` | `body.action = bind / unbind / list`，缺省 bind；`metric/batch` 批量绑定文档与指标 |
| 页面知识索引 | `/api/knowledge/page-index` | `POST list`、`GET detail`、`POST rebuild` | 从 PageSchema 派生摘要，发布回调已接线 |
| 组件能力 | `/api/knowledge/components` | `POST list`、`GET detail`、`POST sync` | 从 free-page 同步已发布组件并派生契约 |
| 知识向量 | `/api/knowledge/embedding` | `GET status`、`POST probe`、`POST rebuild` | embedding + Qdrant 派生索引；未启用时检索退回 keyword |
| 知识任务 | `/api/knowledge/jobs` | `POST list`、`GET detail` | 导入 / 重建 / 向量化 / 索引任务记录 |
| 内部接口 | `/internal/knowledge` | `POST pages/index`、`POST retrieve` | `X-Internal-Token` 保护；供 free-page 发布回调与 free-ai 取引用 |

**文档来源**：手动 Markdown / 文件上传（MD、TXT、PDF、DOCX）/ Confluence 单页与空间同步，
全部先转规范 Markdown，再走同一套切块、hash、Mongo、向量化链路。

### 5. free-ai（AI 服务，8083）

| 模块 | 前缀 | 接口 | 说明 |
| --- | --- | --- | --- |
| AI 助手 | `/api/ai` | `GET config`、`POST chat/stream`（SSE） | 场景清单 / 模型 / 流式节奏参数；生成与结构化输出 |
| AI 会话 | `/api/ai/conversations` | `POST list`、`GET detail`、`POST rename`、`POST delete` | Mongo `ai_conversations` / `ai_messages`，按 userId 隔离 |
| AI 页面规划 | `/api/ai/page` | `POST plan`、`POST plan/confirm`、`POST plan/reject`、`POST generate`（SSE） | Plan 草稿（TTL 7 天）→ 确认 → 生成整页 → 校验 + 自动修复 |

**15 个已注册场景**

| 分组 | 场景 code | 用途 |
| --- | --- | --- |
| 页面 | `page_generate` | 按需求生成整页 PageSchema（要求 `context.pageSchema` 之一） |
| 页面 | `page_modify` | 在现有 PageSchema 上修改 |
| 规划 | `page_plan` | 产出 `{summary,sections,risks,openQuestions,citations,confidence}`；支持再规划 |
| 规划 | `page_generate_from_plan` | 按已确认 Plan 生成整页 |
| 规划 | `page_repair` | 校验失败后的自动修复，仅后端调用 |
| 结构化 | `api_generate` | 接口定义 |
| 结构化 | `structure_generate` | 数据结构 |
| 结构化 | `mock_generate` | Mock 数据（可能是数组） |
| 结构化 | `contract_generate` | 数据源契约 |
| 结构化 | `copy_generate` | 页面文案 |
| 结构化 | `action_generate` | 交互动作 |
| 结构化 | `variable_generate` | 变量定义 |
| 结构化 | `dict_generate` | 字典项 |
| 结构化 | `page_diagnose` | 页面诊断 |
| 结构化 | `style_generate` | 样式 |

### 6. free-gateway（网关，8080）

| 能力 | 说明 |
| --- | --- |
| 路由 | `/api/auth|users|roles|menus|logs|system|dashboard` → free-system；`/api/pages|templates|modules|dataSources|variables|components|dicts|styleSets|demo` → free-page；`/api/knowledge` → free-knowledge；`/api/ai` → free-ai |
| 鉴权 | 白名单放行 + `Authorization: Bearer` 验签 + Redis jti 黑名单；剥离入站伪造头后注入 `X-User-Id` / `X-Username` / `X-Token-Jti` |
| 白名单 | 登录 / 刷新 / 登出 / 票据兑换 / demo / `GET /api/pages/published`（精确匹配） |
| 其它 | CORS（`CORS_ALLOWED_ORIGINS`）、`/health`、AI 路由响应超时放宽到 240s |

### 7. 前端页面 → 后端模块映射

> 管理端（admin）与编辑器（editor）分属两个前端应用；下表按功能页组织。

#### 7.1 管理端

| 前端页面 / 功能 | 调用模块 |
| --- | --- |
| 登录页 | `/api/auth/login`、`/api/auth/refresh`、`/api/auth/logout`、`/api/auth/exchange`（跨应用票据） |
| 首页 / 工作台 | `/api/dashboard/stats`、`/api/dashboard/trend`、`/api/dashboard/visit`、`/api/logs/list` |
| 页面管理（列表 / 新建 / 编辑 / 发布 / 下线 / 回滚 / 复制） | `/api/pages/*`，环境版本读 `/api/pages/list` 的 `envs` |
| 页面预览（多环境） | `GET /api/pages/published?env=dev|test|pre|prod` |
| 模板管理 | `/api/templates/*`、`/api/templates/create-page` |
| 模块管理 | `/api/modules/*` |
| 组件管理（列表 / 新建 / 编辑 / 批量导入 / 详情） | `/api/components/list|catalog|import|create|update|detail|delete` |
| 数据源管理 | `/api/dataSources/*`（契约在详情返回） |
| 变量管理 | `/api/variables/*` |
| 字典管理 | `/api/dicts/*` |
| 样式集管理 | `/api/styleSets/*` |
| 用户管理 | `/api/users/*`、`/api/users/reset-password` |
| 角色管理 | `/api/roles/*` |
| 菜单管理 | `/api/menus/*` |
| 操作日志 | `/api/logs/list` |
| 系统设置 | `GET /api/system`、`POST /api/system` |
| 知识库 · 文档 | `/api/knowledge/documents/*`（含 upload、confluence/import|sync|status） |
| 知识库 · 需求 | `/api/knowledge/requirements/list` |
| 知识库 · 检索 | `/api/knowledge/search`（`mode=keyword|hybrid`） |
| 知识库 · 指标 | `/api/knowledge/metrics/*`、`/api/knowledge/metrics/suggestions/*`、`/api/knowledge/links/data-source` |
| 知识库 · 关联 | `/api/knowledge/links/*`、`/api/knowledge/links/list` |
| 知识库 · 任务 | `/api/knowledge/jobs/list`、`/api/knowledge/jobs/detail` |
| 知识库 · 页面索引 | `/api/knowledge/page-index/*` |
| 组件能力 / 目录 | `/api/knowledge/components/*` |
| 向量运维（可选） | `/api/knowledge/embedding/status|probe|rebuild` |
| AI 会话历史 | `/api/ai/conversations/*` |

#### 7.2 编辑器

| 编辑器能力 | 调用模块 |
| --- | --- |
| 打开编辑器（一次拿齐页面 + 组件 + 数据源 + 字典 + 变量 + 样式集 + 系统设置） | `GET /api/pages/bootstrap` |
| 加载 / 保存页面 | `GET /api/pages/detail?id=`、`POST /api/pages/update` |
| 组件面板 | `bootstrap.components` 或 `GET /api/components/catalog` |
| 发布 / 部署 / 下线 | `POST /api/pages/publish|deploy|offline`（带 `env`） |
| 版本管理与回滚 | `POST /api/pages/versions`、`POST /api/pages/rollback` |
| AI 助手（流式） | `GET /api/ai/config`、`POST /api/ai/chat/stream` |
| AI 先规划后生成 | `POST /api/ai/page/plan` → `plan/confirm`（或 `plan/reject`）→ `page/generate` |
| 补充信息后重新规划 | `POST /api/ai/page/plan` 带 `planId` + `answers` / `feedback` |
| 运行态页面渲染 | `GET /api/pages/published?env=` |

#### 7.3 管理端 ↔ 编辑器 ↔ 知识域的协作链路

```
需求文档（知识库上传 / Confluence 同步）
        │ 切块 + 向量化
        ▼
知识检索（keyword / hybrid）─── 指标、页面、数据源关联
        │
        ▼
free-ai：page/plan（带 citations）→ 人工确认 / 补充信息 → page/generate
        │ 结构 + 引用校验，失败自动 page_repair
        ▼
编辑器：应用 / 微调 PageSchema → 保存 → 发布到 dev/test/pre/prod
        │
        ▼
free-page 发布回调 → free-knowledge page-index/rebuild（fail-open）
```
