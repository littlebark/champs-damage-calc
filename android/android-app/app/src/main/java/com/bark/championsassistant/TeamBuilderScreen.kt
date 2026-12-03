package com.bark.championsassistant

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 组队测试：6 只阵容 + 20 个三只组合的轮转检查。
 *
 * 不做总分。每只组合只回答三个问题：弱点有没有人接、有没有两只以上共弱同一属性、
 * 有没有被单一属性打穿。
 */
@Composable
internal fun TeamBuilderScreen(
    repository: OpponentPresetRepository,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { TeamLineupStore(context) }
    val forms = remember(repository) { repository.allForms }
    val formsById = remember(forms) { forms.associateBy { it.species.showdownId } }
    var lineup by remember { mutableStateOf(store.load()) }
    var pickingSlot by remember { mutableStateOf(-1) }
    var expandedCombo by remember { mutableStateOf("") }

    BackHandler(enabled = pickingSlot < 0) { onBack() }

    val members = remember(lineup, formsById) {
        lineup.mapNotNull { id -> formsById[id] }.map { form ->
            TeamMember(
                showdownId = form.species.showdownId,
                name = form.species.displayName,
                types = form.types,
                abilityIds = form.abilities.map { it.showdownId },
            )
        }
    }
    val chart = remember { TypeChartCatalog.chart(context) }
    val abilityTable = remember { TypeChartCatalog.abilityTable(context) }
    val combos = remember(members) {
        if (members.size >= ComboAnalyzer.SIZE) ComboAnalyzer.allCombos(chart, abilityTable, members) else emptyList()
    }

    fun updateSlot(index: Int, showdownId: String?) {
        val next = lineup.toMutableList()
        while (next.size <= index) next += ""
        next[index] = showdownId.orEmpty()
        lineup = next.filter { it.isNotBlank() }
        store.save(lineup)
    }

    fun removeSlot(index: Int) {
        val next = lineup.toMutableList()
        if (index in next.indices) next.removeAt(index)
        lineup = next
        store.save(lineup)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("组队测试", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "6 选 3：只看哪三只能互相轮转、不被一个属性打穿。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        item {
            Text(
                "阵容 ${lineup.size}/6",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (0 until 6).chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { index ->
                            val form = lineup.getOrNull(index)?.let { formsById[it] }
                            SlotCard(
                                form = form,
                                modifier = Modifier.weight(1f),
                                onPick = { pickingSlot = index },
                                onClear = { removeSlot(index) },
                            )
                        }
                    }
                }
            }
        }

        if (members.size < ComboAnalyzer.SIZE) {
            item {
                Text(
                    "至少选 3 只，才能开始组合测试。",
                    Modifier.padding(vertical = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val usable = combos.count { it.usable }
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    "三只组合（${combos.size} 组，${usable} 组可用）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "可用 = 没有被单一属性打穿；有缺口但不致命的排在中间。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(combos, key = { it.members.joinToString("/") { m -> m.showdownId } }) { report ->
                ComboCard(
                    report = report,
                    expanded = expandedCombo == report.members.joinToString("/") { it.showdownId },
                    onClick = {
                        val key = report.members.joinToString("/") { it.showdownId }
                        expandedCombo = if (expandedCombo == key) "" else key
                    },
                )
            }
        }
    }

    if (pickingSlot >= 0) {
        PokemonPickerDialog(
            forms = forms,
            currentIds = lineup.toSet(),
            onDismiss = { pickingSlot = -1 },
            onPick = { id ->
                updateSlot(pickingSlot, id)
                pickingSlot = -1
            },
        )
    }
}

@Composable
private fun SlotCard(
    form: SpeciesFormOption?,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Card(
        modifier.clickable(onClick = onPick),
        colors = CardDefaults.cardColors(
            containerColor = if (form == null) Color(0xFFF2F4F8) else Color(0xFFFFFFFF),
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        if (form == null) {
            Box(
                Modifier.fillMaxWidth().height(58.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("+ 添加", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PokemonAvatar(
                        showdownId = form.species.showdownId,
                        displayName = form.species.displayName,
                        size = 30.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        form.species.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onClear,
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                    ) { Text("×", style = MaterialTheme.typography.titleMedium) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    form.types.forEach { type ->
                        TypeBadge(
                            type,
                            compact = true,
                            modifier = Modifier.widthIn(min = 40.dp).height(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComboCard(
    report: ComboAnalyzer.Report,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val (label, color) = when (report.status) {
        ComboAnalyzer.Status.GOOD -> "可用" to Color(0xFF2E7D32)
        ComboAnalyzer.Status.WARN -> "有缺口" to Color(0xFFEF6C00)
        ComboAnalyzer.Status.BAD -> "会被打穿" to Color(0xFFC62828)
    }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(9.dp)
                        .background(color, CircleShape),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    report.members.joinToString(" / ") { it.name },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(label, color = color, style = MaterialTheme.typography.labelMedium)
            }
            if (report.piercedTypes.isNotEmpty()) {
                Text(
                    "被 ${report.piercedTypes.joinToString("、") { typeCnOf(it) }} 打穿：两只以上怕，且无人接",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFC62828),
                )
            }
            val shared = report.sharedWeaknesses.filterNot { report.piercedTypes.contains(it) }
            if (shared.isNotEmpty()) {
                Text(
                    "共弱 ${shared.joinToString("、") { typeCnOf(it) }}（有人接）",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF4A6572),
                )
            }
            if (report.gaps.isNotEmpty()) {
                val text = report.gaps.joinToString("  ") { gap ->
                    "${report.members[gap.memberIndex].name} 怕 ${typeCnOf(gap.attackType)}"
                }
                Text(
                    "缺口：$text",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF4A6572),
                )
            }
            if (expanded) {
                Text(
                    "详细：轮转要求每只的每个弱点都有人 ≤0.5 接；共弱超过 2 只且无人接即为打穿。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PokemonPickerDialog(
    forms: List<SpeciesFormOption>,
    currentIds: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, forms) {
        val q = query.trim()
        if (q.isEmpty()) forms.take(200) else forms.filter { form ->
            form.species.displayName.contains(q, ignoreCase = true) ||
                form.species.showdownId.contains(q, ignoreCase = true)
        }.take(200)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text("选择宝可梦") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("搜索名字") },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(filtered, key = { it.species.showdownId }) { form ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !currentIds.contains(form.species.showdownId)) {
                                    onPick(form.species.showdownId)
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PokemonAvatar(
                                showdownId = form.species.showdownId,
                                displayName = form.species.displayName,
                                size = 32.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                form.species.displayName,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (currentIds.contains(form.species.showdownId)) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            form.types.forEach { type ->
                                TypeBadge(
                                    type,
                                    compact = true,
                                    modifier = Modifier.widthIn(min = 34.dp).height(16.dp).padding(start = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

internal fun typeCnOf(type: String): String = TYPE_NAMES_CN[type] ?: type
