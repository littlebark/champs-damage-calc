import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

// 用官方 Master Data + 客户端 messagestudio 文本表生成图鉴数据（招式/特性/道具）。
// 文本表由 tools/codex/README 中的流程从 UnityDataAssetPack.apk 导出后精简到 src/data/codex/official-text。
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const mdDir = process.env.CHAMPIONS_MD_OUT ?? "C:/code-hub/unpack-champions/phone/v20/md_out";
const codexDir = path.join(root, "src/data/codex");

const readJson = (file) => JSON.parse(fs.readFileSync(file, "utf8"));
const dataDir = path.join(root, "src/data/damage");

const waza = readJson(path.join(mdDir, "waza.json"));
const tokusei = readJson(path.join(mdDir, "tokusei.json"));
const items = readJson(path.join(mdDir, "item.json"));
const typeRows = readJson(path.join(mdDir, "type.json"));
const clsRows = readJson(path.join(mdDir, "waza_classification.json"));
const targetRows = readJson(path.join(mdDir, "waza_target.json"));

const moveEntries = readJson(path.join(dataDir, "champions-moves.v20.json")).entries;
const itemEntries = readJson(path.join(dataDir, "champions-items.v20.json")).entries;
const roster = readJson(path.join(dataDir, "champions-roster.v20.json"));

const text = {
  "zh-Hans": readJson(path.join(codexDir, "official-text/sch.json")),
  en: readJson(path.join(codexDir, "official-text/usa.json")),
};

// 招式类型：type.json 的 id 指向 TYPENAME_xxx，这里的 xxx 与 Showdown 类型名的对应关系。
const TYPE_BY_LABEL = {
  TYPENAME_000: "Normal",
  TYPENAME_001: "Fighting",
  TYPENAME_002: "Flying",
  TYPENAME_003: "Poison",
  TYPENAME_004: "Ground",
  TYPENAME_005: "Rock",
  TYPENAME_006: "Bug",
  TYPENAME_007: "Ghost",
  TYPENAME_008: "Steel",
  TYPENAME_010: "Fire",
  TYPENAME_011: "Water",
  TYPENAME_012: "Grass",
  TYPENAME_013: "Electric",
  TYPENAME_014: "Psychic",
  TYPENAME_015: "Ice",
  TYPENAME_016: "Dragon",
  TYPENAME_017: "Dark",
  TYPENAME_018: "Fairy",
};

const CATEGORY_BY_ID = { 0: "Physical", 1: "Special", 2: "Status" };
const CATEGORY_LABEL = { 0: "narrowdown_s_14", 1: "narrowdown_s_15", 2: "narrowdown_s_16" };

const labelOf = (rows, id) => rows.find((row) => row.id === String(id))?.ms_lbl ?? "";

const pickText = (table, label) => ({
  "zh-Hans": text["zh-Hans"][table]?.[label] ?? "",
  en: text.en[table]?.[label] ?? "",
});

const clean = (value) => String(value ?? "").replace(/\r/g, "").trim();

// 基线：取 data/damage 里「版本号小于当前」的 champions-moves.v*.json 中最大的那个，
// 差集就是本版本相对上一版本新解锁的招式。
// 现在会选到 v18（v20 的上一版）；升到 v21 时自动选 v20，v18 即可删除。
const MASTER_VERSION = Number(
  JSON.parse(fs.readFileSync(path.join(dataDir, "champions-roster.v20.json"), "utf8")).masterDataVersion ?? 20,
);
const baselineVersion = fs
  .readdirSync(dataDir)
  .map((name) => /^champions-moves\.v(\d+)\.json$/.exec(name))
  .filter(Boolean)
  .map((match) => Number(match[1]))
  .filter((version) => version < MASTER_VERSION)
  .sort((a, b) => b - a)[0];
const baselinePath = baselineVersion
  ? path.join(dataDir, `champions-moves.v${baselineVersion}.json`)
  : null;
const baselineNumbers = baselinePath && fs.existsSync(baselinePath)
  ? new Set(readJson(baselinePath).entries.map((entry) => String(entry.number)))
  : null;
console.log(
  baselinePath
    ? `new-move baseline: v${baselineVersion}`
    : "new-move baseline: none（不打「新」标签）",
);

// 自建「效果分类」：官方只给了拳类/球弹类这类招式属性，效果层面（束缚、折返、撒钉…）没有分类，
// 由 effect-classes.json 人工维护。rule 为字段规则时（如 priority>0）由这里自动补全，无需维护名单。
const effectTablePath = path.join(codexDir, "effect-classes.json");
const effectClasses = fs.existsSync(effectTablePath) ? readJson(effectTablePath).classes : [];
const effectByShowdownId = new Map();
const unknownEffectIds = [];
for (const cls of effectClasses) {
  let ids = cls.moves;
  if (cls.rule === "priority>0") {
    ids = moveEntries.map((entry) => entry.showdownId);
    // 先制类在 record 生成时按 priority 判断，这里只登记分类名。
    for (const entry of moveEntries) {
      const list = effectByShowdownId.get(entry.showdownId) ?? [];
      list.push(cls);
      effectByShowdownId.set(entry.showdownId, list);
    }
    continue;
  }
  for (const id of ids) {
    const known = moveEntries.some((entry) => entry.showdownId === id);
    if (!known) {
      unknownEffectIds.push(`${cls.name} → ${id}`);
      continue;
    }
    const list = effectByShowdownId.get(id) ?? [];
    list.push(cls);
    effectByShowdownId.set(id, list);
  }
}

const moves = {};
for (const entry of moveEntries) {
  const row = waza.find((item) => item.id === String(entry.number));
  if (!row) continue;
  const name = pickText("wazaname", row.ms_lbl);
  const info = row.ms_lbl_info && !/null/i.test(row.ms_lbl_info)
    ? pickText("wazainfo_syn", row.ms_lbl_info)
    : { "zh-Hans": "", en: "" };
  const typeLabel = labelOf(typeRows, row.type);
  const category = CATEGORY_BY_ID[row.category] ?? "Status";
  const tags = [row.classification_a, row.classification_b]
    .filter((id) => id && id !== "0")
    .map((id) => pickText("wazaclassification", labelOf(clsRows, id)))
    .filter((tag) => tag["zh-Hans"] || tag.en);
  const target = pickText("wazatarget", labelOf(targetRows, row.target));
  const accuracy = Number(row.accuracy) > 100 ? 0 : Number(row.accuracy);
  const key = name.en.toLowerCase().replace(/[^a-z0-9]+/g, "") || `move${row.id}`;

  const record = {
    number: Number(row.id),
    showdownId: entry.showdownId,
    name: clean(name["zh-Hans"]),
    nameEn: clean(name.en),
    type: TYPE_BY_LABEL[typeLabel] ?? "Normal",
    typeLabel: clean(text["zh-Hans"].typename?.[typeLabel]),
    typeLabelEn: clean(text.en.typename?.[typeLabel]),
    category,
    categoryLabel: clean(text["zh-Hans"].narrowdown?.[CATEGORY_LABEL[row.category]]),
    categoryLabelEn: clean(text.en.narrowdown?.[CATEGORY_LABEL[row.category]]),
    power: Number(row.power) || 0,
    accuracy,
    pp: Number(row.pp) || 0,
    priority: Number(row.priority) || 0,
    contact: row.direct === "1",
    tags: tags.map((tag) => clean(tag["zh-Hans"])).filter(Boolean),
    tagsEn: tags.map((tag) => clean(tag.en)).filter(Boolean),
    effectTags: (effectByShowdownId.get(entry.showdownId) ?? [])
      .filter((cls) => !cls.rule || (cls.rule === "priority>0" && Number(row.priority) > 0))
      .map((cls) => cls.name),
    target: clean(target["zh-Hans"]),
    targetEn: clean(target.en),
    description: clean(info["zh-Hans"]),
    descriptionEn: clean(info.en),
    available: row.available === "1",
  };
  if (baselineNumbers && !baselineNumbers.has(String(entry.number))) record.changeTag = "新";
  moves[key] = record;
}

const abilityByNumber = new Map(roster.abilities.map((ability) => [String(ability.number), ability]));
const abilities = {};
for (const row of tokusei) {
  const mapped = abilityByNumber.get(String(row.id));
  if (!mapped) continue;
  const name = pickText("tokusei", row.ms_lbl);
  const info = row.ms_lbl_info && !/null/i.test(row.ms_lbl_info)
    ? pickText("tokuseiinfo_syn", row.ms_lbl_info)
    : { "zh-Hans": "", en: "" };
  const key = mapped.showdownId.toLowerCase().replace(/[^a-z0-9]+/g, "");
  abilities[key] = {
    number: Number(row.id),
    showdownId: mapped.showdownId,
    name: clean(name["zh-Hans"]),
    nameEn: clean(name.en),
    description: clean(info["zh-Hans"]),
    descriptionEn: clean(info.en),
  };
}

const itemsByNumber = new Map(itemEntries.map((item) => [String(item.number), item]));
// 旧图鉴里带了持有物的取得方式标签与图标，官方数据没有这部分，按 showdownId 合并保留。
const legacyPath = path.join(codexDir, "champions-codex.zh-Hans.json");
const legacyItems = fs.existsSync(legacyPath) ? readJson(legacyPath).items ?? {} : {};
// 旧图鉴只收 164 个道具，余下的图标由 tools/item-icons/import_official_item_icons.py
// 从客户端资源包里按官方编号导出（i_item<number>.png），这里按文件是否存在兜底。
const iconDir = path.join(codexDir, "item-icons");
const officialIcon = (number) => {
  const file = `i_item${number}.png`;
  return fs.existsSync(path.join(iconDir, file)) ? file : "";
};
const codexItems = {};
for (const row of items) {
  const mapped = itemsByNumber.get(String(row.id));
  if (!mapped) continue;
  const name = pickText("itemname", row.ms_lbl);
  const info = row.ms_lbl_info && !/null/i.test(row.ms_lbl_info)
    ? pickText("iteminfo_syn", row.ms_lbl_info)
    : { "zh-Hans": "", en: "" };
  const key = mapped.showdownId.toLowerCase().replace(/[^a-z0-9]+/g, "");
  const legacy = legacyItems[key];
  codexItems[key] = {
    number: Number(row.id),
    showdownId: mapped.showdownId,
    name: clean(name["zh-Hans"]),
    nameEn: clean(name.en),
    description: clean(info["zh-Hans"]),
    descriptionEn: clean(info.en),
    tags: legacy?.tags ?? [],
    icon: legacy?.icon || officialIcon(row.id),
  };
}

const out = {
  schemaVersion: 2,
  masterDataVersion: 20,
  clientVersion: "1.3.0",
  capturedOn: "2026-12-02",
  source: {
    masterData: "客户端 Master Data v20（MdListMeta ver=20 / tim=1796180846）",
    text: "UnityDataAssetPack.apk → assets/messagestudio/convertfiles/{sch,usa}",
    note: "数值与文案均来自官方客户端；标签含拳类/声音类/切斩类等官方分类。",
  },
  moves,
  abilities,
  items: codexItems,
};
fs.writeFileSync(path.join(codexDir, "champions-codex.official.json"), `${JSON.stringify(out, null, 1)}\n`);

const withDesc = (list) => Object.values(list).filter((row) => row.description).length;
console.log(
  `official codex: moves ${Object.keys(moves).length} (desc ${withDesc(moves)}), ` +
    `abilities ${Object.keys(abilities).length} (desc ${withDesc(abilities)}), ` +
    `items ${Object.keys(codexItems).length} (desc ${withDesc(codexItems)})`,
);
const tagCount = Object.values(moves).filter((move) => move.tags.length).length;
console.log(`moves with tags: ${tagCount}; new: ${Object.values(moves).filter((m) => m.changeTag === "新").length}`);
const effectCount = Object.values(moves).filter((move) => move.effectTags.length).length;
console.log(`moves with effect tags: ${effectCount} / ${Object.keys(moves).length}（效果分类 ${effectClasses.length} 类）`);
if (unknownEffectIds.length) {
  console.warn(`effect-classes.json 里有 ${unknownEffectIds.length} 个 showdownId 在官方数据中不存在，需要检查：`);
  for (const item of unknownEffectIds) console.warn(`  ${item}`);
}
// 新增招式若还没归类，这里点出来，提醒补表。
const unclassifiedNew = Object.values(moves)
  .filter((move) => move.changeTag === "新" && move.effectTags.length === 0)
  .map((move) => move.name);
if (unclassifiedNew.length) {
  console.log(`本次新增但未归入效果分类的招式（记得补 effect-classes.json）：${unclassifiedNew.join("、")}`);
}
