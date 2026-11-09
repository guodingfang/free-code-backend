# Plan 补充信息后重新规划 — 前后端修改方案

> 2026-11-06 · 对应「先规划后生成」P1 的交互补强
>
> **状态（2026-11-06）**：后端已实现并通过单测（`free-ai`：DTO/VO/草稿字段、再规划流程、
> 状态条件更新、prompt、检索 query、generate 状态校验，`PagePlanServiceTest` 10 个用例全绿）。
> 前端 `@free-code/ai` 聊天层已具备再规划 UI；编辑器侧只剩两个文件接线，
> 见 `docs/Plan再规划-前端补丁.md`。
>
> 关联文档：`docs/P1前端配合说明.md`、`docs/P1知识向量与先规划后生成-设计方案.md`、`docs/AI大模型服务设计文档.md`

---

## 1. 背景与问题

当前 Plan 卡片只有两个出口：

- **按此规划生成**
- **驳回**

`risks`、`openQuestions`、`citations` 全部只读。用户看到「待确认：是否需要导出」「数据源用哪个环境」时，只能：

1. 自己重新组织一段完整需求，再发一次；或
2. 点「驳回」，结束这次规划。

而 `page/plan` 不会把本轮 Plan 写入 `ai_messages`，重新规划时模型看不到上一版 Plan，容易给出与上一版冲突的方案。

结果就是：**Plan 的风险与待确认项越多，用户越没有办法继续交互，只能驳回重来。**

---

## 2. 目标与非目标

### 目标

1. 用户可以在 Plan 卡片上**逐条回答 `openQuestions`**，并补充自由文本。
2. 点击「补充后重新规划」后，后端**带着上一版 Plan + 用户补充**重新规划，返回新版 Plan。
3. 旧 Plan 保留在对话里，标记为「已被替代」；新版 Plan 继续等待确认。
4. 用户可反复迭代，直到满意再「确认并生成」。
5. 明确 Plan 状态机，禁止对已确认 / 已放弃 / 已替代的 Plan 再执行确认、驳回、再规划、生成。

### 非目标

- 不把 Plan 轮次写进会话历史，刷新/重新打开历史会话不会恢复 Plan 卡片（沿用现状）。
- 不在卡片上编辑 `components` / `dataBindings` / `interactions`（仍只读）。
- 不实现多人协同编辑。
- 不自动把主输入框的新消息当成再规划反馈（列为阶段 2 可选）。

---

## 3. 交互设计

### 3.1 卡片结构

```
┌─ 实现规划  [第 2 版] [高置信度] [混合检索] ────────────────────┐
│ 摘要：[可编辑 textarea]                                       │
│                                                              │
│ 1 [区块标题输入]                                    [移除]    │
│   [该区域要达成什么 textarea]                                 │
│   组件：LineChart  数据源：ds_trade                           │
│   交互：切换品种后刷新图表                                    │
│   引用切块：c1、c2                                            │
│                                                              │
│ 风险                                                         │
│ · 缺失可用的数据源                                            │
│                                                              │
│ 待确认（填写后重新规划）                                       │
│ · 是否需要导出功能？                                          │
│   [textarea: 你的确认/选择…]                                  │
│ · 数据源用哪个环境？                                          │
│   [textarea: 你的确认/选择…]                                  │
│                                                              │
│ 其他补充                                                      │
│ [textarea: 例如「图表改成按日聚合」]                           │
│                                                              │
│ 引用来源                                                      │
│ · 需求文档 A（指标口径）                                       │
│ ──────────────────────────────────────────────────────────── │
│ 确认后会按这份规划生成完整页面                                 │
│                [放弃] [补充后重新规划] [确认并生成]             │
└──────────────────────────────────────────────────────────────┘
```

- `openQuestions` 每项下方一个 textarea；未填写表示保留为待确认项。
- 「其他补充」是一个自由 textarea，用于表达不属于任何 `openQuestions` 的修改要求。
- 三个按钮的语义：
  - **放弃**：结束本次规划（`rejected`），不可再恢复。
  - **补充后重新规划**：带着当前卡片内容 + 补充信息生成下一版（`superseded` → 新 `draft`）。
  - **确认并生成**：按当前卡片内容生成页面（`confirmed`）。
- 「补充后重新规划」在没有任何非空答案/补充时禁用。
- 再规划请求期间：旧卡片进入 `replanning`，按钮隐藏，底部提示「正在根据补充信息重新规划…」。

### 3.2 对话中的呈现

再规划成功后：

1. 插入一条 user 消息，内容是用户补充的摘要，例如：

   ```
   补充说明：
   1. 是否需要导出功能？：需要，导出 Excel
   2. 数据源用哪个环境？：测试环境
   其他要求：图表改成按日聚合
   ```

2. 旧 Plan 卡片保留，footer 变为「已由第 2 版规划替代」，所有输入禁用。
3. 新 Plan 卡片作为新的 assistant 消息出现，`round=2`，重新进入 `awaiting`。
4. 未回答的 `openQuestions` 继续出现在新卡片里，用户可以继续迭代。

### 3.3 状态机

#### 前端卡片状态

```
首次规划成功 ──────────────► awaiting
awaiting ──确认───────────► generating ──成功──► generated
awaiting ──放弃───────────► rejected
awaiting ──补充后重新规划──► replanning
replanning ──成功─────────► 旧卡 superseded，新卡 awaiting
replanning ──失败─────────► 旧卡回到 awaiting（保留用户已填答案）
```

新增两个状态：

- `replanning`：旧卡片正在等待新版 Plan。
- `superseded`：已被新版 Plan 替代。

#### 后端草稿状态

```
draft ──confirm──► confirmed
draft ──reject───► rejected
draft ──replan───► superseded（旧草稿），同时创建新 draft
confirmed / rejected / superseded ──任何动作──► 1200
```

- 只有 `draft` 可以确认、驳回、再规划。
- 只有 `confirmed` 的草稿可以带 `planId` 生成页面。

---

## 4. 后端修改方案

### 4.1 API 契约

复用 `POST /api/ai/page/plan`，不新增端点。

#### 首次规划（现有行为，不变）

```json
{
  "message": "做一个交易分析页",
  "conversationId": "可选的会话 ID",
  "context": {
    "pageId": "p1",
    "moduleId": "101",
    "pageSchema": { },
    "locale": "zh-CN"
  }
}
```

#### 补充信息后重新规划

```json
{
  "planId": "68f1c2...",
  "basePlan": { "summary": "...", "sections": [ ] },
  "answers": ["需要，导出 Excel", ""],
  "feedback": "图表改成按日聚合",
  "conversationId": "可选的会话 ID",
  "context": {
    "pageId": "p1",
    "moduleId": "101",
    "pageSchema": { },
    "locale": "zh-CN"
  }
}
```

字段说明：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `message` | string | 首次必填 | 首次规划的需求原文；再规划时可选，作为额外指令 |
| `planId` | string | 再规划必填 | 上一版规划草稿 ID |
| `basePlan` | object | 否 | 用户在卡片上编辑后的 Plan；不传则用草稿里的 `planJson` |
| `answers` | string[] | 否 | 与上一版 `openQuestions` **同序**；空串表示未回答 |
| `feedback` | string | 否 | 其他补充要求 |
| `conversationId` | string | 否 | 只用于取历史 |
| `context` | object | 否 | 当前画布上下文；再规划时仍按当前画布执行 |

**再规划至少提供一种补充**：`message` / `answers` 中任一非空 / `feedback` 任一非空。否则返回 `1001`。

#### 响应新增字段

`PagePlanVO` 增加：

```json
{
  "planId": "新版草稿 ID",
  "parentPlanId": "上一版草稿 ID，首次规划为 null",
  "round": 2
}
```

其余字段不变：`summary` / `sections` / `citations` / `risks` / `openQuestions` / `confidence` / `plan` / `warnings` / `mode` / `vectorUsed` / `fallback`。

### 4.2 参数校验

| 场景 | 结果 |
| --- | --- |
| 无 `planId` 且 `message` 为空 | `1001 message 不能为空` |
| `planId` 存在但草稿不存在 / 已过期 | `1100 规划草稿不存在` |
| `planId` 状态不是 `draft` | `1200 该规划已确认/已放弃/已被新版替代，不能重新规划` |
| `answers` 超过 20 项 | `1001 answers 最多 20 项` |
| 单条 answer 超过 2000 字符 | `1001 单条补充不能超过 2000 字符` |
| `feedback` 超过 4000 字符 | `1001 feedback 不能超过 4000 字符` |
| `basePlan` 不是 JSON 对象 | `1001 basePlan 必须是 JSON 对象` |
| `basePlan` 序列化后超过 256 KB | `1001 basePlan 过大` |
| `message` 超过 60000 字符 | 沿用现有 `@Size` |

### 4.3 `PagePlanDTO` 修改

`free-ai/src/main/java/com/free/ai/model/dto/PagePlanDTO.java`：

```java
@Data
@Schema(description = "页面规划请求")
public class PagePlanDTO {

    @Size(max = 60000, message = "message 不能超过 60000 字符")
    @Schema(description = "首次规划的需求原文；再规划时可选")
    private String message;

    @Schema(description = "上一版规划草稿 ID；再规划时必填")
    private String planId;

    @Schema(description = "用户在卡片上编辑后的 Plan；不传则使用草稿中的 planJson")
    private JsonNode basePlan;

    @Size(max = 20, message = "answers 最多 20 项")
    @Schema(description = "与上一版 openQuestions 同序的补充回答，空串表示未回答")
    private List<@Size(max = 2000, message = "单条补充不能超过 2000 字符") String> answers;

    @Size(max = 4000, message = "feedback 不能超过 4000 字符")
    @Schema(description = "其他补充要求")
    private String feedback;

    @Schema(description = "可选会话 ID；只用于取历史，不新建会话")
    private String conversationId;

    @Valid
    @Schema(description = "规划上下文")
    private PagePlanContextDTO context = new PagePlanContextDTO();
}
```

> `message` 去掉 `@NotBlank`，改为 Service 层条件校验，以兼容「只传 planId + answers」的再规划请求。

### 4.4 `PagePlanVO` 修改

```java
private String parentPlanId;
private Integer round;
```

首次规划：`parentPlanId=null`、`round=1`；再规划：`round = parent.round + 1`（老草稿没有 `round` 时按 1 算）。

### 4.5 `AiPageDraftDoc` 修改

`free-ai/src/main/java/com/free/ai/model/document/AiPageDraftDoc.java` 增加：

```java
/** 上一版草稿 ID；首次规划为 null */
private String parentPlanId;
/** 规划轮次，首次为 1 */
private Integer round;
/** 用户补充：[{"question":"...","answer":"..."}] */
private String answersJson;
/** 其他补充要求 */
private String feedback;
/** 实际使用的基线 Plan（用户可能编辑过） */
private String basePlanJson;
```

- TTL 仍为 7 天。
- 老文档 `round` 为 null 时按 1 处理。
- 不存完整用户 PageSchema，沿用现有约束。

### 4.6 `PagePlanService.plan` 流程

```
1. ensureConfigured()
2. 校验 context 大小（现有逻辑）
3. 若 dto.planId 非空：
   a. getOwned(planId, userId) -> 不存在/过期 1100
   b. status != draft -> 1200
   c. parent = draft
   d. previousPlan = dto.basePlan 非空 ? dto.basePlan : readTree(parent.planJson)
   e. baseMessage = hasText(dto.message) ? dto.message : parent.message
   f. round = (parent.round == null ? 1 : parent.round) + 1
   g. 校验 answers / feedback / basePlan 大小与格式
4. 否则：
   a. message 必填，否则 1001
   b. round = 1，parent = null
5. 组装检索 query：baseMessage + 已回答的 Q/A + feedback，截断到 2000 字符
6. 知识检索、组件目录、资源清单（现有逻辑）
7. planScene.buildMessages(..., previousPlan, answerPairs, feedback, round)
8. 调模型、解析、normalize、correctCitations（现有逻辑）
9. 若 parent != null：条件更新 parent.status=draft -> superseded
   - 更新失败：返回 1200「该规划已被新的规划替代，请刷新」
   - 更新成功后再保存新草稿
10. 保存新草稿：parentPlanId / round / answersJson / feedback / basePlanJson
11. 返回 PagePlanVO（含 parentPlanId、round）
```

**顺序要求**：先确认父草稿仍是 `draft` 并成功置为 `superseded`，再保存新草稿；避免两个并发再规划都成功。

**失败回滚**：如果第 9 步成功但第 10 步保存失败，父草稿已经是 `superseded`，用户无法重试。建议：

- 先保存新草稿（状态 `draft`），再条件更新父草稿；
- 父草稿更新失败时删除新草稿并返回 1200；
- 删除失败由 TTL 兜底。

实现时二选一，但要保证「不会出现两个有效的新版 Plan」。

### 4.7 知识检索 query

再规划的检索词不能只用原始需求，否则用户补充的信息不会进入召回。建议：

```java
String query = joinNonBlank(
        baseMessage,
        answersText,   // "问题：答案" 逐条拼接
        feedback
);
if (query.length() > 2000) query = query.substring(0, 2000);
```

- 首次规划 `answers`/`feedback` 为空，行为不变。
- 检索结果仍走现有 `correctCitations` 校正。

### 4.8 Prompt 修改

`free-ai/src/main/resources/prompts/page-plan/system.md`：

1. 在「输入」列表增加：

   ```
   - `replan`：再规划上下文，仅当这是对上一版规划的迭代时出现。
     - `parentPlanId`：上一版草稿 ID
     - `round`：当前轮次，从 2 开始
     - `previousPlan`：上一版完整 Plan，是本次规划的基线
     - `answers`：[{question, answer}]，与上一版 openQuestions 同序
     - `feedback`：其他补充要求
   ```

2. 增加「再规划要求」：

   ```
   1. previousPlan 是基线，不是新需求；未受影响的 section 保持 id、标题和结构稳定。
   2. 已回答的问题必须落实到 sections / dataBindings / interactions 中。
   3. 已回答的问题从 openQuestions 移除；新出现的问题加入 openQuestions。
   4. feedback 与 previousPlan 冲突时，以 feedback 为准，并在 risks 说明影响。
   5. 仍然输出完整 Plan JSON，不是 diff。
   6. 引用重新检索，citations 以本轮 knowledge 为准。
   ```

### 4.9 状态与动作收紧

`PagePlanService`：

- `confirm`：
  - 只有 `draft` 可以确认；
  - 已 `confirmed` 时幂等返回成功；
  - `rejected` / `superseded` 返回 `1200`。
- `reject`：
  - 只有 `draft` 可以放弃；
  - 已 `rejected` 时幂等返回成功；
  - `confirmed` / `superseded` 返回 `1200`。
- `generate`（`AiPageController`）：
  - 带 `planId` 时要求草稿状态为 `confirmed`，否则 `1200`；
  - 不带 `planId`、只带 `plan` 的兼容路径不变。

并发建议：用 `MongoTemplate.updateFirst` + `Query(where("_id").is(id).and("userId").is(userId).and("status").is("draft"))` 做条件更新，`modifiedCount == 0` 即视为状态已变化。

### 4.10 错误码汇总

| 场景 | code | message |
| --- | --- | --- |
| 草稿不存在 / 过期 | 1100 | 规划草稿不存在 |
| 状态不允许再规划 | 1200 | 该规划已确认/已放弃/已被新版替代，不能重新规划 |
| 状态不允许确认 | 1200 | 该规划已放弃/已被新版替代，不能确认 |
| 状态不允许生成 | 1200 | 该规划尚未确认，不能生成 |
| 首次 message 为空 | 1001 | message 不能为空 |
| 再规划没有任何补充 | 1001 | 请至少填写一条补充信息 |
| answers / feedback 超限 | 1001 | 对应字段提示 |
| basePlan 非法 | 1001 | basePlan 必须是 JSON 对象 |
| 模型输出不合法 | 1200 | 模型返回的规划不是合法 JSON，请重试 |

### 4.11 配额与日志

- 再规划是一次完整的 Plan 调用，正常计入每日请求数 / token 配额。
- 日志记录 `planId`、`parentPlanId`、`round`、耗时、token；**不打印 prompt、answers 原文、Authorization**。
- 检索降级、组件目录不可用等 warning 逻辑不变。

---

## 5. 前端修改方案

### 5.1 类型定义

`packages/ai/src/plan/types.ts`：

```ts
export interface PagePlanRequest {
  /** 首次规划必填；再规划时可选，作为额外指令 */
  message?: string;
  /** 再规划时传上一版 planId */
  planId?: string;
  /** 用户在卡片上编辑后的 Plan；不传则后端用草稿里的 planJson */
  basePlan?: PagePlan;
  /** 与上一版 openQuestions 同序；空串表示未回答 */
  answers?: string[];
  /** 其他补充要求 */
  feedback?: string;
  conversationId?: string;
  context?: PagePlanContext;
}

export interface PagePlanVO extends PagePlan {
  planId: string;
  parentPlanId?: string | null;
  round?: number;
  conversationId?: string | null;
  plan: PagePlan;
  warnings: string[];
  mode?: 'keyword' | 'hybrid';
  vectorUsed?: boolean;
  fallback?: boolean;
}

export type PagePlanState =
  | 'awaiting'
  | 'replanning'
  | 'generating'
  | 'generated'
  | 'rejected'
  | 'superseded';
```

`PagePlanDecisionResult.status` 保持 `'confirmed' | 'rejected'` 不变。

### 5.2 API 层

`apps/editor/src/api/modules/ai.ts`：

- `createPagePlanApi(payload, signal)` 签名不变，只是 `PagePlanRequest` 多了可选字段。
- 不需要新增接口函数。
- 超时仍为 `AI_PLAN_TIMEOUT = 120_000`；再规划同样是同步接口。

### 5.3 `useAiAssistant`

`apps/editor/src/ai/assistant/useAiAssistant.ts`：

1. 抽出公共函数：

   ```ts
   async function requestPlan(payload: PagePlanRequest, requestContext) {
     await ensureDynamicComponentTypes();
     const captured = takeSnapshot();
     snapshot = captured;
     const result = await createPagePlanApi({
       ...payload,
       ...(conversationId.value ? { conversationId: conversationId.value } : {}),
       context: {
         ...(captured.pageId ? { pageId: captured.pageId } : {}),
         ...(pageStore.moduleId ? { moduleId: String(pageStore.moduleId) } : {}),
         pageSchema: buildContext(captured),
         locale: 'zh-CN',
       },
     }, requestContext.signal);
     const planId = result.planId;
     return {
       plan: result,
       generate: (plan, context) => generateFromPlan(planId, plan, captured, context),
       reject: () => rejectPagePlanApi(planId).then(() => undefined),
     };
   }
   ```

2. `planRequest(content, ctx)`：

   ```ts
   return requestPlan({ message: content }, ctx);
   ```

3. 新增 `replanRequest(planId, basePlan, answers, feedback, ctx)`：

   ```ts
   return requestPlan({ planId, basePlan, answers, feedback }, ctx);
   ```

4. 错误处理沿用 `toPlanError`；`1100` 提示「规划已过期，请重新发送」，`1200` 直接展示后端 message。

5. 返回对象增加 `replanRequest`。

> 快照语义保持不变：每次再规划都重新 `takeSnapshot()`，生成/校验/应用仍以该次快照为准。

### 5.4 `AiAssistantDialog`

`apps/editor/src/ai/assistant/AiAssistantDialog.tsx`：

- 给 `AiChat` 传入：

  ```tsx
  replanRequest={ai.replanRequest}
  ```

- 其余不变。

### 5.5 `AiChat`

`packages/ai/src/chat/AiChat.tsx`：

1. 新增 prop：

   ```ts
   replanRequest: {
     type: Function,
     default: undefined,
   }
   ```

2. 新增 `runReplan(oldMessage, payload)`：

   ```ts
   const runReplan = async (oldMessage, payload) => {
     const request = props.replanRequest;
     if (!request) return;
     if (oldMessage.planState !== 'awaiting' || loading.value) return;

     const controller = new AbortController();
     abortController = controller;
     oldMessage.planState = 'replanning';

     // 1) 用户补充消息
     const summary = buildReplanSummary(payload.answers, payload.feedback, oldMessage.plan);
     if (summary) {
       messages.value.push({ id: nextId('u'), role: 'user', content: summary, status: 'done' });
     }

     // 2) 新 assistant 占位消息
     const assistant = createAssistantMessage();
     assistant.status = 'planning';
     messages.value.push(assistant);
     activeMessage = assistant;
     loading.value = true;

     try {
       const session = await request(payload, {
         signal: controller.signal,
         assistantMessageId: String(assistant.id),
       });
       if (controller.signal.aborted || statusOf(assistant) === 'cancelled') return;
       if (!session) throw new Error('AI 未返回规划结果，请重试');

       oldMessage.planState = 'superseded';
       assistant.plan = markRaw(session.plan);
       assistant.planSession = markRaw(session);
       assistant.planState = 'awaiting';
       assistant.status = 'done';
       assistant.loading = false;
       assistant.content = session.plan.summary || '已根据补充信息更新规划，请确认。';
       emit('plan', session.plan);
       emit('planReplan', oldMessage, session.plan);
     } catch (error) {
       if (controller.signal.aborted) {
         oldMessage.planState = 'awaiting';
         assistant.status = 'cancelled';
         assistant.loading = false;
         emit('aborted');
         return;
       }
       oldMessage.planState = 'awaiting'; // 失败后旧卡片仍可操作
       handleStreamError(assistant, error);
     } finally {
       loading.value = false;
       abortController = null;
       activeMessage = null;
       emit('finish', assistant.content);
     }
   };
   ```

3. `buildReplanSummary`：

   ```ts
   function buildReplanSummary(answers, feedback, plan) {
     const questions = plan?.plan?.openQuestions || plan?.openQuestions || [];
     const lines = [];
     answers.forEach((answer, i) => {
       if (answer?.trim()) lines.push(`${i + 1}. ${questions[i] || '补充'}：${answer.trim()}`);
     });
     if (feedback?.trim()) lines.push(`其他要求：${feedback.trim()}`);
     return lines.length ? `补充说明：\n${lines.join('\n')}` : '';
   }
   ```

4. 事件：

   - `emits` 增加 `'planReplan'`。
   - `rejectPlan` / `confirmPlan` 的 `awaiting` 判断保持不变。

5. 主输入框：

   - 再规划期间 `loading.value = true`，`send` 自动被拦截。
   - 再规划成功后 `loading=false`，输入框恢复。

### 5.6 `AiPlanCard`

`packages/ai/src/chat/components/AiPlanCard.tsx`：

1. Props：
   - `state` 支持 `'replanning' | 'superseded'`；
   - 增加 `disabled`（已存在）。

2. 数据：

   ```ts
   const answers = ref<string[]>([]);
   const feedback = ref('');

   const reset = () => {
     // 现有 summary / sections 逻辑
     answers.value = (source.openQuestions || []).map(() => '');
     feedback.value = '';
   };
   watch(() => props.plan, reset, { immediate: true });
   ```

3. `editable`：

   ```ts
   const editable = computed(() => props.state === 'awaiting' && !props.disabled);
   ```

4. 渲染 `openQuestions`：

   ```tsx
   openQuestions.length ? (
     <div>
       <div>待确认（填写后重新规划）</div>
       {openQuestions.map((question, index) => (
         <div key={index}>
           <p>· {question}</p>
           <textarea
             value={answers.value[index] || ''}
             disabled={!editable.value}
             maxlength={2000}
             placeholder="你的确认/选择…"
             onInput={(e) => { answers.value[index] = e.target.value; }}
           />
         </div>
       ))}
     </div>
   ) : null
   ```

5. 「其他补充」：

   ```tsx
   editable.value ? (
     <div>
       <div>其他补充</div>
       <textarea
         value={feedback.value}
         maxlength={4000}
         placeholder="例如：图表改成按日聚合"
         onInput={(e) => { feedback.value = e.target.value; }}
       />
     </div>
   ) : null
   ```

6. `canReplan`：

   ```ts
   const canReplan = computed(() =>
     editable.value &&
     (answers.value.some((answer) => answer.trim()) || feedback.value.trim())
   );
   ```

7. 再规划：

   ```ts
   const replan = () => {
     if (!canReplan.value) return;
     emit('replan', {
       planId: props.plan.planId,
       basePlan: buildPlan(),          // 包含用户对 summary/sections 的编辑
       answers: answers.value.map((answer) => answer.trim()),
       feedback: feedback.value.trim(),
     });
   };
   ```

8. footer：

   - `awaiting`：
     - `[放弃]` → `emit('reject')`
     - `[补充后重新规划]` → `replan()`，`disabled={!canReplan.value}`
     - `[确认并生成]` → `emit('confirm', buildPlan())`，`disabled={!canConfirm.value}`
   - `replanning`：`正在根据补充信息重新规划…`
   - `superseded`：`已由第 ${round} 版规划替代`
   - `rejected`：`已放弃本次规划`
   - `generated`：`已按该规划生成`
   - `generating`：`正在按规划生成页面…`

9. 标签：
   - `round > 1` 时显示 `第 N 版`；
   - 其余 `confidence` / `mode` / `fallback` 标签不变。

10. `buildPlan()`：

    - 继续返回 `{ ...source, summary, sections }`；
    - 再规划时作为 `basePlan` 传给后端，保证用户在卡片上改过的标题/意图不会丢。

### 5.7 `AiMessageItem`

`packages/ai/src/chat/components/AiMessageItem.tsx`：

- `emits` 增加 `'planReplan'`；
- `AiPlanCard` 增加：

  ```tsx
  onReplan={(payload) => emit('planReplan', props.message, payload)}
  ```

### 5.8 前端错误处理

| 后端返回 | 前端表现 |
| --- | --- |
| `1100` 规划草稿不存在 | 旧卡片回到 `awaiting`，提示「规划已过期，请重新发送」；建议同时禁用再规划 |
| `1200` 状态不允许 | 旧卡片回到 `awaiting` 或直接标记为不可用，展示后端 message |
| `1001` 参数错误 | 保留用户填写内容，展示 message，按钮恢复可点 |
| `1002` token 过期 | 沿用现有 `handleStreamError` 的刷新逻辑 |
| 网络/超时 | 保留答案，旧卡片回到 `awaiting`，新 assistant 消息显示错误与重试 |

### 5.9 历史会话

本次不改：

- `ai_messages` 不存 Plan，历史会话只显示普通消息；
- 刷新页面 / 重新打开历史会话不会恢复 Plan 卡片；
- 如果需要，阶段 2 再让后端把 Plan 轮次写成 `scene='page_plan'` 的消息，并让前端 `replaceMessages` 还原。

---

## 6. 兼容性

- **旧前端**：不传 `planId` / `answers` / `feedback`，行为与现在一致；`message` 仍必填。
- **旧草稿**：没有 `parentPlanId` / `round`，按 `round=1`、`parentPlanId=null` 处理。
- **旧客户端确认两次**：现在第二次会命中状态检查；`confirmed` 幂等返回成功，不会报错。
- **老版本 `reject` 后再确认**：现在返回 `1200`，这是预期收紧；前端本来也不应在 `rejected` 后显示确认按钮。
- **生成接口**：带 `planId` 但未确认的请求现在返回 `1200`；前端现有流程先 confirm 再 generate，不受影响。

---

## 7. 测试与验收

### 7.1 后端单测

`free-ai/src/test/java/com/free/ai/service/PagePlanServiceTest.java` 增加：

1. **再规划成功**
   - mock 父草稿 `status=draft`、`round=1`、`planJson` 含 2 个 openQuestions；
   - 请求 `planId + answers + feedback`；
   - 断言：父草稿被置为 `superseded`；新草稿 `parentPlanId`、`round=2`、`answersJson` 正确；返回 VO 的 `round=2`。
2. **首次规划仍可用**
   - 只传 `message`，断言 `round=1`、`parentPlanId=null`。
3. **状态不允许**
   - 父草稿 `confirmed` / `rejected` / `superseded` 时再规划 → `1200`。
4. **参数校验**
   - `planId` 缺失但 `answers` 非空 → `1001`；
   - 再规划没有任何补充 → `1001`；
   - `answers` 超长 → `1001`。
5. **父草稿过期 / 不存在** → `1100`。
6. **确认/驳回状态**
   - `confirm` 对 `rejected` / `superseded` → `1200`；
   - `reject` 对 `confirmed` / `superseded` → `1200`；
   - 重复 confirm / reject 幂等。

### 7.2 前端自测

1. Plan 有 3 个待确认项，填写 2 个 + 其他补充，点「补充后重新规划」：
   - 旧卡片 → `superseded`，新卡片 `round=2`；
   - 新 Plan 已落实填写项，未回答项仍在；
   - 聊天里出现用户补充消息。
2. 不填任何内容：「补充后重新规划」禁用。
3. 再规划请求失败：旧卡片回到 `awaiting`，已填答案保留，错误可见。
4. 再规划成功后点「确认并生成」：生成使用新版 Plan。
5. 旧卡片上的按钮全部消失，直接调接口返回 `1200`。
6. 规划过期（`1100`）：提示重新发送，不再自动重试。
7. 首次规划、驳回、确认生成回归通过。

### 7.3 验收标准

- 用户不再需要为了补充信息而重打整段需求。
- 每一版 Plan 都能看到「基于哪些补充」生成。
- 已确认 / 已放弃 / 已替代的 Plan 不能被误确认或误生成。
- 旧客户端与旧草稿不报错。

---

## 8. 实施顺序与工作量

| 阶段 | 内容 | 预估 |
| --- | --- | --- |
| 1 | 后端 DTO / VO / 草稿字段 + 参数校验 | 0.5 天 |
| 2 | `PagePlanService` 再规划流程 + 状态收紧 + 条件更新 | 1 天 |
| 3 | Prompt 与检索 query 更新 | 0.5 天 |
| 4 | 后端单测 + 接口自测 | 0.5 天 |
| 5 | 前端类型 / API / `useAiAssistant` | 0.5 天 |
| 6 | `AiPlanCard` 交互 + `AiChat` 再规划流程 | 1 天 |
| 7 | 联调、错误态、回归 | 0.5 天 |
| 8 | 文档与 OpenAPI 导出 | 0.5 天 |

合计约 **4–5 个工作日**（前后端可并行，联调 0.5 天）。

---

## 9. 涉及文件

### 后端

- `free-ai/src/main/java/com/free/ai/model/dto/PagePlanDTO.java`
- `free-ai/src/main/java/com/free/ai/model/vo/PagePlanVO.java`
- `free-ai/src/main/java/com/free/ai/model/document/AiPageDraftDoc.java`
- `free-ai/src/main/java/com/free/ai/service/PagePlanService.java`
- `free-ai/src/main/java/com/free/ai/scene/PagePlanScene.java`
- `free-ai/src/main/java/com/free/ai/controller/AiPageController.java`（generate 状态校验）
- `free-ai/src/main/resources/prompts/page-plan/system.md`
- `free-ai/src/test/java/com/free/ai/service/PagePlanServiceTest.java`

### 前端

- `packages/ai/src/plan/types.ts`
- `apps/editor/src/api/modules/ai.ts`（类型透传，函数签名不变）
- `apps/editor/src/ai/assistant/useAiAssistant.ts`
- `apps/editor/src/ai/assistant/AiAssistantDialog.tsx`
- `packages/ai/src/chat/AiChat.tsx`
- `packages/ai/src/chat/components/AiPlanCard.tsx`
- `packages/ai/src/chat/components/AiMessageItem.tsx`

### 文档

- `docs/P1前端配合说明.md`（Plan 请求字段、状态机、交互）
- `docs/AI大模型服务设计文档.md`（`page/plan` 契约与状态）
- `docs/openapi/`（重新导出）
- `CLAUDE.md`（free-ai 小节补充再规划语义）

---

## 10. 阶段 2 可选

1. **主输入框继续对话**：当最后一条 assistant 消息是 `awaiting` 的 Plan 时，用户在主输入框发送的内容自动作为 `feedback` 发起再规划，并在输入框上方提示「将基于当前规划补充」。
2. **Plan 历史回放**：后端把 Plan 轮次写入 `ai_messages`（`scene='page_plan'`，`content` 存 Plan JSON），前端 `replaceMessages` 还原 Plan 卡片，支持跨会话继续迭代。
3. **结构化编辑**：允许编辑 `components` / `dataBindings` / `interactions`，回传完整 Plan。
4. **Diff 展示**：新版与上一版对比 section 变化，帮助用户判断哪些内容被改动。
