// P0.5：清空评测模块的旧数据。
//
// 背景（2026-12-02 重构）：
//   评测体系从「手写 11 条题 + 21 个 expect 键 + capabilities 规则表」
//   改成「从真实协作样本派生题目 + 等价组」。
//   旧数据在新的判定口径下（cap:* 检查项、maxWarnings 等）已经不存在对应代码，
//   留着必然被误读成"这是新体系跑出来的结果"。
//
// 删除清单与理由：
//   ai_eval_baselines     代码里没有任何写入方，是旧 Python 脚本遗留（2.9MB）
//   ai_eval_capability_rules  被 ComponentGroups 等价组取代
//   ai_eval_runs          旧口径的 run（39 条），与新题不可比
//   ai_eval_run_tasks     同上（36 条）
//   ai_eval_case_sets 的 11 条题    按用户要求物理删除（不归档）
//
// 保留：ai_eval_policy（判据，跟着新断言体系微调即可）

const e = db.getSiblingDB('free_eval');

print('=== 删除前 ===');
e.getCollectionNames().sort().forEach(function (name) {
  print('  ' + name.padEnd(30) + e.getCollection(name).countDocuments({}));
});

const toDrop = [
  'ai_eval_baselines',
  'ai_eval_capability_rules',
  'ai_eval_runs',
  'ai_eval_run_tasks'
];

toDrop.forEach(function (name) {
  if (e.getCollectionNames().indexOf(name) >= 0) {
    e.runCommand({ drop: name });
    print('dropped: ' + name);
  } else {
    print('not present: ' + name);
  }
});

// 题库：只清题目，保留版本容器（后面 P1 会重建结构）
if (e.getCollectionNames().indexOf('ai_eval_case_sets') >= 0) {
  var before = e.ai_eval_case_sets.countDocuments({});
  e.ai_eval_case_sets.find({}).forEach(function (set) {
    var samples = [];
    try { samples = JSON.parse(set.samplesJson || '[]'); } catch (err) { samples = []; }
    print('  case set ' + set.version + ' 原有 ' + samples.length + ' 条题，清空');
  });
  // 直接清掉集合：P1 会用新结构重建（字段从 samplesJson 改为独立的 ai_eval_cases）
  e.runCommand({ drop: 'ai_eval_case_sets' });
  print('dropped: ai_eval_case_sets (原 ' + before + ' 个版本)');
}

print('=== 删除后 ===');
var left = e.getCollectionNames().sort();
if (left.length === 0) {
  print('  (空)');
} else {
  left.forEach(function (name) {
    print('  ' + name.padEnd(30) + e.getCollection(name).countDocuments({}));
  });
}
