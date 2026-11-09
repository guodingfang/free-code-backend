# Plan「补充信息后重新规划」— 前端补丁

> 2026-11-06 · 后端已实现（`free-ai`），本文件只列前端还需要改的两处接线。
>
> 依据：前端 dev server 当前源码（`192.168.9.123:9538`，仓库 `D:/work/frame/free-code`）。
> `@free-code/ai` 的聊天组件层（`AiChat.tsx` / `AiPlanCard.tsx` / `AiMessageItem.tsx` / `types.ts`）
> **已经实现**了 `replanRequest` / `replanning` / `superseded` / 答案输入 / 「补充后重新规划」按钮，
> 只差编辑器把 `replanRequest` 传进去。
>
> 状态（2026-11-06 复核）：**已接线**（`useAiAssistant.ts` 暴露 `replanRequest`，
> `AiAssistantDialog.tsx` 已透传），本文保留为改动记录。

---

## 1. `apps/editor/src/ai/assistant/useAiAssistant.ts`

当前文件已经 import 了 `AiChatReplanPayload`，但没有使用。把 `planRequest` 抽成公共函数，再补 `replanRequest`。

### 1.1 替换 `planRequest` 实现

```ts
  /**
   * P1 先规划后生成：先同步拿 Plan，用户确认后再走 `/ai/page/generate` 的 SSE。
   * 快照在规划时抓取，生成 / 校验 / 应用都以它为基准——用户可能改完 Plan 隔一会儿才确认。
   */
  async function planRequest(
    content: string,
    requestContext: { signal: AbortSignal },
  ): Promise<AiChatPlanSession | null> {
    return requestPlan({ message: content }, requestContext, '规划失败，请重试');
  }

  /**
   * 补充信息后重新规划：与首次规划共用同一条请求链路，
   * 只是 payload 里多了 planId / basePlan / answers / feedback。
   */
  async function replanRequest(
    payload: AiChatReplanPayload,
    requestContext: { signal: AbortSignal },
  ): Promise<AiChatPlanSession | null> {
    return requestPlan(payload, requestContext, '重新规划失败，请重试');
  }

  /** 首次规划与再规划共用的请求组装：快照、context、会话 ID 只在这里维护一份 */
  async function requestPlan(
    payload: Omit<PagePlanRequest, 'conversationId' | 'context'>,
    requestContext: { signal: AbortSignal },
    fallbackMessage: string,
  ): Promise<AiChatPlanSession> {
    // componentCatalog 不再随请求下发：传了会严格约束模型选型，交给后端自动补全；
    // 本地校验另用动态组件白名单兜底
    await ensureDynamicComponentTypes();
    const captured: RequestContextSnapshot = takeSnapshot();
    snapshot = captured;
    let planResult: PagePlanVO;
    try {
      planResult = await createPagePlanApi(
        {
          ...payload,
          ...(conversationId.value ? { conversationId: conversationId.value } : {}),
          context: {
            ...(captured.pageId ? { pageId: captured.pageId } : {}),
            // 模块归属参与后端知识检索过滤；页面详情里才有，不写进 PageSchema
            ...(pageStore.moduleId ? { moduleId: String(pageStore.moduleId) } : {}),
            pageSchema: buildContext(captured),
            locale: 'zh-CN',
          },
        },
        requestContext.signal,
      );
    } catch (error) {
      if (requestContext.signal.aborted) {
        throw new AiStreamApiError('已停止生成', { code: 0, stage: 'aborted' });
      }
      throw toPlanError(error, fallbackMessage);
    }

    const planId = planResult.planId;
    return {
      plan: planResult,
      generate: (plan, context) => generateFromPlan(planId, plan, captured, context),
      reject: () => rejectPagePlanApi(planId).then(() => undefined),
    };
  }
```

> 注意：返回值类型从 `Promise<AiChatPlanSession | null>` 变成 `Promise<AiChatPlanSession>` 也可以，
> 两个对外方法仍声明为 `| null` 以兼容 `AiChatPlanRequest` 的契约。

### 1.2 在 return 中导出

```ts
  return {
    config,
    configState,
    disabled,
    disabledReason,
    contextHint,
    scene,
    conversationId,
    conversationScene,
    ensureConfig,
    planRequest,
    replanRequest,   // 新增
    validateResult,
    applyHandler,
    handleMeta,
    handleStreamError,
    resetConversation,
    setConversation,
  };
```

---

## 2. `apps/editor/src/ai/assistant/AiAssistantDialog.tsx`

`<AiChat>` 增加一个 prop：

```tsx
                <AiChat
                  ref={chatRef}
                  planRequest={ai.planRequest}
                  replanRequest={ai.replanRequest}
                  validateResult={ai.validateResult}
                  applyHandler={ai.applyHandler}
                  disabled={ai.disabled.value}
                  disabledReason={ai.disabledReason.value}
                  contextHint={ai.contextHint.value}
                  placeholder="描述你想搭建或调整的内容，Enter 发送"
                  welcome={aiAssistantWelcome}
                  prompts={aiAssistantPrompts}
                  onMeta={ai.handleMeta}
                  onError={ai.handleStreamError}
                  onFinish={handleFinish}
                />
```

`AiChat` 内部用它判断 `replanEnabled={Boolean(props.replanRequest)}`；不传就只渲染「放弃 / 确认并生成」。

---

## 3. 后端契约（已上线，供联调对照）

### 3.1 再规划请求

```jsonc
POST /api/ai/page/plan
{
  "planId": "674a1f...",
  "basePlan": { "summary": "...", "sections": [ ... ] },
  "answers": ["需要，导出 Excel", ""],
  "feedback": "图表改成按日聚合",
  "conversationId": "可选",
  "context": { "pageId": "...", "pageSchema": { ... }, "locale": "zh-CN" }
}
```

- 首次规划仍是 `{ message, conversationId?, context? }`，`message` 必填。
- 再规划至少要有一种补充：`message` / 任一非空 `answers` / `feedback`，否则 `1001`。
- `answers` 与上一版 `openQuestions` **同序**，空串表示未回答；最多 20 项、单条 ≤ 2000 字符。
- `feedback` ≤ 4000 字符；`basePlan` 必须是 JSON 对象且 ≤ 256 KB。

### 3.2 响应新增字段

```jsonc
{
  "planId": "新版草稿 ID",
  "parentPlanId": "上一版草稿 ID；首次为 null",
  "round": 2
}
```

### 3.3 状态语义

- 旧草稿在再规划成功后置为 `superseded`；前端只需把旧卡片标记为 `superseded`（`AiChat` 已做）。
- 只有 `draft` 可以再规划 / 确认 / 驳回；状态冲突返回 `1200`。
- `page/generate` 传 `planId` 时要求草稿 `confirmed`，否则 `1200`；
  前端现有 `generateFromPlan` 先 confirm 再生成，不需要改。
- confirm 失败时只有 `1100` 降级为「带 plan 继续」，其它错误已经抛到错误通道。

---

## 4. 联调验证

1. 首次规划 → 卡片出现 → 不填任何补充，「补充后重新规划」应为禁用态。
2. 填 1 条待确认 + 其他补充 → 点「补充后重新规划」：
   - 聊天里插入一条「补充说明」用户消息；
   - 旧卡片变「已由第 2 版规划替代」；
   - 新卡片带「第 2 版」标签，`round=2`。
3. 新版规划应已落实填写项，未回答的问题仍在 `openQuestions` 里。
4. 再规划请求失败：旧卡片回到 `awaiting`，已填答案不丢，错误消息可见、可重试。
5. 新版卡片点「确认并生成」→ 生成使用新版 `planId`。
6. 对已确认 / 已放弃的卡片直接调接口 → `1200`，前端展示后端 message。
7. 旧行为回归：首次规划、驳回、确认生成都不变。

---

## 5. 不在本次范围

- `@free-code/ai` 聊天层的 UI（已实现）。
- 历史会话回放 Plan 卡片（仍不存 `ai_messages`）。
- 在卡片上编辑 `components` / `dataBindings` / `interactions`（仍只读）。
