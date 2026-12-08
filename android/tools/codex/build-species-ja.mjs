#!/usr/bin/env node
/**
 * 生成 src/data/codex/species-ja.json：物种 showdownId → 日文名。
 *
 * 数据源 PokeAPI 的 CSV（pokemon_species / pokemon_species_names），只取官方日文名。
 * 冠军赛数据里的形态（-Mega、-Mega-X、-Hisui、-Alola…）在 PokeAPI 里不是独立物种，
 * 按官方命名习惯加前缀：メガ / アローラ / ガラル / ヒスイ / パルデア。
 * 少数形态名在日文里是前缀式或另起的，写在 OVERRIDES 里人工校对。
 *
 * 用法：node tools/codex/build-species-ja.mjs [--offline]
 *   --offline 只用 .cache 里已下载的 CSV，不联网。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const androidRoot = path.resolve(here, '..', '..');
const cacheDir = path.join(here, '.cache');
const presetsPath = path.join(androidRoot, 'src/data/damage/champions-presets.json');
const rosterPath = path.join(androidRoot, 'src/data/damage/champions-roster.v20.json');
const outPath = path.join(androidRoot, 'src/data/codex/species-ja.json');

const CSV_BASE = 'https://ghfast.top/https://raw.githubusercontent.com/PokeAPI/pokeapi/master/data/v2/csv';
const FILES = ['pokemon_species.csv', 'pokemon_species_names.csv'];

/** 形态前缀（日文官方写法）。 */
const FORM_PREFIX = {
  alola: 'アローラ',
  galar: 'ガラル',
  hisui: 'ヒスイ',
  paldea: 'パルデア',
};

/** 日文里是前缀式、或冠军赛自造形态，直接给全名。 */
const OVERRIDES = {
  'Rotom-Heat': 'ヒートロトム',
  'Rotom-Wash': 'ウォッシュロトム',
  'Floette-Eternal': 'フラエッテ',
  'Lycanroc-Dusk': 'ルガルガン',
  'Aegislash-Blade': 'ギルガルド',
  'Aegislash-Shield': 'ギルガルド',
  'Aegislash-Both': 'ギルガルド',
  'Tauros-Paldea-Aqua': 'パルデアケンタロス',
  'Basculegion-F': 'イダイトウ',
  'Indeedee-F': 'イエッサン',
};

const offline = process.argv.includes('--offline');

async function readCsv(name) {
  const cached = path.join(cacheDir, name);
  if (!fs.existsSync(cached)) {
    if (offline) throw new Error(`缺少缓存 ${cached}，请先联网跑一次`);
    fs.mkdirSync(cacheDir, { recursive: true });
    const res = await fetch(`${CSV_BASE}/${name}`);
    if (!res.ok) throw new Error(`下载 ${name} 失败：${res.status}`);
    fs.writeFileSync(cached, Buffer.from(await res.arrayBuffer()));
  }
  return fs.readFileSync(cached, 'utf8');
}

/** 简单 CSV 解析：PokeAPI 的字段不含逗号，但没有引号转义，直接切即可。 */
function parseCsv(text) {
  const lines = text.replace(/\r/g, '').split('\n').filter(Boolean);
  const header = lines[0].split(',');
  return lines.slice(1).map((line) => {
    const cells = line.split(',');
    return Object.fromEntries(header.map((key, index) => [key, cells[index]]));
  });
}

const speciesRows = parseCsv(await readCsv('pokemon_species.csv'));
const nameRows = parseCsv(await readCsv('pokemon_species_names.csv'));

const jaById = new Map();
for (const row of nameRows) {
  // 11 = ja（汉字/片假名官方写法），1 = ja-hrkt（假名）。先记 1，再用 11 覆盖。
  const id = Number(row.pokemon_species_id);
  if (row.local_language_id === '1') jaById.set(id, row.name);
  if (row.local_language_id === '11') jaById.set(id, row.name);
}

const jaByEnglish = new Map();
for (const row of speciesRows) {
  const ja = jaById.get(Number(row.id));
  if (ja) jaByEnglish.set(row.identifier, ja);
}

const presets = JSON.parse(fs.readFileSync(presetsPath, 'utf8'));
const roster = JSON.parse(fs.readFileSync(rosterPath, 'utf8'));
// 名表要覆盖「图鉴里能点开的每一只」，所以以 roster 的 428 个形态为主，
// 再把预设里出现过、roster 没收录的一并算上（历史遗留的别名）。
const ids = [
  ...new Set([
    ...roster.forms.map((form) => form.showdownId),
    ...presets.species.map((entry) => entry.species.showdownId),
  ]),
].sort();

/** PokeAPI 的 identifier 只认小写字母、数字和连字符；roster 里的名字带撇号、句点、空格（Mr. Mime、Farfetch’d）。 */
const normalizeId = (value) =>
  value
    .toLowerCase()
    // 撇号直接删掉：Farfetch’d → farfetchd，Sirfetch’d → sirfetchd，PokeAPI 就是这么拼的
    .replace(/[’']/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');

const names = {};
const missing = [];
for (const showdownId of ids) {
  if (OVERRIDES[showdownId]) {
    names[showdownId] = OVERRIDES[showdownId];
    continue;
  }
  const tokens = showdownId.split('-');
  const formTokens = [];
  // 从尾部剥掉形态记号，直到命中基础物种。
  let base = null;
  while (tokens.length > 0) {
    const candidate = normalizeId(tokens.join('-'));
    if (jaByEnglish.has(candidate)) {
      base = jaByEnglish.get(candidate);
      break;
    }
    formTokens.unshift(tokens.pop());
  }
  if (!base) {
    missing.push(showdownId);
    continue;
  }
  let prefix = '';
  let suffix = '';
  for (const token of formTokens) {
    const lower = token.toLowerCase();
    if (lower === 'mega') prefix = 'メガ' + prefix;
    else if (FORM_PREFIX[lower]) prefix += FORM_PREFIX[lower];
    else if (/^[xyz]$/.test(lower)) suffix += token.toUpperCase();
    // 其余形态记号（-Blade / -F / -Both …）日文与基础名相同，忽略。
  }
  names[showdownId] = `${prefix}${base}${suffix}`;
}

const out = {
  schemaVersion: 1,
  source: 'PokeAPI data/v2/csv pokemon_species_names（ja）+ 冠军赛形态命名规则',
  generatedBy: 'tools/codex/build-species-ja.mjs',
  count: Object.keys(names).length,
  names,
};
fs.writeFileSync(outPath, `${JSON.stringify(out, null, 1)}\n`);
console.log(`物种日文名：${out.count}/${ids.length} 条，写入 ${path.relative(androidRoot, outPath)}`);
if (missing.length) console.log(`未匹配：${missing.join(', ')}`);