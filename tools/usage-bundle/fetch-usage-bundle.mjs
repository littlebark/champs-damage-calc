#!/usr/bin/env node
/**
 * 把 championsbattledata.com 的历史赛季数据抓下来，压成 App 内置的离线包。
 *
 * 为什么要有这个脚本：该域名在国内网络下 TLS 一定被重置，公共中转也常被人机验证拦住，
 * 而历史赛季数据已经定型、不会再变，所以干脆在能取到的时候抓一次，打进 APK。
 * 抓完的结果放在 android/android-app/app/src/main/assets/usage/ 下，App 优先读它。
 *
 * 用法：
 *   node tools/usage-bundle/fetch-usage-bundle.mjs            # 抓 + 打包
 *   node tools/usage-bundle/fetch-usage-bundle.mjs --build    # 只用已抓的原始文件重新打包
 *   node tools/usage-bundle/fetch-usage-bundle.mjs --season M3 --format Singles
 *
 * 原始响应按 <format>-<season>/<showdownId>.json 落盘，中断后重跑会跳过已抓的。
 */
import { mkdir, readdir, readFile, writeFile, stat } from 'node:fs/promises'
import { existsSync } from 'node:fs'
import path from 'node:path'
import zlib from 'node:zlib'

const REPO = 'C:/code-hub/champs-damage-calc'
const RAW_DIR = path.join(REPO, 'android', '.usage-bundle-raw')
const ASSET_DIR = path.join(
  REPO,
  'android',
  'android-app',
  'app',
  'src',
  'main',
  'assets',
  'usage',
)
const BASE = 'https://championsbattledata.com'
const UA = 'champions-assistant-android'
const CONCURRENCY = 5

const args = process.argv.slice(2)
const buildOnly = args.includes('--build')
const rankingsOnly = args.includes('--rankings-only')
const onlySeason = valueOf('--season')
const onlyFormat = valueOf('--format')

function valueOf(flag) {
  const i = args.indexOf(flag)
  return i >= 0 ? args[i + 1] : null
}

const SEASONS = ['M1', 'M2', 'M3', 'M4', 'M5', 'M6', 'M7', 'M8', 'M9']
const FORMATS = ['Singles', 'Doubles']

function relayUrl(apiUrl) {
  const encoded = encodeURIComponent(apiUrl).replace(/%20/g, '%20')
  return `https://www.w3.org/services/html2txt?url=${encoded}&noinlinerefs=on`
}

function unwrap(text) {
  const joined = text.replace(/\r/g, '').replace(/\n\s*/g, '').trim()
  const start = joined.indexOf('{')
  const end = joined.lastIndexOf('}')
  return start >= 0 && end > start ? joined.slice(start, end + 1) : joined
}

/**
 * 一定要用 curl 发请求：Node 自带 fetch 的 TLS/HTTP2 指纹会被 w3 的 Cloudflare 判成人机，
 * 直接返回挑战页；curl 的指纹则放行。
 */
async function curlText(url) {
  const { execFile } = await import('node:child_process')
  return new Promise((resolve, reject) => {
    execFile(
      'curl.exe',
      ['-sS', '--max-time', '30', '-A', UA, '-w', '\n%{http_code}', url],
      { maxBuffer: 64 * 1024 * 1024, windowsHide: true },
      (error, stdout) => {
        if (error) return reject(new Error(`curl-failed`))
        const cut = stdout.lastIndexOf('\n')
        const body = stdout.slice(0, cut)
        const code = Number(stdout.slice(cut + 1).trim())
        resolve({ code, body })
      },
    )
  })
}

async function getJson(apiUrl, attempt = 1) {
  const { code, body } = await curlText(relayUrl(apiUrl))
  if (code === 404) throw new Error('http-404')
  if (code !== 200) {
    if (body.includes('Just a moment') || body.includes('Enable JavaScript')) {
      throw new Error('cloudflare-challenge')
    }
    throw new Error(`http-${code}`)
  }
  const json = unwrap(body)
  if (json.includes('Just a moment') || !json.startsWith('{')) {
    throw new Error(json.includes('Just a moment') ? 'cloudflare-challenge' : 'not-json')
  }
  JSON.parse(json) // 提前校验，坏数据不要落盘
  return json
}

async function getJsonWithRetry(apiUrl, label) {
  let lastError
  for (let attempt = 1; attempt <= 4; attempt++) {
    try {
      return await getJson(apiUrl)
    } catch (error) {
      lastError = error
      if (error.message === 'http-404') return null
      await new Promise((r) => setTimeout(r, 600 * attempt))
    }
  }
  console.warn(`  放弃 ${label}: ${lastError?.message}`)
  return null
}

/** 只抓排行榜：请求少，但 w3 会限流，所以按「轮」推进——每轮把缺的各试一次，然后歇 5 分钟再来。 */
async function fetchRankingsPasses() {
  for (let pass = 1; pass <= 24; pass++) {
    let missing = 0
    for (const format of formats) {
      for (const season of seasons) {
        const file = path.join(RAW_DIR, `rankings-${format}-${season}.json`)
        if (existsSync(file)) continue
        missing++
        const text = await getJsonWithRetry(`${BASE}/api/rankings?format=${format}&season=${season}`, `${format} ${season}`)
        if (text) {
          await mkdir(RAW_DIR, { recursive: true })
          await writeFile(file, text)
          console.log(`✓ ${format} ${season}`)
        }
        await new Promise((r) => setTimeout(r, 8000))
      }
    }
    if (!missing) {
      console.log('排行榜齐了')
      return
    }
    console.log(`第 ${pass} 轮结束，还缺 ${missing} 个，歇 5 分钟`)
    await new Promise((r) => setTimeout(r, 300_000))
  }
}

async function pool(items, worker, limit = CONCURRENCY) {
  let index = 0
  let done = 0
  const runners = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (index < items.length) {
      const current = items[index++]
      await worker(current)
      done++
      if (done % 25 === 0) process.stdout.write(`  ${done}/${items.length}\n`)
    }
  })
  await Promise.all(runners)
}

async function fetchOne(format, season) {
  const dir = path.join(RAW_DIR, `${format}-${season}`)
  await mkdir(dir, { recursive: true })

  const rankingsFile = path.join(RAW_DIR, `rankings-${format}-${season}.json`)
  let rankingsText
  if (existsSync(rankingsFile)) {
    rankingsText = await readFile(rankingsFile, 'utf8')
  } else {
    rankingsText = await getJsonWithRetry(`${BASE}/api/rankings?format=${format}&season=${season}`, `${format} ${season} rankings`)
    if (!rankingsText) throw new Error(`${format} ${season} 排行取不到`)
    await writeFile(rankingsFile, rankingsText)
  }
  const rankings = JSON.parse(rankingsText)
  const ids = (rankings.rankings ?? []).map((r) => r.showdownId).filter(Boolean)
  console.log(`${format} ${season}: 排行 ${rankings.rankings?.length ?? 0} 只`)
  if (rankingsOnly) return

  await pool(ids, async (id) => {
    const file = path.join(dir, `${id}.json`)
    if (existsSync(file)) return
    const text = await getJsonWithRetry(`${BASE}/api/battle/${format}/${id}?season=${season}`, `${format} ${season} ${id}`)
    if (text) await writeFile(file, text)
    else await writeFile(file, '') // 记一个空文件，避免重跑反复卡同一只
  })
}

function compactRow(row) {
  const item = [row.category, row.rank ?? 0, row.name ?? '', row.percentage_value ?? null, row.stat_up ?? '', row.stat_down ?? '']
  if (row.category === 'stat_points') {
    item.push([
      row.hp_points ?? 0,
      row.attack_points ?? 0,
      row.defense_points ?? 0,
      row.sp_atk_points ?? 0,
      row.sp_def_points ?? 0,
      row.speed_points ?? 0,
    ])
  }
  return item
}

async function buildOne(format, season) {
  const rankingsFile = path.join(RAW_DIR, `rankings-${format}-${season}.json`)
  if (!existsSync(rankingsFile)) return null
  const rankings = JSON.parse(await readFile(rankingsFile, 'utf8'))
  const dir = path.join(RAW_DIR, `${format}-${season}`)
  const files = existsSync(dir) ? await readdir(dir) : []

  const details = {}
  let dates = new Set()
  for (const file of files) {
    if (!file.endsWith('.json')) continue
    const id = file.slice(0, -5)
    const size = (await stat(path.join(dir, file))).size
    if (!size) continue
    const detail = JSON.parse(await readFile(path.join(dir, file), 'utf8'))
    const rows = (detail.rows ?? []).map(compactRow)
    if (!rows.length) continue
    if (detail.date) dates.add(detail.date)
    details[id] = { d: detail.date ?? '', r: rows }
  }

  const payload = {
    season,
    format,
    generatedAt: rankings.generatedAt ?? '',
    date: [...dates].sort().pop() ?? '',
    entries: (rankings.rankings ?? []).map((r) => ({
      position: r.position,
      name: r.name,
      showdownId: r.showdownId,
    })),
    details,
  }
  await mkdir(ASSET_DIR, { recursive: true })
  const target = path.join(ASSET_DIR, `${season.toLowerCase()}-${format.toLowerCase()}.json.gz`)
  const gz = zlib.gzipSync(Buffer.from(JSON.stringify(payload)), { level: 9 })
  await writeFile(target, gz)
  const kb = (gz.length / 1024).toFixed(0)
  console.log(`打包 ${path.basename(target)}  ${Object.keys(details).length} 只 / ${kb} KB`)
  return target
}

const seasons = onlySeason ? [onlySeason] : SEASONS
const formats = onlyFormat ? [onlyFormat] : FORMATS

if (rankingsOnly) {
  await fetchRankingsPasses()
} else if (!buildOnly) {
  for (const format of formats) {
    for (const season of seasons) {
      console.log(`抓 ${format} ${season}`)
      await fetchOne(format, season)
    }
  }
}

for (const format of formats) {
  for (const season of seasons) {
    await buildOne(format, season)
  }
}
console.log('完成')