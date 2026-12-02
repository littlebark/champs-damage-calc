/**
 * 官方 md 主数据 → Showdown 风格数据结构
 *
 * 用法:
 *   node tools/official-move-import.mjs <破解明文目录> <现有 champions-moves.vNN.json> [--diff]
 *
 * 读: <明文目录>/waza.json
 * 出: android/src/data/damage/champions-move-stats.v<ver>.json
 *
 * --diff 需要 @pkmn/dex，会额外打印与 Showdown 原版的逐条差异。
 *
 * 版本无关：v19/v20 数据只要 waza.json 字段结构不变，直接重跑即可。
 */
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");

const [input, movesFile] = process.argv.slice(2);
const wantDiff = process.argv.includes("--diff");
if (!input || !movesFile) throw new Error("Usage: node tools/official-move-import.mjs <decoded-dir> <champions-moves.json> [--diff]");

const waza = JSON.parse(fs.readFileSync(path.join(input, "waza.json"), "utf8"));
const catalog = JSON.parse(fs.readFileSync(path.resolve(root, movesFile), "utf8"));
const ver = catalog.masterDataVersion;

// 官方编码 → 语义。type 数字顺序已用 6 只宝可梦交叉验证。
const TYPES = ["Normal","Fighting","Flying","Poison","Ground","Rock","Bug","Ghost","Steel","Fire",
               "Water","Grass","Electric","Psychic","Ice","Dragon","Dark","Fairy"];
const CATS = ["Physical", "Special", "Status"];
const TARGETS = {
  0: "normal", 1: "adjacentAllyOrSelf", 2: "adjacentAlly",
  4: "allAdjacent", 5: "allAdjacentFoes", 6: "allyTeam",
  7: "self", 8: "all", 9: "randomNormal", 10: "all",
  11: "foeSide", 12: "allySide", 13: "self", 14: "adjacentAlly",
};
// classification_a / classification_b → Showdown flags
const FLAG_A = {
  1: "punch", 2: "sound", 3: "dance", 4: "slicing", 5: "wind", 6: "powder",
  7: "bullet", 8: "pulse", 9: "bite", 10: "explosive", 11: "mental", 12: "heal",
};
const FLAG_B = { 3: "dance", 5: "wind", 8: "pulse", 12: "heal" };

const byNumber = new Map(catalog.entries.map(e => [e.number, e.showdownId]));

// 官方从 v20 起把这些「威力随对手剩余 HP 变化」的招式从 power=1 占位改成
// 上限值（捏碎 120、硬压 100），但游戏内描述仍是变量威力，计算器继续走
// variablePower 分支，只把官方上限记在 rawPower 里备查。
const RULE_DEFINED_POWER = new Set(["Crush Grip", "Wring Out", "Hard Press"]);

const moves = {};
const problems = [];
for (const row of waza) {
  if (row.available !== "1") continue;
  const number = Number(row.id);
  const showdownId = byNumber.get(number);
  if (!showdownId) { problems.push(`未在目录中的可用招式 ${number}`); continue; }

  const flags = ["protect"];
  if (row.direct === "1") flags.push("contact");
  const fa = FLAG_A[Number(row.classification_a)];
  const fb = FLAG_B[Number(row.classification_b)];
  if (fa) flags.push(fa);
  if (fb && fb !== fa) flags.push(fb);

  const acc = Number(row.accuracy);
  // 官方把「威力由规则决定」的招式（一击必杀、固定伤害、体重/速度依赖、反击类）
  // 统一写成 power=1 占位，不能当成 1 威力使用。
  const pow = Number(row.power);
  const variablePower = pow === 1 || RULE_DEFINED_POWER.has(showdownId);
  moves[number] = {
    showdownId,
    type: TYPES[Number(row.type)],
    category: CATS[Number(row.category)],
    basePower: variablePower ? null : pow,
    variablePower,
    rawPower: pow,
    accuracy: acc >= 101 ? null : acc,   // 101 = 必中
    alwaysHits: acc >= 101,
    pp: Number(row.pp),
    priority: Number(row.priority),
    target: TARGETS[Number(row.target)] || "unknown",
    flags,
  };
  if (!TARGETS[Number(row.target)]) problems.push(`${showdownId} target=${row.target} 未映射`);
}

const sha256 = f => crypto.createHash("sha256")
  .update(fs.readFileSync(path.join(input, f))).digest("hex");

const out = {
  schemaVersion: 1,
  masterDataVersion: ver,
  clientVersion: catalog.clientVersion,
  source: "Client MdHandler md table `waza` (decrypted, AES-256-CBC)",
  sourceSha256: { "waza.json": sha256("waza.json") },
  encoding: {
    type: "official numeric index (0=Normal … 17=Fairy, verified against 6 species)",
    category: "0=Physical 1=Special 2=Status",
    target: "official numeric index; accuracy 101 means always hits; power 1 means rule-defined power",
    flags: "classification_a/b + direct bit mapped to Showdown flag names",
  },
  moves,
};

const outPath = path.join(root, "src/data/damage", `champions-move-stats.v${ver}.json`);
fs.writeFileSync(outPath, `${JSON.stringify(out, null, 1)}\n`);
const counts = {};
for (const m of Object.values(moves)) counts[m.category] = (counts[m.category] || 0) + 1;
console.log(`v${ver}: 写入 ${Object.keys(moves).length} 条可用招式 → ${path.relative(root, outPath)}`);
console.log("分类分布:", counts);
if (problems.length) console.log(`警告 ${problems.length} 条:\n  ` + problems.slice(0, 10).join("\n  "));

if (wantDiff) {
  const { Dex } = require("@pkmn/dex");
  const ovFile = path.join(root, "src/data/damage/champions-showdown-snapshot.json");
  const ov = JSON.parse(fs.readFileSync(ovFile, "utf8")).mod.Moves || {};
  const diff = [];
  for (const [num, m] of Object.entries(moves)) {
    const d = Dex.moves.get(m.showdownId);
    if (!d.exists) continue;
    const o = ov[m.showdownId.toLowerCase()] || {};
    const cur = {
      basePower: o.basePower ?? d.basePower,
      accuracy: (o.accuracy ?? (d.accuracy === true ? null : d.accuracy)),
      pp: o.pp ?? d.pp,
      type: d.type,
      category: o.category ?? d.category,
      priority: d.priority,
    };
    const diffs = [];
    if (cur.basePower !== m.basePower) diffs.push(`威力 ${cur.basePower}→${m.basePower}`);
    if (cur.accuracy !== m.accuracy) diffs.push(`命中 ${cur.accuracy ?? "必中"}→${m.accuracy ?? "必中"}`);
    if (cur.pp !== m.pp) diffs.push(`PP ${cur.pp}→${m.pp}`);
    if (cur.type !== m.type) diffs.push(`属性 ${cur.type}→${m.type}`);
    if (cur.category !== m.category) diffs.push(`分类 ${cur.category}→${m.category}`);
    if (cur.priority !== m.priority) diffs.push(`优先 ${cur.priority}→${m.priority}`);
    if (diffs.length) diff.push(`  ${m.showdownId.padEnd(20)} ${diffs.join("; ")}`);
  }
  console.log(`\n与当前仓库数值差异 ${diff.length} 条:`);
  console.log(diff.slice(0, 60).join("\n"));
  if (diff.length > 60) console.log(`  … 其余 ${diff.length - 60} 条`);
}
