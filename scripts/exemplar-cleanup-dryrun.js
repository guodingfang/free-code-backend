// 范例池清理 dry-run（只读，不修改任何数据）。
//
// 目的：先看清「清洗注入段 + 同需求限量」会动多少条，再决定是否执行。
//
// 口径与 free-knowledge GenExemplarServiceImpl 的入库逻辑一致：
//   cleanPrompt : 切掉 [额外要求] / [本平台已知缺陷 / [同类页面的参考结构] 之后的内容
//   signature   : clean 后去掉空白，取前 60 字
//   每需求最多 2 条可用（enabled=true），优先留 user 样本；同来源里优先留
//   质量高、命中多、创建早的；超出的**下架**（enabled=false），不删除。
//
// 运行：docker cp scripts/exemplar-cleanup-dryrun.js free-mongodb:/tmp/x.js
//       docker exec free-mongodb mongosh --quiet --file /tmp/x.js

const k = db.getSiblingDB('free_knowledge');
const e = k.rq_gen_exemplar;

const MARKERS = ['[额外要求]', '[本平台已知缺陷', '[同类页面的参考结构]'];
const MAX_PER_PROMPT = 2;

function cleanPrompt(prompt) {
  if (!prompt || !String(prompt).trim()) return null;
  let result = String(prompt);
  for (const marker of MARKERS) {
    const at = result.indexOf(marker);
    if (at >= 0) result = result.substring(0, at);
  }
  result = result.trim();
  return result.length ? result : null;
}

function signature(prompt) {
  const cleaned = cleanPrompt(prompt);
  if (!cleaned) return null;
  const flat = cleaned.replace(/\s+/g, '');
  return flat.slice(0, 60);
}

function sourceRank(source) {
  if (source === 'user') return 0;
  return source === 'eval' ? 1 : 2;
}

// 越靠前越值得保留
function betterFirst(a, b) {
  const r = sourceRank(a.source) - sourceRank(b.source);
  if (r !== 0) return r;
  const qa = a.quality == null ? 0 : a.quality;
  const qb = b.quality == null ? 0 : b.quality;
  if (qa !== qb) return qb - qa;
  const ha = a.hitCount || 0;
  const hb = b.hitCount || 0;
  if (ha !== hb) return hb - ha;
  const ca = a.createdAt ? new Date(a.createdAt).getTime() : 0;
  const cb = b.createdAt ? new Date(b.createdAt).getTime() : 0;
  if (ca !== cb) return ca - cb;
  return String(a._id).localeCompare(String(b._id));
}

const all = e.find({}).toArray();
const enabled = all.filter(function (d) { return d.enabled === true; });
const dirtyAll = all.filter(function (d) {
  const p = String(d.prompt || '');
  return MARKERS.some(function (m) { return p.indexOf(m) >= 0; });
});
const dirtyEnabled = enabled.filter(function (d) {
  const p = String(d.prompt || '');
  return MARKERS.some(function (m) { return p.indexOf(m) >= 0; });
});

const exactClean = new Set();
const sigSet = new Set();
const groups = new Map();
enabled.forEach(function (d) {
  const cleaned = cleanPrompt(d.prompt);
  if (cleaned) exactClean.add(cleaned);
  const sig = signature(d.prompt);
  if (!sig) return;
  sigSet.add(sig);
  if (!groups.has(sig)) groups.set(sig, []);
  groups.get(sig).push(d);
});

const toDisable = [];
const keptEnabled = [];
const groupRows = [];
groups.forEach(function (docs, sig) {
  docs.sort(betterFirst);
  const keep = docs.slice(0, MAX_PER_PROMPT);
  const drop = docs.slice(MAX_PER_PROMPT);
  keep.forEach(function (d) { keptEnabled.push(d); });
  drop.forEach(function (d) { toDisable.push(d); });
  if (docs.length > MAX_PER_PROMPT) {
    groupRows.push({
      sig: sig,
      size: docs.length,
      sources: docs.map(function (d) { return (d.source || 'unknown') + ':' + (d.quality == null ? 0 : d.quality) + ':' + (d.hitCount || 0); }),
      keep: keep.length,
      drop: drop.length
    });
  }
});

function countBySource(list) {
  const out = {};
  list.forEach(function (d) {
    const s = d.source || 'unknown';
    out[s] = (out[s] || 0) + 1;
  });
  return out;
}

function sumHits(list) {
  return list.reduce(function (sum, d) { return sum + (d.hitCount || 0); }, 0);
}

print('=== 范例池现状 ===');
print('documents(all)          = ' + all.length);
print('enabled                 = ' + enabled.length);
print('dirtyPrompt(all)        = ' + dirtyAll.length + ' / ' + all.length);
print('dirtyPrompt(enabled)    = ' + dirtyEnabled.length + ' / ' + enabled.length);
print('distinctPrompt(cleaned,enabled) = ' + exactClean.size);
print('distinctSignature(enabled)      = ' + sigSet.size);
print('source(enabled)         = ' + JSON.stringify(countBySource(enabled)));
print('missing promptSignature(all)    = ' + all.filter(function (d) { return !d.promptSignature; }).length);
print('hitTotal(enabled)       = ' + sumHits(enabled));

print('=== 清洗+限量后（预测） ===');
print('enabled after           = ' + keptEnabled.length + '（下架 ' + toDisable.length + ' 条）');
print('source(after)           = ' + JSON.stringify(countBySource(keptEnabled)));
print('source(disabled now)    = ' + JSON.stringify(countBySource(toDisable)));
print('source(disabled now, before) = ' + JSON.stringify(countBySource(enabled.filter(function (d) { return d.enabled !== true; }))));
print('hitTotal(after)         = ' + sumHits(keptEnabled) + '（下架条命中 ' + sumHits(toDisable) + ' 次，仍留在数据里）');
print('dirtyPrompt(after)      = ' + keptEnabled.filter(function (d) {
  const p = String(d.prompt || '');
  return MARKERS.some(function (m) { return p.indexOf(m) >= 0; });
}).length);

print('=== 需要清洗 prompt 的条数（enabled）===');
print('dirtyEnabled 示例:');
dirtyEnabled.slice(0, 3).forEach(function (d) {
  print('  [' + (d.source || 'unknown') + '] ' + JSON.stringify(String(d.prompt || '').slice(0, 100)));
});

print('=== 超出每需求 2 条的分组（前 15）===');
groupRows.sort(function (a, b) { return b.size - a.size; }).slice(0, 15).forEach(function (g) {
  print('  size=' + g.size + ' keep=' + g.keep + ' drop=' + g.drop + ' ' + JSON.stringify(g.sig.slice(0, 44)) + '  ' + JSON.stringify(g.sources));
});
print('groupCount(over cap)    = ' + groupRows.length);
