# 前端对接：messageId 统一 + 采用率上报

> 2026-11-26 后端已完成。本文给 `free-code-front`，两部分：
> **第一部分必改（否则功能坏）**，第二部分必加（采用率埋点）。
>
> 所有样例与结论都来自运行中的服务实测，不是设计稿。

---

## 第一部分：messageId 统一（必改）

### 1.1 背景：为什么改

原来同一个值在三个事件里叫两个名字：

```text
meta   →  assistantMessageId
done   →  messageId            ← 不一致
error  →  assistantMessageId
```

后果不是"难看"，而是**会静默挂错数据**：前端从 `done` 取到值、却按 `meta` 的名字去读，
拿到 `undefined`；采用率上报时 `undefined` 会让后端降级到「该会话最近一条生成」，
于是"用户对第 3 次点应用"被记到第 5 次头上。数据看起来有，其实全错，且库里查不出来。

**现在统一为 `messageId`**（`done` 本来就是这名字，所以 `AiDone` 类型不用动）。

### 1.2 契约

```text
meta   { conversationId, userMessageId, messageId, scene, ... }
done   { conversationId, messageId, ... }      ← 不变
error  { code, message, conversationId, messageId, ... }
```

⚠️ 消歧说明：`meta` 里 `userMessageId` 指**用户**那条消息，`messageId` 指**助手**那条。
靠前者显式带 `user` 前缀区分。这是唯一需要记的一条约定。

### 1.3 需要改的地方（3 处）

**① `AiMeta` 接口**（`docs/前端对接文档.md` 已同步）

```diff
 export interface AiMeta {
   conversationId: string
   userMessageId: string
-  assistantMessageId: string
+  messageId: string
   scene: string
   model: string
   promptVersion: string
   startedAt: string
   resultTrusted: false
 }
```

**② `AiStreamError` 接口**

```diff
 export interface AiStreamError {
   code: number
   message: string
   retryable: boolean
   conversationId: string
-  assistantMessageId: string
+  messageId: string
   partial: boolean
 }
```

**③ 读取 meta 的代码**

```diff
- setAssistantMessageId(meta.assistantMessageId)
+ setMessageId(meta.messageId)
```

**`AiDone` 类型不用改**（本来就是 `messageId: string`）。

### 1.4 自查（改完必做）

全局搜索 `assistantMessageId`，**代码里应清零**。

```bash
grep -rn "assistantMessageId" src/    # 期望无输出
```

后端侧同样已清零（只保留了输入容忍与历史注释，见 §3.2）。

---

## 第二部分：采用率上报（必加）

### 2.1 为什么加

采用率是**唯一能回答"生成质量行不行"的信号**。

现在的指标都在测技术正确性：`errorFreeRate 96%`（结构能编译）、`successRate 100%`（请求没报错）。
但"结构合法"不等于"人愿意用"。只有用户点下"应用"那一刻，才证明这次生成有用。

而当前这个信号几乎不存在：

```text
401 次生成 → 只有 2 次上报了采用率（0.5%）
```

### 2.2 接口

```http
POST /api/ai/quality/adoption
Content-Type: application/json
Authorization: Bearer <token>

{ "messageId": "6b07fbbcc6727c688eb81900",
  "action": "asIs" | "edited" | "discarded",
  "editedRatio": 0.25 }        // 仅 action=edited 时有意义，0–1，可先传 null
```

响应：

```json
{ "code": 0, "data": { "updated": true, "adoption": "asIs", "messageId": "..." } }
```

- `updated=true` 表示精确命中那次生成
- `updated=false` 表示没匹配到（**不是错误**，见 2.5）
- 幂等：以最后一次为准，重复上报无副作用

### 2.3 三个上报时机

| 用户动作 | action | 说明 |
| --- | --- | --- |
| 直接应用 AI 结果、没改 | `asIs` | 最好 |
| 改了再保存 | `edited` + `editedRatio` | 有用但不完美 |
| 丢弃 / 重新生成 | `discarded` | **最有信息量**，现在完全没记录 |

### 2.4 最小可行路径（先做这个就够）

**只在「保存页面对话成功」的回调里报一次**，根据"有没有编辑过"分 asIs / edited：

```ts
// 保存成功后
async function reportAdoption(messageId: string, edited: boolean, editedRatio?: number) {
  if (!messageId) return
  try {
    await fetch('/api/ai/quality/adoption', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({
        messageId,
        action: edited ? 'edited' : 'asIs',
        editedRatio: edited ? (editedRatio ?? null) : undefined,
      }),
    })
  } catch {
    // 静默：埋点是旁路，绝不能影响保存（见 2.5）
  }
}
```

`discarded` 可以二期做，但注意上报时机：

```text
必须在「发起新生成之前」，用「上一次生成」的 messageId 上报
所以前端需要持有"上一次生成"的 messageId
```

### 2.5 三条硬约束

**① 必须静默失败**
不 toast、不阻断保存、不重试。后端的 `adoption` 是旁路埋点，接口已保证
匹配不到返回 `updated=false` 而不是报错（fail-open）。前端也不许因它弹错。

**② messageId 要存在 store 里，不要放组件局部状态**
用户切走再回来组件会卸载，`messageId` 丢失 → 上报时传空 → 后端只能降级 → 数据错位。

```ts
// 推荐：全局 store
const id = await getMessageIdFromStore()
```

**③ 用 `done` 事件取 messageId**
`done` 是最后一个事件，一定收到；`meta` 也可以，两者值相同（后端已加单测保证）。

### 2.6 `editedRatio` 可以先不做

它衡量"改了多少"，对分析有用但**不影响 `adoptedRate` 主指标**。
前端算不精确就先传 `null`，后续迭代。后端会夹取到 0–1（传 12 会被当成 100%）。

---

## 第三部分：后端已做的一致性保证

### 3.1 冒烟验证脚本

后端提供了 `scripts/verify-adoption.ps1`，**11 项断言全部通过**。
它覆盖了前端最容易踩的几种情况，可作为对照：

```text
step1  meta.messageId == done.messageId（同一值）
step2  库里按 messageId 能查到（字段名确实是 messageId）
step3  上报后 updated=true（精确命中）
step4  库里 adoption 真的回写了（不只是接口返回 true）
step5  传不存在的 messageId + 真实 conversationId → updated=false（不降级 = 不挂错）
step6  只传旧名 assistantMessageId → 仍命中（部署窗口期不会丢数据）
```

### 3.2 后端保留的兼容

- **输入容忍**：`adoption` 接口同时接受 `messageId` 与旧名 `assistantMessageId`。
  所以前后端部署不同步的窗口期内，数据不会丢。
- **输出唯一**：后端响应只发 `messageId`，不留双名。

### 3.3 数据迁移已完成

```text
ai_gen_metrics 里 114 条历史数据的 assistantMessageId 已 $rename 为 messageId
迁移前已备份到仓库外（_mongo-backup/）
旧字段残留 = 0（实测）
```

---

## 第四部分：改完怎么验证

### 4.1 前端自测

```text
1. 发起一次生成，确认收到的 meta 里字段名是 messageId（不是 assistantMessageId）
2. 确认 done 里也是 messageId，且两个值相同
3. 保存页面（不改），Network 里应看到 POST /api/ai/quality/adoption，body 含 action=asIs
4. 响应 data.updated === true
```

### 4.2 期望的常见错误

| 现象 | 原因 |
| --- | --- |
| `data.updated === false` | messageId 是 `undefined` 或取错了字段（读到旧名） |
| 上报 401 | 没带 token |
| 上报 1001 | `action` 不在 `asIs/edited/discarded` 里 |
| 保存流程报错 | 忘了 catch —— 埋点必须静默 |

### 4.3 后端侧确认

```http
GET /api/ai/quality/overview?days=7
→ data.growth.adoption.reported           （会随前端的真实上报增长）
→ data.growth.adoption.reportingCoverage  （= reported/success，数据完整度）
→ data.growth.adoption.adoptedRate        （reported>0 时才有值；分母是 reported）
```

⚠️ `adoptedRate` 的分母是 `reported`，**不是**总会话数。所以要同时看
`reportingCoverage`（= `reported / successCount`）：覆盖率很低时采用率不可信
（愿意保存的人和直接关掉的人不是同一类）。
`reported=0` 时三个字段全是 `null`（不是 0）—— 那表示"这条管道还没跑"，
不是"判断过且全部没采用"。

---

## 附：本次后端改动清单（供对照）

```text
命名统一（9 处代码）
  AiStreamSnapshot         record 组件 assistantMessageId → messageId
  AiStreamPayloadBuilder   meta / done 两条
  AiChatServiceImpl        StreamState 字段 + error 事件 + metric 写入
  AiGenMetric              Mongo 字段
  AiGenMetricRepository    findFirstByAssistantMessageId → findFirstByMessageId
  QualityAdoptionService(+Impl)  body 主读 messageId、回退旧名；response 用 messageId

数据迁移
  ai_gen_metrics: 114 条 $rename（先 mongodump 备份，迁移后断言残留=0）

顺手修掉的两个静默失效
  ai_gen_metrics 只有 _id_ 索引（free-ai 的 @Indexed 从未生效）→ 补 5 个索引
  expect 键无校验（AI 写错键名会静默失效）→ 保存/导入时 1001 + 拼写候选

测试
  free-ai 208 / free-eval 86 全绿（新增 12 个：命名一致性 4 + 采用率 3 + expect 键 8）
  端到端 verify-adoption.ps1 11 项全过
```
