# Pokemon Icon Sources

This directory keeps the Pokemon team-preview icon source configuration and generated catalogs.

Selected source stack: 52poke Pokemon Champions sprites for regular team-preview icons,
Bulbagarden Pokemon Champions shiny menu sprites for shiny variants, then `PokeAPI/sprites`.
PokeAPI shiny paths remain as fallbacks when a Champions-style shiny menu sprite is unavailable.

Why this source:

- 52poke exposes `Champions_...._Sprite.png` files for Pokemon Champions Mega forms, including newly added Mega forms.
- Bulbagarden Archives exposes `Menu CP .... shiny.png` Pokemon Champions shiny menu sprites, which match the team-preview thumbnail style much better than Home artwork.
- PokeAPI has a maintainable numeric mapping through `PokeAPI/pokeapi` CSV metadata.
- `generation-viii/icons` provides 68x56 box sprites, which are closest to Pokemon Champions team-preview thumbnails for non-Mega or already covered forms.
- The same upstream repository also provides Scarlet/Violet sprites and Home artwork as fallbacks for newer forms.
- PokeAPI `other/home/shiny` and `sprites/pokemon/shiny` provide shiny visual variants. These are useful fallbacks, but they are not as close to the team-preview thumbnail style as Champions shiny menu sprites or confirmed in-game crops.

Files:

- `source.manifest.json`: source priority and licensing notes.
- `showdown-pokeapi-overrides.json`: mapping fixes from local `showdownId` names to PokeAPI identifiers.
- `catalog.pokeapi-composite.json`: generated species-to-image catalog.
- `coverage.pokeapi-composite.json`: generated coverage report.

Regenerate:

```sh
node tools/pokemon-icons/sync-pokemon-icons.mjs
```

Download local images for development:

```sh
node tools/pokemon-icons/sync-pokemon-icons.mjs --download
```

Downloaded PNG files are ignored by git under `src/data/pokemon-icons/assets/`. Review asset licensing and distribution policy before packaging these images in a public app.

## Official client sprites

The team-preview sprites in `champions-menu-sprites/` can be regenerated directly from the
official client asset pack, without scraping fan wikis:

```sh
python tools/pokemon-icons/import-official-icons.py --apk path/to/UnityDataAssetPack.apk
```

The script reads `split_UnityDataAssetPack.apk` -> `assets/AssetAssistant/syn/{AC,B3}`, exports
sprites with AssetStudioModCLI, resolves `(dex, form)` through `champions-entity-map.v18.json`,
and overwrites the exact file names listed in `sprite-index.json`. See
`docs/official-icon-import.md` for the full pipeline and update procedure.

Replacing these sprites invalidates the recognition feature corpus. After any icon refresh you must
also re-run `tools/pokemon-icons/materialize-catalog-references.py` and
`tools/android/refresh-catalog-features.py` — this is manual, `npm run android:assets` does not
rebuild features. Details in the same doc.
