# Master Data 版本升级 Runbook（官方客户端 → 计算器/图鉴）

本文是 2026-12-02 v18 → v20 升级中实际跑通、并踩过坑的完整流程，下一次官方更新时按顺序执行即可。
所有路径以本机为例，换机器只需替换盘符与 `unpack-champions` 的位置。

## 0. 名词与目录

| 用途 | 路径 |
| --- | --- |
| 仓库 | `C:\code-hub\champs-damage-calc` |
| Android 数据 | `android\src\data` |
| 仓库外解包工作区 | `C:\code-hub\unpack-champions` |
| 客户端 APK | `<unpack>\apk130\base.apk`、`<unpack>\apk130\UnityDataAssetPack.apk` |
| 本次抓取结果 | `<unpack>\phone\v20\`（原始密文）、`<unpack>\phone\v20\md_out\`（明文） |
| AssetStudio | `<unpack>\tools\AssetStudio9\AssetStudioModCLI.exe`（**必须 net9 版**） |

版本号来源不是人工填写：解密后的 `MdListMeta` 里 `ver` 就是主数据版本（v20 时为 `ver=20`、`tim=1796180846`）。

## 1. 从设备取主数据

游戏主数据缓存在客户端私有目录，结构为「`MdListMeta` + `c/` 下若干加密文件」（v20 时 `c/` 有 103 个文件）。

1. 设备上用 root 方式把该目录整体复制到可读位置，再 `adb pull` 到 `<unpack>\phone\v20\`。
2. 确认 `MdListMeta` 的 `ver` 已是新版本；若仍是旧值，说明游戏没真正更新或缓存没刷新，先别往下做。

```powershell
# 结构自检：应能看到 MdListMeta 与 c/ 目录
Get-ChildItem <unpack>\phone\v20 | Select-Object Name
Get-Content <unpack>\phone\v20\MdListMeta
```

## 2. 解密

首选通用解密器，它自己枚举 platformCode（v20 实测为 3）：

```powershell
python <unpack>\unpack_champions.py <unpack>\phone\v20 [dump.cs 路径]
```

`dump.cs` 用于辅助定位，版本大改时更新（v20 用的是 `v130\dump\dump.cs`）。

批量解密整表用 `decrypt_all.py`，它按 `table_map.v18.json`（表名 → file/key/iv 映射）逐表解，输出到 `md_out`：

```powershell
python <unpack>\decrypt_all.py
```

- v20 结果：101 张表解出 85 张；失败的表基本是空表或结构变更表，不影响本流程。
- **新增表必须在 `table_map` 里补映射**，否则会漏解。

解密产物是明文 JSON，`md_out` 内文件名即表名（`waza.json`、`tokusei.json`、`item.json`、`personal.json`、`waza_learn.json`、`type.json`、`waza_classification.json`、`waza_target.json`、`waza_category.json` …）。

## 3. 官方主数据入库（生成 vNN 数据文件）

```powershell
$env:CHAMPIONS_MASTER_VERSION = "20"          # 新版本改这里
Set-Location C:\code-hub\champs-damage-calc\android

Copy-Item <unpack>\phone\v20\MdListMeta <unpack>\phone\v20\md_out\   # import 脚本要读它

node tools/team-code-resolver/import-master-data.mjs <unpack>\phone\v20\md_out
```

`import-master-data.mjs` 产出：

- `tools/team-code-resolver/data/champions-entity-map.v20.json`
- `tools/team-code-resolver/data/champions-master-data.v20.provenance.json`（含每张表的 sha256）

之后按 **items → moves → move-stats → roster** 的顺序生成（`champions-data.mjs` 会一次性加载全部数据，顺序错了会读到不存在的文件）：

```powershell
node tools/team-code-resolver/sync-champions-items.mjs <md_out> 20
node tools/team-code-resolver/sync-champions-moves.mjs <md_out> 20
node tools/official-move-import.mjs <md_out> src/data/damage/champions-moves.v20.json
node tools/team-code-resolver/sync-champions-roster.mjs <md_out> 20
```

`sync-*` 会校验 `md_out` 里每个表的 sha256 是否与 provenance 一致，不一致直接报错——这是防呆，不要绕过。

最后必须重建计算引擎，否则 `Generations.get(0)` 不认识新招式/道具：

```powershell
node tools/android/prepare-champions-calc.mjs
npm.cmd run android:assets
```

`android:assets` = `prepare-champions-calc` + `build-damage-engine` + `export-champions-presets` + `sync-catalog-labels` + `validate-champions-catalogs`。

## 4. 官方文本表（招式/特性/道具说明 + 分类标签）

**关键结论：文本不在 `waza.json` 里。** `waza.json` / `tokusei.json` 只给文本键（`ms_lbl` = 名称键，`ms_lbl_info` = 说明键）；真正的多语言文本在 `UnityDataAssetPack.apk`：

```
assets/messagestudio/convertfiles/<lang>/<table>.json
```

语言包 bundle 在 `assets/AssetAssistant/syn/<tag>/…`，tag 与语言对应：`33`=简中、`8C`=英文、`14`=繁中、`DF`=日、`32`=韩、`2E`=法、`41`=西、`74`=拉美西、`CB`=意。

```powershell
# 1) 从 APK 取 bundle（unzip 即可），AssetStudio 导出为 JSON
& <unpack>\tools\AssetStudio9\AssetStudioModCLI.exe <bundle> -m export -t monoBehaviour -o <out>

# 2) 精简为 {table:{label:text}} 并写入仓库
python <unpack>\extract_official_text.py
```

`extract_official_text.py` 默认只处理 `sch`/`usa`，输出到 `android\src\data\codex\official-text\{sch,usa}.json`（约 123KB / 139KB，入库可接受）。

生成图鉴数据：

```powershell
$env:CHAMPIONS_MD_OUT = "<unpack>\phone\v20\md_out"   # 或改脚本默认值
node tools/codex/build-official-codex.mjs
```

产出 `android\src\data\codex\champions-codex.official.json`：招式/特性/道具的名称、中文说明、英文说明、官方分类标签、优先度、是否接触、目标、可用性、新内容标记。

- 图表分类来自 `waza_classification`：01 拳 / 02 声音 / 03 舞蹈 / 04 斩击（繁中「切斬」）/ 05 风 / 06 粉末 / 07 球弹 / 08 波动 / 09 啃咬 / 10 爆炸 / 11 心神 / 12 回复，0 = 无。
- **`type.json` 的 `id` 与 `TYPENAME_xxx` 编号错位**（id 9 → TYPENAME_010 火），必须经 `type.json` 查 label 再查文本，不能自己拼编号。
- 30 条基础招式官方 `ms_lbl_info` 为 null（拍击/水炮/电光一闪/挣扎等），UI 显示「官方客户端未提供该招式说明」是正常现象。

## 5. 图标与本地化

```powershell
python tools/pokemon-icons/import-official-icons.py --apk <unpack>\apk130\UnityDataAssetPack.apk --exported-dir <AssetStudio 导出目录>
node tools/pokemon-icons/add-v20-icon-entries.mjs      # 新增形态补 sprite-index / catalog（幂等）
node tools/team-code-resolver/apply-v20-localization.mjs  # 新形态/特性/招式/道具补中文名（幂等）
npm.cmd run recognition:android:templates             # 重建队伍预览特征库
```

图标源：`ui_PokeIcon_{01|02}_{dex4}_{form2}_{variant}[_S]`，`_S` 为闪光。新形态的 showdownId 必须能在 `champions-entity-map.vNN.json` 里解析到 dex/form，否则导入脚本会跳过（不猜文件名）。

其他 UI 图标（都在 `assets/AssetAssistant/syn` 里，用 AssetStudio `--filter-by-name` 过滤后导出）：

| 用途 | 资源名 | 数量 | 说明 |
| --- | --- | --- | --- |
| 道具图标 | `ui_ItemIcon_01_<道具编号4位>` | 178 | 48×48，编号 = item.json 的 id；导入脚本 `tools/item-icons/import_official_item_icons.py` |
| 属性图标 | `ui_TypeIcon_01_<NN>_<英文属性>` | 18 | 64×64 白色蒙版，运行时按属性色 tint |
| 招式分类 | `ui_WazaCategoryIcon_01_01/02/03` | 3 | 物理/特殊/变化，白色蒙版 |
| 属性名文字 | `ui_TypeName_<NN>_<属性>_<语言>` | 18×10 | 语言含 `sch` 简中，112×36 白色字图 |

官方**没有**单招专属图标，也没有特性图标，只有上面这几类。

## 6. 构建、安装、验证

```powershell
$tools = "C:\code-hub\champs-damage-calc\android\.android-tools"
$env:JAVA_HOME = "$tools\jdk-17"
$env:PATH = "$env:JAVA_HOME\bin;" + $env:PATH
$env:GRADLE_USER_HOME = "$tools\gradle-home"
$env:ANDROID_HOME = "$tools\android-sdk"
$env:ANDROID_USER_HOME = "$tools\android-user-home"     # 必须！决定用哪个 debug.keystore
cd C:\code-hub\champs-damage-calc\android\android-app
& "$tools\gradle-9.4.1\bin\gradle.bat" --no-daemon --console=plain :app:assembleDebug
```

```powershell
$adb = "C:\code-hub\champs-damage-calc\android\.android-tools\android-sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
& $adb logcat -c; & $adb shell am start -n com.bark.championsassistant/.MainActivity
& $adb logcat -d | Select-String "FATAL EXCEPTION"
```

回归：

```powershell
cd C:\code-hub\champs-damage-calc\android
node --test tools/android/damage-engine-regression.test.mjs tools/android/battle-overlay-regression.test.mjs tools/android/champions-september-regression.test.mjs tools/team-code-resolver/protocol.test.mjs
```

## 7. 坑表（都实际踩过）

| 现象 | 原因 / 处理 |
| --- | --- |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名不同。必须设 `ANDROID_USER_HOME` 指回 `android\.android-tools\android-user-home`，与设备上已装包一致 |
| 启动弹「16KB 页对齐检查失败」 | `onnxruntime-android 1.20.0` 的 `libonnxruntime4j_jni.so` 只做 4096 对齐。升到 **1.22.0**（so 全部 16384）。`useLegacyPackaging=true` **无效** |
| Gradle wrapper 下载卡死 | `downloads.gradle.org` 会跳 GitHub。改用腾讯镜像 `mirrors.cloud.tencent.com/gradle/gradle-9.4.1-bin.zip`，校验 SHA256 后放进 `~/.gradle/wrapper/dists/` |
| Gradle 报 Java 版本不对 | 系统 `java` 是 JDK 8，必须显式 `JAVA_HOME` 指向 `.android-tools\jdk-17`，并用内置 gradle（非 wrapper） |
| Maven 拉 aar 极慢 | 在 `android-app\settings.gradle.kts` 加阿里云 `google` / `public` 镜像，保留官方源兜底 |
| UnityPy 解 bundle 报 `LZ4BlockError` | Unity6 bundle 用 UnityPy 解不了，换 AssetStudioModCLI（net9） |
| `text_join.json` 里找不到招式说明 | 它不是通用文本表，只是 reward 标题拼接参数。文本见第 4 节 |
| 新招式/道具在引擎里不存在 | 忘了重跑 `prepare-champions-calc.mjs`，`Generations.get(0)` 未刷新 |
| `official-move-import.mjs --diff` 报几百条 PP 差异 | Champions 的 PP 与 Showdown 本就不同，属正常噪声，不加 `--diff` 即可 |
| `sync-*` 报 sha256 不匹配 | 传的不是解密后的 `md_out`，或表被二次编辑过 |
| `adb shell input tap` 报 `SecurityException: INJECT_EVENTS` | Android 17 禁止注入点击，UI 只能人工点验证 |
| 图鉴某特性显示「未提供说明」 | 官方该条目 `ms_lbl_info` 本身为 null；或文本表没跟着更新 |
| 图鉴某只没有日文名 | `species-ja.json` 生成范围没覆盖到（历史坑：只按 presets 的 165 只生成）。按第 9 节用 roster ∪ presets 重跑 |
| 在官方包里找物种名找不到 | 客户端本地本来就没有 `monsname_syn`，名字走服务器。见第 9 节，别再翻 APK |

## 8. 数据口径约定（别弄丢）

- 数值以官方为准；机制沿用上游 smogon，Smogon 侧更新滞后时等它自己跟。
- **数据、文案、图标一律先找官方客户端**，官方缺失时才回退到旧图鉴/第三方，并在代码注释里写明回退原因。旧图鉴（`champions-codex.zh-Hans.json`）只收 164 个道具且编号口径不同，只能当兜底。
- 官方变量威力招式（捏碎 / 绞紧 / 硬压）**不要写死威力**：`RULE_DEFINED_POWER` 里保留 `basePower=null` + `variablePower=true`，上限只记进 `rawPower`。官方文案：捏碎 1～120，绞紧、硬压 1～100。
- 图鉴与计算器的招式排序共用 `MoveSorting.kt` 的 `sortMovesForPicker`：本系优先 → 同属性相邻 → 威力降序 → 名称。改动只改这一处。
- 本地化中文名以客户端官方文本为准（例：Specialty 官方「特级」，不是「特上」）。
- 自用 QA 记录、发布说明不入库（见 `.gitignore` 中「自用文档」段）。

## 9. 物种名的三条链路（中 / 英 / 日）

图鉴详情页头部显示的三行名字，入口都在 `PokedexScreen.kt`（详情页头部，搜索 `jaNameFor` 可定位）：

| 显示 | 代码取值 | 数据来源 | 生成方式 |
| --- | --- | --- | --- |
| 中文名 | `form.species.displayName` | `android\src\data\localization\zh-Hans.json` 的 `species` 段（键 = showdownId） | `tools\localization\sync-zh-hans.mjs`：拉 `42arch/pokemon-dataset-zh` 后叠加 `zh-Hans.overrides.json` 人工校订 |
| 英文名 | `CopyableName(form.species.showdownId)` | 不查表 | 直接显示 showdownId（Showdown 的英文规范名，如 `Perrserker`） |
| 日文名 | `SpeciesLocalization.jaNameFor(context, showdownId)` | `android\src\data\codex\species-ja.json`（打包进 `assets/codex/species-ja.json`） | `tools\codex\build-species-ja.mjs`：PokeAPI 的 `pokemon_species_names.csv`，`local_language_id` 1(ja-hrkt) 优先、11(ja) 兜底 |

三者靠**同一个 showdownId** 关联，取值前统一过 `normalizeShowdownId`（去弯撇号 `’`、去句点空格、压连字符）。所以新增形态时，只要 roster 里的 showdownId 对，三张表都能命中；认不到名字只会是「某张表没这个 key」，不会是串了对象。

### 官方客户端里没有物种名（2026-12-08 查证，别再重复找）

- 语言包 `assets/messagestudio/convertfiles/<lang>/` 每语言固定 **114 张表**：`wazaname`、`tokusei`、`itemname`、`typename`、`zkn_form_syn`、`battle/*` 等，**其中没有 `monsname_syn`**。
- `personal.json` 里物种名只是引用键，不是名字本体：`"ms_name": "monsname_syn", "ms_name_lbl": "MONSNAME_003"`。
- 把 `split_UnityDataAssetPack.apk`（1.09 GB）的日文 `DF` 12 个 bundle 全用 AssetStudio 导了一遍，仍是那 114 张；对全包 2724 个条目逐个解压做二进制搜索「ニャイキング」命中 0；设备 `files/` 里只有 `il2cpp/Metadata/global-metadata.dat` 含 `MONSNAME` 字样（代码键名，非数据）。
- 结论：**物种名文本是运行时从服务器拉的，客户端本地不带全量名表**。所以中文只能靠 42arch 数据集、日文只能靠 PokeAPI（`ja-hrkt` 就是游戏内日文名，ニャイキング / ガラルマッギョ 均一致），不要再指望从 APK 里抠。

### 重新生成日文名

```powershell
cd C:\code-hub\champs-damage-calc\android
node tools/codex/build-species-ja.mjs --offline     # 首次去掉 --offline，走 ghfast.top 镜像把 CSV 拉到 tools\codex\.cache
```

- **id 来源必须是 `champions-roster.v20.json` 的 forms（428）∪ `champions-presets.json` 的 species（165）**。只按 presets 生成会漏掉不在预设里的形态——喵头目 #0863、泥巴鱼就是这么漏了整整一轮。
- 跑完看脚本输出应为「391/391，无未匹配」（391 = roster 形态按 showdownId 归一化去重后的数量）。
- 抽查：`Perrserker → ニャイキング`、`Stunfisk → マッギョ`、`Stunfisk-Galar → ガラルマッギョ`、`Sirfetch’d → ネギガナイト`、`Mr. Rime → バリコオル`。
- 匹配坑：roster 里 `Farfetch’d`、`Sirfetch’d` 带弯撇号，`Mr. Mime`、`Mr. Rime` 带句点+空格，PokeAPI identifier 都没有这些字符，`normalizeId` 要先删撇号再压连字符。
- 打包后核对 APK（别只看源文件）：

```powershell
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::OpenRead("app\build\outputs\apk\release\app-arm64-v8a-release.apk")
$e=$z.Entries | Where-Object { $_.FullName -eq "assets/codex/species-ja.json" }
$t=(New-Object System.IO.StreamReader($e.Open())).ReadToEnd(); $z.Dispose()
($t | ConvertFrom-Json).names.PSObject.Properties.Name.Count     # 应为 391
```

## 10. 版本更新 + 新增宝可梦：要动哪些东西

官方每次放新版本（新宝可梦 / 新形态 / 新招式道具）、或只是图鉴补形态时，按下表逐项过一遍，缺哪项就补哪项。

| # | 要更新的东西 | 数据源 | 命令 / 脚本 | 产出物 |
| --- | --- | --- | --- | --- |
| 1 | 主数据（种族值、属性、招式表、道具、特性、分类） | 设备 `files/MdListMeta` + `files/c/` | 第 1–2 节：`unpack_champions.py` / `decrypt_all.py` | `<unpack>\phone\vNN\md_out\*.json` |
| 2 | 实体映射与 provenance | 上一步 `md_out` | `import-master-data.mjs` | `champions-entity-map.vNN.json`、`champions-master-data.vNN.provenance.json` |
| 3 | 道具 / 招式 / 招式数值 / roster | `md_out` | `sync-champions-items` → `sync-champions-moves` → `official-move-import` → `sync-champions-roster`（顺序不能换） | `champions-items.vNN.json`、`champions-moves.vNN.json`、`champions-roster.vNN.json` |
| 4 | 计算引擎 | 上一步数据 | `prepare-champions-calc.mjs` + `npm run android:assets` | 引擎表 + presets（`champions-presets.json`） |
| 5 | 招式/特性/道具文本（中英） | `UnityDataAssetPack.apk` 的 `33`/`8C` bundle | 第 4 节：AssetStudio 导出 + `extract_official_text.py` | `official-text\{sch,usa}.json` → `build-official-codex.mjs` → `champions-codex.official.json` |
| 6 | **物种名（中）** | `42arch/pokemon-dataset-zh` + 覆盖表 | `node tools/localization/sync-zh-hans.mjs`；新形态再跑 `apply-v20-localization.mjs` | `localization\zh-Hans.json` |
| 7 | **物种名（日）** | PokeAPI CSV（`tools\codex\.cache`） | `node tools/codex/build-species-ja.mjs --offline` | `codex\species-ja.json`（条数 = roster 归一化去重数） |
| 8 | 英文名 | 无 | 无需生成 | 用 showdownId，新增形态只要映射表能解析出 showdownId 即可 |
| 9 | 图标（宝可梦/道具/属性/招式分类） | `ui_PokeIcon_*`、`ui_ItemIcon_01_*`、`ui_TypeIcon_*`、`ui_WazaCategoryIcon_*` | 第 5 节：`import-official-icons.py`、`add-v20-icon-entries.mjs`、`import_official_item_icons.py` | `assets/.../*.png` + sprite-index |
| 10 | 队伍预览特征库 | 图标产物 | `npm run recognition:android:templates` | 识别模板 |
| 11 | 版本号 | 人工 | `node tools/android/set-app-version.mjs` 或在 `android` 目录 `npm run version:set` | `android\package.json` 的 `version` / `androidVersionCode` |

验收口径：`node --test tools/android/*.test.mjs`（见第 6 节回归命令）通过 → 打包 → USB `adb install -r` → 抽查一只新宝可梦的详情页：中文名、日文名、属性、招式列表、道具、特性都对得上。
