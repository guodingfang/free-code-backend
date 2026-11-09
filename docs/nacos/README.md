# Nacos 配置导入说明

## 配置文件说明

| 文件 | Data ID | Group | 说明 |
|---|---|---|---|
| `free-system.yml` | free-system.yml | DEFAULT_GROUP | 系统服务配置 |
| `free-page.yml` | free-page.yml | DEFAULT_GROUP | 页面服务配置 |
| `free-knowledge.yml` | free-knowledge.yml | DEFAULT_GROUP | 知识服务配置（内部接口凭证走环境变量） |
| `free-ai.yml` | free-ai.yml | DEFAULT_GROUP | AI 服务配置（密钥走环境变量） |
| `free-gateway.yml` | free-gateway.yml | DEFAULT_GROUP | 网关服务配置 |

## 导入方式

### 方式一：Nacos 控制台（推荐）

1. 打开 Nacos 控制台：http://localhost:8848/nacos
2. 默认账号：`nacos` / `nacos`
3. **先切换命名空间**：顶部切换到 `1406c240-110c-4b5a-834b-91e9d1f18450`（开发环境）
4. 左侧菜单 → **配置管理** → **配置列表**
5. 点击 **+** 创建配置
6. 填写 Data ID、Group（DEFAULT_GROUP），选择 YAML 格式
7. 将对应文件内容粘贴进去，点击发布

### 方式二：Nacos OpenAPI

```bash
# free-system
curl -X POST "http://localhost:8848/nacos/v1/cs/configs" \
  -d "dataId=free-system.yml&group=DEFAULT_GROUP&type=yaml" \
  --data-urlencode "content@docs/nacos/free-system.yml"

# free-page
curl -X POST "http://localhost:8848/nacos/v1/cs/configs" \
  -d "dataId=free-page.yml&group=DEFAULT_GROUP&type=yaml" \
  --data-urlencode "content@docs/nacos/free-page.yml"

# free-ai
curl -X POST "http://localhost:8848/nacos/v1/cs/configs" \
  -d "dataId=free-ai.yml&group=DEFAULT_GROUP&type=yaml" \
  --data-urlencode "content@docs/nacos/free-ai.yml"

# free-knowledge
curl -X POST "http://localhost:8848/nacos/v1/cs/configs" \
  -d "dataId=free-knowledge.yml&group=DEFAULT_GROUP&type=yaml" \
  --data-urlencode "content@docs/nacos/free-knowledge.yml"

# free-gateway
curl -X POST "http://localhost:8848/nacos/v1/cs/configs" \
  -d "dataId=free-gateway.yml&group=DEFAULT_GROUP&type=yaml" \
  --data-urlencode "content@docs/nacos/free-gateway.yml"
```

## 环境变量说明

配置中使用 `${VAR:default}` 语法，运行时通过环境变量覆盖默认值：

| 变量 | 说明 | 默认值 |
|---|---|---|
| `NACOS_NAMESPACE` | Nacos 命名空间 ID | 1406c240-110c-4b5a-834b-91e9d1f18450 |
| `MYSQL_HOST` | MySQL 地址 | 127.0.0.1 |
| `MYSQL_PORT` | MySQL 端口 | 3306 |
| `MYSQL_USER` | MySQL 用户名 | root |
| `MYSQL_PASSWORD` | MySQL 密码 | root |
| `MONGO_HOST` | MongoDB 地址 | 127.0.0.1 |
| `MONGO_PORT` | MongoDB 端口 | 27017 |
| `REDIS_HOST` | Redis 地址 | 127.0.0.1 |
| `REDIS_PORT` | Redis 端口 | 6379 |
| `JWT_SECRET` | JWT 签名密钥 | free-code-default-secret-key-2024 |
| `NACOS_ADDR` | Nacos 地址 | 127.0.0.1:8848 |
| `AI_API_KEY` | AI 网关密钥（free-ai）；旧名 `DEEPSEEK_API_KEY` 可回退 | 空；缺失时 AI 接口返回 1200 |
| `AI_BASE_URL` | 标准对话接口网关地址（free-ai） | http://192.168.9.188:13000/v1 |
| `AI_DEFAULT_MODEL` | 默认模型（free-ai，示例 `deepseek-flash`） | deepseek-flash |
| `AI_MODELS` | 逗号分隔的模型白名单（free-ai） | deepseek-flash,deepseek-v4-pro,deepseek-v4-flash |
| `AI_HOST_ALLOWLIST` | 逗号分隔的 host 白名单（free-ai）；为空信任当前 `AI_BASE_URL` | 空 |
| `AI_ALLOW_INSECURE_BASE_URL` | 允许 HTTP 上游（free-ai） | true |
| `AI_ENABLED` | AI 总开关（free-ai） | true |
| `KNOWLEDGE_INTERNAL_TOKEN` | free-knowledge `/internal/**` 调用凭证；free-page 发布回调使用同一值 | 空（内部接口全部拒绝，回调跳过） |
| `KNOWLEDGE_EMBEDDING_ENABLED` | 启用向量检索（free-knowledge） | false |
| `KNOWLEDGE_EMBEDDING_BASE_URL` | embeddings 兼容地址（含 `/v1`） | 空；compose 内为 `http://ollama:11434/v1` |
| `KNOWLEDGE_EMBEDDING_API_KEY` | embedding 独立密钥，禁止复用 `AI_API_KEY` | 空（本地 Ollama 无需密钥） |
| `KNOWLEDGE_EMBEDDING_MODEL` | embedding 模型名 | `BAAI/bge-m3`；compose 内为 `bge-m3` |
| `KNOWLEDGE_EMBEDDING_DIM` | 期望向量维度 | 1024 |
| `KNOWLEDGE_EMBEDDING_BATCH_SIZE` | 单批切块数，本地 CPU 建议 4 | 16（compose 内 4） |
| `KNOWLEDGE_EMBEDDING_READ_TIMEOUT` | embedding 读超时，本地 CPU 建议 120s | 15s（compose 内 120s） |
| `QDRANT_ENABLED` | 启用 Qdrant 派生索引（free-knowledge） | false |
| `QDRANT_URL` | Qdrant 地址 | 空；compose 内为 `http://qdrant:6333` |
| `QDRANT_API_KEY` | Qdrant API key，必须与 Qdrant 服务一致 | `free-code-qdrant-dev`（开发默认） |

## 注意事项

- Docker Compose 部署时，环境变量已在 `docker-compose.yml` 中配置好；本地可在仓库根目录复制
  `.env.example` 为 `.env` 填值，compose 会自动读取（`.env` 已被 `.gitignore` 忽略）
- 本地 `mvn -pl free-ai spring-boot:run` / IDEA 运行需先让进程拿到 `AI_API_KEY`：
  `set -a; . ./.env; set +a`，或设为系统用户环境变量（IDEA 需重启才能读到）
- 修改 Nacos 配置后，服务会自动热更新（部分配置如数据源需要重启）
- JWT_SECRET 在 free-system 和 free-gateway 中必须一致
- `free-ai.yml` 与 `free-ai/src/main/resources/application.yml` 各有一份 AI 配置，Nacos 会覆盖本地；
  改 prompt 外的配置时两处都要同步，否则本地对、线上错
- `free-page.yml` 与 `free-knowledge.yml` 各有一份 `knowledge.internal.token`；两处必须同时导入
  且 `KNOWLEDGE_INTERNAL_TOKEN` 一致，否则发布回调会因 1002 被 free-knowledge 拒绝
  （仅告警，不影响发布，但页面索引不会自动更新）
- **新增/升级 AI 场景后必须重新导入 `free-ai.yml`**：`SceneRegistry` 启动时会校验每个已注册场景
  都存在 `ai.scenes.<code>` 配置，缺失会导致 free-ai 启动失败。临时本地验证可加
  `--spring.cloud.nacos.config.enabled=false`
- 真实 `AI_API_KEY` 只放环境变量 / 启动配置，禁止提交到仓库或写进 Nacos 配置文件
- free-ai 的 `host-allowlist` 为空时信任当前 `AI_BASE_URL`；非空时必须包含其 host，否则启动失败（防 SSRF）
