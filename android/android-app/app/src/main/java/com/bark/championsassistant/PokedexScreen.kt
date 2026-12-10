package com.bark.championsassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val TYPE_COLORS = mapOf(
    "Normal" to Color(0xFF9FA19F),
    "Fighting" to Color(0xFFFF7F00),
    "Flying" to Color(0xFF81B9EF),
    "Poison" to Color(0xFF9141CB),
    "Ground" to Color(0xFF915121),
    "Rock" to Color(0xFFAFA981),
    "Bug" to Color(0xFF91A119),
    "Ghost" to Color(0xFF704170),
    "Steel" to Color(0xFF60A1B8),
    "Fire" to Color(0xFFE62829),
    "Water" to Color(0xFF2980EF),
    "Grass" to Color(0xFF3FA129),
    "Electric" to Color(0xFFFAC000),
    "Psychic" to Color(0xFFEF4179),
    "Ice" to Color(0xFF3DCEF3),
    "Dragon" to Color(0xFF5060E1),
    "Dark" to Color(0xFF624D4E),
    "Fairy" to Color(0xFFEF70EF),
)

internal val TYPE_NAMES_CN = mapOf(
    "Normal" to "一般",
    "Fighting" to "格斗",
    "Flying" to "飞行",
    "Poison" to "毒",
    "Ground" to "地面",
    "Rock" to "岩石",
    "Bug" to "虫",
    "Ghost" to "幽灵",
    "Steel" to "钢",
    "Fire" to "火",
    "Water" to "水",
    "Grass" to "草",
    "Electric" to "电",
    "Psychic" to "超能力",
    "Ice" to "冰",
    "Dragon" to "龙",
    "Dark" to "恶",
    "Fairy" to "妖精",
)

private val STAT_LABELS = listOf(
    "hp" to "HP",
    "atk" to "攻击",
    "def" to "防御",
    "spa" to "特攻",
    "spd" to "特防",
    "spe" to "速度",
)

/** 招式分类来源：官方客户端给的分类 / 本工程自建的效果分类。 */
private const val TAG_SCOPE_OFFICIAL = "official"
private const val TAG_SCOPE_EFFECT = "effect"

/** 图鉴里的一行：一个图鉴编号 + 它默认展示的形态（坚盾剑怪只显示盾牌形态、谜拟丘只显示普通形态）。 */
internal data class DexEntry(
    val dex: Int?,
    val base: SpeciesFormOption,
    val family: List<SpeciesFormOption>,
)

internal fun buildDexEntries(context: android.content.Context, forms: List<SpeciesFormOption>): List<DexEntry> {
    val byDex = LinkedHashMap<Int, MutableList<SpeciesFormOption>>()
    val withoutDex = ArrayList<SpeciesFormOption>()
    forms.forEach { form ->
        val dex = SpriteAssetCatalog.dex(context, form.species.showdownId)
        if (dex == null) {
            withoutDex += form
        } else {
            byDex.getOrPut(dex) { mutableListOf() } += form
        }
    }
    val entries = byDex.entries.sortedBy { it.key }.map { (dex, group) ->
        DexEntry(dex, baseFormOf(group), group)
    }
    return entries + withoutDex.map { DexEntry(null, it, listOf(it)) }
}

private fun baseFormOf(group: List<SpeciesFormOption>): SpeciesFormOption {
    group.firstOrNull { !it.species.showdownId.contains('-') }?.let { return it }
    group.firstOrNull { it.species.showdownId.endsWith("-Shield", ignoreCase = true) }?.let { return it }
    group.firstOrNull { it.species.showdownId.endsWith("-Eternal", ignoreCase = true) }?.let { return it }
    return group.firstOrNull { !isMegaSpeciesForm(it.species.showdownId) } ?: group.first()
}

@Composable
internal fun PokedexScreen(
    repository: OpponentPresetRepository,
    codex: CodexRepository,
    openSpeciesId: String = "",
    onOpened: () -> Unit = {},
    onOpenUsage: (showdownId: String) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var moveQuery by rememberSaveable { mutableStateOf("") }
    var moveMenuOpen by remember { mutableStateOf(false) }
    var typeMenuOpen by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    var selectedShowdownId by rememberSaveable { mutableStateOf("") }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    var filter by remember { mutableStateOf(DexFilter()) }
    val forms = remember(repository) { repository.allForms }
    val context = LocalContext.current
    // 派生数据（去重后的图鉴行、招式/特性候选）走进程级缓存，切 tab 回来不再重建。
    val snapshot = remember(context, repository) { DexSnapshotCache.of(context, repository) }
    val entries = snapshot.entries
    val moveOptions = snapshot.moveOptions
    val abilityOptions = snapshot.abilityOptions
    val moveCandidates = remember(moveQuery, moveOptions) {
        if (moveQuery.isBlank()) emptyList() else moveOptions.filter { it.matches(moveQuery) }.take(8)
    }
    val selected = forms.firstOrNull { it.species.showdownId == selectedShowdownId }
    // 从「排行」点某只宝可梦跳过来时，直接打开它的详情。
    LaunchedEffect(openSpeciesId) {
        if (openSpeciesId.isNotBlank() && forms.any { it.species.showdownId == openSpeciesId }) {
            selectedShowdownId = openSpeciesId
            onOpened()
        }
    }
    val selectedFamily = remember(selected, forms) {
        selected?.let { repository.formsFor(it.species) }.orEmpty()
            .ifEmpty { entries.firstOrNull { it.base.species.showdownId == selectedShowdownId }?.family.orEmpty() }
    }

    // 系统返回键在详情页要回图鉴列表，而不是直接退出 app。
    // 列表滚动位置提到这一层持有：进详情时列表子树会被移除，状态若留在列表内部就会归零。
    val listState = rememberLazyListState()
    // 反查：招式/特性 → 拥有它的宝可梦（"move" / "ability"）
    var lookupKind by rememberSaveable { mutableStateOf("") }
    var lookupId by rememberSaveable { mutableStateOf("") }
    var lookupLabel by rememberSaveable { mutableStateOf("") }
    // 从反查列表点进某只宝可梦后，返回要回到那张反查列表，而不是图鉴首屏
    var fromLookup by rememberSaveable { mutableStateOf(false) }
    var lastLookupKind by rememberSaveable { mutableStateOf("") }
    var lastLookupId by rememberSaveable { mutableStateOf("") }
    var lastLookupLabel by rememberSaveable { mutableStateOf("") }
    // 搭档 / 对策：从详情页进入，返回时回到详情
    var synergyKind by rememberSaveable { mutableStateOf("") }
    var synergyTargetId by rememberSaveable { mutableStateOf("") }
    // 从搭档/对策列表点进某只宝可梦后，详情页返回要回到那张列表
    var fromSynergy by rememberSaveable { mutableStateOf(false) }
    var lastSynergyKind by rememberSaveable { mutableStateOf("") }
    var lastSynergyTargetId by rememberSaveable { mutableStateOf("") }
    // 招式分类（官方 拳类/球弹类… 与自建 束缚类/折返类…）→ 该分类的招式列表 → 招式 → 会它的宝可梦
    var tagFilter by rememberSaveable { mutableStateOf("") }
    // 分类来源：official=官方分类，effect=自建效果分类。两者的 chip 样式和标题不同。
    var tagScope by rememberSaveable { mutableStateOf(TAG_SCOPE_OFFICIAL) }
    // 打开分类列表时所在的那只宝可梦，逐层返回要回到它的详情
    var tagOwnerId by rememberSaveable { mutableStateOf("") }
    var lastTagFilter by rememberSaveable { mutableStateOf("") }
    var lastTagScope by rememberSaveable { mutableStateOf(TAG_SCOPE_OFFICIAL) }
    val backFromDetail = {
        selectedShowdownId = ""
        when {
            fromSynergy && lastSynergyKind.isNotEmpty() -> {
                synergyKind = lastSynergyKind
                synergyTargetId = lastSynergyTargetId
            }
            fromLookup && lastLookupKind.isNotEmpty() -> {
                lookupKind = lastLookupKind
                lookupId = lastLookupId
                lookupLabel = lastLookupLabel
                tagFilter = lastTagFilter
                tagScope = lastTagScope
                // 用一次就作废：否则从这条链路里再回来时会被反复恢复，两个页面来回跳。
                fromLookup = false
            }
        }
        fromSynergy = false
    }
    // 从分类招式列表退回来源宝可梦：tagOwnerId 同样只能消费一次。
    val backFromTagList = {
        tagFilter = ""
        if (tagOwnerId.isNotEmpty()) {
            selectedShowdownId = tagOwnerId
            tagOwnerId = ""
            fromLookup = false
        }
    }
    BackHandler(
        enabled = lookupKind.isNotEmpty() || tagFilter.isNotEmpty() || synergyKind.isNotEmpty() || selected != null,
    ) {
        when {
            lookupKind.isNotEmpty() -> lookupKind = ""
            tagFilter.isNotEmpty() -> backFromTagList()
            synergyKind.isNotEmpty() -> synergyKind = ""
            else -> backFromDetail()
        }
    }

    if (lookupKind.isNotEmpty()) {
        CrossLookupScreen(
            kind = lookupKind,
            id = lookupId,
            label = lookupLabel,
            repository = repository,
            onBack = { lookupKind = "" },
            onOpenForm = { id ->
                lastLookupKind = lookupKind
                lastLookupId = lookupId
                lastLookupLabel = lookupLabel
                lastTagFilter = tagFilter
                lastTagScope = tagScope
                fromLookup = true
                lookupKind = ""
                tagFilter = ""
                selectedShowdownId = id
            },
        )
        return
    }

    if (tagFilter.isNotEmpty()) {
        TagMovesScreen(
            tag = tagFilter,
            effect = tagScope == TAG_SCOPE_EFFECT,
            codex = codex,
            onBack = { backFromTagList() },
            onOpenMove = { showdownId, label ->
                lookupKind = "move"
                lookupId = showdownId
                lookupLabel = label
            },
            onOpenTag = { nextTag, isEffect ->
                tagFilter = nextTag
                tagScope = if (isEffect) TAG_SCOPE_EFFECT else TAG_SCOPE_OFFICIAL
            },
        )
        return
    }

    val synergyTarget = forms.firstOrNull { it.species.showdownId == synergyTargetId }
    if (synergyKind.isNotEmpty() && synergyTarget != null) {
        SynergyScreen(
            kind = synergyKind,
            target = synergyTarget,
            forms = forms,
            onBack = { synergyKind = "" },
            onOpenForm = { id ->
                lastSynergyKind = synergyKind
                lastSynergyTargetId = synergyTargetId
                fromSynergy = true
                synergyKind = ""
                selectedShowdownId = id
            },
        )
        return
    }

    if (selected != null) {
        PokemonDetailScreen(
            initialForm = selected,
            family = selectedFamily,
            repository = repository,
            codex = codex,
            backLabel = when {
                fromSynergy -> "‹ 返回搭档列表"
                fromLookup -> "‹ 返回列表"
                else -> "‹ 返回图鉴"
            },
            onBack = backFromDetail,
            onLookup = { kind, id, label ->
                lookupKind = kind
                lookupId = id
                lookupLabel = label
            },
            onSynergy = { kind, id ->
                lastSynergyKind = kind
                lastSynergyTargetId = id
                synergyTargetId = id
                synergyKind = kind
            },
            onOpenTag = { tag, effect ->
                tagOwnerId = selectedShowdownId
                tagFilter = tag
                tagScope = if (effect) TAG_SCOPE_EFFECT else TAG_SCOPE_OFFICIAL
            },
            onOpenUsage = onOpenUsage,
        )
        return
    }

    val matched = remember(entries, query, filter) {
        val started = android.os.SystemClock.elapsedRealtime()
        val normalized = query.trim().lowercase()
        val result = entries.mapNotNull { entry ->
            val nameHit = normalized.isEmpty() || entry.family.any { form ->
                form.species.displayName.lowercase().contains(normalized) ||
                    form.species.showdownId.lowercase().contains(normalized) ||
                    form.species.canonicalId.lowercase().contains(normalized)
            }
            if (!nameHit) return@mapNotNull null
            val hits = DexFilterEngine.hits(entry.family, filter)
            if (hits.isEmpty()) null else entry to hits
        }
        android.util.Log.i("DexPerf", "matched ${android.os.SystemClock.elapsedRealtime() - started}ms entries=${entries.size}")
        result
    }

    // 按属性搜时，同一家族里每个命中的形态各占一行（帕底亚肯泰罗三个形态都是格斗，要都列出来）；
    // 只按招式/特性搜时同家族形态的学会表基本一致，一个家族只列一行，免得刷屏。
    // 排序：属性筛选用「纯属性在前」；有种族值条件时按第一条条件的方向排（≥ 从高到低，≤ 从低到高），
    // 相同时再看图鉴编号。
    val rows = remember(matched, filter.types, filter.isEmpty, filter.stats) {
        val expanded = matched.flatMap { (entry, hits) ->
            val chosen = if (filter.types.isEmpty() && !filter.isEmpty) hits.take(1) else hits
            chosen.map { hit -> Triple(entry, hit.form, hit.typeCount) }
        }
        val statCondition = filter.stats.firstOrNull()
        if (filter.types.isEmpty() && statCondition == null) {
            expanded
        } else {
            val typeFirst = filter.types.isNotEmpty()
            val statKey = statCondition?.stat?.key
            val descending = statCondition?.op != StatOp.LE
            expanded.sortedWith(
                Comparator<Triple<DexEntry, SpeciesFormOption, Int>> { a, b ->
                    var result = 0
                    if (typeFirst) result = a.third.compareTo(b.third)
                    if (result == 0 && statKey != null) {
                        val aValue = a.second.baseStats.asMap()[statKey]?.toIntOrNull() ?: 0
                        val bValue = b.second.baseStats.asMap()[statKey]?.toIntOrNull() ?: 0
                        result = if (descending) bValue.compareTo(aValue) else aValue.compareTo(bValue)
                    }
                    if (result == 0) {
                        result = (a.first.dex ?: Int.MAX_VALUE).compareTo(b.first.dex ?: Int.MAX_VALUE)
                    }
                    result
                },
            )
        }
    }

    val filterSummary = remember(filter, moveOptions, abilityOptions) {
        buildList {
            if (filter.types.isNotEmpty()) {
                add("属性 " + filter.types.joinToString(" / ") { TYPE_NAMES_CN[it] ?: it } +
                    if (filter.types.size == 2) "（完全一致）" else "")
            }
            if (filter.moves.isNotEmpty()) {
                val names = filter.moves.map { id ->
                    moveOptions.firstOrNull { it.showdownId == id }?.label ?: id
                }
                add("招式 " + names.joinToString(if (filter.moveMode == MatchMode.AND) " 且 " else " 或 "))
            }
            if (filter.abilities.isNotEmpty()) {
                val names = filter.abilities.map { id ->
                    abilityOptions.firstOrNull { it.showdownId == id }?.label ?: id
                }
                add("特性 " + names.joinToString(" 且 "))
            }
            if (filter.stats.isNotEmpty()) {
                add("种族值 " + filter.stats.joinToString("、") { it.summary })
            }
        }.joinToString(" · ")
    }

    if (filterOpen) {
        DexFilterPage(
            filter = filter,
            moveOptions = moveOptions,
            abilityOptions = abilityOptions,
            matchCount = rows.size,
            onFilterChange = { filter = it },
            onDismiss = { filterOpen = false },
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 第一行：名字 + 招式（招式是单选，选中即筛）
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("宝可梦名字") },
                )
                Box(Modifier.weight(1f)) {
                    val selectedMoveLabel = filter.moves.firstOrNull()?.let { id ->
                        val name = moveOptions.firstOrNull { it.showdownId == id }?.label ?: id
                        if (filter.moves.size > 1) "$name 等 ${filter.moves.size} 招" else name
                    }.orEmpty()
                    OutlinedTextField(
                        value = if (filter.moves.isEmpty()) moveQuery else selectedMoveLabel,
                        onValueChange = { input ->
                            moveQuery = input
                            moveMenuOpen = true
                            // 手动输入视为重新选，先清掉已选招式（含高级搜索里选的多招）
                            if (filter.moves.isNotEmpty()) filter = filter.copy(moves = emptyList())
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("招式") },
                        trailingIcon = if (filter.moves.isNotEmpty()) {
                            {
                                TextButton(onClick = {
                                    filter = filter.copy(moves = emptyList())
                                    moveQuery = ""
                                }) { Text("×") }
                            }
                        } else {
                            null
                        },
                    )
                    DropdownMenu(
                        expanded = moveMenuOpen && moveCandidates.isNotEmpty(),
                        onDismissRequest = { moveMenuOpen = false },
                    ) {
                        moveCandidates.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    filter = filter.copy(moves = listOf(option.showdownId))
                                    moveQuery = ""
                                    moveMenuOpen = false
                                    keyboard?.hide()
                                },
                            )
                        }
                    }
                }
            }
            // 第二行：属性下拉（多选，最多 2 个）+ 高级搜索靠右
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    OutlinedButton(
                        onClick = { typeMenuOpen = true },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(
                            if (filter.types.isEmpty()) {
                                "属性 ▾"
                            } else {
                                "属性 " + filter.types.joinToString("/") { TYPE_NAMES_CN[it] ?: it } + " ▾"
                            },
                        )
                    }
                    DropdownMenu(
                        expanded = typeMenuOpen,
                        onDismissRequest = { typeMenuOpen = false },
                    ) {
                        Column(
                            Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TYPE_NAMES_CN.keys.chunked(3).forEach { rowTypes ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    rowTypes.forEach { type ->
                                        val selected = type in filter.types
                                        TypeChip(
                                            type = type,
                                            selected = selected,
                                            modifier = Modifier.width(74.dp),
                                            onClick = {
                                                val next = if (selected) {
                                                    filter.types - type
                                                } else if (filter.types.size >= 2) {
                                                    filter.types
                                                } else {
                                                    filter.types + type
                                                }
                                                filter = filter.copy(types = next)
                                            },
                                        )
                                    }
                                    repeat(3 - rowTypes.size) { Spacer(Modifier.width(74.dp)) }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { filterOpen = true }, shape = RoundedCornerShape(10.dp)) {
                    Text(if (filter.activeCount == 0) "高级搜索" else "高级搜索 ${filter.activeCount}")
                }
            }
            if (!filter.isEmpty) {
                Text(
                    filterSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF2F6F4E),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider()
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(rows, key = { it.first.base.species.showdownId + "|" + it.second.species.showdownId }) { (_, form, _) ->
                PokedexRow(form) {
                    fromLookup = false
                    selectedShowdownId = form.species.showdownId
                }
            }
            item {
                Text(
                    if (rows.isEmpty()) "没有匹配的宝可梦。" else "共 ${rows.size} 条",
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PokedexRow(form: SpeciesFormOption, onClick: () -> Unit) {
    val total = form.baseStats.asMap().values.sumOf { it.toIntOrNull() ?: 0 }
    val context = LocalContext.current
    val dexLabel = remember(form.species.showdownId) {
        SpriteAssetCatalog.dexLabel(context, form.species.showdownId)
    }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PokemonAvatar(
                showdownId = form.species.showdownId,
                displayName = form.species.displayName,
                size = 74.dp,
                fallbackColor = TYPE_COLORS[form.types.firstOrNull()] ?: Color(0xFF9FA19F),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (dexLabel != null) DexNumberBadge(dexLabel)
                Text(
                    form.species.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    form.types.forEach { type ->
                        TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 64.dp).height(26.dp))
                    }
                }
                Text(
                    "种族值 $total · ${form.abilities.take(2).joinToString(" / ") { it.displayName }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DexNumberBadge(label: String) {
    Box(
        Modifier.background(Color(0xFFEDEFF3), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFF5A5F66))
    }
}

@Composable
private fun PokemonDetailScreen(
    initialForm: SpeciesFormOption,
    family: List<SpeciesFormOption>,
    repository: OpponentPresetRepository,
    codex: CodexRepository,
    backLabel: String,
    onBack: () -> Unit,
    onLookup: (kind: String, id: String, label: String) -> Unit,
    onSynergy: (kind: String, showdownId: String) -> Unit,
    onOpenTag: (tag: String, effect: Boolean) -> Unit,
    onOpenUsage: (showdownId: String) -> Unit = {},
) {
    var shapeId by rememberSaveable(initialForm.species.showdownId) { mutableStateOf(initialForm.species.showdownId) }
    val form = family.firstOrNull { it.species.showdownId == shapeId } ?: initialForm
    val shapeOptions = remember(family) {
        family.sortedWith(compareBy<SpeciesFormOption> { isMegaSpeciesForm(it.species.showdownId) })
    }
    var moveFilter by rememberSaveable { mutableStateOf("全部") }
    var detailMove by remember { mutableStateOf<MoveValue?>(null) }
    var detailAbility by remember { mutableStateOf<Pair<EntityValue, AbilityCodex?>?>(null) }
    val moves = remember(form) {
        // 与计算器选招一致：本系优先 → 同属性相邻 → 威力降序 → 名称
        sortMovesForPicker(form.learnableMoves, form.types, repository::moveTypeFor)
    }
    val filteredMoves = remember(moves, moveFilter) {
        if (moveFilter == "全部") moves else moves.filter {
            categoryLabel(repository.moveCategoryFor(it)) == moveFilter
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text(backLabel) }
            val context = LocalContext.current
            val dexLabel = remember(form.species.showdownId) {
                SpriteAssetCatalog.dexLabel(context, form.species.showdownId)
            }
            val jaName = remember(form.species.showdownId) {
                SpeciesLocalization.jaNameFor(context, form.species.showdownId)
            }
            var showShiny by rememberSaveable(form.species.showdownId) { mutableStateOf(false) }
            val hasShiny = remember(form.species.showdownId) {
                SpriteAssetCatalog.hasShiny(context, form.species.showdownId)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PokemonAvatar(
                    showdownId = form.species.showdownId,
                    displayName = form.species.displayName,
                    size = 96.dp,
                    shiny = showShiny,
                    fallbackColor = TYPE_COLORS[form.types.firstOrNull()] ?: Color(0xFF9FA19F),
                    modifier = if (hasShiny) Modifier.clickable { showShiny = !showShiny } else Modifier,
                )
                Spacer(Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        dexLabel?.let { DexNumberBadge(it) }
                        if (showShiny) {
                            Text(
                                "异色",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFB8860B),
                                modifier = Modifier
                                    .background(Color(0xFFFFF3C4), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        form.species.displayName,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CopyableName(form.species.showdownId)
                        jaName?.let { CopyableName(it) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        form.types.forEach { type ->
                            TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 60.dp).height(26.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSynergy("partner", form.species.showdownId) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("找搭档") }
                        OutlinedButton(
                            onClick = { onSynergy("counter", form.species.showdownId) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("查对策") }
                        OutlinedButton(
                            onClick = { onOpenUsage(form.species.showdownId) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("使用率") }
                    }
                }
            }
        }
        if (shapeOptions.size > 1) {
            item {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "形态（${shapeOptions.size}）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            shapeOptions.forEach { option ->
                                FilterChip(
                                    selected = option.species.showdownId == form.species.showdownId,
                                    onClick = { shapeId = option.species.showdownId },
                                    label = { Text(option.species.displayName) },
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("种族值", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    STAT_LABELS.forEach { (key, label) ->
                        val value = form.baseStats.asMap()[key].orEmpty().ifBlank { "—" }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.width(48.dp), style = MaterialTheme.typography.bodyMedium)
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(8.dp)
                                    .background(Color(0xFFE8EAEF), RoundedCornerShape(4.dp)),
                            ) {
                                val bar = ((value.toIntOrNull() ?: 0) / 160f).coerceIn(0f, 1f)
                                Box(
                                    Modifier
                                        .fillMaxWidth(bar)
                                        .height(8.dp)
                                        .background(statColor(value.toIntOrNull() ?: 0), RoundedCornerShape(4.dp)),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(value, Modifier.width(34.dp), fontWeight = FontWeight.Bold)
                        }
                    }
                    val total = form.baseStats.asMap().values.sumOf { it.toIntOrNull() ?: 0 }
                    HorizontalDivider()
                    Text("合计 $total", fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("特性", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    form.abilities.forEach { ability ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { detailAbility = ability to codex.abilityFor(ability.showdownId) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "· ${ability.displayName}",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text("›", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF9AA0A6))
                        }
                    }
                    if (form.abilities.isEmpty()) Text("无可用特性")
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "物理", "特殊", "变化").forEach { label ->
                    FilterChip(
                        selected = moveFilter == label,
                        onClick = { moveFilter = label },
                        label = { Text(label) },
                    )
                }
            }
        }
        items(filteredMoves, key = { it.entity.showdownId }) { move ->
            MoveRow(move, repository, codex) { detailMove = move }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    detailMove?.let { move ->
        MoveDetailDialog(
            name = move.entity.displayName,
            type = repository.moveTypeFor(move),
            category = repository.moveCategoryFor(move),
            power = move.basePower,
            codex = codex.moveFor(move.entity.showdownId),
            onDismiss = { detailMove = null },
            onLookup = { onLookup("move", move.entity.showdownId, move.entity.displayName) },
            onOpenTag = { tag, effect ->
                detailMove = null
                onOpenTag(tag, effect)
            },
        )
    }
    detailAbility?.let { (ability, entry) ->
        AbilityDetailDialog(
            ability = ability,
            codex = entry,
            onDismiss = { detailAbility = null },
            onLookup = { onLookup("ability", ability.showdownId, ability.displayName) },
        )
    }
}

@Composable
private fun MoveRow(
    move: MoveValue,
    repository: OpponentPresetRepository,
    codex: CodexRepository,
    onClick: () -> Unit,
) {
    val category = repository.moveCategoryFor(move)
    val entry = codex.moveFor(move.entity.showdownId)
    Card(
            Modifier.fillMaxWidth().clickable(onClick = onClick),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TypeBadge(
                repository.moveTypeFor(move) ?: "Normal",
                compact = true,
                modifier = Modifier.widthIn(min = 52.dp).height(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(move.entity.displayName, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            entry?.changeTag?.takeIf { it.isNotBlank() }?.let { ChangeTagBadge(it) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MoveClassIcon(
                    categoryIconKey(category),
                    12.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(2.dp))
                Text(categoryLabel(category), style = MaterialTheme.typography.bodySmall)
            }
            if (category != "Status") {
                Spacer(Modifier.width(10.dp))
                Text(
                    "威力 ${move.basePower ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text("›", style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA0A6))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoveDetailDialog(
    name: String,
    type: String?,
    category: String,
    power: Int?,
    codex: MoveCodex?,
    onDismiss: () -> Unit,
    onLookup: () -> Unit,
    onOpenTag: (tag: String, effect: Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                onLookup()
            }) { Text("谁会这招 ›") }
        },
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TypeBadge(type ?: codex?.type ?: "Normal")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MoveClassIcon(
                            categoryIconKey(category),
                            14.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(categoryLabel(category), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                val powerValue = power?.takeIf { it > 0 } ?: codex?.power?.takeIf { it > 0 }
                DetailLine("威力", if (powerValue != null) "$powerValue" else "—")
                DetailLine("命中", codex?.accuracy?.let { if (it > 0) "$it" else "—" } ?: "—")
                DetailLine("PP", codex?.pp?.let { if (it > 0) "$it" else "—" } ?: "—")
                codex?.target?.takeIf { it.isNotBlank() }?.let { DetailLine("对象", it) }
                val priority = codex?.priority ?: 0
                if (priority != 0) DetailLine("优先度", if (priority > 0) "+$priority" else "$priority")
                val officialTags = codex?.tags.orEmpty().filter { it.isNotBlank() }.distinct()
                val effectTags = codex?.effectTags.orEmpty().filter { it.isNotBlank() }.distinct()
                val contacts = listOf("接触").takeIf { codex?.contact == true }.orEmpty()
                if (contacts.isNotEmpty() || officialTags.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.Top) {
                        TagLabel("官方分类")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            contacts.forEach { MoveTagChip(it, onClick = null) }
                            officialTags.forEach { tag ->
                                MoveTagChip(tag) { onOpenTag(tag, false) }
                            }
                        }
                    }
                }
                // 自建「效果分类」另起一行，视觉上和官方分类区分（灰蓝底），避免被当成官方数据。
                if (effectTags.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.Top) {
                        TagLabel("效果分类")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            effectTags.forEach { tag ->
                                MoveTagChip(tag, effect = true) { onOpenTag(tag, true) }
                            }
                        }
                    }
                }
                val changeLine = codex?.let { entry ->
                    listOf(entry.changeTag, entry.changeNote).filter { it.isNotBlank() }.joinToString(" · ")
                }.orEmpty()
                if (changeLine.isNotBlank()) DetailLine("版本", changeLine)
                HorizontalDivider()
                Text(
                    codex?.description?.takeIf { it.isNotBlank() } ?: "官方客户端未提供该招式说明。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
    )
}

@Composable
private fun AbilityDetailDialog(
    ability: EntityValue,
    codex: AbilityCodex?,
    onDismiss: () -> Unit,
    onLookup: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                onLookup()
            }) { Text("谁有这特性 ›") }
        },
        title = { Text(ability.displayName, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                codex?.description?.takeIf { it.isNotBlank() } ?: "官方客户端未提供该特性说明。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
    )
}

@Composable
private fun CrossLookupScreen(
    kind: String,
    id: String,
    label: String,
    repository: OpponentPresetRepository,
    onBack: () -> Unit,
    onOpenForm: (String) -> Unit,
) {
    val context = LocalContext.current
    val target = remember(id) { normalizeShowdownId(id) }
    val forms = remember(kind, target, repository) {
        val all = repository.allForms
        val hits = all.filter { form ->
            if (kind == "move") {
                form.learnableMoves.any { normalizeShowdownId(it.entity.showdownId) == target }
            } else {
                form.abilities.any { normalizeShowdownId(it.showdownId) == target }
            }
        }
        // 招式池同一家族一致，只留基础形态一行；特性按形态区分（超级形态可能换特性），全部保留。
        if (kind == "move") hits.groupBy { it.familyId }.values.map { baseFormOf(it) } else hits
    }
    val ordered = remember(forms, context) {
        forms.sortedWith(
            compareBy<SpeciesFormOption> { form ->
                SpriteAssetCatalog.dexLabel(context, form.species.showdownId)
                    ?.filter(Char::isDigit)?.toIntOrNull() ?: Int.MAX_VALUE
            }.thenBy { it.species.displayName },
        )
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("‹ 返回")
            }
            Text(
                if (kind == "move") "会用「$label」的宝可梦" else "拥有特性「$label」的宝可梦",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (ordered.isEmpty()) "没有匹配的宝可梦。" else "共 ${ordered.size} 只，点击查看详情",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(ordered.size) { index ->
                val form = ordered[index]
                PokedexRow(form) { onOpenForm(form.species.showdownId) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

/** 招式分类的小胶囊：官方分类蓝底可点，「接触」灰底纯说明，自建效果分类用灰蓝底。 */
@Composable
private fun MoveTagChip(text: String, effect: Boolean = false, onClick: (() -> Unit)? = null) {
    val clickable = onClick != null
    val container = when {
        !clickable -> Color(0xFFEFF1F4)
        effect -> Color(0xFF37474F).copy(alpha = 0.10f)
        else -> Color(0xFF1A73E8).copy(alpha = 0.10f)
    }
    val content = when {
        !clickable -> MaterialTheme.colorScheme.onSurfaceVariant
        effect -> Color(0xFF37474F)
        else -> Color(0xFF1A73E8)
    }
    Box(
        Modifier
            .clickable(enabled = clickable) { onClick?.invoke() }
            .background(container, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = content)
    }
}

@Composable
private fun TagLabel(text: String) {
    Text(
        text,
        Modifier.width(60.dp).padding(top = 3.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 某一分类下的全部招式（官方 拳类/球弹类… 或自建 束缚类/折返类…）。 */
@Composable
private fun TagMovesScreen(
    tag: String,
    effect: Boolean,
    codex: CodexRepository,
    onBack: () -> Unit,
    onOpenMove: (showdownId: String, label: String) -> Unit,
    onOpenTag: (tag: String, effect: Boolean) -> Unit,
) {
    var detailMove by remember { mutableStateOf<MoveCodex?>(null) }
    val moves = remember(tag, effect, codex) {
        val source = if (effect) codex.movesWithEffectTag(tag) else codex.movesWithTag(tag)
        source.sortedWith(
            compareBy<MoveCodex> { it.type }.thenBy { it.name },
        )
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            TextButton(
                onClick = onBack,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            ) { Text("‹ 返回") }
            Text(
                "${tag}招式",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (moves.isEmpty()) "没有该分类的招式。" else "共 ${moves.size} 个，点击查看详情",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(moves, key = { it.showdownId }) { move ->
                Card(
                    Modifier.fillMaxWidth().clickable { detailMove = move },
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TypeBadge(
                            move.type,
                            compact = true,
                            modifier = Modifier.widthIn(min = 52.dp).height(22.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            move.name,
                            Modifier.weight(1f),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        MoveClassIcon(
                            categoryIconKey(move.category),
                            12.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(categoryLabel(move.category), style = MaterialTheme.typography.bodySmall)
                        if (move.category != "Status") {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "威力 ${move.power}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("›", style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA0A6))
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    detailMove?.let { move ->
        MoveDetailDialog(
            name = move.name,
            type = move.type,
            category = move.category,
            power = move.power,
            codex = move,
            onDismiss = { detailMove = null },
            onLookup = {
                detailMove = null
                onOpenMove(move.showdownId, move.name)
            },
            onOpenTag = { nextTag, isEffect ->
                detailMove = null
                onOpenTag(nextTag, isEffect)
            },
        )
    }
}

@Composable
private fun ChangeTagBadge(tag: String) {    val color = if (tag == "新") Color(0xFFE8710A) else Color(0xFF1A73E8)
    Box(
        Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(tag, color = color, style = MaterialTheme.typography.labelSmall)
    }
}

/** 英文名/日文名：点一下复制全文，方便拿去查资料。 */
@Composable
private fun CopyableName(text: String) {
    val context = LocalContext.current
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("pokemon-name", text))
            Toast.makeText(context, "已复制 $text", Toast.LENGTH_SHORT).show()
        },
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.width(52.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun TypeBadge(
    type: String,
    compact: Boolean = false,
    wide: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .then(if (wide) Modifier.height(30.dp) else Modifier)
            .background(TYPE_COLORS[type] ?: Color(0xFF555555), RoundedCornerShape(if (wide) 8.dp else 4.dp))
            .padding(horizontal = if (compact) 6.dp else 10.dp, vertical = if (compact) 2.dp else 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TypeIcon(
                type = type,
                size = when {
                    wide -> 18.dp
                    compact -> 10.dp
                    else -> 13.dp
                },
                modifier = Modifier.padding(end = if (compact) 3.dp else 4.dp),
            )
            Text(
                TYPE_NAMES_CN[type] ?: type,
                color = Color.White,
                style = if (wide) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelSmall,
                fontWeight = if (wide) FontWeight.Bold else null,
            )
        }
    }
}

internal fun categoryLabel(category: String): String = when (category) {
    "Physical" -> "物理"
    "Special" -> "特殊"
    else -> "变化"
}

internal fun categoryIconKey(category: String): String = when (category) {
    "Physical" -> "physical"
    "Special" -> "special"
    else -> "status"
}

private fun categoryOrder(category: String): Int = when (category) {
    "Physical" -> 0
    "Special" -> 1
    else -> 2
}

private fun statColor(value: Int): Color = when {
    value >= 130 -> Color(0xFF4CAF50)
    value >= 100 -> Color(0xFF8BC34A)
    value >= 70 -> Color(0xFFFFC107)
    value >= 45 -> Color(0xFFFF9800)
    else -> Color(0xFFF44336)
}
