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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 使用排行：单打 / 双打各一份游戏内的物种对战排名，列表样式沿用图鉴（一行一只）。
 * 点某只跳图鉴详情——排行只有名次，配装、种族值这些都还得看图鉴。
 */
@Composable
internal fun UsageScreen(
    repository: OpponentPresetRepository,
    onOpenSpecies: (showdownId: String, season: String) -> Unit,
) {
    val context = LocalContext.current
    val usageRepository = remember(context) { UsageRepository(context) }
    val formsById = remember(repository) {
        repository.allForms.associateBy { normalizeShowdownId(it.species.showdownId) }
    }
    var format by rememberSaveable { mutableStateOf("Singles") }
    var season by rememberSaveable { mutableStateOf(UsageRepository.CURRENT_SEASON) }
    var seasons by remember { mutableStateOf(listOf(UsageRepository.CURRENT_SEASON)) }
    var board by remember { mutableStateOf<UsageBoard?>(null) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(format, season, reloadKey) {
        loading = true
        message = null
        val result = withContext(Dispatchers.IO) {
            runCatching { usageRepository.load(format, season, force = reloadKey > 0) }
        }
        result
            .onSuccess { board = it }
            .onFailure { error ->
                message = "获取失败：${error.message ?: "网络不可用"}"
                // 不要拿上一个赛季的榜单冒充当前选择，没缓存就空着。
                board = usageRepository.cached(format, season)
            }
        result.getOrNull()?.seasons?.takeIf { it.isNotEmpty() }?.let { seasons = it }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                UsageSeasonSelector(
                    seasons = seasons,
                    selected = season,
                    onSelect = { season = it },
                )
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            val current = board
            Text(
                when {
                    loading -> "正在获取使用率…"
                    current != null -> buildString {
                        append("赛季 ${current.season} · 共 ${current.entries.size} 只")
                        if (current.season != UsageRepository.CURRENT_SEASON) append(" · 赛季收尾快照")
                        val updated = formatUpdatedAt(current.generatedAt) ?: formatFetchedAt(current.fetchedAt)
                        if (updated.isNotEmpty()) append(" · $updated 更新")
                        if (current.offline) append(" · 随安装包内置")
                    }
                    else -> "暂无使用率数据"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB3261E))
            }
            Text(
                if (season == UsageRepository.CURRENT_SEASON) {
                    "名次来自游戏内对战数据（championsbattledata.com），该站不提供使用率百分比；当前赛季每天更新，隔天进页面自动刷新。"
                } else {
                    "历史赛季已定型，首次取到后会一直用本地那份，不再自动刷新。"
                },
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9AA0A6),
            )
        }
        Box(Modifier.fillMaxSize()) {
            when {
                loading && board == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(board?.entries.orEmpty(), key = { "${it.position}-${it.showdownId}" }) { entry ->
                        val form = formsById[normalizeShowdownId(entry.showdownId)]
                        UsageRow(
                            entry = entry,
                            form = form,
                            onClick = {
                                onOpenSpecies(form?.species?.showdownId ?: entry.showdownId, season)
                            },
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

/** 赛季下拉：选项来自接口返回的 seasons 列表，默认 Current。 */
@Composable
internal fun UsageSeasonSelector(
    seasons: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
            Text("赛季 $selected", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.width(4.dp))
            Text("▾", style = MaterialTheme.typography.bodySmall)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            seasons.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (item == UsageRepository.CURRENT_SEASON) "当前赛季" else item,
                            fontWeight = if (item == selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        open = false
                        if (item != selected) onSelect(item)
                    },
                )
            }
        }
    }
}

@Composable
private fun UsageRow(entry: UsageRankEntry, form: SpeciesFormOption?, onClick: () -> Unit) {
    val context = LocalContext.current
    val dexLabel = form?.let { SpriteAssetCatalog.dexLabel(context, it.species.showdownId) }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(38.dp)
                    .height(30.dp)
                    .background(Color(0xFFEDEFF3), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    entry.position.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF3A3F45),
                )
            }
            Spacer(Modifier.width(10.dp))
            PokemonAvatar(
                showdownId = form?.species?.showdownId ?: entry.showdownId,
                displayName = form?.species?.displayName ?: entry.name,
                size = 56.dp,
                fallbackColor = TYPE_COLORS[form?.types?.firstOrNull()] ?: Color(0xFFE3E5EA),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        form?.species?.displayName ?: entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (dexLabel != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            dexLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF8A9099),
                        )
                    }
                }
                val types = form?.types.orEmpty()
                if (types.isEmpty()) {
                    Text(
                        entry.showdownId,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        types.forEach { type ->
                            TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 58.dp).height(24.dp))
                        }
                    }
                }
            }
            Text("›", style = MaterialTheme.typography.bodySmall, color = Color(0xFF9AA0A6))
        }
    }
}

private fun formatUpdatedAt(raw: String): String? = runCatching {
    if (raw.isBlank()) return@runCatching null
    val instant = java.time.Instant.parse(raw)
    val local = java.time.LocalDateTime.ofInstant(instant, java.time.ZoneId.systemDefault())
    "%04d-%02d-%02d %02d:%02d".format(local.year, local.monthValue, local.dayOfMonth, local.hour, local.minute)
}.getOrNull()

private fun formatFetchedAt(millis: Long): String {
    if (millis <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(millis))
}