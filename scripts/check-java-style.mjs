#!/usr/bin/env node
/**
 * 增量 Java 风格检查：只检查指定文件或 git 变更文件，避免全仓重排。
 *
 * 用法：
 *   node scripts/check-java-style.mjs --all
 *   node scripts/check-java-style.mjs path/to/A.java path/to/B.java
 *
 * 默认检查 `git diff --name-only HEAD` 中的 .java 文件。
 */
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const args = process.argv.slice(2);
let files;
if (args.includes("--all")) {
  files = [];
  const walk = dir => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (entry.name === "target" || entry.name === "node_modules" || entry.name === ".git") continue;
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else if (entry.name.endsWith(".java")) files.push(full);
    }
  };
  walk(".");
} else if (args.length > 0) {
  files = args.filter(f => f.endsWith(".java"));
} else {
  const out = execFileSync("git", ["diff", "--name-only", "HEAD", "--", "*.java"], {
    encoding: "utf8"
  });
  files = out.split(/\r?\n/).filter(Boolean);
}

const fatal = [];
const warnings = [];
const maxLine = 160;

for (const file of files) {
  const lines = fs.readFileSync(file, "utf8").split(/\r?\n/);
  if (lines.length > 900) {
    warnings.push(`${file}: ${lines.length} 行，建议拆分`);
  }
  lines.forEach((line, index) => {
    const lineNo = index + 1;
    if (line.includes("\t")) fatal.push(`${file}:${lineNo}: 使用 Tab`);
    if (/\s+$/.test(line)) fatal.push(`${file}:${lineNo}: 行尾空格`);
    if (line.length > maxLine) warnings.push(`${file}:${lineNo}: ${line.length} 字符`);
    if (/\)\s*\{\s+\S/.test(line)) {
      fatal.push(`${file}:${lineNo}: 方法声明与函数体挤在一行`);
    }
  });
}

for (const item of warnings) console.warn(`WARN ${item}`);
for (const item of fatal) console.error(`ERROR ${item}`);
console.log(`checked=${files.length} warnings=${warnings.length} errors=${fatal.length}`);
process.exit(fatal.length > 0 ? 1 : 0);
