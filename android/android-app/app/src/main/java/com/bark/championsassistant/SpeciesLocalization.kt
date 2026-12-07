package com.bark.championsassistant

import android.content.Context
import org.json.JSONObject

/**
 * 物种日文名。
 *
 * 数据来自 `assets/codex/species-ja.json`，由 `tools/codex/build-species-ja.mjs` 从 PokeAPI
 * 官方日文名生成；冠军赛自造的形态（-Mega-X、-Hisui…）按官方命名习惯拼接，人工校对过少数前缀式名称。
 */
internal object SpeciesLocalization {
    private const val ASSET_PATH = "codex/species-ja.json"

    private var cached: Map<String, String>? = null

    @Synchronized
    private fun load(context: Context): Map<String, String> {
        cached?.let { return it }
        val map = runCatching {
            val text = context.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
            val names = JSONObject(text).optJSONObject("names") ?: JSONObject()
            buildMap {
                names.keys().forEach { key ->
                    val value = names.optString(key)
                    if (value.isNotBlank()) put(normalizeShowdownId(key), value)
                }
            }
        }.getOrDefault(emptyMap())
        cached = map
        return map
    }

    fun jaNameFor(context: Context, showdownId: String?): String? {
        if (showdownId.isNullOrBlank()) return null
        return load(context)[normalizeShowdownId(showdownId)]
    }
}