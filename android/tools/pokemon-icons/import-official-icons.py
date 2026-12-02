#!/usr/bin/env python3
"""Import team-preview sprites straight from the official Pokemon Champions client.

The client ships its UI sprites in the Unity asset pack (`split_UnityDataAssetPack.apk`
on Android 1.3.0+). Two bundles hold every Pokemon menu icon:

    assets/AssetAssistant/syn/AC/...  -> mdicon01_personalstdn / personalstds  (72x72)
    assets/AssetAssistant/syn/B3/...  -> mdicon02_personalstdn / personalstds  (128x128)

Sprite names follow `ui_PokeIcon_{01|02}_{dex4}_{form2}_{variant}[_S]`, where
`form2` is the same form index the game uses in `MdPersonal` (`fo`) and `_S`
marks the shiny variant.

We never guess output file names. `champions-menu-sprites/sprite-index.json`
already maps every showdown id to the exact file names the app loads, so the
import only has to resolve `showdownId -> (dex, form)` through
`champions-entity-map.v18.json` and overwrite those files in place.

Usage:

    python tools/pokemon-icons/import-official-icons.py --apk path/to/UnityDataAssetPack.apk

    # already unpacked the asset pack somewhere:
    python tools/pokemon-icons/import-official-icons.py --syn path/to/assets/AssetAssistant/syn

The script needs AssetStudioModCLI (net9/net10 build) to decompress UnityFS
bundles. Pass `--asset-studio`, set `ASSET_STUDIO_CLI`, or drop the exe under
`tools/AssetStudio9/AssetStudioModCLI.exe`.

Run with `--dry-run` first to see the coverage report without touching files.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from PIL import Image

REPO_ANDROID = Path(__file__).resolve().parents[2]
SPRITE_DIR = REPO_ANDROID / "src" / "data" / "pokemon-icons" / "champions-menu-sprites"
INDEX_JSON = SPRITE_DIR / "sprite-index.json"
ENTITY_MAP = (
    REPO_ANDROID
    / "tools"
    / "team-code-resolver"
    / "data"
    / "champions-entity-map.v20.json"
)
APK_PREFIX = "assets/AssetAssistant/syn"
ICON_RE = re.compile(r"^ui_PokeIcon_(01|02)_(\d{4})_(\d{2})_(\d+)(_S)?$")


def find_asset_studio(cli_path: str | None) -> Path:
    candidates = []
    if cli_path:
        candidates.append(Path(cli_path))
    env = os.environ.get("ASSET_STUDIO_CLI")
    if env:
        candidates.append(Path(env))
    for base in (REPO_ANDROID / "tools", REPO_ANDROID.parent / "tools"):
        candidates.append(base / "AssetStudio9" / "AssetStudioModCLI.exe")
        candidates.append(base / "AssetStudio" / "AssetStudioModCLI.exe")
    for c in candidates:
        if c and c.is_file():
            return c
    sys.exit(
        "AssetStudioModCLI not found. Pass --asset-studio <exe> or set ASSET_STUDIO_CLI."
    )


def extract_bundles(apk: Path, dest: Path) -> tuple[Path, Path]:
    """Pull the two bundles that hold Pokemon menu icons out of the asset pack."""
    ac_dir, b3_dir = dest / "AC", dest / "B3"
    ac_dir.mkdir(parents=True, exist_ok=True)
    b3_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk) as z:
        for entry in z.namelist():
            if not entry.startswith(APK_PREFIX + "/"):
                continue
            parts = entry.split("/")
            if len(parts) < 5 or parts[3] not in ("AC", "B3"):
                continue
            target = (ac_dir if parts[3] == "AC" else b3_dir) / parts[-1]
            with z.open(entry) as src, open(target, "wb") as dst:
                shutil.copyfileobj(src, dst)
    return ac_dir, b3_dir


def export_sprites(exe: Path, bundle_dir: Path, out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    cmd = [
        str(exe),
        str(bundle_dir),
        "-m",
        "export",
        "-t",
        "sprite",
        "-o",
        str(out_dir),
        "--image-format",
        "png",
        "--log-level",
        "warning",
    ]
    result = subprocess.run(cmd, capture_output=True, text=True)
    if result.returncode != 0:
        print(result.stdout[-2000:])
        print(result.stderr[-2000:])
        sys.exit(f"AssetStudio failed on {bundle_dir}")


def build_icon_lookup(exported: dict[str, Path]) -> dict[tuple[int, int], dict[bool, Path]]:
    """(dex, form) -> {is_shiny: png}"""
    found: dict[tuple[int, int], dict[bool, Path]] = {}
    for tag, root in exported.items():
        for png in root.rglob("*.png"):
            m = ICON_RE.match(png.stem)
            if not m or m.group(1) != tag:
                continue
            key = (int(m.group(2)), int(m.group(3)))
            found.setdefault(key, {})[bool(m.group(5))] = png
    return found


def resolve_form(
    showdown_id: str,
    entity_map: dict[str, str],
    entity_index: dict[str, str],
) -> tuple[int, int] | None:
    """showdownId -> (dex, form), exact first then unique prefix match."""
    key = entity_index.get(showdown_id)
    if key:
        dex, form = key.split(":")
        return int(dex), int(form)
    # index uses base names for some formes (Aegislash vs Aegislash-Shield / -Blade)
    hits = [k for k, v in entity_map.items() if v.startswith(showdown_id + "-")]
    if len(hits) > 1:
        preferred = [k for k in hits if entity_map[k].endswith(("-Shield", "-Male"))]
        if len(preferred) == 1:
            hits = preferred
    if len(hits) == 1:
        dex, form = hits[0].split(":")
        return int(dex), int(form)
    return None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", type=Path, help="split_UnityDataAssetPack.apk")
    ap.add_argument(
        "--syn", type=Path, help="already unpacked assets/AssetAssistant/syn directory"
    )
    ap.add_argument("--asset-studio", type=str, default=None)
    ap.add_argument("--size", type=int, default=120, help="output square size (default 120)")
    ap.add_argument(
        "--export-dir",
        type=Path,
        default=None,
        help="keep the raw exported sprites here (needed as --icons-root for "
        "materialize-catalog-references.py)",
    )
    ap.add_argument(
        "--exported-dir",
        type=Path,
        default=None,
        help="reuse sprites already exported by AssetStudio (any directory tree "
        "containing ui_PokeIcon_02_*.png); skips unpacking and re-exporting",
    )
    ap.add_argument("--dry-run", action="store_true", help="report only, do not write PNGs")
    args = ap.parse_args()

    exe = None if args.exported_dir else find_asset_studio(args.asset_studio)
    entity_map = json.loads(ENTITY_MAP.read_text(encoding="utf-8"))["species"]
    entity_index = {v: k for k, v in entity_map.items()}
    index = json.loads(INDEX_JSON.read_text(encoding="utf-8"))

    tmp = Path(tempfile.mkdtemp(prefix="champions-icons-"))
    try:
        if args.exported_dir:
            if not args.exported_dir.is_dir():
                sys.exit(f"{args.exported_dir} not found")
            exported = {"01": args.exported_dir, "02": args.exported_dir}
            print(f"reusing exported sprites in {args.exported_dir}")
        elif args.syn:
            ac_dir, b3_dir = args.syn / "AC", args.syn / "B3"
            if not ac_dir.is_dir():
                sys.exit(f"{ac_dir} not found")
        elif args.apk:
            print(f"unpacking {args.apk.name} ...")
            ac_dir, b3_dir = extract_bundles(args.apk, tmp / "syn")
        else:
            sys.exit("pass --apk or --syn")

        if not exported:
            exported = {}
            for tag, bundle in (("01", ac_dir), ("02", b3_dir)):
                out = tmp / f"png{tag}"
                print(f"exporting {tag} sprites from {bundle.name} ...")
                export_sprites(exe, bundle, out)
                exported[tag] = out

        icons = build_icon_lookup(exported)
        print(f"official icons found: {len(icons)} form(s)")

        if args.export_dir and not args.exported_dir:
            args.export_dir.mkdir(parents=True, exist_ok=True)
            for tag, root in exported.items():
                shutil.copytree(root, args.export_dir / tag, dirs_exist_ok=True)
            print(f"raw sprites kept in {args.export_dir} (use as --icons-root)")

        written = 0
        no_form = []
        no_icon = []
        for showdown_id, files in sorted(index.items()):
            form = resolve_form(showdown_id, entity_map, entity_index)
            if not form:
                no_form.append(showdown_id)
                continue
            variants = icons.get(form)
            if not variants:
                no_icon.append(showdown_id)
                continue
            for shiny, field in ((False, "normal"), (True, "shiny")):
                name = files.get(field)
                png = variants.get(shiny)
                if not name or not png:
                    continue
                if not args.dry_run:
                    im = Image.open(png).convert("RGBA")
                    if im.size != (args.size, args.size):
                        im = im.resize((args.size, args.size), Image.LANCZOS)
                    im.save(SPRITE_DIR / name)
                written += 1

        total = sum(1 for k in index if resolve_form(k, entity_map, entity_index))
        print(
            f"index entries={len(index)} mapped={total - len(no_icon)} "
            f"{'would write' if args.dry_run else 'written'}={written}"
        )
        if no_form:
            print(f"  no form in entity-map ({len(no_form)}): {', '.join(no_form[:8])}")
        if no_icon:
            print(f"  no official icon ({len(no_icon)}): {', '.join(no_icon[:8])}")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
