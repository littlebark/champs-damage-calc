package com.bark.championsassistant

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TeamComboTest {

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

    private fun member(showdownId: String, vararg types: String, ability: String = "") =
        TeamMember(
            showdownId = showdownId,
            name = showdownId,
            types = types.toList(),
            abilityIds = if (ability.isBlank()) emptyList() else listOf(ability),
        )

    @Test
    fun `three ground-weak members get pierced`() {
        val report = ComboAnalyzer.analyze(
            chart(),
            abilityTable(),
            listOf(
                member("Heatran", "Fire", "Steel"),
                member("Aggron", "Steel", "Rock"),
                member("Metagross", "Steel", "Psychic"),
            ),
        )
        println("=== 三只都怕地面 ===")
        println("共弱 ${report.sharedWeaknesses}  击穿 ${report.piercedTypes}  状态 ${report.status}")
        assertTrue(report.sharedWeaknesses.contains("Ground"))
        assertTrue(report.piercedTypes.contains("Ground"))
        assertEquals(ComboAnalyzer.Status.BAD, report.status)
        assertTrue(!report.usable)
    }

    @Test
    fun `levitate fills the gap`() {
        val withLevitate = ComboAnalyzer.analyze(
            chart(),
            abilityTable(),
            listOf(
                member("Heatran", "Fire", "Steel"),
                member("Aggron", "Steel", "Rock"),
                member("Rotom", "Electric", "Ghost", ability = "Levitate"),
            ),
        )
        println("=== 带飘浮补面 ===")
        println("共弱 ${withLevitate.sharedWeaknesses}  击穿 ${withLevitate.piercedTypes}  状态 ${withLevitate.status}")
        assertTrue(withLevitate.sharedWeaknesses.contains("Ground"))
        assertTrue(!withLevitate.piercedTypes.contains("Ground"))
    }

    @Test
    fun `members covering each other are good`() {
        // 水/地（怕草）、火/飞（怕岩电水）、钢/飞（抗草岩）
        val report = ComboAnalyzer.analyze(
            chart(),
            abilityTable(),
            listOf(
                member("Swampert", "Water", "Ground"),
                member("Charizard", "Fire", "Flying"),
                member("Skarmory", "Steel", "Flying"),
            ),
        )
        println("=== 组合体检 ===")
        report.members.forEach { println("成员 ${it.showdownId} ${it.types}") }
        println("缺口 ${report.gaps.size}：${report.gaps.joinToString { "${report.members[it.memberIndex].showdownId}<-${it.attackType}" }}")
        println("共弱 ${report.sharedWeaknesses}")
        println("击穿 ${report.piercedTypes}")
        println("状态 ${report.status}")
        // 草属性：水/地怕草，钢/飞抵抗草，所以草不该是击穿项
        assertTrue(!report.piercedTypes.contains("Grass"))
    }

    @Test
    fun `six members produce twenty combos sorted by status`() {
        val chart = chart()
        val table = abilityTable()
        val six = listOf(
            member("Swampert", "Water", "Ground"),
            member("Charizard", "Fire", "Flying"),
            member("Skarmory", "Steel", "Flying"),
            member("Gardevoir", "Psychic", "Fairy"),
            member("Tyranitar", "Rock", "Dark"),
            member("Rotom-Wash", "Electric", "Water"),
        )
        val combos = ComboAnalyzer.allCombos(chart, table, six)
        assertEquals(20, combos.size)
        val statuses = combos.map { it.status.ordinal }
        assertEquals(statuses.sorted(), statuses)

        println("=== 6 只 → 20 组 ===")
        combos.forEach { report ->
            println(
                "%-4s 缺口=%d 共弱=%s 击穿=%s  [%s]".format(
                    report.status,
                    report.gaps.size,
                    report.sharedWeaknesses.joinToString(","),
                    report.piercedTypes.joinToString(","),
                    report.members.joinToString(" / ") { it.showdownId },
                ),
            )
        }
        assertTrue(combos.any { it.status == ComboAnalyzer.Status.GOOD } || combos.any { it.status == ComboAnalyzer.Status.WARN })
    }
}
