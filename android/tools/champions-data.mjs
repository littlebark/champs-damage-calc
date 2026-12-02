import {createRequire} from 'node:module';
const require = createRequire(import.meta.url);
export const snapshot = require('../src/data/damage/champions-showdown-snapshot.json');
const packages = require('../package.json').devDependencies;
if (packages['@pkmn/dex'] !== snapshot.basePackages || packages['@pkmn/mods'] !== snapshot.basePackages) {
  throw new Error('Regenerate the Champions snapshot against the updated @pkmn package baseline.');
}
const {Dex} = require('@pkmn/dex');
const baseline = require('@pkmn/mods/champions');
const mod = {...baseline};
// v20 起客户端主数据版本参与所有派生文件命名；生成流程可用
// CHAMPIONS_MASTER_VERSION 临时指向上一版，避免读到尚未产出的文件。
export const MASTER_DATA_VERSION = Number(process.env.CHAMPIONS_MASTER_VERSION ?? snapshot.masterDataVersion ?? 20);
const loadDamage = name => require(`../src/data/damage/${name}.v${MASTER_DATA_VERSION}.json`);
// 官方新增、Showdown 尚未收录的特性：319「波导防护」（超级路卡利欧Z）、
// 320「特上」（超级米立龙）。只登记身份与效果说明，具体机制仍由计算器按需实现。
export const CLIENT_CUSTOM_ABILITIES = [
  {number: 319, showdownId: 'Aura Guard', nameZh: '波导防护', descriptionZh: '超级路卡利欧Z 专属特性。'},
  {number: 320, showdownId: 'Specialty', nameZh: '特上', descriptionZh: '上场时自身特攻提升 1 级。'},
];
for (const [sourceKey, rows] of Object.entries(snapshot.mod)) {
  // @pkmn/dex calls Showdown's Pokedex table Species.
  const key = sourceKey === 'Pokedex' ? 'Species' : sourceKey;
  mod[key] = {...baseline[key], ...structuredClone(rows)};
}
mod.Abilities = {...baseline.Abilities};
for (const ability of CLIENT_CUSTOM_ABILITIES) {
  const id = ability.showdownId.toLowerCase().replace(/[^a-z0-9]/g, '');
  mod.Abilities[id] = {
    inherit: true, num: ability.number, name: ability.showdownId,
    rating: 3, isNonstandard: null, flags: {},
  };
}
// The client table includes held items still marked Past by the pinned upstream
// snapshot. Keep this verified source separate from the Showdown snapshot.
export const officialItems = loadDamage('champions-items');
for (const {showdownId} of officialItems.entries) {
  const id = showdownId.toLowerCase().replace(/[^a-z0-9]/g, '');
  mod.Items[id] = {...mod.Items[id], inherit: true, isNonstandard: null};
}
// Availability and exact form learnsets come from the verified client, not the
// older upstream Past/Custom flags. Keep the pinned Showdown snapshot untouched.
export const officialMoves = loadDamage('champions-moves');
// 官方数值表（power/accuracy/pp/type/category/priority/target/flags），由
// tools/official-move-import.mjs 从客户端 md 表 waza 直接转换。以官方为准，
// 覆盖 Showdown 原版与实际游戏不一致的部分。
export const officialMoveStats = loadDamage('champions-move-stats');
const SHOWDOWN_FLAGS = new Set([
  'contact', 'charge', 'recharge', 'protect', 'mirror', 'snatch', 'gravity', 'defrost',
  'distance', 'heal', 'authentic', 'powder', 'bite', 'punch', 'sound', 'bullet', 'pulse',
  'dance', 'slicing', 'wind', 'metronome', 'allyanim', 'nosketch', 'bypasssub',
]);
const moveIdByNumber = new Map();
for (const {number, showdownId} of officialMoves.entries) {
  const move = Dex.moves.get(showdownId);
  if (!move.exists || move.num !== number) throw new Error(`Invalid client move mapping: ${number} ${showdownId}`);
  moveIdByNumber.set(number, move.id);
  const patch = {inherit: true, isNonstandard: null};
  const stats = officialMoveStats.moves[number];
  if (stats) {
    // variablePower：官方用 power=1 表示「威力由规则决定」（一击必杀/固定伤害/
    // 体重依赖/反击类），这类保留 Showdown 的原始处理，不强行写入 1 点威力。
    if (!stats.variablePower) patch.basePower = stats.basePower;
    patch.accuracy = stats.alwaysHits ? true : stats.accuracy;
    patch.pp = stats.pp;
    patch.type = stats.type;
    patch.category = stats.category;
    patch.priority = stats.priority;
    patch.target = stats.target;
    const flags = {...move.flags};
    for (const flag of stats.flags) {
      if (SHOWDOWN_FLAGS.has(flag)) flags[flag] = 1;
    }
    patch.flags = flags;
  }
  mod.Moves[move.id] = {...mod.Moves[move.id], ...patch};
}
const clientLearnsets = new Map();
const normalize = value => value.toLowerCase().replace(/[^a-z0-9]/g, '');
for (const form of officialMoves.forms) {
  const id = normalize(form.showdownId);
  const moves = form.moveNumbers.map(number => {
    const move = moveIdByNumber.get(number);
    if (!move) throw new Error(`Unavailable move ${number} in client form ${form.clientFormId}`);
    return move;
  });
  if (clientLearnsets.has(id) && JSON.stringify(clientLearnsets.get(id)) !== JSON.stringify(moves)) {
    throw new Error(`Conflicting client learnsets for shared form ${form.showdownId}`);
  }
  clientLearnsets.set(id, moves);
  mod.Learnsets[id] = {learnset: Object.fromEntries(moves.map(move => [move, [`champions-master-data-v${MASTER_DATA_VERSION}`]]))};
}
// Both is a calculator-only virtual form, never a client numeric identity.
for (const id of ['aegislash', 'aegislashboth']) {
  clientLearnsets.set(id, clientLearnsets.get('aegislashshield'));
  mod.Learnsets[id] = structuredClone(mod.Learnsets.aegislashshield);
}
export function clientMoveIds(speciesName) {
  const moves = clientLearnsets.get(normalize(speciesName));
  if (!moves?.length) throw new Error(`Missing client learnset for ${speciesName}; refresh the verified client catalog.`);
  return moves;
}
export const officialRoster = loadDamage('champions-roster');
const clientSpecies = new Map();
for (const row of officialRoster.forms) {
  const id = normalize(row.showdownId);
  const {clientFormId, pokemonNumber, formNumber, ...data} = row;
  if (clientSpecies.has(id) && JSON.stringify(clientSpecies.get(id)) !== JSON.stringify(data)) {
    throw new Error(`Conflicting client parameters for shared form ${row.showdownId}`);
  }
  clientSpecies.set(id, data);
}
const clientAbilityNames = new Map(officialRoster.abilities.map(row => [row.number, row.showdownId]));
export function clientSpeciesData(speciesName) {
  const id = normalize(speciesName);
  const row = clientSpecies.get(['aegislash', 'aegislashboth'].includes(id) ? 'aegislashshield' : id);
  if (!row) throw new Error(`Missing verified client species parameters: ${speciesName}`);
  const abilities = row.abilityNumbers.map(number => {
    const name = clientAbilityNames.get(number);
    if (!name) throw new Error(`Missing client ability ${number} for ${speciesName}`);
    return name;
  });
  return {...row, abilities: [...new Set(abilities)], defaultAbility: abilities[0]};
}
export const championsDex = Dex.mod('champions', mod);
