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

## 3. 修复：应用启动时自动加载 `.env`（free-common，所有服务生效）

新增 `free-common/src/main/java/com/free/common/config/DotEnvEnvironmentPostProcessor.java`，
在 `free-common/src/main/resources/META-INF/spring.factories` 注册
（`EnvironmentPostProcessor`，`Ordered` 在 `ConfigDataEnvironmentPostProcessor` 之后执行）：

- **查找**：从当前 `user.dir` 逐级向上（最多 6 层）找最近的 `.env`；可用 `-Dfree.dotenv.file=<path>` 指定。
  OpenIDEA 的 cwd 是仓库根，直接命中；从模块目录启动也能向上找到。
- **`.env.local` 叠加**：同目录若有 `.env.local`，覆盖 `.env` 同名键。
- **优先级**：系统环境变量（含进程环境、-D 参数）> `.env.local` > `.env` > `application.yml`。
  采用 `addAfter("systemEnvironment")`，显式设置的 env 永远优先。
- **解析**：`KEY=VALUE`，忽略空行/`#` 注释（包括注释行里碰巧出现的 `KEY=value`），去成对引号，
  跳过 `export ` 前缀；不做 `${}` 展开。
- **测试隔离**：`surefire.test.class.path` 存在时跳过（Maven 单测不受开发者本机 `.env` 影响）。
- **可关闭**：`-Dfree.dotenv.enabled=false`。
- **日志**：启动时打印（DeferredLog，保证能落到 logback）
  `已加载本地环境变量文件 <path> + .env.local（15 项；系统环境变量优先）`，
  以后一眼能看出有没有加载。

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

因为放在 `free-common`，`free-ai`（`KNOWLEDGE_INTERNAL_TOKEN`）、`free-page` 等同样受益；
网关不依赖 `free-common`，但它的占位符（`JWT_SECRET` 等）本来也不在 `.env` 里，无需处理。

## 4. 验证

1. `mvn -o -pl free-common test` → **34 通过**（新增 5 条：解析注释/引号/export、`.env.local` 覆盖、
   优先级在 env 与配置文件之间、向上查找、找不到返回空）。
2. 模拟 OpenIDEA 场景：清空本会话 `KNOWLEDGE_*` / `QDRANT_*` 环境变量，从仓库根执行
   `java -jar free-knowledge/target/free-knowledge-0.0.1-SNAPSHOT.jar --server.port=18084`
   （并关闭 Nacos 注册避免污染路由）：
   - 启动日志：`已加载本地环境变量文件 D:\...\free-code\.env + .env.local（15 项；系统环境变量优先）`
   - `/api/knowledge/embedding/status`：`enabled=true, configured=true, model=bge-m3, dimension=1024,
     chunkTotal=5576, embedded=5576`
   - `/api/knowledge/embedding/probe`：`available=true, dimension=1024, latencyMs≈5400`（冷启动）
   - 带 `X-Internal-Token` 调 `/internal/knowledge/pages/reference`：`code=0` 返回参考页
   （修复前 8084 返回 `1002 内部接口未启用`）
   - 测试进程已停止，未占用 18084。
3. 当前 08:37 启动的 8084/8083 等旧进程仍是修复前的状态（不吃新代码），**从 OpenIDEA 重新 Run 后生效**；
   该 Run 会先重新编译 `free-common`。

## 5. 相关改动

- `free-common/.../DotEnvEnvironmentPostProcessor.java`（新增）
- `free-common/src/main/resources/META-INF/spring.factories`（新增）
- `free-common/.../DotEnvEnvironmentPostProcessorTest.java`（新增 5 条）
- `CLAUDE.md`：启动说明改为「IDE 直接 Run 也会自动读 `.env` + `.env.local`」，保留模型名 `bge-m3` 的提醒
- `.env.example`：顶部加 `.env.local` 说明
- `.env`（本地，已忽略）：补回 `KNOWLEDGE_EMBEDDING_ENABLED=true`（12-24 已在注释行里失效过一次）
- `.env.local`（本地，已忽略）：宿主机覆盖（见 §3）
