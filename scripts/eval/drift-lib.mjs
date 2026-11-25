/**
 * PageSchema 漂移打分（单一实现）。
 *
 * 这段算法原本只存在于 `drift.mjs`。基线改为从库里取之后，评测脚本也要用它，
 * 于是抽成模块：**两处必须同一套算法**，否则同一个基线在两个入口会算出不同分数，
 * 讨论"这次漂移了多少"就没有共同语言了。
 *
 * 打分口径（沿用原实现，不要随意改）：
 *   driftScore = 只在一侧出现的特征数 / 两侧特征并集大小      （0 = 完全一致，1 = 毫无重叠）
 *   breaking   = 会让页面失效的变化（接口被移除、接口 sourceType 改变）
 *   warnings   = 结构收缩或扩张（组件类型/变量/父子/系列/列/绑定字段的增删）
 */

/**
 * 漂移判定的**代码兜底值**。
 *
 * ⚠️ 这两个常量的权威来源已经迁到库里（`ai_eval_policy.driftThreshold` /
 * `ai_eval_policy.allowedBreaking`），脚本运行时会先读判据、读不到才用这里的值。
 * 保留它们只是为了让「刚部署、库里还没有判据」时脚本仍能跑。
 *
 * 为什么不再写死在这：判据会变，而写死意味着改一次要发版；
 * 更麻烦的是**没人知道有这份豁免名单**——新人看到 G08 一直漂移，会当成真回归。
 * 放进库并在页面上可见，它才会被清理。
 *
 * 算法（怎么算漂移分）仍留在本文件：它需要单测与 review，
 * 不属于"改一次不该发版"的东西。
 */

/** 判定「结构稳定」的漂移分上限；超过就算漂移 */
export const DEFAULT_DRIFT_THRESHOLD = 0.35;

/**
 * 允许 breaking 的用例（已知不稳定，不阻断）。
 *
 * P2-G08 排行页：模型有时只出图表不出表格，结构反复变。
 * P2-G10 极简描述：只给一句话，生成结果发散度天然高。
 *
 * ⚠️ 这是**历史遗留的豁免**，不是设计目标。用例修稳定后应当从判据里删掉。
 */
export const DEFAULT_ALLOWED_BREAKING = ['P2-G08', 'P2-G10'];

/** 从各种外层包装里取出 PageSchema */
export function normalizeSchema(input) {
  if (input && input.schema && typeof input.schema === 'object') return input.schema;
  if (input && input.result && input.result.schema) return input.result.schema;
  if (input && input.elementsMap) return input;
  throw new Error('输入不是 PageSchema / {schema} / {result.schema}');
}

/** 抽取用于比对的结构特征 */
export function features(schema) {
  const elements = Object.values(schema.elementsMap || {});
  const typeById = new Map(elements.map((element) => [element.id, element.type]));
  const types = new Set(elements.map((element) => element.type).filter(Boolean));
  const childPairs = new Set();
  for (const element of elements) {
    if (element.parentId && typeById.has(element.parentId)) {
      childPairs.add(`${typeById.get(element.parentId)}>${element.type}`);
    }
  }
  const apis = new Set();
  const apiTypes = new Map();
  for (const api of Object.values(schema.apis || {})) {
    if (!api || typeof api !== 'object') continue;
    const key = api.dataSourceCode || api.url || api.id;
    if (!key) continue;
    apis.add(key);
    apiTypes.set(key, api.sourceType || '');
  }
  const variables = new Set();
  for (const variable of Array.isArray(schema.variables) ? schema.variables : []) {
    if (variable && (variable.name || variable.code)) variables.add(variable.name || variable.code);
  }
  const seriesTypes = new Set();
  const tableColumns = new Set();
  const styleKeys = new Set();
  const bindingFields = new Set();
  let elementCount = 0;
  for (const element of elements) {
    elementCount++;
    const props = (element.config && element.config.props) || {};
    const style = (element.config && element.config.style) || {};
    for (const key of Object.keys(style)) styleKeys.add(`${element.type}.${key}`);
    for (const key of Object.keys(props)) {
      if (typeof props[key] === 'string' && /\{\{|\bvars\./.test(props[key])) {
        bindingFields.add(key);
      }
    }
    for (const series of Array.isArray(props.series) ? props.series : []) {
      if (series && series.type) seriesTypes.add(`${element.type}.${series.type}`);
    }
    for (const grid of Array.isArray(props.grids) ? props.grids : []) {
      for (const series of Array.isArray(grid.series) ? grid.series : []) {
        if (series && series.type) seriesTypes.add(`${element.type}.${series.type}`);
      }
    }
    for (const column of Array.isArray(props.columns) ? props.columns : []) {
      if (column && column.field) tableColumns.add(column.field);
    }
  }
  return {
    elementCount, types, childPairs, apis, apiTypes, variables,
    seriesTypes, tableColumns, styleKeys, bindingFields,
    all: new Set([
      ...types, ...childPairs, ...apis, ...variables,
      ...seriesTypes, ...tableColumns, ...bindingFields
    ])
  };
}

function diffSet(kind, left, right, target, message) {
  for (const key of left) {
    if (!right.has(key)) {
      target.push({ kind, detail: message(key), severity: 'warning' });
    }
  }
}

/**
 * 比较两个 PageSchema。
 *
 * 刻意**不接收** allowedBreaking：那是「按用例 id 判豁免」的业务规则，
 * 属于汇总层（`summarizeDrift`）的职责。把它塞进打分函数会让
 * “分数”依赖外部名单，同一个结构对在不同名单下算出不同的 stable，很难解释。
 *
 * @param baselineInput 基线（上一次的结构）
 * @param currentInput  本次结构
 * @param threshold     判定「稳定」的阈值，默认 0.35
 */
export function computeDrift(baselineInput, currentInput, threshold = 0.35) {
  const before = features(normalizeSchema(baselineInput));
  const after = features(normalizeSchema(currentInput));
  const breaking = [];
  const warnings = [];
  const info = [];

  diffSet('API_REMOVED', before.apis, after.apis, breaking,
    (key) => `接口/数据源被移除：${key}`);
  diffSet('API_ADDED', after.apis, before.apis, warnings,
    (key) => `新增接口/数据源：${key}`);
  diffSet('TYPE_REMOVED', before.types, after.types, warnings,
    (key) => `组件类型被移除：${key}`);
  diffSet('TYPE_ADDED', after.types, before.types, warnings,
    (key) => `新增组件类型：${key}`);
  diffSet('VARIABLE_REMOVED', before.variables, after.variables, warnings,
    (key) => `变量被移除：${key}`);
  diffSet('CHILD_PAIR_REMOVED', before.childPairs, after.childPairs, warnings,
    (key) => `父子结构被移除：${key}`);
  diffSet('SERIES_REMOVED', before.seriesTypes, after.seriesTypes, warnings,
    (key) => `图表系列被移除：${key}`);
  diffSet('TABLE_COLUMN_REMOVED', before.tableColumns, after.tableColumns, warnings,
    (key) => `表格列被移除：${key}`);
  diffSet('FIELD_REMOVED', before.bindingFields, after.bindingFields, warnings,
    (key) => `绑定字段被移除：${key}`);

  for (const [key, type] of before.apiTypes) {
    const next = after.apiTypes.get(key);
    if (next && next !== type) {
      breaking.push({
        kind: 'SOURCE_TYPE_CHANGED',
        detail: `接口 ${key} 的 sourceType 从 ${type} 变为 ${next}`,
        severity: 'breaking'
      });
    }
  }

  const union = new Set([
    ...before.types, ...after.types,
    ...before.apis, ...after.apis,
    ...before.variables, ...after.variables,
    ...before.childPairs, ...after.childPairs,
    ...before.seriesTypes, ...after.seriesTypes,
    ...before.tableColumns, ...after.tableColumns,
    ...before.bindingFields, ...after.bindingFields
  ]);
  const changed = [
    ...before.types, ...after.types,
    ...before.apis, ...after.apis,
    ...before.variables, ...after.variables,
    ...before.childPairs, ...after.childPairs,
    ...before.seriesTypes, ...after.seriesTypes,
    ...before.tableColumns, ...after.tableColumns,
    ...before.bindingFields, ...after.bindingFields
  ].filter((key, index, all) => all.indexOf(key) === index)
    .filter((key) => !(before.all.has(key) && after.all.has(key)));
  const driftScore = union.size ? changed.length / union.size : 0;

  if (before.elementCount !== after.elementCount) {
    info.push({
      kind: 'ELEMENT_COUNT_CHANGED',
      detail: `元素数量 ${before.elementCount} → ${after.elementCount}`
    });
  }
  if (before.styleKeys.size !== after.styleKeys.size) {
    info.push({
      kind: 'STYLE_KEYS_CHANGED',
      detail: `样式 key 数量 ${before.styleKeys.size} → ${after.styleKeys.size}`
    });
  }

  return {
    driftScore: Number(driftScore.toFixed(3)),
    breaking,
    warnings,
    info,
    stable: breaking.length === 0 && driftScore <= threshold,
    threshold
  };
}

/**
 * 汇总多次用例比对，得到看板要的 drift 段（形状与旧 `drift-summary.json` 一致）。
 *
 * @param cases          [{caseId, report, passed}]
 * @param baselineRunId  基线来源（原来是 baselineDir 磁盘路径，现在换成 runId）
 * @param threshold      漂移阈值
 * @param allowedBreaking 允许 breaking 的用例 id（已知问题，不阻断）
 * @param caseSetVersion 用例集版本，用于提示「基线不是同版本用例时可比性有限」
 */
export function summarizeDrift(cases, baselineRunId, threshold, allowedBreaking, caseSetVersion) {
  const rows = cases.map((item) => {
    const allowed = allowedBreaking.includes(item.caseId);
    return {
      caseId: item.caseId,
      driftScore: item.report.driftScore,
      breaking: item.report.breaking.length,
      effectiveBreaking: allowed ? 0 : item.report.breaking.length,
      allowedBreaking: allowed,
      warnings: item.report.warnings.length,
      stable: item.report.stable,
      passed: item.passed
    };
  });
  return {
    generatedAt: new Date().toISOString(),
    // 字段名沿用旧产物的 baselineDir 会被误读成路径，这里显式换成 runId
    baselineRunId: baselineRunId || null,
    caseSetVersion: caseSetVersion || null,
    threshold,
    total: rows.length,
    stable: rows.filter((row) => row.stable).length,
    breaking: rows.reduce((sum, row) => sum + row.breaking, 0),
    knownBreaking: rows.reduce((sum, row) => sum + (row.allowedBreaking ? row.breaking : 0), 0),
    effectiveBreaking: rows.reduce((sum, row) => sum + row.effectiveBreaking, 0),
    warningCases: rows.filter((row) => row.warnings > 0).length,
    cases: rows
  };
}
