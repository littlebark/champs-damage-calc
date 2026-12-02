package com.bark.championsassistant

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

enum class MoveSortMode(val label: String) {
    PINYIN("名称拼音"),
    TYPE("招式属性"),
}

private val moveTypeOrder = listOf(
    "Normal", "Fire", "Water", "Electric", "Grass", "Ice", "Fighting", "Poison", "Ground",
    "Flying", "Psychic", "Bug", "Rock", "Ghost", "Dragon", "Dark", "Steel", "Fairy", "Stellar",
).mapIndexed { index, type -> type.lowercase(Locale.ROOT) to index }.toMap()

fun sortMoves(
    moves: List<MoveValue>,
    mode: MoveSortMode,
    typeOf: (MoveValue) -> String? = MoveValue::type,
): List<MoveValue> {
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply {
        strength = Collator.PRIMARY
    }
    val byPinyin = Comparator<MoveValue> { left, right ->
        collator.compare(left.entity.displayName, right.entity.displayName)
            .takeIf { it != 0 }
            ?: left.entity.showdownId.compareTo(right.entity.showdownId, ignoreCase = true)
    }
    val comparator = when (mode) {
        MoveSortMode.PINYIN -> byPinyin
        MoveSortMode.TYPE -> Comparator { left, right ->
            val leftType = typeOf(left)?.lowercase(Locale.ROOT)
            val rightType = typeOf(right)?.lowercase(Locale.ROOT)
            val typeComparison = (moveTypeOrder[leftType] ?: Int.MAX_VALUE)
                .compareTo(moveTypeOrder[rightType] ?: Int.MAX_VALUE)
            if (typeComparison != 0) typeComparison else byPinyin.compare(left, right)
        }
    }
    return moves.sortedWith(comparator)
}

/**
 * 图鉴与计算器共用的招式排序规则：
 * 1) 本系招式（属性与宝可梦自身属性相同）排在最前，并按其属性在宝可梦属性中的顺序排列；
 * 2) 其余招式按属性分组，同属性相邻；
 * 3) 同一属性内按招式威力从高到低，威力相同再按名称。
 */
internal fun sortMovesForPicker(
    moves: List<MoveValue>,
    speciesTypes: List<String>,
    typeOf: (MoveValue) -> String? = MoveValue::type,
): List<MoveValue> {
    val normalizedSpeciesTypes = speciesTypes.map { normalizeShowdownId(it) }
    fun typeKey(move: MoveValue) = normalizeShowdownId(typeOf(move).orEmpty())
    fun stabRank(move: MoveValue): Int {
        val index = normalizedSpeciesTypes.indexOf(typeKey(move))
        return if (index >= 0) index else normalizedSpeciesTypes.size.coerceAtLeast(1)
    }
    return moves.sortedWith(
        compareBy<MoveValue> { stabRank(it) }
            .thenBy { typeKey(it) }
            .thenByDescending { it.basePower ?: -1 }
            .thenBy { it.entity.displayName },
    )
}

internal fun normalizeSearchText(value: String): String = Normalizer
    .normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT)
    .filter(Char::isLetterOrDigit)

internal fun EntityValue.matchesSearch(query: String): Boolean {
    val normalizedQuery = normalizeSearchText(query)
    if (normalizedQuery.isBlank()) return true
    return sequenceOf(displayName, showdownId, canonicalId)
        .map(::normalizeSearchText)
        .any { normalizedCandidate -> normalizedCandidate.contains(normalizedQuery) }
}

internal fun MoveValue.matchesSearch(query: String): Boolean = entity.matchesSearch(query)
