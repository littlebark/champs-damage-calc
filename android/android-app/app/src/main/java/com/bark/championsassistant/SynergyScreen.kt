package com.bark.championsassistant

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * 搭档 / 对策列表。
 *
 * - partner：以 [target] 为核心，找能替它扛弱点的宝可梦（分数越高越合适）
 * - counter：把 [target] 的双属性当成攻击属性，找最扛得住它本系招式的宝可梦
 */
@Composable
internal fun SynergyScreen(
    kind: String,
    target: SpeciesFormOption,
    forms: List<SpeciesFormOption>,
    onBack: () -> Unit,
    onOpenForm: (String) -> Unit,
) {
    val context = LocalContext.current
    val chart = remember { TypeChartCatalog.chart(context) }
    val abilityTable = remember { TypeChartCatalog.abilityTable(context) }
    val candidates = remember(forms) {
        forms.map { form ->
            PartnerFinder.Candidate(
                showdownId = form.species.showdownId,
                name = form.species.displayName,
                types = form.types,
                abilityIds = form.abilities.map { it.showdownId },
            )
        }
    }
    val coreAbilityIds = remember(target) { target.abilities.map { it.showdownId } }
    val partnerResults = remember(kind, target, candidates) {
        if (kind != "partner") emptyList() else PartnerFinder.rank(
            chart = chart,
            abilityTable = abilityTable,
            coreShowdownId = target.species.showdownId,
            coreTypes = target.types,
            coreAbilityIds = coreAbilityIds,
            candidates = candidates,
            limit = 60,
        )
    }
    val counterResults = remember(kind, target, candidates) {
        if (kind != "counter") emptyList() else CounterFinder.rank(
            chart = chart,
            abilityTable = abilityTable,
            targetShowdownId = target.species.showdownId,
            targetTypes = target.types,
            candidates = candidates,
            limit = 120,
        )
    }
    val counterRows = remember(counterResults) {
        buildList {
            var headerAdded = false
            counterResults.forEach { result ->
                if (!headerAdded && result.worstMultiplier >= 1f) {
                    add(CounterRow.Header())
                    headerAdded = true
                }
                add(CounterRow.Entry(result))
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text(
                if (kind == "partner") "${target.species.displayName}的搭档" else "${target.species.displayName}的对策",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                target.types.forEach { type ->
                    TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 56.dp).height(24.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (kind == "partner") {
                    "按补弱点的能力排序，与核心共弱同一属性会扣分。"
                } else {
                    "至少抗住它一种本系属性、且不被另一种克制，双抗的排前面。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (kind == "partner") {
            if (partnerResults.isEmpty()) {
                item { EmptyHint("这只宝可梦没有明显弱点，不需要专门补位。") }
            }
            items(partnerResults, key = { it.candidate.showdownId }) { result ->
                Card(
                    Modifier.fillMaxWidth().clickable { onOpenForm(result.candidate.showdownId) },
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PokemonAvatar(
                            showdownId = result.candidate.showdownId,
                            displayName = result.candidate.name,
                            size = 40.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    result.candidate.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                ScoreBadge(result.score)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                result.candidate.types.forEach { type ->
                                    TypeBadge(
                                        type,
                                        compact = true,
                                        modifier = Modifier.widthIn(min = 44.dp).height(20.dp),
                                    )
                                }
                            }
                            val groups = buildList {
                                if (result.immunities.isNotEmpty()) {
                                    add("免疫 ${typeCnJoin(result.immunities)}" to TagKind.GOOD)
                                }
                                if (result.abilityImmunities.isNotEmpty()) {
                                    add("特性免疫 ${typeCnJoin(result.abilityImmunities)}" to TagKind.GOOD)
                                }
                                if (result.resists.isNotEmpty()) {
                                    add("抗 ${typeCnJoin(result.resists)}" to TagKind.SOFT)
                                }
                                if (result.abilityResists.isNotEmpty()) {
                                    add("特性减半 ${typeCnJoin(result.abilityResists)}" to TagKind.SOFT)
                                }
                                if (result.coveredByCore.isNotEmpty()) {
                                    add("核心可扛 ${typeCnJoin(result.coveredByCore)}" to TagKind.SOFT)
                                }
                                if (result.sharedWeaknesses.isNotEmpty()) {
                                    add("共弱 ${typeCnJoin(result.sharedWeaknesses)}" to TagKind.BAD)
                                }
                            }
                            TagLine(groups)
                        }
                    }
                }
            }
        } else {
            if (counterResults.isEmpty()) {
                item { EmptyHint("没有能同时扛住这两个属性的宝可梦。") }
            }
            items(counterRows, key = { it.key }) { row ->
                if (row is CounterRow.Header) {
                    Text(
                        "只抗一种，另一种中性",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                    return@items
                }
                val result = (row as CounterRow.Entry).result
                Card(
                    Modifier.fillMaxWidth().clickable { onOpenForm(result.candidate.showdownId) },
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PokemonAvatar(
                            showdownId = result.candidate.showdownId,
                            displayName = result.candidate.name,
                            size = 40.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    result.candidate.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    if (result.worstMultiplier >= 1f) "×1"
                                    else "×${formatMultiplier(result.worstMultiplier)}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (result.worstMultiplier >= 1f) Color(0xFF9AA0A6) else Color(0xFF2E7D32),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                result.candidate.types.forEach { type ->
                                    TypeBadge(
                                        type,
                                        compact = true,
                                        modifier = Modifier.widthIn(min = 44.dp).height(20.dp),
                                    )
                                }
                            }
                            val groups = buildList {
                                if (result.immunities.isNotEmpty()) {
                                    add("免疫 ${typeCnJoin(result.immunities)}" to TagKind.GOOD)
                                }
                                val resisted = result.resists.filterNot { result.immunities.contains(it) }
                                if (resisted.isNotEmpty()) {
                                    add("抵抗 ${typeCnJoin(resisted)}" to TagKind.SOFT)
                                }
                            }
                            TagLine(groups)
                        }
                    }
                }
            }
        }
    }
}

private sealed class CounterRow(val key: String) {
    class Header : CounterRow("row-header-single")

    class Entry(val result: CounterFinder.Result) : CounterRow(result.candidate.showdownId)
}

private enum class TagKind { GOOD, SOFT, BAD }

private fun TagKind.color(): Color = when (this) {
    TagKind.GOOD -> Color(0xFF2E7D32)
    TagKind.SOFT -> Color(0xFF4A6572)
    TagKind.BAD -> Color(0xFFC62828)
}

@Composable
private fun TagLine(groups: List<Pair<String, TagKind>>) {
    if (groups.isEmpty()) return
    val text = buildAnnotatedString {
        groups.forEachIndexed { index, (label, kind) ->
            if (index > 0) append(" · ")
            withStyle(SpanStyle(color = kind.color())) { append(label) }
        }
    }
    Text(text, style = MaterialTheme.typography.bodySmall)
}

private fun typeCn(type: String): String = TYPE_NAMES_CN[type] ?: type

private fun typeCnJoin(types: List<String>): String =
    types.map { TYPE_NAMES_CN[it] ?: it }.joinToString("")

private fun formatMultiplier(value: Float): String = when (value) {
    0f -> "0"
    0.25f -> "0.25"
    0.5f -> "0.5"
    else -> value.toString()
}

@Composable
private fun ScoreBadge(score: Int) {
    val color = when {
        score >= 70 -> Color(0xFF2E7D32)
        score >= 50 -> Color(0xFFEF6C00)
        else -> Color(0xFF9AA0A6)
    }
    Box(
        Modifier
            .size(34.dp)
            .background(color.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text("$score", color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text,
        Modifier.padding(vertical = 24.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
