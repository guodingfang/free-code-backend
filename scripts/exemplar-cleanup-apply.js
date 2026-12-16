// 范例池存量清理（默认只读；设 EXEMPLAR_CLEANUP_APPLY=1 才写库）。
//
// 做什么（与 free-knowledge GenExemplarServiceImpl 的入库口径一致）：
//   1. 清洗 prompt：切掉 [额外要求] / [本平台已知缺陷 / [同类页面的参考结构] 之后的内容；
//   2. 回填 promptSignature：清洗后去空白、取前 60 字；
//   3. 同一需求最多保留 2 条 enabled=true；优先留 user（其次 eval、最后 unknown），
//      同来源里质量高、命中多、创建早的优先；超出的**下架**（enabled=false），不删除。
//
// 可重复执行：第二次跑不会再有变更。
//
// 运行：
//   docker cp scripts/exemplar-cleanup-apply.js free-mongodb:/tmp/exapply.js
//   # 演练（只读）
//   docker exec free-mongodb mongosh --quiet --file /tmp/exapply.js
//   # 执行
//   docker exec -e EXEMPLAR_CLEANUP_APPLY=1 free-mongodb mongosh --quiet --file /tmp/exapply.js
//
// 执行前先备份（示例）：
//   docker exec free-mongodb mongodump --db free_knowledge --collection rq_gen_exemplar --archive=/tmp/rq_gen_exemplar.archive
//   docker cp free-mongodb:/tmp/rq_gen_exemplar.archive ../_mongo-backup/rq_gen_exemplar-<timestamp>.archive

const APPLY = process.env.EXEMPLAR_CLEANUP_APPLY === '1';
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

function signatureOf(cleaned) {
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

const docs = e.find({}).toArray();

// 1) 每个文档的清洗后 prompt 与签名
const bySignature = new Map();
let dirtyPrompts = 0;
let unresolved = 0;
docs.forEach(function (d) {
  const rawPrompt = d.prompt == null ? '' : String(d.prompt);
  if (MARKERS.some(function (m) { return rawPrompt.indexOf(m) >= 0; })) dirtyPrompts++;
  const cleaned = cleanPrompt(rawPrompt);
  if (!cleaned) {
    unresolved++;
    d.__cleaned = null;
    d.__signature = null;
    return;
  }
  d.__cleaned = cleaned;
  d.__signature = signatureOf(cleaned);
  if (d.enabled === true) {
    if (!bySignature.has(d.__signature)) bySignature.set(d.__signature, []);
    bySignature.get(d.__signature).push(d);
  }
});

// 2) 每个需求保留前 2 条可用，超出下架
const toDisable = [];
bySignature.forEach(function (group) {
  group.sort(betterFirst);
  group.slice(MAX_PER_PROMPT).forEach(function (d) { toDisable.push(d); });
});

const keepEnabled = docs.filter(function (d) { return d.enabled === true; }).length - toDisable.length;
const promptUpdates = docs.filter(function (d) {
  if (d.__cleaned == null) return false;
  return d.prompt !== d.__cleaned;
}).length;
const signatureUpdates = docs.filter(function (d) {
  if (d.__signature == null) return false;
  return d.promptSignature !== d.__signature;
}).length;

print('=== 清理计划 ===');
print('total=' + docs.length
  + ' dirtyPrompt=' + dirtyPrompts
  + ' promptToClean=' + promptUpdates
  + ' signatureToSet=' + signatureUpdates
  + ' enabledBefore=' + docs.filter(function (d) { return d.enabled === true; }).length
  + ' disable=' + toDisable.length
  + ' enabledAfter=' + keepEnabled
  + ' unresolved=' + unresolved);
print('mode=' + (APPLY ? 'APPLY' : 'DRY-RUN (set EXEMPLAR_CLEANUP_APPLY=1 to apply)'));

if (!APPLY) {
  print('dry-run only: nothing written.');
} else {
  let cleaned = 0;
  let signatures = 0;
  let disabled = 0;
  docs.forEach(function (d) {
    if (d.__cleaned == null) return;
    const set = {};
    if (d.prompt !== d.__cleaned) {
      set.prompt = d.__cleaned;
    }
    if (d.promptSignature !== d.__signature) {
      set.promptSignature = d.__signature;
    }
    if (Object.keys(set).length > 0) {
      e.updateOne({ _id: d._id }, { $set: set });
      if (set.prompt !== undefined) cleaned++;
      if (set.promptSignature !== undefined) signatures++;
    }
  });
  toDisable.forEach(function (d) {
    e.updateOne({ _id: d._id }, { $set: { enabled: false } });
    disabled++;
  });
  print('=== 已写入 ===');
  print('promptUpdated=' + cleaned + ' signatureSet=' + signatures + ' disabled=' + disabled);
}

// 3) 清理后快照（只读）
const after = e.find({}).toArray();
const enabledAfter = after.filter(function (d) { return d.enabled === true; });
const sigSet = new Set();
const sourceCounts = {};
const perSig = new Map();
let afterDirty = 0;
let afterMissingSig = 0;
let afterHits = 0;
enabledAfter.forEach(function (d) {
  const p = d.prompt == null ? '' : String(d.prompt);
  if (MARKERS.some(function (m) { return p.indexOf(m) >= 0; })) afterDirty++;
  if (!d.promptSignature) afterMissingSig++;
  afterHits += (d.hitCount || 0);
  const s = d.source || 'unknown';
  sourceCounts[s] = (sourceCounts[s] || 0) + 1;
  const sig = d.promptSignature || signatureOf(cleanPrompt(p));
  if (sig) {
    sigSet.add(sig);
    perSig.set(sig, (perSig.get(sig) || 0) + 1);
  }
});
let maxPerSig = 0;
perSig.forEach(function (n) { if (n > maxPerSig) maxPerSig = n; });

print('=== 清理后快照 ===');
print('total=' + after.length
  + ' enabled=' + enabledAfter.length
  + ' disabled=' + (after.length - enabledAfter.length)
  + ' enabledDirtyPrompt=' + afterDirty
  + ' enabledMissingSignature=' + afterMissingSig
  + ' distinctSignature(enabled)=' + sigSet.size
  + ' maxPerSignature(enabled)=' + maxPerSig
  + ' hitTotal(enabled)=' + afterHits);
print('source(enabled)=' + JSON.stringify(sourceCounts));
print('allMissingSignature=' + after.filter(function (d) { return !d.promptSignature; }).length);
