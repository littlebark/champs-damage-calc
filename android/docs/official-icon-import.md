# 官方客户端图标导入

队伍预览用的宝可梦小图，已经可以完全从官方客户端里取，不再依赖 52poke / Bulbagarden / PokeAPI 的手工补图。

## 图标在哪

Android 1.3.0 的 `split_UnityDataAssetPack.apk`（约 1.1 GB，安装时落地）里：

```
assets/AssetAssistant/syn/AC/...  -> mdicon01_personalstdn / personalstds  (72x72)
assets/AssetAssistant/syn/B3/...  -> mdicon02_personalstdn / personalstds  (128x128)
```

- `AC` 是 72×72 的小图（列表/背包用），`B3` 是 128×128 的菜单图（队伍预览用）。
- 资源名规则：`ui_PokeIcon_{01|02}_{dex4}_{form2}_{variant}[_S]`，`_S` 是闪光。
- `form2` 就是 `MdPersonal` 表里的 `fo`（形态序号），和 `champions-entity-map.v18.json` 的 `"{dex}:{fo}"` 完全对得上。
- `Cache/` 目录（1.0 GB）里只有 3D 模型、Mesh、Animator 和贴图，**没有 UI 图标**，别在那儿找。

## 映射链

```
ui_PokeIcon_02_0025_00_0.png
  -> (dex=25, form=0)
  -> champions-entity-map.v18.json["species"]["25:0"] = "Pikachu"
  -> sprite-index.json["Pikachu"] = {normal: "Menu_Champs_0025.png", shiny: "Menu_Champs_0025_shiny.png"}
  -> 覆盖到那个文件名
```

文件名不靠拼接。`sprite-index.json` 里有相当多人工命名（`Vivillon-Pokeball -> Poké_Ball`、`Gourgeist-Super -> Jumbo`、`Meowstic-F -> Female`），机械拼出来的名字会错，所以脚本只按索引里已有的文件名写。

## 工具链

- 解包：`AssetStudioModCLI`（aelurum/AssetStudio，v0.20.0）。**UnityPy 1.25.4 解不了这批 Unity 6 bundle**（`LZ4BlockError`），必须用 AssetStudio。
- 本机 .NET 只有 6/8/9，所以取 `AssetStudioModCLI_net9_portable.zip`，解到 `tools/AssetStudio9/`（此目录不入库）。
- GitHub 直连不稳，走 `https://ghfast.top/https://github.com/...` 下载。

## 用法

```sh
cd android

# 先从设备上拿包
adb pull /data/app/.../split_UnityDataAssetPack.apk /path/to/UnityDataAssetPack.apk

# 先看覆盖率，不动文件
python tools/pokemon-icons/import-official-icons.py \
  --apk /path/to/UnityDataAssetPack.apk --dry-run

# 正式写入
python tools/pokemon-icons/import-official-icons.py \
  --apk /path/to/UnityDataAssetPack.apk \
  --asset-studio /path/to/AssetStudioModCLI.exe
```

已经解过 apk 的话可以直接 `--syn <assets/AssetAssistant/syn 目录>` 跳过解压。

输出统一缩放到 120×120（现有 UI 的尺寸），写入 `src/data/pokemon-icons/champions-menu-sprites/`。

## 当前覆盖

- 客户端共 424 个形态组合图标，命中 `entity-map` 392 个。
- `sprite-index.json` 391 条里，353 条能拿到官方图（706 个 PNG 已替换）。
- 剩下 38 条是装饰/花色类变体：Alcremie 糖饰、Furfrou 造型、Florges 花色、Vivillon 花纹、Squawkabilly 配色等——游戏内这些共用基础图标，保留原图不影响使用。
- 官方缺 4 个特殊形态（`Meowstic-F-Mega`、`Mimikyu-Busted`、`Polteageist-Antique`、`Sinistcha-Masterpiece`），同样保留原图。

## 更新节奏

官方每次版本更新（如 v19）后：

1. 装新 apk，`adb pull` 新的 `split_UnityDataAssetPack.apk`。
2. 纯文本数据（招式/特性/道具）走 `unpack_champions.py` 解 md 表。
3. 按下面「换图后三连」重导图标并重算识别特征。
4. `git status` 会显示被替换的 PNG，人工抽查几张再提交。

图标是二进制，diff 不可读，建议每次更新单独一个 commit，只包含 `champions-menu-sprites/`。

## 换图后三连（必做，不会自动跑）

图标换了之后，识别特征库必须一起重算，否则队伍截图匹配会拿新图去比旧特征。这条链路没有任何自动触发，`npm run android:assets` 只做标签同步（日志里的 `Synchronized N recognition labels; feature payloads preserved` 就是它不会动特征本体的意思），必须手动跑：

```sh
cd android

# 1) 官方 apk -> champions-menu-sprites（按 sprite-index 的文件名覆盖）
#    --export-dir 把原始 128 图留下来，第 2 步要用
python tools/pokemon-icons/import-official-icons.py --apk <UnityDataAssetPack.apk> \
  --asset-studio <AssetStudioModCLI.exe> --export-dir .tmp/official-icons-raw

# 2) 官方图 -> catalog 的 localPath 参考图
#    直接跑第 3 步会报 "No reference images could be copied"，
#    因为 src/data/pokemon-icons/assets/ 被 gitignore，本机默认没有图。
python tools/pokemon-icons/materialize-catalog-references.py \
  --icons-root .tmp/official-icons-raw

# 3) 重建特征库：718 条 catalog 特征重算，366 条私有截图记录逐字节保留
python tools/android/refresh-catalog-features.py
```

校验：

```sh
python tools/android/test_catalog_features.py
node tools/android/validate-champions-catalogs.mjs
npm run android:assets
```

`refresh-catalog-features.py` 会做这些检查，任一不通过就拒绝写入：旧 bin 与 metadata 的 SHA-256 一致、格式参数 `(2, 96, 16, 384)` 未变、保留的 labeled 记录数量吻合、359 个形态全覆盖。跑完 `metadata.verification` 会被清空为 `null`，`catalogRefresh.currentCorpusVerification` 记为 `NOT_RUN_PRIVATE_SCREENSHOTS_UNAVAILABLE` —— 也就是说**准确率没有重新评估**。私有截图集 `dataset/` 恢复后，应改用完整流程：

```sh
npm run recognition:android:templates   # = export-team-preview-templates.py --verify
```

`--icons-root` 指的是 AssetStudio 导出的原始 128×128 图目录，也就是第 1 步 `--export-dir` 的落点（含 `*_S` 闪光变体），不是 `champions-menu-sprites`（后者已缩到 120）。材料化脚本对缺独立图标的形态会用同 dex 基础图兜底，保证 catalog 359 条都有参考图。

## 已知的校验口径

`validate-champions-catalogs.mjs` 只对 `CATALOG_REFERENCE` 记录校验 `displayName` 与中文词库一致；`USER_LABELED_SCREENSHOT` 是历史标注、按设计逐字节保留，词库改名后它们仍留着旧译名（如 仆斩将军 / 谜拟Ｑ / 死神棺），不参与该校验。改这条规则之前基线就有 21 条 stale，属于既有问题。


