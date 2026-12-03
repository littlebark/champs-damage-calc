/**
 * 生成属性克制表：data/raw/typechart.ts（smogon）→ src/data/damage/champions-typechart.json
 *
 * smogon 的 damageTaken 编码：0 中性、1 弱点、2 抵抗、3 免疫。
 * 这里转成直接可乘的倍率，并且额外把「攻击向」也展开，
 * 让 Kotlin 侧只查一张表就能拿到双向数据。
 *
 *   node tools/team-builder/build-typechart.mjs
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const repo = path.resolve(root, "..");
const sourceFile = path.join(repo, "data/raw/typechart.ts");
const outFile = path.join(root, "src/data/damage/champions-typechart.json");

const TYPES = [
  "Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost",
  "Steel", "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon",
  "Dark", "Fairy",
];

const MULTIPLIER = { 0: 1, 1: 2, 2: 0.5, 3: 0 };

const text = fs.readFileSync(sourceFile, "utf8");
// 每个属性的块：<type>: { damageTaken: { ... }, ... }
const blockRe = /^\t([a-z]+):\s*\{([\s\S]*?)^\t\},?$/gm;
const defense = {};
let matched = 0;
for (const match of text.matchAll(blockRe)) {
  const key = match[1];
  const body = match[2];
  const table = body.match(/damageTaken:\s*\{([\s\S]*?)\}/);
  if (!table) continue;
  const row = {};
  for (const pair of table[1].matchAll(/([A-Za-z]+):\s*(-?\d+)/g)) {
    const [, type, raw] = pair;
    if (!TYPES.includes(type)) continue; // prankster 之类的伪键
    row[type] = MULTIPLIER[Number(raw)] ?? 1;
  }
  if (Object.keys(row).length !== TYPES.length) {
    throw new Error(`${key}: 只解析到 ${Object.keys(row).length} 个属性`);
  }
  const name = TYPES.find((t) => t.toLowerCase() === key);
  if (!name) continue; // stellar（星晶）在 Champions 里不存在，跳过
  defense[name] = row;
  matched += 1;
}

if (matched !== TYPES.length) {
  throw new Error(`属性表数量不对：${matched} != ${TYPES.length}`);
}

// 攻击向：attacker[t][d] = defense[d][t]
const offense = {};
for (const attacker of TYPES) {
  offense[attacker] = {};
  for (const defender of TYPES) {
    offense[attacker][defender] = defense[defender][attacker];
  }
}

const out = {
  source: "smogon/pokemon-showdown data/typechart.ts（damageTaken 0/1/2/3 → 1/2/0.5/0）",
  schemaVersion: 1,
  types: TYPES,
  defense,
  offense,
};
fs.writeFileSync(outFile, `${JSON.stringify(out, null, 1)}\n`);

const weakOf = TYPES.map(
  (t) => `${t}: ${TYPES.filter((a) => defense[t][a] > 1).map((a) => `${a}×${defense[t][a]}`).join(",")}`,
);
console.log(`typechart: ${TYPES.length} 属性，写入 ${path.relative(root, outFile)}`);
console.log(weakOf.join("\n"));
