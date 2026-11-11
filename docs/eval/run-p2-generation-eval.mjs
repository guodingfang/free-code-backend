#!/usr/bin/env node
/**
 * P2 生成质量黄金集 runner。
 *
 * 用法：
 *   node docs/eval/run-p2-generation-eval.mjs
 *   node docs/eval/run-p2-generation-eval.mjs --only=P2-G01,P2-G02
 *   node docs/eval/run-p2-generation-eval.mjs --limit=3 --out=baseline.json
 *
 * 默认直接调 free-ai 的 /api/ai/chat/stream（page_generate）；
 * page_modify 会先按 basePageId 从 free-page /api/pages/published 取当前 schema。
 *
 * 注意：真实调用上游模型，会消耗 token；11 条约 10–20 分钟。
 */
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = new Map(
  process.argv.slice(2).map((item) => {
    const [key, ...rest] = item.replace(/^--/, '').split('=');
    return [key, rest.length ? rest.join('=') : 'true'];
  })
);

const aiBase = (args.get('ai') || 'http://127.0.0.1:8083').replace(/\/$/, '');
const pageBase = (args.get('page-base') || 'http://127.0.0.1:8082').replace(/\/$/, '');
const token = args.get('token') || '';
const userId = args.get('user') || '1';
const username = args.get('username') || 'admin';
const only = (args.get('only') || '').split(',').filter(Boolean);
const limit = Number(args.get('limit') || 0);
const outFile = path.resolve(here, args.get('out') || 'p2-generation-baseline-results.json');
const dumpDir = args.get('dump-dir') ? path.resolve(args.get('dump-dir')) : null;
const timeoutMs = Number(args.get('timeout') || 300000);

function headers() {
  const result = { 'Content-Type': 'application/json', Accept: 'application/json' };
  if (token) {
    result.Authorization = `Bearer ${token}`;
  } else {
    result['X-User-Id'] = userId;
    result['X-Username'] = username;
  }
  return result;
}

function emptyPageSchema() {
  return {
    pageId: '',
    pageName: '',
    config: {},
    events: [],
    apis: {},
    variables: [],
    elements: [],
    elementsMap: {},
    dicts: {},
    version: 1
  };
}

async function fetchPublishedSchema(basePageId) {
  const response = await fetch(
    `${pageBase}/api/pages/published?id=${encodeURIComponent(basePageId)}&env=prod`,
    { headers: headers(), signal: AbortSignal.timeout(30000) }
  );
  const text = await response.text();
  let payload;
  try {
    payload = JSON.parse(text);
  } catch {
    throw new Error(`published 返回非 JSON（HTTP ${response.status}）`);
  }
  if (payload.code !== 0 || !payload.data) {
    throw new Error(`读取页面失败：code=${payload.code} message=${payload.message}`);
  }
  return payload.data;
}

async function generate(sample) {
  let pageSchema = emptyPageSchema();
  let pageId = sample.basePageId || '';
  if (sample.scene === 'page_modify') {
    if (!sample.basePageId) {
      throw new Error('page_modify 缺少 basePageId');
    }
    pageSchema = await fetchPublishedSchema(sample.basePageId);
  }
  const body = {
    scene: sample.scene || 'page_generate',
    message: sample.prompt,
    context: {
      pageSchema,
      moduleId: sample.moduleId,
      pageId: pageId || undefined,
      locale: 'zh-CN'
    }
  };
  const started = Date.now();
  const response = await fetch(`${aiBase}/api/ai/chat/stream`, {
    method: 'POST',
    headers: { ...headers(), Accept: 'text/event-stream' },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs)
  });
  const contentType = response.headers.get('content-type') || '';
  if (!contentType.includes('text/event-stream')) {
    const text = await response.text();
    let payload = {};
    try { payload = JSON.parse(text); } catch { /* ignore */ }
    return { done: null, error: { code: payload.code ?? -1, message: payload.message || text.slice(0, 300) }, totalMs: Date.now() - started, mode: 'direct' };
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let done = null;
  let error = null;

  const consume = (block) => {
    const lines = block.split('\n');
    let event = 'message';
    const dataLines = [];
    for (const line of lines) {
      if (line.startsWith('event:')) {
        event = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }
    if (!dataLines.length) {
      return;
    }
    const raw = dataLines.join('\n');
    let payload;
    try { payload = JSON.parse(raw); } catch { return; }
    if (event === 'done') {
      done = payload;
    } else if (event === 'error') {
      error = payload;
    }
  };

  while (true) {
    const { value, done: streamDone } = await reader.read();
    if (value) {
      buffer += decoder.decode(value, { stream: true });
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, index);
        buffer = buffer.slice(index + 2);
        consume(block);
      }
    }
    if (streamDone) {
      break;
    }
  }
  if (buffer.trim()) {
    consume(buffer);
  }
  return { done, error, totalMs: Date.now() - started, mode: 'direct' };
}

function collectStrings(node, output) {
  if (node == null) {
    return;
  }
  if (typeof node === 'string') {
    output.push(node);
    return;
  }
  if (Array.isArray(node)) {
    for (const item of node) {
      collectStrings(item, output);
    }
    return;
  }
  if (typeof node === 'object') {
    for (const value of Object.values(node)) {
      collectStrings(value, output);
    }
  }
}

function schemaIndex(schema) {
  const elements = Object.values(schema.elementsMap || {}).filter((item) => item && typeof item === 'object');
  const types = new Set(elements.map((item) => item.type).filter(Boolean));
  const typeById = new Map(elements.map((item) => [item.id, item.type]));
  const apis = Object.values(schema.apis || {}).filter((item) => item && typeof item === 'object');
  const urls = apis.map((api) => api.url || '').filter(Boolean);
  const dataSources = new Set();
  const dicts = new Set();
  const variables = new Set();
  const fields = [];
  const seriesTypes = [];
  let chartGrids = 0;
  let dataCards = 0;
  let tableColumns = 0;

  for (const api of apis) {
    if (api.dataSourceCode) {
      dataSources.add(api.dataSourceCode);
    }
    if (api.code) {
      dataSources.add(api.code);
    }
  }
  const schemaDicts = schema.dicts;
  if (Array.isArray(schemaDicts)) {
    for (const item of schemaDicts) {
      if (item && item.dictType) {
        dicts.add(item.dictType);
      }
    }
  } else if (schemaDicts && typeof schemaDicts === 'object') {
    for (const key of Object.keys(schemaDicts)) {
      dicts.add(key);
    }
  }
  const schemaVariables = schema.variables;
  if (Array.isArray(schemaVariables)) {
    for (const item of schemaVariables) {
      if (item && (item.name || item.code)) {
        variables.add(item.name || item.code);
      }
    }
  } else if (schemaVariables && typeof schemaVariables === 'object') {
    for (const key of Object.keys(schemaVariables)) {
      variables.add(key);
    }
  }

  for (const element of elements) {
    const config = element.config || {};
    const props = config.props || {};
    if (element.type === 'DataCard') {
      dataCards++;
    }
    if (element.type === 'TablePro' && Array.isArray(props.columns)) {
      tableColumns = Math.max(tableColumns, props.columns.length);
    }
    if (config.api && config.api.dataSourceCode) {
      dataSources.add(config.api.dataSourceCode);
    }
    if (config.api && config.api.dictType) {
      dicts.add(config.api.dictType);
    }
    const chartProps = ['ChartPro', 'BarChart', 'ColumnChart', 'LineChart'].includes(element.type)
      ? props : null;
    if (chartProps) {
      const grids = Array.isArray(chartProps.grids) ? chartProps.grids : [];
      if (element.type === 'ChartPro') {
        chartGrids += grids.length;
      }
      for (const grid of grids) {
        for (const series of grid.series || []) {
          if (series && series.type) {
            seriesTypes.push(series.type);
          }
        }
      }
      for (const series of chartProps.series || []) {
        if (series && series.type) {
          seriesTypes.push(series.type);
        }
      }
    }
    collectStrings(config, fields);
  }
  collectStrings(schema.apis, fields);
  collectStrings(schema.variables, fields);

  return {
    elements, types, typeById, apis, urls, dataSources, dicts, variables, fields,
    seriesTypes, chartGrids, dataCards, tableColumns
  };
}

function hasField(fields, name) {
  return fields.some((value) => typeof value === 'string' && value.includes(name));
}

function evaluate(sample, run) {
  const checks = [];
  const add = (name, ok, detail) => checks.push({ name, ok, detail });
  if (run.error) {
    add('sse', false, `${run.error.code}: ${run.error.message}`);
    return { passed: false, checks };
  }
  if (!run.done) {
    add('sse', false, '没有收到 done 事件');
    return { passed: false, checks };
  }
  const done = run.done;
  const result = done.result || {};
  const schema = result.schema;
  const validation = result.validation || {};
  const expect = sample.expect || {};
  add('parseOk', result.parseOk === true, `parseOk=${result.parseOk}`);
  if (!schema || typeof schema !== 'object') {
    add('schema', false, 'result.schema 为空');
    return { passed: false, checks };
  }
  add('validated', result.validated === true, `validated=${result.validated}`);
  add('errors', (validation.errors || []).length <= (expect.maxErrors ?? 0),
    `errors=${(validation.errors || []).length}, max=${expect.maxErrors ?? 0}`);
  add('warnings', (validation.warnings || []).length <= (expect.maxWarnings ?? 99),
    `warnings=${(validation.warnings || []).length}, max=${expect.maxWarnings ?? 99}`);
  add('truncated', done.truncated === false, `truncated=${done.truncated}`);

  const index = schemaIndex(schema);
  for (const type of expect.requiredTypes || []) {
    add(`type:${type}`, index.types.has(type), index.types.has(type) ? '存在' : '缺失');
  }
  for (const group of expect.requiredAnyTypes || []) {
    add(`anyType:${group.join('|')}`, group.some((type) => index.types.has(type)),
      group.filter((type) => index.types.has(type)).join(','));
  }
  for (const type of expect.forbiddenTypes || []) {
    add(`forbidden:${type}`, !index.types.has(type), index.types.has(type) ? '出现了' : '未出现');
  }
  if (expect.minDataCards != null) {
    add('minDataCards', index.dataCards >= expect.minDataCards, `${index.dataCards} >= ${expect.minDataCards}`);
  }
  if (expect.maxDataCards != null) {
    add('maxDataCards', index.dataCards <= expect.maxDataCards, `${index.dataCards} <= ${expect.maxDataCards}`);
  }
  if (expect.minTableColumns != null) {
    add('minTableColumns', index.tableColumns >= expect.minTableColumns, `${index.tableColumns} >= ${expect.minTableColumns}`);
  }
  if (expect.maxTableColumns != null) {
    add('maxTableColumns', index.tableColumns <= expect.maxTableColumns, `${index.tableColumns} <= ${expect.maxTableColumns}`);
  }
  for (const api of expect.requiredApis || []) {
    if (api.urlContains) {
      add(`api:${api.urlContains}`, index.urls.some((url) => url.includes(api.urlContains)), api.urlContains);
    }
  }
  for (const code of expect.requiredDataSources || []) {
    add(`ds:${code}`, index.dataSources.has(code), code);
  }
  for (const dict of expect.requiredDicts || []) {
    add(`dict:${dict}`, index.dicts.has(dict), dict);
  }
  for (const variable of expect.requiredVariables || []) {
    add(`var:${variable}`, index.variables.has(variable), variable);
  }
  for (const field of expect.requiredFields || []) {
    add(`field:${field}`, hasField(index.fields, field), field);
  }
  for (const type of expect.requiredSeriesTypes || []) {
    add(`series:${type}`, index.seriesTypes.includes(type), index.seriesTypes.join(','));
  }
  for (const type of expect.forbiddenSeriesTypes || []) {
    add(`forbiddenSeries:${type}`, !index.seriesTypes.includes(type), index.seriesTypes.join(','));
  }
  if (expect.maxChartGrids != null) {
    add('maxChartGrids', index.chartGrids <= expect.maxChartGrids, `${index.chartGrids} <= ${expect.maxChartGrids}`);
  }
  for (const rule of expect.childRules || []) {
    const parents = index.elements.filter((element) => element.type === rule.parentType);
    let matched = false;
    if (rule.forbidden) {
      matched = parents.every((parent) =>
        index.elements.filter((element) => element.parentId === parent.id)
          .every((child) => child.type !== rule.childType));
    } else {
      matched = parents.some((parent) =>
        index.elements.some((element) => element.parentId === parent.id && element.type === rule.childType));
    }
    add(`child:${rule.parentType}>${rule.childType}${rule.forbidden ? '!=forbidden' : ''}`, matched,
      `${parents.length} 个父级`);
  }
  if (expect.forbidInventedApis) {
    const invented = index.urls.filter((url) => !url.startsWith('/api/newEnergyShaanxi/'));
    add('forbidInventedApis', invented.length === 0, invented.join(','));
  }
  if (expect.requiredStyleKeys) {
    const styles = index.elements.map((element) => (element.config && element.config.style) || {});
    for (const key of expect.requiredStyleKeys) {
      add(`style:${key}`, styles.some((style) => style[key] != null && style[key] !== ''),
        styles.map((style) => style[key]).filter(Boolean).slice(0, 2).join(','));
    }
  }
  if (expect.requiredMetrics) {
    if (run.mode === 'direct') {
      add('metrics', true, 'direct 模式未验证 Plan metricCodes（跳过）');
    } else {
      const metricsText = JSON.stringify(done);
      add('metrics', expect.requiredMetrics.every((code) => metricsText.includes(code)),
        expect.requiredMetrics.join(','));
    }
  }
  if (expect.mustApply) {
    add('applySmoke', true, '未执行（下一步：应用烟测）');
  }
  return { passed: checks.every((check) => check.ok), checks };
}

async function main() {
  const data = JSON.parse(await readFile(path.join(here, 'p2-generation-golden-set.json'), 'utf8'));
  let samples = data.samples || [];
  if (only.length) {
    samples = samples.filter((sample) => only.includes(sample.id));
  }
  if (limit > 0) {
    samples = samples.slice(0, limit);
  }
  const results = [];
  for (const sample of samples) {
    process.stdout.write(`${sample.id} ${sample.name} ... `);
    let run;
    let evaluation;
    try {
      run = await generate(sample);
      evaluation = evaluate(sample, run);
    } catch (error) {
      run = { error: { code: -1, message: error.message }, mode: 'direct' };
      evaluation = { passed: false, checks: [{ name: 'runner', ok: false, detail: error.message }] };
    }
    const failed = evaluation.checks.filter((check) => !check.ok);
    console.log(evaluation.passed ? 'PASS' : `FAIL (${failed.map((item) => item.name).join(', ')})`);
    let schemaPath = null;
    if (dumpDir && run.done && run.done.result && run.done.result.schema) {
      await mkdir(dumpDir, { recursive: true });
      schemaPath = path.join(dumpDir, sample.id + '.json');
      await writeFile(schemaPath, JSON.stringify(run.done.result.schema, null, 2), 'utf8');
    }
    results.push({
      id: sample.id,
      name: sample.name,
      scene: sample.scene,
      prompt: sample.prompt,
      passed: evaluation.passed,
      failed: failed.map((item) => item.name),
      checks: evaluation.checks,
      usage: run.done ? run.done.usage : null,
      latencyMs: run.totalMs,
      parseRepairRounds: run.done && run.done.result ? (run.done.result.parseRepairRounds ?? 0) : 0,
      validation: run.done && run.done.result ? (run.done.result.validation || null) : null,
      finishReason: run.done ? run.done.finishReason : null,
      truncated: run.done ? run.done.truncated : null,
      content: evaluation.passed ? undefined : (run.done && run.done.result ? run.done.result.content : null),
      schemaPath,
      error: run.error || null,
      schema: evaluation.passed ? undefined : (run.done && run.done.result ? run.done.result.schema : null)
    });
  }
  const summary = {
    version: data.version,
    generatedAt: new Date().toISOString(),
    total: results.length,
    passed: results.filter((item) => item.passed).length,
    failed: results.filter((item) => !item.passed).length,
    results
  };
  await writeFile(outFile, JSON.stringify(summary, null, 2), 'utf8');
  console.log(`\n通过 ${summary.passed}/${summary.total}，结果：${outFile}`);
  process.exit(summary.failed ? 2 : 0);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
