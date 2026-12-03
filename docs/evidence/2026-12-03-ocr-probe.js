// free-ocr 真实探针：打一次 /ocr，把结果写成 UTF-8 JSON 供文档引用。
//
// 为什么用 node 而不是 PowerShell：
//   PS 5.1 的 Invoke-RestMethod 在响应头缺 charset 时按 Latin-1 解码，
//   FastAPI 返回 application/json（无 charset，按 RFC 恒 UTF-8）→ 中文变乱码。
//   这是客户端解码问题，不是服务问题；用 node 读原始字节才看得到真相。
//
// 用法（服务需已在 8086 上跑起来）：
//   node docs\evidence\2026-12-03-ocr-probe.js
//
// 依赖：样例图在 Python 仓 services/ocr/scripts/_sample.png（由 make_sample.py 生成）。

const fs = require('fs');
const path = require('path');

const IMAGE = process.argv[2] ||
  'D:/work/fx-project/free/free-code-python/services/ocr/scripts/_sample.png';
const ENDPOINT = process.argv[3] || 'http://127.0.0.1:8086/ocr';
const OUT = process.argv[4] ||
  'D:/work/fx-project/service/free-code/ocr_sample.json';

async function main() {
  // 1) 先看健康态：/ocr 会因引擎未就绪返 503，先分清是"没起来"还是"识别失败"
  for (const ep of ['/health', '/version']) {
    const base = ENDPOINT.replace(/\/ocr$/, '');
    try {
      const r = await fetch(base + ep);
      const body = await r.text();
      console.log(`${ep} -> HTTP ${r.status} ${body.trim()}`);
    } catch (e) {
      console.log(`${ep} -> 连不上：${e.message}`);
      process.exit(2);
    }
  }

  // 2) 真实识别
  const b64 = fs.readFileSync(IMAGE).toString('base64');
  const body = JSON.stringify({ image: b64, format: 'png', lang: 'ch', return_bbox: true });

  const t0 = Date.now();
  const res = await fetch(ENDPOINT, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body,
  });
  const wall = Date.now() - t0;
  const text = await res.text();
  if (!res.ok) {
    console.log(`/ocr -> HTTP ${res.status} ${text.slice(0, 300)}`);
    process.exit(1);
  }

  const json = JSON.parse(text);
  const out = {
    httpStatus: res.status,
    contentType: res.headers.get('content-type'),
    wallMs: wall,
    durationMs: json.durationMs,
    engine: json.engine,
    engineVersion: json.engineVersion,
    model: json.model,
    confidence: json.confidence,
    lineCount: json.lines.length,
    firstBox: json.lines[0] && json.lines[0].box,
    hasBlocks: Array.isArray(json.blocks),
    text: json.text,
  };

  fs.writeFileSync(OUT, JSON.stringify(out, null, 2), 'utf8');

  console.log('--- 识别结果 ---');
  console.log(`durationMs=${out.durationMs} wallMs=${out.wallMs} lines=${out.lineCount} conf=${out.confidence}`);
  console.log(`firstBox=${JSON.stringify(out.firstBox)} blocks=${JSON.stringify(json.blocks)}`);
  console.log(`text=${out.text.split('\n')[0]} …`);
  console.log(`已写入 ${OUT}`);
}

main().catch((e) => {
  console.error('探针失败：', e);
  process.exit(3);
});
