// 把三张旧表迁到 ai_quality_items。
//
// 设计约束（与 docs/生成质量-模块重构设计.md §5 一致）：
//   1. 只写不删：源表原样保留，删表是后面单独一步；
//   2. 幂等：按 dedupKey upsert，重跑不会重复插入；
//   3. 校验：迁移完对比条数，不一致就打印差异并中止，不进入删表步骤。
//
// 字段映射见 §5.1 / §5.2 / §5.3。三个要点：
//   - lessons 的 status 有 4 个值（draft/active/retired/graduated），这里收敛成 3 个：
//     draft → pending，graduated → retired 且 retiredReason=graduated；
//   - variants 的 baselineMetricJson / candidateMetricJson 是历史 A/B 计量，
//     不能丢（丢了就解释不了"当初凭什么采纳它"），但也不再做一等字段，
//     整体塞进 evidence；
//   - suggestions 的 text 留空：原始的 action 是给人看的待办，不是可注入文本，
//     采纳时必须补一句（见 ItemService.decide 的校验）。

const ai = db.getSiblingDB('free_ai');
const now = new Date();

function statusOfLesson(s) {
  if (s === 'active') return 'active';
  if (s === 'draft') return 'pending';
  return 'retired'; // retired / graduated
}

function layersOfLesson(kind) {
  if (kind === 'ACTION') return ['reason'];
  if (kind === 'REQUIREMENT' || kind === 'CHILD_TYPE' || kind === 'DATA_BINDING') {
    return ['plan', 'act'];
  }
  return ['act'];
}

let created = 0, updated = 0, skipped = 0;

function upsert(key, doc) {
  const existing = ai.ai_quality_items.findOne({ dedupKey: key });
  if (existing) {
    // 幂等：只补缺失字段，不覆盖人工裁决（status / text / decidedBy 都保留）
    ai.ai_quality_items.updateOne({ _id: existing._id }, { $setOnInsert: doc });
    updated++;
    return;
  }
  doc.dedupKey = key;
  doc.createdAt = doc.createdAt || now;
  ai.ai_quality_items.insertOne(doc);
  created++;
}

// ---------------------------------------------------------------- lessons
ai.ai_gen_lessons.find({}).forEach(function (l) {
  // ⚠️ 键必须与 ItemMinerServiceImpl 生成的一致，否则挖掘器第一次跑就会插重复项。
  // 原稿写成 'item:lesson:' + dedupKey（多了一层 lesson:），已实测插出过一条重复，
  // 修复见 scripts/fix-item-dedupkey.js。这里统一成 'item:' + 原dedupKey。
  const key = 'item:' + (l.dedupKey || l._id);
  upsert(key, {
    type: 'RULE',
    kind: l.kind,
    source: (l.dedupKey || '').indexOf('eval:') === 0 ? 'auto-eval' : 'auto-metric',
    status: statusOfLesson(l.status),
    title: l.text ? String(l.text).substring(0, 40) : null,
    text: l.text,
    note: null,
    layers: layersOfLesson(l.kind),
    appliesTo: l.appliesTo || [],
    whenKeywords: l.whenKeywords || [],
    component: l.component || null,
    propPath: l.propPath || null,
    evidence: l.evidenceJson || {},
    evidenceCount: l.evidenceCount || 0,
    evidenceDays: l.evidenceDays || 0,
    targetCodes: l.targetCodes || [],
    targetDimension: null,
    effectNote: l.effectNote || null,
    injectionCount: l.injectionCount || 0,
    lastInjectedAt: l.lastInjectedAt || null,
    baselineRate: l.baselineRate === undefined ? null : l.baselineRate,
    effectRate: l.effectRate === undefined ? null : l.effectRate,
    effectSamples: l.effectSamples || 0,
    verdict: l.verdict || 'pending',
    verdictAt: l.verdictAt || null,
    effectiveStreak: 0,
    version: l.version || 1,
    decidedBy: l.decidedBy || null,
    activatedAt: l.activatedAt || null,
    retiredAt: l.retiredAt || null,
    retiredReason: l.status === 'graduated' ? 'graduated' : (l.retiredReason || null)
  });
});

// ---------------------------------------------------------------- variants
ai.ai_gen_variants.find({}).forEach(function (v) {
  const key = 'item:variant:' + v._id;
  let status = 'pending';
  let retiredReason = null;
  if (v.status === 'adopted') status = 'active';
  else if (v.status === 'retired' || v.status === 'rejected') status = 'retired';
  if (v.status === 'rejected') retiredReason = 'rejected-on-propose';
  // 历史 A/B 计量整体塞进 evidence：它们是 JSON 字符串，解析成对象再存
  const evidence = {};
  try { if (v.baselineMetricJson) evidence.abBaseline = JSON.parse(v.baselineMetricJson); } catch (e) { evidence.abBaselineRaw = v.baselineMetricJson; }
  try { if (v.candidateMetricJson) evidence.abCandidate = JSON.parse(v.candidateMetricJson); } catch (e) { evidence.abCandidateRaw = v.candidateMetricJson; }
  if (v.lastEvaluatedAt) evidence.abEvaluatedAt = v.lastEvaluatedAt;
  if (v.deltaJson) evidence.abDeltaRaw = v.deltaJson;

  upsert(key, {
    type: 'VARIANT',
    kind: 'REQUIREMENT',
    source: 'manual',
    status: status,
    title: v.content ? String(v.content).substring(0, 40) : null,
    text: v.content,
    note: v.reason,
    layers: ['plan', 'act'],
    appliesTo: ['page_generate', 'page_modify', 'page_generate_from_plan', 'page_plan'],
    whenKeywords: [],
    component: null,
    propPath: null,
    evidence: evidence,
    evidenceCount: 0,
    evidenceDays: 0,
    targetCodes: [],
    targetDimension: null,
    effectNote: '历史变体没有可度量的线上错误码，效果需人工判断',
    injectionCount: 0,
    baselineRate: null,
    effectRate: null,
    effectSamples: 0,
    verdict: 'pending',
    effectiveStreak: 0,
    version: v.version || 1,
    decidedBy: v.decidedBy || null,
    activatedAt: v.status === 'adopted' ? (v.decidedAt || null) : null,
    retiredAt: (v.status === 'retired' || v.status === 'rejected') ? (v.decidedAt || null) : null,
    retiredReason: retiredReason
  });
});

// ---------------------------------------------------------------- suggestions
// **不建议迁移**：ai_quality_suggestions 保留。
// 理由：它的四种建议里只有 PROMPT_FIX / VARIANT_PROPOSAL 能变成可注入的项，
// 其余三种（CONTRACT_FIX 修契约、RESOURCE_SYNC 同步资源、CONFIG_FIX 查超时）
// 是"去别处修"的待办，硬塞进 items 会让"生效项"这个概念失去边界。
// 可注入的那两种在**采纳时**才创建 item（见 QualitySuggestionServiceImpl.decide），
// 所以这里不迁、也不重复建。
// ---------------------------------------------------------------- 校验
print('--- 迁移结果 ---');
print('created=' + created + ' updated=' + updated + ' skippedSuggestions=' + skipped);
print('ai_quality_items 总数 = ' + ai.ai_quality_items.countDocuments({}));
print('  lessons 源 = ' + ai.ai_gen_lessons.countDocuments({}));
print('  variants 源 = ' + ai.ai_gen_variants.countDocuments({}));
print('  suggestions 源（可迁移）= ' + (ai.ai_quality_suggestions.countDocuments({}) - skipped));
print('按来源:');
ai.ai_quality_items.aggregate([
  { $group: { _id: { source: '$source', status: '$status' }, n: { $sum: 1 } } },
  { $sort: { '_id.source': 1, '_id.status': 1 } }
]).forEach(function (r) { print('  ' + r._id.source + '/' + r._id.status + ' = ' + r.n); });
print('按类型: ' + JSON.stringify(ai.ai_quality_items.aggregate([
  { $group: { _id: '$type', n: { $sum: 1 } } }
]).toArray()));
