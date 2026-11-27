# 学习资料：free-code 低代码平台

> 基于当前代码（2026-11-27，7 个 Java 模块 + 2 个 Python 服务，约 6.2 万行 Java / 44 个 Python 文件）。
>
> **这份材料的定位**：教你**读懂、改对、不踩坑**。
> 它不是 API 手册（那些在 `docs/前端对接文档.md` 等），而是"新人怎么在两周内具备独立改这个系统的能力"。

---

## 0. 怎么用这份材料

### 三种读法

| 你的情况 | 建议路径 | 用时 |
| --- | --- | --- |
| 完全新人 | §1 → §2 → §3，边读边做三个实验 | 2~3 天 |
| 要改某个域 | §7 代码地图定位 → §5 对应设计决策 → 该域的设计文档 | 半天 |
| 排查疑难 | §6 陷阱清单 | 10 分钟 |

### 前置知识（缺哪补哪）

```text
必备：Java 17 基础、Spring Boot（Bean/注解/拦截器）、HTTP、SQL
必备：能看懂 JSON、会用浏览器开发者工具看请求
加分：Spring Cloud（注册中心/网关）、MongoDB（文档模型）、SSE（服务端推送）
不了解也能上手：LLM 调用、RAG 检索、CDP 无头浏览器 —— 用到时现学
```

### 一条学习原则

**这个系统的复杂度不在技术栈，在"约定"。**
同样一个字段，放对上位置就一切正常，放错位置就静默出错且不报错。
所以本材料大量篇幅在讲"为什么这样约定"和"违反约定会怎样"。

---

## 1. 五分钟建立心智模型

### 1.1 一句话定位

> 一个**低代码页面搭建平台的后端**：前端产出 `PageSchema` JSON（元素树 + 配置），
> 后端管资源、管权限、管存储，并提供 **AI 生成页面**的能力。

对照理解：

```text
它不是"低代码引擎"（渲染在前端 free-code-front）
它不是"AI 产品"（AI 只是能力之一）
它是"业务后端 + 一个 AI 子系统 + 一个质量度量子系统"
```

### 1.2 系统地图（8 个进程 = 6 个 Java 服务 + 2 个 Python 服务）

> `free-common` 是公共库（被 system/page/knowledge/ai/eval 依赖），**不是进程**。

```text
                    ┌─────────────────────────┐
   浏览器 ──────────▶│  free-gateway  :8080    │  唯一入口，统一鉴权
                    └───────────┬─────────────┘
                                │ 注入 X-User-Id 等头
        ┌───────────┬───────────┼───────────┬────────────┐
        ▼           ▼           ▼           ▼            ▼
   system:8081  page:8082  knowledge:8084  ai:8083   eval:8087
   认证/用户/   页面/组件/   文档/检索/      AI 生成/   评测/判据/
   角色/菜单    数据源/字典   指标/页面索引   会话/校验   可用率回归
        │           │           │           │            │
    MySQL+Redis  MySQL+Mongo  MySQL+Mongo   Mongo+Redis   Mongo(free_eval)
                     +Redis       +Redis

   另外两个 Python 进程（在 free-code-python 仓）：
     free-agent :8085  —— 多步 Agent 编排（ReAct 循环，调上面这些 Java 接口）
     free-ocr   :8086  —— 扫描件/图片 OCR（Java 侧只做页图渲染与编排）
```

### 1.3 三个核心抽象

理解这三个，就理解了 70%。

#### ① PageSchema —— 一切的中心

一份页面就是一棵 JSON 树：

```jsonc
{
  "pageId": "2103034169192497154",
  "elements": [ /* 顶层组件，含 children 递归 */ ],
  "elementsMap": { /* id → 组件实例，便于按 id 查 */ },
  "config": { /* 页面配置，props 是嵌套对象 */ },
  "apis": { /* 页面内接口定义 */ },
  "variables": [ /* 页面变量 */ ],
  "dicts": { /* 字典引用 */ },
  "events": [ /* 动作 */ ],
  "version": 14
}
```

**关键认知**：`elements` 与 `elementsMap` 是**同一批组件的两种索引**，不是两份数据。
改一处必须同步另一处，否则会出现"树里有、map 里没有"的孤儿组件。

#### ② 资源（Resource）—— 页面的依赖

```text
数据源 dataSource   接口契约（contract.responseData 是字段映射的根）
字典   dict         下拉选项等枚举数据
变量   variable     页面级状态
组件   component    可用组件目录（含 props 契约、语义描述）
模块   module       可复用片段
模板   template     整页模板
```

页面引用它们**按 code/type**，不按 id —— 所以 code 必须唯一（有数据库唯一索引兜底）。

#### ③ 场景（Scene）—— AI 的调用单元

```text
15 个场景 = 页面生成/修改/规划/修复 + 10 个结构化场景（接口/结构/Mock/契约/文案/动作/变量/字典/诊断/样式）
```

每个场景 = 一套 prompt + 一个输出契约 + 若干校验。
新增场景不改 Controller，只注册 `SceneRegistry` + prompt 文件 + `ai.scenes.*` 配置。

### 1.4 数据存在哪（这条必须记牢）

| 存储 | 存什么 | 为什么 |
| --- | --- | --- |
| **MySQL** | 元数据：页面列表/组件目录/数据源/字典/用户/角色 | 要事务、要 join、要唯一索引 |
| **MongoDB** | 大 JSON：PageSchema、文档切块、评测结果、生成埋点 | 结构不定、单条大、只按主键/少量字段查 |
| **Redis** | 令牌、配额、并发位、分布式锁、缓存 | 要过期、要原子操作 |

**同一个业务对象可能横跨两库**：`pg_page`（MySQL）存页面名/状态/版本号，
`PageSchema` 本体在 Mongo。两边靠 `pageId` 关联。

⚠️ **最容易犯的错**：想给 PageSchema 加一个"要按它查询"的字段。
如果那个字段要进 `WHERE`，它必须在 MySQL 里（页面索引 `rq_page_index` 就是为此而生）。

---

## 2. 第一课：一条请求怎么走通

### 2.1 四跳

以 `POST /api/pages/detail` 为例：

```text
① 浏览器 → free-gateway:8080
   AuthGlobalFilter（order = -100）
     ├ 白名单？→ 剥离伪造头 + 尽力注入真实身份 + 放行
     └ 否则验 JWT 签名与有效期 → 查 Redis 黑名单 auth:token:blacklist:{jti}
        → 剥离入站 X-User-Id/X-Username/X-Token-Jti（防伪造）→ 注入真实值

② 网关 → free-page:8082（lb:// 经 Nacos 发现）
   RouteConfig 按顺序匹配：/api/pages/** → free-page

③ free-page 内部
   UserContextInterceptor（只拦 /api/**）
     → 读 X-User-Id 等头 → UserContext（ThreadLocal）
     → afterCompletion 清理

④ Controller → Service → Mapper/Repository → 返回 R<T>
```

### 2.2 三个必须理解的边界

#### ① 鉴权只在网关，业务服务完全信任头

```java
// free-page 里没有任何 JWT 校验代码
UserContext.set(Long.parseLong(request.getHeader("X-User-Id")), ...)
```

**这不是疏漏，是刻意的边界**。后果是：

```text
业务服务绝不能直接对外暴露端口 —— 否则任何人伪造 X-User-Id: 1 就是管理员
```

所以 `docker-compose.yml` 里 business 服务只有 `expose`，没有 `ports`。

#### ② 响应恒 200，错误看 code

```json
{ "code": 0, "message": "ok", "data": {...} }
```

```text
1001 参数   1002 未认证   1003 权限未同步   1004 无权限
1100 不存在 1101 已存在   1200 业务校验     5000 服务端异常
```

**为什么不用 HTTP 状态码**：前端统一拦截器按 `code` 处理，不需要区分 4xx/5xx。
代价是**监控/日志里看不出错误**，必须自己查 `code`。

#### ③ 路由顺序即优先级，不能写兜底

```text
/api/ai/eval/growth/**  → free-ai
/api/ai/eval/variant/** → free-ai
/api/ai/eval/**         → free-eval     ← 必须在 /api/ai/** 之前
/api/ai/**              → free-ai
/api/agent/**           → free-agent
```

⚠️ **绝不能写** `/api/system/** → free-system` + `/api/** → free-page` 这种兜底式：
`/api/users`、`/api/roles` 不在 `/api/system/**` 下，会被错误兜底到 free-page。

### 2.3 动手实验 1：改一个字段，看它走完四跳

**目标**：亲手验证链路，而不是读一遍就算。

```text
1. 找 free-page 的任意一个 GET/POST 接口（如 POST /api/pages/detail）
2. 在 Controller 里加一行日志打印 UserContext.getUserId()
3. 停服务 → mvn -o -pl free-page -DskipTests package → 启服务
4. 用 curl 或前端调一次，确认日志打出了真实 userId
5. 再试着**不带 token** 调一次，确认拿到 code=1002（网关拦下，业务服务根本没收到）
```

**要体会的**：第 5 步证明了"业务服务信任头"这件事的真实含义。

---

## 3. 第二课：一条 AI 生成怎么走通

### 3.1 SSE 事件流

`POST /api/ai/chat/stream` 返回的不是一次性 JSON，而是一串事件：

```text
event: meta      ← 第一个事件，带 conversationId / userMessageId / messageId
event: reasoning ← 模型思考过程（可能没有）
event: delta     ← 正文增量（多次）
event: ping      ← 每 15s 一次，保活
event: done      ← 最后一个，带完整 result + usage
event: error     ← 出错时替代 done
```

**关键**：`messageId` 在 `meta` 和 `done` 里是**同一个值**（2026-11-26 统一，此前一个叫
`assistantMessageId` 一个叫 `messageId`，导致前端取错字段拿到 `undefined` 而静默失败）。

### 3.2 一次页面生成的完整链路

```text
1. 组装 prompt
   ├ 场景 prompt（页面场景 → BasePageScene）
   ├ 组件目录 ← 前端传 or KnowledgeComponentCatalogProvider 从 free-knowledge 拉
   │            含 props / bindingProps / propTypes / semanticDesc / useWhen
   ├ 资源清单 ← free-page 的已发布数据源/字典/变量（校验要用）
   ├ 参考页面 ← rq_page_index 的 ngram 全文检索选样
   ├ 知识引用 ← Plan 阶段经 /internal/knowledge/retrieve
   └ 采纳变体 ← GenVariantInjector 拼到 message 末尾
                ↓
2. 调模型（标准 /chat/completions，不绑厂商）
                ↓
3. 解析结果（ResultParser）
   ├ 对象 / 数组
   └ 只在明确信封时解包 schema
                ↓
4. 校验（PageSchemaValidator）
   ├ 结构：SCHEMA_SHAPE / ELEMENT_ID / UNKNOWN_COMPONENT / CHILD_TYPE
   ├ 引用：MISSING_RESOURCE / UNKNOWN_PROP / PROP_TYPE / CONTRACT_MISSING
   └ 资源不可达 → 降级为 RESOURCE_UNREACHABLE warning（不算错）
                ↓
5. 有 errors 且值得修 → 自动修复 1 轮（page_repair 场景）→ 再校验
                ↓
6. 落库 + 埋点 + 发 done
   ├ ai_messages（消息内容）
   ├ ai_gen_metrics（一条指标，失败也写）
   └ ExemplarReporter（零错误时上报范例池）
```

### 3.3 一个反直觉的设计：`validated=true` 不代表页面能用

```text
validated=true   = 结构 + 引用通过
validated=true  ≠ 渲染正确
validated=true  ≠ 业务语义正确
```

这是刻意的保守声明。真正"能不能用"要靠：
- 离线：评测的 `usable` 指标（含浏览器渲染烟测）
- 线上：用户是否真的采用了（adoption）

### 3.4 动手实验 2：观察一次生成

```text
1. 开浏览器开发者工具 → Network → 找 /api/ai/chat/stream
2. 看 EventStream 面板，确认能看到 meta → delta → done 序列
3. 把 done 事件的 result.validation 展开，看 errors 和 warnings 分别有什么
4. 故意让模型生成一个不存在的组件（在需求里写"用 XxxPro 组件"）
   → 观察 UNKNOWN_COMPONENT 错误 + 自动修复是否生效
```

**要体会的**：AI 返回的东西是**不可信输入**，系统对它做了哪些防御。

---

## 4. 第三课：生成质量的度量与闭环

这是本项目最"深"的部分，也是最容易误读的部分。

### 4.1 三套指标，别混

| 指标 | 数据源 | 回答什么问题 |
| --- | --- | --- |
| **线上埋点** `ai_gen_metrics` | 每次生成自动写一条 | 线上跑得怎么样 |
| **离线评测** `ai_eval_runs` | 人工/定时跑用例集 | 改动了之后会不会变差 |
| **采用率** `adoption` 字段 | 前端上报用户处置 | 人到底用不用 |

### 4.2 为什么口径总在变（这是最有价值的一课）

这个项目在口径上踩过多次坑，每次都是**同一个模式**：

```text
指标错了 → 不是代码 bug → 是"分子分母语义"错了 → 数字看着合理但结论相反
```

真实案例：

**案例 1：失败没落库**
早期只在成功收尾写埋点 → `sampleCount` 其实是"成功数" → 一天 10 次请求 3 次超时，
库里只有 7 条、零错率显示 100%。**那不是误差，是反向信号。**
修法：失败也落库，`sampleCount` 改称"尝试数"，另给 `successCount`。

**案例 2：采用率分母用错**
`adoptedRate = (asIs+edited) / successCount` → 实测 `6/293 = 2.05%`，
读起来像质量灾难，真实含义只是"2% 的生成带采用数据"。
修法：分母改成 `reported`，另给 `reportingCoverage = reported / successCount`。

**案例 3：0 与 null 混淆**
无数据时给 0 → 趋势图画成"暴跌"。
修法：一律给 `null`（`CLAUDE.md` 里"无数据时字段为 null 而非 0"就是这条）。

**案例 4：口径变了不断线**
`fingerprint`（模型+promptVersion+场景+契约哈希）变化后仍连着画 → 得出"质量提升了"的假结论。
修法：`fingerprintChanged=true` 时前端必须断线。

### 4.3 学到的通用原则

```text
① 任何比率，先问"分母是什么样本"，再问"分子分母是否同一总体"
② 0 / null / 缺失 是三件事，不能合并
③ 口径变更必须显式可检测（版本号、指纹、字段旗标），否则历史数据不可比
④ 指标要能自证"管道是通的"——否则"没数据"和"没接上"分不清
```

### 4.4 动手实验 3：算一次真实的覆盖率

```bash
# 用不同窗口查同一个指标，观察差异
GET /api/ai/quality/overview?days=1
GET /api/ai/quality/overview?days=7
GET /api/ai/quality/overview?days=30

# 对比 growth.adoption.reportingCoverage
```

实测会看到 `days=1 → 0.875`、`days=7 → 0.027`。
**原因**：埋点 11-27 才上线，长窗口被"上线前的历史样本"稀释。

**要体会的**：同一个字段、同一个接口，换个参数结论完全相反。
这就是为什么 §4.3 第 ①④ 条重要。

---

## 5. 这个项目最重要的 10 个设计决策

每一条都是"当时可以选另一条路，但选了这条"，理解取舍比记结论重要。

### 决策 1：响应恒 200，错误码放 body

```text
选了：code 语义化，HTTP 恒 200
理由：前端一个拦截器统一处理；SSE 场景下 4xx 会中断流
代价：监控系统看不到错误率，必须查 code
```

### 决策 2：鉴权只在网关

```text
选了：业务服务完全信任 X-User-Id，不做二次校验
理由：少一次验签开销、代码简单
代价：业务服务绝不能对外暴露端口（安全命门）
```

### 决策 3：PageSchema 存 Mongo，元数据存 MySQL

```text
选了：拆两个库
理由：PageSchema 结构不定、单条几十 KB、只按 pageId 查；元数据要事务和唯一索引
代价：跨库无事务，需要"先写 MySQL 后写 Mongo"的补偿逻辑
```

### 决策 4：评测流量用请求头隔离，不塞进 context

```text
选了：X-Eval-Run-Id 请求头 → EvalContext → 埋点 source=eval
理由：塞 context 会被序列化进 prompt，改变生成行为，评测就不再测线上链路
代价：前端/脚本必须记得带这个头
```

### 决策 5：判据放数据库，不放代码

```text
选了：usableChecks / apiUrlPrefixes / capability rules 全在 Mongo
理由：改口径改数据、不发版
代价：数据和代码不同步时无人知晓（所以要 /cases/lint 这类工具）
```

### 决策 6：传了高优先级定位字段就不许降级

```text
选了：adoption 的定位链 traceId → messageId → conversationId，命中不了就返回 false
理由：一次会话有多次生成，降级到"最近一条"会把采用挂到错误的生成上
     数据看着有、其实全错、库里查不出来 —— 比不记录更糟
代价：宁可丢数据，不可错数据
```

### 决策 7：无数据给 null，不给 0

```text
选了：所有比率无样本时返回 null
理由：0 会被趋势图画成暴跌；null 才是"没有判断过"
代价：前端每个字段都要处理 null（已在文档里列空值规则表）
```

### 决策 8：口径变化必须可检测

```text
选了：fingerprint（模型+prompt+场景+契约哈希）+ metricVersion 双保险
理由：否则"变好了"永远无法证明
代价：观察窗口内不能改 prompt/契约/模型，否则必须断线
```

### 决策 9：判定的唯一实现

```text
选了：SchemaFacts（抽事实）+ CapabilityRuleEngine（20 动词）+ ExpectAssertions（翻译）
理由：迁移前 Java 与 JS 各有一套判定，出现过"判据说要查、实际没查"的漂移
代价：所有新判据必须走动词，不能写一次性逻辑
```

### 决策 10：写入侧严格，读取侧宽容

```text
选了：expect 未知键在保存时拒绝（1001+拼写候选），运行时忽略
理由：写错键名会让断言永不执行且看板全绿 —— 最难发现的失败类型
     但运行期抛错会让整次评测失败（老数据/直接改库都可能带旧键）
代价：两边逻辑不同，改的时候容易只改一边
```

---

## 6. 陷阱清单（最容易踩的坑）

### 6.1 环境与构建

| 坑 | 现象 | 真相 / 对策 |
| --- | --- | --- |
| jar 被 java 进程占用时打包 | `jar 中没有主清单属性` | repackage 失败把 fat jar 打回薄 jar。**停服务 → package → 起服务** |
| 运行时 `mvn clean` | `Failed to delete target/*.jar` | 文件锁，不是代码错 |
| 残留 `target/` | `mvn test` 全绿但实际有断裂 | 删除过的类必须**停服务跑一次 clean test** |
| `mvn -pl free-ai test` 单独跑 | 找不到符号（free-common 的新类） | 先 `-pl free-common install`，或加 `-am` |
| PowerShell 管道 | 退出码被伪造成 1 | 真实退出码看 `$LASTEXITCODE` |

### 6.2 编码（Windows 特有，踩过多次）

| 坑 | 现象 | 对策 |
| --- | --- | --- |
| PS 5.1 读无 BOM 的 .ps1 | 中文乱码 | 存成 **UTF-8 with BOM** |
| MySQL 容器 `character_set_client=latin1` | 中文双重编码乱码 | 脚本首行 `SET NAMES utf8mb4;` |
| PS 管道喂多行 JS 给 `mongosh` | 换行与中文被破坏 | `docker cp` 进容器再 `mongosh <file>` |
| `>>` 重定向 | 写出 UTF-16LE 而不是 UTF-8 | 用 `cmd /c` 重定向 |

### 6.3 契约与配置

| 坑 | 现象 | 对策 |
| --- | --- | --- |
| Nacos 覆盖本地 yml | 本地改对了线上还是错 | **两份都要改**（`resources/application.yml` + `docs/nacos/*.yml`） |
| `bootstrap.yml` 写错位置 | 远端配置永远拉不到 | 服务名与 nacos 地址**只能**在 bootstrap.yml |
| 路由写成兜底 | `/api/users` 跑到 free-page | 精确路径在前，禁止 `/api/**` 兜底 |
| Map key 含点号 | 保存页面必然 5000 | `MapKeyDotTolerantProcessor`（U+FF0E 转义） |
| `@Indexed` 不生效 | 查询全表扫 | `auto-index-creation: false`，必须显式建索引 |

### 6.4 静默失效类（最危险，因为不报错）

```text
① Spring Data 派生查询方法名写错      → 方法存在但查不到数据
② expect 键名拼错                    → 断言永不执行，看板全绿
③ 前端读错字段名                     → 拿到 undefined，上报降级
④ 埋点只在成功时写                   → 零错率 100%，反向信号
⑤ 建索引前没清重复数据               → 索引建不上，唯一性没有兜底
⑥ 字段从来没人写入                   → 下游永远显示空，像"没数据"不像"管道断了"
```

**通用对策**：任何"新增字段/新增接口/新增指标"，都要能回答：
**"如果它没生效，我怎么看出来？"** 答不出来就会变成静默失效。

### 6.5 AI 相关

| 坑 | 现象 | 对策 |
| --- | --- | --- |
| 404 当硬错误 | 每条带图表的用例都失败 | 评测环境的资源 404 是预期现象，归入已知噪声 |
| CDP 分片投递 | 偶发 JSON 解析失败（只在截图大时） | `onText(..., last)` 必须累积到 `last=true` |
| CDP 响应少取一层 | 拿到 null | 响应是 `{id, result:{...}}`，别漏 `result` |
| `claim` 返回值 | 拿到 null 任务 | 返回 `{task: view(task)}`，要解一层 |
| 租约小于单条耗时 | 同一条被两个进程各跑一遍 | `LEASE_MINUTES=8` > 最长单条（182s） |
| 临时页面/Chrome 不清理 | 库被塞垃圾 / 端口被占 | `finally` 清理 |

---

## 7. 代码地图（想改什么看哪里）

```text
约定：路径都从仓库根算起，可直接复制到 IDE 里打开。
Java 包根是 com.free.<模块名>，所以 controller 等目录在
  <模块>/src/main/java/com/free/<模块名>/ 之下。

新增一个业务接口（以页面复制为例）
  free-page/src/main/java/com/free/page/controller/PageController.java      ← 加 @PostMapping
  free-page/src/main/java/com/free/page/service/impl/PageServiceImpl.java    ← 业务逻辑
  free-page/src/main/java/com/free/page/mapper/PgPageMapper.java            ← SQL（MyBatis-Plus，实体带 Pg 前缀）
  free-gateway/src/main/java/com/free/gateway/config/RouteConfig.java     ← 确认路由已覆盖该路径

改鉴权 / 路由 / CORS
  free-gateway/src/main/java/com/free/gateway/filter/AuthGlobalFilter.java
  free-gateway/src/main/java/com/free/gateway/config/RouteConfig.java

改 AI 场景（prompt / 输出契约）
  free-ai/src/main/resources/prompts/manifest.yml         ← 场景清单：prompt 路径 + 共享片段
  free-ai/src/main/resources/prompts/common/
      page-schema-guide.md          ← 公共片段，11KB，最常改
      output-envelope.md            ← 输出信封约定
  free-ai/src/main/resources/prompts/<场景>/system.md  ← 各场景自己的 prompt
      页面场景直接在 prompts/ 下（page-generate / page-modify / page-plan / page-repair）
      结构化场景在 prompts/scenes/ 下（api-generate / structure-generate / …）
  free-ai/src/main/java/com/free/ai/scene/SceneRegistry.java   ← 启动校验配置与 prompt 齐全
  docs/nacos/free-ai.yml 的 ai.scenes.*                   ← 两处都要改
  ⚠️ prompt 版本 hash 由内容计算，改完重启即生效，不用手工改版本号

改 AI 校验规则
  free-ai/src/main/java/com/free/ai/validation/PageSchemaValidator.java
  free-ai/src/main/java/com/free/ai/validation/ComponentPropsChecker.java

改质量度量（线上指标）
  free-ai/src/main/java/com/free/ai/service/impl/EvalGrowthServiceImpl.java  ← 聚合在这里
  free-ai/src/main/java/com/free/ai/service/impl/AiChatServiceImpl.java      ← 埋点写入在这里

改评测判定
  free-eval/src/main/java/com/free/eval/support/SchemaFacts.java           ← 抽事实
  free-eval/src/main/java/com/free/eval/support/CapabilityRuleEngine.java  ← 20 个动词
  free-eval/src/main/java/com/free/eval/support/ExpectAssertions.java      ← expect → 动词

改用例（题库）
  free-eval/src/main/resources/eval/golden-set.json        ← 空库时自动播种
  或 POST /api/ai/eval/cases/import                        ← 显式导入（非空库也能用）

改知识检索
  free-knowledge/src/main/java/com/free/knowledge/service/impl/SearchServiceImpl.java
  free-knowledge/src/main/java/com/free/knowledge/service/impl/PageReferenceServiceImpl.java  ← 参考页面选样

改 Agent 编排（⚠️ 在另一个仓 free-code-python，下面路径相对该仓根）
  services/agent/src/free_agent/agent/graph.py       ← ReAct 循环与工具编排
  services/agent/src/free_agent/clients/java.py      ← 调 Java 接口（含 X-Trace-Id 透传）
```

---

## 8. 术语表

| 术语 | 含义 |
| --- | --- |
| **PageSchema** | 页面的完整 JSON 定义（元素树 + 配置 + 接口 + 变量） |
| **elements / elementsMap** | 同一批组件的两种索引（树 / 按 id） |
| **场景 scene** | AI 的调用单元，15 个 |
| **指纹 fingerprint** | 模型+promptVersion+场景+契约哈希，用于判断口径是否变过 |
| **可用率 usable** | 结构合法 + 有数据来源 + 真渲染，三项都过 |
| **结构通过率 schemaValid** | 只要求结构 + 引用合法（弱于 usable） |
| **采用率 adoptedRate** | `(asIs+edited)/reported`，只在上报样本内算 |
| **覆盖率 reportingCoverage** | `reported/successCount`，数据完整度，**看采用率前先看它** |
| **asIs / edited / discarded** | 用户直接用了 / 改了再用 / 丢弃 |
| **租约 lease** | 评测任务被 runner 领取后的独占期，过期可被接管 |
| **能力规则 capabilities** | 用例声明"要什么能力"（filter/kpi/trend…），而非具体资源名 |
| **usableChecks** | 哪些检查项算"页面可用"，存库，改口径改数据 |
| **traceId** | 上游 Agent 的 runId，经 `X-Trace-Id` 透传，用于精确定位一次生成 |
| **埋点 source** | `user` / `eval`，聚合默认排除 eval |

---

## 9. 自测题（能答出来就算学明白了）

> 📖 **答案见 [`docs/学习资料-自测题参考答案.md`](学习资料-自测题参考答案.md)**
> —— 每题分「简答 / 依据 / 追问」三层，先自己答完再对照。
> 答到"简答"算及格，能说出"依据"（代码出处）算熟练，想到"追问"算深入。

### 基础

1. 为什么业务服务不做 JWT 校验？安全上靠什么保证？
2. `elements` 和 `elementsMap` 不同步会出现什么现象？
3. 页面元数据在 MySQL、Schema 在 Mongo，为什么要拆？
4. 一个接口返回 `code=0` 但 `data` 是空的，可能有哪些原因？
5. `/api/users` 会被路由到哪个服务？如果路由写成 `/api/**` 兜底会怎样？

### 中等

6. 埋点为什么"失败也要落库"？不落会导致什么错误结论？
7. `adoptedRate` 的分母为什么不能用 `successCount`？
8. 无数据时为什么给 `null` 而不是 `0`？给 0 会误导什么？
9. `fingerprintChanged=true` 时前端为什么要断线？
10. 评测流量为什么不能用 `context` 携带标记，必须用请求头？

### 进阶

11. 如果让你加一个"页面生成平均耗时"指标，你会怎么设计才能避免"静默失效"？
12. 现在跑一轮 A/B 要 21 分钟，想压到 8 分钟，你会改什么？有什么风险？
13. `expect` 键写错为什么在运行时忽略、在保存时拒绝？两边逻辑不同会不会出问题？
14. 一个 bug：某个指标"看起来一直没数据"，怎么区分"真没数据"和"管道断了"？
15. 为什么"宁可丢数据，不可错数据"（决策 6）？举个反例会怎样？

---

## 10. 推荐阅读顺序（按角色）

### 新人第一周

```text
Day 1  §1 心智模型 + 跑通本地环境（docker compose up -d mysql mongodb redis nacos）
Day 2  §2 请求链路 + 实验 1
Day 3  §3 AI 生成 + 实验 2
Day 4  §7 代码地图，随便挑一个接口从头读到尾
Day 5  §6 陷阱清单 + 独立改一个无风险的小需求
```

### 负责 AI / 质量方向

```text
§3 → §4 → §5（决策 4/5/8/9）→ docs/生成质量-总体设计.md → docs/生成质量-现状与交接.md
```

### 负责业务域（页面/知识库/系统）

```text
§2 → §5（决策 1/2/3）→ docs/SpringCloud后端服务设计文档.md
→ 该域的设计文档 → docs/并发安全与分布式锁设计文档.md
```

---

## 附：可交叉验证的现有文档

| 文档 | 什么时候看 |
| --- | --- |
| `CLAUDE.md` | 动手前**必读**，全部环境坑与约定都在里面 |
| `docs/free-code-项目技术文档.md` | 需要完整技术细节时 |
| `docs/SpringCloud后端服务设计文档.md` | 想懂微服务拆分理由 |
| `docs/AI与知识域设计文档.md` | 想懂 AI 与知识库如何协同 |
| `docs/生成质量-总体设计.md` | 想懂度量与评测体系 |
| `docs/生成质量-现状与交接.md` | 想快速知道"什么在真工作、什么没跑" |
| `docs/并发安全与分布式锁设计文档.md` | 涉及租约/幂等/锁时 |
| `docs/前端对接文档.md` | 写前端或联调时 |

---

> **最后一条建议**：这个项目里"约定"比"代码"重要。
> 读代码时多问一句"为什么不是另一种写法"，答案通常在 `CLAUDE.md` 或某份设计文档的
> "⚠️" 段落里 —— 那些都是真实踩出来的，比自己再踩一遍便宜得多。
