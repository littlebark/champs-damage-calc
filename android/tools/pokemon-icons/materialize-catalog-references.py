#!/usr/bin/env python3
"""Materialize catalog reference images from official client sprites.

`refresh-catalog-features.py` rebuilds recognition features from the image paths
listed in `catalog.pokeapi-composite.json`. Those paths point at
`src/data/pokemon-icons/assets/...`, which is gitignored and normally produced by
`sync-pokemon-icons.mjs --download` from fan wikis.

After we switched `champions-menu-sprites/` to official client art, the feature
corpus should come from the same source, otherwise the matcher compares runtime
official icons against wiki-derived features. This script copies the official
128x128 sprites onto the exact `localPath` entries the catalog expects, so the
existing refresh workflow runs unchanged.

Formes the client has no dedicated icon for fall back to the base form of the
same dex, which keeps every catalog species covered.

Usage:

    python tools/pokemon-icons/materialize-catalog-references.py \
        --icons-root /path/to/unpacked-icons
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path

from PIL import Image

REPO_ANDROID = Path(__file__).resolve().parents[2]
CATALOG = REPO_ANDROID / "src" / "data" / "pokemon-icons" / "catalog.pokeapi-composite.json"
ENTITY_MAP = (
    REPO_ANDROID / "tools" / "team-code-resolver" / "data" / "champions-entity-map.v20.json"
)
ICON_RE = re.compile(r"^ui_PokeIcon_02_(\d{4})_(\d{2})_(\d+)(_S)?$")


def resolve_form(showdown_id: str, entity_map: dict[str, str], entity_index: dict[str, str]):
    key = entity_index.get(showdown_id)
    if key:
        dex, form = key.split(":")
        return int(dex), int(form)
    hits = [k for k, v in entity_map.items() if v.startswith(showdown_id + "-")]
    if len(hits) > 1:
        preferred = [k for k in hits if entity_map[k].endswith(("-Shield", "-Male"))]
        if len(preferred) == 1:
            hits = preferred
    if len(hits) == 1:
        dex, form = hits[0].split(":")
        return int(dex), int(form)
    return None


def index_icons(root: Path) -> dict[tuple[int, int], dict[bool, Path]]:
    found: dict[tuple[int, int], dict[bool, Path]] = {}
    for png in root.rglob("*.png"):
        m = ICON_RE.match(png.stem)
        if not m:
            continue
        key = (int(m.group(1)), int(m.group(2)))
        found.setdefault(key, {})[bool(m.group(4))] = png
    return found


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--icons-root", type=Path, required=True)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    entity_map = json.loads(ENTITY_MAP.read_text(encoding="utf-8"))["species"]
    entity_index = {v: k for k, v in entity_map.items()}
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    icons = index_icons(args.icons_root)
    print(f"official icon forms available: {len(icons)}")

    written = fallback = missing = 0
    for entry in catalog["entries"]:
        showdown_id = entry.get("showdownId") or ""
        dex = int(str((entry.get("pokemonApi") or {}).get("speciesId") or 0) or 0)
        form = resolve_form(showdown_id, entity_map, entity_index)
        used_fallback = False
        if form is None and dex:
            form = (dex, 0)
            used_fallback = True
        targets = [(entry.get("icon") or {}, False)]
        for variant in entry.get("iconVariants") or []:
            targets.append((variant, bool(variant.get("isShiny"))))
        for item, is_shiny in targets:
            local = item.get("localPath")
            if not local:
                continue
            variants = icons.get(form) if form else None
            src = (variants or {}).get(is_shiny)
            if src is None and form:
                # 缺该变体或该形态时退回同 dex 的基础图
                base = icons.get((form[0], 0)) or variants
                src = (base or {}).get(is_shiny) or (base or {}).get(False)
                used_fallback = True
            if src is None:
                missing += 1
                continue
            dest = REPO_ANDROID / local
            if not args.dry_run:
                dest.parent.mkdir(parents=True, exist_ok=True)
                if src.suffix.lower() != ".png":
                    Image.open(src).convert("RGBA").save(dest)
                else:
                    shutil.copy2(src, dest)
            if used_fallback:
                fallback += 1
            else:
                written += 1

    print(f"copied={written} fallback={fallback} missing={missing}")


if __name__ == "__main__":
    main()
