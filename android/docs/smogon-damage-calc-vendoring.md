# smogon-damage-calc 外部源码

本文只保留"为什么这么接入"，**具体操作与最新提交请看 [`upstream/README.md`](../upstream/README.md) 与 [`upstream/smogon.lock.json`](../upstream/smogon.lock.json)**，那两处由脚本维护，不会像本文一样过期。

## 是什么

`android/external/smogon-damage-calc` 是伤害计算器的上游源码，**只在构建时使用**：
`tools/android/prepare-champions-calc.mjs` 把它 `tsc` 编译成 `dist/`，并用官方客户端数据覆盖数值，
再与适配层一起打进 `android-app/app/src/main/assets/damage-engine.js`。App 运行时完全离线。

该目录**不入库**（不在 `.gitmodules`，也没有被主仓库跟踪），每台构建机需自行获取；
锁定提交记录在 `upstream/smogon.lock.json`。

## 谁改什么

| 关注点 | 位置 |
| --- | --- |
| 锁定提交、上游版本、补丁修订号 | `upstream/smogon.lock.json` |
| 构建期补丁（Champions 机制差异） | `upstream/patch.mjs` |
| 升级流程 | `upstream/upgrade.mjs` |
| 请求翻译适配 | `src/damage/*.ts` |
| 官方数值覆盖 | `tools/android/prepare-champions-calc.mjs` |
| 引擎版本串（自动生成，勿手改） | `src/damage/engineVersion.generated.ts` |

## 为什么不内化

- 上游维护 Champions 的规则差异（特性、道具、特殊招式），并随游戏版本跟进
- 我们有一层更权威的覆盖：`tools/champions-data.mjs` 用客户端 `waza` 表覆盖招式数值、用 `personal` 覆盖种族值与属性
- 内化后要自己追全部机制，收益只是省一次 clone

分工：**上游提供公式与机制，官方 Master Data 提供数值**。

## 我们对上游做过的改动

上游源码目录保持原样，不改一行。所有 Champions 差异都在构建期由 `upstream/patch.mjs` 注入
（esbuild 插件在读取 `dist/mechanics/champions.js` 与 `dist/field.js` 时改写，锚点失配会让构建直接失败）。