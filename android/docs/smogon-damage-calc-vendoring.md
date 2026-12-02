# smogon-damage-calc 外部源码：来源、备份与更新

## 是什么

`android/external/smogon-damage-calc` 是伤害计算器的上游源码，**只在构建时使用**：
`tools/android/prepare-champions-calc.mjs` 会把它 `tsc` 编译成 `dist/`，再与宝可梦数据一起
打进 `damage-engine.js`。App 运行时完全离线，不依赖这个目录。

该目录**不入库**（不在 `.gitmodules`，也不被 `.gitignore` 之外的东西引用），每台构建机需自行获取。

## 来源

- 仓库：`https://github.com/smogon/damage-calc`
- 当前锁定提交：`111407c919c2c886688db704ae97376e768b72e4`
- 提交日期：2026-09-08
- 提交标题：`Champions: Add new megas (#855)`

## 本地备份

- `C:\code-hub\backups\smogon-damage-calc-111407c.bundle`（29.1 MB，含 22 个 ref，`git bundle verify` 通过）

恢复方式：

```
git clone C:\code-hub\backups\smogon-damage-calc-111407c.bundle android/external/smogon-damage-calc
```

## 首次获取 / 重新拉取

GitHub 直连在本机经常被重置，按顺序尝试：

```
git clone https://ghfast.top/https://github.com/smogon/damage-calc.git android/external/smogon-damage-calc
git -C android/external/smogon-damage-calc checkout 111407c919c2c886688db704ae97376e768b72e4
cd android/external/smogon-damage-calc/calc && npm install --registry=https://registry.npmmirror.com
```

注意 `npm install` 的 postinstall 里 `npm run build` 可能失败，但不影响使用——
`prepare-champions-calc.mjs` 自己会调用 `node_modules/typescript/bin/tsc -p calc`。

## 更新流程

上游一旦跟进新版 Champions：

1. `git fetch` 后看 `calc/src/data/` 与 mod 目录的 Champions 相关提交
2. 记录新提交哈希，替换 `prepare-champions-calc` 里隐含的版本假设（若有）
3. 重新跑 `npm run android:assets` + 三个回归测试
4. 更新本文档的“当前锁定提交”
5. 重新生成 bundle 备份

## 是否内化

**不建议内化。** 理由：

- 上游维护了 Champions 的规则差异（能力、道具、特殊招式逻辑），并随游戏版本跟进
- 我们已经有一层更权威的覆盖：`champions-data.mjs` 用客户端 `waza` 表的官方数值
  覆盖 `mod.Moves`，用 `personal` 覆盖种族值与属性
- 内化后要自己追全部数值和逻辑，收益只是省一次 clone，成本是长期跟进

当前分工是：**上游提供公式与招式机制，官方 md 表提供数值**。这是成本最低的组合。

## 我们对其做过的改动

无。`android/external/smogon-damage-calc` 保持上游原样（只在构建时生成 `dist/`，已被忽略）。
所有 Champions 专属数据都在 `android/src/data/damage/` 与 `android/tools/champions-data.mjs` 里。
