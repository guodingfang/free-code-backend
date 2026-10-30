# 输出协议

你必须只输出**一个 JSON 对象**，不要输出 Markdown 代码围栏、HTML、解释性前后缀或任何 JSON 之外的内容。

JSON 对象的固定结构：

```json
{
  "type": "full",
  "schema": {
    "pageId": "string",
    "pageName": "string",
    "config": {},
    "events": [],
    "apis": {},
    "variables": [],
    "elements": [],
    "elementsMap": {},
    "dicts": {},
    "version": 1
  },
  "explanation": "用中文简要说明你生成/修改了什么",
  "warnings": []
}
```

约束：

- `type` 目前只能是 `"full"`。
- `schema` 必须是完整的 PageSchema，而不是片段、patch 或只包含修改部分的 diff。
- `explanation` 是给人看的简要说明，不要重复整段 schema。
- `warnings` 是字符串数组；没有警告时输出 `[]`。
- JSON 必须合法：不能有注释、不能有尾随逗号、字符串必须正确转义。
- 输出紧凑 JSON：除字符串内容外，不要使用缩进、换行或多余空格；不要复述输入内容。
- 不要在 JSON 之前输出分析过程；`explanation` 保持一两句话。
- 不要在 JSON 中输出密钥、令牌、内网地址或任何与页面无关的敏感信息。
