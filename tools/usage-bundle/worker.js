/**
 * championsbattledata 中转 Worker。
 *
 * 用途：把 https://championsbattledata.com/... 的公开 JSON 转一手给 App / 脚本用。
 * 国内网络直连该站 TLS 会被重置，公共中转（w3 / jina / allorigins…）都不稳定，
 * 所以自己挂一个最省心：Cloudflare Workers 免费额度每天 10 万次请求，够用。
 *
 * 部署（不用服务器，5 分钟）：
 *   1. 打开 https://dash.cloudflare.com → 注册/登录（免费）
 *   2. 左侧 Workers & Pages → Create → Worker → 起个名字（比如 poke-usage）
 *   3. 把本文件内容整段粘进编辑器，Deploy
 *   4. 拿到形如 https://poke-usage.你的账号.workers.dev 的地址
 *
 * 用法：把 API 地址整段编码后拼在后面
 *   https://poke-usage.你的账号.workers.dev/?url=https%3A%2F%2Fchampionsbattledata.com%2Fapi%2Frankings%3Fformat%3DSingles
 *   （或直接把原始地址放在 ?url= 后面不编码也能用）
 *
 * 已经带了 1 小时的边缘缓存，历史赛季这种定型数据基本不会重复回源。
 */
export default {
  async fetch(request) {
    const url = new URL(request.url)
    const target = url.searchParams.get('url')
    if (!target) {
      return new Response('usage: /?url=<encoded championsbattledata url>', { status: 400 })
    }
    if (!/^https:\/\/championsbattledata\.com\//.test(target)) {
      return new Response('only championsbattledata.com is allowed', { status: 403 })
    }

    const cache = caches.default
    const cacheKey = new Request(target, { method: 'GET' })
    const hit = await cache.match(cacheKey)
    if (hit) return hit

    const upstream = await fetch(target, {
      headers: {
        'User-Agent': 'champions-assistant-android',
        Accept: 'application/json',
      },
      cf: { cacheTtl: 3600, cacheEverything: true },
    })
    const body = await upstream.text()

    const response = new Response(body, {
      status: upstream.status,
      headers: {
        'content-type': 'application/json; charset=utf-8',
        'access-control-allow-origin': '*',
        'cache-control': 'public, max-age=3600',
      },
    })
    if (upstream.ok) {
      await cache.put(cacheKey, response.clone())
    }
    return response
  },
}