#!/usr/bin/env node
/**
 * P2 PageSchema 漂移检测：比较基准页面和当前页面，输出 breaking/warning/info。
 *
 * 用法：
 *   node docs/eval/drift.mjs --baseline=base.json --current=current.json
 *   node docs/eval/drift.mjs --baseline=... --current=... --fail-on=breaking
 *
 * 输入可以是 PageSchema，也可以是 { schema } / { result: { schema } } / { type:"full", schema }。
 */
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(process.argv.slice(2).map((item) => {
  const [key, ...rest] = item.replace(/^--/, '').split('=');
  return [key, rest.length ? rest.join('=') : 'true'];
}));

const baselinePath = args.get('baseline');
const currentPath = args.get('current');
if (!baselinePath || !currentPath) {
  console.error('用法：node docs/eval/drift.mjs --baseline=base.json --current=current.json');
  process.exit(2);
}
const outPath = args.get('out')
  ? path.resolve(args.get('out'))
  : path.join(here, 'p2-drift-report.json');
const failOn = args.get('fail-on') || 'breaking';
const threshold = Number(args.get('threshold') || 0.35);

const baseline = normalize(JSON.parse(await readFile(path.resolve(baselinePath), 'utf8')));
const current = normalize(JSON.parse(await readFile(path.resolve(currentPath), 'utf8')));

const before = features(baseline);
const after = features(current);
const breaking = [];
const warnings = [];
const info = [];

diffSet('API_REMOVED', before.apis, after.apis, breaking,
  (key) => `接口/数据源被移除：${key}`, 'breaking');
diffSet('API_ADDED', after.apis, before.apis, warnings,
  (key) => `新增接口/数据源：${key}`, 'warning');
diffSet('TYPE_REMOVED', before.types, after.types, warnings,
  (key) => `组件类型被移除：${key}`, 'warning');
diffSet('TYPE_ADDED', after.types, before.types, warnings,
  (key) => `新增组件类型：${key}`, 'warning');
diffSet('VARIABLE_REMOVED', before.variables, after.variables, warnings,
  (key) => `变量被移除：${key}`, 'warning');
diffSet('CHILD_PAIR_REMOVED', before.childPairs, after.childPairs, warnings,
  (key) => `父子结构被移除：${key}`, 'warning');
diffSet('SERIES_REMOVED', before.seriesTypes, after.seriesTypes, warnings,
  (key) => `图表系列被移除：${key}`, 'warning');
diffSet('TABLE_COLUMN_REMOVED', before.tableColumns, after.tableColumns, warnings,
  (key) => `表格列被移除：${key}`, 'warning');
diffSet('FIELD_REMOVED', before.bindingFields, after.bindingFields, warnings,
  (key) => `绑定字段被移除：${key}`, 'warning');

for (const [key, type] of before.apiTypes) {
  const next = after.apiTypes.get(key);
  if (next && next !== type) {
    breaking.push({
      kind: 'SOURCE_TYPE_CHANGED',
      detail: `接口 ${key} 的 sourceType 从 ${type} 变为 ${next}`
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

const report = {
  checkedAt: new Date().toISOString(),
  baseline: path.resolve(baselinePath),
  current: path.resolve(currentPath),
  driftScore: Number(driftScore.toFixed(3)),
  breaking,
  warnings,
  info,
  stable: breaking.length === 0 && driftScore <= threshold
};
await writeFile(outPath, JSON.stringify(report, null, 2), 'utf8');

console.log(`DRIFT score=${report.driftScore} breaking=${breaking.length} warnings=${warnings.length} stable=${report.stable}`);
for (const item of breaking) console.log('BREAKING ' + item.kind + ': ' + item.detail);
for (const item of warnings) console.log('WARN ' + item.kind + ': ' + item.detail);
for (const item of info) console.log('INFO ' + item.kind + ': ' + item.detail);
console.log('report=' + outPath);

if (failOn === 'breaking' && breaking.length > 0) process.exit(1);
if (failOn === 'stable' && !report.stable) process.exit(1);

function normalize(input) {
  if (input && input.schema && typeof input.schema === 'object') return input.schema;
  if (input && input.result && input.result.schema) return input.result.schema;
  if (input && input.elementsMap) return input;
  throw new Error('输入不是 PageSchema / {schema} / {result.schema}');
}

function features(schema) {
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

function diffSet(kind, left, right, target, message, severity) {
  for (const key of left) {
    if (!right.has(key)) {
      target.push({ kind, detail: message(key), severity });
    }
  }
}
