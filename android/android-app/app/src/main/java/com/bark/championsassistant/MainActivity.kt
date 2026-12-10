package com.bark.championsassistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var engineRuntime: DamageEngineRuntime
    private var pendingAssistantMode = BattleAssistantMode.STANDARD
    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            OverlayCaptureService.start(this, result.resultCode, data, pendingAssistantMode)
        } else {
            CaptureUiState.message.value = "已取消屏幕共享"
        }
    }
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // targetSdk 36 起系统强制 edge-to-edge，状态栏透明叠在白底页面之上。
        // 不显式声明「浅色背景用深色图标」时，系统会按浅色图标绘制，时间和信号在白底上就看不见了（只剩彩色电量）。
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        LegacyRecognitionStorageMigration.runInBackground(this)
        engineRuntime = DamageEngineRuntime(this)
        setContent { ChampionsDamageApp(engineRuntime, this, intent?.getStringExtra("tab")) }
    }

    override fun onDestroy() {
        engineRuntime.destroy()
        super.onDestroy()
    }

    fun requestOverlayPermission() {
        // MIUI / HyperOS 会忽略 ACTION_MANAGE_OVERLAY_PERMISSION 里的 package 参数，
        // 直接把「显示在其他应用的上层」的全量列表铺出来，只能靠用户自己滚动查找。
        // 先试 MIUI 自带的应用权限编辑页（直接落在本应用），失败再退回标准入口。
        val miuiEditor = Intent("miui.intent.action.APP_PERM_EDITOR")
            .putExtra("extra_pkgname", packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { startActivity(miuiEditor) }.isSuccess
        if (opened) return
        val standard = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(standard) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }

    fun startOwnTeamCapture(mode: BattleAssistantMode = BattleAssistantMode.STANDARD) {
        pendingAssistantMode = mode
        if (!Settings.canDrawOverlays(this)) {
            CaptureUiState.message.value = "请先授予悬浮窗权限"
            requestOverlayPermission()
            return
        }
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        } else {
            manager.createScreenCaptureIntent()
        }
        projectionLauncher.launch(captureIntent)
    }

}

private val AppColors = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001936),
    secondary = Color(0xFF00897B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5EFEA),
    onSecondaryContainer = Color(0xFF00201B),
    tertiary = Color(0xFFE8710A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE0C7),
    onTertiaryContainer = Color(0xFF331300),
    background = Color(0xFFF2F3F7),
    onBackground = Color(0xFF1B1C1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1C1F),
    surfaceVariant = Color(0xFFF4F5F8),
    onSurfaceVariant = Color(0xFF44474D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFAFBFC),
    surfaceContainerHigh = Color(0xFFF3F4F7),
    surfaceContainerHighest = Color(0xFFEDEFF3),
    outline = Color(0xFFC4C7CC),
    outlineVariant = Color(0xFFDDE0E5),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
)

private enum class AppTab(val label: String, val glyph: String) {
    CALC("计算器", "⚔"),
    DEX("图鉴", "◈"),
    ITEMS("持有物", "▤"),
    BATTLE("对战", "◉"),
}

private enum class AppPanel(val title: String) {
    ABOUT("关于与更新"),
    USAGE("使用率"),
    USAGE_ONE("使用率"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChampionsDamageApp(runtime: DamageEngineRuntime, activity: MainActivity, initialTab: String? = null) {
    var selectedTabName by rememberSaveable { mutableStateOf(AppTab.CALC.name) }
    // 调试用：adb 指定启动 tab（measure 图鉴 / 持有物 的进入耗时）。
    LaunchedEffect(initialTab) {
        if (initialTab != null && AppTab.entries.any { it.name == initialTab }) selectedTabName = initialTab
    }
    var activePanelName by rememberSaveable { mutableStateOf<String?>(null) }
    // 使用率页点某只宝可梦：关掉子页、切到图鉴并直接打开它的详情。
    var dexTargetId by rememberSaveable { mutableStateOf("") }
    // 图鉴详情里点「使用率」看的那只（子页关闭时回到它的图鉴详情）。
    var usageDetailId by rememberSaveable { mutableStateOf("") }
    // 从哪个赛季进来看的，详情页默认沿用同一个赛季。
    var usageDetailSeason by rememberSaveable { mutableStateOf(UsageRepository.CURRENT_SEASON) }
    val selectedTab = AppTab.valueOf(selectedTabName)
    val activePanel = activePanelName?.let { AppPanel.valueOf(it) }
    val context = LocalContext.current
    val presetRepository = remember(context) { OpponentPresetRepository(context) }
    val codexRepository = remember(context) { CodexRepository(context) }
    val teamLibraryRevision by CaptureUiState.teamLibraryRevision
    val teamsResult = remember(teamLibraryRevision) { runCatching { TeamRepository.load(context) } }

    // 「关于与更新」等面板也要能被系统返回键关掉，不然会一路退到桌面。
    // 从图鉴详情进来的「使用情况」，返回时回到那只宝可梦的详情，而不是列表。
    val closePanel: () -> Unit = {
        if (activePanel == AppPanel.USAGE_ONE && usageDetailId.isNotBlank()) {
            dexTargetId = usageDetailId
            selectedTabName = AppTab.DEX.name
        }
        activePanelName = null
    }
    BackHandler(enabled = activePanel != null) { closePanel() }

    MaterialTheme(colorScheme = AppColors) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            AndroidView(
                factory = { runtime.webView },
                modifier = Modifier.size(1.dp).alpha(0f),
            )
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    if (activePanel == null) {
                        var menuOpen by remember { mutableStateOf(false) }
                        TopAppBar(
                            title = { Text(selectedTab.label, fontWeight = FontWeight.Bold) },
                            actions = {
                                Box {
                                    IconButton(onClick = { menuOpen = true }) { Text("⋮") }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text("关于与更新") },
                                            onClick = {
                                                menuOpen = false
                                                activePanelName = AppPanel.ABOUT.name
                                            },
                                        )
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                        )
                    } else {
                        TopAppBar(
                            title = {
                                Text(activePanel.title, fontWeight = FontWeight.Bold)
                            },
                            navigationIcon = {
                                IconButton(onClick = closePanel) { Text("←") }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                        )
                    }
                },
                bottomBar = {
                    if (activePanel == null) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            AppTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = tab == selectedTab,
                                    onClick = { selectedTabName = tab.name },
                                    icon = { Text(tab.glyph) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                Surface(
                    Modifier.fillMaxSize().padding(padding),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    teamsResult.fold(
                        onSuccess = { teams ->
                            when (activePanel) {
                                AppPanel.ABOUT -> SettingsScreen(runtime)
                                AppPanel.USAGE -> UsageScreen(
                                    repository = presetRepository,
                                    onOpenSpecies = { showdownId, season ->
                                        dexTargetId = showdownId
                                        usageDetailSeason = season
                                        selectedTabName = AppTab.DEX.name
                                        activePanelName = null
                                    },
                                )
                                AppPanel.USAGE_ONE -> UsageDetailScreen(
                                    showdownId = usageDetailId,
                                    repository = presetRepository,
                                    codex = codexRepository,
                                    initialSeason = usageDetailSeason,
                                    onOpenSpecies = { showdownId ->
                                        dexTargetId = showdownId
                                        selectedTabName = AppTab.DEX.name
                                        activePanelName = null
                                    },
                                )
                                null -> when (selectedTab) {
                                    AppTab.CALC -> ManualCalculatorScreen(runtime, presetRepository, codexRepository)
                                    AppTab.DEX -> PokedexScreen(
                                        repository = presetRepository,
                                        codex = codexRepository,
                                        openSpeciesId = dexTargetId,
                                        onOpened = { dexTargetId = "" },
                                        onOpenUsage = { showdownId ->
                                            usageDetailId = showdownId
                                            activePanelName = AppPanel.USAGE_ONE.name
                                        },
                                    )
                                    AppTab.ITEMS -> ItemListScreen(codex = codexRepository)
                                    AppTab.BATTLE -> OwnTeamCaptureScreen(
                                        activity = activity,
                                        teams = teams,
                                        presetRepository = presetRepository,
                                        onOpenUsage = { activePanelName = AppPanel.USAGE.name },
                                    )
                                }
                            }
                        },
                        onFailure = { error -> PlaceholderScreen("队伍资源加载失败", error.message.orEmpty()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OwnTeamCaptureScreen(
    activity: MainActivity,
    teams: List<SavedTeam>,
    presetRepository: OpponentPresetRepository,
    onOpenUsage: () -> Unit = {},
) {
    val message by CaptureUiState.message
    val running by CaptureUiState.running
    val draftRevision by CaptureUiState.ownTeamDraftRevision
    val hasCorrectionDraft = remember(draftRevision) {
        OwnTeamImportRepository(activity).hasCorrectionDraft()
    }
    val overlayAllowed = Settings.canDrawOverlays(activity)
    var teamBuilderOpen by remember { mutableStateOf(false) }
    if (teamBuilderOpen) {
        TeamBuilderScreen(repository = presetRepository, onBack = { teamBuilderOpen = false })
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("伤害助手", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        val myPokemon = remember(teams) {
            teams.firstOrNull { it.id == TeamRepository.MY_POKEMON_TEAM_ID }?.pokemon.orEmpty()
        }
        var detail by remember { mutableStateOf<PokemonConfig?>(null) }
        SectionCard("使用率") {
            Text(
                "看看当前赛季单打、双打里哪些宝可梦排在前列，用来判断该防谁。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenUsage) { Text("查看使用率排行") }
        }
        SectionCard("启动伤害助手") {
            Text(if (overlayAllowed) "悬浮窗权限：已授予" else "悬浮窗权限：尚未授予")
            if (!overlayAllowed) {
                Button(onClick = activity::requestOverlayPermission) { Text("授予悬浮窗权限") }
            }
            Button(onClick = { activity.startOwnTeamCapture() }, enabled = !running) {
                Text(if (running) "伤害助手运行中" else "启动伤害助手")
            }
            OutlinedButton(onClick = { OverlayCaptureService.stop(activity) }, enabled = running) {
                Text("结束伤害助手")
            }
        }
        SectionCard("组队测试") {
            Button(onClick = { teamBuilderOpen = true }) { Text("打开组队测试") }
        }
        SectionCard("我的宝可梦（${myPokemon.size} 只）") {
            if (myPokemon.isEmpty()) {
                Text("还没有记录：启动后停在队伍信息页用「识别队伍」，或在状态／能力页用「识别当前」。")
            } else {
                myPokemon.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { mon ->
                            Card(
                                Modifier.weight(1f).clickable { detail = mon },
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFF2F4F8)),
                            ) {
                                Column(
                                    Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        mon.species.displayName,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                    Text(
                                        "HP ${mon.actualStats.hp}｜攻 ${mon.actualStats.atk}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        detail?.let { mon ->
            AlertDialog(
                onDismissRequest = { detail = null },
                confirmButton = { TextButton(onClick = { detail = null }) { Text("关闭") } },
                title = { Text(mon.species.displayName) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MyPokemonStatRow("HP", mon.actualStats.hp, mon.statPoints.hp)
                        MyPokemonStatRow("攻击", mon.actualStats.atk, mon.statPoints.atk)
                        MyPokemonStatRow("防御", mon.actualStats.def, mon.statPoints.def)
                        MyPokemonStatRow("特攻", mon.actualStats.spa, mon.statPoints.spa)
                        MyPokemonStatRow("特防", mon.actualStats.spd, mon.statPoints.spd)
                        MyPokemonStatRow("速度", mon.actualStats.spe, mon.statPoints.spe)
                        Text("特性：" + (mon.ability?.displayName ?: "未记录"))
                        Text("道具：" + (mon.item?.displayName ?: "未记录"))
                        Text("招式：" + mon.moves.joinToString("／") { it.entity.displayName })
                    }
                },
            )
        }
    }
}

@Composable
private fun MyPokemonStatRow(label: String, value: String, points: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value.ifBlank { "—" }, fontWeight = FontWeight.Bold)
        Text("+${points.ifBlank { "0" }}", style = MaterialTheme.typography.bodySmall)
    }
}

private data class CalculationUiResult(
    val direction: String,
    val attacker: String,
    val defender: String,
    val moves: List<MoveResultUi>,
    val warnings: List<String>,
)

private data class TierCalculationUiResult(
    val attacker: String,
    val defender: String,
    val moves: List<TierMoveResultUi>,
    val warnings: List<String>,
)

private data class TierMoveResultUi(
    val name: String,
    val category: String,
    val tiers: List<TierRangeUi>,
)

private data class TierRangeUi(
    val minPercent: Double,
    val maxPercent: Double,
    val minDamage: Int,
    val maxDamage: Int,
)

private data class MoveResultUi(
    val name: String,
    val minPercent: Double,
    val maxPercent: Double,
    val minDamage: Int,
    val maxDamage: Int,
    val koText: String,
    val koChance: Double = 0.0,
    val koHits: Int = 0,
    val assumptions: List<String>,
) {
    /** 用引擎给的 kochance（0~1）自己拼中文，比英译中更稳定。 */
    val koLine: String
        get() {
            if (koHits <= 0 || koChance <= 0.0) return koText
            val pct = if (koChance > 1.0001) koChance else koChance * 100.0
            return if (pct >= 99.95) {
                "确定 $koHits 击"
            } else {
                "乱数 $koHits 击（${"%.1f".format(pct)}%）"
            }
        }

    /** 由伤害与百分比反推对方满血值，用来给血条标 HP。 */
    val totalHp: Int
        get() = if (maxPercent > 0.0) Math.round(maxDamage * 100.0 / maxPercent).toInt() else 0
}

private data class CalculatorPokemonState(
    val config: PokemonConfig,
    val sourceLabel: String,
    val profileId: String? = null,
)

private data class SavedPokemonOption(
    val teamName: String,
    val slot: Int,
    val config: PokemonConfig,
)

@Composable
private fun ManualCalculatorScreen(
    runtime: DamageEngineRuntime,
    repository: OpponentPresetRepository,
    codex: CodexRepository,
) {
    val catalog = repository.speciesCatalog

    fun defaultState(species: EntityValue, label: String = "图鉴默认（0 加点）"): CalculatorPokemonState {
        val profile = repository.profilesFor(species).firstOrNull { it.profileId == "generated.default" }
            ?: repository.recommendedProfile(species)
        return CalculatorPokemonState(repository.configFor(species, profile), label, profile.profileId)
    }

    fun pickSpecies(id: String): EntityValue = catalog.firstOrNull { it.showdownId == id } ?: catalog.first()

    var ownSelection by remember {
        mutableStateOf(defaultState(pickSpecies("Gardevoir")))
    }
    var opponentSelection by remember { mutableStateOf(defaultState(pickSpecies("Garchomp"))) }
    var selectedMove by rememberSaveable { mutableStateOf("") }
    // 主招式之外追加的招式（最多再 3 个，合计 4 招）。每招单独调引擎算，再在结果里合计。
    var extraMoves by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var battleType by rememberSaveable { mutableStateOf("SINGLE") }
    var weather by rememberSaveable { mutableStateOf("") }
    var terrain by rememberSaveable { mutableStateOf("") }
    var opponentReflect by rememberSaveable { mutableStateOf(false) }
    var opponentLightScreen by rememberSaveable { mutableStateOf(false) }
    // 钉子挂在防守方：伤害是单向算的，攻守互换后钉子仍然跟着「防守方」这一侧。
    var opponentStealthRock by rememberSaveable { mutableStateOf(false) }
    var opponentSpikes by rememberSaveable { mutableStateOf(0) }
    var gravity by rememberSaveable { mutableStateOf(false) }
    var wonderRoom by rememberSaveable { mutableStateOf(false) }
    var magicRoom by rememberSaveable { mutableStateOf(false) }
    var ownTailwind by rememberSaveable { mutableStateOf(false) }
    var ownPowerTrick by rememberSaveable { mutableStateOf(false) }
    var opponentTailwind by rememberSaveable { mutableStateOf(false) }
    var opponentPowerTrick by rememberSaveable { mutableStateOf(false) }
    var helpingHand by rememberSaveable { mutableStateOf(false) }
    var friendGuard by rememberSaveable { mutableStateOf(false) }
    var auroraVeil by rememberSaveable { mutableStateOf(false) }
    var attackerPoints by rememberSaveable { mutableStateOf(0) }
    var attackerStage by rememberSaveable { mutableStateOf(0) }
    var attackerNature by rememberSaveable { mutableStateOf(1.0) }
    // 欺诈（Foul Play）吃的是「对方攻击」，所以这两项只在选欺诈时出现在防守方卡片上。
    var defenderAttackPoints by rememberSaveable { mutableStateOf(0) }
    var defenderAttackNature by rememberSaveable { mutableStateOf(1.0) }
    var defenderHpPoints by rememberSaveable { mutableStateOf(0) }
    var defenderPoints by rememberSaveable { mutableStateOf(0) }
    var defenderStage by rememberSaveable { mutableStateOf(0) }
    var defenderNature by rememberSaveable { mutableStateOf(1.0) }
    var speedPoints by rememberSaveable { mutableStateOf(0) }
    var attackerSpeedNature by rememberSaveable { mutableStateOf(1.0) }
    var defenderSpeedPoints by rememberSaveable { mutableStateOf(0) }
    var defenderSpeedNature by rememberSaveable { mutableStateOf(1.0) }
    // 辅助力量 / 嚣张：威力 = 20 + 20 × 能力上升次数。
    var attackerBoostCount by rememberSaveable { mutableStateOf(0) }
    var multiHitCount by rememberSaveable { mutableStateOf(3) }
    var attackerStatus by rememberSaveable { mutableStateOf("") }
    var defenderStatus by rememberSaveable { mutableStateOf("") }
    var critical by rememberSaveable { mutableStateOf(false) }
    var attackerHpPercent by rememberSaveable { mutableStateOf(100) }
    var defenderHpPercent by rememberSaveable { mutableStateOf(100) }
    var battery by rememberSaveable { mutableStateOf(false) }
    var powerSpot by rememberSaveable { mutableStateOf(false) }
    var steelySpirit by rememberSaveable { mutableStateOf(false) }
    var flowerGift by rememberSaveable { mutableStateOf(false) }
    var charged by rememberSaveable { mutableStateOf(false) }
    // 「可发动」特性：勾上才把 abilityOn / 血线交给引擎，否则一律按没发动算。
    var attackerAbilityActive by rememberSaveable { mutableStateOf(false) }
    var defenderAbilityActive by rememberSaveable { mutableStateOf(false) }
    var calculating by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<CalculationUiResult?>(null) }
    var errorMessage by remember { mutableStateOf("") }
    var pickerRequest by remember { mutableStateOf<PickerRequest?>(null) }

    val learnableMoves = remember(ownSelection.config.species.showdownId) {
        sortMovesForPicker(
            repository.learnableMovesFor(ownSelection.config.species),
            repository.formFor(ownSelection.config.species)?.types.orEmpty(),
            repository::moveTypeFor,
        )
    }
    LaunchedEffect(learnableMoves.map { it.entity.showdownId }) {
        if (learnableMoves.none { it.entity.showdownId == selectedMove }) {
            val damaging = learnableMoves.filter { (it.basePower ?: 0) > 0 }
            selectedMove = damaging.firstOrNull { normalizeShowdownId(it.entity.showdownId) !in DELAYED_DAMAGE_MOVES }?.entity?.showdownId
                ?: damaging.firstOrNull()?.entity?.showdownId
                ?: learnableMoves.firstOrNull()?.entity?.showdownId.orEmpty()
        }
        // 换宝可梦后，追加招式里这只学不会的要清掉。
        val validExtras = extraMoves.filter { id -> learnableMoves.any { it.entity.showdownId == id } }
        if (validExtras.size != extraMoves.size) extraMoves = ArrayList(validExtras)
    }

    // 异常状态属于「这一只」：换成别的宝可梦就清空，避免上一只的中毒跟着算进去。
    var statusAttackerOwner by rememberSaveable { mutableStateOf(ownSelection.config.species.showdownId) }
    var statusDefenderOwner by rememberSaveable { mutableStateOf(opponentSelection.config.species.showdownId) }
    LaunchedEffect(ownSelection.config.species.showdownId) {
        val current = ownSelection.config.species.showdownId
        if (statusAttackerOwner != current) {
            statusAttackerOwner = current
            if (attackerStatus.isNotBlank()) attackerStatus = ""
        }
    }
    LaunchedEffect(opponentSelection.config.species.showdownId) {
        val current = opponentSelection.config.species.showdownId
        if (statusDefenderOwner != current) {
            statusDefenderOwner = current
            if (defenderStatus.isNotBlank()) defenderStatus = ""
        }
    }

    // 特性换了就当作「还没发动」，别把上一只的开关带过来。
    LaunchedEffect(ownSelection.config.species.showdownId, ownSelection.config.ability?.showdownId) {
        attackerAbilityActive = false
    }
    LaunchedEffect(opponentSelection.config.species.showdownId, opponentSelection.config.ability?.showdownId) {
        defenderAbilityActive = false
    }
    val ownAbilityId = ownSelection.config.ability?.showdownId.orEmpty()
    val opponentAbilityId = opponentSelection.config.ability?.showdownId.orEmpty()
    // 只有真正会被引擎读到、而且会改伤害的特性才给开关。
    val ownAbilityToggleLabel = ABILITY_TOGGLE_LABELS[ownAbilityId] ?: ABILITY_HP_TRIGGER_LABELS[ownAbilityId]
    val opponentAbilityToggleLabel = ABILITY_TOGGLE_LABELS[opponentAbilityId]
    val ownAbilityActive = attackerAbilityActive && ownAbilityToggleLabel != null
    val opponentAbilityActive = defenderAbilityActive && opponentAbilityToggleLabel != null
    // 茂盛这类只吃血线：勾上就把当前 HP 按到 1/3 以下，由引擎自己判。
    val ownAbilityHpTriggered = ownAbilityActive && ABILITY_HP_TRIGGER_LABELS.containsKey(ownAbilityId)

    val move = learnableMoves.firstOrNull { it.entity.showdownId == selectedMove }
    val isSpecial = move?.category == "Special"
    val moveId = move?.entity?.showdownId.orEmpty()
    // 扑击按「攻击方防御」结算，所以加点/性格/能力等级都要落到防御上。
    val offenseStat = when {
        moveUsesAttackerDefense(moveId) -> "def"
        isSpecial -> "spa"
        else -> "atk"
    }
    val offenseLabel = when (offenseStat) {
        "def" -> "防御"
        "spa" -> "特攻"
        else -> "攻击"
    }
    // 精神冲击一类的特殊招打的是对手「防御」，加点/性格/等级同理跟着换。
    val defenseStat = if (!isSpecial || moveUsesDefenderDefense(moveId)) "def" else "spd"
    val defenseLabel = if (defenseStat == "def") "防御" else "特防"
    // 欺诈（Foul Play）用「对方攻击」结算：我方攻击一栏失效，防守方多出攻击点数与性格修正。
    val usesDefenderAttack = moveUsesDefenderAttack(moveId)
    val needsSpeed = moveNeedsBothSpeeds(moveId)
    val needsBoostCount = moveUsesBoostCount(moveId)
    val needsGender = ownSelection.config.ability?.showdownId == "Rivalry"
    // 特性自带天气 / 场地（电气制造者、日照等）时自动选上顶部条件；
    // 换到不带条件的特性时，只把「上次自动设上的」清掉，玩家手改过的不动。
    var autoWeather by rememberSaveable { mutableStateOf("") }
    var autoTerrain by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(ownSelection.config.species.showdownId, ownSelection.config.ability?.showdownId) {
        val impliedWeather = impliedWeatherForAbility(ownSelection.config.ability?.showdownId)
        val impliedTerrain = impliedTerrainForAbility(ownSelection.config.ability?.showdownId)
        if (impliedWeather != null) {
            if (weather != impliedWeather) weather = impliedWeather
            autoWeather = impliedWeather
        } else {
            if (autoWeather.isNotBlank() && weather == autoWeather) weather = ""
            autoWeather = ""
        }
        if (impliedTerrain != null) {
            if (terrain != impliedTerrain) terrain = impliedTerrain
            autoTerrain = impliedTerrain
        } else {
            if (autoTerrain.isNotBlank() && terrain == autoTerrain) terrain = ""
            autoTerrain = ""
        }
    }
    // 场地加成看「谁接地」：我方接地才有 1.3 倍，对方接地才会被薄雾/青草削弱。
    val attackerGrounded = isGroundedForHints(
        repository.formFor(ownSelection.config.species)?.types.orEmpty(),
        ownSelection.config.ability?.showdownId,
        ownSelection.config.item?.showdownId,
        gravity,
    )
    val defenderGrounded = isGroundedForHints(
        repository.formFor(opponentSelection.config.species)?.types.orEmpty(),
        opponentSelection.config.ability?.showdownId,
        opponentSelection.config.item?.showdownId,
        gravity,
    )
    // 防守方场上有钉子时，引擎会把「满血才成立」的特性（多重鳞片等）按非满血处理。
    // 用户看不到这个差别，所以在结果下面点一句。
    val hazardNotes = buildList {
        val fullHpHalf = opponentAbilityId in setOf("Multiscale", "Shadow Shield", "Tera Shell")
        if (fullHpHalf) {
            val boots = opponentSelection.config.item?.showdownId?.equals("Heavy-Duty Boots", ignoreCase = true) == true
            // 隐形岩算给所有没穿厚底靴的；撒菱只算给不飘的。
            val broken = !boots && (opponentStealthRock || (opponentSpikes > 0 && defenderGrounded))
            if (broken) {
                val name = opponentSelection.config.ability?.displayName ?: opponentAbilityId
                add("防守方场上有钉子，$name 条件被破坏")
            }
        }
    }
    val otherConditionsSummary = buildList {
        if (gravity) add("重力")
        if (wonderRoom) add("奇妙空间")
        if (magicRoom) add("魔法空间")
        if (ownTailwind) add("我方顺风")
        if (opponentTailwind) add("对方顺风")
        if (ownPowerTrick) add("我方力量戏法")
        if (charged) add("充电")
        if (opponentPowerTrick) add("对方力量戏法")
        if (battleType == "DOUBLE" && helpingHand) add("帮助")
        if (battleType == "DOUBLE" && friendGuard) add("友情防守")
        if (battleType == "DOUBLE" && battery) add("电池")
        if (battleType == "DOUBLE" && powerSpot) add("能量点")
        if (battleType == "DOUBLE" && steelySpirit) add("钢之意志")
        if (battleType == "DOUBLE" && flowerGift) add("花之礼")
    }.joinToString("·").ifBlank { "无" }
    val selectedMultiHitRange = multiHitRange(selectedMove, ownSelection.config.ability?.showdownId)
    // 充电（以及电磁浮游/风力发电）让下一发电系招式威力翻倍；
    // 引擎的 isCharge 只写标记不做加成，这里自己按 2 倍基础威力覆盖。
    val chargedElectricPower = if (
        charged && move?.type?.equals("Electric", ignoreCase = true) == true && (move.basePower ?: 0) > 0
    ) (move?.basePower ?: 0) * 2 else null
    val attackerHpPower = if (moveUsesAttackerHp(selectedMove)) hpDependentPower(selectedMove, attackerHpPercent) else null
    val defenderHpPower = if (moveUsesDefenderHp(selectedMove)) hpDependentPower(selectedMove, defenderHpPercent) else null
    val effectiveHits = selectedMultiHitRange?.let { range ->
        if (range.first == range.last) range.first
        else multiHitCount.coerceIn(range.first, range.last)
    }
    val manualStateHints = buildStateHints(
        moveId = selectedMove,
        moveType = move?.type.orEmpty(),
        weather = weather,
        terrain = terrain,
        gravity = gravity,
        wonderRoom = wonderRoom,
        magicRoom = magicRoom,
        ownTailwind = ownTailwind,
        opponentTailwind = opponentTailwind,
        ownPowerTrick = ownPowerTrick,
        opponentPowerTrick = opponentPowerTrick,
        charged = charged,
        attackerGrounded = attackerGrounded,
        defenderGrounded = defenderGrounded,
        helpingHand = battleType == "DOUBLE" && helpingHand,
        friendGuard = battleType == "DOUBLE" && friendGuard,
        auroraVeil = auroraVeil,
        battery = battleType == "DOUBLE" && battery,
        powerSpot = battleType == "DOUBLE" && powerSpot,
        steelySpirit = battleType == "DOUBLE" && steelySpirit,
        flowerGift = battleType == "DOUBLE" && flowerGift,
        attackerStatus = attackerStatus,
        defenderStatus = defenderStatus,
    )

    /** 这一招吃哪一项攻击：扑击看防御、特殊招看特攻、其余看攻击。多招时每招各算各的。 */
    fun offenseStatFor(moveId: String): String {
        val category = learnableMoves.firstOrNull { it.entity.showdownId == moveId }?.category
        return when {
            moveUsesAttackerDefense(moveId) -> "def"
            category == "Special" -> "spa"
            else -> "atk"
        }
    }

    /** 这一招打对手哪一项防御：物理打防御，特殊打特防（精神冲击一类反过来）。 */
    fun defenseStatFor(moveId: String): String {
        val special = learnableMoves.firstOrNull { it.entity.showdownId == moveId }?.category == "Special"
        return if (!special || moveUsesDefenderDefense(moveId)) "def" else "spd"
    }

    fun ownConfigFor(moveId: String): PokemonConfig {
        val offenseStat = offenseStatFor(moveId)
        val usesDefenderAttack = moveUsesDefenderAttack(moveId)
        val needsSpeed = moveNeedsBothSpeeds(moveId)
        val points = (if (usesDefenderAttack) {
            StatFields()
        } else when (offenseStat) {
            "def" -> StatFields(def = attackerPoints.toString())
            "spa" -> StatFields(spa = attackerPoints.toString())
            else -> StatFields(atk = attackerPoints.toString())
        }).let { if (needsSpeed) it.copy(spe = speedPoints.toString()) else it }
        val natureMap = buildMap {
            // 欺诈不看攻击方攻击的加成，这一侧性格保持中性，免得影响别的项。
            if (!usesDefenderAttack) put(offenseStat, attackerNature)
            if (needsSpeed) put("spe", attackerSpeedNature)
        }
        val stats = repository.statsWithNatureMultipliers(
            ownSelection.config.species,
            points,
            natureMap,
        )
        // 手动计算器里用户选中的那一招就是本次要算的招式，
        // 必须写进攻击方 build 的 moves，否则引擎匹配不到 moveId，会判成 NO_ATTACKER_MOVES。
        val move = learnableMoves.firstOrNull { it.entity.showdownId == moveId }
        val moves = move?.let { listOf(it) } ?: ownSelection.config.moves
        return ownSelection.config.copy(statPoints = points, actualStats = stats, statAlignment = null, moves = moves)
    }

    fun opponentConfigFor(moveId: String): PokemonConfig {
        val defenseStat = defenseStatFor(moveId)
        val usesDefenderAttack = moveUsesDefenderAttack(moveId)
        val needsSpeed = moveNeedsBothSpeeds(moveId)
        val points = (if (usesDefenderAttack) {
            StatFields(
                hp = defenderHpPoints.toString(),
                atk = defenderAttackPoints.toString(),
                def = defenderPoints.toString(),
            )
        } else if (defenseStat == "def") {
            StatFields(hp = defenderHpPoints.toString(), def = defenderPoints.toString())
        } else {
            StatFields(hp = defenderHpPoints.toString(), spd = defenderPoints.toString())
        }).let { if (needsSpeed) it.copy(spe = defenderSpeedPoints.toString()) else it }
        val natureMap = buildMap {
            put(if (usesDefenderAttack) "atk" else defenseStat, if (usesDefenderAttack) defenderAttackNature else defenderNature)
            if (needsSpeed) put("spe", defenderSpeedNature)
        }
        val stats = repository.statsWithNatureMultipliers(
            opponentSelection.config.species,
            points,
            natureMap,
        )
        return opponentSelection.config.copy(statPoints = points, actualStats = stats, statAlignment = null)
    }

    /** 按单招组请求：多招模式下每个招式各发一次，参数（能力等级、段数、充电等）都按这一招自己的口径。 */
    fun buildRequestFor(moveId: String): String {
        val move = learnableMoves.firstOrNull { it.entity.showdownId == moveId }
        val offenseStat = offenseStatFor(moveId)
        val defenseStat = defenseStatFor(moveId)
        val usesDefenderAttack = moveUsesDefenderAttack(moveId)
        val needsBoostCount = moveUsesBoostCount(moveId)
        val multiHit = multiHitRange(moveId, ownSelection.config.ability?.showdownId)
        val hits = multiHit?.let { range ->
            if (range.first == range.last) range.first
            else if (moveId == selectedMove) multiHitCount.coerceIn(range.first, range.last)
            else 3.coerceIn(range.first, range.last)
        }
        val chargedPower = if (
            charged && move?.type?.equals("Electric", ignoreCase = true) == true && (move.basePower ?: 0) > 0
        ) (move.basePower ?: 0) * 2 else null
        val attackerHpPower = if (moveUsesAttackerHp(moveId)) hpDependentPower(moveId, attackerHpPercent) else null
        val defenderHpPower = if (moveUsesDefenderHp(moveId)) hpDependentPower(moveId, defenderHpPercent) else null
        return buildDamageRequest(
            direction = "OWN_TO_OPPONENT",
            own = PokemonEditorState.from(ownConfigFor(moveId)),
            opponent = PokemonEditorState.from(opponentConfigFor(moveId)),
            selectedMove = moveId,
            battleType = battleType,
            weather = weather,
            terrain = terrain,
            ownReflect = false,
            ownLightScreen = false,
            opponentReflect = opponentReflect,
            opponentLightScreen = opponentLightScreen,
            critical = critical,
            spread = false,
            tierProfiles = false,
            gravity = gravity,
            wonderRoom = wonderRoom,
            magicRoom = magicRoom,
            ownTailwind = ownTailwind,
            ownPowerTrick = ownPowerTrick,
            opponentTailwind = opponentTailwind,
            opponentPowerTrick = opponentPowerTrick,
            helpingHand = battleType == "DOUBLE" && helpingHand,
            friendGuard = battleType == "DOUBLE" && friendGuard,
            auroraVeil = auroraVeil,
            defenderStealthRock = opponentStealthRock,
            defenderSpikes = opponentSpikes,
            battery = battleType == "DOUBLE" && battery,
            powerSpot = battleType == "DOUBLE" && powerSpot,
            steelySpirit = battleType == "DOUBLE" && steelySpirit,
            flowerGift = battleType == "DOUBLE" && flowerGift,
            attackerStages = when {
                usesDefenderAttack -> emptyMap()
                needsBoostCount -> {
                    // 引擎的辅助力量只认「所有上升阶数之和」，所以把次数挂在速度阶上，
                    // 并把已经算在攻击项里的正阶数扣掉，避免同一次强化被算两遍。
                    val counted = attackerStage.coerceAtLeast(0)
                    mapOf(offenseStat to attackerStage, "spe" to (attackerBoostCount - counted).coerceAtLeast(0))
                }
                else -> mapOf(offenseStat to attackerStage)
            },
            // 欺诈打的是对方的攻击，能力等级落在对方的 atk 上；其余招式落在吃到的那项防御。
            defenderStages = if (usesDefenderAttack) mapOf("atk" to defenderStage) else mapOf(defenseStat to defenderStage),
            moveHits = hits,
            attackerStatus = attackerStatus,
            defenderStatus = defenderStatus,
            // 血线型特性（茂盛等）发动时把当前 HP 压到 33%，其余情况照旧只给 HP 依存招式。
            attackerHpPercent = when {
                attackerHpPower != null -> attackerHpPercent
                ownAbilityHpTriggered -> ABILITY_HP_TRIGGER_PERCENT
                else -> 100
            },
            defenderHpPercent = if (defenderHpPower != null) defenderHpPercent else 100,
            attackerAbilityOn = ownAbilityActive,
            defenderAbilityOn = opponentAbilityActive,
            chargedElectricPowerOverride = chargedPower,
        )
    }

    fun recalculate() {
        val moveIds = (listOf(selectedMove) + extraMoves).filter { it.isNotBlank() }.distinct()
        if (moveIds.isEmpty() || !runtime.status.contains("已就绪")) return
        calculating = true
        errorMessage = ""
        val collected = arrayOfNulls<CalculationUiResult>(moveIds.size)
        var finished = 0
        var failed = false
        moveIds.forEachIndexed { index, moveId ->
            val request = buildRequestFor(moveId)
            val startedAt = android.os.SystemClock.elapsedRealtime()
            runtime.calculate(request) { calculation ->
                android.util.Log.i("CalcPerf", "engine ${android.os.SystemClock.elapsedRealtime() - startedAt}ms")
                if (!failed) {
                    calculation.fold(
                        onSuccess = { raw ->
                            runCatching { collected[index] = parseCalculation(raw) }
                                .onFailure { failed = true; errorMessage = localizeEngineError(it.message) }
                        },
                        onFailure = { failed = true; errorMessage = localizeEngineError(it.message) },
                    )
                }
                finished++
                if (finished == moveIds.size) {
                    calculating = false
                    val parts = collected.filterNotNull()
                    result = if (parts.isEmpty()) null else mergeResults(parts)
                }
            }
        }
    }

    val signature = buildString {
        append(ownSelection.config.toString()).append(opponentSelection.config.toString())
        append('|').append(selectedMove).append(extraMoves.joinToString(",")).append(battleType)
        append('|').append(weather).append(terrain).append(opponentReflect).append(opponentLightScreen)
        append('|').append(attackerPoints).append(attackerStage).append(attackerNature)
        append('|').append(defenderHpPoints).append(defenderPoints).append(defenderStage).append(defenderNature)
        append('|').append(defenderAttackPoints).append(defenderAttackNature)
        append('|').append(speedPoints).append(attackerSpeedNature).append(defenderSpeedPoints).append(defenderSpeedNature)
        append('|').append(attackerBoostCount)
        append('|').append(gravity).append(wonderRoom).append(magicRoom)
        append('|').append(ownTailwind).append(ownPowerTrick).append(opponentTailwind).append(opponentPowerTrick)
        append('|').append(helpingHand).append(friendGuard).append(auroraVeil)
        append('|').append(battery).append(powerSpot).append(steelySpirit).append(flowerGift).append(charged)
        append('|').append(effectiveHits)
        append('|').append(attackerStatus).append(defenderStatus).append(critical)
        append('|').append(attackerHpPower?.let { attackerHpPercent }).append(defenderHpPower?.let { defenderHpPercent })
        append('|').append(ownAbilityActive).append(opponentAbilityActive)
        append('|').append(opponentStealthRock).append(opponentSpikes)
    }
    LaunchedEffect(signature) {
        kotlinx.coroutines.delay(300)
        recalculate()
    }

    val currentPicker = pickerRequest
    if (currentPicker != null) {
        val entries: List<PickerEntry> = when (currentPicker.kind) {
            PickerKind.SPECIES -> repository.speciesCatalog.map { species ->
                val form = repository.formFor(species)
                PickerEntry(
                    id = species.showdownId,
                    label = species.displayName,
                    searchKeys = listOf(species.displayName, species.showdownId, species.canonicalId),
                    avatarShowdownId = species.showdownId,
                    subtitle = form?.types?.joinToString(" / ") { TYPE_NAMES_CN[it] ?: it },
                )
            }
            PickerKind.ITEM -> repository.itemCatalog.map { item ->
                PickerEntry(
                    id = item.showdownId,
                    label = item.displayName,
                    searchKeys = listOf(item.displayName, item.showdownId, item.canonicalId),
                    itemIcon = codex.itemFor(item.showdownId)?.icon.orEmpty(),
                    subtitle = codex.itemFor(item.showdownId)?.tags?.joinToString(" / "),
                )
            }
            PickerKind.MOVE -> learnableMoves.map { move ->
                PickerEntry(
                    id = move.entity.showdownId,
                    label = move.entity.displayName,
                    searchKeys = listOf(move.entity.displayName, move.entity.showdownId, move.entity.canonicalId),
                    type = move.type,
                    subtitle = buildString {
                        append(categoryLabelFor(move.category))
                        (move.basePower ?: 0).takeIf { it > 0 }?.let { append(" · 威力 ").append(it) }
                        codex.moveFor(move.entity.showdownId)?.pp?.takeIf { it > 0 }?.let { append(" · PP ").append(it) }
                    },
                )
            }
        }
        SelectionPage(
            title = when (currentPicker.kind) {
                PickerKind.SPECIES -> if (currentPicker.attacker) "选择攻击方宝可梦" else "选择防御方宝可梦"
                PickerKind.ITEM -> "选择持有物"
                PickerKind.MOVE -> "选择招式"
            },
            hint = "输入中文名或英文名，边打边筛",
            entries = entries,
            onDismiss = { pickerRequest = null },
            onSelect = { id ->
                when (currentPicker.kind) {
                    PickerKind.SPECIES -> catalog.firstOrNull { it.showdownId == id }?.let { species ->
                        val next = defaultState(species)
                        if (currentPicker.attacker) ownSelection = next else opponentSelection = next
                    }
                    PickerKind.ITEM -> repository.itemCatalog.firstOrNull { it.showdownId == id }?.let { item ->
                        val base = if (currentPicker.attacker) ownSelection else opponentSelection
                        val next = base.copy(
                            config = base.config.copy(item = item),
                            sourceLabel = "手动配置",
                            profileId = null,
                        )
                        if (currentPicker.attacker) ownSelection = next else opponentSelection = next
                    }
                    PickerKind.MOVE -> if (currentPicker.moveIndex <= 0) {
                        selectedMove = id
                    } else {
                        // 追加招式：第 0 项是主招式，其余按位置写回。
                        val index = currentPicker.moveIndex - 1
                        val next = ArrayList(extraMoves)
                        if (index in next.indices) next[index] = id else next.add(id)
                        extraMoves = next
                    }
                }
                pickerRequest = null
            },
        )
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = battleType == "SINGLE", onClick = { battleType = "SINGLE" }, label = { Text("单打") })
            FilterChip(selected = battleType == "DOUBLE", onClick = { battleType = "DOUBLE" }, label = { Text("双打") })
            TextButton(onClick = {
                val previousOwn = ownSelection
                ownSelection = opponentSelection
                opponentSelection = previousOwn
                val previousPoints = attackerPoints
                attackerPoints = defenderPoints
                defenderPoints = previousPoints
                selectedMove = ""
            }) { Text("攻守互换") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactPicker(
                label = "天气",
                options = listOf("" to "无", "Sun" to "晴天", "Rain" to "雨天", "Sand" to "沙暴", "Snow" to "雪天"),
                selected = weather,
                modifier = Modifier.weight(1f),
                onSelect = { weather = it },
            )
            CompactPicker(
                label = "场地",
                options = listOf(
                    "" to "无",
                    "Electric" to "电气",
                    "Grassy" to "青草",
                    "Psychic" to "精神",
                    "Misty" to "薄雾",
                ),
                selected = terrain,
                modifier = Modifier.weight(1f),
                onSelect = { terrain = it },
            )
            OtherConditionsField(
                modifier = Modifier.weight(1f),
                summary = otherConditionsSummary,
                battleType = battleType,
                gravity = gravity,
                onGravity = { gravity = it },
                wonderRoom = wonderRoom,
                onWonderRoom = { wonderRoom = it },
                magicRoom = magicRoom,
                onMagicRoom = { magicRoom = it },
                ownTailwind = ownTailwind,
                onOwnTailwind = { ownTailwind = it },
                ownPowerTrick = ownPowerTrick,
                onOwnPowerTrick = { ownPowerTrick = it },
                charged = charged,
                onCharged = { charged = it },
                opponentTailwind = opponentTailwind,
                onOpponentTailwind = { opponentTailwind = it },
                opponentPowerTrick = opponentPowerTrick,
                onOpponentPowerTrick = { opponentPowerTrick = it },
                helpingHand = helpingHand,
                onHelpingHand = { helpingHand = it },
                friendGuard = friendGuard,
                onFriendGuard = { friendGuard = it },
                battery = battery,
                onBattery = { battery = it },
                powerSpot = powerSpot,
                onPowerSpot = { powerSpot = it },
                steelySpirit = steelySpirit,
                onSteelySpirit = { steelySpirit = it },
                flowerGift = flowerGift,
                onFlowerGift = { flowerGift = it },
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = critical,
                onClick = { critical = !critical },
                label = { Text("暴击（×1.5）") },
            )
            if (critical) {
                Text(
                    "无视我方降低的能力等级与对方提升的防御等级",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF6B7278),
                )
            }
        }

        if (selectedMultiHitRange != null) {
            val range = selectedMultiHitRange
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (range.first == range.last) {
                    Text(
                        "多段招式：固定 ${range.first} 段",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF6B7278),
                    )
                } else {
                    Text("段数", style = MaterialTheme.typography.labelMedium)
                    CompactStepper(
                        value = effectiveHits ?: range.first,
                        min = range.first,
                        max = range.last,
                        onChange = { multiHitCount = it },
                    )
                    Text(
                        "多段招式（${range.first}~${range.last} 段），按实际命中段数选",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF6B7278),
                    )
                }
            }
        }

        CalculatorSideCard(
            title = "攻击方",
            state = ownSelection,
            repository = repository,
            isAttacker = true,
            learnableMoves = learnableMoves,
            selectedMove = selectedMove,
            onSelectMove = { selectedMove = it },
            statLabel = offenseLabel,
            primaryStatKey = offenseStat,
            primaryPoints = attackerPoints,
            onPrimaryPoints = { attackerPoints = it },
            stage = attackerStage,
            onStageChange = { attackerStage = it },
            nature = attackerNature,
            onNatureChange = { attackerNature = it },
            showHpPoints = false,
            hpPoints = 0,
            onHpPoints = {},
            showSpeedPoints = needsSpeed,
            speedPoints = speedPoints,
            onSpeedPoints = { speedPoints = it },
            speedNature = attackerSpeedNature,
            onSpeedNature = { attackerSpeedNature = it },
            boostCountLabel = if (needsBoostCount) "能力上升次数" else null,
            boostCount = attackerBoostCount,
            onBoostCount = { attackerBoostCount = it },
            showGender = needsGender,
            status = attackerStatus,
            onStatus = { attackerStatus = it },
            hpMovePower = attackerHpPower,
            hpPercent = attackerHpPercent,
            onHpPercent = { attackerHpPercent = it },
            abilityToggleLabel = ownAbilityToggleLabel,
            abilityToggleOn = ownAbilityActive,
            onAbilityToggle = { attackerAbilityActive = it },
            showScreens = false,
            reflect = false,
            onReflect = {},
            lightScreen = false,
            onLightScreen = {},
            primaryPointsEnabled = !usesDefenderAttack,
            stageEnabled = !usesDefenderAttack,
            natureEnabled = !usesDefenderAttack,
            disabledNote = if (usesDefenderAttack) "欺诈按对方攻击结算，这一栏不参与计算" else null,
            onStateChange = { ownSelection = it },
            onRequestPicker = { pickerRequest = PickerRequest(it, true) },
            extraMoves = extraMoves,
            maxMoveCount = 4,
            onRequestExtraMovePicker = { index -> pickerRequest = PickerRequest(PickerKind.MOVE, true, index) },
            onRemoveExtraMove = { index ->
                val next = ArrayList(extraMoves)
                if (index in next.indices) next.removeAt(index)
                extraMoves = next
            },
        )

        CalculatorSideCard(
            title = "防御方",
            state = opponentSelection,
            repository = repository,
            isAttacker = false,
            learnableMoves = emptyList(),
            selectedMove = "",
            onSelectMove = {},
            statLabel = defenseLabel,
            primaryStatKey = defenseStat,
            primaryPoints = defenderPoints,
            onPrimaryPoints = { defenderPoints = it },
            stage = defenderStage,
            onStageChange = { defenderStage = it },
            nature = defenderNature,
            onNatureChange = { defenderNature = it },
            showHpPoints = true,
            hpPoints = defenderHpPoints,
            onHpPoints = { defenderHpPoints = it },
            showSpeedPoints = needsSpeed,
            speedPoints = defenderSpeedPoints,
            onSpeedPoints = { defenderSpeedPoints = it },
            speedNature = defenderSpeedNature,
            onSpeedNature = { defenderSpeedNature = it },
            showGender = false,
            status = defenderStatus,
            onStatus = { defenderStatus = it },
            hpMovePower = defenderHpPower,
            hpPercent = defenderHpPercent,
            onHpPercent = { defenderHpPercent = it },
            abilityToggleLabel = opponentAbilityToggleLabel,
            abilityToggleOn = opponentAbilityActive,
            onAbilityToggle = { defenderAbilityActive = it },
            showScreens = true,
            reflect = opponentReflect,
            onReflect = { opponentReflect = it },
            lightScreen = opponentLightScreen,
            onLightScreen = { opponentLightScreen = it },
            auroraVeil = auroraVeil,
            onAuroraVeil = { auroraVeil = it },
            stealthRock = opponentStealthRock,
            onStealthRock = { opponentStealthRock = it },
            spikes = opponentSpikes,
            onSpikes = { opponentSpikes = it },
            extraAtkLabel = if (usesDefenderAttack) "对方攻击点数（欺诈取用）" else null,
            extraAtkPoints = if (usesDefenderAttack) defenderAttackPoints else null,
            onExtraAtkPoints = { defenderAttackPoints = it },
            extraAtkNature = if (usesDefenderAttack) defenderAttackNature else null,
            onExtraAtkNature = { defenderAttackNature = it },
            stageLabel = if (usesDefenderAttack) "对方攻击 等级" else "能力等级",
            statPointsNote = if (usesDefenderAttack) "欺诈不吃对方这两项，改看上方攻击点数" else null,
            onStateChange = { opponentSelection = it },
            onRequestPicker = { pickerRequest = PickerRequest(it, false) },
        )

        if (errorMessage.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF5B2525))) {
                Text(errorMessage, Modifier.padding(14.dp))
            }
        }

        val hitsNote = effectiveHits?.let { "多段招式：按 $it 段计算" }.orEmpty()
        val speciesTypes = repository.formFor(ownSelection.config.species)?.types.orEmpty()

        // 面板里「招式」部分逐招列一行：类型/分类/威力/属性一致，以及这一招吃到的攻防两项。
        fun moveDetailFor(id: String): CalculationMoveDetail {
            val entity = learnableMoves.firstOrNull { it.entity.showdownId == id }
            val atkStat = offenseStatFor(id)
            val defStat = defenseStatFor(id)
            val foulPlay = moveUsesDefenderAttack(id)
            return CalculationMoveDetail(
                name = entity?.entity?.displayName ?: id,
                type = entity?.type.orEmpty(),
                category = entity?.category.orEmpty(),
                power = entity?.basePower,
                stab = entity?.type?.let { type -> speciesTypes.any { normalizeShowdownId(it) == normalizeShowdownId(type) } } == true,
                attackerStatLabel = if (foulPlay) "对方攻击" else when (atkStat) {
                    "def" -> "防御"
                    "spa" -> "特攻"
                    else -> "攻击"
                },
                attackerStatValue = if (foulPlay) {
                    opponentSelection.config.actualStats.atk.toIntOrNull()
                } else {
                    ownSelection.config.actualStats.asMap()[atkStat]?.toIntOrNull()
                },
                attackerPoints = if (foulPlay) defenderAttackPoints else attackerPoints,
                attackerNature = if (foulPlay) defenderAttackNature else attackerNature,
                attackerStage = if (foulPlay) null else attackerStage,
                defenderStatLabel = if (defStat == "def") "防御" else "特防",
                defenderStatValue = opponentSelection.config.actualStats.asMap()[defStat]?.toIntOrNull(),
                defenderPoints = defenderPoints,
                defenderNature = defenderNature,
                defenderStage = defenderStage,
            )
        }

        val detailMoves = (listOf(selectedMove) + extraMoves)
            .filter { it.isNotBlank() }
            .distinct()
            .map(::moveDetailFor)
        // 宝可梦本身（特性、持有物、对方 HP）跟招式无关，只列一次；招式各自一行。
        val detail = CalculationDetail(
            attackerAbility = ownSelection.config.ability?.displayName.orEmpty()
                .let { if (ownAbilityActive) "$it（已发动）" else it },
            attackerItem = ownSelection.config.item?.displayName.orEmpty(),
            defenderAbility = opponentSelection.config.ability?.displayName.orEmpty()
                .let { if (opponentAbilityActive) "$it（已发动）" else it },
            defenderItem = opponentSelection.config.item?.displayName.orEmpty(),
            defenderHpValue = opponentSelection.config.actualStats.hp.toIntOrNull(),
            defenderHpPoints = opponentSelection.config.statPoints.hp.toIntOrNull() ?: 0,
            moves = detailMoves,
        )
        // 段数提示只描述主招式，多招时每一招都挂一遍反而误导。
        result?.let {
            CalculationResultCard(
                result = it,
                stateHints = manualStateHints,
                hitsNote = if (extraMoves.isEmpty()) hitsNote else "",
                detail = detail,
                extraNotes = hazardNotes,
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** 种族值一行，样式对齐官方客户端：H70 - A100 - B70 - C105 - D75 - s40 (Total: 460)。 */
@Composable
private fun BaseStatsLine(base: StatFields) {
    val entries = listOf(
        "H" to base.hp,
        "A" to base.atk,
        "B" to base.def,
        "C" to base.spa,
        "D" to base.spd,
        "s" to base.spe,
    )
    if (entries.all { it.second.toIntOrNull() == null }) return
    val total = entries.sumOf { it.second.toIntOrNull() ?: 0 }
    Text(
        buildAnnotatedString {
            entries.forEachIndexed { index, (label, raw) ->
                if (index > 0) withStyle(SpanStyle(color = Color(0xFFBFC3C8))) { append(" - ") }
                withStyle(SpanStyle(color = Color(0xFF8A9099), fontSize = 12.sp)) { append(label) }
                withStyle(SpanStyle(color = Color(0xFF3A3F45), fontWeight = FontWeight.Bold)) {
                    append(raw.toIntOrNull()?.toString() ?: "—")
                }
            }
            withStyle(SpanStyle(color = Color(0xFF8A9099), fontSize = 12.sp)) { append("  (Total: ") }
            withStyle(SpanStyle(color = Color(0xFF3A3F45), fontWeight = FontWeight.Bold)) { append(total.toString()) }
            withStyle(SpanStyle(color = Color(0xFF8A9099), fontSize = 12.sp)) { append(")") }
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** 加点后受影响能力的实际数值，如「HP 145 / 特防 95」。 */
@Composable
private fun ActualStatLine(items: List<Pair<String, String>>) {
    if (items.isEmpty()) return
    Text(
        buildAnnotatedString {
            items.forEachIndexed { index, (label, value) ->
                if (index > 0) withStyle(SpanStyle(color = Color(0xFFBFC3C8))) { append(" / ") }
                withStyle(SpanStyle(color = Color(0xFF6B7278), fontSize = 13.sp)) { append("$label ") }
                withStyle(SpanStyle(color = Color(0xFF23282D), fontWeight = FontWeight.Bold, fontSize = 16.sp)) {
                    append(value)
                }
            }
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

/**
 * 可以「发动」的特性 → 开关文案。勾上等价于给引擎传 abilityOn = true。
 * 只收真正改变这一招伤害的：轻装只影响速度、太乐巴戈斯·零只清天气，都不列。
 */
private val ABILITY_TOGGLE_LABELS = mapOf(
    "Slow Start" to "慢启动仍生效（攻/速 ×0.5）",
    "Plus" to "正电生效（特攻 ×1.5）",
    "Minus" to "负电生效（特攻 ×1.5）",
    "Stakeout" to "蹲守生效（威力 ×2）",
    "Analytic" to "分析生效（威力 ×1.3）",
    "Electromorphosis" to "电力转换生效（电系招 ×2）",
    "Intimidate" to "威吓已发动（对方攻击 -1）",
)

/** 血线型特性：引擎只看当前 HP 是否 ≤ 1/3，勾上就把当前 HP 打到 33%。 */
private val ABILITY_HP_TRIGGER_LABELS = mapOf(
    "Overgrow" to "茂盛已触发（当前 HP 33%，草系招 ×1.5）",
    "Blaze" to "猛火已触发（当前 HP 33%，火系招 ×1.5）",
    "Torrent" to "激流已触发（当前 HP 33%，水系招 ×1.5）",
    "Swarm" to "虫之预感已触发（当前 HP 33%，虫系招 ×1.5）",
)

private const val ABILITY_HP_TRIGGER_PERCENT = 33

/** 招式列表的一行：序号 + 属性图标 + 招式名 + 威力 + 删除。首招不可删，右侧留白保持对齐。 */
@Composable
private fun MoveSlotRow(
    index: Int,
    type: String?,
    name: String,
    power: Int?,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, Color(0xFFD9DDE3), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            index.toString(),
            modifier = Modifier.width(14.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF9AA0A6),
        )
        if (type != null) {
            TypeBadge(type, compact = true, modifier = Modifier.widthIn(min = 44.dp).height(20.dp))
        } else {
            Spacer(Modifier.width(44.dp))
        }
        Text(
            name,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            if (power != null && power > 0) "威力 $power" else "",
            modifier = Modifier.width(56.dp),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF6B7278),
        )
        if (onRemove != null) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .clickable { onRemove() },
                contentAlignment = Alignment.Center,
            ) {
                Text("✕", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA0A6))
            }
        } else {
            Spacer(Modifier.width(30.dp))
        }
    }
}

@Composable
private fun CalculatorSideCard(
    title: String,
    state: CalculatorPokemonState,
    repository: OpponentPresetRepository,
    isAttacker: Boolean,
    learnableMoves: List<MoveValue>,
    selectedMove: String,
    onSelectMove: (String) -> Unit,
    statLabel: String,
    primaryPoints: Int,
    onPrimaryPoints: (Int) -> Unit,
    stage: Int,
    onStageChange: (Int) -> Unit,
    nature: Double,
    onNatureChange: (Double) -> Unit,
    showHpPoints: Boolean,
    hpPoints: Int,
    onHpPoints: (Int) -> Unit,
    showSpeedPoints: Boolean,
    speedPoints: Int,
    onSpeedPoints: (Int) -> Unit,
    speedNature: Double = 1.0,
    onSpeedNature: (Double) -> Unit = {},
    boostCountLabel: String? = null,
    boostCount: Int = 0,
    onBoostCount: (Int) -> Unit = {},
    showGender: Boolean,
    showScreens: Boolean,
    reflect: Boolean,
    onReflect: (Boolean) -> Unit,
    lightScreen: Boolean,
    onLightScreen: (Boolean) -> Unit,
    auroraVeil: Boolean = false,
    onAuroraVeil: (Boolean) -> Unit = {},
    /** 防守方场上的钉子：隐形岩 + 撒菱层数，引擎会把踩钉伤害并进「几发打倒」的判定。 */
    stealthRock: Boolean = false,
    onStealthRock: (Boolean) -> Unit = {},
    spikes: Int = 0,
    onSpikes: (Int) -> Unit = {},
    // 欺诈：攻击方一侧的点数/性格/等级失效；防守方一侧多出「对方攻击」点数与性格。
    primaryPointsEnabled: Boolean = true,
    stageEnabled: Boolean = true,
    natureEnabled: Boolean = true,
    disabledNote: String? = null,
    extraAtkLabel: String? = null,
    extraAtkPoints: Int? = null,
    onExtraAtkPoints: (Int) -> Unit = {},
    extraAtkNature: Double? = null,
    onExtraAtkNature: (Double) -> Unit = {},
    stageLabel: String = "能力等级",
    // 主加点项对应的能力键（atk/def/spa/spd），用于推算实际数值。
    primaryStatKey: String = "atk",
    statPointsNote: String? = null,
    onStateChange: (CalculatorPokemonState) -> Unit,
    onRequestPicker: (PickerKind) -> Unit,
    status: String = "",
    onStatus: (String) -> Unit = {},
    hpMovePower: Int? = null,
    hpPercent: Int = 100,
    onHpPercent: (Int) -> Unit = {},
    /** 「可发动」特性的开关文案；null 表示这个特性不需要开关（直接算或与伤害无关）。 */
    abilityToggleLabel: String? = null,
    abilityToggleOn: Boolean = false,
    onAbilityToggle: (Boolean) -> Unit = {},
    /** 主招式之外追加的招式 id，按顺序排在主招式后面。 */
    extraMoves: List<String> = emptyList(),
    maxMoveCount: Int = 4,
    onRequestExtraMovePicker: (Int) -> Unit = {},
    onRemoveExtraMove: (Int) -> Unit = {},
) {
    var screensExpanded by remember { mutableStateOf(false) }
    val config = state.config
    val speciesAbilities = repository.abilitiesFor(config.species)
    val abilities = (listOfNotNull(config.ability) + speciesAbilities)
        .distinctBy { it.showdownId.lowercase() }
    val selectedMoveValue = learnableMoves.firstOrNull { it.entity.showdownId == selectedMove }
    val selectedMoveName = selectedMoveValue?.entity?.displayName ?: "未选择招式"
    val selectedMoveType = selectedMoveValue?.type
    val selectedMovePower = selectedMoveValue?.basePower

    // 种族值 + 当前加点 + 性格推出的实际能力值，供调点数时即时对照。
    val baseStats = repository.formFor(config.species)?.baseStats
    val atkPoints = when {
        primaryStatKey == "atk" -> primaryPoints.toString()
        extraAtkPoints != null -> extraAtkPoints.toString()
        else -> ""
    }
    val pointFields = StatFields(
        hp = if (showHpPoints) hpPoints.toString() else "",
        atk = atkPoints,
        def = if (primaryStatKey == "def") primaryPoints.toString() else "",
        spa = if (primaryStatKey == "spa") primaryPoints.toString() else "",
        spd = if (primaryStatKey == "spd") primaryPoints.toString() else "",
        spe = if (showSpeedPoints) speedPoints.toString() else "",
    )

    fun actualValue(stat: String, multiplier: Double): String? =
        repository.statsWithNatureMultiplier(config.species, pointFields, stat, multiplier)
            .asMap()[stat]?.takeIf { it.isNotBlank() }

    val actualStatItems = buildList {
        if (showHpPoints) actualValue("hp", 1.0)?.let { add("HP" to it) }
        if (primaryPointsEnabled) actualValue(primaryStatKey, nature)?.let { add(statLabel to it) }
        if (showSpeedPoints) actualValue("spe", speedNature)?.let { add("速度" to it) }
        if (extraAtkLabel != null) actualValue("atk", extraAtkNature ?: 1.0)?.let { add("对方攻击" to it) }
    }

    fun updateConfig(next: PokemonConfig) {
        onStateChange(state.copy(config = next, sourceLabel = "手动配置", profileId = null))
    }

    // 特性不再有「无」这个选项：默认落到这只宝可梦的第一个特性。
    LaunchedEffect(config.species.showdownId, abilities.size) {
        if (config.ability == null && abilities.isNotEmpty()) {
            updateConfig(config.copy(ability = abilities.first()))
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PokemonAvatar(
                    showdownId = config.species.showdownId,
                    displayName = config.species.displayName,
                    size = 56.dp,
                    fallbackColor = Color(0xFFE3E5EA),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onRequestPicker(PickerKind.SPECIES) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(config.species.displayName, modifier = Modifier.weight(1f), textAlign = TextAlign.Start)
                        Text("›", color = Color(0xFF9AA0A6))
                    }
                }
            }

            // 招式单独占满整张卡片的宽度，跟上面的宝可梦一栏左右对齐，序号/图标/威力按列对齐。
            if (isAttacker) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MoveSlotRow(
                        index = 1,
                        type = selectedMoveType,
                        name = selectedMoveName,
                        power = selectedMovePower,
                        onClick = { onRequestPicker(PickerKind.MOVE) },
                        onRemove = null,
                    )
                    extraMoves.forEachIndexed { index, id ->
                        val value = learnableMoves.firstOrNull { it.entity.showdownId == id }
                        MoveSlotRow(
                            index = index + 2,
                            type = value?.type,
                            name = value?.entity?.displayName ?: id,
                            power = value?.basePower,
                            onClick = { onRequestExtraMovePicker(index + 1) },
                            onRemove = { onRemoveExtraMove(index) },
                        )
                    }
                    if (extraMoves.size + 1 < maxMoveCount) {
                        OutlinedButton(
                            onClick = { onRequestExtraMovePicker(extraMoves.size + 1) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp),
                        ) {
                            Text("＋ 添加招式", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            baseStats?.let { BaseStatsLine(it) }

            // 左侧「性格 ×0.9 ×1.0 ×1.1」整体左对齐，右侧「能力等级 − 0 +」整体右对齐
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "性格",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (natureEnabled) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF9AA0A6),
                )
                listOf(0.9 to "×0.9", 1.0 to "×1.0", 1.1 to "×1.1").forEach { (value, label) ->
                    CompactChoiceChip(
                        label = label,
                        selected = kotlin.math.abs(nature - value) < 0.001,
                        onClick = { onNatureChange(value) },
                        enabled = natureEnabled,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    stageLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (stageEnabled) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF9AA0A6),
                )
                CompactStepper(stage, -6, 6, onStageChange, enabled = stageEnabled)
            }

            disabledNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF9AA0A6),
                )
            }

            extraAtkLabel?.let { label ->
                StepperField(label, extraAtkPoints ?: 0, 0, 32, Modifier.fillMaxWidth(), onChange = onExtraAtkPoints)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "攻击性格修正",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    listOf(0.9 to "×0.9", 1.0 to "×1.0", 1.1 to "×1.1").forEach { (value, chipLabel) ->
                        CompactChoiceChip(
                            label = chipLabel,
                            selected = kotlin.math.abs((extraAtkNature ?: 1.0) - value) < 0.001,
                            onClick = { onExtraAtkNature(value) },
                        )
                    }
                }
            }

            if (showHpPoints) {
                StepperField("生命点数", hpPoints, 0, 32, Modifier.fillMaxWidth(), onHpPoints)
            }
            StepperField(
                "$statLabel 点数",
                primaryPoints,
                0,
                32,
                Modifier.fillMaxWidth(),
                enabled = primaryPointsEnabled,
                onChange = onPrimaryPoints,
            )
            statPointsNote?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF9AA0A6),
                )
            }
            ActualStatLine(actualStatItems)
            if (showSpeedPoints || boostCountLabel != null || hpMovePower != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFEFF6F3))
                        .border(1.dp, Color(0xFFC8E0D6), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "因所选招式追加的条件",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF2F6B5E),
                    )
                    if (showSpeedPoints) {
                        StepperField("速度点数（电球／陀螺球用）", speedPoints, 0, 32, Modifier.fillMaxWidth(), onSpeedPoints)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "速度性格修正",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            listOf(0.9 to "×0.9", 1.0 to "×1.0", 1.1 to "×1.1").forEach { (value, chipLabel) ->
                                CompactChoiceChip(
                                    label = chipLabel,
                                    selected = kotlin.math.abs(speedNature - value) < 0.001,
                                    onClick = { onSpeedNature(value) },
                                )
                            }
                        }
                    }

                    boostCountLabel?.let { label ->
                        Text(
                            "$label → 威力 ${storedPowerBasePower(boostCount)}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        CompactStepper(boostCount, 0, 12, onBoostCount)
                    }

                    hpMovePower?.let { power ->
                        Text(
                            "自身剩余 HP% → 威力 $power",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Slider(
                                value = hpPercent.toFloat(),
                                onValueChange = { onHpPercent(it.roundToInt().coerceIn(1, 100)) },
                                valueRange = 1f..100f,
                                modifier = Modifier.weight(1f),
                            )
                            Text("$hpPercent%", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            // 特性、持有物、状态三栏同一行，各占三等分，省出纵向空间。
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SimplePicker<EntityValue?>(
                    label = "特性",
                    options = abilities,
                    selected = config.ability,
                    display = { it?.displayName ?: "—" },
                    onSelect = { ability -> updateConfig(config.copy(ability = ability)) },
                    modifier = Modifier.weight(1.1f),
                )
                Column(
                    Modifier.weight(1.1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("持有物", style = MaterialTheme.typography.labelMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { onRequestPicker(PickerKind.ITEM) },
                            modifier = Modifier.weight(1f),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                config.item?.displayName ?: "无",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text("▼", style = MaterialTheme.typography.bodySmall)
                        }
                        if (config.item != null) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { updateConfig(config.copy(item = null)) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("✕", style = MaterialTheme.typography.labelSmall, color = Color(0xFF9AA0A6))
                            }
                        }
                    }
                }
                CompactPicker(
                    label = "状态",
                    options = listOf(
                        "" to "无",
                        "brn" to "灼伤",
                        "psn" to "中毒",
                        "tox" to "剧毒",
                        "par" to "麻痹",
                        "slp" to "睡眠",
                        "frz" to "冰冻",
                    ),
                    selected = status,
                    modifier = Modifier.weight(1f),
                    onSelect = onStatus,
                )
            }

            // 可发动特性（威吓、蹲守、茂盛…）：勾上才算进这次伤害，不勾就按没发动算。
            abilityToggleLabel?.let { label ->
                val accent = Color(0xFF2F6B5E)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (abilityToggleOn) Color(0xFFE7F3EE) else Color(0xFFF7F8FA))
                        .border(
                            1.dp,
                            if (abilityToggleOn) Color(0xFF9FCFBC) else Color(0xFFE3E5EA),
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { onAbilityToggle(!abilityToggleOn) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (abilityToggleOn) accent else Color(0xFFFFFFFF))
                            .border(1.dp, if (abilityToggleOn) accent else Color(0xFFC7CBD1), RoundedCornerShape(5.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (abilityToggleOn) {
                            Text("✓", style = MaterialTheme.typography.labelSmall, color = Color.White)
                        }
                    }
                    Text(
                        label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (abilityToggleOn) accent else Color(0xFF6B7278),
                    )
                }
            }

            if (showGender) {
                Text("性别（斗争心用）", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(null to "未知", "M" to "雄", "F" to "雌").forEach { (gender, label) ->
                        FilterChip(
                            selected = config.gender == gender,
                            onClick = { updateConfig(config.copy(gender = gender)) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            if (showScreens) {
                TextButton(onClick = { screensExpanded = !screensExpanded }) {
                    Text(
                        if (screensExpanded) "对战条件（墙/钉子）▴" else "对战条件（墙/钉子）▾",
                    )
                }
                if (screensExpanded) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = reflect,
                            onClick = { onReflect(!reflect) },
                            label = { Text("反射壁") },
                        )
                        FilterChip(
                            selected = lightScreen,
                            onClick = { onLightScreen(!lightScreen) },
                            label = { Text("光墙") },
                        )
                        FilterChip(
                            selected = auroraVeil,
                            onClick = { onAuroraVeil(!auroraVeil) },
                            label = { Text("极光幕") },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = stealthRock,
                            onClick = { onStealthRock(!stealthRock) },
                            label = { Text("隐形岩") },
                        )
                        Spacer(Modifier.weight(0.4f))
                        Text("撒菱", style = MaterialTheme.typography.labelMedium)
                        CompactStepper(spikes, 0, 3, onSpikes)
                        Text(
                            if (spikes == 0) "未撒" else "$spikes 层",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF6B7278),
                        )
                        Spacer(Modifier.weight(0.6f))
                    }
                }
            }
        }
    }
}

@Composable
private fun StepperField(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
    enabled: Boolean = true,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(value.toString()) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun commitDraft() {
        val parsed = draft.toIntOrNull() ?: value
        onChange(parsed.coerceIn(min, max))
        editing = false
        keyboard?.hide()
    }

    /**
     * 步进／一键落位。
     *
     * 输入框正在编辑时，手指按到按钮会先让输入框失焦，失焦回调会把 draft 提交回去；
     * 如果按钮直接基于旧的 value 加减，就会被这次提交覆盖掉（表现为「点加减号没反应」）。
     * 所以编辑中先以 draft 为准结算，再基于结算结果步进，并退出编辑态。
     */
    fun step(transform: (Int) -> Int) {
        val base = if (editing) (draft.toIntOrNull() ?: value).coerceIn(min, max) else value
        onChange(transform(base).coerceIn(min, max))
        editing = false
        keyboard?.hide()
    }

    LaunchedEffect(editing) {
        if (editing) focusRequester.requestFocus()
    }

    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) Color.Unspecified else Color(0xFF9AA0A6),
        )
        // 两端提供「最小 / 最大」一键落位，中间数字可直接点进去输入
        CompactTextButton("最小", enabled = enabled && value > min) { step { min } }
        CompactRoundButton("−", enabled = enabled && value > min) { step { it - 1 } }
        NumericValueBox(
            value = value,
            editing = editing,
            draft = draft,
            onDraftChange = { draft = it },
            onBeginEdit = {
                if (enabled) {
                    draft = value.toString()
                    editing = true
                }
            },
            onCommit = { if (editing) commitDraft() },
            focusRequester = focusRequester,
            enabled = enabled,
        )
        CompactRoundButton("+", enabled = enabled && value < max) { step { it + 1 } }
        CompactTextButton("最大", enabled = enabled && value < max) { step { max } }
    }
}

@Composable
private fun NumericValueBox(
    value: Int,
    editing: Boolean,
    draft: String,
    onDraftChange: (String) -> Unit,
    onBeginEdit: () -> Unit,
    onCommit: () -> Unit,
    focusRequester: FocusRequester,
    enabled: Boolean = true,
) {
    var hadFocus by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(52.dp)
            .height(32.dp)
            .background(
                if (editing) Color(0xFFFFFFFF) else Color(0xFFF1F2F6),
                RoundedCornerShape(50),
            )
            .then(
                if (editing) {
                    Modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled && !editing, onClick = onBeginEdit),
        contentAlignment = Alignment.Center,
    ) {
        if (editing) {
            BasicTextField(
                value = draft,
                onValueChange = { input -> onDraftChange(input.filter { it.isDigit() }.take(3)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onCommit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            hadFocus = true
                        } else if (hadFocus) {
                            hadFocus = false
                            onCommit()
                        }
                    },
            )
        } else {
            Text(
                if (value > 0) "+$value" else value.toString(),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = if (enabled) Color.Unspecified else Color(0xFF9AA0A6),
            )
        }
    }
}

@Composable
private fun CompactStepper(
    value: Int,
    min: Int,
    max: Int,
    onChange: (Int) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        CompactRoundButton("−", enabled = enabled && value > min) { onChange((value - 1).coerceAtLeast(min)) }
        Text(
            if (value > 0) "+$value" else value.toString(),
            modifier = Modifier.widthIn(min = 30.dp),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = if (enabled) Color.Unspecified else Color(0xFF9AA0A6),
        )
        CompactRoundButton("+", enabled = enabled && value < max) { onChange((value + 1).coerceAtMost(max)) }
    }
}

@Composable
private fun CompactRoundButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(32.dp)
            .background(
                if (enabled) Color(0xFFF1F2F6) else Color(0xFFF7F8FA),
                RoundedCornerShape(50),
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun CompactTextButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .background(
                if (enabled) Color(0xFFF1F2F6) else Color(0xFFF7F8FA),
                RoundedCornerShape(50),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun CompactChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    Color(0xFFF1F2F6)
                },
                RoundedCornerShape(50),
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = when {
                !enabled -> Color(0xFF9AA0A6)
                selected -> MaterialTheme.colorScheme.onSecondaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
private fun PokemonConfigEditor(
    state: PokemonConfig,
    repository: OpponentPresetRepository,
    onChange: (PokemonConfig) -> Unit,
) {
    var levelText by remember(state.species.showdownId, state.level) { mutableStateOf(state.level.toString()) }
    var chooseSpecies by remember { mutableStateOf(false) }
    var chooseItem by remember { mutableStateOf(false) }
    var moveTarget by remember { mutableStateOf<Int?>(null) }
    val abilities = (listOfNotNull(state.ability) + repository.abilitiesFor(state.species))
        .distinctBy { it.showdownId.lowercase() }
    val moveOptions = repository.configuredMoveOptionsFor(state.species, state.moves)

    if (chooseSpecies) {
        EntitySearchDialog(
            title = "选择宝可梦",
            entities = repository.speciesCatalog,
            onDismiss = { chooseSpecies = false },
            onSelect = { species ->
                onChange(repository.configFor(species))
                chooseSpecies = false
            },
        )
    }
    if (chooseItem) {
        EntitySearchDialog(
            title = "选择道具",
            entities = repository.itemCatalog,
            onDismiss = { chooseItem = false },
            onSelect = { item -> onChange(state.copy(item = item)); chooseItem = false },
        )
    }
    moveTarget?.let { target ->
        MoveSearchDialog(
            title = if (target < state.moves.size) "更换招式" else "添加招式",
            moves = moveOptions,
            repository = repository,
            onDismiss = { moveTarget = null },
            onSelect = { move ->
                val updated = state.moves.toMutableList()
                if (target < updated.size) updated[target] = move else updated.add(move)
                onChange(state.copy(moves = updated.distinctBy { it.entity.showdownId }.take(4)))
                moveTarget = null
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { chooseSpecies = true }, modifier = Modifier.fillMaxWidth()) {
            Text("宝可梦：${state.species.displayName}", modifier = Modifier.weight(1f))
            Text("选择")
        }
        OutlinedTextField(
            value = levelText,
            onValueChange = { value ->
                levelText = value.filter(Char::isDigit).take(3)
                levelText.toIntOrNull()?.let { onChange(state.copy(level = it.coerceIn(1, 100))) }
            },
            label = { Text("等级") },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = dismissingKeyboardActions(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SimplePicker<EntityValue?>(
            label = "性格数值修正",
            options = listOf(null) + repository.natures.map(NatureOption::entity),
            selected = state.statAlignment,
            display = { it?.displayName ?: "中性或未指定" },
            onSelect = { onChange(state.copy(statAlignment = it)) },
        )
        SimplePicker<EntityValue?>(
            label = "特性",
            options = listOf(null) + abilities,
            selected = state.ability,
            display = { it?.displayName ?: "未设置" },
            onSelect = { onChange(state.copy(ability = it)) },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { chooseItem = true }, modifier = Modifier.weight(1f)) {
                Text("道具：${state.item?.displayName ?: "无"}")
            }
            if (state.item != null) TextButton(onClick = { onChange(state.copy(item = null)) }) { Text("清除") }
        }
        Text("招式", fontWeight = FontWeight.SemiBold)
        state.moves.forEachIndexed { index, move ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { moveTarget = index }, modifier = Modifier.weight(1f)) {
                    Text("${index + 1}. ${move.entity.displayName}")
                }
                TextButton(onClick = {
                    onChange(state.copy(moves = state.moves.toMutableList().apply { removeAt(index) }))
                }) { Text("移除") }
            }
        }
        if (state.moves.size < 4) {
            OutlinedButton(onClick = { moveTarget = state.moves.size }, modifier = Modifier.fillMaxWidth()) {
                Text("添加招式")
            }
        }
        state.moveSlotReminder()?.let { reminder ->
            Text(reminder, color = Color(0xFFB26A00), style = MaterialTheme.typography.bodySmall)
        }
        Text("实际能力值", fontWeight = FontWeight.SemiBold)
        StatEditor(state.actualStats) { onChange(state.copy(actualStats = it)) }
        Text("能力加点（可留空）", fontWeight = FontWeight.SemiBold)
        StatEditor(state.statPoints) { onChange(state.copy(statPoints = it)) }
    }
}

private enum class PickerKind { SPECIES, ITEM, MOVE }

private fun categoryLabelFor(category: String?): String = when (category) {
    "Physical" -> "物理"
    "Special" -> "特殊"
    else -> "变化"
}

private data class PickerRequest(val kind: PickerKind, val attacker: Boolean, val moveIndex: Int = 0)

private data class PickerEntry(
    val id: String,
    val label: String,
    val searchKeys: List<String>,
    val avatarShowdownId: String? = null,
    val itemIcon: String? = null,
    val type: String? = null,
    val subtitle: String? = null,
) {
    fun matchesQuery(rawQuery: String): Boolean {
        val query = normalizeSearchText(rawQuery)
        if (query.isBlank()) return true
        return searchKeys.any { normalizeSearchText(it).contains(query) }
    }
}

private fun EntityValue.asPickerEntry(): PickerEntry = PickerEntry(
    id = showdownId,
    label = displayName,
    searchKeys = listOf(displayName, showdownId, canonicalId),
    avatarShowdownId = showdownId,
)

@Composable
private fun SelectionPage(
    title: String,
    hint: String,
    entries: List<PickerEntry>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(entries, query) { entries.filter { it.matchesQuery(query) } }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // 选择页面是叠在计算器上的一层，返回键只关掉这一层，不要直接退出 app。
    BackHandler(enabled = true) { onDismiss() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(80)
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text("取消") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(hint) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = dismissingKeyboardActions(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )
            Text(
                if (query.isBlank()) "共 ${entries.size} 项" else "匹配 ${filtered.size} 项",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (filtered.isEmpty()) {
                Text("没有找到匹配项", color = Color(0xFFB26A00))
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(filtered.take(300)) { _, entry ->
                    PickerRow(entry, onSelect)
                }
            }
        }
    }
}

@Composable
private fun PickerRow(entry: PickerEntry, onSelect: (String) -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable { onSelect(entry.id) },
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                entry.avatarShowdownId != null -> PokemonAvatar(
                    showdownId = entry.avatarShowdownId,
                    displayName = entry.label,
                    size = 40.dp,
                )
                entry.itemIcon != null -> ItemAvatar(entry.itemIcon, entry.label, size = 36.dp)
                entry.type != null -> TypeBadge(entry.type, compact = true, modifier = Modifier.widthIn(min = 52.dp).height(22.dp))
                else -> Unit
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                entry.subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text("›", color = Color(0xFF9AA0A6))
        }
    }
}

@Composable
private fun MoveSearchDialog(
    title: String,
    moves: List<MoveValue>,
    repository: OpponentPresetRepository,
    onDismiss: () -> Unit,
    onSelect: (MoveValue) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }
    val filtered = remember(moves, query) { moves.filter { it.matchesSearch(query) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索招式中文名") },
                    supportingText = { Text("也支持英文名称") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = dismissingKeyboardActions(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(filtered.take(100)) { _, move ->
                        TextButton(onClick = { onSelect(move) }, modifier = Modifier.fillMaxWidth()) {
                            Text("[${repository.moveTypeLabel(move)}] ${move.entity.displayName}", modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    Text("没有找到匹配项", color = Color(0xFFB26A00))
                } else if (filtered.size > 100) {
                    Text("结果较多，请继续输入关键词。", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun EntitySearchDialog(
    title: String,
    entities: List<EntityValue>,
    onDismiss: () -> Unit,
    onSelect: (EntityValue) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }
    val filtered = remember(entities, query) { entities.filter { it.matchesSearch(query) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索中文名") },
                    supportingText = { Text("也支持英文名称") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = dismissingKeyboardActions(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(filtered.take(100)) { _, entity ->
                        TextButton(onClick = { onSelect(entity) }, modifier = Modifier.fillMaxWidth()) {
                            Text(entity.displayName, modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    Text("没有找到匹配项", color = Color(0xFFB26A00))
                } else if (filtered.size > 100) {
                    Text("结果较多，请继续输入关键词。", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun StatEditor(value: StatFields, onChange: (StatFields) -> Unit) {
    StatRow(
        listOf("生命" to value.hp, "攻击" to value.atk, "防御" to value.def),
    ) { index, text ->
        onChange(
            when (index) {
                0 -> value.copy(hp = text)
                1 -> value.copy(atk = text)
                else -> value.copy(def = text)
            }
        )
    }
    StatRow(
        listOf("特攻" to value.spa, "特防" to value.spd, "速度" to value.spe),
    ) { index, text ->
        onChange(
            when (index) {
                0 -> value.copy(spa = text)
                1 -> value.copy(spd = text)
                else -> value.copy(spe = text)
            }
        )
    }
}

@Composable
private fun StatRow(values: List<Pair<String, String>>, onChange: (Int, String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEachIndexed { index, (label, value) ->
            OutlinedTextField(
                value = value,
                onValueChange = { onChange(index, it.filter(Char::isDigit).take(3)) },
                label = { Text(label) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = dismissingKeyboardActions(),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun dismissingKeyboardActions(): KeyboardActions {
    val focusManager = LocalFocusManager.current
    return KeyboardActions(
        onDone = { focusManager.clearFocus() },
        onSearch = { focusManager.clearFocus() },
    )
}

/**
 * 把当前选中的天气/场地/其他状态翻译成「对伤害有什么影响」的说明，
 * 只在计算器页展示（引擎本身已按这些字段计算）。
 */
private fun buildStateHints(
    moveId: String,
    moveType: String = "",
    weather: String,
    terrain: String,
    gravity: Boolean,
    wonderRoom: Boolean,
    magicRoom: Boolean,
    ownTailwind: Boolean,
    opponentTailwind: Boolean,
    ownPowerTrick: Boolean,
    opponentPowerTrick: Boolean,
    charged: Boolean = false,
    attackerGrounded: Boolean = true,
    defenderGrounded: Boolean = true,
    helpingHand: Boolean,
    friendGuard: Boolean,
    auroraVeil: Boolean,
    battery: Boolean = false,
    powerSpot: Boolean = false,
    steelySpirit: Boolean = false,
    flowerGift: Boolean = false,
    attackerStatus: String = "",
    defenderStatus: String = "",
): List<String> {
    val move = moveId.lowercase().filter { it.isLetterOrDigit() }
    val hints = mutableListOf<String>()
    fun has(vararg ids: String) = ids.any { move == it }

    when (weather) {
        "Sun" -> hints += "晴天：火系招式 1.5 倍、水系 0.5 倍"
        "Rain" -> hints += "雨天：水系招式 1.5 倍、火系 0.5 倍"
        "Sand" -> hints += "沙暴：日光束 / 日光刃 威力减半"
        "Snow" -> hints += "雪天：日光束 / 日光刃 威力减半"
    }
    if (weather.isNotBlank()) {
        if (has("weatherball")) hints += "气象球：威力 2 倍，属性跟随天气"
        if (has("hydrosteam") && weather == "Sun") hints += "水蒸气：晴天威力 1.5 倍"
        if (has("solarbeam", "solarblade") && weather in listOf("Rain", "Sand", "Snow")) {
            hints += "日光类招式在当前天气下威力减半"
        }
    }

    when (terrain) {
        "Electric" -> {
            hints += if (attackerGrounded) {
                "电气场地：我方接地，电气系招式 1.3 倍"
            } else {
                "电气场地：我方不接地（飞行系 / 浮游 / 气球），电气招式没有 1.3 倍加成"
            }
            if (has("risingvoltage")) {
                hints += if (defenderGrounded) {
                    "电力上升：对方接地，威力 2 倍"
                } else {
                    "电力上升：对方不接地（飞行系 / 浮游 / 气球），威力不翻倍"
                }
            }
            if (has("psyblade")) hints += "精神之刃：电气场地威力 1.5 倍"
        }
        "Grassy" -> {
            hints += if (attackerGrounded) {
                "青草场地：我方接地，草系招式 1.3 倍"
            } else {
                "青草场地：我方不接地，草系招式没有 1.3 倍加成"
            }
            if (has("earthquake", "bulldoze")) {
                hints += if (defenderGrounded) {
                    "青草场地：对方接地，地震 / 重踏威力减半"
                } else {
                    "青草场地：对方不接地，地震 / 重踏不受影响"
                }
            }
        }
        "Psychic" -> {
            hints += if (attackerGrounded) {
                "精神场地：我方接地，超能系招式 1.3 倍"
            } else {
                "精神场地：我方不接地，超能系招式没有 1.3 倍加成"
            }
            if (has("expandingforce")) {
                hints += if (attackerGrounded) {
                    "广域战力：威力 1.5 倍，双打变范围攻击"
                } else {
                    "广域战力：我方不接地，威力不提升"
                }
            }
        }
        "Misty" -> {
            if (moveType.equals("Dragon", ignoreCase = true)) {
                hints += if (defenderGrounded) {
                    "薄雾场地：对方接地，龙系招式威力减半"
                } else {
                    "薄雾场地：对方不接地，龙系招式不受影响"
                }
            }
            if (has("mistyexplosion")) {
                hints += if (attackerGrounded) {
                    "薄雾爆炸：威力 1.5 倍"
                } else {
                    "薄雾爆炸：我方不接地，威力不提升"
                }
            }
        }
    }
    if (terrain.isNotBlank() && has("terrainpulse")) {
        hints += if (attackerGrounded) "大地波动：威力 2 倍，属性跟随场地"
        else "大地波动：我方不接地，威力不提升"
    }
    if (terrain == "Psychic") hints += "精神场地下，对方接地时先制招式会失效"

    if (gravity) {
        hints += "重力：全场接地，地面系招式可以打中飞行 / 飘浮 / 气球"
        if (has("gravapple")) hints += "万有引力：威力 1.5 倍"
    }
    if (wonderRoom) hints += "奇妙空间：防御与特防互换，扑击、精神冲击类反过来取另一项"
    if (magicRoom) {
        hints += "魔法空间：全部道具失效（命玉、专爱、石板等都不算）"
        if (has("acrobatics")) hints += "杂技：因无道具生效，威力 2 倍"
    }
    if (ownPowerTrick) hints += "我方力量戏法：攻击与防御互换，扑击按互换后的数值"
    if (opponentPowerTrick) hints += "对方力量戏法：对方攻击与防御互换"
    if (ownTailwind) hints += "我方顺风：我方速度 2 倍（陀螺球 / 电球与出手顺序）"
    if (opponentTailwind) hints += "对方顺风：对方速度 2 倍（陀螺球 / 电球与出手顺序）"
    if (charged) hints += "充电：电系招式威力 2 倍（只对电气系招式生效）"
    if (helpingHand) hints += "帮助：伤害 1.5 倍"
    if (friendGuard) hints += "友情防守：伤害 0.75 倍"
    if (battery) hints += "电池：特殊招式 1.3 倍"
    if (powerSpot) hints += "能量点：伤害 1.3 倍"
    if (steelySpirit) hints += "钢之意志：钢系招式 1.5 倍"
    if (flowerGift) hints += "花之礼：晴天时攻击 1.5 倍"
    if (auroraVeil) hints += "极光幕：伤害 0.5 倍"
    if (attackerStatus == "brn") hints += "我方灼伤：物理招式伤害减半（毅力等特性会自动抵消）"
    if (attackerStatus.isNotBlank() && has("facade")) hints += "硬撑：我方带异常状态时威力 2 倍"
    if (defenderStatus in listOf("psn", "tox") && has("venoshock")) hints += "毒液冲击：目标中毒时威力 2 倍"
    if (defenderStatus.isNotBlank() && has("hex")) hints += "祸不单行：目标带异常状态时威力 2 倍"
    return hints
}

/**
 * 一次攻击占对方满血的比例条：深色到最低伤害，浅色到最高伤害，右端留白是剩余血量。
 * 超过 100% 时用琥珀色，表示这一击可能直接击倒。
 */
@Composable
private fun DamagePercentBar(minPercent: Double, maxPercent: Double, totalHp: Int) {
    val lo = (minPercent / 100.0).coerceIn(0.0, 1.0).toFloat()
    val hi = (maxPercent / 100.0).coerceIn(0.0, 1.0).toFloat()
    val canKo = maxPercent >= 100.0
    val strong = if (canKo) Color(0xFFE8A33D) else Color(0xFF2E9E7A)
    val soft = if (canKo) Color(0xFFF6DCAE) else Color(0xFFA7DCC6)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).height(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFFE9EDF0)),
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(hi.coerceAtLeast(0.0001f)).fillMaxHeight().background(soft))
                Spacer(Modifier.weight((1f - hi).coerceAtLeast(0.0001f)))
            }
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(lo.coerceAtLeast(0.0001f)).fillMaxHeight().background(strong))
                Spacer(Modifier.weight((1f - lo).coerceAtLeast(0.0001f)))
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xE62A3A33))
                    .padding(horizontal = 7.dp, vertical = 1.dp),
            ) {
                Text(
                    "${formatPercent(minPercent)} – ${formatPercent(maxPercent)}",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Text(
            "HP $totalHp",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF6B7278),
            maxLines = 1,
        )
    }
}

@Composable
private fun CalculationResultCard(
    result: CalculationUiResult,
    stateHints: List<String> = emptyList(),
    hitsNote: String = "",
    detail: CalculationDetail? = null,
    extraNotes: List<String> = emptyList(),
) {
    SectionCard(if (result.direction == "OWN_TO_OPPONENT") "结果：我方输出" else "结果：我方承伤") {
        Text("${result.attacker}  →  ${result.defender}", fontWeight = FontWeight.Bold)
        result.moves.forEachIndexed { index, move ->
            if (index > 0) HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(move.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                DamagePercentBar(move.minPercent, move.maxPercent, move.totalHp)
                Text("${move.minDamage} – ${move.maxDamage} 点生命值", style = MaterialTheme.typography.bodySmall)
                Text(
                    move.koLine,
                    fontWeight = FontWeight.Bold,
                    color = if (move.maxPercent >= 100.0) Color(0xFFC8641B) else Color(0xFF2E7D63),
                )
                if (hitsNote.isNotBlank()) {
                    Text(hitsNote, style = MaterialTheme.typography.bodySmall, color = Color(0xFF6B7278))
                }
                move.assumptions.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (result.moves.size >= 2) {
            HorizontalDivider()
            val totalMin = result.moves.sumOf { it.minPercent }
            val totalMax = result.moves.sumOf { it.maxPercent }
            val totalMinDamage = result.moves.sumOf { it.minDamage }
            val totalMaxDamage = result.moves.sumOf { it.maxDamage }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "合计（${result.moves.size} 招累计）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                DamagePercentBar(totalMin, totalMax, result.moves.first().totalHp)
                Text(
                    "${formatPercent(totalMin)} – ${formatPercent(totalMax)}  ·  $totalMinDamage – $totalMaxDamage 点生命值",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    when {
                        totalMin >= 100.0 -> "合计必倒：每招都取最低乱数也打得倒"
                        totalMax < 100.0 -> "合计打不倒：按满血算最多剩 ${formatPercent(100.0 - totalMax)}"
                        else -> "合计看乱数：最高可倒，最低打不倒"
                    },
                    fontWeight = FontWeight.Bold,
                    color = if (totalMax >= 100.0) Color(0xFFC8641B) else Color(0xFF2E7D63),
                )
            }
        }
        if (result.moves.isEmpty()) Text("没有可计算的招式，请重新选择。", color = Color(0xFFB26A00))
        if (stateHints.isNotEmpty()) {
            HorizontalDivider()
            Text("状态加成（已计入）", fontWeight = FontWeight.Bold, color = Color(0xFF2F6B5E))
            stateHints.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
        if (extraNotes.isNotEmpty()) {
            HorizontalDivider()
            Text("未生效的加成", fontWeight = FontWeight.Bold, color = Color(0xFFB26A00))
            extraNotes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
        if (result.warnings.isNotEmpty()) {
            HorizontalDivider()
            Text("计算提示", fontWeight = FontWeight.Bold, color = Color(0xFFB26A00))
            result.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }
        if (detail != null) {
            HorizontalDivider()
            CalculationDetailPanel(detail)
        }
    }
}

/** 本次计算实际代入的数值，默认折叠；宝可梦相关的列一次，招式逐条列出。 */
private data class CalculationDetail(
    val attackerAbility: String,
    val attackerItem: String,
    val defenderAbility: String,
    val defenderItem: String,
    val defenderHpValue: Int?,
    val defenderHpPoints: Int,
    val moves: List<CalculationMoveDetail>,
)

/** 某一招单独吃到的攻防两项：不同招式可能落在攻击/特攻、防御/特防上，所以要分招记录。 */
private data class CalculationMoveDetail(
    val name: String,
    val type: String,
    val category: String,
    val power: Int?,
    val stab: Boolean,
    val attackerStatLabel: String,
    val attackerStatValue: Int?,
    val attackerPoints: Int,
    val attackerNature: Double,
    val attackerStage: Int?,
    val defenderStatLabel: String,
    val defenderStatValue: Int?,
    val defenderPoints: Int,
    val defenderNature: Double,
    val defenderStage: Int?,
)

@Composable
private fun CalculationDetailPanel(detail: CalculationDetail) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(
        onClick = { expanded = !expanded },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 2.dp),
    ) {
        Text(
            if (expanded) "本次计算用到的数值 ▴" else "本次计算用到的数值 ▾",
            style = MaterialTheme.typography.labelLarge,
            color = Color(0xFF2F6B5E),
        )
    }
    if (!expanded) return

    fun natureText(value: Double): String = when {
        kotlin.math.abs(value - 1.1) < 0.001 -> "×1.1"
        kotlin.math.abs(value - 0.9) < 0.001 -> "×0.9"
        else -> "×1.0"
    }

    // 宝可梦相关的数值每招共用，先列一次。
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CalcDetailColumn(
            "攻击方",
            listOf(
                "特性" to detail.attackerAbility.ifBlank { "无" },
                "持有物" to detail.attackerItem.ifBlank { "无" },
            ),
            Modifier.weight(1f),
        )
        CalcDetailColumn(
            "防守方",
            listOf(
                "HP 实数值" to (detail.defenderHpValue?.toString() ?: "—"),
                "HP 点数" to detail.defenderHpPoints.toString(),
                "特性" to detail.defenderAbility.ifBlank { "无" },
                "持有物" to detail.defenderItem.ifBlank { "无" },
            ),
            Modifier.weight(1f),
        )
    }

    if (detail.moves.size > 1) {
        Text(
            "以下逐招列出各自代入的攻防项",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF8A9099),
        )
    }
    detail.moves.forEachIndexed { index, move ->
        if (index > 0) Spacer(Modifier.height(6.dp))
        Text(
            buildString {
                append(move.name).append(" · ").append(move.type.ifBlank { "—" })
                if (move.category.isNotBlank()) {
                    append(" · ").append(if (move.category == "Special") "特殊" else "物理")
                }
                append(" · 威力 ").append(move.power ?: "—")
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
        )
        if (move.stab) {
            Text("属性一致 ×1.5", style = MaterialTheme.typography.bodySmall, color = Color(0xFF2F6B5E))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CalcDetailColumn(
                "攻击方",
                buildList {
                    add("${move.attackerStatLabel} 实数值" to (move.attackerStatValue?.toString() ?: "—"))
                    add("${move.attackerStatLabel} 点数" to move.attackerPoints.toString())
                    add("${move.attackerStatLabel} 性格" to natureText(move.attackerNature))
                    move.attackerStage?.let { add("能力等级" to if (it >= 0) "+$it" else "$it") }
                },
                Modifier.weight(1f),
            )
            CalcDetailColumn(
                "防守方",
                buildList {
                    add("${move.defenderStatLabel} 实数值" to (move.defenderStatValue?.toString() ?: "—"))
                    add("${move.defenderStatLabel} 点数" to move.defenderPoints.toString())
                    add("${move.defenderStatLabel} 性格" to natureText(move.defenderNature))
                    move.defenderStage?.let { add("能力等级" to if (it >= 0) "+$it" else "$it") }
                },
                Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CalcDetailColumn(title: String, lines: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF5F6F8))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = Color(0xFF8A9099))
        lines.forEach { (label, value) -> DetailLine(label, value) }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color(0xFF5A616A), modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** 多招是每招各跑一次引擎，这里把各次的结果按招式顺序接到一个结果里，交给结果卡统一展示。 */
private fun mergeResults(parts: List<CalculationUiResult>): CalculationUiResult {
    val first = parts.first()
    return first.copy(
        moves = parts.flatMap { it.moves },
        warnings = parts.flatMap { it.warnings }.distinct(),
    )
}

private fun parseCalculation(raw: String): CalculationUiResult {
    val envelope = JSONObject(raw)
    if (!envelope.optBoolean("ok")) {
        val error = envelope.optJSONObject("error")
        throw IllegalArgumentException(localizeEngineError(error?.optString("message")))
    }
    val result = envelope.getJSONObject("result")
    val moveResults = result.getJSONArray("moveResults")
    val warnings = result.getJSONArray("warnings")
    return CalculationUiResult(
        direction = result.getString("calculationDirection"),
        attacker = result.getJSONObject("attackerSummary").getString("speciesName"),
        defender = result.getJSONObject("defenderIdentity").getJSONObject("species")
            .optString("displayName", "未知目标"),
        moves = (0 until moveResults.length()).map { index ->
            val move = moveResults.getJSONObject(index)
            val range = move.getJSONObject("selectedProfileRange")
            val assumptions = move.getJSONArray("assumptions")
            MoveResultUi(
                name = move.getString("moveName"),
                minPercent = range.getDouble("minPercent"),
                maxPercent = range.getDouble("maxPercent"),
                minDamage = range.getInt("minDamage"),
                maxDamage = range.getInt("maxDamage"),
                koText = localizeKoText(move.getJSONObject("koSummary").optString("text", "")),
                koChance = move.getJSONObject("koSummary").optDouble("chance", 0.0),
                koHits = move.getJSONObject("koSummary").optInt("hits", 0),
                assumptions = (0 until assumptions.length())
                    .map(assumptions::getString)
                    .map(::localizeAssumption),
            )
        },
        warnings = (0 until warnings.length()).map { index ->
            val warning = warnings.getJSONObject(index)
            localizeWarning(warning.getString("code"), warning.getString("message"))
        }.distinct(),
    )
}

@Composable
private fun OtherConditionsField(
    modifier: Modifier = Modifier,
    summary: String,
    battleType: String,
    gravity: Boolean,
    onGravity: (Boolean) -> Unit,
    wonderRoom: Boolean,
    onWonderRoom: (Boolean) -> Unit,
    magicRoom: Boolean,
    onMagicRoom: (Boolean) -> Unit,
    ownTailwind: Boolean,
    onOwnTailwind: (Boolean) -> Unit,
    ownPowerTrick: Boolean,
    onOwnPowerTrick: (Boolean) -> Unit,
    charged: Boolean = false,
    onCharged: (Boolean) -> Unit = {},
    opponentTailwind: Boolean,
    onOpponentTailwind: (Boolean) -> Unit,
    opponentPowerTrick: Boolean,
    onOpponentPowerTrick: (Boolean) -> Unit,
    helpingHand: Boolean,
    onHelpingHand: (Boolean) -> Unit,
    friendGuard: Boolean,
    onFriendGuard: (Boolean) -> Unit,
    battery: Boolean,
    onBattery: (Boolean) -> Unit,
    powerSpot: Boolean,
    onPowerSpot: (Boolean) -> Unit,
    steelySpirit: Boolean,
    onSteelySpirit: (Boolean) -> Unit,
    flowerGift: Boolean,
    onFlowerGift: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("其他", style = MaterialTheme.typography.labelMedium)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    summary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("▾")
            }
        }
    }
    if (expanded) {
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text("其他场地状态") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("全局", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9AA0A6))
                    CheckRow("重力", gravity, onGravity)
                    CheckRow("奇妙空间（防御↔特防）", wonderRoom, onWonderRoom)
                    CheckRow("魔法空间（道具失效）", magicRoom, onMagicRoom)
                    Text(
                        "我方",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF9AA0A6),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    CheckRow("顺风（速度×2）", ownTailwind, onOwnTailwind)
                    CheckRow("力量戏法（攻击↔防御）", ownPowerTrick, onOwnPowerTrick)
                    CheckRow("充电 / 电力转换（电系招式 ×2）", charged, onCharged)
                    Text(
                        "对方",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF9AA0A6),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    CheckRow("顺风（速度×2）", opponentTailwind, onOpponentTailwind)
                    CheckRow("力量戏法（攻击↔防御）", opponentPowerTrick, onOpponentPowerTrick)
                    if (battleType == "DOUBLE") {
                        Text(
                            "双打",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF9AA0A6),
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        CheckRow("我方帮助（×1.5）", helpingHand, onHelpingHand)
                        CheckRow("对方友情防守（×0.75）", friendGuard, onFriendGuard)
                        CheckRow("我方队友电池（特殊招 ×1.3）", battery, onBattery)
                        CheckRow("我方队友能量点（×1.3）", powerSpot, onPowerSpot)
                        CheckRow("我方队友钢之意志（钢系 ×1.5）", steelySpirit, onSteelySpirit)
                        CheckRow("我方队友花之礼（晴天 ×1.5）", flowerGift, onFlowerGift)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text("完成") } },
        )
    }
}

@Composable
private fun CompactPicker(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    modifier: Modifier = Modifier,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(selectedLabel, modifier = Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                Text("▾")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            onSelect(value)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> SimplePicker(
    label: String,
    options: List<T>,
    selected: T,
    display: (T) -> String = { it.toString() },
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    display(selected),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("▼", style = MaterialTheme.typography.bodySmall)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(display(option)) },
                        onClick = {
                            onSelect(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, Modifier.weight(1f))
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun StatusCard(message: String, ready: Boolean) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (ready) Color(0xFFDCF2EC) else Color(0xFFFFF1D9),
        ),
    ) {
        Text(message, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
}

@Composable
private fun SettingsScreen(@Suppress("UNUSED_PARAMETER") runtime: DamageEngineRuntime) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置与诊断", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        SectionCard("更新") {
            Text("更新功能暂未接入，此页先留空。", color = Color(0xFF6B6B6B))
        }
    }
}


@Composable
private fun PlaceholderScreen(title: String, message: String) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(message)
    }
}

/** 延迟生效的伤害招（本回合不结算），不设为默认选中招式（已归一化 id）。 */
private val DELAYED_DAMAGE_MOVES = setOf("futuresight", "doomdesire")

private fun weatherLabel(value: String) = when (value) {
    "NONE" -> "无天气"
    "Sun" -> "晴天"
    "Rain" -> "雨天"
    "Sand" -> "沙暴"
    "Snow" -> "下雪"
    else -> value
}

private fun terrainLabel(value: String) = when (value) {
    "NONE" -> "无场地"
    "Electric" -> "电气场地"
    "Grassy" -> "青草场地"
    "Psychic" -> "精神场地"
    "Misty" -> "薄雾场地"
    else -> value
}

private fun formatPercent(value: Double): String = "%.1f%%".format(value)

private fun localizeKoText(text: String): String {
    if (text == "No direct damage.") return "无直接伤害"
    return text
        .replace(Regex("guaranteed OHKO", RegexOption.IGNORE_CASE), "必定一击击倒")
        .replace(Regex("possible OHKO", RegexOption.IGNORE_CASE), "可能一击击倒")
        .replace(Regex("(\\d+(?:\\.\\d+)?)% chance to OHKO", RegexOption.IGNORE_CASE), "$1% 概率一击击倒")
        .replace(Regex("guaranteed (\\d+)HKO", RegexOption.IGNORE_CASE), "必定 $1 次击倒")
        .replace(Regex("possible (\\d+)HKO", RegexOption.IGNORE_CASE), "可能 $1 次击倒")
        // 防守方场上有钉子时，引擎会在尾巴里带上踩钉说明，这里换成中文。
        .replace(Regex("\\s*after Stealth Rock and (\\d+) layers? of Spikes", RegexOption.IGNORE_CASE), "（已计入隐形岩与 $1 层撒菱）")
        .replace(Regex("\\s*after Stealth Rock and (\\d+) layer of Spikes", RegexOption.IGNORE_CASE), "（已计入隐形岩与 1 层撒菱）")
        .replace(Regex("\\s*after Stealth Rock", RegexOption.IGNORE_CASE), "（已计入隐形岩）")
        .replace(Regex("\\s*after (\\d+) layers? of Spikes", RegexOption.IGNORE_CASE), "（已计入 $1 层撒菱）")
        .replace(Regex("\\s*after 1 layer of Spikes", RegexOption.IGNORE_CASE), "（已计入 1 层撒菱）")
        .trim()
}

private fun localizeAssumption(text: String): String = text
    .replace("Defender profile:", "防守配置：")
    .replace("Attacker profile:", "攻击配置：")
    .replace("Defender ability is unspecified.", "防守方特性未指定。")
    .replace("Defender item is unspecified.", "防守方道具未指定。")
    .replace("Defender Stat Points use calculator defaults.", "防守方能力加点使用计算器默认值。")

private fun localizeEngineError(message: String?): String {
    val raw = message.orEmpty()
    return when {
        raw.isBlank() -> "计算失败，请检查双方配置和招式。"
        raw.contains("damage[damage.length - 1] === 0") -> "该招式对目标无直接伤害。"
        raw.contains("Unknown species", ignoreCase = true) -> "找不到所选宝可梦或形态，请重新选择。"
        raw.contains("Unknown move", ignoreCase = true) -> "找不到所选招式，请重新选择。"
        raw.any { it.code > 127 } -> raw
        else -> "计算失败，请检查双方配置和招式。"
    }
}

private fun localizeWarning(code: String, message: String): String = when (code) {
    "ACTUAL_STATS_APPROXIMATED" -> "已使用输入的实际能力值进行本次计算。"
    "LEGAL_MOVE_POOL_MISSING" -> "缺少对方合法招式池。"
    "NO_OPPONENT_MOVE_SELECTED" -> "请选择一个对方招式。"
    "ILLEGAL_OPPONENT_MOVE" -> "所选招式不在当前对方合法招式池中。"
    "MOVE_NOT_FOUND" -> "找不到所选招式，请重新选择。"
    "SPECIES_NOT_FOUND" -> "找不到所选宝可梦或形态，请重新选择。"
    "NO_ATTACKER_MOVES" -> "攻击方还没有可用于计算的招式。"
    "NO_ATTACKER_PROFILE", "NO_SELECTED_ATTACKER_PROFILE" -> "没有可用的攻击方配置假设。"
    "NO_DEFENDER_PROFILES", "NO_SELECTED_PROFILE" -> "没有可用的防守方配置假设。"
    "CUSTOM_FLAGS_NOT_APPLIED" -> "部分自定义高级条件暂未应用。"
    "EMPTY_ENVELOPE" -> "没有勾选用于范围计算的配置，已改用全部配置。"
    "MOVE_REDIRECTED_BY_ACTIVE_ABILITY" -> "招式被场上的避雷针或引水改换了目标，因此当前目标不受伤害。"
    "MOVE_BLOCKED_BY_ACTIVE_ABILITY" -> "招式被场上的特性阻止，因此没有直接伤害。"
    "ABILITIES_SUPPRESSED_BY_NEUTRALIZING_GAS" -> "场上化学变化气体正在压制未受保护的特性。"
    "WEATHER_SUPPRESSED_BY_ACTIVE_ABILITY" -> "天气效果被场上的无关天气或气闸压制。"
    else -> message
}

private fun parseTierCalculation(raw: String): TierCalculationUiResult {
    val envelope = JSONObject(raw)
    if (!envelope.optBoolean("ok")) {
        throw IllegalArgumentException(
            localizeEngineError(envelope.optJSONObject("error")?.optString("message")),
        )
    }
    val result = envelope.getJSONObject("result")
    val moveResults = result.getJSONArray("moveResults")
    val warnings = result.getJSONArray("warnings")
    val attacker = result.getJSONObject("attackerSummary").optString("speciesName", "我方")
    val defender = result.getJSONObject("defenderIdentity").getJSONObject("species")
        .optString("displayName", "对手")
    val moves = (0 until moveResults.length()).map { index ->
        val move = moveResults.getJSONObject(index)
        val isSpecial = move.optString("moveCategory") == "Special"
        val thirdId = damageTierProfileId(move.optString("moveId"), move.optString("moveCategory"))
        val rangesJson = move.optJSONArray("profileRanges")
        val ranges = if (rangesJson == null) emptyMap() else (0 until rangesJson.length())
            .mapNotNull { i -> rangesJson.optJSONObject(i) }
            .associateBy { it.optString("defenderProfileId") }
        TierMoveResultUi(
            name = move.optString("moveName", "招式"),
            category = if (isSpecial) "特殊" else if (move.optString("moveCategory") == "Physical") "物理" else "变化",
            tiers = listOf(TIER_PROFILE_HP2, TIER_PROFILE_HP32, thirdId).map { id ->
                val range = ranges[id]?.optJSONObject("damageRange")
                TierRangeUi(
                    minPercent = range?.optDouble("minPercent", 0.0) ?: 0.0,
                    maxPercent = range?.optDouble("maxPercent", 0.0) ?: 0.0,
                    minDamage = range?.optInt("minDamage", 0) ?: 0,
                    maxDamage = range?.optInt("maxDamage", 0) ?: 0,
                )
            },
        )
    }
    return TierCalculationUiResult(
        attacker = attacker,
        defender = defender,
        moves = moves,
        warnings = (0 until warnings.length()).map { index ->
            val warning = warnings.getJSONObject(index)
            localizeWarning(warning.getString("code"), warning.getString("message"))
        }.distinct(),
    )
}

@Composable
private fun TierCalculationCard(result: TierCalculationUiResult) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFFFF)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("三档伤害估算", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "${result.attacker} → ${result.defender}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            result.moves.forEach { move ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(move.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text(move.category, style = MaterialTheme.typography.labelSmall)
                }
                if (move.category == "变化") {
                    Text("变化招式无直接伤害", style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val labels = listOf("① HP+2", "② HP+32", "③ 32点+性格")
                        move.tiers.forEachIndexed { index, tier ->
                            Column(
                                Modifier
                                    .weight(1f)
                                    .background(Color(0xFFF1F2F6), RoundedCornerShape(8.dp))
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(labels[index], style = MaterialTheme.typography.labelSmall)
                                Text(
                                    if (tier.maxPercent <= 0.0) "—" else
                                        "${formatPercent(tier.minPercent)}–${formatPercent(tier.maxPercent)}",
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    if (tier.maxDamage <= 0) "" else "${tier.minDamage}–${tier.maxDamage} 伤害",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            if (result.warnings.isNotEmpty()) {
                HorizontalDivider()
                result.warnings.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

