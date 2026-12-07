import fs from 'node:fs/promises';
import {existsSync} from 'node:fs';
import path from 'node:path';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {
  LOCK_PATH,
  GENERATED_VERSION_PATH,
  readLock,
  engineVersionFor,
  renderGeneratedModule,
} from './engine-version.mjs';

const upstreamDir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(upstreamDir, '..');
const repo = path.join(root, 'external', 'smogon-damage-calc');
const noticesPath = path.join(root, 'THIRD_PARTY_NOTICES.md');
const PATCH_PATH = path.join(upstreamDir, 'patch.mjs');

function git(args, options = {}) {
  return execFileSync('git', args, {cwd: repo, encoding: 'utf8', ...options}).trim();
}

function run(label, args) {
  console.log(`\n== ${label}\n$ ${path.basename(args[0])} ${args.slice(1).join(' ')}`);
  execFileSync(args[0], args.slice(1), {cwd: root, stdio: 'inherit'});
}

function parseArgs(argv) {
  const options = {commit: undefined, tests: true, checkOnly: false};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--commit') options.commit = argv[++i];
    else if (arg === '--skip-tests') options.tests = false;
    else if (arg === '--check') options.checkOnly = true;
    else if (arg === '--help' || arg === '-h') {
      console.log(`用法: node upstream/upgrade.mjs [选项]

  --commit <sha>   切到指定上游提交（同时改写上游 lock 文件）
  --skip-tests     只做编译与打包，不跑回归
  --check          只校验 lock、已编引擎与上游提交是否一致，不做任何改动`);
      process.exit(0);
    } else {
      throw new Error(`未知参数: ${arg}`);
    }
  }
  return options;
}

async function ensureCheckout(lock, target) {
  if (!existsSync(path.join(repo, '.git'))) {
    throw new Error(
      [
        `找不到上游仓库: ${path.relative(root, repo)}`,
        '首次获取:',
        `  git clone ${lock.mirror} ${path.relative(root, repo)}`,
        `  git -C ${path.relative(root, repo)} checkout ${target}`,
      ].join('\n'),
    );
  }
  const head = git(['rev-parse', 'HEAD']);
  if (head === target) return {head, fetched: false};

  const hasCommit = () => {
    try {
      git(['cat-file', '-e', `${target}^{commit}`]);
      return true;
    } catch {
      return false;
    }
  };
  const dirty = git(['status', '--short']);
  if (dirty) {
    throw new Error(`上游仓库有本地改动，拒绝切换提交:\n${dirty}`);
  }

  let fetched = false;
  if (!hasCommit()) {
    for (const remote of ['origin', lock.mirror]) {
      try {
        console.log(`获取上游提交（${remote}）…`);
        if (remote === 'origin') git(['fetch', 'origin', '--tags']);
        else git(['fetch', remote, 'master']);
        fetched = true;
        if (hasCommit()) break;
      } catch (error) {
        console.warn(`  失败: ${String(error.message || error).split('\n')[0]}`);
      }
    }
  }
  if (!hasCommit()) {
    throw new Error(`本地没有提交 ${target}，且拉取失败。请检查网络后重试。`);
  }
  git(['checkout', '--detach', target], {stdio: 'inherit'});
  const newHead = git(['rev-parse', 'HEAD']);
  if (newHead !== target) throw new Error(`切换后 HEAD=${newHead}，与目标 ${target} 不符`);
  return {head: newHead, fetched};
}

function describeCommit(commit) {
  const [date, subject] = git(['log', '-1', '--format=%ad|%s', '--date=short', commit]).split('|');
  return {commitDate: date, commitSubject: subject};
}

async function readUpstreamVersion() {
  const manifest = JSON.parse(await fs.readFile(path.join(repo, 'calc', 'package.json'), 'utf8'));
  return manifest.version;
}

async function syncLock(lock, head) {
  const {commitDate, commitSubject} = describeCommit(head);
  const upstreamVersion = await readUpstreamVersion();
  const next = {
    ...lock,
    commit: head,
    shortCommit: head.slice(0, 7),
    upstreamVersion,
    commitDate,
    commitSubject,
  };
  const changed =
    next.commit !== lock.commit ||
    next.upstreamVersion !== lock.upstreamVersion ||
    next.commitDate !== lock.commitDate;
  if (changed) {
    await fs.writeFile(LOCK_PATH, `${JSON.stringify(next, null, 2)}\n`);
  }
  return {lock: next, changed};
}

async function syncGeneratedVersion(lock) {
  const version = engineVersionFor(lock);
  const rendered = renderGeneratedModule(version);
  const current = existsSync(GENERATED_VERSION_PATH)
    ? await fs.readFile(GENERATED_VERSION_PATH, 'utf8')
    : '';
  if (current !== rendered) {
    await fs.writeFile(GENERATED_VERSION_PATH, rendered);
    console.log(`已写入引擎版本: ${version}`);
  }
  return version;
}

async function syncNotices(lock, version) {
  const notices = await fs.readFile(noticesPath, 'utf8');
  const pinned = `- Pinned revision: \`${lock.commit}\``;
  const versionLine = `- 打包引擎版本串: \`${version}\``;
  let next = notices.replace(/^- Pinned revision: `[0-9a-f]+`$/m, pinned);
  if (/^- 打包引擎版本串: `[^`]*`$/m.test(next)) {
    next = next.replace(/^- 打包引擎版本串: `[^`]*`$/m, versionLine);
  }
  if (next !== notices) {
    await fs.writeFile(noticesPath, next);
    console.log('已同步 THIRD_PARTY_NOTICES.md 的 Pin 提交与引擎版本');
  }
  if (!next.includes(pinned)) {
    throw new Error('THIRD_PARTY_NOTICES.md 里找不到可更新的 Pinned revision 行');
  }
}

async function patchStepCount() {
  const source = await fs.readFile(PATCH_PATH, 'utf8');
  return (source.match(/replaceExactlyOnce\(/g) || []).length - 1; // 减去函数定义
}

async function assertConsistent(lock, head) {
  const version = engineVersionFor(lock);
  const problems = [];
  if (head !== lock.commit) {
    problems.push(`上游 HEAD=${head.slice(0, 7)}，lock 记录=${lock.shortCommit}`);
  }
  const generated = existsSync(GENERATED_VERSION_PATH)
    ? await fs.readFile(GENERATED_VERSION_PATH, 'utf8')
    : '';
  if (!generated.includes(version)) {
    problems.push(`src/damage/engineVersion.generated.ts 未包含 ${version}`);
  }
  const bundlePath = path.join(root, 'android-app', 'app', 'src', 'main', 'assets', 'damage-engine.js');
  if (existsSync(bundlePath)) {
    const bundle = await fs.readFile(bundlePath, 'utf8');
    if (!bundle.includes(version)) {
      problems.push('assets/damage-engine.js 尚未按当前版本重建');
    }
  }
  if (problems.length) {
    throw new Error(`上游一致性校验失败:\n  - ${problems.join('\n  - ')}\n修复: node upstream/upgrade.mjs`);
  }
  console.log(`一致性校验通过: ${version}`);
}

const options = parseArgs(process.argv.slice(2));
const lock = await readLock();
const target = options.commit || lock.commit;

if (options.checkOnly) {
  const head = existsSync(path.join(repo, '.git')) ? git(['rev-parse', 'HEAD']) : '(缺失)';
  await assertConsistent(lock, head);
  process.exit(0);
}

console.log(`上游仓库: ${lock.repository}`);
console.log(`目标提交: ${target}`);

const {head} = await ensureCheckout(lock, target);
const synced = await syncLock(lock, head);
const version = await syncGeneratedVersion(synced.lock);

run('编译上游 calc + 用官方客户端数据覆盖', [process.execPath, path.join(root, 'tools', 'android', 'prepare-champions-calc.mjs')]);
run('打包伤害引擎（含 Champions 补丁，锚点失配会直接失败）', [
  process.execPath,
  path.join(root, 'tools', 'android', 'build-damage-engine.mjs'),
]);
await syncNotices(synced.lock, version);

if (!synced.changed) {
  console.log('\nlock 无变化（同一提交），仅重建产物。');
}

if (options.tests) {
  // 只跑与引擎直接相关的回归；数据管线那两套另有既有失败，交给 npm test 处理。
  run('引擎回归测试', [
    process.execPath,
    '--test',
    'tools/android/damage-engine-regression.test.mjs',
  ]);
}

const steps = await patchStepCount();
console.log(`\n完成。引擎版本 ${version}（补丁步骤 ${steps} 处，锚点校验通过）`);
console.log('下一步: npm run check:licenses && npm run android:assemble-release-arm64');