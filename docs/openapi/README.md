# Free-Code 前端接口文档

> 2026-11-06 · 由各服务的 Knife4j / SpringDoc 注解自动导出合并，与代码同源，非手工维护

> 本版已包含 P1 先规划后生成（`/api/ai/page/plan`、`/plan/confirm`、`/plan/reject`、`/page/generate`）
> 与 free-knowledge 全部对外接口（文档 / 检索 / 指标 / 关联 / 页面索引 / 组件能力 / 任务 / 向量），
> 以及 P2 文档上传与 Confluence 导入（`documents/upload`、`documents/confluence/import|sync`）。
> `/internal/**` 与 `/health` 不属于前端契约，已在合并时剔除。

## 文件说明

| 文件 | 用途 |
|---|---|
| **`free-code-api.json`** | **交付给前端的文件**。OpenAPI 3.0.3 规格，导出时点 126 个路径 / 127 个接口 |
| `export.sh` | 重新导出（代码改动后重跑，不要手改 JSON） |
| `merge-openapi.py` | 合并逻辑，被 `export.sh` 调用 |
| `README.md` | 本文 |

> AI 接口的流式协议、`fetch` 解析示例、TypeScript 类型与常见坑，见 `docs/前端对接文档.md`。

## 快速开始

把 `free-code-api.json` 导入任意支持 OpenAPI 3 的工具：

- **Apifox**：项目设置 → 导入数据 → OpenAPI/Swagger → 选择文件
- **Postman**：Import → Files → 选择文件
- **Insomnia**：Import Data → From File → 选择文件
- **在线查看**：https://editor.swagger.io 粘贴文件内容

导入后接口会按 28 个业务分组（页面管理、知识文档、AI 助手、AI 页面规划…）自动归类。

---

## 调用约定

这三条是踩坑高发区，建议先看完再动手。

### 1. 统一入口

所有请求走网关：

```
http://localhost:8080
```

规格里的路径**已经包含 `/api` 前缀**，直接拼接即可，例如 `http://localhost:8080/api/pages/list`。

> 网关按 `/api/xxx/**` 前缀分流到 free-system / free-page / free-ai / free-knowledge 四个服务，前端无需关心具体是哪个服务提供的能力。

### 2. ⚠️ 必须用 `code` 判断成败，不能看 HTTP 状态码

统一响应体：

```json
{ "code": 0, "message": "成功", "data": { } }
```

**业务成功和业务失败都返回 HTTP 200。** 网关的鉴权失败、参数校验失败、业务异常，全部由 `GlobalExceptionHandler` 和 `AuthGlobalFilter` 显式包成 HTTP 200 + 上面的信封（代码依据：`GlobalExceptionHandler` 每个 handler 都标了 `@ResponseStatus(HttpStatus.OK)`；`AuthGlobalFilter:122` 硬编码 `setStatusCode(HttpStatus.OK)`）。

**如果按 HTTP 状态码判断，token 过期会被当成请求成功。** 正确写法：

```js
const res = await fetch(url, { headers });
const body = await res.json();          // 恒为 JSON 信封
if (body.code !== 0) throw new ApiError(body.code, body.message);
return body.data;
```

> **唯一例外：`POST /api/ai/chat/stream`。** 成功时返回 `Content-Type: text/event-stream`，不是 JSON 信封；
> 流开始前的校验/配额/未配置错误仍是上面的 JSON `R`。前端要用 `fetch` + `ReadableStream`（`EventSource`
> 不能 POST、不能带 `Authorization`），并按响应 `Content-Type` 分流。事件协议见
> `docs/AI与知识域设计文档.md` §3.4。

错误码表：

| code | 含义 | 前端建议处理 |
|---|---|---|
| `0` | 成功 | — |
| `1001` | 参数校验失败 | 把 `message` 显示在表单上 |
| `1002` | 未认证 / token 无效或过期 | **触发刷新 token；失败则跳登录页** |
| `1003` | 权限缓存未同步（会话问题，重登可自愈） | 提示「权限未同步，请重新登录」并给一键重登，**不要跳登录页** |
| `1004` | 确实没有该功能权限 / 资源 ACL 拒绝 | 提示「联系管理员分配」，**不要引导重登**（重登无用） |
| `1100` | 资源不存在 | 提示并返回列表 |
| `1101` | 资源已存在 | 提示重名等 |
| `1102` | 存在关联引用 | 提示先解除关联 |
| `1200` | 业务校验失败 | 显示 `message` |
| `5000` | 服务端未知异常 | 通用错误提示 |

**只有基础设施层故障才会出现非 200 的 HTTP 状态**，这些情况响应体可能不是上面的信封，需要单独兜底：`404`（路径拼错/未匹配路由）、`503`（服务未注册到注册中心）、`504`（上游超时）。

### 3. 鉴权

流程：

```
POST /api/auth/login  { username, password }
   → { token, expiresIn, refreshToken, user }
   → 后续请求带 Authorization: Bearer {token}
```

- token 过期（`code=1002`）→ `POST /api/auth/refresh` 带 refreshToken 换新的
- 登出 → `POST /api/auth/logout`

有效期一律**读登录返回的 `expiresIn` 字段**，不要在前端硬编码（服务端可调）。

**无需 token 的公开接口**（已在规格中标记为免鉴权，Swagger UI 上会显示小锁为打开状态）：

| 接口 | 说明 |
|---|---|
| `POST /api/auth/login` | 登录 |
| `POST /api/auth/refresh` | 刷新令牌 |
| `POST /api/auth/logout` | 登出（幂等，不带 token 也返回成功） |
| `POST /api/auth/exchange` | 票据兑换 token |
| `GET /api/pages/published` | 匿名读取已发布页面（发布快照 + 模块资源，`id` 走 query param） |
| `/api/demo` | 示例接口 |

除上述之外**全部需要 Bearer token**。

---

## 接口总览

28 个分组，共 127 个接口：

| 分组 | 接口数 | 说明 |
|---|---|---|
| 页面管理 | 16 | 创建、编辑、发布、下线、回滚、复制等全生命周期；含匿名已发布页面聚合 |
| 知识文档 | 11 | 文档导入 / 上传 / 更新 / 删除 / 重建索引 / 切块 / 版本 / 详情 / Confluence 导入与同步 |
| 组件资产管理 | 7 | 自定义组件注册，大 JSON 存 MongoDB |
| 用户管理 | 6 | 增删改查、重置密码 |
| 认证管理 | 6 | 登录 / 登出 / 刷新令牌 / 票据兑换 / 当前用户 |
| 模板管理 | 6 | 模板增删改、从模板创建页面 |
| 角色管理 | 5 | 角色增删改查 |
| 菜单管理 | 5 | 菜单 / 权限点增删改查 |
| 变量管理 | 5 | 全局变量，支持多种值类型 |
| 样式集管理 | 5 | 设计 Token 样式集 |
| 模块管理 | 5 | 页面模块增删改查 |
| 字典管理 | 5 | 数据字典，下拉选项场景 |
| 数据源管理 | 5 | API 数据源配置与响应映射 |
| 知识指标 | 5 | 指标定义与数据源绑定 |
| 知识关联 | 5 | 文档 / 页面 / 指标 / 数据源双向关联 |
| AI 页面规划 | 4 | 先规划后生成：规划、确认、驳回、按规划生成（SSE） |
| AI 会话 | 4 | AI 会话列表 / 详情 / 重命名 / 删除 |
| 看板统计 | 3 | 首页统计与访问趋势 |
| 页面知识索引 | 3 | 从 PageSchema 派生页面摘要与逻辑快照 |
| 知识向量 | 3 | embedding 状态 / 探测 / 重建 |
| 组件能力 | 3 | 组件目录同步、列表、契约详情 |
| 系统设置 | 2 | 站点名称、主题、语言等全局配置 |
| AI 助手 | 2 | AI 配置查询与 SSE 流式对话 |
| 知识任务 | 2 | 导入 / 重建 / 向量化等任务记录 |
| 操作日志 | 1 | 审计日志查询 |
| 知识检索 | 1 | 关键词 / 混合检索 |
| 需求文档 | 1 | 需求文档列表 |
| demo-controller | 1 | `GET /api/demo` 示例接口（源码未标注分组注解） |

---

## 重新生成

代码改动后（新增接口、改注解）重跑即可：

```bash
# 前置：free-system(8081)、free-page(8082)、free-ai(8083)、free-knowledge(8084) 正在运行
cd docs/openapi && ./export.sh

# 某些 Windows 环境 `python` 指向应用商店占位符，可指定解释器：
PYTHON=py ./export.sh

# 自定义端口（按 system/page/ai/knowledge 顺序）：
./export.sh 9081 9082 9083 9084
```

---

## 已知限制

1. **文档是快照，不是实时。** 它是导出时点的代码状态。若发现接口对不上，先确认服务端是否已重新部署，再重跑 `export.sh`。

2. **容器部署时导出命令不同。** `docker-compose.yml` 中 `free-system` / `free-page` / `free-ai` / `free-knowledge` 用的是 `expose` 而非 `ports`（有意为之：防止绕过网关伪造身份），容器内服务在宿主机不可达。此时需在容器内拉取：

   ```bash
   docker exec free-system    curl -s localhost:8080/v3/api-docs > system.json
   docker exec free-page      curl -s localhost:8080/v3/api-docs > page.json
   docker exec free-ai        curl -s localhost:8080/v3/api-docs > ai.json
   docker exec free-knowledge curl -s localhost:8080/v3/api-docs > knowledge.json
   python merge-openapi.py system.json page.json ai.json knowledge.json free-code-api.json
   ```

3. **`/health` 与 `/internal/**` 已从文档中剔除。** `/health` 是容器健康检查探针，既不在网关鉴权白名单里，网关也没有为它配置路由；`/internal/**` 由 `X-Internal-Token` 保护且不经网关。两者前端都访问不到，留在文档里只会造成困惑。

4. **`data` 为 `null` 时不要当异常。** 部分接口（如删除）成功时 `data` 就是 `null`，判断依据只有 `code`。

5. **字段类型注意精度。** 后端已配置 Long 序列化为字符串（避免 JS 大整数精度丢失），ID 类字段在 JSON 里是字符串，前端不要用 `parseInt` 处理。

6. **时间格式。** 所有时间字段返回 `yyyy-MM-dd HH:mm:ss`（24 小时制，北京时间），例如 `2026-11-03 14:05:09`；不是 ISO 8601，也不带时区后缀。
