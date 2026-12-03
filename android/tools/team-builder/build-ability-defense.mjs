/**
 * 特性对「防守属性倍率」的影响表（人工归纳，官方文案为准）。
 *
 * 只收录会改变属性招式伤害倍率的特性：免疫（0）、减半（0.5）、加重（1.25/2）。
 * 招式类别免疫（隔音、防弹、黄金之躯）、血量条件减伤（多重鳞片）、
 * 接触类减伤（毛茸茸/波导防护）不属于属性倍率，这里不写，评分引擎另作提示。
 *
 *   node tools/team-builder/build-ability-defense.mjs
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const codexFile = path.join(root, "src/data/codex/champions-codex.official.json");
const outFile = path.join(root, "src/data/damage/champions-ability-defense.json");

// showdownId（小写无空格）→ 对防守倍率的修正
const TABLE = {
  voltabsorb: { name: "蓄电", multipliers: { Electric: 0 } },
  waterabsorb: { name: "储水", multipliers: { Water: 0 } },
  flashfire: { name: "引火", multipliers: { Fire: 0 } },
  levitate: { name: "飘浮", multipliers: { Ground: 0 } },
  eelevate: { name: "鳗鳗高升", multipliers: { Ground: 0 } },
  lightningrod: { name: "避雷针", multipliers: { Electric: 0 } },
  motordrive: { name: "电气引擎", multipliers: { Electric: 0 } },
  stormdrain: { name: "引水", multipliers: { Water: 0 } },
  sapsipper: { name: "食草", multipliers: { Grass: 0 } },
  eartheater: { name: "食土", multipliers: { Ground: 0 } },
  dryskin: { name: "干燥皮肤", multipliers: { Water: 0, Fire: 1.25 } },
  thickfat: { name: "厚脂肪", multipliers: { Fire: 0.5, Ice: 0.5 } },
  heatproof: { name: "耐热", multipliers: { Fire: 0.5 } },
  waterbubble: { name: "水泡", multipliers: { Fire: 0.5 } },
  purifyingsalt: { name: "洁净之盐", multipliers: { Ghost: 0.5 } },
  fluffy: { name: "毛茸茸", multipliers: { Fire: 2 } },
};

const TYPES = new Set([
  "Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost",
  "Steel", "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon",
  "Dark", "Fairy",
]);

const codex = JSON.parse(fs.readFileSync(codexFile, "utf8"));
const known = new Map(
  Object.values(codex.abilities).map((a) => [
    a.showdownId.toLowerCase().replace(/[^a-z0-9]+/g, ""),
    a,
  ]),
);

const abilities = {};
const missing = [];
for (const [id, entry] of Object.entries(TABLE)) {
  const official = known.get(id);
  if (!official) {
    missing.push(id);
    continue;
  }
  for (const type of Object.keys(entry.multipliers)) {
    if (!TYPES.has(type)) throw new Error(`${id}: 未知属性 ${type}`);
  }
  abilities[id] = {
    name: official.name,
    nameEn: official.nameEn,
    number: official.number,
    multipliers: entry.multipliers,
  };
}

const out = {
  schemaVersion: 1,
  source: "官方特性文案归纳（champions-codex.official.json abilities.description），人工校对",
  note:
    "只含改变属性招式倍率的特性：0=免疫、0.5=减半、1.25/2=加重。" +
    "招式类别免疫与条件减伤不在此表。",
  abilities,
};
fs.writeFileSync(outFile, `${JSON.stringify(out, null, 2)}\n`);

console.log(`ability-defense: ${Object.keys(abilities).length} 条，写入 ${path.relative(root, outFile)}`);
if (missing.length) console.log("codex 里没有这些特性（已跳过）：", missing.join(", "));
const unresolved = [...known.keys()].filter(
  (id) => !abilities[id] && /属性/.test(known.get(id).description) &&
    /无效|减半|提高|受到/.test(known.get(id).description),
);
if (unresolved.length) console.log("文案提到属性但未归纳（人工复核用）：", unresolved.join(", "));
