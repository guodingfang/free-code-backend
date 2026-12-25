# IDE 重启后 embedding 不可用 / 内部接口 1002 的根因与修复（2026-12-25）

## 1. 现象

每次从 OpenIDEA 重启 free-knowledge（8084）后，向量运维页「连接测试」都显示：

```
连接测试  不可用
模型 BAAI/bge-m3   维度 —   耗时 0 ms
返回: embedding 未启用
```

同时 `/internal/knowledge/**` 返回 `1002 内部接口未启用：knowledge.internal.token 未配置`
（free-ai 的参考页/引用/指标又会静默为空，和 12-24 修过的问题一样）。
用 `scripts/run-knowledge-dev.ps1`（不带 `-SkipEmbedding`）启动则一切正常 —— 也就是说
**同一个 jar / 同一份代码，换个启动方式就不可用**。

## 2. 根因：IDE 直接 Run 不加载仓库 `.env`

- 2026-12-25 08:37 的 8084 进程由 OpenIDEA 启动：
  `...\ai.l0ng.openidea\cache\<hash>\build\java-build\_root\out\com.free.free-knowledge\classes` +
  缓存里编译的各模块 classes，而不是 `java -jar`，也不是 `scripts/run-*.ps1`。
- 读取该进程的 PEB：`cwd = D:\work\fx-project\free\free-code`（仓库根），
  **环境变量里没有任何 `KNOWLEDGE_*` / `QDRANT_*` / `AI_API_KEY`**。
  OpenIDEA 日志显示它只是 `mvn -B` 编译后直接 `java -cp ...classes KnowledgeApplication`。
- 本地配置只在 gitignored 的仓库根 `.env` 里，脚本启动时会注入进程环境；
  IDE 启动不会。于是回落到 `application.yml` 的默认值：
  - `knowledge.embedding.enabled=${KNOWLEDGE_EMBEDDING_ENABLED:false}` → **false**
  - `base-url=${KNOWLEDGE_EMBEDDING_BASE_URL:}` → 空（`configured=false`）
  - `model=${KNOWLEDGE_EMBEDDING_MODEL:BAAI/bge-m3}` → 页面上看到的就是这个默认值
  - `knowledge.internal.token=${KNOWLEDGE_INTERNAL_TOKEN:}` → 空 → `/internal/**` 全 1002

这不是 Ollama / Qdrant 或代码问题：本机 Ollama 11434（`bge-m3`）与 Qdrant 6333（`rq_chunks_v1`）都正常，
5,576 个切块也全部已向量化。CLAUDE.md 早就写了「别 IDE 裸启动 free-knowledge」，但靠人记住脚本不可靠。

## 3. 修复：各服务 `application.yml` 用 `spring.config.import` 加载 `.env`

在 `free-ai` / `free-page` / `free-system` / `free-knowledge` / `free-eval` 的 `application.yml`
的 `spring:` 下加：

```yaml
spring:
  config:
    import:
      - optional:file:../.env[.properties]
      - optional:file:../.env.local[.properties]
      - optional:file:./.env[.properties]
      - optional:file:./.env.local[.properties]
```

- `[.properties]` 扩展名提示让 Spring 按 properties 解析 `.env`（否则 `.env` 后缀不识别）；
  `optional:` 表示文件不存在就跳过（生产容器不受影响）。
- 后面的条目优先级更高：`.env.local` 覆盖 `.env`；`./`（仓库根 / 当前目录）覆盖 `../`（模块目录启动时用）。
- 优先级：**系统环境变量 > `.env.local` > `.env` > `application.yml`**（Spring 配置数据天然低于环境变量），
  所以脚本显式设置的变量仍然优先。
- 上面 4 个条目覆盖两种 cwd：仓库根（OpenIDEA 实测 cwd、`java -jar`、脚本）和模块目录
  （`mvn -pl xxx spring-boot:run`，此时 `../.env` 命中）。
- **为什么放 `application.yml` 而不是 free-common 的 `EnvironmentPostProcessor`**：
  最初写过一个 EPP（放在 `free-common`，`spring.factories` 注册），单测和 jar 启动都验证通过；
  但 OpenIDEA 的构建日志显示它只构建被启动的模块（`-pl com.free:free-ai` 之类），
  只拷贝该模块的 resources，`free-common` 的 out 目录里没有新增类/资源（复核：08:37 free-ai 重编后，
  `free-common` 的 class 时间仍是 12-23）。换句话说公共模块的改法在 IDE 按模块启动时不生效；
  放在目标模块自己的 `application.yml` 里，每次启动该模块都会重新拷贝 resources，必然生效。EPP 已移除。

本机新增 `.env.local`（`.gitignore` 的 `.env.*` 已覆盖，不提交）：

```
KNOWLEDGE_EMBEDDING_BASE_URL=http://localhost:11434/v1
KNOWLEDGE_EMBEDDING_READ_TIMEOUT=120s
KNOWLEDGE_EMBEDDING_BATCH_SIZE=4
QDRANT_URL=http://localhost:6333
```

为什么需要它：`.env` 里的 `http://ollama:11434/v1` 是 compose 容器内主机名，宿主机上解析不了；
脚本会在加载 `.env` 后显式改成 localhost，IDE 启动则需要 `.env.local` 做同样的覆盖并补上
`QDRANT_URL` / 读超时 / 批量。已确认 `docker compose config` 仍输出 `ollama:11434` / `qdrant:6333`，
**compose 不会读 `.env.local`**，不影响容器侧。

`free-ai`（`KNOWLEDGE_INTERNAL_TOKEN`）、`free-page`（知识库检索 token）也加了同样的 import；
网关的占位符（`JWT_SECRET` / `CORS_ALLOWED_ORIGINS` 等）本来也不在 `.env` 里，未加。

## 4. 验证

1. 模拟 OpenIDEA 场景：清空本会话 `KNOWLEDGE_*` / `QDRANT_*` 环境变量，从仓库根执行
   `java -jar free-knowledge/target/free-knowledge-0.0.1-SNAPSHOT.jar --server.port=18084`
   （并关闭 Nacos 注册避免污染路由）：
   - `/api/knowledge/embedding/status`：`enabled=true, configured=true, model=bge-m3, dimension=1024,
     chunkTotal=5576, embedded=5576`
   - `/api/knowledge/embedding/probe`：`available=true, dimension=1024`（确认走的是 `.env.local` 的
     `localhost:11434`，`.env` 里的 `ollama` 主机名在宿主机解析不了，会 probe 失败）
   - 仅在 `application.yml` 的 import 生效、上一版 EPP 被 `-Dfree.dotenv.enabled=false` 关掉的情况下
     复测通过，说明 import 方案本身成立、不依赖公共模块代码。
   - 带 `X-Internal-Token` 调 `/internal/knowledge/pages/reference`：`code=0` 返回参考页
   （修复前 8084 返回 `1002 内部接口未启用`）。
   - 测试进程已停止，未占用 18084。
2. 当前 08:37 启动的 8084/8083 等旧进程仍是修复前的状态（不吃新代码），
   **从 OpenIDEA 重新 Run 后生效**（目标模块的 resources 会被重新拷贝）。

## 5. 相关改动

- `free-knowledge` / `free-ai` / `free-page` / `free-system` / `free-eval` 的 `application.yml`：
  新增 `spring.config.import`（4 个 optional:file 条目）
- `CLAUDE.md`：启动说明改为「IDE 直接 Run 也会自动读 `.env` + `.env.local`」，保留模型名 `bge-m3` 的提醒
- `.env.example`：顶部加 `.env.local` 说明
- `.env`（本地，已忽略）：补回 `KNOWLEDGE_EMBEDDING_ENABLED=true`（12-24 已在注释行里失效过一次）
- `.env.local`（本地，已忽略）：宿主机覆盖（见 §3）
