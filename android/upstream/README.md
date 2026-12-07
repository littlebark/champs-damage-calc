# 上游对接（smogon/damage-calc）

本目录是**我们与上游之间唯一的契约层**。上游每三个月跟一次游戏大版本，升级只动这里。

## 文件

| 文件 | 作用 |
| --- | --- |
| `smogon.lock.json` | 唯一真相：上游提交、版本、日期、补丁修订号、引擎名 |
| `patch.mjs` | 构建期对上游 `champions.js` / `field.js` 的正则补丁（锚点失配会直接让构建失败） |
| `engine-version.mjs` | 版本串生成 + 生成文件模板 |
| `upgrade.mjs` | 一条命令完成：切提交 → 编译 → 重建引擎 → 校验锚点 → 跑回归 |

## 日常升级（上游发版后）

1. 改 `smogon.lock.json` 的 `commit`（或直接用参数，脚本会回写 lock）
2. 跑升级：

```powershell
node upstream/upgrade.mjs                      # 用 lock 里的提交
node upstream/upgrade.mjs --commit <sha>       # 指定提交，自动回写 lock
node upstream/upgrade.mjs --skip-tests         # 只重建产物
node upstream/upgrade.mjs --check              # 只校验一致性，不改任何东西
```

3. 看输出。三种结果：
   - **补丁锚点失配** → 报 `anchor is missing: <名字>`，去 `patch.mjs` 对齐新代码（见下）
   - **回归红** → 先判断是上游改对了（改断言）还是我们丢了补丁（补 patch.mjs）
   - **全绿** → 提交 lock + 生成文件 + bundle + notices

4. 提交时这几个文件一定会一起变：
   `upstream/smogon.lock.json`、`src/damage/engineVersion.generated.ts`、
   `android-app/app/src/main/assets/damage-engine.js`、`THIRD_PARTY_NOTICES.md`

## 补丁怎么维护

上游改机制时会重写 `champions.js`，我们的 15 个锚点就会失配。判断标准只有一条：

- **上游已经实现了** → 从 `patch.mjs` 删掉这段，绝不重复计算（重复会让加成翻倍）
- **上游还没做，但我们要** → 重新对齐锚点，锚点尽量选短且唯一的字符串
- 顺手记一句注释说明为什么需要这段、上游什么版本可能接管

2026-12 这次（M-D / 0.12.0）下线了 5 段：朋克摇滚三处、钢之意志自身加成、气球地面免疫、通用属性宝石。

## 适配层在哪

补丁之外，真正翻译请求的代码在 `src/damage/`，**不放在本目录**，因为和业务强耦合：

- `types.ts`：我们自己定义的请求契约（上游怎么改都不影响）
- `smogonDamageEngine.ts`：翻译成上游的 `Pokemon` / `Move` / `Field`
- `androidBridge.ts`：给 WebView 暴露的两个函数

上游公开 API 变动时只改 `smogonDamageEngine.ts`。已知的一次：0.12.0 把 Move 选项 `species` 改名 `overrideMove`。

## 数据分工

上游给**公式与机制**，官方 Master Data 给**数值**。
`tools/android/prepare-champions-calc.mjs` 在编译后用官方数据覆盖 `dist/data` 的种族值、威力、属性、特性池，所以上游的数值改动基本不影响我们，受影响的只有 `flags`（sound / bite / slicing / punch 等判定）和机制代码。

## 首次获取

```powershell
git clone https://ghfast.top/https://github.com/smogon/damage-calc.git android/external/smogon-damage-calc
git -C android/external/smogon-damage-calc checkout <lock.commit>
cd android/external/smogon-damage-calc/calc && npm install --registry=https://registry.npmmirror.com
```

`npm install` 的 postinstall 可能失败，不影响使用：`upgrade.mjs` 自己调用 `node_modules/typescript/bin/tsc`。
本地备份：`C:\code-hub\backups\` 下有对应版本的 git bundle。