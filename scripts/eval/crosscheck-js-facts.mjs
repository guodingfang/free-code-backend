#!/usr/bin/env node
/**
 * 交叉验证：把 JS 侧 schemaIndex 抽出的事实导出成与 Java 完全同构的 JSON。
 *
 * 目的只有一个：证明「判定逻辑从 JS 搬到 Java」之后，**看到的事实没有变**。
 * 事实一致是判定一致的前提；如果事实就不一样，后面比较判定结果没有意义。
 *
 * 用法（迁移验证用，不参与常规流程）：
 *   node scripts/eval/crosscheck-js-facts.mjs <schema目录> <输出文件>
 */

import { readFile, readdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

// 与 scripts/eval/run-p2-generation-eval.mjs 里的 schemaIndex 保持同一口径。
// 这里刻意**独立实现一份**而不是 import：导出的是"历史脚本的口径"，
// 直接 import 会让两边一起变，失去对照意义。
const DATA_COMPONENT_TYPES = new Set(['DataCard', 'MetricCard', 'ChartPro', 'BarChart',
  'ColumnChart', 'LineChart', 'PieChart', 'TablePro', 'Table', 'List']);

function indexOf(schema) {
  const elements = Object.values(schema.elementsMap || {}).filter((x) => x && typeof x === 'object');
  const types = new Set(elements.map((x) => x.type).filter(Boolean));
  const apis = Object.values(schema.apis || {}).filter((x) => x && typeof x === 'object');
  const urls = apis.map((a) => a.url || '').filter(Boolean);

  const dataSources = new Set();
  const dicts = new Set();
  const variables = new Set();
  let tableColumns = 0;
  let dataCards = 0;
  let selectWithOptions = 0;
  let chartGrids = 0;
  const seriesTypes = [];
  const styleKeys = new Set();
  const childPairs = new Set();
  let dataComponents = 0;
  let boundDataComponents = 0;

  for (const api of apis) {
    if (api.dataSourceCode) dataSources.add(api.dataSourceCode);
    if (api.code) dataSources.add(api.code);
  }
  const schemaDicts = schema.dicts;
  if (Array.isArray(schemaDicts)) {
    for (const item of schemaDicts) if (item && item.dictType) dicts.add(item.dictType);
  } else if (schemaDicts && typeof schemaDicts === 'object') {
    for (const key of Object.keys(schemaDicts)) dicts.add(key);
  }
  const schemaVars = schema.variables;
  if (Array.isArray(schemaVars)) {
    for (const item of schemaVars) {
      if (item && (item.name || item.code)) variables.add(item.name || item.code);
    }
  } else if (schemaVars && typeof schemaVars === 'object') {
    for (const key of Object.keys(schemaVars)) variables.add(key);
  }

  const typeOf = new Map(elements.map((e) => [e.id, e.type]));
  for (const element of elements) {
    const parentType = typeOf.get(element.parentId);
    if (parentType && element.type) childPairs.add(`${parentType}>${element.type}`);

    const config = element.config || {};
    const props = config.props || {};
    if (element.type === 'DataCard') dataCards++;
    if (element.type === 'Select') {
      const api = config.api || {};
      const hasApi = typeof api.apiId === 'string' && api.apiId.trim() !== '';
      const hasDict = typeof api.dictType === 'string' && api.dictType.trim() !== '';
      if (hasApi || hasDict) selectWithOptions++;
    }
    if (element.type === 'TablePro' && Array.isArray(props.columns)) {
      tableColumns = Math.max(tableColumns, props.columns.length);
    }
    if (config.api && config.api.dataSourceCode) dataSources.add(config.api.dataSourceCode);
    if (config.api && config.api.dictType) dicts.add(config.api.dictType);
    if (config.style && typeof config.style === 'object') {
      for (const [key, value] of Object.entries(config.style)) {
        if (value != null && value !== '') styleKeys.add(key);
      }
    }
    const isChart = ['ChartPro', 'BarChart', 'ColumnChart', 'LineChart'].includes(element.type);
    if (isChart) {
      const grids = Array.isArray(props.grids) ? props.grids : [];
      if (element.type === 'ChartPro') chartGrids += grids.length;
      for (const grid of grids) {
        for (const series of grid.series || []) if (series && series.type) seriesTypes.push(series.type);
      }
      for (const series of props.series || []) if (series && series.type) seriesTypes.push(series.type);
    }
    if (DATA_COMPONENT_TYPES.has(element.type)) {
      dataComponents++;
      const api = config.api || {};
      const hasApi = typeof api.apiId === 'string' && api.apiId.trim() !== '';
      const hasDict = typeof api.dictType === 'string' && api.dictType.trim() !== '';
      const hasStatic = Array.isArray(props.dataList) && props.dataList.length > 0;
      const hasVar = JSON.stringify(element).includes('{{ vars.');
      if (hasApi || hasDict || hasStatic || hasVar) boundDataComponents++;
    }
  }

  return {
    types: [...types],
    childPairs: [...childPairs],
    seriesTypes,
    tableColumns,
    selectWithOptions,
    dataCards,
    chartGrids,
    dataComponents,
    boundDataComponents,
    urls,
    dataSources: [...dataSources],
    dicts: [...dicts],
    variables: [...variables],
    styleKeys: [...styleKeys],
  };
}

async function main() {
  const [dir, outFile] = process.argv.slice(2);
  if (!dir || !outFile) {
    console.error('用法: node scripts/eval/crosscheck-js-facts.mjs <schema目录> <输出文件>');
    process.exit(2);
  }
  const files = (await readdir(dir)).filter((name) => name.endsWith('.json')).sort();
  const rows = [];
  for (const name of files) {
    const schema = JSON.parse(await readFile(path.join(dir, name), 'utf8'));
    rows.push({ caseId: name.replace('.json', ''), ...indexOf(schema) });
  }
  await writeFile(outFile, JSON.stringify(rows, null, 2), 'utf8');
  console.log(`[crosscheck] JS 侧导出 ${rows.length} 份事实 → ${outFile}`);
}

main().catch((error) => {
  console.error('[crosscheck] 失败:', error.message);
  process.exit(1);
});
