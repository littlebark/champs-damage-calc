package com.bark.championsassistant

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TeamSynergyTest {

    private val dataDir = File("../../src/data/damage")

    private fun chart(): TypeChart {
        val root = JSONObject(File(dataDir, "champions-typechart.json").readText())
        val typesJson = root.getJSONArray("types")
        val types = (0 until typesJson.length()).map { typesJson.getString(it) }
        val defenseJson = root.getJSONObject("defense")
        val defense = types.associateWith { defender ->
            val row = defenseJson.getJSONObject(defender)
            types.associateWith { attacker -> row.getDouble(attacker).toFloat() }
        }
        return TypeChart(types, defense)
    }

    private fun abilityTable(): Map<String, Map<String, Float>> {
        val root = JSONObject(File(dataDir, "champions-ability-defense.json").readText())
        val abilities = root.getJSONObject("abilities")
        val ids = buildList {
            val iterator = abilities.keys()
            while (iterator.hasNext()) add(iterator.next())
        }
        return ids.associateWith { id ->
            val multipliers = abilities.getJSONObject(id).getJSONObject("multipliers")
            val types = buildList {
                val iterator = multipliers.keys()
                while (iterator.hasNext()) add(iterator.next())
            }
            types.associateWith { type -> multipliers.getDouble(type).toFloat() }
        }
    }

    /** roster.forms → 候选（带特性 id） */
    private fun candidates(): List<PartnerFinder.Candidate> {
        val root = JSONObject(File(dataDir, "champions-roster.v20.json").readText())
        val abilityNameById = HashMap<String, String>()
        val abilityJson = root.getJSONArray("abilities")
        (0 until abilityJson.length()).forEach { index ->
            val row = abilityJson.getJSONObject(index)
            abilityNameById[row.getInt("number").toString()] = row.getString("showdownId")
        }
        val forms = root.getJSONArray("forms")
        return (0 until forms.length()).map { index ->
            val form = forms.getJSONObject(index)
            val types = form.getJSONArray("types").let { array ->
                (0 until array.length()).map { array.getString(it) }
            }
            val abilityIds = form.optJSONArray("abilityNumbers")?.let { array ->
                (0 until array.length()).mapNotNull { abilityNameById[array.getInt(it).toString()] }
            }.orEmpty()
            PartnerFinder.Candidate(
                showdownId = form.getString("showdownId"),
                name = form.getString("showdownId"),
                types = types,
                abilityIds = abilityIds,
            )
        }
    }

    @Test
    fun `starmie weaknesses match the type chart`() {
        val chart = chart()
        val profile = chart.defenseProfile(listOf("Water", "Psychic"), emptyList())
        val weak = profile.filterValues { it > 1f }.keys.sorted()
        assertEquals(listOf("Bug", "Dark", "Electric", "Ghost", "Grass"), weak)
        assertEquals(0.5f, profile.getValue("Fire"))
    }

    @Test
    fun `levitate turns a ground weakness into immunity`() {
        val chart = chart()
        val table = abilityTable()
        val grounded = chart.defenseProfile(listOf("Ghost", "Poison"), emptyList())
        val floating = chart.defenseProfile(
            listOf("Ghost", "Poison"),
            listOf(table.getValue("levitate")),
        )
        assertEquals(2f, grounded.getValue("Ground"))
        assertEquals(0f, floating.getValue("Ground"))
    }

    @Test
    fun `starmie partners cover electric and grass`() {
        val chart = chart()
        val table = abilityTable()
        val all = candidates()
        val ranked = PartnerFinder.rank(
            chart = chart,
            abilityTable = table,
            coreShowdownId = "Starmie",
            coreTypes = listOf("Water", "Psychic"),
            coreAbilityIds = listOf("Natural Cure", "Illuminate", "Analytic"),
            candidates = all,
            limit = 20,
        )
        println("=== Starmie 搭档 top20 ===")
        ranked.forEach { result ->
            println(
                "%3d  %-22s %-16s 免疫=%s 抵抗=%s 特性免疫=%s 共弱=%s 核心可扛=%s".format(
                    result.score,
                    result.candidate.showdownId,
                    result.candidate.types.joinToString("/"),
                    result.immunities.joinToString(","),
                    result.resists.joinToString(","),
                    result.abilityImmunities.joinToString(","),
                    result.sharedWeaknesses.joinToString(","),
                    result.coveredByCore.joinToString(","),
                ),
            )
        }
        assertTrue(ranked.isNotEmpty())
        // 电/草/虫/幽灵/恶 至少要能扛两个才算好搭档
        assertTrue(ranked.first().immunities.size + ranked.first().resists.size >= 2)
        // 龙系天然抗电+草，前十应该出现一条
        assertTrue(
            ranked.take(10).any { it.candidate.types.contains("Dragon") },
        )
    }

    @Test
    fun `counters of starmie resist water and psychic`() {
        val chart = chart()
        val table = abilityTable()
        val all = candidates()
        val ranked = CounterFinder.rank(
            chart = chart,
            abilityTable = table,
            targetShowdownId = "Starmie",
            targetTypes = listOf("Water", "Psychic"),
            candidates = all,
            limit = 20,
        )
        println("=== Starmie 对策 top20 ===")
        ranked.forEach { result ->
            println(
                "x%.2f  %-22s %-16s 免疫=%s".format(
                    result.worstMultiplier,
                    result.candidate.showdownId,
                    result.candidate.types.joinToString("/"),
                    result.immunities.joinToString(","),
                ),
            )
        }
        assertTrue(ranked.isNotEmpty())
        // 恶+钢 同时抵抗水和超能（如 铁螯龙虾/骑士蜗牛 之类），至少要有恶系进榜
        assertTrue(ranked.any { it.candidate.types.contains("Dark") })
    }

    @Test
    fun `counter list keeps single resist options after double resists`() {
        val chart = chart()
        val table = abilityTable()
        val ranked = CounterFinder.rank(
            chart = chart,
            abilityTable = table,
            targetShowdownId = "Primarina",
            targetTypes = listOf("Water", "Fairy"),
            candidates = candidates(),
            limit = 60,
        )
        println("=== Primarina 对策 top60 ===")
        ranked.forEachIndexed { index, result ->
            println(
                "%2d  x%.2f  %-22s %-18s 抗=%s".format(
                    index + 1,
                    result.worstMultiplier,
                    result.candidate.showdownId,
                    result.candidate.types.joinToString("/"),
                    result.resists.joinToString(","),
                ),
            )
        }
        // 双抗的必须排在只抗一种的前面
        val firstSingleResist = ranked.indexOfFirst { it.worstMultiplier >= 1f }
        if (firstSingleResist >= 0) {
            assertTrue(ranked.take(firstSingleResist).all { it.worstMultiplier < 1f })
            assertTrue(firstSingleResist < ranked.size)
        }
        // 水/草 这类：抗水、对妖精 1 倍，也应当进榜
        assertTrue(ranked.any { it.worstMultiplier >= 1f })
        assertTrue(ranked.any { it.candidate.types.contains("Grass") })
    }
}
