package com.bark.championsassistant

import android.content.Context
import org.json.JSONObject
import kotlin.math.max

/**
 * 属性防守倍率表：18 属性的表来自 smogon typechart（tools/team-builder/build-typechart.mjs 生成），
 * 双属性直接相乘，得到 0 / 0.25 / 0.5 / 1 / 2 / 4。
 */
internal class TypeChart(
    val types: List<String>,
    private val defense: Map<String, Map<String, Float>>,
) {
    /** defenderTypes 受 attackType 攻击时的倍率。 */
    fun multiplier(defenderTypes: List<String>, attackType: String): Float {
        var result = 1f
        defenderTypes.forEach { type ->
            result *= defense[type]?.get(attackType) ?: 1f
        }
        return result
    }

    /** 防守画像：对 18 个属性的倍率全表。 */
    fun defenseProfile(
        defenderTypes: List<String>,
        abilityMultipliers: List<Map<String, Float>>,
    ): Map<String, Float> {
        val base = types.associateWith { multiplier(defenderTypes, it) }.toMutableMap()
        if (abilityMultipliers.isEmpty()) return base
        // 多特性时取「最有利」的那一项，让玩家先看到可能性
        abilityMultipliers.forEach { table ->
            table.forEach { (type, value) ->
                if (base.containsKey(type)) {
                    // 免疫优先于任何倍率；其余取最小值
                    base[type] = if (value == 0f) 0f else minOf(base.getValue(type), value)
                }
            }
        }
        return base
    }
}

internal object TypeChartCatalog {
    @Volatile private var chart: TypeChart? = null
    @Volatile private var abilityTable: Map<String, Map<String, Float>>? = null

    fun chart(context: Context): TypeChart {
        chart?.let { return it }
        val root = JSONObject(
            context.assets.open("damage/champions-typechart.json").bufferedReader().use { it.readText() },
        )
        val typesJson = root.getJSONArray("types")
        val types = (0 until typesJson.length()).map { typesJson.getString(it) }
        val defenseJson = root.getJSONObject("defense")
        val defense = HashMap<String, Map<String, Float>>(types.size)
        types.forEach { defender ->
            val row = defenseJson.optJSONObject(defender) ?: return@forEach
            defense[defender] = types.associateWith { attacker ->
                row.optDouble(attacker, 1.0).toFloat()
            }
        }
        val loaded = TypeChart(types, defense)
        chart = loaded
        return loaded
    }

    /** abilityId（小写去空格）→ 属性倍率修正。 */
    fun abilityTable(context: Context): Map<String, Map<String, Float>> {
        abilityTable?.let { return it }
        val table = runCatching {
            val root = JSONObject(
                context.assets.open("damage/champions-ability-defense.json")
                    .bufferedReader().use { it.readText() },
            )
            val abilities = root.getJSONObject("abilities")
            val result = HashMap<String, Map<String, Float>>(abilities.length())
            abilities.keys().forEach { id ->
                val multipliers = abilities.getJSONObject(id).optJSONObject("multipliers") ?: return@forEach
                val map = HashMap<String, Float>(multipliers.length())
                multipliers.keys().forEach { type -> map[type] = multipliers.getDouble(type).toFloat() }
                result[id] = map
            }
            result
        }.getOrDefault(emptyMap())
        abilityTable = table
        return table
    }
}

internal fun normalizeAbilityId(raw: String): String =
    raw.lowercase().replace(Regex("[^a-z0-9]+"), "")

/**
 * 单只宝可梦找搭档的评分。
 *
 * 只看核心的弱点：候选能不能扛住，扛得住加分，跟核心一起怕同一个属性扣分；
 * 核心能替候选扛的弱点再补一点分（互相照顾）。
 */
internal object PartnerFinder {

    data class Candidate(
        val showdownId: String,
        val name: String,
        val types: List<String>,
        val abilityIds: List<String> = emptyList(),
        /** 同一物种的不同形态（Mega、地区形态等）共用的归并键，榜单里只留分数最高的一条。 */
        val familyKey: String = showdownId.substringBefore('-'),
    )

    data class Result(
        val candidate: Candidate,
        val score: Int,
        /** 候选免疫的属性（核心弱点里），来自自身属性 */
        val immunities: List<String>,
        /** 候选抵抗的属性（核心弱点里），来自自身属性 */
        val resists: List<String>,
        /** 免疫来自特性（如飘浮免疫地面、食草免疫草） */
        val abilityImmunities: List<String>,
        /** 抵抗来自特性（如厚脂肪减半火、冰） */
        val abilityResists: List<String>,
        /** 候选补不上、反而也怕的属性 */
        val sharedWeaknesses: List<String>,
        /** 候选的弱点里，核心能扛的属性 */
        val coveredByCore: List<String>,
    )

    fun rank(
        chart: TypeChart,
        abilityTable: Map<String, Map<String, Float>>,
        coreShowdownId: String,
        coreTypes: List<String>,
        coreAbilityIds: List<String>,
        candidates: List<Candidate>,
        limit: Int = 30,
    ): List<Result> {
        val coreProfile = chart.defenseProfile(
            coreTypes,
            coreAbilityIds.mapNotNull { abilityTable[normalizeAbilityId(it)] },
        )
        val coreWeak = coreProfile.filterValues { it > 1f }
        if (coreWeak.isEmpty()) return emptyList()

        return candidates.mapNotNull { candidate ->
            if (candidate.showdownId == coreShowdownId) return@mapNotNull null
            val profile = chart.defenseProfile(
                candidate.types,
                candidate.abilityIds.mapNotNull { abilityTable[normalizeAbilityId(it)] },
            )
            var raw = 0f
            var full = 0f
            val immunities = mutableListOf<String>()
            val resists = mutableListOf<String>()
            val abilityImmunities = mutableListOf<String>()
            val abilityResists = mutableListOf<String>()
            val shared = mutableListOf<String>()
            val baseProfile = chart.defenseProfile(candidate.types, emptyList())
            coreWeak.forEach { (type, coreMultiplier) ->
                val weight = if (coreMultiplier >= 4f) 2f else 1f
                full += weight
                val baseValue = baseProfile[type] ?: 1f
                when (val value = profile[type] ?: 1f) {
                    0f -> {
                        raw += 1.0f * weight
                        if (baseValue == 0f) immunities += type else abilityImmunities += type
                    }
                    in 0f..0.25f -> {
                        raw += 0.9f * weight
                        if (value < baseValue) abilityResists += type else resists += type
                    }
                    in 0f..0.99f -> {
                        raw += 0.6f * weight
                        if (value < baseValue) abilityResists += type else resists += type
                    }
                    1f -> Unit
                    in 1f..3.99f -> {
                        raw -= 0.6f * weight
                        shared += type
                    }
                    else -> {
                        raw -= 1.0f * weight
                        shared += type
                    }
                }
            }
            val coveredByCore = profile.filterValues { it > 1f }
                .keys
                .filter { type -> (coreProfile[type] ?: 1f) < 1f }
            raw += 0.3f * coveredByCore.size
            val score = ((raw / max(full, 1f)) * 100f).coerceIn(0f, 100f).toInt()
            Result(
                candidate = candidate,
                score = score,
                immunities = immunities,
                resists = resists,
                abilityImmunities = abilityImmunities,
                abilityResists = abilityResists,
                sharedWeaknesses = shared,
                coveredByCore = coveredByCore,
            )
        }
            .filter { it.score > 0 }
            .sortedWith(
                compareByDescending<Result> { it.score }
                    .thenByDescending { it.immunities.size + it.resists.size }
                    .thenBy { it.candidate.name },
            )
            .distinctBy { it.candidate.familyKey }
            .take(limit)
    }
}

/** 单只宝可梦查对策：目标的双属性当作攻击属性，挑最扛得住的对手。 */
internal object CounterFinder {

    data class Result(
        val candidate: PartnerFinder.Candidate,
        /** 对目标本系招式的最差倍率 */
        val worstMultiplier: Float,
        val immunities: List<String>,
        val resists: List<String>,
    )

    fun rank(
        chart: TypeChart,
        abilityTable: Map<String, Map<String, Float>>,
        targetShowdownId: String,
        targetTypes: List<String>,
        candidates: List<PartnerFinder.Candidate>,
        limit: Int = 30,
    ): List<Result> {
        if (targetTypes.isEmpty()) return emptyList()
        val targetFamily = targetShowdownId.substringBefore('-')
        return candidates.mapNotNull { candidate ->
            if (candidate.types.isEmpty()) return@mapNotNull null
            if (candidate.familyKey == targetFamily) return@mapNotNull null
            val profile = chart.defenseProfile(
                candidate.types,
                candidate.abilityIds.mapNotNull { abilityTable[normalizeAbilityId(it)] },
            )
            val multipliers = targetTypes.associateWith { profile[it] ?: 1f }
            val worst = multipliers.values.max()
            // 被任一本系属性克制（>1）直接排除；但不能一个都不抵抗
            if (worst > 1f) return@mapNotNull null
            val resistedCount = multipliers.values.count { it <= 0.5f }
            if (resistedCount == 0) return@mapNotNull null
            Result(
                candidate = candidate,
                worstMultiplier = worst,
                immunities = multipliers.filterValues { it == 0f }.keys.toList(),
                resists = multipliers.filterValues { it in 0f..0.5f }.keys.toList(),
            )
        }
            .sortedWith(
                compareBy<Result> { it.worstMultiplier }
                    .thenByDescending { it.immunities.size + it.resists.size }
                    .thenBy { it.candidate.name },
            )
            .distinctBy { it.candidate.familyKey }
            .take(limit)
    }
}
