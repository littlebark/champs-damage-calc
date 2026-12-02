import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

// Adds the species/ability names introduced by Master Data v20 to the shared
// zh-Hans entity catalog. Idempotent: existing showdownIds are left untouched.
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const catalogPath = path.join(root, "src/data/localization/zh-Hans.json");

const SPECIES = [
  ["Grumpig", "噗噗猪"],
  ["Flygon", "沙漠蜻蜓"],
  ["Zangoose", "猫鼬斩"],
  ["Seviper", "饭匙蛇"],
  ["Kecleon", "变隐龙"],
  ["Regirock", "雷吉洛克"],
  ["Regice", "雷吉艾斯"],
  ["Registeel", "雷吉斯奇鲁"],
  ["Latias", "拉帝亚斯"],
  ["Latias-Mega", "超级拉帝亚斯"],
  ["Latios", "拉帝欧斯"],
  ["Latios-Mega", "超级拉帝欧斯"],
  ["Porygon-Z", "多边兽Z"],
  ["Heatran", "席多蓝恩"],
  ["Heatran-Mega", "超级席多蓝恩"],
  ["Regigigas", "雷吉奇卡斯"],
  ["Cryogonal", "几何雪花"],
  ["Cobalion", "勾帕路翁"],
  ["Terrakion", "代拉基翁"],
  ["Virizion", "毕力吉翁"],
  ["Greninja-Bond", "甲贺忍蛙（羁绊变身）"],
  ["Regieleki", "雷吉艾勒奇"],
  ["Regidrago", "雷吉铎拉戈"],
  ["Grafaiai", "涂标客"],
  ["Flamigo", "缠红鹤"],
  ["Dondozo", "吃吼霸"],
  ["Tatsugiri", "米立龙（上弓姿势）"],
  ["Tatsugiri-Droopy", "米立龙（下垂姿势）"],
  ["Tatsugiri-Stretchy", "米立龙（平挺姿势）"],
  ["Tatsugiri-Curly-Mega", "超级米立龙（上弓姿势）"],
  ["Tatsugiri-Droopy-Mega", "超级米立龙（下垂姿势）"],
  ["Tatsugiri-Stretchy-Mega", "超级米立龙（平挺姿势）"],
];

// v20 客户端 tokusei id 320，官方日文名「とくじょう」，中文「特上」，
// 效果：上场时自身特攻提升 1 级（超级米立龙专属）。
const ABILITIES = [
  ["Specialty", "特上"],
  // v20 起被新增形态引用、但词库此前缺失的标准特性。
  ["Color Change", "变色"],
  ["Water Veil", "水幕"],
  ["Download", "下载"],
  ["Slow Start", "慢启动"],
  ["Storm Drain", "引水"],
  ["Toxic Boost", "中毒激升"],
  ["Water Compaction", "遇水凝固"],
  ["Transistor", "电晶体"],
  ["Dragon's Maw", "龙颚"],
  ["Commander", "指挥官"],
  ["Costar", "同心协力"],
];

// v20 新解锁的 10 个可用招式。
const MOVES = [
  ["Conversion", "纹理"],
  ["Conversion 2", "纹理２"],
  ["Luster Purge", "洁净光芒"],
  ["Mist Ball", "薄雾球"],
  ["Crush Grip", "捏碎"],
  ["Magma Storm", "岩浆风暴"],
  ["Thunder Cage", "雷电囚笼"],
  ["Dragon Energy", "巨龙威能"],
  ["Order Up", "上菜"],
  ["Doodle", "描绘"],
];

const normalize = (value) => String(value).toLowerCase().replace(/[^a-z0-9]+/g, "");
// v20 新增的 12 件官方道具（含 4 颗新 Mega 石）。
const ITEMS = [
  ["Mirror Herb", "模仿草"],
  ["Choice Band", "讲究头带"],
  ["Choice Specs", "讲究眼镜"],
  ["Adrenaline Orb", "胆怯球"],
  ["Weakness Policy", "弱点保险"],
  ["Assault Vest", "突击背心"],
  ["Toxic Orb", "剧毒宝珠"],
  ["Flame Orb", "火焰宝珠"],
  ["Latiasite", "拉帝亚斯进化石"],
  ["Latiosite", "拉帝欧斯进化石"],
  ["Heatranite", "席多蓝恩进化石"],
  ["Tatsugirinite", "米立龙进化石"],
];
const catalog = JSON.parse(fs.readFileSync(catalogPath, "utf8"));
const seen = new Set(catalog.map((entry) => `${entry.entityType}:${entry.showdownId}`));

let added = 0;
for (const [entityType, rows] of [["species", SPECIES], ["ability", ABILITIES], ["move", MOVES], ["item", ITEMS]]) {
  for (const [showdownId, zhName] of rows) {
    if (seen.has(`${entityType}:${showdownId}`)) continue;
    seen.add(`${entityType}:${showdownId}`);
    catalog.push({
      entityType,
      canonicalId: `${entityType}.${normalize(showdownId)}`,
      showdownId,
      englishName: showdownId,
      localizedNames: { "zh-Hans": [zhName], en: [showdownId] },
      aliases: [showdownId],
    });
    added += 1;
  }
}

fs.writeFileSync(catalogPath, `${JSON.stringify(catalog, null, 2)}\n`);
console.log(`zh-Hans catalog updated: +${added} entries (${catalog.length} total).`);
