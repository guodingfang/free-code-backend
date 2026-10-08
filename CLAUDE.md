# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 项目概览

低代码页面搭建平台的后端服务（前端仓库同名 `free-code`，Vue3 + TS 的 pnpm/turborepo monorepo），
用于替代原先前端仓库里 `apps/mock-server` 的 Nitro mock（端口 4000）。

前端产出「PageSchema JSON（elements 树 + elementsMap + 配置）」，本服务负责管理端 + 编辑器所需的
资源管理 API（页面 / 模板 / 模块 / 组件 / 数据源 / 字典 / 用户 / 角色 / 菜单 / 日志 / 设置 / 看板）。

**核心契约目标：全部 `/api/*` 路径、方法、请求/响应体与 mock 保持一致，前端只改 baseURL 即可切换。**

### 真实技术栈（以此为准）

| 项 | 值 |
| --- | --- |
| 语言 | Java 17 |
| 框架 | Spring Boot **3.2.6**（`spring-boot-starter-parent`） |
| 微服务 | Spring Cloud 2023.0.2 + Spring Cloud Alibaba 2023.0.1.2（Nacos） |
| 包根 | **`com.free.*`**（`com.free.common` / `com.free.system` / `com.free.page` / `com.free.gateway`） |
| ORM | MyBatis-Plus 3.5.5（`mybatis-plus-spring-boot3-starter`） |
| 文档库 | Spring Data MongoDB |
| 缓存 | Spring Data Redis |
| JWT | java-jwt (auth0) 4.4.0，HS256 |
| 接口文档 | Knife4j 4.4.0（OpenAPI3 / springdoc，jakarta 版） |
| 构建 | Maven 多模块父子工程（`com.free:free-code`，packaging=pom） |

> 历史遗留：仓库里曾有一个 `com.fx.freecode.FreeCodeApplication`（Spring Boot 2.6.13 时代的单体骨架），
> 已被删除（git status 中显示为 `AD`）。**不要按 `com.fx.freecode` 或 Spring Boot 2.6.13 建任何东西。**

## 构建与运行

```bash
# 全量构建（repackage 未被 skip，会打出可运行 fat jar 到各模块 target/）
mvn clean package

# 跳过测试构建（推荐，本仓暂无测试）
mvn clean package -DskipTests

# 单模块构建
mvn -pl free-page -am clean package

# 本地运行单个服务（注意端口：gateway=8080 / system=8081 / page=8082）
mvn -pl free-system spring-boot:run

# 测试（当前仓库 src/test 下没有任何测试文件，这条命令目前是空跑）
mvn test
mvn test -Dtest=ClassName            # 单个测试类（前提是先补测试）
mvn test -Dtest=ClassName#methodName # 单个测试方法
```

### Docker Compose

```bash
# 只起基础设施，应用在 IDE 里跑（本地开发的标准姿势）
docker compose up -d mysql mongodb redis nacos

# 全量起（需先 mvn clean package -DskipTests）
docker compose up -d --build
```

基础设施端口：MySQL 3306、MongoDB 27017、Redis 6379、Nacos 8848（含 9848/9849 客户端口）。
`sql/` 目录挂载到 MySQL 的 `docker-entrypoint-initdb.d`，`V1__init_system.sql` / `V1__init_page.sql`
建两个库 `free_system` / `free_page` 并播种数据（幂等）。

**重要**：compose 里 free-system / free-page 只用 `expose` 而**不是** `ports` —— 它们只能被网关经
compose 内部网络访问。这不是疏漏，见下方「安全边界」。

### 健康检查与配置

- 每个服务都暴露 `GET /health`（`free-common` 的 `HealthController` 自动继承），compose 用它判就绪。
- 配置走 Nacos，命名空间默认 `1406c240-110c-4b5a-834b-91e9d1f18450`（环境变量 `NACOS_NAMESPACE` 切换）。
  配置文件在 `docs/nacos/`，需手动导入 Nacos 控制台。`docs/openapi/` 放导出的聚合 OpenAPI 文档。
- 日志：`logback-spring.xml` 按 `springProfile` 区分 —— `default,dev` 彩色控制台，`prod,docker` JSON。

## 模块架构

```
free-code (pom)
├── free-common    公共库：R / PageResult / BusinessException / GlobalExceptionHandler /
│                  ResultCode / BaseEntity / JacksonConfig / WebMvcConfig /
│                  UserContext + UserContextInterceptor / @RequirePerm + RequirePermAspect /
│                  HealthController / IdDTO。被 free-system、free-page 依赖。
├── free-gateway   网关（WebFlux 响应式）：路由 + 统一 JWT 鉴权 + CORS。不依赖 free-common。
├── free-system    系统域（8081）：认证 / 用户 / 角色 / 菜单 / 日志 / 系统设置 / 看板。MySQL + Redis。
└── free-page      页面域（8082）：页面 / 模板 / 模块 / 组件 / 组件配置 / 数据源 / 字典 / 样式集 / 变量。
                   MySQL（元数据）+ MongoDB（Schema JSON）+ Redis。
```

三个业务服务**互不调用、不共享表**（跨服务调用走 OpenFeign 是预留，目前没有 Feign 代码）。
`free-system` / `free-page` 的启动类都带：

```java
@ComponentScan(basePackages = {"com.free.<svc>", "com.free.common"})
@MapperScan("com.free.<svc>.mapper")
```

`free-common` 里是 servlet 栈的 Bean（`WebMvcConfigurer`、`@RestControllerAdvice`），
靠上面的 `@ComponentScan` 被业务服务装配；**网关是 WebFlux，绝不能依赖 free-common**。

### 每服务包结构（以 free-page 为例）

```
com.free.page
├── PageApplication.java
├── controller/    REST 层：@Tag + @Operation（Knife4j 中文文档），一律返回 R<T>
├── service/ (+impl)
├── mapper/        MyBatis-Plus（MySQL）
├── repository/    Spring Data MongoDB Repository
├── model/entity/  MySQL 实体（@TableName / @TableLogic）
├── model/document/Mongo 文档（@Document）
├── model/dto/     请求 DTO（CreateDTO + UpdateDTO extends CreateDTO，后者只多 @NotNull id）
├── model/vo/      视图对象
└── config/        配置类（MybatisPlusConfig：分页插件 + 自动填充）
```

## 请求链路与鉴权（跨多个文件才看得懂，重点）

```
浏览器 → free-gateway:8080
  ① AuthGlobalFilter（order = -100，GlobalFilter）
     ├ 白名单直接放行
     └ 否则校验 Authorization: Bearer <JWT>（签名+有效期）→ 查 Redis 黑名单 auth:token:blacklist:{jti}
        → 剥离入站同名头后注入 X-User-Id / X-Username / X-Token-Jti
  ② RouteConfig 有序路由表 → lb://free-system 或 lb://free-page
  ══ 内部网络 ══
  ③ UserContextInterceptor（MVC 拦截器，只对 /api/**）
     → 读 X-* 头 → UserContext（ThreadLocal），afterCompletion 清理
  ④ Controller（可用 @RequirePerm("xxx")）→ Service → Mapper / Repository
```

- **鉴权只发生在网关**。业务服务本身不做 JWT 校验，完全信任 `X-User-Id` 等请求头 —— 这正是
  compose 里业务服务不发布端口的原因：一旦发布，外部即可伪造 `X-User-Id` 冒充任意用户。
  新增对外暴露方式时务必保持这条边界。
- 白名单（网关 `WHITE_LIST`）：`/api/auth/login`、`/api/auth/refresh`、`/api/auth/logout`、
  `/api/auth/exchange`、`/api/demo`、`/api/demo/**`。
- `JWT.SECRET` 必须**网关与 free-system 一致**（前者验签、后者签发）。本地默认值
  `free-code-default-secret-key-2024`，compose 里用 `JWT_SECRET` 环境变量注入另一个默认值 —— 两处
  默认值不同，跨环境联调时不要混用。
- free-system 令牌参数：access `expire-seconds: 900`，refresh `refresh-expire-seconds: 604800`。
  refresh 走「旋转 + 复用检测」（`auth:refresh:family:revoked:{familyId}`）与用户级登出广播
  （`auth:session:epoch:{userId}`），细节见 `AuthServiceImpl` 与设计文档 §5。

### 网关路由表（`RouteConfig`，顺序即优先级，精确路径在前）

`/api/auth|users|roles|menus|logs|system|dashboard/**` → free-system；
`/api/pages|templates|modules|dataSources|variables|components|component-configs|dicts|styleSets/**` → free-page；
`/api/demo` → free-page（白名单）。

⚠️ **反向约束**：不要把路由写成 `/api/system/** → free-system` + `/api/** → free-page` 的兜底式。
`/api/users`、`/api/roles` 等并不在 `/api/system/**` 下，会被错误兜底到 free-page。
所有路由目前只有 `f.stripPrefix(0)`，**没有挂 `requestRateLimiter`，也无限流 / IP 黑名单**。

## API 约定（前端契约，改动即破坏联调）

- **只用 GET 和 POST**，不用 PUT / DELETE / PATCH，且**路径上不携带任何参数**。
  - `POST /api/xxx/list` —— 所有列表查询，分页 / 筛选条件放**请求体**（如 `PageListDTO`）。
  - `GET /api/xxx/detail?id=1` —— 按 ID 取单条详情，id 走 **query param**。
  - `POST /api/xxx/update` / `delete` / `<action>` —— 写操作与业务动作（`publish`/`offline`/`rollback`/
    `copy`/`template`/`module`/`reset-password` 等），id 与参数一律在**请求体**（如 `PageActionDTO`）。
  - 少数单例 / 计算型读取保持 GET（`GET /api/auth/user`、`GET /api/system`、`GET /api/dashboard/*`）。
- **统一响应** `R<T> = { code, data, message }`（`free-common` 的 `R.ok()` / `R.fail()`）。
- **HTTP 状态码恒为 200**，业务成败看 `code` —— `GlobalExceptionHandler` 每个 handler 都标了
  `@ResponseStatus(HttpStatus.OK)`，网关 `AuthGlobalFilter` 返回 401 语义时实际写的是 200。
  前端**必须读 body 里的 code**，不要读状态码。
- 业务码（`ResultCode`）：0 成功 / 1001 参数失败 / 1002 未认证 / 1003 无权限 / 1100 不存在 /
  1101 已存在 / 1102 存在关联引用 / 1200 业务校验失败 / 5000 服务端异常。
- ⚠️ **1002 是双语义的**：`/api/auth/exchange` 失败 = 兑换失败（前端**绝不能**触发刷新，应照常启动）；
  其他接口 1002 = access token 过期（前端应刷新令牌并重放）；`/api/auth/refresh` 自身失败 = 清凭据登出。
  所以前端分流依据是**请求 URL 排除名单**，不是 code 本身。`/api/auth/exchange` 失败只返回同一句文案
  （票据不存在/已用过/已过期不区分），避免被探测。
- 字段命名与前端 `packages/types`、mock 返回一致（驼峰）。分页响应 `{ list/rows, total }`。

## 数据层约定

- **雪花 ID**：MyBatis-Plus `id-type: assign_id`，跨服务统一。
- **软删除**：全局 `logic-delete-field: deleted`（0 正常 / 1 已删），所有删除默认软删。
  列表默认过滤已删项，查回收站传 `deleted: 1`。
  ⚠️ 查回收站时 `@TableLogic` 会强制追加 `deleted = 0`，用 wrapper 再拼 `deleted = 1` 只会恒空 ——
  必须走自定义 SQL（见 `PgPageMapper.selectDeletedPage` 的注释）。
- **存储分工**：结构化元数据进 MySQL（`pg_page`、`sys_user`…）；页面 / 模板 / 组件的
  大 JSON Schema 进 MongoDB（`page_schemas`、`page_schema_versions`、`template_schemas`、
  `component_contents`），Mongo 库名同为 `free_page`。
- **Jackson**：`JacksonConfig` 只把包装类型 `Long` 序列化成字符串（防雪花 id 超 JS 安全整数精度丢失）。
  **不要注册 `Long.TYPE`** —— 那会把 `PageResult.total`、`LoginVO.expiresIn` 这类本应是数值的字段
  变成 JSON 字符串，前端算术运算会算错。
- 自动填充 `createdAt` / `updatedAt`，见各服务 `MybatisPlusConfig` 的 `MetaObjectHandler`。

## Redis Key（设计文档 §3.4）

`auth:token:blacklist:{jti}`、`auth:refresh:{sha256(rt)}`、`auth:refresh:family:revoked:{familyId}`、
`auth:session:epoch:{userId}`、`auth:ticket:{ticket}`（60s，跨应用一次性登录票据，兑换即 GETDEL）、
`sys:perm:{userId}`（逗号分隔权限码，2h）、`sys:dict:{dictType}`、
`page:schema:published:{pageId}`（**规划中，代码里尚未实现**）、`sys:settings`。

## 尚未接线的脚手架（别误以为已完成）

- **`@RequirePerm` 全仓零使用**。注解 + `RequirePermAspect`（读 `sys:perm:{userId}` 校验权限码，
  `*` 表示 admin 全量）已就绪，但没有任何 Controller 标注它 —— 目前接口只靠「网关鉴权 + 登录态」保护，
  **没有细粒度权限校验**。
- **`@AuditLog` 全仓零使用**。`AuditAspect`（SpEL 解析 targetId，落 `sys_log`）在 free-system 里就绪，
  但没有方法标注它，写操作目前不产生审计日志。`AuditAspect` 只存在于 free-system，free-page 无审计。
- **渲染缓存 / 页面热缓存 / 网关限流均未实现**（见 `docs/并发安全与分布式锁设计文档.md` §3.5 埋坑清单）。
- **并发控制尚未落地**：全仓无 Redisson、无 `tryLock`、无 `setIfAbsent`、无 `synchronized`。
  该文档的核心结论是：绝大多数「并发问题」**不该用分布式锁解**（该用单命令原子化 / 唯一索引 / 乐观锁），
  真正需要分布式锁的只有 2 项，且都在 free-page。`MybatisPlusConfig` 里**没有注册
  `OptimisticLockerInnerInterceptor`** —— 页面保存的乐观锁是待办。动手加锁前先读那份文档。

## 安全边界（改动前务必确认）

- 业务服务**不得发布端口到宿主机**（compose 用 `expose`）。发布即等于开放 `X-User-Id` 伪造入口。
- 网关 CORS 由 `cors.allowed-origins` 控制，默认 `*`（**开发期妥协**）。生产必须改为显式域名列表
  （只改 `CORS_ALLOWED_ORIGINS` 环境变量即可，不用改代码）。CORS 拒绝的表现是 **403 + 空 body + 无日志**，
  排障时别误判成业务 403。
- `jwt.secret` 的默认值是刻意保留的开发期妥协，**上生产前必须通过环境变量收紧**。

## 设计文档

`docs/` 下有三份权威文档，代码与文档冲突时以**代码**为准，但改动方向应以文档为参考：

- `SpringCloud后端服务设计文档.md` —— 架构、21 张表 / 集合、API 契约（§4）、认证（§5）、部署（§6）。
- `并发安全与分布式锁设计文档.md` —— 并发问题分类与「何时该/不该用分布式锁」，动手改并发前必读。
- `Dubbo示例与选型说明.md` —— Dubbo 选型说明。
