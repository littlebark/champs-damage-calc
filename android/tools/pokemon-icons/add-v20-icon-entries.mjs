import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

// Adds the 32 forms introduced by Master Data v20 to the menu-sprite index and
// the PokeAPI composite catalog. Idempotent: existing entries are left alone.
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const spriteDir = path.join(root, "src/data/pokemon-icons/champions-menu-sprites");
const indexPath = path.join(spriteDir, "sprite-index.json");
const catalogPath = path.join(root, "src/data/pokemon-icons/catalog.pokeapi-composite.json");
const localizationPath = path.join(root, "src/data/localization/zh-Hans.json");

// [showdownId, dex, filename suffix]
const FORMS = [
  ["Grumpig", 326, ""],
  ["Flygon", 330, ""],
  ["Zangoose", 335, ""],
  ["Seviper", 336, ""],
  ["Kecleon", 352, ""],
  ["Regirock", 377, ""],
  ["Regice", 378, ""],
  ["Registeel", 379, ""],
  ["Latias", 380, ""],
  ["Latias-Mega", 380, "Mega"],
  ["Latios", 381, ""],
  ["Latios-Mega", 381, "Mega"],
  ["Porygon-Z", 474, ""],
  ["Heatran", 485, ""],
  ["Heatran-Mega", 485, "Mega"],
  ["Regigigas", 486, ""],
  ["Cryogonal", 615, ""],
  ["Cobalion", 638, ""],
  ["Terrakion", 639, ""],
  ["Virizion", 640, ""],
  ["Greninja-Bond", 658, "Bond"],
  ["Regieleki", 894, ""],
  ["Regidrago", 895, ""],
  ["Grafaiai", 945, ""],
  ["Flamigo", 973, ""],
  ["Dondozo", 977, ""],
  ["Tatsugiri", 978, ""],
  ["Tatsugiri-Droopy", 978, "Droopy"],
  ["Tatsugiri-Stretchy", 978, "Stretchy"],
  ["Tatsugiri-Curly-Mega", 978, "Curly-Mega"],
  ["Tatsugiri-Droopy-Mega", 978, "Droopy-Mega"],
  ["Tatsugiri-Stretchy-Mega", 978, "Stretchy-Mega"],
];

const normalize = (value) => String(value).toLowerCase().replace(/[^a-z0-9]+/g, "");
const fileName = (dex, suffix) =>
  `Menu_Champs_${String(dex).padStart(4, "0")}${suffix ? `-${suffix}` : ""}.png`;

const localization = JSON.parse(fs.readFileSync(localizationPath, "utf8"));
const zhName = (showdownId) =>
  localization.find((row) => row.entityType === "species" && row.showdownId === showdownId)
    ?.localizedNames?.["zh-Hans"]?.[0] || showdownId;

const index = JSON.parse(fs.readFileSync(indexPath, "utf8"));
const catalog = JSON.parse(fs.readFileSync(catalogPath, "utf8"));
let addedIndex = 0;
let addedCatalog = 0;

for (const [showdownId, dex, suffix] of FORMS) {
  const name = fileName(dex, suffix);
  const shiny = name.replace(/\.png$/, "_shiny.png");
  if (!index[showdownId]) {
    index[showdownId] = { dex, normal: name, shiny };
    addedIndex += 1;
  }
  if (!catalog.entries.some((entry) => entry.showdownId === showdownId)) {
    const local = `src/data/pokemon-icons/assets/official-champions-menu/${name}`;
    const localShiny = `src/data/pokemon-icons/assets/official-champions-menu/${shiny}`;
    catalog.entries.push({
      canonicalId: `species.${normalize(showdownId)}`,
      showdownId,
      displayName: zhName(showdownId),
      englishName: showdownId,
      pokemonApi: {
        pokemonId: String(dex),
        speciesId: String(dex),
        pokeapiIdentifier: normalize(showdownId),
        mappingSource: "official-client",
      },
      icon: {
        status: "remote_available",
        sourceId: "official-champions-client",
        role: "champions_sprite",
        matchSuitability: "best_for_pokemon_champions_team_preview",
        nominalWidth: 128,
        nominalHeight: 128,
        remotePath: name,
        localPath: local,
      },
      iconVariants: [
        {
          variantId: "shiny",
          isShiny: true,
          status: "remote_available",
          sourceId: "official-champions-client",
          role: "champions_shiny_menu_sprite",
          matchSuitability: "best_for_pokemon_champions_shiny_team_preview",
          nominalWidth: 128,
          nominalHeight: 128,
          remotePath: shiny,
          localPath: localShiny,
        },
      ],
    });
    addedCatalog += 1;
  }
}

catalog.entries.sort((left, right) => left.showdownId.localeCompare(right.showdownId));
fs.writeFileSync(indexPath, `${JSON.stringify(index, null, 2)}\n`);
fs.writeFileSync(catalogPath, `${JSON.stringify(catalog, null, 1)}\n`);
console.log(`sprite-index +${addedIndex} (${Object.keys(index).length}), catalog +${addedCatalog} (${catalog.entries.length})`);
