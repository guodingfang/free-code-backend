# Agent 配合清单 · 后端处置结果

> 对应前端《后端配合清单-Agent.md》。日期：2026-11-17。

## 一、总览

| 清单项 | 结论 | 说明 |
|---|---|---|
| P0-1 僵尸 Run | **已修复** | 断开即收尾；保留 10 分钟懒对账兜底 |
| P0-2 messages 缺 `run_id` | **原本已满足** | `AgentMessage.run_id` 一直在返回 |
| P0-3 多轮基线 | **已实现** | 上一轮 Schema 优先于 `pageId` 读取；新增测试锁定 |
| P0-4 step 无事件 | **已修复** | 15s `event: ping` |
| P1-1 会话列表形状 | **文档已补** | `total` 是 number；`updated_at` 每轮更新 |
| P1-2 失败 `error` 非空 | **原本已满足** | 顺带修正失败时 `answer` 误显示"已完成" |
| P1-3 kind 缺 `page_modify` | **文档已补** | 并说明它不带 `validation` |
| P1-4 `last_run_status` | **已新增** | 只在会话详情返回 |
| P1-5 `page_modify` 校验 | **确认不校验** | 已写进文档，按方案 A |
| P2-1 `run.completed` 带详情 | **原本已满足** | 一直下发完整 AgentRun，文档已改正 |
| P2-2 `run.started` 带 `conversationId` | **已新增** | 原样回传，无会话时为 null |
| P2-3 不调 approve 的副作用 | **已确认无页面写入** | free-ai 会落自己的草稿，不影响页面 |
| P2-4 SSE 续传 | 不做 | 维持前端对账方案 |

## 二、代码改动（free-agent `def005c`）

1. `AgentService.stream` 的 `yield` 移入 `try`，保证 `GeneratorExit` 也能进 `finally`。
2. `finally` 兜底：仍为 `running` 的 Run 置 `cancelled` + `客户端断开连接`。
3. `except CancelledError` 区分来源：`registry.was_cancelled()` → `运行已取消`，否则 `客户端断开连接`。
4. `EventSourceResponse(ping=15, ping_message_factory=...)` 发送 `event: ping` 信封。
5. `run.started.data.conversationId`。
6. `AgentConversationDetail.last_run_status`，详情时读一次 Run。
7. `AgentService.stream` 返回类型改 `AsyncGenerator`，便于调用方 `aclose()`。

## 三、实测结果

```text
断开 SSE 后：
  status=cancelled
  error=客户端断开连接
  conversation.last_run_status=cancelled
  messages=2

长任务心跳：
  PING_TIMES=[15.1, 30.1]
  PING_GAPS=[15.0]
  EVENTS={'run.started':1,'step.completed':2,'ping':2}

run.started：
  started_keys=['conversationId','goal','runId']
  echo_matches=True
```

## 四、验证脚本

```text
scripts/check_stream_abort.py   断开收尾验证
scripts/check_stream_ping.py    心跳验证
scripts/run-agent.ps1           守护启动
```

## 五、仍待办

```text
free-ai 公开页面场景转内部
Agent 转发 free-ai 文本 delta
SSE 断线续传
会话重命名 / 删除
Agent 独立审计
page_modify 接入 PageSchemaValidator（P1-5 方案 B）
```

'## 五之二、多轮历史看不到内容（追加处理）

原问题：assistant 消息只存一句话 `已生成页面草稿，校验=True`，历史里看不到产出了什么。

**根因**：会话消息只存 `run.answer`，结构信息全在 `run.result` 里，消息没带。

**处理**：

1. `AgentMessage` 新增 `kind` / `summary` / `run_status`，写入该轮的
   `result.agent` 快照（含 `pageName`、`blockCount`、`blockNames`、`elementCount`、
   `validated` 等）。
2. `content` 升级为可读摘要，例如：
   `已生成页面草稿：「营收总览」，4 个区块：筛选区、指标卡、趋势图、明细表，校验通过`。
3. 顺带修两个真缺陷：
   - 生成结果为空（`elements` 为空）时不再标记 `succeeded`，改为 `failed` +
     明确 error，`approval_required=false`；
   - "新建 / 创建" 这类目标之前不触发规划生成（词表只有"生成/规划/搭建"），已补齐。

**前端收益**：历史气泡不用再逐条 `GET /runs/{id}` 就能显示"这轮产出了什么"，
`run_id` 仍保留用于点开完整 schema。

**兼容**：升级前的旧消息没有这三个字段，按缺失处理。

## 六、前端需要调整的点'

1. `run.completed` 已是完整 Run，可以省掉一次 `GET /runs/{id}`。
2. 处理 `event: ping`：只重置空闲计时，不渲染。
3. 会话详情读 `last_run_status` 决定轮询或只读。
4. `page_modify` 不要显示"校验通过"。
5. 失败文案优先取 `run.error`，现在保证非空。
