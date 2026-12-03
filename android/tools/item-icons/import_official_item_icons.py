"""Copy official item icons (ui_ItemIcon_XX_NNNN) into the codex icon folder.

The legacy codex only shipped 164 items, so 14 official items (Adrenaline Orb,
Choice Band, the four new Mega Stones, ...) had no icon at all. The official
client does ship all 178 icons in the asset pack:

    <export>/assets/uicontents/scriptableobject/mdicon01/ui_ItemIcon_01_0268.png
    <export>/assets/uicontents/scriptableobject/mdicon02/ui_ItemIcon_01_0268.png

Both sets are the same 48x48 art. Export them first with

    AssetStudioModCLI.exe <syn dir> -m export -t sprite --filter-by-name ItemIcon \
        -o <export dir> --image-format png

Then run:

    python tools/item-icons/import_official_item_icons.py --export <export dir>

Each icon is written as i_itemNNN.png (NNN = official item number) and upscaled
to 160 px so it matches the existing legacy icons in size.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

from PIL import Image

REPO_ANDROID = Path(__file__).resolve().parents[2]
ICON_DIR = REPO_ANDROID / "src" / "data" / "codex" / "item-icons"
CODEX_JSON = REPO_ANDROID / "src" / "data" / "codex" / "champions-codex.official.json"
TARGET_SIZE = 160


def find_sprite(export: Path, number: int) -> Path | None:
    name = f"ui_ItemIcon_01_{number:04d}.png"
    for tag in ("mdicon02", "mdicon01"):
        for p in export.rglob(name):
            if tag in p.parts:
                return p
    hits = list(export.rglob(name))
    return hits[0] if hits else None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--export", type=Path, required=True, help="AssetStudio export dir")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    codex = json.loads(CODEX_JSON.read_text(encoding="utf-8"))
    items = codex["items"]
    written, missing = 0, []
    for item in items.values():
        if item.get("icon"):
            # already covered by the legacy 160px art, keep it
            continue
        src = find_sprite(args.export, int(item["number"]))
        if not src:
            missing.append(f'{item["number"]}:{item["name"]}')
            continue
        target = ICON_DIR / f'i_item{item["number"]}.png'
        if args.dry_run:
            print("would write", target.name, "<-", src.name)
            written += 1
            continue
        with Image.open(src) as img:
            img = img.convert("RGBA").resize((TARGET_SIZE, TARGET_SIZE), Image.LANCZOS)
            img.save(target)
        written += 1

    print(f"icons written: {written}")
    if missing:
        print("no official sprite for:", ", ".join(missing))


if __name__ == "__main__":
    main()
