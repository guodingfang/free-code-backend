// P4：给 rq_gen_exemplar 回填 source。
//
// 背景：
//   范例池原来的筛选逻辑只有一个 —— "校验零错误"。它不区分这条是从哪来的，
//   于是评测跑固定题库产生的样本和真实用户样本混在一起。
//   实测 172 条里 101 条是"生成类且 prompt 非空"，
//   但按 prompt 去重后只有 11 个不同需求 —— 就是现有题库那 11 条题被反复跑了多轮。
//
// 回填规则（只做能确定的判断，不猜）：
//   1. prompt 完全等于旧题库那 11 条题之一 → eval
//      （旧题库已物理删除，但备份在 docs/migrations/golden-set-legacy-20261124.json，
//       这里用 prompt 前缀特征识别：它们都是那 11 条原话）
//   2. 有 sourceRunId 且不带注入文本 → user
//   3. 其余 → unknown（编一个 user 会让统计虚高）
//
// ⚠️ 这是**一次性的历史回填**。新数据由 ExemplarReporter 带 source 上报，不需要再跑。

const k = db.getSiblingDB('free_knowledge');
const e = k.rq_gen_exemplar;

// 旧题库 11 条题的需求原文前缀（来自 golden-set-legacy-20261124.json）。
// 用前缀而不是全文：prompt 落库时会被截断到 PROMPT_MAX_CHARS。
const LEGACY_CASE_PREFIXES = [
  '做一个营收分析页',
  '做一个营收查询页',
  '做一个持仓明细页',
  '做一个营收指标卡页面',
  '做一个营收对比页',
  '做一个持仓量价趋势页',
  '做一个交易单元营收排行页',
  '做一个持仓总览页',
  '做一个只有标题的页面',
  '做一个营收页面',
  '做一个持仓分析页'
];

function isLegacyCasePrompt(prompt) {
  if (!prompt) return false;
  for (let i = 0; i < LEGACY_CASE_PREFIXES.length; i++) {
    if (prompt.indexOf(LEGACY_CASE_PREFIXES[i]) === 0) return true;
  }
  return false;
}

let toEval = 0;
let toUser = 0;
let toUnknown = 0;
let already = 0;

e.find({}).forEach(function (doc) {
  if (doc.source) { already++; return; }

  const prompt = doc.prompt || '';
  // 带注入文本（[额外要求] / [本平台已知缺陷]）的是老 bug 时期写进来的，
  // 既不是纯用户原话也不是纯评测题 —— 归 unknown，别把脏数据说成 user
  const hasInjection = prompt.indexOf('[额外要求]') >= 0
    || prompt.indexOf('[本平台已知缺陷') >= 0;

  let source;
  if (isLegacyCasePrompt(prompt)) {
    source = 'eval';
    toEval++;
  } else if (!hasInjection && doc.sourceRunId) {
    source = 'user';
    toUser++;
  } else {
    source = 'unknown';
    toUnknown++;
  }
  e.updateOne({ _id: doc._id }, { $set: { source: source } });
});

print('=== 回填结果 ===');
print('  already had source = ' + already);
print('  -> eval    = ' + toEval);
print('  -> user    = ' + toUser);
print('  -> unknown = ' + toUnknown);

print('=== 回填后来源分布 ===');
e.aggregate([
  { $group: { _id: '$source', n: { $sum: 1 } } },
  { $sort: { n: -1 } }
]).forEach(function (x) { print('  ' + x._id + ' = ' + x.n); });

print('=== 去重后的需求数（重复率的直观指标）===');
const total = e.countDocuments({});
const distinct = e.distinct('prompt').length;
print('  总数 = ' + total + '，去重 prompt = ' + distinct
      + '，重复率 = ' + (total === 0 ? 0 : Math.round((1 - distinct / total) * 100)) + '%');

print('=== 只看 user 的那部分 ===');
const userDistinct = e.distinct('prompt', { source: 'user' }).length;
print('  user 条数 = ' + e.countDocuments({ source: 'user' })
      + '，去重 prompt = ' + userDistinct);
