# Nacos 配置导入说明

## 配置文件说明

| 文件 | Data ID | Group | 说明 |
|---|---|---|---|
| `free-system.yml` | free-system.yml | DEFAULT_GROUP | 系统服务配置 |
| `free-page.yml` | free-page.yml | DEFAULT_GROUP | 页面服务配置 |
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

## 注意事项

- Docker Compose 部署时，环境变量已在 `docker-compose.yml` 中配置好
- 修改 Nacos 配置后，服务会自动热更新（部分配置如数据源需要重启）
- JWT_SECRET 在 free-system 和 free-gateway 中必须一致
