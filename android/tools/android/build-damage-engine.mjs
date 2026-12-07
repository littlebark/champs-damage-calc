import {mkdir, readFile} from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {build} from 'esbuild';
import {smogonChampionsFieldAbilityPatchPlugin} from '../../upstream/patch.mjs';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(scriptDir, '..', '..');
const outputDir = path.join(repoRoot, 'android-app', 'app', 'src', 'main', 'assets');
const outputFile = path.join(outputDir, 'damage-engine.js');

// 官方 Master Data 的数值覆盖由 prepare-champions-calc.mjs 注入上游 dist。
// 直接跑本脚本会打出一个缺少官方数值的引擎，所以先确认覆盖标记存在。
const preparedSpecies = path.join(
  repoRoot,
  'external',
  'smogon-damage-calc',
  'calc',
  'dist',
  'data',
  'species.js',
);
const preparedSource = await readFile(preparedSpecies, 'utf8').catch(() => '');
if (!preparedSource.includes('Object.assign(CHAMPIONS')) {
  throw new Error(
    '上游 dist 还没有套用官方数据覆盖，拒绝打包。请先运行 tools/android/prepare-champions-calc.mjs，或直接 node upstream/upgrade.mjs',
  );
}

await mkdir(outputDir, {recursive: true});
await build({
  entryPoints: [path.join(repoRoot, 'src', 'damage', 'androidBridge.ts')],
  outfile: outputFile,
  bundle: true,
  format: 'iife',
  platform: 'browser',
  target: ['chrome109'],
  charset: 'utf8',
  legalComments: 'linked',
  sourcemap: false,
  minify: true,
  logLevel: 'info',
  plugins: [smogonChampionsFieldAbilityPatchPlugin()],
});
