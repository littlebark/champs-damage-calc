package com.bark.championsassistant

/**
 * 三只组合的「轮转」体检。
 *
 * 不看覆盖率（18 属性三只永远覆盖不全），只看三件事：
 * 1. 每只的每个弱点，有没有另一只 ≤0.5 接得住（轮转闭环）
 * 2. 有没有某个属性同时打到两只以上（结构脆弱）
 * 3. 上面那种情况里，是不是一个人都接不住（被单一属性击穿）
 *
 * 6 选 3 的实战里，队伍价值不由「6 只全上」决定，而是「哪三只能凑成一组可用的」，
 * 所以评分对象是组合，不是队伍。
 */
internal data class TeamMember(
    val showdownId: String,
    val name: String,
    val types: List<String>,
    val abilityIds: List<String> = emptyList(),
)

internal object ComboAnalyzer {

    const val SIZE = 3

    enum class Status {
        /** 所有弱点都有人接，也没有两只以上共弱同一属性 */
        GOOD,

        /** 有弱点没人接，但没有被单一属性打穿 */
        WARN,

        /** 有属性同时打到两只以上，且一个人都接不住 */
        BAD,
    }

    /** 某只成员对某个攻击属性是弱点，但组合里没人接得住。 */
    data class Gap(
        val memberIndex: Int,
        val attackType: String,
    )

    data class Report(
        val members: List<TeamMember>,
        val gaps: List<Gap>,
        /** 两只以上同时是弱点的属性 */
        val sharedWeaknesses: List<String>,
        /** sharedWeaknesses 中一个接应者都没有的，最致命 */
        val piercedTypes: List<String>,
    ) {
        val status: Status
            get() = when {
                piercedTypes.isNotEmpty() -> Status.BAD
                gaps.isNotEmpty() -> Status.WARN
                else -> Status.GOOD
            }

        val usable: Boolean get() = status != Status.BAD
    }

    fun analyze(
        chart: TypeChart,
        abilityTable: Map<String, Map<String, Float>>,
        members: List<TeamMember>,
    ): Report {
        require(members.size == SIZE) { "只分析 ${SIZE} 只的组合，实际 ${members.size} 只" }
        val profiles = members.map { member ->
            chart.defenseProfile(
                member.types,
                member.abilityIds.mapNotNull { abilityTable[normalizeAbilityId(it)] },
            )
        }

        fun multiplierOf(index: Int, attackType: String): Float =
            profiles[index][attackType] ?: 1f

        // 弱点没人接
        val gaps = ArrayList<Gap>()
        for (index in members.indices) {
            for (attackType in chart.types) {
                if (multiplierOf(index, attackType) < 2f) continue
                val covered = members.indices.any { other ->
                    other != index && multiplierOf(other, attackType) <= 0.5f
                }
                if (!covered) gaps += Gap(index, attackType)
            }
        }

        // 共弱同一属性
        val shared = chart.types.filter { attackType ->
            members.indices.count { multiplierOf(it, attackType) >= 2f } >= 2
        }

        // 共弱里没人接的
        val pierced = shared.filter { attackType ->
            members.indices.none { multiplierOf(it, attackType) <= 0.5f }
        }

        return Report(
            members = members,
            gaps = gaps,
            sharedWeaknesses = shared,
            piercedTypes = pierced,
        )
    }

    /** 从 n 只里枚举所有 3 只组合，结果按「缺口少的优先」排好。 */
    fun allCombos(
        chart: TypeChart,
        abilityTable: Map<String, Map<String, Float>>,
        members: List<TeamMember>,
    ): List<Report> {
        if (members.size < SIZE) return emptyList()
        val reports = ArrayList<Report>()
        for (a in 0 until members.size - 2) {
            for (b in a + 1 until members.size - 1) {
                for (c in b + 1 until members.size) {
                    reports += analyze(chart, abilityTable, listOf(members[a], members[b], members[c]))
                }
            }
        }
        return reports.sortedWith(
            compareBy<Report> { it.status.ordinal }
                .thenBy { it.gaps.size }
                .thenByDescending { it.sharedWeaknesses.size },
        )
    }
}
