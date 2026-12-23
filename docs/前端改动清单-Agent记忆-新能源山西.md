# 前端改动清单（后端回复）：Agent 记忆 · 新能源山西 26 页

> 日期：2026-12-23
> 对应前端清单：`Agent记忆-新能源山西26页提升方案.md` + `agent-memory-seed-shanxi.json`
> 后端状态：**已完成并本机验证**（规则已导入、评测题已建并激活、生成链路已改；free-ai 8083 已用新 jar 重启）。
> 原始资料已归档：[`Agent记忆-新能源山西26页提升方案.md`](./Agent记忆-新能源山西26页提升方案.md)、
> [`agent-memory-seed-shanxi.json`](./agent-memory-seed-shanxi.json)。

---

## 0. 结论

1. **参考页索引**：山西 26 页此前已全部在 `rq_page_index` 里（本次核对 26/26，`publishedVersion` 与各自 test 部署版本一致，无缺失/无错版），无需重建。
2. **记忆规则**：按 seed 完成增量导入——新增 **R24 / R25 / R26**（active），更新 **R18** 文案；没有重复导入陕西 seed。当前台账 `active 28 / pending 7 / retired 5`（manual 26 + auto 2）。
3. **评测题**：新建并激活 **`v3-2026-12-23`**，陕西 9 题 + 山西 10 题（JE1–JE10）共 19 题 active，另 JE11/JE12 以 `disabled` 放入同一版本；旧 `v2-2026-12-18`（9 题）保留。
4. **代码（P0 三项）全部落地**：
   - 常驻 prompt：`page-schema-guide.md` 新增「查询表单（SearchForm）与首屏默认渲染」；`page-generate/system.md` 加硬要求；
   - `SchemaTreeNormalizer`：不再删除 SearchForm 下所有 Button（只去重「查询/重置」并迁移动作），保留业务按钮，支持/保留 `slots.extra`；
   - 生成后校验：新增 `SEARCH_FORM_EVENTS_MISSING` / `SEARCH_FORM_FIELD_UNBOUND` / `FIRST_SCREEN_NO_DATA` 三类**可修复警告**（触发 `page_repair`，不改 `validated` 口径）。
5. **未做（建议后续）**：新增评测断言键 `requiredSearchFormEvents` / `firstScreenReady`（本轮只把检查放进生成后校验与 warnings）；R27 保持未激活；本轮未跑完整自动评测（见 §7）。

---

## 1. 参考页索引（§2.2）

```
POST /api/knowledge/page-index/list  { moduleId: "2134829534765789186" }
→ total=26（module 下 26 页全部有索引）
```

核对：26 页的 `publishedVersion` 与 `/api/pages/list` 里 test 环境指针的版本逐一比对，**0 处不一致**；不需要再调 `page-index/rebuild`（若后续页面重新发布，按既有流程重建对应页面即可）。

---

## 2. 记忆规则导入（§3）

### 2.1 结果

| seedId | 动作 | 结果 | 新 id / 说明 |
| --- | --- | --- | --- |
| R18 | 更新文案 | active，version 4 | id `6b24d89600aeaf465119dd5c`；文案改为「查询事件调列表接口（分页先 setVariable 把 page 置 1）；重置事件先 resetVariable 查询变量再 callApi/refresh 重查，不要只重置不查询」 |
| R24 | 新增 | active | id `6b2b8a57e553b8600c100337`；SearchForm 事件绑定 |
| R25 | 新增 | active | id `6b2b8a57e553b8600c100338`；首屏默认渲染 |
| R26 | 新增 | active | id `6b2b8a57e553b8600c100339`；多页签查询变量独立 |

- 台账变化：`active 25 → 28`（manual `23 → 26`、auto 仍 2），`pending 7`、`retired 5` 不变。
- 没有重复导入陕西 seed；旧的 `6b0e3764…2d0`（SearchForm 不要再加 Button）保持 `retired`，没有与 R24 同时生效。
- 可选 R27（默认选中与默认页签）未激活（seed 的 `optionalSeedItems` 仅作预留）。
- 导入时校验过 R18/R24-R26 的 title/text/note 与 seed 完全一致（UTF-8 字节级核对）。曾出现过一次本地脚本编码问题，已用 curl(UTF-8) 重写修正，最终库内容正确。
- 同样地，v3 题库首次写入时因 Windows PowerShell `Invoke-RestMethod` 的请求/响应编码问题导致 name/prompt 等中文出现乱码；已用 curl + UTF-8 文件逐题重写 v3 的 21 道题（含 2 道 disabled）与 purpose，并复核 `cases/detail` 原始字节无乱码标记（`æ/ç/è/é/Ã`）。**如后续导入 seed，请用 curl/脚本文件（UTF-8），不要用 PowerShell 的 `Invoke-RestMethod` 传输中文。**

### 2.2 `items/preview` 实测（10 道题面）

| 指标 | 结果 |
| --- | --- |
| 每道题返回条数 | **5**（maxLessons 上限） |
| 字数 | 401–469（≤1200） |
| conflicts | 0 |
| R18 是否在 5 条内 | 10 道中 4 道（JE3/JE8/JE9/JE10） |

**关于 R24/R25 没有出现在 preview 的 5 条里**：这不是关键词未命中，而是 `ItemSelector` 的轮转排序——`active` 里当前有 14 条 manual 规则 `injectionCount=0`，排序规则是「effective → 机械可判定(auto) → injectionCount 少 → id 小」，R24–R26 的 id（`6b2b8a57…`）排在老规则（`6b24d…`）之后，所以 preview 前 5 条被老的 0 次规则占满。**`items/preview` 不会累计注入次数**，所以靠调 `whenKeywords` 无法改变这个排序；真实生成会 `injectionCount+1`，老规则轮转之后新规则会进入预算。
因此本次不把「preview 能看到 R24/R25」作为正确性保证，**硬保证放在常驻 prompt + 生成后校验**（§3 的代码改动），符合清单 §3.3/§5 的结论（记忆最多 5 条且会轮转）。

---

## 3. 代码改动（§5.4 P0）

### 3.1 常驻 prompt

- `free-ai/src/main/resources/prompts/common/page-schema-guide.md`
  - 新增「**查询表单（SearchForm）与首屏默认渲染**」整节：SearchForm 自带查询/重置按钮、事件写在元素 `config.events`（`onSearch`/`onReset`）、`onSearch` 至少 callApi、`onReset` 先 resetVariable 再 callApi/refresh、其余右侧操作按钮放 `slots` 的 `extra` 插槽；`formItem.name` 写「变量名.字段名」且变量声明为 object + defaultValue（日期用 date 表达式）；首屏默认渲染 6 条（默认值、autoLoad、autoLoadOrder、variableWrites/autoSelectFirst、defaultActiveKey、eventName 固定）。
  - 原有事件示例处补充说明：该事件应写在元素 `config.events`，页面顶层 events 不驱动组件按钮。
- `free-ai/src/main/resources/prompts/page-generate/system.md`「生成要求」新增硬要求：查询表单必须带 onSearch/onReset 且首屏可渲染（变量默认值 + 主接口自动加载），详见结构参考。
- 输入/输出契约、其它 prompt（page-modify / page-repair 共享 guide）未改结构。

### 3.2 `SchemaTreeNormalizer`

（`free-ai/src/main/java/com/free/ai/semantic/SchemaTreeNormalizer.java`）

1. **不再删除 SearchForm 下所有 Button**：只删除名为「查询」/「重置」的重复按钮；「上一天/下一天/上月/当月/方案对比/批量导出」等业务按钮保留。
2. **删除前迁移事件**：若重复 Button 的 `config.events` 里有 `onClick` 且带 actions，且 SearchForm 的 `config.events` 尚无对应 `onSearch`/`onReset`（或 actions 为空），把 actions 迁到 SearchForm 上；已有事件不覆盖。
3. **保留并同步 `slots`**：
   - `syncTreeNode` 现在会递归 `slots[].elements`，槽内元素会进入 `elementsMap`（否则重建树时被丢）；
   - 重建树前按节点 id 记录原 `slots`，重建后原样接回；
   - 已经在 slots 里的元素从 `elements` 子节点移除（避免同一元素渲染两次）；
   - SearchForm 下剩余的 Button 子节点自动收进 `slots.extra`，与真实页面结构一致。
4. 未改 `childTypes` 修正、根容器、Tabs 等既有逻辑。

> 说明：真实山西页面的「上一天」等按钮位于 `elements` 树的 `SearchForm.slots[{name:"extra"}]`，而 `elementsMap` 里它们的 `parentId` 指向 SearchForm；本次同时兼容「按钮写在 slots」和「按钮作为 SearchForm 子节点」两种模型输出。

### 3.3 生成后校验与修复

- `PageSchemaValidator` 新增 `checkSearchFormAndFirstScreen`（在既有结构/引用校验之后执行），输出**警告**（不改变 `validated`）：
  | code | 触发条件 | 级别 |
  | --- | --- | --- |
  | `SEARCH_FORM_EVENTS_MISSING` | SearchForm 缺 `onSearch` 或 `onReset`，或两个事件的 actions 里没有 `callApi`/`refresh` | warning |
  | `SEARCH_FORM_FIELD_UNBOUND` | 查询字段 `config.props.formItem.name` 不是「变量.字段」或前缀不是已声明的 object 变量 | warning |
  | `FIRST_SCREEN_NO_DATA` | 页面有 SearchForm/数据组件，但既无 `autoLoad:true` 接口也无元素 `config.api.apiId` 绑定；或查询变量缺 `defaultValue` | warning |
- `RepairPolicy.REPAIRABLE_WARNING_CODES` 加入这 3 个 code，因此 `validateAndRepair` 会触发一次 `page_repair`；修复后仍不达标则保留 warning（后续可再决定是否升为 eval 硬失败）。
- `PageRepairServiceImpl` 的修复指令同步说明：除 errors 外，也修复 `PROP_TYPE` / `UNKNOWN_PROP` / `SEARCH_FORM_EVENTS_MISSING` / `SEARCH_FORM_FIELD_UNBOUND` / `FIRST_SCREEN_NO_DATA` 这几类警告。
- **未新增** `requiredSearchFormEvents` / `firstScreenReady` 两个 `expect` 键（清单 §5.4.4 的「建议后续」）。当前这些检查以 `validation.warnings` 的 code 暴露，前端/评测可据此观察；如要做成评测硬断言，下一步再改 `ExpectKeys` / `ExpectAssertions` / `SchemaFacts` / `CapabilityRuleEngine`（改动面较大，单独一轮更稳）。

---

## 4. 评测题（§4）

### 4.1 结果

- 新版本 **`v3-2026-12-23`**（`active=true`）：`totalCases=21`，其中 `active=19`（陕西 9 + 山西 10），`disabled=2`（JE11 / JE12，可选）。
- 旧 `v2-2026-12-18`（9 题）保持存在、非 active；`v1-2026-12-02` 未动。
- 陕西 9 题是从 v2 读出的 samples 复制进 v3（新 id，v2 原题保留未迁移）；山西题按 seed 的 prompt/expect/expectNotes/provenance/status 原样保存。

### 4.2 新题 id 对照

| seedId | 页面 | caseId | 状态 |
| --- | --- | --- | --- |
| JE1 | 基数管理 | `C-1798015633887` | active |
| JE2 | 交易单元信息 | `C-1798015633968` | active |
| JE3 | 私有数据核对 | `C-1798015634025` | active |
| JE4 | 结算报表 | `C-1798015634088` | active |
| JE5 | 出力分析 | `C-1798015634151` | active |
| JE6 | 电价分析 | `C-1798015634210` | active |
| JE7 | 中长期交易决策 | `C-1798015634254` | active |
| JE8 | 现货交易决策 | `C-1798015634302` | active |
| JE9 | 费用管理 | `C-1798015634349` | active |
| JE10 | 原始功率预测 | `C-1798015634396` | active |
| JE11 | 中长期数据 | `C-1798015634448` | disabled |
| JE12 | 私有数据导入 | `C-1798015634488` | disabled |

陕西 9 题（v3 内新 id）：`C-1798015626863`（E1）… `C-1798015627385`（E9），`moduleId=2112373170365976578`。

> 所有 expect 键都通过现有 `cases/keys` 白名单（20 个键）；`expectNotes`/`provenance` 已入库。

---

## 5. 自动化测试

| 测试 | 结果 |
| --- | --- |
| free-ai 全量 | **383** 通过（原 373 + 新增 10） |
| 新增 `SchemaTreeNormalizerSearchFormTest` | 4 条：去重并迁移 onClick → onSearch/onReset；已有事件不覆盖；保留 slots 不重复；保留业务按钮并进 extra |
| 新增 `PageSchemaValidatorSearchFormTest` | 5 条：缺事件告警、完整配置无新告警、字段未绑定告警、缺默认值/无 autoLoad 告警、autoLoad 满足首屏 |
| `RepairPolicyTest` | 新增 1 条：3 个新 warning code 都会触发修复 |
| free-page / free-knowledge / python | 本轮未改，沿用上一轮 146 / 347 / 92 通过 |

free-ai 已用新 jar 重启（8083，`scripts/run-free-ai.ps1` 等价方式：加载 `.env` 后 `java -jar`），`GET /api/ai/config` 返回 `enabled=true`。

---

## 6. 上线顺序（test / pre / prod）

1. 部署本批 free-ai（prompt + normalizer + validator + repair 改动）——只改 free-ai，其它服务无改动；
2. 把 seed 里的 3 条规则与 R18 更新按本机同样方式导入（各环境 `ai_quality_items` 独立）；注意 `POST /items` 与 `PUT /items/{id}` 的请求体用 UTF-8（建议用 curl/脚本文件，避免 PowerShell `Invoke-RestMethod` 的编码/解码坑）；
3. 各环境创建题库版本 `v3-2026-12-23`：复制当前生效版本（v2）的题 + 导入山西 10 题（+ 可选 2 题），再 `activate`；
4. 页面索引：若某环境没有山西 26 页索引，按 `page-index/list` 查缺后 `page-index/rebuild {pageId, env:"test"}` 补齐；本机已是 26/26；
5. 评测：先跑 `lessonMode=off` 与 `auto` 各一轮（见 §7），对比 `regression/latest` / `compare`。

---

## 7. 待办 / 待确认

1. **评测实跑**：本轮完成了数据导入与代码改动，尚未在本机发起 `lessonMode=off/auto` 两轮对照（10 题 × 2 轮，估算每轮约 10 分钟 / 18 万 tokens）。需要我代跑的话告知即可（或前端在评测页自行发起）。
   - 说明：曾发起了一轮 `lessonMode=off`（task `6b2b8d6df9d3734ddc6b47f2`，runId `2026-12-23-165943`），因发现题库中文乱码、题面不可用而立即取消（done 4/10，状态 cancelled）；乱码修复后尚未重新发起。该取消记录会留在评测运行历史里，不参与对照。
2. **新增评测断言键**（`requiredSearchFormEvents` / `firstScreenReady`）：本轮未做；当前以生成后校验的 warnings 暴露。
3. R27（默认选中与默认页签）仍为可选、未激活。
4. R24/R25 在 preview 的轮转排序中暂时排在老的 manual 规则之后（§2.2）；若希望它们更快生效，可考虑单独调整轮转策略（非本轮范围）。
5. 其它环境执行 `V32` / `V33` 与 `V30` / `V31`（前几轮遗留）仍需按各自清单补做。

---

## 8. 后端实现位置

- 规则/评测数据：本机 `free-ai.ai_quality_items`、`free-eval.ai_eval_case` / `ai_eval_case_set`（写入通过接口完成，未改代码）
- prompt：`free-ai/src/main/resources/prompts/common/page-schema-guide.md`、`prompts/page-generate/system.md`
- normalizer：`free-ai/src/main/java/com/free/ai/semantic/SchemaTreeNormalizer.java`
- 校验/修复：`free-ai/src/main/java/com/free/ai/validation/PageSchemaValidator.java`、`RepairPolicy.java`、`service/impl/PageRepairServiceImpl.java`
- 测试：`free-ai/src/test/java/com/free/ai/semantic/SchemaTreeNormalizerSearchFormTest.java`、`validation/PageSchemaValidatorSearchFormTest.java`、`validation/RepairPolicyTest.java`
- 归档：`docs/agent-memory-seed-shanxi.json`、`docs/Agent记忆-新能源山西26页提升方案.md`
