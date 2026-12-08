package com.bark.championsassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream

data class UsageRankEntry(
    val position: Int,
    val name: String,
    val showdownId: String,
)

data class UsageBoard(
    val format: String,
    val season: String,
    val seasons: List<String>,
    val generatedAt: String,
    val fetchedAt: Long,
    val entries: List<UsageRankEntry>,
    val viaRelay: Boolean = false,
    val offline: Boolean = false,
)

/** 一只宝可梦的详细使用数据里的一行。category 分 move / held_item / ability / stat_alignment / teammate / stat_points。 */
data class UsageDetailRow(
    val category: String,
    val rank: Int,
    val name: String,
    val percentage: Double?,
    val statUp: String = "",
    val statDown: String = "",
    val points: List<Int> = emptyList(),
)

data class UsageDetail(
    val showdownId: String,
    val format: String,
    val season: String,
    val generatedAt: String,
    val fetchedAt: Long,
    val rows: List<UsageDetailRow>,
    val viaRelay: Boolean = false,
    val offline: Boolean = false,
) {
    fun rowsOf(category: String): List<UsageDetailRow> =
        rows.filter { it.category == category }.sortedBy { it.rank }
}

/**
 * 宝可梦使用排行与单只使用数据（游戏内对战数据）。
 *
 * 数据来自 championsbattledata.com 的公开接口：
 *  - `/api/rankings?format=&season=` 物种名次榜，响应里带可选赛季列表；
 *  - `/api/battle/<Format>/<showdownId>?season=` 单只的招式、道具、特性、性格、队友、加点。
 * 接口没有使用率百分比以外的推断字段，名次就是游戏内排名。
 *
 * 缓存策略：
 *  - 当前赛季是活的，一天更一次，所以「当天有效」——同一天内只读本地文件；
 *  - 历史赛季已经定型，首次拉下来就长期留用，不再自动刷新（手动刷新才会重取）；
 *  - 排行按「格式+赛季」、详情按「格式+赛季+物种」分别存文件，互不覆盖。
 *
 * 直连被网络阻断（国内线路对该域名常见 TLS 重置）时，自动退到公共文本中转取同一份 JSON。
 */
/** 一个文本中转：给原始 API 地址和 URL 编码后的地址，返回可请求的中转地址。 */
private class Relay(val name: String, val url: (api: String, encoded: String) -> String)

class UsageRepository(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.filesDir, "usage")
    private val bundles = HashMap<String, JSONObject?>()

    /** 可选赛季（来自排行响应），没缓存过就只有当前赛季。 */
    fun seasons(format: String): List<String> =
        (bundleSeasons() + cached(format, CURRENT_SEASON)?.seasons.orEmpty())
            .distinct()
            .ifEmpty { listOf(CURRENT_SEASON) }

    fun cached(format: String, season: String = CURRENT_SEASON): UsageBoard? =
        runCatching { readRankingsCache(format, season) }.getOrNull()

    fun load(format: String, season: String = CURRENT_SEASON, force: Boolean = false): UsageBoard {
        val bundled = if (season == CURRENT_SEASON) null else bundleBoard(format, season)
        if (!force && bundled != null) return bundled
        val cache = cached(format, season)
        if (!force && cache != null && fresh(season, cache.fetchedAt)) return cache
        return try {
            fetchRankings(format, season).also { board -> runCatching { writeRankingsCache(board) } }
        } catch (error: Exception) {
            bundled ?: cache ?: throw error
        }
    }

    fun cachedDetail(format: String, season: String, showdownId: String): UsageDetail? =
        runCatching { readDetailCache(format, season, showdownId) }.getOrNull()

    fun loadDetail(
        format: String,
        season: String,
        showdownId: String,
        force: Boolean = false,
    ): UsageDetail {
        val bundled = if (season == CURRENT_SEASON) null else bundleDetail(format, season, showdownId)
        if (!force && bundled != null) return bundled
        val cache = cachedDetail(format, season, showdownId)
        if (!force && cache != null && fresh(season, cache.fetchedAt)) return cache
        return try {
            fetchDetail(format, season, showdownId)
                .also { detail -> runCatching { writeDetailCache(detail) } }
        } catch (error: Exception) {
            bundled ?: cache ?: throw error
        }
    }

    // ---- 内置离线包（历史赛季已定型，打包进 assets/usage/<season>-<format>.json.gz） ----

    private fun bundleSeasons(): List<String> =
        runCatching { appContext.assets.list(BUNDLE_DIR)?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .mapNotNull { it.substringBefore('-').takeIf(String::isNotBlank) }
            .filter { it.startsWith("m", ignoreCase = true) }
            .map { it.uppercase() }

    private fun bundleFile(season: String, format: String) =
        "${BUNDLE_DIR}/${season.lowercase()}-${format.lowercase()}.json.gz"

    private fun bundle(season: String, format: String): JSONObject? {
        val key = "${season.lowercase()}-${format.lowercase()}"
        if (bundles.containsKey(key)) return bundles[key]
        val json = runCatching {
            GZIPInputStream(appContext.assets.open(bundleFile(season, format))).use { input ->
                JSONObject(input.bufferedReader().readText())
            }
        }.getOrNull()
        bundles[key] = json
        return json
    }

    private fun bundleBoard(format: String, season: String): UsageBoard? {
        val root = bundle(season, format) ?: return null
        val rows = root.optJSONArray("entries") ?: return null
        val entries = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val id = row.optString("showdownId")
                if (id.isBlank()) continue
                add(
                    UsageRankEntry(
                        position = row.optInt("position", index + 1),
                        name = row.optString("name").ifBlank { id },
                        showdownId = id,
                    ),
                )
            }
        }
        if (entries.isEmpty()) return null
        return UsageBoard(
            format = root.optString("format").ifBlank { format },
            season = season,
            seasons = seasons(format),
            generatedAt = root.optString("generatedAt"),
            fetchedAt = 0L,
            entries = entries,
            offline = true,
        )
    }

    private fun bundleDetail(format: String, season: String, showdownId: String): UsageDetail? {
        val root = bundle(season, format) ?: return null
        val details = root.optJSONObject("details") ?: return null
        val one = details.optJSONObject(normalizeShowdownId(showdownId)) ?: return null
        val rows = one.optJSONArray("rows") ?: return null
        val parsed = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONArray(index) ?: continue
                val category = row.optString(0)
                if (category.isBlank()) continue
                val points = row.optJSONArray(6)?.let { array ->
                    (0 until array.length()).map { array.optInt(it) }
                }.orEmpty()
                add(
                    UsageDetailRow(
                        category = category,
                        rank = row.optInt(1, index + 1),
                        name = row.optString(2),
                        percentage = if (row.isNull(3)) null else row.optDouble(3),
                        statUp = row.optString(4),
                        statDown = row.optString(5),
                        points = points,
                    ),
                )
            }
        }
        if (parsed.isEmpty()) return null
        return UsageDetail(
            showdownId = normalizeShowdownId(showdownId),
            format = format,
            season = season,
            generatedAt = one.optString("d"),
            fetchedAt = 0L,
            rows = parsed,
            offline = true,
        )
    }

    // ---- 网络 ----

    private fun fetchRankings(format: String, season: String): UsageBoard {
        val api = "$BASE_URL/api/rankings?format=$format" + seasonParam(season)
        return parseRankings(fetchText(api), format)
    }

    private fun fetchDetail(format: String, season: String, showdownId: String): UsageDetail {
        // 注意这里是 "?" 而不是 "&"：这个接口只有 season 一个查询参数，拼成 &season= 会变成路径的一部分，
        // 服务端就当没有这个人，回一句 Pokemon not found，界面上表现为「没有数据」。
        val api = "$BASE_URL/api/battle/$format/$showdownId" +
            if (season.isBlank() || season == CURRENT_SEASON) "" else "?season=${URLEncoder.encode(season, "UTF-8")}"
        return parseDetail(fetchText(api), format, season, showdownId)
    }

    private fun seasonParam(season: String): String =
        if (season.isBlank() || season == CURRENT_SEASON) "" else "&season=${URLEncoder.encode(season, "UTF-8")}"

    /** 先直连，失败再按顺序试几个文本中转；每家返回格式不同，统一走 unwrapRelayed 兜一遍。 */
    private fun fetchText(apiUrl: String): String {
        val direct = runCatching { read(apiUrl) }
        direct.getOrNull()?.let { return it }
        val encoded = URLEncoder.encode(apiUrl, "UTF-8").replace("+", "%20")
        val failures = ArrayList<String>()
        RELAYS.forEach { relay ->
            val result = runCatching {
                val body = unwrapRelayed(read(relay.url(apiUrl, encoded)))
                if (looksLikeChallenge(body)) throw IllegalStateException("被人机验证拦截")
                if (!body.startsWith("{")) throw IllegalStateException("返回了非 JSON 内容")
                body
            }
            result.getOrNull()?.let { return it }
            failures += "${relay.name} ${result.exceptionOrNull()?.message ?: "失败"}"
        }
        throw IllegalStateException("直连被重置，中转都失败（${failures.joinToString("；")}）")
    }

    /** Cloudflare 的人机验证页特征。 */
    private fun looksLikeChallenge(body: String): Boolean =
        body.contains("Just a moment") || body.contains("Enable JavaScript and cookies")

    /**
     * UA 必须是应用自己的名字：浏览器 UA 会让 Cloudflare 直接弹人机验证（403），
     * 应用 UA 反而正常放行。改这里之前先实测。
     */
    private fun read(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 25_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json,text/plain,*/*")
            setRequestProperty("User-Agent", "champions-assistant-android")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    404 -> "该赛季没有这条数据"
                    429 -> "中转限流"
                    403 -> "被拒绝"
                    in 500..599 -> "中转服务异常"
                    else -> "HTTP $code"
                }
                throw IllegalStateException(hint)
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** 中转按列硬折行，去掉换行和行首缩进即可还原；再兜一层，只截第一个 { 到最后一个 }。 */
    private fun unwrapRelayed(text: String): String {
        val joined = text.replace("\r", "").replace(Regex("\n\\s*"), "").trim()
        val start = joined.indexOf('{')
        val end = joined.lastIndexOf('}')
        return if (start >= 0 && end > start) joined.substring(start, end + 1) else joined
    }

    // ---- 解析 ----

    private fun parseRankings(text: String, format: String): UsageBoard {
        val root = JSONObject(text)
        val rows = root.optJSONArray("rankings") ?: JSONArray()
        val entries = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val showdownId = row.optString("showdownId")
                if (showdownId.isBlank()) continue
                add(
                    UsageRankEntry(
                        position = row.optInt("position", index + 1),
                        name = row.optString("name").ifBlank { showdownId },
                        showdownId = showdownId,
                    ),
                )
            }
        }
        if (entries.isEmpty()) throw IllegalStateException("接口没有返回排行数据")
        val seasons = root.optJSONArray("seasons")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()
        return UsageBoard(
            format = root.optString("format").ifBlank { format },
            season = root.optString("season").ifBlank { CURRENT_SEASON },
            seasons = seasons.ifEmpty { listOf(CURRENT_SEASON) },
            generatedAt = root.optString("generatedAt"),
            fetchedAt = System.currentTimeMillis(),
            entries = entries,
        )
    }

    private fun parseDetail(text: String, format: String, season: String, showdownId: String): UsageDetail {
        val root = JSONObject(text)
        val rows = root.optJSONArray("rows") ?: JSONArray()
        val parsed = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val category = row.optString("category")
                if (category.isBlank()) continue
                val points = if (category == "stat_points") {
                    listOf(
                        row.optInt("hp_points"),
                        row.optInt("attack_points"),
                        row.optInt("defense_points"),
                        row.optInt("sp_atk_points"),
                        row.optInt("sp_def_points"),
                        row.optInt("speed_points"),
                    )
                } else {
                    emptyList()
                }
                add(
                    UsageDetailRow(
                        category = category,
                        rank = row.optInt("rank", index + 1),
                        name = row.optString("name"),
                        percentage = if (row.isNull("percentage_value")) null else row.optDouble("percentage_value"),
                        statUp = row.optString("stat_up"),
                        statDown = row.optString("stat_down"),
                        points = points,
                    ),
                )
            }
        }
        if (parsed.isEmpty()) throw IllegalStateException("该赛季没有这只宝可梦的使用数据")
        return UsageDetail(
            showdownId = root.optString("showdownId").ifBlank { showdownId },
            format = root.optString("format").ifBlank { format },
            season = root.optString("season").ifBlank { season },
            generatedAt = root.optString("generatedAt"),
            fetchedAt = System.currentTimeMillis(),
            rows = parsed,
        )
    }

    // ---- 缓存 ----

    private fun rankingsFile(format: String, season: String) =
        File(cacheDir, "rankings-${format.lowercase()}-${seasonKey(season)}.json")

    private fun detailFile(format: String, season: String, showdownId: String) = File(
        cacheDir,
        "detail-${format.lowercase()}-${seasonKey(season)}-${normalizeShowdownId(showdownId)}.json",
    )

    private fun seasonKey(season: String): String = season.lowercase().ifBlank { "current" }

    private fun readRankingsCache(format: String, season: String): UsageBoard? {
        val file = rankingsFile(format, season)
        if (!file.exists()) return null
        val root = JSONObject(file.readText())
        if (root.optInt("schemaVersion") != SCHEMA_VERSION) return null
        val rows = root.optJSONArray("entries") ?: return null
        val entries = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                add(
                    UsageRankEntry(
                        position = row.optInt("position"),
                        name = row.optString("name"),
                        showdownId = row.optString("showdownId"),
                    ),
                )
            }
        }
        if (entries.isEmpty()) return null
        val seasons = root.optJSONArray("seasons")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()
        return UsageBoard(
            format = root.optString("format", format),
            season = root.optString("season", season),
            seasons = seasons.ifEmpty { listOf(CURRENT_SEASON) },
            generatedAt = root.optString("generatedAt"),
            fetchedAt = root.optLong("fetchedAt"),
            entries = entries,
        )
    }

    private fun readDetailCache(format: String, season: String, showdownId: String): UsageDetail? {
        val file = detailFile(format, season, showdownId)
        if (!file.exists()) return null
        val root = JSONObject(file.readText())
        if (root.optInt("schemaVersion") != SCHEMA_VERSION) return null
        val rows = root.optJSONArray("rows") ?: return null
        val parsed = buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val points = row.optJSONArray("points")?.let { array ->
                    (0 until array.length()).map { array.optInt(it) }
                }.orEmpty()
                add(
                    UsageDetailRow(
                        category = row.optString("category"),
                        rank = row.optInt("rank"),
                        name = row.optString("name"),
                        percentage = if (row.isNull("percentage")) null else row.optDouble("percentage"),
                        statUp = row.optString("statUp"),
                        statDown = row.optString("statDown"),
                        points = points,
                    ),
                )
            }
        }
        if (parsed.isEmpty()) return null
        return UsageDetail(
            showdownId = root.optString("showdownId", showdownId),
            format = root.optString("format", format),
            season = root.optString("season", season),
            generatedAt = root.optString("generatedAt"),
            fetchedAt = root.optLong("fetchedAt"),
            rows = parsed,
        )
    }

    private fun writeRankingsCache(board: UsageBoard) {
        cacheDir.mkdirs()
        pruneCurrentSeasonDetail()
        val rows = JSONArray()
        board.entries.forEach { entry ->
            rows.put(
                JSONObject()
                    .put("position", entry.position)
                    .put("name", entry.name)
                    .put("showdownId", entry.showdownId),
            )
        }
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("format", board.format)
            .put("season", board.season)
            .put("seasons", JSONArray(board.seasons))
            .put("generatedAt", board.generatedAt)
            .put("fetchedAt", board.fetchedAt)
            .put("entries", rows)
        rankingsFile(board.format, board.season).writeText(payload.toString())
    }

    private fun writeDetailCache(detail: UsageDetail) {
        cacheDir.mkdirs()
        pruneCurrentSeasonDetail()
        val rows = JSONArray()
        detail.rows.forEach { row ->
            val json = JSONObject()
                .put("category", row.category)
                .put("rank", row.rank)
                .put("name", row.name)
                .put("percentage", row.percentage ?: JSONObject.NULL)
                .put("statUp", row.statUp)
                .put("statDown", row.statDown)
            if (row.points.isNotEmpty()) json.put("points", JSONArray(row.points))
            rows.put(json)
        }
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("showdownId", detail.showdownId)
            .put("format", detail.format)
            .put("season", detail.season)
            .put("generatedAt", detail.generatedAt)
            .put("fetchedAt", detail.fetchedAt)
            .put("rows", rows)
        detailFile(detail.format, detail.season, detail.showdownId).writeText(payload.toString())
    }

    /** 当前赛季的单只详情一天一变，攒久了会很多，7 天没写过的清掉；历史赛季已定型，永久保留。 */
    private fun pruneCurrentSeasonDetail() {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        runCatching {
            cacheDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val currentSeasonFile = file.name.startsWith("detail-") && file.name.contains("-current-")
                if (currentSeasonFile && file.lastModified() < cutoff) file.delete()
            }
        }
    }

    private fun fresh(season: String, fetchedAt: Long): Boolean =
        if (season != CURRENT_SEASON) true else fetchedToday(fetchedAt)

    private fun fetchedToday(millis: Long): Boolean {
        if (millis <= 0L) return false
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        return day.format(Date(millis)) == day.format(Date())
    }

    companion object {
        const val CURRENT_SEASON = "Current"
        private const val BASE_URL = "https://championsbattledata.com"
        private const val BUNDLE_DIR = "usage"
        private const val SCHEMA_VERSION = 1

        /** 按顺序试的文本中转。w3 最快；jina、allorigins、codetabs 作备胎。 */
        private val RELAYS = listOf(
            Relay("w3") { api, enc ->
                "https://www.w3.org/services/html2txt?url=$enc&noinlinerefs=on"
            },
            Relay("jina") { api, _ -> "https://r.jina.ai/$api" },
            Relay("allorigins") { _, enc -> "https://api.allorigins.win/raw?url=$enc" },
            Relay("codetabs") { _, enc -> "https://api.codetabs.com/v1/proxy?quest=$enc" },
        )
    }
}