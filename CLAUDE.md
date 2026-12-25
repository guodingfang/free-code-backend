# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## 项目概览

低代码页面搭建平台的后端服务（前端仓库同名 `free-code`，Vue3 + TS 的 pnpm/turborepo monorepo），
用于替代原先前端仓库里 `apps/mock-server` 的 Nitro mock（端口 4000）。

前端产出「PageSchema JSON（elements 树 + elementsMap + 配置）」，本服务负责管理端 + 编辑器所需的
资源管理 API（页面 / 模板 / 模块 / 组件 / 数据源 / 字典 / 用户 / 角色 / 菜单 / 日志 / 设置 / 看板），
以及编辑器内的 AI 能力（`free-ai`，SSE 流式）：页面生成/修改 + 10 个结构化场景
（接口 / 结构 / Mock / 契约 / 文案 / 动作 / 变量 / 字典 / 诊断 / 样式）。
另外提供知识域（`free-knowledge`）：需求文档导入 / 切块 / 关键词检索、指标与数据源绑定、
文档与页面/指标关联、页面逻辑索引、组件能力目录，作为后续「先规划后生成」的事实层。

**核心契约目标：全部 `/api/*` 路径、方法、请求/响应体与 mock 保持一致，前端只改 baseURL 即可切换。**

### 真实技术栈（以此为准）

| 项 | 值 |
| --- | --- |
| 语言 | Java 17 |
| 框架 | Spring Boot **3.2.6**（`spring-boot-starter-parent`） |
| 微服务 | Spring Cloud 2023.0.2 + Spring Cloud Alibaba 2023.0.1.2（Nacos） |
| 包根 | **`com.free.*`**（`com.free.common` / `com.free.system` / `com.free.page` / `com.free.knowledge` / `com.free.ai` / `com.free.gateway`） |
| ORM | MyBatis-Plus 3.5.5（`mybatis-plus-spring-boot3-starter`） |
| 文档库 | Spring Data MongoDB |
| 缓存 | Spring Data Redis |
| JWT | java-jwt (auth0) 4.4.0，HS256 |
| 接口文档 | Knife4j 4.4.0（OpenAPI3 / springdoc，jakarta 版） |
| 构建 | Maven 多模块父子工程（`com.free:free-code`，packaging=pom） |

> 历史遗留：`com.fx.freecode.FreeCodeApplication`（Spring Boot 2.6.13 单体骨架）已删除，
> **不要按 `com.fx.freecode` 或 2.6.13 建任何东西**。

## 构建与运行

```bash
# 全量构建（repackage 未被 skip，会打出可运行 fat jar 到各模块 target/）
mvn clean package

# 跳过测试构建（推荐：全量 652 个测试约 1 分钟）
mvn clean package -DskipTests

# 单模块构建
mvn -pl free-page -am clean package

# ⚠️ Windows 上重新打包**必须先在跑着的服务之外做**：jar 被 java 进程占用时
#    spring-boot repackage 会失败，并把 target 里的 jar 打回「无主清单」的薄 jar，
#    下次 `java -jar` 直接报「jar 中没有主清单属性」。正确顺序：停服务 → package → 起服务。
$c = Get-NetTCPConnection -State Listen -LocalPort 8083 -ErrorAction SilentlyContinue
if ($c) { Stop-Process -Id $c.OwningProcess -Force; Start-Sleep 3 }
mvn -o -B -pl free-ai -am -DskipTests package
.\scripts\run-free-ai.ps1 -Background    # 从 .env 加载 AI_API_KEY / KNOWLEDGE_INTERNAL_TOKEN 后启动

# 本地运行单个服务（注意端口：gateway=8080 / system=8081 / page=8082 / ai=8083 / knowledge=8084）
mvn -pl free-system spring-boot:run

# free-ai 的上游密钥：优先级 AI_API_KEY 环境变量 > 配置里的开发默认值（见「AI（free-ai）要点」）
AI_API_KEY=... mvn -pl free-ai spring-boot:run

# 测试（共 652 个：free-ai 277 / free-knowledge 339 / free-system 19 / free-page 12 / free-common 5；均为单元测试，不依赖外部服务）
mvn test
mvn -pl free-ai test                   # 只跑 AI 模块（含 -am 可连带编译 common）
mvn test -Dtest=ClassName            # 单个测试类
mvn test -Dtest=ClassName#methodName # 单个测试方法
```

### 本地一键启动（`scripts/run-dev.ps1`）

```powershell
pwsh -File scripts/run-dev.ps1                       # 起 5 个服务（先 mvn -DskipTests package）
pwsh -File scripts/run-dev.ps1 -Only system,page     # 只起指定服务
```

⚠️ `knowledge.embedding.enabled` 默认 `false`、`base-url` 为空，Nacos 里也只导入了 `free-ai.yml`
（没有 `free-knowledge.yml`），所以向量开关**靠环境变量或本地 `.env`** 打开。漏了就会看到
「向量运维页面：模型 BAAI/bge-m3、维度 —、返回 embedding 未启用」，`embedding/rebuild` 直接报
「embedding 未启用或未配置 base-url」。

**2026-12-25 起**：各服务 `application.yml` 用 `spring.config.import` 自动读仓库根的 `.env`
与 `.env.local`（优先级：系统环境变量 > `.env.local` > `.env` > `application.yml`），
所以 **IDE（OpenIDEA）直接 Run 启动类也会拿到这组变量**，不再必须用脚本注入。`.env` 是 compose
与宿主机共用的（`ollama:11434` / `qdrant:6333` 是容器内主机名）；宿主机直跑时用 `.env.local`
覆盖成 localhost（该文件已被 `.env.*` 忽略，本机已建）。
为什么放 `application.yml` 而不是公共模块的 `EnvironmentPostProcessor`：OpenIDEA 只按被启动模块
构建（`-pl com.free:free-knowledge`），只拷贝该模块的 resources，`free-common` 里的新类/新资源
不会被重编，放在公共模块里对 IDE 启动不生效。脚本仍会带上这组变量：

```text
KNOWLEDGE_EMBEDDING_ENABLED=true   KNOWLEDGE_EMBEDDING_BASE_URL=http://localhost:11434/v1
KNOWLEDGE_EMBEDDING_MODEL=bge-m3   KNOWLEDGE_EMBEDDING_DIM=1024
KNOWLEDGE_EMBEDDING_BATCH_SIZE=4   KNOWLEDGE_EMBEDDING_READ_TIMEOUT=120s
QDRANT_ENABLED=true                QDRANT_URL=http://localhost:6333
QDRANT_API_KEY=free-code-qdrant-dev
```

**模型名必须是 `bge-m3`**（`.env` 里已是；如没有 `.env`，在 `.env.local` 补上），
Ollama 对 `BAAI/bge-m3` 返回 404（`application.yml` 的默认值面向 OpenAI 兼容云服务，不是 Ollama）。
`embedding/status` 里 `enabled/configured` 为 true 且 `chunkTotal == embedded` 才算真的通了。

### Docker Compose

```bash
# 只起基础设施，应用在 IDE 里跑（本地开发的标准姿势）
docker compose up -d mysql mongodb redis nacos

# P1 向量检索需要 Qdrant 时再单独起（仅 expose 6333，不发布宿主机端口）
docker compose up -d qdrant
# ⚠️ IDE 里跑的 free-knowledge 无法直连 compose 内的 qdrant（没有宿主机端口）：
#    要么用 compose 起 free-knowledge，要么临时 `docker run -p 6333:6333 qdrant/qdrant`
#    并把 QDRANT_URL 指向 http://localhost:6333；仅启动容器不够，还需 QDRANT_ENABLED=true。
# ⚠️ Qdrant 1.12 中「设置但为空」的 API key 会开启鉴权且空 key 永远对不上，
#    compose 因此用开发默认 key free-code-qdrant-dev（qdrant 与 free-knowledge 两侧一致），
#    生产必须用 QDRANT_API_KEY 覆盖。

# P1 方案A：本地 embedding（Ollama + bge-m3，仅 expose 11434）
docker compose up -d ollama
# 首次需进容器拉取模型（约 1.2GB），拉完后重启不会重复下载：
docker exec free-ollama ollama pull bge-m3
# ⚠️ IDE 里跑 free-knowledge 需 override 把 11434/6333 映射到 127.0.0.1 + 上面那组 KNOWLEDGE_*/QDRANT_* 变量；
#    compose 内则用默认 http://ollama:11434/v1 与 http://qdrant:6333。

# 全量起（需先 mvn clean package -DskipTests）
docker compose up -d --build
```

基础设施端口：MySQL 3306、MongoDB 27017、Redis 6379、Nacos 8848（含 9848/9849 客户端口）、
Qdrant 6333（P1 派生索引，仅 compose 内部网络，不发布宿主机）、
Ollama 11434（P1 本地 embedding，仅 compose 内部网络；IDE 联调由 override 映射到 127.0.0.1）。
`sql/` 目录挂载到 MySQL 的 `docker-entrypoint-initdb.d`，`V1__init_system.sql` / `V1__init_page.sql`
建两个库 `free_system` / `free_page` 并播种数据（幂等）；`V8__init_knowledge.sql` 建 `free_knowledge`
（10 张表 + ngram FULLTEXT，无种子数据）。
**注意**：初始化脚本只在 MySQL 数据卷为空的首次启动执行；已有卷的库需手工执行新增脚本
（如 `docker exec -i free-mysql mysql -uroot -proot < sql/V8__init_knowledge.sql`）。
`sql/V12__document_source.sql` 给 `rq_document` 增加来源追踪列
（`source_ref` / `source_space` / `source_version`）与两个索引。
⚠️ **初始化脚本按文件名字典序执行**：`V10` / `V11` / `V12` 都排在 `V1__*` **之前**
（字符 `0`/`1`/`2` < `_`）。因此这三个脚本必须先判断目标表是否存在、不存在就整段跳过；
同时它们的效果已直接写进 `V1__init_page.sql`（三个函数唯一索引）与 `V1__init_system.sql`
（`sys_menu.type` 为 VARCHAR 枚举 + catalog 种子），全新数据卷不依赖 V10/V11 也能建出最终结构。
V12 的全新数据卷效果由 `V8` 建表语句包含。已有数据卷仍按需手工执行 V10/V11/V12。
该顺序已用**空数据卷** MySQL 8.0 容器实测：`sql/` 挂到 `docker-entrypoint-initdb.d` 后
27 个脚本全部执行、零 ERROR（2026-11-25）。⚠️ 早期这句写的是「V10→V11→V12→V1→…→V9 无报错」，
那只是手工挑了几步，真实全量执行会在 `V13__metric_link_auto.sql` 就中止 —— 详见下条。

⚠️ **排名在前（`V1*` 之前）的脚本必须自带库上下文与表/列存在性守卫**，
因为 docker-entrypoint 执行时既没有默认库、目标表也还没建出来，
而 `mysql` 批处理**遇错即停**，一个 1146/1046 就会让整个初始化中断。已修的具体几处：
`V13__metric_link_auto`（只查列不查表）、`V13__page_acl` / `V15` / `V17`（无 `USE`）、
`V14__button_permissions` / `V16`（无 `USE` + 目标表在 `V1__init_system`）、
`V22__tabs_child_types`（`child_types` 列由 `V6` 才 ADD）、
`V24`（`pg_component.icon` 由 `V7` 才 ADD，只判表会 1054）。
守卫写法照 `V12`：`SET @x := (SELECT COUNT(*) FROM information_schema…)` + `PREPARE … IF(…,'DO 0')`。

⚠️ **含中文的脚本第一句必须是 `SET NAMES utf8mb4;`**：容器内 mysql 客户端
`character_set_client` 默认是 **latin1**（服务端是 utf8mb4），而 entrypoint 不带
`--default-character-set`，于是脚本里的 UTF-8 中文字节被当 latin1 再转 utf8mb4 →
**双重编码乱码**（`é¡µé¢çŽ¯å¢ƒ…`）。库里表/字段注释一开始就是乱码，根因正是这条：
真正建表的是 `V4`(pg_page_env) / `V14__metric_suggestion` / `V12`(source_ref) / `V7`(icon)
这些当时没有 `SET NAMES` 的脚本，而 `V8` 里的 `CREATE TABLE IF NOT EXISTS` 被空操作跳过。
手工执行时也应带 `mysql --default-character-set=utf8mb4`。
测试实体中文可参考 `V16` 的写法：用 `CONVERT(0xE696B0… USING utf8mb4)` 直接给字节，完全不依赖字符集。

**重要**：compose 里 free-system / free-page / free-knowledge / free-ai 只用 `expose` 而**不是** `ports` ——
它们只能被网关经 compose 内部网络访问。这不是疏漏，见下方「安全边界」。

### 健康检查与配置

- 每个服务都暴露 `GET /health`（`free-common` 的 `HealthController` 自动继承；网关是 WebFlux，
  自带 `free-gateway/.../controller/HealthController` 并加入白名单），compose 用它判存活。
  另接入了 Actuator，只暴露 `/actuator/health`、`/actuator/info`（`show-details: never`），
  **不要 include `env`/`heapdump`/`configprops`**。
- 配置走 Nacos，命名空间默认 `1406c240-110c-4b5a-834b-91e9d1f18450`（环境变量 `NACOS_NAMESPACE` 切换）。
  配置文件在 `docs/nacos/`，需手动导入 Nacos 控制台。`docs/openapi/` 放导出的聚合 OpenAPI 文档。
  ⚠️ **服务名与 nacos 地址必须写在 `bootstrap.yml`**：五个服务都依赖 `spring-cloud-starter-bootstrap`，
  Nacos Config 在 bootstrap 阶段拉取，只读 `bootstrap.yml` —— 写在 `application.yml` 里远端配置永远拉不到。
  `docs/nacos/*.yml` 里的 `server.port` 用 `${SERVER_PORT:808x}`，不要写死（compose 全部起在 8080）。
- 日志：`logback-spring.xml` 按 `springProfile` 区分 —— `default,dev` 彩色控制台，`prod,docker` 结构化 JSON
  （`LogstashEncoder`，`service` 字段取 `spring.application.name`）。compose 通过
  `SPRING_PROFILES_ACTIVE=docker` 启用 JSON；不要手写 `{"msg":"%msg"}` 之类的 pattern（不转义会产出非法 JSON）。

## 模块架构

```
free-code (pom)
├── free-common    公共库：R / PageResult / BusinessException / GlobalExceptionHandler /
│                  ResultCode / BaseEntity / JacksonConfig / WebMvcConfig /
│                  UserContext + UserContextInterceptor / @RequirePerm + RequirePermAspect /
│                  HealthController / IdDTO。被 free-system、free-page 依赖。
├── free-gateway   网关（WebFlux 响应式）：路由 + 统一 JWT 鉴权 + CORS。不依赖 free-common。
├── free-system    系统域（8081）：认证 / 用户 / 角色 / 菜单 / 日志 / 系统设置 / 看板。MySQL + Redis。
├── free-page      页面域（8082）：页面 / 模板 / 模块 / 组件 / 组件配置 / 数据源 / 字典 / 样式集 / 变量。
│                   MySQL（元数据）+ MongoDB（Schema JSON）+ Redis。
├── free-knowledge 知识域（8084）：需求文档 / 切块检索 / 指标 / 关联 / 页面索引 / 组件能力。
│                   MySQL（free_knowledge）+ MongoDB（free_knowledge）+ Redis。
└── free-ai        AI 服务（8083）：15 个场景（页面生成/修改 + 先规划后生成 + 10 个结构化）/
                   会话历史 / Plan 草稿 / 生成结果校验与自动修复。
                   MongoDB（free_ai）+ Redis（配额）。无 MySQL / MyBatis / SQL；SSE 返回 JSON 结果。
```

五个业务服务**不共享表**，常规业务互不调用。已接线的只读调用：

- free-page 的 `GET /api/pages/bootstrap` 通过 Nacos + Spring Cloud LoadBalancer 只读调用
  free-system `GET /api/system` 读取系统设置（超时/失败降级为 `settings=null`）；
- free-knowledge 通过同一方式只读调用 free-page：`POST /api/components/list` 同步组件目录、
  `GET /api/pages/published` 拉取页面 schema 建索引，失败降级 / 报业务错误；
- free-page 在页面**发布事务提交后**回调 free-knowledge `POST /internal/knowledge/pages/index`
  重建页面索引（fail-open，仅告警，不影响发布）；未配置 `knowledge.internal.token` 时跳过；
- free-ai 通过 Nacos + LoadBalancer **只读**调用 free-knowledge 的
  `POST /api/knowledge/components/list`：前端未上传 `context.componentCatalog` 时补齐组件目录
  （500ms 连接 / 1500ms 读取、TTL + 失败负缓存、不可用静默降级，不影响生成）。
  使用独立的 `RestTemplate`，**不得复用**带 LLM Authorization 的 WebClient。
  Plan 阶段另经 `KnowledgeClient` 调用 free-knowledge `POST /internal/knowledge/retrieve`（带
  `X-Internal-Token`，凭证是 `ai.knowledge.internal-token` / `KNOWLEDGE_INTERNAL_TOKEN`，与 free-knowledge
  的 `knowledge.internal.token` 保持一致）；读超时独立为 `ai.knowledge.retrieve-timeout`（默认 2500ms），
  不可用时本次规划不带引用。组件契约读取、free-page 资源清单校验各自使用独立 `RestTemplate`。
其它跨服务调用仍走 OpenFeign（预留，目前无 Feign 代码）。
`free-system` / `free-page` / `free-knowledge` 的启动类都带：

```java
@ComponentScan(basePackages = {"com.free.<svc>", "com.free.common"})
@MapperScan("com.free.<svc>.mapper")
```

free-ai 没有 Mapper，只带 `@ComponentScan({"com.free.ai", "com.free.common"})` 与
`@ConfigurationPropertiesScan("com.free.ai.config")`。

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
├── client/        跨服务只读调用，按上游分包（knowledge/、system/）
└── config/        配置类（MybatisPlusConfig：分页插件 + 自动填充）
```

`client` 包按**上游系统**分包，不要把远程调用平铺在 `client` 根目录：
free-ai 用 `chat/`（模型协议与标准对话接口实现）、`knowledge/`、`page/`；
free-knowledge 用 `page/`、`embedding/`、`qdrant/`；free-page 用 `knowledge/`、`system/`。

## 请求链路与鉴权（跨多个文件才看得懂，重点）

```
浏览器 → free-gateway:8080
  ① AuthGlobalFilter（order = -100，GlobalFilter）
     ├ 白名单直接放行
     └ 否则校验 Authorization: Bearer <JWT>（签名+有效期）→ 查 Redis 黑名单 auth:token:blacklist:{jti}
        → 剥离入站同名头后注入 X-User-Id / X-Username / X-Token-Jti
  ② RouteConfig 有序路由表 → lb://free-system / lb://free-page / lb://free-ai
  ══ 内部网络 ══
  ③ UserContextInterceptor（MVC 拦截器，只对 /api/**）
     → 读 X-* 头 → UserContext（ThreadLocal），afterCompletion 清理
  ④ Controller（可用 @RequirePerm("xxx")）→ Service → Mapper / Repository
```

- **鉴权只发生在网关**。业务服务本身不做 JWT 校验，完全信任 `X-User-Id` 等请求头 —— 这正是
  compose 里业务服务不发布端口的原因：一旦发布，外部即可伪造 `X-User-Id` 冒充任意用户。
  新增对外暴露方式时务必保持这条边界。
- 白名单（网关 `WHITE_LIST`）：`/api/auth/login`、`/api/auth/refresh`、`/api/auth/logout`、
  `/api/auth/exchange`、`/api/demo`、`/api/demo/**`、`/api/pages/published`。
  ⚠️ 最后一个必须**精确匹配**：`/api/pages/detail` 返回工作副本且不校验发布状态，若写成
  `/api/pages/**` 会把草稿暴露出去。`/api/pages/published` 只读发布快照。
- **白名单是「可选身份」而非直接透传**（`AuthGlobalFilter.passWithOptionalIdentity`）：先剥离入站
  `X-User-Id` / `X-Username` / `X-Token-Jti`（历史上白名单分支不剥离，存在伪造身份头问题），再尽力
  验签 `Authorization`，有效且未被拉黑才注入真实身份；token 缺失/无效/已拉黑/Redis 异常一律按匿名
  放行。`/api/pages/published` 对所有环境都匿名开放，注入的身份不参与放行判定。
- `JWT.SECRET` 必须**网关与 free-system 一致**（前者验签、后者签发）。本地默认值
  `free-code-default-secret-key-2024`，compose 里用 `JWT_SECRET` 环境变量注入另一个默认值 —— 两处
  默认值不同，跨环境联调时不要混用。
- free-system 令牌参数：access `expire-seconds: 900`，refresh `refresh-expire-seconds: 604800`。
  **token 真实有效期的唯一来源是 free-system 的 `jwt.expire-seconds`**（默认 15 分钟）；
  网关不配置有效期 —— 它只验签，`JWTVerifier` 会自动校验 `exp`。签发方是 `JwtService`，
  网关侧同名的 `JwtUtil` 只做验签与解析。
  refresh 走「原子旋转 + 复用检测」：旧 refresh token 由 Lua 脚本「校验归属 + 删除」一次性消费
  （并发刷新只有一个成功，另一个按复用处理并提升 epoch）；用户级广播用 `auth:session:epoch:{userId}`
  （`SessionService`，存「最近一次全量作废时间」）。Redis 里 refresh token 记 `userId:jti:issuedAt`，
  **签发时间早于 epoch 即失效**；因此登出、改密、重置密码、停用、删除、改角色只需提升 epoch
  （并清 `sys:perm:{userId}`），登录不需要清除标记 —— 新 token 天然更晚，旧 token 永久失效。
  ⚠️ 登出只信任 `jwtService.verify(...)` 通过的 access token（`decodeToken` 不验签，绝不能用于请求头），
  且只有识别出用户后才提升 epoch，避免伪造 token 把任意用户踢下线。
  已知限制：网关只查 jti 黑名单、不查 epoch，已签发 access token 在自然过期前（≤15 分钟）仍可用。
- ⚠️ `jwt` 配置**在 `src/main/resources/application.yml` 和 `docs/nacos/*.yml` 各有一份**，
  且 Nacos 会覆盖本地。两份都要改，否则本地对、线上错。

### 网关路由表（`RouteConfig`，顺序即优先级，精确路径在前）

`/api/auth|users|roles|menus|logs|system|dashboard/**` → free-system；
`/api/pages|templates|modules|dataSources|variables|components|dicts|styleSets/**` → free-page；
`/api/knowledge/**` → free-knowledge（必须过 JWT）；
`/api/ai/**` → free-ai（必须过 JWT，路由级 `response-timeout` 放宽到 240s，支持长 SSE）；
`/api/demo` → free-page（白名单）。

⚠️ **反向约束**：不要把路由写成 `/api/system/** → free-system` + `/api/** → free-page` 的兜底式。
`/api/users`、`/api/roles` 等并不在 `/api/system/**` 下，会被错误兜底到 free-page。
所有路由目前只有 `f.stripPrefix(0)`，**没有挂 `requestRateLimiter`，也无限流 / IP 黑名单**。

### AI（free-ai）要点

- 接口：`GET /api/ai/config`、`POST /api/ai/chat/stream`（SSE）、
  `POST /api/ai/conversations/list|rename|delete`、`GET /api/ai/conversations/detail?id=`；
  先规划后生成：`POST /api/ai/page/plan`（同步）、`POST /api/ai/page/plan/confirm|plan/reject`、
  `POST /api/ai/page/generate`（SSE）。
- 场景：15 个已注册 —— 页面场景 `page_generate` / `page_modify`（要求 `context.pageSchema`），
  先规划后生成链路另行注册 `page_plan`（结构化 Plan，不要求 pageSchema）、
  `page_generate_from_plan`（按已确认 Plan 生成整页）、`page_repair`（校验失败后的自动修复，仅后端调用）；
  结构化场景 `api_generate` / `structure_generate` / `mock_generate` / `contract_generate` /
  `copy_generate` / `action_generate` / `variable_generate` / `dict_generate` / `page_diagnose` /
  `style_generate`（不要求 `pageSchema`，结果直接放在 `done.result.schema`，`mock_generate` 可能是数组）。
  页面场景继承 `BasePageScene`（`producesPageSchema=true`），结构化场景用 `BaseStructuredScene` +
  `StructuredSceneConfig` 注册（`StructuredScene` Bean + prompt + `ai.scenes.*`）；新增场景 Controller 不变。
  `ChatContextDTO` 用 `@JsonAnySetter` 保留未知 context 字段，新增结构化场景通常不用改 DTO。
  `SceneRegistry` 启动时校验场景配置与 prompt 文件。前端清单里每个场景有多个候选 code，
  当前只注册第一个；其余候选可按别名注册。
- 先规划后生成（P1）：`page/plan` 先做知识检索（`KnowledgeClient` → free-knowledge
  `/internal/knowledge/retrieve`，需 `ai.knowledge.internal-token`）并注入组件目录与资源清单，
  同步调模型产出 `{summary,sections,risks,openQuestions,citations,confidence}`；模型返回的引用会按
  检索结果校正（丢弃不存在的 chunkId 并进 warnings）。Plan 落 Mongo `free_ai.ai_page_drafts`
  （TTL 7 天，按 userId 隔离），`confirm` 保存用户编辑后的 Plan，`reject` 置 rejected。
  `page/plan` 带 `planId`（+ 可选 `basePlan` / `answers` / `feedback`）即「补充信息后重新规划」：
  上一版 Plan 作为 prompt 的 `replan.previousPlan` 基线，检索词合并原始需求 + 已回答问题 + feedback，
  新草稿记录 `parentPlanId` / `round` / `answersJson` / `feedback` / `basePlanJson`，响应新增
  `parentPlanId` / `round`。草稿状态 `draft/confirmed/rejected/superseded`：只有 `draft` 能再规划/确认/驳回，
  再规划成功后旧草稿由 Mongo 条件更新置 `superseded`（并发只有一个成功）；`page/generate` 传 `planId`
  时要求 `confirmed`，否则 1200（不传 `planId`、只传 `plan` 的兼容路径不变）。
  `page/generate` 接受 `planId`（读草稿）或直接 `plan`，场景固定 `page_generate_from_plan`；
  生成完成后由 `PageSchemaValidator` 校验，errors 非空且未截断、耗时未超预算时最多自动修复 1 轮
  （`page_repair`），再校验一次。`done.result` 新增 `validated` / `validation`
  （`{validated,errors[],warnings[],catalogCoverage}`，值为真实校验结果）与 `repairRounds`。
  知识检索、组件目录、组件契约、free-page 资源清单任一不可用都只降级为 warning，不阻塞生成。
- 校验语义：错误码 `SCHEMA_SHAPE` / `ELEMENT_ID` / `UNKNOWN_COMPONENT` / `CHILD_TYPE` /
  `MISSING_RESOURCE` / `UNKNOWN_PROP` / `PROP_TYPE` / `CONTRACT_MISSING`；资源类不可达时降级为
  `RESOURCE_UNREACHABLE` warning。`validated=true` 只表示「结构 + 引用」通过，不担保渲染正确或业务语义；
  结构化场景结果仍不可信。配置在 `ai.validation.*`（free-page 服务名、超时、缓存、修复轮次与预算比例），
  资源清单与组件契约分别有 5 分钟成功缓存 / 30 秒失败负缓存。
- 组件目录：页面场景在前端未传 `context.componentCatalog`（null / 空数组 / 空对象）时，由
  `KnowledgeComponentCatalogProvider` 从 free-knowledge 拉取并注入；前端已传则原样尊重。
  目录项含 `type/name/group/desc/useWhen/childTypes` + 由 `ComponentCatalogEnricher` 补的
  `props`/`bindingProps`/`propTypes`（后者是类型提示，见下条）；配置在 `ai.knowledge.*`（5 分钟缓存 / 30 秒负缓存）。
  `ResultParser.parseStructured`（对象或数组、只在明确信封时解包 `schema`）。
- 超时语义：总超时（`ai.provider.stream-timeout`，默认 180s）**发 SSE `error`**
  （`code=1200`、`retryable=true`），不再发 `done`。
- 截断语义：上游 `finish_reason=length`（或结果超 `max-schema-bytes`）时在 `done` 给
  `truncated=true`，并新增 `truncatedMessage`（可直接展示的中文提示，未截断为 `null`，同一句也进
  `result.warnings`）；正文为空且被截断时不发 `done`，改发 `error(1200, retryable=true)`。
  `/api/ai/config.scenes[].maxTokens` 暴露各场景上限，前端可据此提示。
- 输出节奏：正文 `delta` 先经 `DeltaPacer` 按 `ai.stream.*`（默认 3 字符/20ms ≈ 150 字符/秒）
  重新切片再发送，`reasoning` 不限速；累计额外延迟超过 `max-extra-delay`（15s）或积压超过
  `max-buffer-chars` 时全量下发剩余内容，避免拖慢整体耗时。节奏参数经 `/api/ai/config.stream` 暴露。
- 上游：**标准对话接口**协议（`/chat/completions`），不绑定厂商。默认示例为内网网关
  `http://192.168.9.188:13000/v1` + `deepseek-flash`，可通过 `AI_BASE_URL` / `AI_API_KEY` /
  `AI_MODELS` 切换任意兼容上游与模型；未配置 `AI_DEFAULT_MODEL` 时取 `AI_MODELS` 的第一个
  （`ai.models.allowed` 白名单 + 场景 `model` 覆盖默认）。`AI_CHAT_PATH` 可改路径，
  `AI_HOST_ALLOWLIST` 为空时信任当前 `base-url`。
  `max_tokens` **包含 reasoning token**，太小会得到空 content + `finish_reason=length`；
  页面场景要回吐整份 PageSchema，默认 `max-tokens: 131072`（结构化场景 8192/12288）。
- 自成长看板（P1）：`GET /api/ai/eval/growth/{summary,trend}` 只读，数据来自 Mongo
  `ai_gen_metrics`——**每次生成**由 `AiChatServiceImpl.recordGrowthMetric` 落一条轻量记录。
  ⚠️ **失败也落库**（`outcome = success / timeout / empty / error / cancelled`，
  失败带 `errorMessage`）：早期只在成功收尾写埋点，于是 `sampleCount` 其实是「成功数」，
  一天 10 次请求 3 次超时库里只有 7 条、零错率仍显示 100%——那不是误差，是反向信号。
  现在的口径：`sampleCount` = **尝试数**，另给 `successCount / failureCount / successRate /
  outcomes{}`；`errorFreeRate / firstPassRate / propTypeRate / avgWarnings / avgRepairRounds`
  的**分母统一是成功样本**（全失败时给 `null`，避免画出「零错率 0%」的假崩塌）。
  ⚠️ **评测流量必须隔离**：评测脚本走的是同一个 `/api/ai/chat/stream`，请求头带
  `X-Eval-Run-Id` → `EvalContext` → 埋点 `source = eval`，聚合默认排除（`includeEval=true` 才含）。
  不隔离的话跑三轮全量评测就把线上指标淹了。**不能把标记塞进 `context`**——它会被序列化进 prompt，
  改变生成行为，评测就不再测线上这条链路。`EvalContext` 在请求线程捕获进 `StreamState`
  （生成跑在 `Schedulers.boundedElastic()`，收尾线程读不到 ThreadLocal）。
  `summary/trend` 支持 `scene`（前缀如 `page_`）：10 个结构化场景不做业务校验、errorCount 恒 0，
  混进来会把零错率抬向 100%。
  ⚠️ **`fingerprint`（= 模型 + promptVersion + 场景 + 契约哈希）变化时前端必须断开折线**。
  ⚠️ 无数据时字段为 `null` 而非 0（`code` 仍为 0），前端据 `sampleCount === 0` 显示空态。
  设计与取舍、现状诊断、落地记录、运维交接全部见 `docs/生成质量-总体设计.md`。
- 参考页面选样（`PageReferenceServiceImpl`）：**必须走 `rq_page_index` 的 `ft_page_summary`
  ngram 全文索引**，不能用 `LIKE`（整句中文 `LIKE` 恒 0 命中，旧实现因此退回「最近 N 个」=
  每轮都给模型看无关页面）。⚠️ **零命中返回空、不回退**；另有 `knowledge.reference.min-ratio`
  与通用词剔除（`GENERIC_TERMS`）。脚本 `check-reference-selection.py`。
- 组件知识自愈（P2）：`scripts/mine-component-observations.py`，三步固定
  **sync → ingest → reconcile**（先 reconcile 再 sync 会被派生覆盖）。只改「无 enum 且声明
  string」的派错类型；**带 enum 的类型可信，模型写错靠提示词纠正，不得改契约**。偏差判定须同
  `ComponentPropsChecker.matchesType` 口径（`number` 接受 `integer`）。详见
  `docs/生成质量-总体设计.md` §12。
- 评测（生成质量）**已整体迁入独立服务 `free-eval`（8087）**：不再有 Node 脚本 / PowerShell runner /
  Windows 计划任务。旧的 `scripts/eval/*.mjs`、`scripts/run-eval-runner.ps1`、计划任务
  `free-code-eval-runner` 已全部删除（2026-11-26），**不要再按那套方式加功能**。
  边界：**free-eval 拥有**用例集 / 判据 / 能力规则 / 运行任务 / 可用率回归 / 执行器 / 渲染烟测，
  数据在**独立库 `free_eval`**（7 个集合 `ai_eval_*`）；**free-ai 保留**生成域数据
  （`ai_gen_metrics` 成长看板、`ai_gen_variants` 变体注入）。
  网关路由（都在 `/api/ai/**` 之前）：`/api/ai/eval/growth|variant/**` → free-ai；
  其余 `/api/ai/eval/**` → **free-eval**。路径与迁移前逐字一致，**前端零改动**。
  `drift / baseline / alert` 三组已删除，其路径由 `DeprecatedEvalController` 返回
  **1100 + 迁移指引**（不加会掉进 `NoHandlerFoundException` → 5000，前端会去查服务状态）。
  判定的唯一实现：`SchemaFacts`（抽事实）+ `CapabilityRuleEngine`（20 个动词）+
  `ExpectAssertions`（把历史用例的 `expect` 翻译成动词）。
  ⚠️ **不要在 Java 里再写一份判定、也不要在脚本里重算**：迁移前 `evaluate()` 与 Java 动词各有一套，
  已出现过"判据说要查、实际没查"的漂移。迁移时做过交叉验证（同一批 11 份真实 schema，
  165 个事实字段 + 163 个检查项 **零差异**），结论记在此备查（验证脚本已随 JS 删除）。
  ⚠️ 有几处刻意沿用**历史口径**：`minDataCards/maxDataCards` 只数 `DataCard`、`minTableColumns`
  只数 `TablePro`、`minSelectOptions` 只认 `Select + apiId/dictType`（不认静态 `dataList`）、
  `var:*` 只认 `variables` 里声明的（不认 `{{ vars.x }}` 插值）。事实层同时保留宽松口径
  （`columnCount` / `selectWithOptionsLoose` / `variableCodes`）—— 要放宽需单独提交，别混在重构里改。
  ⚠️ `usableChecks`（哪些检查项算"页面可用"）与 `apiUrlPrefixes` 都在判据（库）里，改口径改数据、
  不发版。`apiUrlPrefixes` 为空时该断言判**通过**（拿不到前缀不等于页面有错）。
- 执行器内建在 free-eval（`EvalExecutorService`，`@Scheduled` 每 20 秒轮询）：
  `claim → 逐条生成 → EvalJudge 判定 → 汇总 → 写 ai_eval_runs → 上报进度`。
  保留租约与拉模式是为了**进程重启后不重复跑**与"同一时刻只跑一个"（一次全量约 20 万 token）。
  · **领取顺序有讲究**：先 `claim(runnerId, null)`（只给非 full），无任务且启用渲染时再
    `claim(runnerId, "full")`。只调 `claim(…,"full")` 会只认 full，struct 任务反而永远领不到。
  · **凭据**：内部调用用 `X-User-Id / X-Username`（与网关注入下游一致），**不需要服务账号 JWT** ——
    历史上 runner 就因 JWT 15 分钟过期，跑 20 分钟的任务中途全 401、进度卡死、租约失效。
  · `mode=full` 需 `eval.render.enabled=true` + Chrome；未启用时 full 任务**不会被领取**，
    启动日志明确提示（否则任务静默排队，还会被 hint 误导成"runner 没运行"）。
- 渲染烟测（`EvalRenderService` + `CdpClient`）：无头 Chrome + CDP，**没有引新依赖**
  （`java.net.http.WebSocket` 够用；本仓 Maven 离线构建）。
  ⚠️ `onText(CharSequence, boolean last)` 是**分片**投递：截图 base64 必然分多片到达，必须累积到
  `last=true`；用最后一片直接 `readTree` 会得到"偶发 JSON 解析失败"，且只在截图较大时出现。
  同理 CDP 响应是 `{id, result:{...}}`，取值别漏 `result` 这层。
  ⚠️ 判定是**三态**：真异常→失败；有图表但 0 个绑数据源→失败；绑了数据源但 canvas=0→**无结论**
  （评测环境没有业务后端）；其余→通过。已知噪声必须过滤（ECharts 首帧 / Vue class 继承 /
  DataEngine 无数据 / 资源 404）—— 404 在评测环境是预期现象，当硬错误会让每条带图表的用例都失败。
  ⚠️ 临时页面与 Chrome 进程都要 `finally` 清理：前者不删会往库里塞一堆 AI Smoke 页面，
  后者不退会占住调试端口，表现是"第一次能跑、第二次连不上"。
- 用例种子在 `free-eval/src/main/resources/eval/golden-set.json`，由 `EvalCaseSeeder` 在
  **库为空时**自动播种（已有数据绝不覆盖，否则一次重启就把线上调过的题冲回初始版本）。
  原来靠 `import-cases.mjs`，删掉 Node 后必须由服务自己完成，否则新环境"没有任何用例"而人看不出。
  改题流程：改种子 → 重启（空库时自动导入）或 `POST /api/ai/eval/cases/import` 显式导入。
- **前端对接清单**：`docs/前端待办-评测迁移.md`（必改 3 处 / 建议 2 处，含实测响应样例）。
  三处必改：① `DriftTab` 换 `/regression/latest`，`schemaRate`→`usableRate`（**口径不同，不是改名**）；
  ② 趋势图遇 `usableRate=null` 断线、`crossMetricVersion` 断线、`renderInconclusive>0` 只提示不报错；
  ③ 主指标拆成「可用率」+「结构通过率」。⚠️ 别把 `failed` 直接当失败项渲染 —— 它含观察项，
  硬失败 = `failed - observations`；整体成败只看 `usable`。
- 可用率回归（`/api/ai/eval/regression/*`）取代结构漂移：比的是**可用率本身**与退步用例，
  不需要基线快照。旧 run 没有 `usable` 时给 `null` 而不是 0（0 会被画成"可用率暴跌"），
  相邻两次 `metricVersion` 不同时抑制 `delta` 并置 `crossMetricVersion=true`（口径变了比率不可比）。
- 基线保存是**按 caseId 合并**，不是整体替换：`expectedCaseCount` 小于生效用例集条数时，
  本次产出的那几条覆盖到上一份基线上，其余原样保留（响应带 `wholeRun` / `mergedFromRunId`）。
  早期是「子集直接拒绝保存」，但调试跑本身合法，且已被污染的历史数据不会因此恢复。
- ~~`drift/publish` 必须同时发 `apply` 与 `gate`~~ **已删除**（2026-11-26，随漂移/告警一起）。
  当时的教训仍然成立：一段"从来没被填充的字段"会让下游指标静默地永远显示空，
  而空值看起来像"没有数据"，不像"管道断了"。
- **质量闭环（P2/P3）**：`/api/ai/quality/*` 是"质量本身与改进动作"，与 `/api/ai/eval/*`
  （跑完存下来的结果）分开。四块：
  1. **采用率**（`POST /api/ai/quality/adoption`）：`asIs` / `edited` / `discarded`。
     这是唯一能回答"质量行不行"的信号——结构合法只说明能编译，只有人真的用了才说明有用。
     匹配不到观测点返回 `updated=false` 而不是报错（埋点不能打扰保存流程）。
     ⚠️ **`adoptedRate` 的分母是 `reported`，不是 `successCount`**（2026-11-27 修正）。
     原来除成功数，等于把「多少次生成带回了采用结论」和「带回了结论的那些里用了多少」
     压成同一个比率：实测 `reported=6 / success=293` 显示成「采用率 2.05%」，
     读起来像质量灾难，真实含义只是「2% 的生成带采用数据」，于是该指标永远
     回答不了"质量好不好"。现在覆盖率单列成 `reportingCoverage = reported / successCount`，
     **看采用率前先看覆盖率**；覆盖率低时样本有偏，采用率不可信。
     · `reported = asIs + edited + discarded`，即 `adoptedRate = 1 - discardedRate`
     · `reported = 0` 时三个字段全 `null`（不是 0）——"管道还没跑" ≠ "判断过且全没采用"，
       给 0 会让接入埋点那天凭空出现一次假改善（实测 11-21/23/25 就是这种窗口）
     · 旧口径值 `(asIs+edited)/successCount = adoptedRate × reportingCoverage`，
       历史趋势点可精确还原，**不需要再加字段**
     · `asIs` 的真实含义取决于前端是否「每次保存都重报」（2026-11-27 已定为重报）：
       收紧后 = 「**最近一次**保存时与"应用那一刻"的快照一致」，已接近"最终采用"，
       不再有原先「首次保存后就不再上报」造成的偏高。
       原先（只在首次保存报）= 「应用后首次保存即原样」，会高估，因为后续大改不上报。
       改这段逻辑时必须同步这里的语义，否则读数含义会悄悄变。
  2. **失败归因 6 桶**：`GenMetricAttribution`（线上，按 outcome + 错误码）与
     `EvalCheckAttribution`（离线，按失败断言名前缀）**桶名一致**，才能同一张图看。
     归因是**互斥**的：一条样本只进一个桶，否则各桶之和大于失败数，占比永远错。
     优先级：资源类 > 契约类 > 结构（资源没同步时模型怎么写都不对，归错会让人白改契约）。
  3. **能力规则 L3**（`ai_eval_capability_rules`）：用例从 `requiredApis/requiredFields/...`
     改成 `capabilities: [filter,kpi,trend,...]`。规则里只出现**平台组件类型与结构关系**——
     资源名随时会变，判据依赖它就会比资源先过期。动词在 `CapabilityRuleEngine`（20 个），
     **未知动词一律判失败**（宽容会让拼错静默变成"永远通过"）。
     `hasType`（有没有，按类型数）与 `minTypeCount`（有几个，按元素数）语义不同，别混。
  4. **运行任务**（`ai_eval_run_tasks`）：页面点「跑评测」只排队，由 **free-eval 内建执行器**领取
     （见上方「执行器内建在 free-eval」）。三条硬约束仍在服务端：**互斥**（同时只允许一个
     queued/running，一次全量约 20 万 token）、**幂等**（同参数 10 分钟内复用）、
     **租约**（running 任务的 `leaseUntil` 过期可被接管，否则进程崩一次任务永久卡住）。
     终态必须上报，否则会被重跑一遍。
     新权限 `ai:eval:run`（能跑不能改判据），SQL 见 `sql/V23__ai_eval_permissions.sql`。
  5. **变体 A/B 走同一个任务队列**（`mode=ab`）：必须带 `variantId`，用例数 ≥5
     （少于 5 条两臂差异是模型随机性，实地验证过）。流程：
     `变体置 testing（不注入）→ 跑基线臂 → 置 adopted（注入）→ 跑候选臂
      → 无条件恢复 testing → 调 ab-result 按阈值自动裁决`。
     ⚠️ **恢复 testing 必须无条件执行**（catch + finally）：`adopted` 会立即注入所有生产生成，
     一旦流程中断而变体停在 adopted，一条没验证过的要求会永久生效且无人知晓。
     指标口径是**累计 errors/warnings**，不是能力断言通过率。
     ⚠️ A/B 与人工裁决冲突时**不拒绝人工，而是让自动裁决不覆盖人工**：早期在 decide 里拒绝
     「A/B 进行中」的裁决，结果把流程自己卡死（三个动作都是自动发的）。正确做法是候选臂结束后
     先查变体状态，已不是 adopted 就跳过回退与自动裁决（人的决定优先）。
  6. **A/B 安全性有专门单测**（`EvalExecutorAbSafetyTest`）：锁住「adopt 抛异常时仍必须调
     decide(test)」「用例 <5 不动变体」「缺 variantId 直接失败」三条 —— 这是重构时最容易丢的约束。
  7. **进度必须逐条上报**，不能只在每轮结束报：11 条全量要跑 10+ 分钟，只在轮末报意味着
     `progress` 恒为 0，用户看到的就是「点了没反应、卡在开始」。每条用例**开始前**报
     `currentCase`、**结束后**报 `done`；上报同时续租约（不报的话租约过期会被接管重跑）。
     ⚠️ 租约必须大于单条用例最长耗时（`LEASE_MINUTES=8`）：`P2-G11` 单条约 182s、生成上限 300s，
     早期设 2 分钟导致同一条用例被两个进程各跑一遍 —— 改小这个值前先看这条。
- **建议队列与效果回写**（`ai_quality_suggestions`）：按 `dedupKey`（类型+目标）去重，
  已裁决的不再重复打扰。**每条必须带 `targetDimension`**，采纳后记 `effectDueAt`（7 天），
  由 `QualityEffectWritebackTask` 每日 03:20 回填 `effectValue` / `verdict`
  （阈值 2pt：零阈值会把日间波动记成"有效"，效果回写变成自我表扬的机器）。
  没有回写，"采纳"只是状态变更，下次看到同样失败无法判断上次改动有没有用——闭环闭不上。
- **多轮评测**：`run-p2-generation-eval.mjs --repeat=N` 会跑 N 轮并给
  `stability{min,max,spread,median}`。单次通过率不可用于判断改进（实测 3 轮 4/11、9/11、7/11），
  页面必须显示"波动 ±N"。
- **采用率的追踪链**（跨服务，三处改动缺一不可）：编辑器里只有 Agent 的 `runId`，
  没有 free-ai 的 `messageId`。
  `free-agent` 调 free-ai 时带 `X-Trace-Id: <runId>`
  （`free-code-python` 的 `clients/java.py` 用 `contextvars` 提供 `trace_scope()`，
  按 asyncio task 隔离 —— **不要改成给每个方法加 `trace_id` 参数**，
  那会打破所有测试替身的鸭子类型签名）→ free-ai 的 `TraceContext` → `ai_gen_metrics.traceId`
  → 前端 `POST /api/ai/quality/adoption {runId, action}` 精确命中。
  传了高优先级的定位字段就**不许降级**（降级会把采用挂到另一次生成上，数据看着是对的）。
  ⚠️ **应用烟测是独立一阶段**：`apply-smoke.mjs --schemas=<dir>` 用无头 Chrome 把每个 schema
  放进编辑器真渲染（建临时页→写 schema→换 editor ticket→抓 console/异常→截图→删页），
  再由 `run-p2-generation-eval.mjs --apply-report=<file>` 接进 `mustApply`。
  无报告时判「未执行」标 soft —— 早期该断言硬编码 `true`，11/11 条的「能渲染」从未验证。
  已知噪声（Vue class 继承 / ECharts 首帧 / 接口 404 / DataEngine 无数据）按原因分类，不判负。
- 组件语义（模型选组件的唯一依据）：`free-knowledge/src/main/resources/component-semantics.json`
  给每个组件 `semanticDesc` + `useWhen`，由 `components/sync` 应用（**改了要重新 sync**，
  直接改库会被覆盖）。为什么要它：平台侧组件 `description` 基本是空的（实测 55 个覆盖率 0），
  模型只看得到类型名，于是出现「给 TablePro 写 pageSize」「不知道分页要单独用 Pagination」
  这类错（单条用例 12 条 UNKNOWN_PROP）。
- 范例池自增长：`free-ai` 的 `ExemplarReporter` 在**校验零错误的页面生成**完成后自动上报
  `POST /internal/knowledge/exemplars/ingest`（带 moduleId，服务端按 schemaHash 幂等去重）。
  之前全仓没有任何地方调这个接口，49 条范例是脚本一次性播种的、之后不再增长。
- ⚠️ **含点号的 Map 键必须能落库**：`config.props` 可能出现 `"formWrap.multiple"` 这类扁平点号键，
  Spring Data 默认抛 `MappingException: Map key ... contains dots`，导致「保存页面」必然 5000
  （实测一条 schema 有 88 个）。free-page 用 `MapKeyDotTolerantProcessor` 配
  `mapKeyDotReplacement`（U+FF0E）写入转义、读取还原。源头还有 prompt：`config.props` 是**嵌套对象**，
  文档里 `config.props.formItem.name` 只是路径写法，不要照字面写成扁平键。
- 密钥优先级：`AI_API_KEY` 环境变量 > `DEEPSEEK_API_KEY` > **配置文件里的开发默认值**。
  开发默认值同时写在 `free-ai/src/main/resources/application.yml` 与 `docs/nacos/free-ai.yml`
  的 `api-key: ${AI_API_KEY:${DEEPSEEK_API_KEY:<dev-key>}}`。
  ⚠️ **这是刻意的开发期妥协**：本地反复重启服务时环境变量经常丢，服务能起来但
  `/api/ai/config` 返回 `enabled=false`，所有生成都失败在「1200: AI 服务未配置密钥」，
  排查成本远高于一个只在内网开发环境使用的密钥。
  ⚠️ 由此带来的硬性要求：
  1. **两份 yml 都要改**，Nacos 覆盖本地，只改本地等于没改；
  2. 改完必须**发布到 Nacos**（`POST /nacos/v1/cs/configs` 或控制台），否则运行中的服务仍读旧值；
  3. 上生产前：把这两处默认值改回空 `${AI_API_KEY:}`，在 Nacos 配正式密钥，
     并**到上游网关轮换**这个已进入 git 历史的开发密钥。
  4. 任何时候都不要在日志里打印 prompt / Authorization。
- 默认限额：每人每天 200 次 / 200 万 tokens、单用户最多 3 条并发生成流
  （`ai.limits.max-streams-per-user`，超限直接 1200 不排队）、单实例最多 50 条并发流；
  Redis Lua 原子获取配额与并发位，Redis 异常默认 fail-open（`ai.limits.fail-open`）。
  Agent 编排一次 run 只占一个生成流，所以该值同时决定「一个用户能同时跑几个 Agent 任务」。
- AI 返回的 `result.schema` 仍是**不可信输入**：页面场景现在会做结构 + 引用校验并在
  `done.result.validation` 返回明细，但 `validated=true` 不担保渲染正确或业务语义正确；
  结构化场景完全不做业务校验。前端应用或保存前仍须自行校验（结构化场景要回查输入里的 id / 路径 / 词表）。
- ⚠️ `ai.*` 配置在 `free-ai/src/main/resources/application.yml` 与 `docs/nacos/free-ai.yml`
  各有一份，Nacos 会覆盖本地，**两处都要改**。新增场景后必须把 `docs/nacos/free-ai.yml`
  导入 Nacos，否则 `SceneRegistry` 启动校验失败。
- **图片输入（AI 参考图）**：`POST /api/ai/images/upload`（multipart）拿 `imageId`，
  再在 `chat/stream` / `page/generate` / `page/plan` 的 `imageIds` 里引用（最多 4 张）。
  ⚠️ 这是**给模型看的临时输入**，不是物料库：存 Mongo `ai_images` 集合 + GridFS bucket
  `ai_images`，7 天 TTL，仅本人可见，**绝不进 PageSchema**（imageId 是内部 id，
  写进页面会变成失效引用；prompt 里已显式禁止，端到端测试另有检查）。
  - 实现要点：`ChatMessage.content` 是 `Object`（String / 多模态 List），Provider 直接序列化不用改；
    `buildMessages` 签名没有 userId，所以在 Service 层调 `AiImageService.decorate(...)` 替换最后一条
    user 消息。`imageIds` 为空时零行为变化；历史消息只存 id，`HistoryBuilder` 不回放图片（省 token）。
  - 上游 `deepseek-flash` 支持视觉但会下采样，小字号截图可能读不准 —— 前端提示放大截图。
    关闭：`ai.images.enabled=false`（上传返回 1200、带 imageIds 降级为纯文本）。只收 png / jpeg。

### 物料库（free-page）要点

- 接口（网关 `/api/materials/**`，除 `GET /asset` 外都要 JWT）：
  `POST /list`（body `page/pageSize/keyword/type/spaceId/tags`，`tags` 多标签 **AND**）、
  `POST /upload`（multipart：`file` 必填，`name`/`type`/`spaceId`/`tags` 可选；`spaceId` 空=默认空间）、
  `GET /detail?id=`、`POST /update`（可改 name/type/tags/spaceId）、`POST /delete`、
  `GET /config`、`GET /tags?spaceId=`（标签聚合，按数量倒序）；
  `GET /api/materials/asset?key=` 是二进制静态资源，网关**精确白名单**匿名可读。
  空间接口 `/api/materials/spaces/list|create|detail|update|delete`（都要 JWT）。
- 类型：`image`（png/jpg/jpeg/gif/webp/bmp）、`icon`（位图 + svg/ico，SVG 校验脚本/事件/外部链接）、
  `json`（必须可解析）、`file`（任意文件，固定 `application/octet-stream` + attachment 下发）。
  位图按魔数识别不信任扩展名；单文件默认上限 10MB（`page.material.max-bytes`）。
- 空间与标签：`pg_material_space` 是一级容器（`code` 唯一，`is_default=1` 默认空间不可删），
  每个物料 `pg_material.space_id` 必属一个空间；`pg_material.tags` 为 JSON 数组（最多 10 个、
  单个 ≤20 字符，去首尾空格/前导 `#`/保序去重）。空间删除仅允许空空间（非空 1102）；
  空间改名/删除归 owner 或 admin，所有登录用户可查看全部空间并向任意空间上传；
  物料写操作仍归上传人或 admin。启动任务 `MaterialSpaceBootstrapRunner` 自动创建
  `code=default` 默认空间并把 `space_id=0` 的历史物料回填进去。
  空间列表返回 `isDefault`（注意 VO 字段名 `defaultSpace` 用 `@JsonProperty("isDefault")`，
  否则 Jackson 会把 `boolean isDefault` 序列化成 `default`）。
- 存储：MySQL `pg_material` + free_page Mongo GridFS bucket `page_materials`；
  与 free_ai 的 `ai_images` / `ai_images`（7 天 TTL）完全隔离。迁移 `sql/V27__page_material.sql`、
  `sql/V28__material_space_tag.sql` 已同时合入 `sql/V1__init_page.sql`。软删除只隐藏列表，
  **GridFS 保留、`asset` URL 仍可读**，避免已发布页面裂图。
- URL：随机 `assetKey`（不是雪花 ID），返回 `/api/materials/asset?key=...`；
  配置 `page.material.public-base-url` 可切成 CDN/独立域名。前端组件（`Image.src`、`DataCard.icon` 等）
  保存这个 URL，`<img src>` 可直接加载，前端不再需要带 token 取图；改空间/标签不影响已引用 URL。
- 配置在 `free-page/src/main/resources/application.yml` 与 `docs/nacos/free-page.yml` 各一份；
  multipart 上限也要同步。前端对接与组件选择 UI 约定见 `docs/前端对接-物料管理.md`。

### 知识（free-knowledge）要点

- 对外接口（网关 `/api/knowledge/**`，必须过 JWT）：
  `documents/list|import|upload|update|delete|reindex|chunks|versions`、`GET documents/detail?id=`；
  `documents/confluence/import|sync`、`GET documents/confluence/status`；`requirements/list`；
  `metrics/list|create|update|delete`、`GET metrics/detail?id=`；
  `links/data-source|page|metric`（`body.action = bind / unbind / list`，**缺省 bind**）、
  `links/list`（统一双向查询）、`links/delete`；
  `search`（`mode=keyword|hybrid`）；`embedding/status|probe|rebuild`；
  `page-index/list|rebuild`、`GET page-index/detail?pageId=`；
  `components/list|sync`、`GET components/detail?type=`；
  `jobs/list`、`GET jobs/detail?id=`。
- 文档详情：`detail` 内嵌嵌套 `currentVersion`、全部版本、**切块预览**（前 200 块 / 每块 500 字，
  `truncated=true`）与页面 / 指标关联；完整切片走 `documents/chunks`（`pageSize` 1–200），
  版本分页走 `documents/versions`（1–100）。改正文用 `import` 传已有 `documentId` 追加版本。
- 文档来源（P2）：`documents/upload`（multipart：`file` + 表单字段）与
  `documents/confluence/import|sync`。所有来源先经解析器 SPI（`com.free.knowledge.parser`）转为
  规范 Markdown，再统一走 `DocumentService.importMarkdown` 入库（切块 / hash / Mongo / 向量化链路不变）。
  已注册解析器：`markdown`（`md-v1` 直通）、`text`（`text-v1`）、`pdf`（`pdf-v1`，PDFBox 3）、
  `docx`（`docx-v1`，仅 `.docx`，POI）、`confluence`（`confluence-v1`，Storage XHTML → Markdown）、
  `pdf-ocr`（`ocr-v1-xxxxxxxx`，扫描件兜底）、`image-ocr`（图片，png/jpg/jpeg/bmp/tiff）。
  `parserVersion` 参与 `ContentHash`，解析规则变化必须 bump；`DocumentTypeDetector` 用扩展名 +
  magic bytes 判定，`.doc` 直接 1001 提示另存为 `.docx`。上传只保存转换后的 Markdown，不落原始文件。
  **同一格式可以多个解析器**：注册表按 `order()` 依次尝试，只有 1200（格式合法但无正文）才回退；
  1001 / 1203 / 1204 原样抛出。PDF 因此是「文本层（order 0）→ `pdf-ocr`（order 10）」。
  ⚠️ OCR 识别在**独立 Python 服务 `free-ocr`**（`free-code-python` 仓的 `services/ocr`，端口 **8086**，
  `docker compose --profile ocr` 启动；与 Java 服务一样只 expose）。Java 只做页图渲染与编排：
  `knowledge.ocr.*`（`KNOWLEDGE_OCR_*`）默认 `enabled=false`，未启用时扫描件 / 图片返回 **1203**、
  上游失败返回 **1204**、识别为空 1200、格式/页数/像素超限 1001。
  compose 内 base-url 默认 `http://free-ocr:8086`；IDE 里跑 free-knowledge 用 `http://localhost:8086`
  （`docker-compose.override.yml` 只把 8086 映射到 127.0.0.1）。可用性探测走
  `GET /api/knowledge/documents/ocr/status`（30s 缓存，不触发识别）。
  ⚠️ 本机 aliyun 镜像源对 `python:3.12-slim` 返回 403，`free-ocr` 镜像需换内网源或已有基础镜像。
  **大扫描件走异步**：`>knowledge.ocr.max-sync-pages`（默认 5）页或显式 `async=true` 时，
  upload 先存原件到 Mongo GridFS（bucket `rq_doc_originals`）、建 `draft` 暂存文档、入队
  `rq_task(task_type=document_ocr)` 并立刻返回 `{version:0, ocrPending:true, taskId}`；
  `DocumentOcrTaskHandler` 领取后逐页识别、写回正文（复用 `importMarkdown`，draft→active）、
  补写 `page_count / original_ref / original_size / original_sha256`。
  `max-sync-pages` 只约束同步路径（`PdfOcrDocumentParser` 自己检查），异步不受它限制 ——
  这是踩过的坑：早期把检查放在 `recognizePdf` 里，导致 8 页扫描件的异步任务被同步上限拦成 failed。
  **页码溯源**：`knowledge.ocr.page-markers=true` 时正文插 `<!-- page:N -->`，`MarkdownParser` 按行切段赋
  `DocumentBlock.pageNo`（不依赖 commonmark 的 HTML 块判定），`MarkdownChunker` 跨页先 flush，
  保证 `rq_chunk.page_start/page_end` 精确到页。删除文档时一并删 GridFS 原件（fail-open）。
  `GET /documents/original?id=&version=&page=` 返回原件或该页 JPEG（二进制接口，不走 R 信封）；
  非 OCR 文档 1100。`sql/V20`/`V21` 的列已同步进 `V8`（字典序 V2 < V8，否则全新卷缺列）。
  未做：`reindex?reocr=true`、按页取消（取消仅在任务开始前生效）。
  来源追踪写 `rq_document.source_ref/source_space/source_version`
  （upload=文件名 / sha256 前 16 位；confluence=pageId / spaceKey / 页面版本号）；
  相同内容重复导入返回 `unchanged=true` 且不建版本，`manual` 导入不覆盖 upload/confluence 来源。
  Confluence 空间同步逐页独立入库，默认 limit 50（上限 `max-pages-per-sync`），单页失败默认继续；
  空间分页用请求 `start`（默认 0）+ 响应 `nextStart` 游标续扫，`truncated=true` 时把 `nextStart`
  作为下一次的 `start`；`archiveMissing=true` 只在完整同步（`start=0`、无 label、未截断、无失败）
  时归档本次未出现的页面，带 `start` 的续扫永不归档。同一 spaceKey 用 Redis 租约
  `knowledge:confluence:sync:{spaceKey}`（TTL `sync-lock-ttl` 默认 30m，Redis 异常 fail-open）
  互斥，并发返回 1103。归档文档再次导入 / 同步到（即使页面版本未变）会恢复为 active。
  Confluence 配置类错误返回 1201、上游失败返回 1202；`GET documents/confluence/status`
  只读探测可用性（不请求上游、不返回 token）。
- 检索支持 `mode=keyword`（缺省）与 `mode=hybrid`：
  - `keyword`：MySQL `ngram` FULLTEXT + `moduleId/pageId/metricCodes/sensitivity/status/chunkTypes/
    docType/tags/ownerId` 过滤；以 **`page/pageSize`** 分页（默认 12，上限 50），`topK` 仅作兼容别名。
    响应 `{list,total,fallback,citations,vectorUsed}`，`fallback = (total == 0)`，
    命中词在 `highlights`（纯文本，非 HTML）。
  - `hybrid`：关键词 top 50 + embedding(query) → Qdrant top `knowledge.qdrant.top-k`，
    按 **RRF(k=60)** 融合后回 MySQL 复核（版本 = `current_version`、状态/密级/归属等），
    再分页。`total` 是融合后候选数（≤100），不是全量命中数，前端到上限后提示「已展示最相关结果」。
    embedding / Qdrant 任一不可用或调用失败 → 自动退回 keyword，响应 `mode=keyword`、
    `vectorUsed=false`、`fallback=true`，用户侧不报错。
  - Qdrant 只是派生索引：payload（`moduleId/docType/sensitivity/docStatus/chunkType/tags/
    metricCodes`）是 embedding 时的快照，回表后仍按 MySQL 当前值复核；`pageId` 无 payload 依据，
    只能后置用 `rq_doc_page_link` 过滤（会降低该条件的召回）。
  ⚠️ keyword SQL 的过滤字段来源（`RqChunkMapper.xml` 的 `searchConditions`）：`moduleId/sensitivity/tags/status/docType/ownerId`
  取 **`rq_document` 主档**（`rq_chunk` 上的同名列只是导入时的快照，改文档不会同步）；`pageId` 走
  `rq_doc_page_link` 的 `EXISTS` 子查询（`rq_chunk.page_ids` 从不写入，直接用会恒空）；只有
  `metricCodes/chunkType` 用 `c.*`（逐切块派生）。
- 向量化（P1）：`knowledge.embedding.*` 用**独立**凭据 `KNOWLEDGE_EMBEDDING_*`，
  **禁止复用 `AI_API_KEY`**；未启用/未配置 base-url 时检索自动退回 keyword。
  `POST /api/knowledge/embedding/rebuild` 同步有界（默认 ≤5000 块/次，超出 1001；`batch-size=16`），
  只处理当前版本切块，`force=false` 时跳过已 embedded 且模型/维度一致的块；单批失败标记
  `embedding_status=failed` 不中断其余批，任务落 `rq_job(jobType=embed)`。
  Qdrant 配置在 `knowledge.qdrant.*`（`QDRANT_*`），compose 中只 `expose: 6333`、
  collection `rq_chunks_v1` 带版本号；换模型/维度时新建 collection 并重嵌，不原地改。
  point id = `rq_chunk.id`，重嵌幂等；重新切块/删除文档时按 `document_id(+version)` 删旧 point
  （fail-open，Qdrant 不可用不影响主流程）。
  阶段 2 起另有**定时增量向量化**（`knowledge.embedding.auto.*`，`EmbeddingAutoTask`）：
  默认每 5 分钟扫一次当前版本待处理切块（单轮 ≤500，`username=auto` 落 `rq_job`），
  无候选不写任务记录；多实例用 Redis 租约 `knowledge:embedding:auto:lock` 互斥（Redis 异常 fail-open），
  embedding/Qdrant 未配置或不可用直接跳过。候选 SQL 与检索口径一致，**排除 `confidential`**。
  `embedding/status` 额外返回 `autoEnabled/autoIntervalSeconds/lastAutoRun*`（本实例视角，重启清空）。
- 内部检索：`POST /internal/knowledge/retrieve` 供 free-ai 取引用，默认 `mode=hybrid`、
  `topK` 8（上限 20）、`maxCharsPerChunk` 1200（上限 4000）；只返回 active 文档、
  默认排除 `confidential`；同样支持向量不可用时退回 keyword。
- 关联：三类关联统一用业务键 upsert；`relationType` 同时接受前端契约的 `linkType` 别名。
  `links/list` 按 `sourceType=document|page|metric|dataSource` 返回双向关联，带
  `sourceName/targetName/stale/staleReason`（`missing`=目标确认不存在，`unreachable`=free-page
  暂时不可达；`documents/detail.pageLinks` 同样返回 `pageName/stale/staleReason`）。
  指标↔数据源新增数组 `fieldMappings [{sourcePath,metricField,transform}]`（落 `rq_metric_datasource.field_mappings`），
  旧 `fieldMapping` Map 保留兼容；`sourcePath` 相对数据源 `contract.responseData`；`env` 只接受 `test/pre/prod`。
- 页面索引：`rq_page_index`（MySQL）+ `rq_page_logic`（Mongo）从 PageSchema 派生，只存摘要 /
  元素类型 / 接口 / 字典 / 变量 / 数据源 code 与元素绑定，不复制整份 props。`rebuild` 可直接传
  `schema`，也可按 `env` 回查 free-page；`schemaHash` 含 `version` 与抽取器版本，未变化时返回
  `changed=false`，`force=true` 强制重建。发布回调已接线。
- 组件能力：`components/sync` 从 free-page 拉取**已发布**组件（`includeSchema=1`，分页 100，最多 2000）
  upsert `rq_component_capability`，并用 `ComponentContractDeriver` 从描述符派生
  `contract`（`{props,events,slots,binding,styleDefaults,examples}`，单列 JSON，四部分一起替换）。
  `props` 以点分路径为键、值为类型/控件/枚举/默认值/`binding`/`opaque`；`Title` 只是面板分组，
  `config.props` 补充未声明键的默认值。`schema_source=registry|manual` 的契约 sync 不覆盖。
  `components/list` 不返回契约明细，`components/detail` 返回（摊平为 propsSchema 等四个字段）。
  `semanticDesc` / `useWhen` 由 `component-semantics.json` 提供（见「组件语义」条），
  sync 时写入；平台侧 `description` 一般为空。
- 指标数据源绑定：`metrics/detail` 与 `links/data-source` 的返回带
  `dataSourceName/stale/staleReason`，名称与失效判定实时只读 free-page；语义同页面关联
  （`missing`=确认不存在，`unreachable`=暂时不可达）。
- 任务记录：`rq_job` 是导入 / 重建 / 向量化 / 页面索引的执行日志（同步执行也落行）。`jobs/list`
  按 `jobType/status/bizId/moduleId/pageId/userId` 过滤、按创建时间倒序；`jobs/detail?id=`
  查单条。`plan/generate/repair` 与 `queued/waiting_confirm` 为 P1 生成链路预留。
- 任务队列 `rq_task`（V17 建表、V18 加 progress/stage/cancel_requested）与 `rq_job` 是两件事：
  `rq_job` 是**执行日志**（同步调用也写），`rq_task` 是**异步队列**。当前只有
  `POST /api/knowledge/tasks/enqueue` 会往队列里放任务（导入/重建按钮仍走同步接口，
  前端要异步就自己调 enqueue）。要点：
  - `enqueue` 返回 `deduplicated=true` 表示**命中幂等键、没新建**（幂等键缺省 =
    `taskType + bizId + sha256(payload)`），此时返回的是已存在那条及其当前 `status`，
    前端别傻等它变 running；要重跑只能 retry failed/cancelled 或换 payload。
  - `document_reindex` / `embedding_rebuild` 入队前会校验 `rq_document` 存在（软删也算不存在），
    返回 1100；`page_index_rebuild` 的 bizId 在 free-page，不做入队校验。
  - Worker 每 `worker-interval-ms`（5s）最多 claim `max-per-round`（4）条，交给
    `executor-threads`（2）个线程执行，并发度由信号量卡住（不会领一堆任务耗光租约）；
    多实例靠 `FOR UPDATE SKIP LOCKED` 互斥，租约过期由 `recoverExpired` 回收。
  - 清理：`succeeded/cancelled` 按 `retention-days`（默认 30）删，`failed` 按
    `failed-retention-days`（默认 90）单独删 —— **失败任务不再跟着成功任务一起消失**，
    它是唯一的失败证据；`cleanup?days=` 入参 clamp 到 1–365。
- 内部接口：`/internal/**` **不经网关**，由 `InternalTokenInterceptor` 校验 `X-Internal-Token`，
  与 `knowledge.internal.token`（`KNOWLEDGE_INTERNAL_TOKEN`）恒定时间比较；**未配置时拒绝所有请求**。
  已接线：`POST /internal/knowledge/pages/index`（free-page 发布回调）与
  `POST /internal/knowledge/retrieve`（free-ai 取知识引用）。
- free-system 的 `POST /internal/users/names`（free-page 解析用户名用）同样由本服务的
  `InternalTokenInterceptor` 保护，凭证是 **`internal.token`（`INTERNAL_TOKEN`）**，未配置时拒绝。
  调用方 free-page 的 `UserNameClient` 用同一个 `internal.token` 发头；未配置或调用失败只降级为
  名称快照，不影响列表。注意它与 `knowledge.internal.token` 是两个独立配置，别混用。
  free-page 侧同名配置在 `application.yml` 与 `docs/nacos/free-page.yml`，两处都要改。
- ⚠️ `knowledge.*` 配置在 `free-knowledge/src/main/resources/application.yml` 与
  `docs/nacos/free-knowledge.yml` 各有一份，Nacos 覆盖本地，两处都要改。
- 上传 / Confluence 配置（同上，两处 yml 都要改）：`knowledge.upload.*`
  （`KNOWLEDGE_UPLOAD_*`：multipart 容器层 + 业务层字节上限、PDF 页数上限、扩展名白名单）与
  `knowledge.confluence.*`（`KNOWLEDGE_CONFLUENCE_*`）。Confluence 的 base-url / token 只从环境或
  Nacos 注入，**禁止从请求传入**；启用时 `host-allowlist` 必填且必须包含 base-url 的 host，
  pageId 必须纯数字、`_links.next` 必须同源且路径为 `/rest/api/content`、3xx 不跟随。
  ⚠️ 网关 `spring.codec.max-in-memory-size`（`GATEWAY_CODEC_MAX_IN_MEMORY_SIZE`，默认 60MB）
  必须不小于上传上限，否则 Spring Cloud Gateway 的 256KB 默认缓冲会直接拒绝大文件；
  前置 Nginx/SLB 需 `client_max_body_size 55m` 并放大同步接口读超时。
- `pg_data_source.contract`（JSON，可空）存数据源请求/响应契约，**只在
  `GET /api/dataSources/detail` 返回，列表不返回**；知识域字段映射以 `contract.responseData` 为根。
  `sql/V9__contract_fields.sql` 同时给 `rq_metric_datasource` 加 `field_mappings`；已有数据卷需手工执行：
  `docker exec -i free-mysql mysql -uroot -proot < sql/V9__contract_fields.sql`。
- 资源 code 唯一性：`sql/V10__resource_code_unique.sql` 给 `pg_data_source.code`、
  `pg_variable.code`、`pg_dict.dict_type` 加函数唯一索引（`IF(deleted=0, code, NULL)`，
  只约束未删除行）；服务层先预检查返回 **1101**，并发穿透由唯一索引兜底。已有数据卷需手工执行；
  脚本开头有重复检测 SQL，有重复时先清理（否则建索引失败）。
- 菜单类型：`sys_menu.type` 由 TINYINT 改为字符串枚举 `catalog` 目录 / `menu` 菜单 /
  `button` 按钮，`sql/V11__menu_type_enum.sql` 负责迁移（「有子节点的旧菜单」升为 catalog）；
  接口仍接受旧值 `1`=menu、`2`=button，响应一律返回字符串。已有数据卷需手工执行。

## API 约定（前端契约，改动即破坏联调）

- **只用 GET 和 POST**，不用 PUT / DELETE / PATCH，且**路径上不携带任何参数**。
  - `POST /api/xxx/list` —— 所有列表查询，分页 / 筛选条件放**请求体**（如 `PageListDTO`）。
    `POST /api/components/list` 额外支持 `status`（`draft`/`published`/`offline`/`deprecated`
    或 `0`–`3`，映射见 `ComponentServiceImpl.resolveStatus`）、`includeContent=1`
    （从 Mongo 补 `content`，列表默认不返回）与 `includeSchema=1`（从 Mongo 补
    system/business 描述符，供知识域同步契约，编辑器不需要）；`POST /api/dicts/list` 支持 `dictType`
    （`code` 为同义别名，二者都传以 `dictType` 为准）。组件列表 `type=system` 时按
    `sort asc, id asc` 排序，其它类别/不传 `type` 保持 `updatedAt desc, id desc`。
  - 组件 `childTypes` 在 create/update/import 做最小校验（`ComponentServiceImpl.normalizeChildTypes/
    validateChildTypes`）：`null`/`[]` 不限制；trim + 去重 + 忽略空串；`__none__` 不能与其它类型共存；
    其余必须存在于未删除的 `pg_component.code`，另允许结构节点 `Tab`（没有对应行）；只校验存在、
    不要求启用、不做环检测；import 的校验集合含「库里已有 code ∪ 本批全部 code」。
    **不要给 `Tab` 加 `pg_component` 行**（会改变 66 个系统组件的总数和前端目录）。
  - `/api/components/import` 更新已有 structured 组件时，若入参 `schema.config` 没有
    `loadingPlaceholder` 键，会保留旧 Mongo schema 里的该字段；入参显式给了则以入参为准。
    这条只作用于 import，`/components/update`（管理端恢复内置默认靠删字段）不受影响。
  - `GET /api/xxx/detail?id=1` —— 按 ID 取单条详情，id 走 **query param**。
  - `POST /api/xxx/create` —— 所有资源的新建统一走 `/create`（users / roles / menus / pages /
    templates / modules / components / dataSources / dicts / variables / styleSets）。
    不要再用裸 `POST /api/xxx`。例外：`POST /api/system` 是系统设置更新，不是新建。
  - `POST /api/xxx/update` / `delete` / `<action>` —— 写操作与业务动作（`publish`/`offline`/`rollback`/
    `copy`/`template`/`module`/`reset-password` 等），id 与参数一律在**请求体**（如 `PageActionDTO`）。
  - 少数单例 / 计算型读取保持 GET（`GET /api/auth/user`、`GET /api/system`、`GET /api/dashboard/*`）。
- **统一响应** `R<T> = { code, data, message }`（`free-common` 的 `R.ok()` / `R.fail()`）。
- **HTTP 状态码恒为 200**，业务成败看 `code` —— `GlobalExceptionHandler` 每个 handler 都标了
  `@ResponseStatus(HttpStatus.OK)`，网关 `AuthGlobalFilter` 返回 401 语义时实际写的是 200。
  前端**必须读 body 里的 code**，不要读状态码。
- 业务码（`ResultCode`）：0 成功 / 1001 参数失败 / 1002 未认证 / **1003 权限未同步（重登可自愈）** /
  **1004 无该功能权限（重登无用）** / 1100 不存在 /
  1101 已存在 / 1102 存在关联引用 / 1103 资源冲突（同一 Confluence 空间已有同步任务）/
  1200 业务校验失败 / 1201 Confluence 不可用（配置缺失，前端应禁用入口）/
  1202 Confluence 上游失败（可重试）/ 5000 服务端异常。
- ⚠️ **1003 与 1004 必须分开处理**（前端唯一依据，混用会让用户反复重登却永远进不去）：
  - `1003` = `sys:perm:{userId}` **缓存未命中**（TTL 2h，只在登录 / `GET /auth/user` 时写入）
    → 会话问题，提示「权限未同步，请重新登录」并给一键重登；
  - `1004` = 快照有效但**确实没有该权限码**，或资源级 ACL 拒绝
    （`PageAclServiceImpl` / `DocumentAclServiceImpl` 的 assert 全部返回 1004）
    → 授权问题，提示「联系管理员分配」，**不要引导重登**。
- ⚠️ **1002 是双语义的**：`/api/auth/exchange` 失败 = 兑换失败（前端**绝不能**触发刷新，应照常启动）；
  其他接口 1002 = access token 过期（前端应刷新令牌并重放）；`/api/auth/refresh` 自身失败 = 清凭据登出。
  所以前端分流依据是**请求 URL 排除名单**，不是 code 本身。`/api/auth/exchange` 失败只返回同一句文案
  （票据不存在/已用过/已过期不区分），避免被探测。
- 字段命名与前端 `packages/types`、mock 返回一致（驼峰）。分页响应 `{ list/rows, total }`。
- **时间字段统一序列化为 `yyyy-MM-dd HH:mm:ss`（北京时间）**，由 `free-common` 的 `JacksonConfig`
  全局配置；各服务启动类把 JVM 时区设为 `Asia/Shanghai`（容器默认 UTC，不设会偏 8 小时）。
  仅影响响应序列化，请求体仍按 Jackson 默认 ISO 解析。
- ⚠️ **唯一例外：`POST /api/ai/chat/stream` 成功时返回 `text/event-stream`**（`SseEmitter`），
  不是 `R`；流开始前的校验/配额/未配置错误仍是普通 JSON `R`。前端必须用 `fetch` + `ReadableStream`
  （`EventSource` 不能 POST、不能带 Authorization），并按响应 `Content-Type` 分流。事件协议见
  `docs/AI与知识域设计文档.md` 第一部分 §3.4。

## 数据层约定

- **雪花 ID**：MyBatis-Plus `id-type: assign_id`，跨服务统一。
- **软删除**：全局 `logic-delete-field: deleted`（0 正常 / 1 已删），所有删除默认软删。
  列表默认过滤已删项，查回收站传 `deleted: 1`。
  ⚠️ 查回收站时 `@TableLogic` 会强制追加 `deleted = 0`，用 wrapper 再拼 `deleted = 1` 只会恒空 ——
  必须走自定义 SQL（见 `PgPageMapper.selectDeletedPage` 的注释）。
- **存储分工**：结构化元数据进 MySQL（`pg_page`、`sys_user`…）；页面 / 模板 / 组件的
  大 JSON Schema 进 MongoDB（`page_schemas`、`page_schema_versions`、`template_schemas`、
  `component_schemas`、`component_contents`），Mongo 库名同为 `free_page`。
  `pg_component` 只存注册元数据：system/business 组件整份前端 Schema 存 `component_schemas`
  （`schema_ref` 引用），composite 组件结构存 `component_contents`（`content_ref` 引用）。**AI 会话另用 Mongo 库 `free_ai`**
  （`ai_conversations` / `ai_messages` / `ai_page_drafts`），不新增 MySQL 表，会话与 Plan 草稿都按网关注入的
  userId 隔离；`ai_page_drafts.planJson` 存 Plan 文本（不直接映射 JsonNode），TTL 索引按 `expiresAt` 7 天清理。
  **知识域独立库 `free_knowledge`**：结构化元数据在 MySQL（`rq_document` / `rq_document_version` /
  `rq_chunk` / `rq_metric` / `rq_metric_datasource` / 关联表 / `rq_page_index` / `rq_job`），
  原始 Markdown 与页面逻辑快照在 Mongo（`rq_doc_contents` / `rq_page_logic`）。`rq_chunk` 用
  InnoDB FULLTEXT + ngram 做中文关键词检索；P1 再引入 Qdrant 作为可重建的向量派生索引。
- **环境部署用指针表 `pg_page_env`**（`page_id + env → version`，写侧 env 是 `test` / `pre` / `prod`）：
  同一版本可被两个环境同时指向，`POST /api/pages/deploy` 只改指针、不建版本；`publish` 建新版本
  并顺带部署到目标环境（缺省 prod）；`offline` 传 env 只摘该环境指针（摘空后同时置 offline，避免旧回落语义复活），不传则清空全部。`GET
  /api/pages/published?env=` 支持 `dev` / `test` / `pre` / `prod`（缺省 prod）：
  `dev` **始终读 Mongo 工作副本**（未发布 / 已下线也可匿名读，不写指针，`publish`/`deploy`/`offline` 传 `dev` 返回 1001）；
  `test`/`pre`/`prod` 按指针取发布快照，**只要已部署就允许匿名读取**，未部署统一 1100；
  `prod` **仅在该页面完全没有环境指针时**回落旧语义（`status=published` + `pg_page.version`）。
  响应里的 `module.envs` 只返回 `envs[env]` 这一个配置对象（严格匹配、缺失为 `{}`，不做 `prd`→`prod` 别名），
  模块/数据源的 `interceptors` 会把 `valueByEnv[env]` 解析进 `value` 并删除 `valueByEnv`；
  拦截器条目（含 token 等敏感请求头）**原样保留、不丢弃**，环境兜底到真实凭据时也会下发
  ——取值逻辑在 `PageEnvSupport`，改公开读取语义先看它。
- **free-ai 不保存用户上传的输入 PageSchema**：只记 `pageId` / 输出 `schemaHash` / 字节数；
  上游 `reasoning_content` 只存字符数，不存原文。
- **Jackson**：`JacksonConfig` 只把包装类型 `Long` 序列化成字符串（防雪花 id 超 JS 安全整数精度丢失）。
  **不要注册 `Long.TYPE`** —— 那会把 `PageResult.total`、`LoginVO.expiresIn` 这类本应是数值的字段
  变成 JSON 字符串，前端算术运算会算错。
- 自动填充 `createdAt` / `updatedAt`，见各服务 `MybatisPlusConfig` 的 `MetaObjectHandler`。
- **Entity → VO 用 MapStruct**：Converter 放 `com.free.<svc>.convert`，一个聚合一个接口，
  `@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR,
  unmappedSourcePolicy = ReportingPolicy.IGNORE)`。
  - Converter **只做字段投影**：不查库、不调跨服务、不拼树。需要 service 回填的字段
    （`moduleIds`/`roleIds`/`moduleName`/`envs`/`schema`/`stale` 等）必须显式
    `@Mapping(target = "xxx", ignore = true)`，由 service 在拿到 VO 后 set。
  - `ERROR` policy 让新增 VO 字段在编译期暴露；空集合 / 计数默认值用 `defaultExpression`
    保持 `[]` / `0` 契约，不要依赖手写三元表达式。
  - `Long → String` 由 MapStruct 自动转换（null 保持 null），**不要**注册全局格式器。
  - DTO → Entity（create/update 的「只覆盖非空字段」语义）**不要**交给 MapStruct，仍手写。

## Redis Key（设计文档 §3.4）

`auth:token:blacklist:{jti}`、`auth:refresh:{sha256(rt)}`、`auth:refresh:family:revoked:{familyId}`、
`auth:session:epoch:{userId}`、`auth:ticket:{ticket}`（60s，跨应用一次性登录票据，兑换即 GETDEL）、
`sys:perm:{userId}`（逗号分隔权限码，2h）、`sys:dict:{dictType}`、
`page:schema:published:{pageId}`（**未实现**）、`sys:settings`；
AI：`ai:quota:req:{userId}:{yyyyMMdd}`、`ai:quota:tok:{userId}:{yyyyMMdd}`、
`ai:lock:stream:{userId}`（**ZSET**，member=流 token、score=该流过期时间戳；上限
`ai.limits.max-streams-per-user` 默认 3，120s 心跳每 15s 续期，进程卡死后过期位被下次 acquire 清理）。

## 尚未接线的脚手架（别误以为已完成）

- **`@RequirePerm` 只覆盖少数接口**。注解 + `RequirePermAspect`（读 `sys:perm:{userId}` 校验权限码，
  `*` 表示 admin 全量）已接线，已标注的权限码：
  - free-knowledge 文档：`knowledge:doc:upload|update|delete|acl`（`DocumentController` / `DocumentAclController`）；
  - free-knowledge 任务中心：`knowledge:task:view`（list/detail/stats）、`knowledge:task:manage`
    （enqueue/retry/cancel/cleanup，cleanup 物理删行）；
  - free-knowledge 运维动作：`knowledge:ops:manage`（`embedding/rebuild`、`page-index/rebuild`、`components/sync`）；
  - free-ai 生成质量：`ai:eval:run`（发起/取消/领取/上报评测任务）、`ai:eval:manage`
    （能力规则、质量判据、建议裁决、变体裁决）。见 `sql/V23__ai_eval_permissions.sql`。
  新增权限点必须在 `sql/` 里补 `sys_menu`（`type='button'`）种子，参考 `V14__button_permissions.sql` /
  `V19__knowledge_ops_permissions.sql`；已有数据卷需手工执行。
  ⚠️ 写这种种子脚本有两个坑（V19 已处理，照抄即可）：
  1. `V19` 字典序早于 `V1__init_*`（`9` < `_`），全新数据卷上 `sys_menu` 还不存在 —— 脚本必须
     先查 `information_schema` 再决定是否执行，否则建库阶段直接中断；全新数据卷要等 V1 建完再补跑。
  2. 中文 label **不要写成直字面量**：Windows PowerShell 5.1 用 `Get-Content -Raw | docker exec -i mysql`
     会以 GBK 读 UTF-8 文件，写入双重编码乱码（`V16__fix_button_permission_labels.sql` 就是补救
     `V14` 的同款问题）。一律写 `CONVERT(0xE4BB... USING utf8mb4)`；也不要把 `0x...` 赋给变量再
     `CONCAT` 进 PREPARE 语句 —— 那是 binary，拼出来是原始字节而不是字面量。
     执行用 `cmd /c "docker exec -i free-mysql mysql -uroot -proot < sql\Vxx.sql"`（传原始字节）。
  ⚠️ `RequirePermAspect` 在 `sys:perm:{userId}` **缓存未命中时回 1003**（不查库），
  快照有效但没有该码回 **1004**；
  直连业务服务的脚本（如 `scripts/check-reference-selection.py` 用 `X-User-Id` 模拟身份）要求该用户先从
  free-system 登录过一次以写入缓存。
  分流逻辑由 `free-common` 的 `RequirePermAspectTest` 锁住（5 个用例覆盖 1002/1003/1004/`*`/命中）。
  其余接口（页面 / 数据源 / 字典 / 指标 / 关联 / 检索等）仍只靠「网关鉴权 + 登录态」保护，
  **没有细粒度权限校验**。
- **`@AuditLog` 只覆盖 free-system 的写操作**。`AuditAspect`（SpEL 解析 `targetId` / `detail`，
  落 `sys_log`）在 free-system 里已接线：用户 / 角色 / 菜单的增删改、重置密码、系统设置更新、
  票据签发都标了注解。`refresh` 按设计**不记**审计（噪音）。切面只在 free-system，
  free-page 的写操作（页面发布 / 删除等）仍无审计；失败的调用也不写日志（只在 `proceed()` 成功后记录）。
- **渲染缓存 / 页面热缓存 / 网关限流均未实现**（见 `docs/并发安全与分布式锁设计文档.md` §3.5 埋坑清单）。
- **并发控制尚未落地（free-page）**：free-page 无 Redisson、无 `tryLock`、无 `setIfAbsent`。
  该文档的核心结论是：绝大多数「并发问题」**不该用分布式锁解**（该用单命令原子化 / 唯一索引 / 乐观锁），
  真正需要分布式锁的只有 2 项，且都在 free-page。`MybatisPlusConfig` 里**没有注册
  `OptimisticLockerInnerInterceptor`** —— 页面保存的乐观锁是待办。动手加锁前先读那份文档。
  free-ai 的配额/单用户流锁是 Redis Lua（`SET NX PX` + compare-and-delete），只在 AI 范围内使用，
  不影响上述结论。

## 安全边界（改动前务必确认）

- 业务服务**不得发布端口到宿主机**（compose 用 `expose`）。发布即等于开放 `X-User-Id` 伪造入口。
- 网关 CORS 由 `cors.allowed-origins` 控制，默认 `*`（**开发期妥协**）。生产必须改为显式域名列表
  （只改 `CORS_ALLOWED_ORIGINS` 环境变量即可，不用改代码）。CORS 拒绝的表现是 **403 + 空 body + 无日志**，
  排障时别误判成业务 403。
- `jwt.secret` 的默认值是刻意保留的开发期妥协，**上生产前必须通过环境变量收紧**。
- `GET /api/pages/published?env=dev` 会**匿名返回未发布的工作副本**（产品需求：开发预览）。
  这等于草稿 / 已下线页面可被任何知道 pageId 的人读取；若生产要收紧，应改为 `dev` 需要登录态。
  另外该接口现在**原样下发拦截器里的 token**，模块默认值里不要放可用凭据。
- `AI_API_KEY` 曾以明文出现在沟通记录中，**上生产前必须到上游网关轮换**。当前**允许**在
  `application.yml` / `docs/nacos/free-ai.yml` 里保留一个内网开发用默认值（原因见「AI（free-ai）要点」
  的密钥说明）；生产必须把默认值改回空 `${AI_API_KEY:}` 并在 Nacos 配正式密钥。
  `free-ai` 的 `host-allowlist`
  为空时信任当前 `base-url`；非空时必须包含其 host，防止配置被改成 SSRF 目标；
  `allow-insecure-base-url=true` 仅因内网 HTTP，HTTPS 上游应关闭。
- SSE 链路：`/api/ai/chat/stream` 最长 180s。网关只对该路由放宽响应超时；前置 Nginx/SLB 必须关闭
  响应缓冲（`proxy_buffering off`）并放大读超时，否则前端会收到一次性整包。

## 设计文档

`docs/` 保留 15 份现行文档 + `nacos/`、`openapi/` 两个工具目录（代码与文档冲突时以**代码**为准，
改动方向以文档为参考）。按主题分三组：

**后端设计与导读**

- `SpringCloud后端服务设计文档.md` —— 架构、表/集合、API 契约（§4）、认证（§5）、部署（§6）、附录 B 接口总览。
- `AI与知识域设计文档.md` —— 一部分 free-ai（架构/SSE/场景/prompt/Mongo/Redis/配额）；
  二部分知识上传与 Confluence（解析器 SPI、来源追踪）；三部分语义注入与指标关联。SSE 协议引用「§3.4」。
- `核心代码导读-AI与知识库.md` —— 按调用链读代码：SSE 收尾、校验与修复、场景注册、知识检索与注入。
- `并发安全与分布式锁设计文档.md` —— 并发问题分类与「何时该/不该用分布式锁」，动手改并发前必读。
- `资料库P2-P3路线图.md` —— 当前基线与缺口、P2 待办与排期、P3 提案、里程碑验收。

**前端契约**

- `前端对接文档.md` —— AI 接入（SSE 解析/类型/校验/会话/重试/常见坑）、页面多环境部署、
  知识上传与 Confluence、P2-0 生成绑定与诊断。
- `Agent前端对接-完整版.md` —— Agent 服务完整契约（会话整理 §8.7、run 生命周期、审批、参考图）。
- `前端对接-图片识别.md` / `前端对接-知识库语雀导入.md` —— 两个外部能力的专项契约，可整份交出。
- `前端对接-P2权限改动清单.md` / `前端对接-P2生成修复清单.md` / `前端待办-知识库三页改造.md` —— 待办清单。

**生成质量与自成长**

- `生成质量-总体设计.md` —— **唯一权威**：指标取舍、3 页签（记忆/质量/评测；2026-12-16 起，对外名「Agent 记忆」）、判据四层、eval 归宿、闭环与效果回写、
  多轮评测、变体 A/B、落地记录、部署运维、踩坑清单。
- `前端对接-生成质量-完整版.md` —— **本模块前端唯一现行契约**（接口/字段/空态/错误码/改造清单）。
- `前端改造清单-生成质量.md` / `前端对接-评测模块重构*.md` 等 —— 历史阶段文档，以 `前端对接-生成质量-完整版.md` 为准。
- `Agent记忆-用已迁移页面提升方案.md` —— 2026-12-18 陕西 20 页训练方案与物料统一接入（参考页/规则/评测/物料按模块映射/Agent 只读工具），种子在 `agent-memory-seed.json`。

完整文档索引与维护约定见 `docs/README.md`。**不再新增阶段性文档**：结论并入上述文档后即删除，
**同一主题只留一份权威文档**，历史版本查 `git log -- docs/`。
