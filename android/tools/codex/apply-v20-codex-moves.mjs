import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

// 把 Master Data v20 新解锁的招式补进图鉴，并打上「新」标记，供图鉴列表展示。
// 幂等：已存在的条目只补 changeTag / changeNote，不覆盖既有文案。
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const codexPath = path.join(root, "src/data/codex/champions-codex.zh-Hans.json");
const statsPath = path.join(root, "src/data/damage/champions-move-stats.v20.json");

const normalize = (value) => String(value).toLowerCase().replace(/[^a-z0-9]+/g, "");
const stats = JSON.parse(fs.readFileSync(statsPath, "utf8"));
const codex = JSON.parse(fs.readFileSync(codexPath, "utf8"));

// 官方数值里没写「威力由规则决定」的说明，这里直接写进图鉴文案。
const DESCRIPTIONS = {
  "Crush Grip": "对手的剩余HP越多，威力就会越大（威力为1~100）。",
  Conversion: "将自己的属性变为与自身已学会的某个招式相同的属性。",
  "Conversion 2": "将自己的属性变为对对手最后使用的招式有抗性的属性。",
  "Luster Purge": "放出洁净的光芒攻击，有时会降低对手的特防。",
  "Mist Ball": "用雾气球攻击，有时会降低对手的特攻。",
  "Magma Storm": "将对手困在岩浆中，在4~5回合内持续造成伤害。",
  "Thunder Cage": "用电流困住对手，在4~5回合内持续造成伤害。",
  "Dragon Energy": "自身剩余HP越多，威力就会越大（威力为1~150）。",
  "Order Up": "用寿司攻击，并根据己方米立龙的姿势提高对应的能力。",
  Doodle: "描绘对手，使双方的特性变为相同。",
};

const FLAG_ZH = new Set(["contact"]);
let added = 0;
let tagged = 0;

const CHANGE_TAG = "新";
const CHANGE_NOTE = "2026-12-02（v20）新增可用招式";

for (const stat of Object.values(stats.moves)) {
  if (!DESCRIPTIONS[stat.showdownId]) continue;
  const key = normalize(stat.showdownId);
  const existing = codex.moves[key];
  if (existing) {
    if (existing.changeTag !== CHANGE_TAG) {
      existing.changeTag = CHANGE_TAG;
      existing.changeNote = CHANGE_NOTE;
      tagged += 1;
    }
    continue;
  }
  codex.moves[key] = {
    showdownId: stat.showdownId,
    name: stat.showdownId,
    type: stat.type,
    category: stat.category,
    power: stat.variablePower ? 0 : stat.basePower || 0,
    accuracy: stat.alwaysHits ? 0 : stat.accuracy || 0,
    pp: stat.pp,
    flags: stat.flags.includes("contact") ? ["接触"] : [],
    target: stat.target === "self" ? "自己" : "对方1只",
    description: DESCRIPTIONS[stat.showdownId],
    changeTag: CHANGE_TAG,
    changeNote: CHANGE_NOTE,
  };
  added += 1;
}

// 新招式的中文名来自 zh-Hans 词库，保持与选择器一致。
const localization = JSON.parse(fs.readFileSync(path.join(root, "src/data/localization/zh-Hans.json"), "utf8"));
for (const row of Object.values(codex.moves)) {
  if (!row.changeTag) continue;
  const zh = localization.find((entry) => entry.entityType === "move" && entry.showdownId === row.showdownId);
  const name = zh?.localizedNames?.["zh-Hans"]?.[0];
  if (name) row.name = name;
}

codex.masterDataVersion = 20;
codex.changes = {
  masterDataVersion: 20,
  clientVersion: "1.3.0",
  capturedOn: "2026-12-02",
  newMoves: Object.values(codex.moves).filter((row) => row.changeTag === CHANGE_TAG).map((row) => row.showdownId),
};
fs.writeFileSync(codexPath, `${JSON.stringify(codex, null, 1)}\n`);
console.log(`codex v20: +${added} new moves, ${tagged} retagged (${codex.changes.newMoves.length} total marked new)`);
