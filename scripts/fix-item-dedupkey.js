// 修一个我自己在迁移脚本里引入的 dedupKey 前缀错误。
//
// 背景：
//   migrate-quality-items.js 用 'item:lesson:' + 原dedupKey 作为键，得到
//     item:lesson:metric:UNKNOWN_PROP|ChartPro|...   ← 多了一层 lesson:
//   而 ItemMinerServiceImpl 挖出来用的是
//     item:metric:UNKNOWN_PROP|ChartPro|...
//   两者不相等 → 第一次跑挖掘就又插了一条正文完全一样的重复项。
//
// 修法：把 item:lesson:<rest> 归一化成 item:<rest>；
// 若归一化后撞上已存在的同键项，按"保留数据更多的那条"合并（注入次数 / 已激活）。

const ai = db.getSiblingDB('free_ai');

/** 数据量大的优先保留：injectionCount 高、已激活、有 history 都算"更有价值" */
function weight(item) {
  let w = (item.injectionCount || 0) * 100;
  if (item.activatedAt) w += 10;
  if (item.verdict && item.verdict !== 'pending') w += 5;
  if (Array.isArray(item.history) && item.history.length) w += item.history.length;
  return w;
}

let renamed = 0;
let merged = 0;

ai.ai_quality_items.find({ dedupKey: /^item:lesson:/ }).toArray().forEach(function (item) {
  const normalized = 'item:' + item.dedupKey.substring('item:lesson:'.length);
  const existing = ai.ai_quality_items.findOne({ dedupKey: normalized });

  if (!existing) {
    ai.ai_quality_items.updateOne({ _id: item._id }, { $set: { dedupKey: normalized } });
    print('renamed: ' + item.dedupKey + ' -> ' + normalized);
    renamed++;
    return;
  }

  // 撞键：保留 weight 高的那条，把另一条的证据/统计并过去，再删掉
  //
  // ⚠️ **必须先删后改键**：dedupKey 上有唯一索引，先把 keeper 的键改成
  // normalized 会立刻撞上 loser 那条已占用的键（E11000）。
  // 第一次跑这个脚本就是这么失败的。
  const keeper = weight(existing) >= weight(item) ? existing : item;
  const loser = keeper._id.equals(existing._id) ? item : existing;

  ai.ai_quality_items.deleteOne({ _id: loser._id });

  const patch = {
    // 保留两边更大的累计值：注入次数是单调递增的事实，不能因为合并变小
    injectionCount: Math.max(existing.injectionCount || 0, item.injectionCount || 0),
    dedupKey: normalized,
  };
  if (!keeper.activatedAt && (existing.activatedAt || item.activatedAt)) {
    patch.activatedAt = existing.activatedAt || item.activatedAt;
  }
  ai.ai_quality_items.updateOne({ _id: keeper._id }, { $set: patch });
  print('merged: kept ' + keeper._id + ' (weight ' + weight(keeper)
        + '), removed ' + loser._id + ' (weight ' + weight(loser) + ')');
  merged++;
});

// ---- 校验：不应再有 item:lesson: 前缀，也不应有同 dedupKey 的两条
const leftover = ai.ai_quality_items.countDocuments({ dedupKey: /^item:lesson:/ });
print('--- 结果 ---');
print('renamed=' + renamed + ' merged=' + merged);
print('残留 item:lesson: 前缀 = ' + leftover);
print('总数 = ' + ai.ai_quality_items.countDocuments({}));

const seen = {};
let dup = 0;
ai.ai_quality_items.find({}, { dedupKey: 1 }).toArray().forEach(function (i) {
  if (seen[i.dedupKey]) { dup++; print('  !! 重复键: ' + i.dedupKey); }
  seen[i.dedupKey] = true;
});
print('重复 dedupKey = ' + dup);
