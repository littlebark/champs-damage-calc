package com.bark.championsassistant

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 一只宝可梦在游戏对战里的实际用法：招式 → 道具 → 特性 → 性格 → 队友 → 能力加点。
 * 名次、百分比都照接口原样显示，不做推算；队友那一档接口本身不给百分比，所以只列人。
 * 名字、图标、招式说明都复用图鉴与道具库里的既有数据，点一行弹详情。
 */
@Composable
internal fun UsageDetailScreen(
    showdownId: String,
    repository: OpponentPresetRepository,
    codex: CodexRepository,
    initialSeason: String = UsageRepository.CURRENT_SEASON,
    onOpenSpecies: (showdownId: String) -> Unit = {},
) {
    val context = LocalContext.current
    val usageRepository = remember(context) { UsageRepository(context) }
    val formsById = remember(repository) {
        repository.allForms.associateBy { normalizeShowdownId(it.species.showdownId) }
    }
    val form = formsById[normalizeShowdownId(showdownId)]
    var format by rememberSaveable { mutableStateOf("Singles") }
    var season by rememberSaveable { mutableStateOf(initialSeason) }
    var seasons by remember { mutableStateOf(listOf(UsageRepository.CURRENT_SEASON)) }
    var detail by remember { mutableStateOf<UsageDetail?>(null) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var moveTarget by remember { mutableStateOf<String?>(null) }
    var itemTarget by remember { mutableStateOf<String?>(null) }
    var abilityTarget by remember { mutableStateOf<String?>(null) }
    val rank = remember(format, season, detail) {
        usageRepository.cached(format, season)?.entries?.firstOrNull {
            normalizeShowdownId(it.showdownId) == normalizeShowdownId(showdownId)
        }?.position
    }

    LaunchedEffect(showdownId, format, season, reloadKey) {
        loading = true
        message = null
        val result = withContext(Dispatchers.IO) {
            runCatching { usageRepository.loadDetail(format, season, showdownId, force = reloadKey > 0) }
        }
        result
            .onSuccess { detail = it }
            .onFailure { error ->
                message = "获取失败：${error.message ?: "网络不可用"}"
                detail = usageRepository.cachedDetail(format, season, showdownId)
            }
        loading = false
    }

    // 赛季下拉的选项来自排行缓存；没缓存过就先只有当前赛季。
    LaunchedEffect(format, season, detail) {
        seasons = usageRepository.seasons(format)
    }

    val dexLabel = remember(showdownId) { SpriteAssetCatalog.dexLabel(context, showdownId) }
    val displayName = form?.species?.displayName ?: showdownId

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PokemonAvatar(
                    showdownId = showdownId,
                    displayName = displayName,
                    size = 76.dp,
                    fallbackColor = TYPE_COLORS[form?.types?.firstOrNull()] ?: Color(0xFF9FA19F),
                )
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            displayName,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (dexLabel != null) {
                            Spacer(Modifier.width(6.dp))
                            Text(dexLabel, style = MaterialTheme.typography.labelMedium, color = Color(0xFF8A9099))
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        form?.types?.forEach { type ->
                            TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 54.dp).height(24.dp))
                        }
                        if (rank != null) {
                            Box(
                                Modifier
                                    .background(Color(0xFF1A73E8).copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    "第 $rank 名",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF1A73E8),
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = format == "Singles",
                    onClick = { format = "Singles" },
                    label = { Text("单打") },
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = format == "Doubles",
                    onClick = { format = "Doubles" },
                    label = { Text("双打") },
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { reloadKey += 1 }) { Text("刷新") }
            }
            UsageSeasonSelector(
                seasons = seasons,
                selected = season,
                onSelect = { season = it },
            )
            Spacer(Modifier.height(6.dp))
            val current = detail
            Text(
                when {
                    loading -> "正在获取使用数据…"
                    current != null -> buildString {
                        append("赛季 ${current.season}")
                        if (current.season != UsageRepository.CURRENT_SEASON) append(" · 赛季收尾快照")
                        append(" · ${current.rows.size} 条")
                        if (current.offline) append(" · 随安装包内置") else if (current.viaRelay) append(" · 经中转")
                    }
                    else -> "暂无使用数据"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB3261E))
            }
        }

        val current = detail
        if (loading && current == null) {
            item {
                Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else if (current != null) {
            usageSection(
                title = "常用招式",
                rows = current.rowsOf("move"),
            ) { row ->
                val move = codex.moveFor(row.name)
                val type = move?.type
                UsageDataRow(
                    title = move?.name ?: row.name,
                    percent = row.percentage,
                    leading = {
                        TypeBadge(
                            type ?: "Normal",
                            compact = true,
                            modifier = Modifier.widthIn(min = 52.dp).height(22.dp),
                        )
                    },
                    onClick = { moveTarget = row.name },
                )
            }
            usageSection(
                title = "道具",
                rows = current.rowsOf("held_item"),
            ) { row ->
                val item = codex.itemFor(row.name)
                UsageDataRow(
                    title = item?.name ?: row.name,
                    percent = row.percentage,
                    leading = { ItemAvatar(item?.icon.orEmpty(), item?.name ?: row.name, size = 26.dp) },
                    onClick = { itemTarget = row.name },
                )
            }
            usageSection(
                title = "特性",
                rows = current.rowsOf("ability"),
            ) { row ->
                val ability = codex.abilityFor(row.name)
                UsageDataRow(
                    title = ability?.name ?: row.name,
                    percent = row.percentage,
                    onClick = { abilityTarget = row.name },
                )
            }
            usageSection(
                title = "性格",
                rows = current.rowsOf("stat_alignment"),
            ) { row ->
                UsageDataRow(
                    title = natureName(row.name),
                    subtitle = natureArrow(row),
                    percent = row.percentage,
                )
            }
            usageSection(
                title = "队友",
                rows = current.rowsOf("teammate"),
                showBar = false,
            ) { row ->
                val mate = formsById[normalizeShowdownId(row.name)]
                val mateName = mate?.species?.displayName ?: row.name
                UsageDataRow(
                    title = mateName,
                    percent = null,
                    leading = {
                        PokemonAvatar(
                            showdownId = mate?.species?.showdownId ?: row.name,
                            displayName = mateName,
                            size = 30.dp,
                            fallbackColor = TYPE_COLORS[mate?.types?.firstOrNull()] ?: Color(0xFFE3E5EA),
                        )
                    },
                    trailing = "›",
                    onClick = { onOpenSpecies(mate?.species?.showdownId ?: row.name) },
                )
            }
            usageSection(
                title = "能力加点",
                rows = current.rowsOf("stat_points"),
            ) { row ->
                UsageDataRow(
                    title = statPointsText(row),
                    subtitle = row.percentage?.let { formatPercent(it) }.orEmpty(),
                    percent = null,
                )
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    moveTarget?.let { raw ->
        val move = codex.moveFor(raw)
        MoveUsageDialog(
            name = move?.name ?: raw,
            move = move,
            onDismiss = { moveTarget = null },
        )
    }
    itemTarget?.let { raw ->
        val item = codex.itemFor(raw)
        ItemUsageDialog(
            name = item?.name ?: raw,
            item = item,
            onDismiss = { itemTarget = null },
        )
    }
    abilityTarget?.let { raw ->
        val ability = codex.abilityFor(raw)
        AbilityUsageDialog(
            name = ability?.name ?: raw,
            ability = ability,
            onDismiss = { abilityTarget = null },
        )
    }
}

private fun LazyListScope.usageSection(
    title: String,
    rows: List<UsageDetailRow>,
    showBar: Boolean = true,
    content: @Composable (UsageDetailRow) -> Unit,
) {
    if (rows.isEmpty()) return
    item(key = "head-$title") {
        Text(
            "$title（${rows.size}）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    item(key = "card-$title") {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                rows.forEachIndexed { index, row ->
                    if (index > 0) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFF0F2F5)))
                    }
                    Column {
                        content(row)
                        if (showBar && row.category != "stat_points" && row.percentage != null) {
                            UsageBar(row.percentage)
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageDataRow(
    title: String,
    percent: Double?,
    subtitle: String = "",
    trailing: String = "",
    leading: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Color(0xFF7A8088))
            }
        }
        if (percent != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                formatPercent(percent),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF3A3F45),
            )
        }
        if (trailing.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(trailing, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF9AA0A6))
        }
    }
}

@Composable
private fun UsageBar(percent: Double) {
    val fraction = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
    Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0xFFEDEFF3), RoundedCornerShape(2.dp))) {
        if (fraction > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(Color(0xFF1A73E8).copy(alpha = 0.55f), RoundedCornerShape(2.dp)),
            )
        }
    }
}

@Composable
private fun MoveUsageDialog(name: String, move: MoveCodex?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TypeBadge(move?.type ?: "Normal")
                    move?.let {
                        MoveClassIcon(
                            categoryIconKey(it.category),
                            14.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(categoryLabel(it.category), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (move != null) {
                    InfoRow("威力", if (move.power > 0) move.power.toString() else "—")
                    InfoRow("命中", if (move.accuracy > 0) move.accuracy.toString() else "—")
                    InfoRow("PP", if (move.pp > 0) move.pp.toString() else "—")
                    if (move.priority != 0) InfoRow("优先度", if (move.priority > 0) "+${move.priority}" else "${move.priority}")
                }
                Text(
                    move?.description?.ifBlank { null } ?: "图鉴里没有这招的数据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun ItemUsageDialog(name: String, item: ItemCodex?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ItemAvatar(item?.icon.orEmpty(), name, size = 56.dp)
                if (!item?.tags.isNullOrEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item?.tags?.forEach { tag ->
                            Box(
                                Modifier.background(Color(0xFFEDEFF3), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(tag, style = MaterialTheme.typography.labelSmall, color = Color(0xFF5A5F66))
                            }
                        }
                    }
                }
                Text(
                    item?.description?.ifBlank { null } ?: "图鉴里没有这件道具的数据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun AbilityUsageDialog(name: String, ability: AbilityCodex?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                ability?.description?.ifBlank { null } ?: "图鉴里没有这个特性的说明。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            Modifier.width(52.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun formatPercent(value: Double): String = when {
    value <= 0.0 -> "—"
    value >= 10.0 -> String.format(Locale.CHINA, "%.1f%%", value)
    else -> String.format(Locale.CHINA, "%.2f%%", value)
}

private fun statPointsText(row: UsageDetailRow): String {
    val labels = listOf("HP", "攻击", "防御", "特攻", "特防", "速度")
    return row.points.mapIndexedNotNull { index, value ->
        if (value <= 0) null else "${labels.getOrElse(index) { "" }} $value"
    }.joinToString(" · ").ifBlank { "—" }
}

private fun natureArrow(row: UsageDetailRow): String {
    if (row.category != "stat_alignment") return ""
    val up = statNameZh(row.statUp)
    val down = statNameZh(row.statDown)
    return when {
        up.isBlank() && down.isBlank() -> ""
        up.isBlank() -> "↓$down"
        down.isBlank() -> "↑$up"
        else -> "↑$up ↓$down"
    }
}

private fun statNameZh(name: String): String = when (name.lowercase()) {
    "" -> ""
    "hp" -> "HP"
    "attack", "atk" -> "攻击"
    "defense", "def" -> "防御"
    "sp. atk", "sp_atk", "spatk", "special attack" -> "特攻"
    "sp. def", "sp_def", "spdef", "special defense" -> "特防"
    "speed", "spe" -> "速度"
    else -> name
}

/** 官方中文性格名。接口给的是英文，图鉴里没有这张表。 */
private val NATURE_ZH = mapOf(
    "hardy" to "勤奋",
    "lonely" to "孤僻",
    "brave" to "勇敢",
    "adamant" to "固执",
    "naughty" to "顽皮",
    "bold" to "大胆",
    "docile" to "坦率",
    "relaxed" to "悠闲",
    "impish" to "淘气",
    "lax" to "乐天",
    "timid" to "胆小",
    "hasty" to "急躁",
    "serious" to "认真",
    "jolly" to "爽朗",
    "naive" to "天真",
    "modest" to "内敛",
    "mild" to "慢吞吞",
    "quiet" to "冷静",
    "bashful" to "害羞",
    "rash" to "马虎",
    "calm" to "温和",
    "gentle" to "温顺",
    "sassy" to "自大",
    "careful" to "慎重",
    "quirky" to "浮躁",
)

private fun natureName(name: String): String = NATURE_ZH[name.lowercase()] ?: name