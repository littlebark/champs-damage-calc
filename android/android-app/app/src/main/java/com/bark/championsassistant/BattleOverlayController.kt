package com.bark.championsassistant

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal fun applyOpponentPresetSelection(
    state: BattleCalculationState,
    preset: OpponentPreset,
): BattleCalculationState {
    val selectedMoveId = if (state.direction == "OPPONENT_TO_OWN" && preset.moves.isNotEmpty()) {
        (preset.moves.firstOrNull { (it.basePower ?: 0) > 0 } ?: preset.moves.first()).entity.showdownId
    } else {
        state.selectedMoveId
    }
    val manualOverrides = state.opponentManualOverrides.toMutableMap().apply { remove(state.opponentSlot) }
    return state.withOpponentPreset(preset.profileId).copy(
        selectedMoveId = selectedMoveId,
        opponentManualOverrides = manualOverrides,
    )
}

internal fun isBattlePanelCalculationOnlyChange(before: BattleSession, after: BattleSession): Boolean =
    before.copy(calculation = before.calculation.copy(
        selectedMoveId = after.calculation.selectedMoveId,
        weather = after.calculation.weather,
        terrain = after.calculation.terrain,
    )) == after

internal val BATTLE_WEATHER_VALUES = listOf("NONE", "Sun", "Rain", "Sand", "Snow")
internal val BATTLE_TERRAIN_VALUES = listOf("NONE", "Electric", "Grassy", "Psychic", "Misty")

internal class BattleOverlayController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val safeArea: OverlaySafeAreaProvider,
    private val runtime: DamageEngineRuntime,
    private val sessionRepository: BattleSessionRepository,
    private val presetRepository: OpponentPresetRepository,
    private val publish: (String) -> Unit,
    private val onOverlayVisible: (Boolean) -> Unit,
    private val shouldAutoOpenDirectHud: () -> Boolean,
    private val onRecognizeOwnTeam: () -> Unit,
    /** 重新抓一帧、重新识别双方并按当前画面算伤害（每回合都能重算）。 */
    private val onRecalculateFromScreen: () -> Unit = {},
) {
    private data class PanelCalculationBinding(
        val ownTeam: SavedTeam,
        val preset: OpponentPreset,
        val legalMoves: List<MoveValue>,
        val valueView: TextView,
        val detailsView: TextView,
    )

    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var panelView: View? = null
    private var conditionsView: View? = null
    private var opponentEditorView: View? = null
    private var speciesSearchView: View? = null
    private var speedLineView: View? = null
    private var calculationGeneration = 0
    private var directCalculationGeneration = 0
    private var battleContextCache: BattleContext? = null
    private var panelSession: BattleSession? = null
    private var panelCalculationBinding: PanelCalculationBinding? = null
    private var ownTeamRecognitionHudState = OwnTeamRecognitionHudState()
    private val panelDamageCache = object : LinkedHashMap<String, OverlayResult>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OverlayResult>?): Boolean = size > 24
    }
    private val directDamageCache = object : LinkedHashMap<String, List<String>>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > 12
    }
    /** 坚盾剑怪补算（对方是盾/剑时另一种姿态的同一批招式），按请求 key 缓存。 */
    private val directAlternateCache = object : LinkedHashMap<String, List<String>>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > 12
    }
    private var moveSortMode = MoveSortMode.PINYIN
    private var speedEditorSide = SpeedSide.OWN
    private var speedEditorSlot = 0
    private val panelNavigation = BattlePanelNavigation()
    private val panelWindowState = OverlayWindowState()
    private val conditionsWindowState = OverlayWindowState()
    private val opponentEditorWindowState = OverlayWindowState()
    private val searchWindowState = OverlayWindowState()
    private val speedLineWindowState = OverlayWindowState()
    private val battlePanelPositionState = OverlayWindowState()
    private val directOverlay by lazy {
        BattleDirectOverlayUi(
            context = context,
            windowManager = windowManager,
            safeArea = safeArea,
            onSelectSlot = ::selectDirectHudSlot,
            onReplaceSlot = ::replaceDirectHudSlot,
            onApplyChange = ::applyDirectHudChange,
            onCycleMode = ::cycleDirectHudMode,
            onToggleBattleType = ::toggleDirectHudBattleType,
            onRecognizeOwnTeam = ::recognizeOwnTeamFromDirectHud,
            onOpenStatusSection = ::showDirectHudSection,
            onSelectAssumption = ::selectDirectHudPreset,
            onOpenDetails = ::showPanel,
        )
    }

    val hasSession: Boolean get() = battleContextCache != null ||
        runCatching { sessionRepository.loadSession() != null }.getOrDefault(false)

    fun onTeamRecognitionStarted() {
        panelNavigation.resetForTeamRecognition()
        directCalculationGeneration++
        battleContextCache = null
        panelDamageCache.clear()
        directDamageCache.clear()
        directAlternateCache.clear()
        directOverlay.dismiss()
    }

    fun resetForAssistantLaunch() {
        onTeamRecognitionStarted()
        sessionRepository.clearTransientBattleState()
    }

    fun onOwnTeamRecognitionStarted() {
        directCalculationGeneration++
        battleContextCache = null
        panelDamageCache.clear()
        directDamageCache.clear()
        directAlternateCache.clear()
        directOverlay.dismiss()
    }

    fun updateOwnTeamRecognitionState(state: OwnTeamRecognitionHudState) {
        ownTeamRecognitionHudState = state
        directOverlay.updateOwnTeamRecognitionState(state)
    }

    /**
     * 把对战中“当前状态”页读到的能力值写回本局选中的那只宝可梦。
     * 以最近一次记录为准，直接落到已保存队伍里，之后的对局也会复用。
     */
    fun recordOwnStats(actualStats: StatFields, statPoints: StatFields, speciesHint: EntityValue? = null) {
        val directContext = loadDirectHudContext() ?: return
        val currentSlot = directContext.session.calculation.ownSlot
        val roster = directContext.ownTeam.pokemon
        // 单只状态页只有六项数值和加点，先确定「这是哪只」：
        // 1) 屏幕上读到的名字（左侧列表里血量上限与详情 HP 一致的那张卡）优先；
        // 2) 屏幕没读到时，用六项数值反推物种兜底；
        // 3) 「我的宝可梦」里已有这只 → 覆盖旧数据；没有 → 新增一只，列表持续变长。
        val namedSpecies = speciesHint ?: inferSpeciesFromStats(actualStats, statPoints)
        val namedSlot = namedSpecies?.let { hint ->
            roster.indexOfFirst { sameSpecies(it.species, hint) }
                .takeIf { it >= 0 }
        }
        val matchedSlot = namedSlot ?: matchRecordedStatsSlot(roster, actualStats, statPoints, currentSlot)
        if (namedSpecies == null && matchedSlot == null) {
            publish("数值和我的宝可梦里每一只都对不上，无法确定这是哪只宝可梦；请确认停在“状态”页后重试")
            hideDirectHud()
            return
        }
        val existing = matchedSlot?.let { roster.getOrNull(it) }
        val species = (existing?.species ?: namedSpecies)?.let(presetRepository::localizeSpecies) ?: run {
            publish("识别不到这只宝可梦的名字，请重试")
            hideDirectHud()
            return
        }
        // 勾了「我方超级进化」时，读到的是超级形态的数值：新建记录直接落到 Mega 形态，基础形态不再被覆盖。
        val megaRecord = if (existing == null && directContext.session.calculation.ownMega) {
            presetRepository.pickMegaForm(species, directContext.session.calculation.ownMegaFormId)
                ?.let(presetRepository::localizeSpecies)
        } else {
            null
        }
        val recordSpecies = megaRecord ?: species
        val updated = (existing?.copy(actualStats = actualStats, statPoints = statPoints)
            ?: defaultConfigFor(recordSpecies).copy(actualStats = actualStats, statPoints = statPoints))
            .let { config ->
                // 从状态页读到了性别就写进记录，斗争心这类按性别判定的特性要用。
                if (config.gender == null && species.gender != null) {
                    config.copy(gender = species.gender)
                } else {
                    config
                }
            }
        runCatching {
            val team = TeamRepository.upsertMyPokemon(context, listOf(updated))
            val slot = team.pokemon.indexOfFirst {
                sameSpecies(it.species, recordSpecies)
            }.coerceAtLeast(0)
            val session = directContext.session.copy(
                selectedOwnTeamId = TeamRepository.MY_POKEMON_TEAM_ID,
                calculation = directContext.session.calculation.copy(ownSlot = slot),
            )
            sessionRepository.save(session)
        }
            .onSuccess {
                battleContextCache = null
                directCalculationGeneration++
                panelDamageCache.clear()
                directDamageCache.clear()
                directAlternateCache.clear()
                val isNew = existing == null
                publish(
                    "已记录 ${recordSpecies.displayName} 的能力值" +
                        if (isNew) "（新增到我的宝可梦）" else "（覆盖旧数据）",
                )
                // 识别能力只是补数据，不重新弹伤害框：收掉旧的伤害红框，别让上一回合的数字继续挂着。
                hideDirectHud()
            }
            .onFailure { error ->
                Log.e("BattleOverlay", "Could not record own stats", error)
                publish("记录能力值失败，请重试")
                hideDirectHud()
            }
    }

    /** 只有物种、还没有任何配置时的空白记录：不编造招式/特性/道具，等「识别当前」或「计算伤害」再补。 */
    private fun defaultConfigFor(species: EntityValue): PokemonConfig {
        val zero = StatFields(hp = "0", atk = "0", def = "0", spa = "0", spd = "0", spe = "0")
        return PokemonConfig(
            species = species,
            gender = species.gender,
            level = 50,
            actualStats = presetRepository.statsFor(species, zero, null),
            statPoints = zero,
            ability = null,
            item = null,
            moves = emptyList(),
        )
    }

    /** “能力”子页识别：只补招式、特性、持有物，不编造数值（数值等「状态」页识别）。 */
    fun recordOwnLoadout(loadout: LoadoutRecord) {
        val directContext = loadDirectHudContext() ?: return
        val roster = directContext.ownTeam.pokemon
        val slot = directContext.session.calculation.ownSlot.coerceIn(0, (roster.size - 1).coerceAtLeast(0))
        val base = roster.getOrNull(slot) ?: run {
            publish("先在我的宝可梦里记录这只宝可梦，再识别它的配招")
            hideDirectHud()
            return
        }
        if (loadout.moves.isEmpty() && loadout.ability == null && loadout.item == null) {
            publish("这一页没有读到招式、特性或持有物")
            hideDirectHud()
            return
        }
        val readGender = loadout.species?.gender ?: base.gender ?: base.species.gender
        val updated = base.copy(
            moves = loadout.moves.ifEmpty { base.moves.map { it.entity } }
                .take(4)
                .map { entity -> base.moves.firstOrNull { it.entity.showdownId == entity.showdownId } ?: MoveValue(entity = entity) },
            ability = loadout.ability ?: base.ability,
            item = loadout.item ?: base.item,
            // 能力页读到 ♂/♀ 就补上性别，斗争心这类按性别判定的特性要用；物种本身不变。
            gender = readGender,
            species = if (readGender == null) base.species else base.species.copy(gender = readGender),
        )
        runCatching { TeamRepository.upsertMyPokemon(context, listOf(updated)) }
            .onSuccess {
                battleContextCache = null
                directCalculationGeneration++
                panelDamageCache.clear()
                directDamageCache.clear()
                directAlternateCache.clear()
                publish("已记录 ${base.species.displayName} 的配招：${updated.moves.joinToString("／") { it.entity.displayName }}")
                hideDirectHud()
            }
            .onFailure { error ->
                Log.e("BattleOverlay", "Could not record loadout", error)
                publish("记录配招失败，请重试")
                hideDirectHud()
            }
    }

    /** 六项数值 + 加点反推物种：HP 没有性格修正，先按种族 HP 卡死，再用其余五项落在 0.9/1.0/1.1 区间校验。 */
    private fun inferSpeciesFromStats(actualStats: StatFields, statPoints: StatFields): EntityValue? {
        val hp = actualStats.hp.toIntOrNull() ?: return null
        val hpPoints = statPoints.hp.toIntOrNull() ?: 0
        val baseHp = hp - hpPoints - 75
        val otherKeys = listOf("atk", "def", "spa", "spd", "spe")
        val candidates = presetRepository.speciesCatalog.filter { species ->
            val base = presetRepository.formFor(species)?.baseStats ?: return@filter false
            val baseHpValue = base.hp.toIntOrNull() ?: return@filter false
            val hpOk = if (baseHpValue == 1) hp == 1 else baseHpValue == baseHp
            hpOk && otherKeys.all { key ->
                val displayed = actualStats.asMap()[key]?.toIntOrNull() ?: return@all true
                val baseValue = base.asMap()[key]?.toIntOrNull() ?: return@all true
                val points = statPoints.asMap()[key]?.toIntOrNull() ?: 0
                val neutral = baseValue + points + 20
                displayed in (neutral * 9 / 10)..(neutral * 11 / 10) + 1
            }
        }
        return candidates.singleOrNull()
    }

    /** 按「种族 HP 完全一致 + 其余五项落在性格修正允许区间」把单只状态页对回队伍里的某一槽，失败返回 null。 */
    private fun matchRecordedStatsSlot(
        pokemon: List<PokemonConfig>,
        actualStats: StatFields,
        statPoints: StatFields,
        preferredSlot: Int,
    ): Int? {
        val hp = actualStats.hp.toIntOrNull() ?: return null
        val hpPoints = statPoints.hp.toIntOrNull() ?: 0
        val baseHp = hp - hpPoints - 75
        val otherKeys = listOf("atk", "def", "spa", "spd", "spe")
        val candidates = pokemon.indices.filter { index ->
            val base = presetRepository.formFor(pokemon[index].species)?.baseStats ?: return@filter false
            val baseHpValue = base.hp.toIntOrNull() ?: return@filter false
            if (baseHpValue == 1) hp == 1 else baseHpValue == baseHp
        }
        if (candidates.isEmpty()) return null
        fun otherStatsMatch(index: Int): Boolean {
            val base = presetRepository.formFor(pokemon[index].species)?.baseStats ?: return false
            return otherKeys.all { key ->
                val displayed = actualStats.asMap()[key]?.toIntOrNull() ?: return@all true
                val baseValue = base.asMap()[key]?.toIntOrNull() ?: return@all true
                val points = statPoints.asMap()[key]?.toIntOrNull() ?: 0
                val neutral = baseValue + points + 20
                displayed in (neutral * 9 / 10)..(neutral * 11 / 10) + 1
            }
        }
        val strong = candidates.filter(::otherStatsMatch)
        return when {
            strong.isEmpty() -> null
            strong.size == 1 -> strong.first()
            preferredSlot in strong -> preferredSlot
            else -> strong.first()
        }
    }

    fun showPanel() {
        directCalculationGeneration++
        directOverlay.dismiss()
        panelNavigation.openDetails()
        val cached = battleContextCache
        val loaded = cached?.session ?: runCatching { sessionRepository.loadSession() }.getOrElse {
            Log.e("BattleOverlay", "Could not load battle session", it)
            publish("无法读取当前对局，请重新核对双方阵容")
            return
        } ?: run {
            publish("还没有对局数据，先在选招页点「计算伤害」")
            return
        }
        val teams = cached?.teams ?: runCatching { TeamRepository.load(context) }.getOrElse {
            Log.e("BattleOverlay", "Could not load own teams", it)
            publish("无法读取我的队伍，请返回 App 后重试")
            return
        }.filter { it.pokemon.size == 6 && it.damageReady }
        if (teams.isEmpty()) {
            discardStaleSession()
            return
        }
        val localized = loaded.copy(
            opponentTeam = loaded.opponentTeam.map(presetRepository::localizeSpecies),
            calculation = loaded.calculation.copy(
                ownFormOverrides = loaded.calculation.ownFormOverrides.mapValues { (_, form) ->
                    presetRepository.localizeSpecies(form)
                },
                opponentFormOverrides = loaded.calculation.opponentFormOverrides.mapValues { (_, form) ->
                    presetRepository.localizeSpecies(form)
                },
            ),
        )
        val team = teams.firstOrNull { it.id == localized.selectedOwnTeamId } ?: run {
            discardStaleSession()
            return
        }
        val session = ensureValidState(
            localized,
            team,
        )
        battleContextCache = BattleContext(session, teams, team)
        if (session != loaded) saveSession(session)
        renderPanel(session, teams)
    }

    private data class BattleContext(
        val session: BattleSession,
        val teams: List<SavedTeam>,
        val ownTeam: SavedTeam,
    )

    fun showDirectHud() {
        showDirectHud(loadDirectHudContext() ?: return)
    }

    private fun showDirectHud(directContext: BattleContext) {
        battleContextCache = directContext
        val session = directContext.session
        val ownTeam = directContext.ownTeam
        val state = session.calculation
        val directState = state.directHud
        val ownDisplaySlots = if (state.battleType == "DOUBLE") {
            directState.ownSlots
        } else {
            prioritizeBattleDirectHudSlot(directState.ownSlots, state.ownSlot, ownTeam.pokemon.size)
        }
        val opponentDisplaySlots = if (state.battleType == "DOUBLE") {
            directState.opponentSlots
        } else {
            prioritizeBattleDirectHudSlot(directState.opponentSlots, state.opponentSlot, session.opponentTeam.size)
        }
        val effectiveOwnTeam = ownTeam.pokemon.mapIndexed { slot, pokemon ->
            presetRepository.effectiveOwnPokemon(pokemon, state.ownFormOverrides[slot])
        }
        val effectiveOpponentTeam = session.opponentTeam.mapIndexed { slot, pokemon ->
            state.opponentFormOverrides[slot] ?: pokemon
        }
        val ownNames = effectiveOwnTeam.map { it.species.displayName }
        val opponentNames = effectiveOpponentTeam.map(EntityValue::displayName)
        val ownChangeOptions = effectiveOwnTeam.mapIndexedNotNull { slot, pokemon ->
            battleDirectHudFormChangeOptions(
                forms = presetRepository.formsFor(pokemon.species).map(SpeciesFormOption::species),
                currentShowdownId = pokemon.species.showdownId,
            ).takeIf { it.isNotEmpty() }?.let { slot to it }
        }.toMap()
        val opponentChangeOptions = effectiveOpponentTeam.mapIndexedNotNull { slot, pokemon ->
            battleDirectHudFormChangeOptions(
                forms = presetRepository.formsFor(pokemon).map(SpeciesFormOption::species),
                currentShowdownId = pokemon.showdownId,
            ).takeIf { it.isNotEmpty() }?.let { slot to it }
        }.toMap()
        val typeMatchups = effectiveOpponentTeam.map { effectiveSpecies ->
            BattleTypeMatchup(
                speciesName = effectiveSpecies.displayName,
                groups = presetRepository.typeMatchupsFor(effectiveSpecies),
            )
        }
        val selectedOpponent = effectiveOpponentTeam[state.opponentSlot]
        val assumptionProfiles = presetRepository.profilesFor(selectedOpponent)
        val selectedAssumption = assumptionProfiles.firstOrNull { it.profileId == state.opponentPresetId() }
            ?: assumptionProfiles.first()
        val model = BattleDirectHudModel(
            battleType = state.battleType,
            ownTeamNames = ownNames,
            opponentTeamNames = opponentNames,
            ownSlots = ownDisplaySlots,
            opponentSlots = opponentDisplaySlots,
            selectedOwnSlot = state.ownSlot,
            selectedOpponentSlot = state.opponentSlot,
            speedActions = directHudSpeedActions(session, ownTeam),
            speedTableValues = directHudSpeedValues(state, effectiveOwnTeam, effectiveOpponentTeam),
            trickRoom = state.speedLine.trickRoom,
            statusText = directHudStatusText(state),
            assumptionOptions = assumptionProfiles.map {
                BattleDirectHudPresetOption(it.profileId, profileLabel(it))
            },
            selectedAssumptionId = selectedAssumption.profileId,
            mode = directState.mode,
            ownTeamRecognition = ownTeamRecognitionHudState,
            typeMatchups = typeMatchups,
            ownChangeOptions = ownChangeOptions,
            opponentChangeOptions = opponentChangeOptions,
            // 伤害框上方的标题框：这一算到底是「谁 对 谁」，Mega/形态已按实际套用后的名字显示。
            matchTitle = run {
                val ownName = ownNames.getOrNull(state.ownSlot).orEmpty()
                val opponentName = opponentNames.getOrNull(state.opponentSlot).orEmpty()
                if (ownName.isBlank() || opponentName.isBlank()) "" else "$ownName 对 $opponentName"
            },
        )
        directOverlay.show(model)
        onOverlayVisible(true)
        if (directState.mode == BattleDirectHudMode.CALCULATION) scheduleDirectDamage(session, ownTeam)
    }

    /** 收起红框 HUD，回到只有悬浮球的状态。 */
    fun hideDirectHud() {
        directOverlay.dismiss()
        onOverlayVisible(false)
    }

    /** 悬浮十字键上方两枚 Mega 开关的文案与状态（形态不再占 chip，由头像识别决定）。 */
    data class MegaChipState(
        val ownLabel: String = "我方MEGA",
        val ownOn: Boolean = false,
        val ownAvailable: Boolean = true,
        val opponentLabel: String = "对方MEGA",
        val opponentOn: Boolean = false,
        val opponentAvailable: Boolean = true,
    )

    fun megaChips(): MegaChipState {
        val pendingSuffix = pendingOpponentMegaSuffix()
        val directContext = battleContextCache ?: runCatching { sessionRepository.loadSession() }.getOrNull()
            ?.let { session ->
                val teams = runCatching { TeamRepository.load(context) }.getOrDefault(emptyList())
                val team = teams.firstOrNull { it.id == session.selectedOwnTeamId }
                if (team == null) null else BattleContext(session, teams, team)
            } ?: return MegaChipState(
            ownLabel = "我方MEGA",
            ownOn = false,
            ownAvailable = true,
            opponentLabel = opponentChipLabel(pendingSuffix),
            opponentOn = pendingSuffix != null,
            opponentAvailable = true,
        )
        val state = directContext.session.calculation
        val ownBase = ownBaseSpecies(directContext, state)
        return MegaChipState(
            // 点了只记状态：chip 高亮完全跟随 pending，算完即灭，不再或上会话里的历史状态。
            ownLabel = if (pendingOwnMega()) ownChipLabel(ownBase, state) else "我方MEGA",
            ownOn = pendingOwnMega(),
            // 我方也不再置灰：换人后没重新识别时这里只是旧物种，灰掉会误伤玩家。
            // 真点了而当前这只没有 Mega，计算伤害时会静默按不 mega 算。
            ownAvailable = true,
            // 对手永远可点：可能已经换人、也可能我们看错了，不能因为当前这只没有 Mega 就锁死。
            opponentLabel = if (state.opponentMega) {
                opponentChipLabel(state.opponentMegaSuffix ?: megaSuffix(state.opponentFormOverrides[state.opponentSlot]))
            } else {
                opponentChipLabel(pendingSuffix)
            },
            opponentOn = state.opponentMega || pendingSuffix != null,
            opponentAvailable = true,
        )
    }

    /** 还没进对局时玩家先选的「对方用哪类 Mega」，存在偏好里等计算伤害时消费。 */
    fun pendingOpponentMegaSuffix(): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OPPONENT_MEGA_SUFFIX, null)

    private fun storePendingOpponentMegaSuffix(suffix: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .apply {
                if (suffix == null) remove(KEY_OPPONENT_MEGA_SUFFIX) else putString(KEY_OPPONENT_MEGA_SUFFIX, suffix)
            }
            .apply()
    }

    private fun opponentChipLabel(suffix: String?): String = when (suffix) {
        null, "" -> "对方MEGA"
        else -> "对方M-" + suffix.uppercase()
    }

    private fun ownChipLabel(base: EntityValue?, state: BattleCalculationState): String {
        if (!state.ownMega || base == null) return "我方MEGA"
        val item = ownPokemonItem(state)
        val picked = presetRepository.pickMegaFormForOwn(base, item)
        return "我方M${megaSuffix(picked)}"
    }

    /** 我方这只当前记录的持有物，用来判断该变 X 还是 Y。 */
    private fun ownPokemonItem(state: BattleCalculationState): EntityValue? {
        val directContext = battleContextCache ?: return null
        return directContext.ownTeam.pokemon.getOrNull(state.ownSlot)?.item
    }

    private fun chipLabel(prefix: String, on: Boolean, species: EntityValue?, formId: String?): String {
        if (!on) return "${prefix}MEGA"
        val options = species?.let(presetRepository::megaFormsFor).orEmpty()
        val picked = options.firstOrNull { it.showdownId == formId } ?: options.firstOrNull()
        val suffix = megaSuffix(picked)
        return "${prefix}M$suffix"
    }

    /** "Charizard-Mega-X" → "X"；"Meowstic-F-Mega" → "雌"；普通 Mega 没有后缀。 */
    private fun megaSuffix(mega: EntityValue?): String {
        val id = mega?.showdownId.orEmpty()
        return when {
            id.endsWith("-Mega-X", ignoreCase = true) -> "X"
            id.endsWith("-Mega-Y", ignoreCase = true) -> "Y"
            id.endsWith("-Mega-Z", ignoreCase = true) -> "Z"
            id.contains("-F-Mega", ignoreCase = true) -> "雌"
            id.contains("-M-Mega", ignoreCase = true) -> "雄"
            else -> ""
        }
    }

    private fun ownBaseSpecies(directContext: BattleContext, state: BattleCalculationState): EntityValue? {
        val override = state.ownFormOverrides[state.ownSlot]
        val base = directContext.ownTeam.pokemon.getOrNull(state.ownSlot)?.species
        if (override == null) return base
        // 覆盖已经是 Mega 形态时，回到家族里的非 Mega 那只，方便继续切下一个形态或关掉。
        return if (presetRepository.megaFormsFor(base ?: override).any {
                it.showdownId == override.showdownId
            }
        ) {
            base
        } else {
            override
        }
    }

    private fun opponentBaseSpecies(session: BattleSession, state: BattleCalculationState): EntityValue? {
        val override = state.opponentFormOverrides[state.opponentSlot]
        val base = session.opponentTeam.getOrNull(state.opponentSlot)
        if (override == null) return base
        return if (base != null && presetRepository.megaFormsFor(base).any { it.showdownId == override.showdownId }) {
            base
        } else {
            override
        }
    }

    /** 悬浮层最下方两枚「能力等级」开关：我方出招那一项、对方承受那一项，默认都是 0。 */
    data class StageChipState(
        val ownStage: Int = 0,
        val opponentStage: Int = 0,
    )

    fun stageChips(): StageChipState = StageChipState(
        // 和我方 Mega 一样：chip 上只记「这次要按几阶算」，真正的代入在「计算伤害」，
        // 算完就归零，下一回合重新开始，不会再从上一局的文件里捞出个 -2。
        ownStage = pendingStage(own = true),
        opponentStage = pendingStage(own = false),
    )

    private fun pendingStage(own: Boolean): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(if (own) KEY_OWN_STAGE else KEY_OPPONENT_STAGE, 0)

    private fun storePendingStage(own: Boolean, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(if (own) KEY_OWN_STAGE else KEY_OPPONENT_STAGE, value)
            .apply()
    }

    fun adjustOwnStatStage(delta: Int) = adjustStatStage(own = true, delta = delta, absolute = null)

    fun adjustOpponentStatStage(delta: Int) = adjustStatStage(own = false, delta = delta, absolute = null)

    fun setOwnStatStage(value: Int) = adjustStatStage(own = true, delta = 0, absolute = value)

    fun setOpponentStatStage(value: Int) = adjustStatStage(own = false, delta = 0, absolute = value)

    fun clearStatStages() {
        storePendingStage(own = true, 0)
        storePendingStage(own = false, 0)
    }

    /**
     * 能力等级只有一个数字：我方写进攻击+特攻，对手写进防御+特防。
     * 引擎按招式物/特自动各取一项，所以一个 -6~+6 就能覆盖「剑舞」「铁壁」这类强化。
     */
    private fun adjustStatStage(own: Boolean, delta: Int, absolute: Int?) {
        val current = pendingStage(own)
        val next = (absolute ?: (current + delta)).coerceIn(-6, 6)
        if (next == current) return
        storePendingStage(own, next)
    }

    /**
     * 我方 Mega 只有一个开关：和对手那两颗一样只表示「状态」，点了不重算、不报任何物种文案，
     * 真正的套用在「计算伤害」时按那次识别到的我方宝可梦 + 持有物决定（喷火龙 X/Y 靠进化石区分）。
     */
    fun toggleOwnMega() {
        storePendingOwnMega(!pendingOwnMega())
    }

    fun pendingOwnMega(): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_OWN_MEGA, false)

    private fun storePendingOwnMega(value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_OWN_MEGA, value)
            .apply()
    }

    /**
     * 助手每次启动都当作新一轮对局：清掉上一局残留的 chip 状态（我方MEGA / 对方MEGA / 能力等级），
     * 同时把会话里已经套用过的 Mega 标记一并复位，免得一打开 App 就亮着、数字也按旧 Mega 算。
     */
    fun resetPendingBattleIntents() {
        storePendingOwnMega(false)
        storePendingStage(own = true, 0)
        storePendingStage(own = false, 0)
        storePendingOpponentMegaSuffix(null)
        val session = runCatching { sessionRepository.loadSession() }.getOrNull() ?: return
        val state = session.calculation
        if (!state.ownMega && !state.opponentMega) return
        val cleared = state.copy(
            ownMega = false,
            ownMegaFormId = null,
            opponentMega = false,
            opponentMegaFormId = null,
            opponentMegaSuffix = null,
        )
        runCatching { saveSession(session.copy(calculation = cleared)) }
        battleContextCache = null
    }

    /**
     * 对手：玩家只知道「他用了普通 Mega / X / Y / Z」，道具和形态都猜不到。
     * suffix 为 null = 关闭；"" = 普通 Mega；"X"/"Y"/"Z" = 对应形态。
     *
     * 这颗 chip 只是「状态」，点它既不重算也不提示，更不拿会话里那只有可能是上一局的对手去匹配，
     * 因为点 chip 的瞬间屏幕上是哪只宝可梦根本不知道。唯一套用时机是「计算伤害」：
     * 那里用这次识别到的对手去匹配，匹配得上就正常算，匹配不上才提示按哪只算。
     */
    fun setOpponentMegaSuffix(suffix: String?) {
        storePendingOpponentMegaSuffix(suffix)
        // 清掉上一轮已经套用过的形态，避免 chip 一边显示新选、数字还是旧形态算的。
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        if (!state.opponentMega && state.opponentFormOverrides[state.opponentSlot] == null) return
        val cleared = state.copy(
            opponentMega = false,
            opponentMegaFormId = null,
            opponentMegaSuffix = null,
            opponentFormOverrides = state.opponentFormOverrides - state.opponentSlot,
        )
        val changed = directContext.session.copy(calculation = cleared)
        saveSession(changed)
        battleContextCache = directContext.copy(session = changed)
        directDamageCache.clear()
        directAlternateCache.clear()
        directCalculationGeneration++
    }

    /**
     * 对手形态不再单独占 chip：形态由「计算伤害」前的头像识别决定（坚盾剑怪另有双行补算）。
     * 这里只保留 Mega 的意向。formId 为 null 表示回到基础形态。
     */

    /** 当前对手这一只能变成哪些 Mega 形态（空 = 这只不能 Mega）。 */
    fun opponentMegaOptions(): List<EntityValue> {
        val directContext = loadDirectHudContext() ?: return emptyList()
        val state = directContext.session.calculation
        val base = opponentBaseSpecies(directContext.session, state) ?: return emptyList()
        return presetRepository.megaFormsFor(base).map(presetRepository::localizeSpecies)
    }

    /** Mega 菜单文案：普通 Mega / Mega X / Mega Y / Mega Z（性别拆分的写雌/雄）。 */
    fun megaOptionLabel(mega: EntityValue): String = when (val suffix = megaSuffix(mega)) {
        "X", "Y", "Z" -> "Mega $suffix"
        "雌" -> "Mega（雌）"
        "雄" -> "Mega（雄）"
        else -> "普通 Mega"
    }

    /**
     * 这个 Mega 形态对应的 chip 后缀，和 [setOpponentMegaSuffix] 的参数一致。
     * 必须用数据层的后缀定义（普通 Mega = ""，含性别拆分的那两只也是 ""），
     * 否则按「雌/雄」传下去会匹配不到形态。
     */
    fun megaOptionSuffix(mega: EntityValue): String =
        presetRepository.megaFormSuffix(mega.showdownId)

    /**
     * 点 chip 时快速读到对手名牌之后，把会话里的对手换成屏幕上这只。
     * 只更新身份、套用状态一并清掉，不给伤害数字，等玩家按「计算伤害」再算。
     */
    fun updateOpponentIdentity(species: EntityValue) {
        val directContext = loadDirectHudContext() ?: return
        val localized = presetRepository.localizeSpecies(species)
        val session = directContext.session
        val state = session.calculation
        if (session.opponentTeam.isEmpty()) return
        val slot = state.opponentSlot.coerceIn(0, session.opponentTeam.lastIndex)
        val current = session.opponentTeam.getOrNull(slot)
        if (current != null && sameSpecies(current, localized)) return
        val nextTeam = session.opponentTeam.toMutableList().apply { set(slot, localized) }
        // 换了一只，上一只套用的 Mega/形态覆盖必须清掉，否则下次计算会按旧形态算。
        val cleared = state.copy(
            opponentMega = false,
            opponentMegaFormId = null,
            opponentMegaSuffix = null,
            opponentFormOverrides = state.opponentFormOverrides - slot,
        )
        val changed = session.copy(opponentTeam = nextTeam, calculation = cleared)
        saveSession(changed)
        battleContextCache = directContext.copy(session = changed)
        directDamageCache.clear()
        directAlternateCache.clear()
        directCalculationGeneration++
    }

    private fun applyMegaChange(directContext: BattleContext, newState: BattleCalculationState, message: String) {
        val changed = directContext.session.copy(calculation = newState)
        saveSession(changed)
        val updated = directContext.copy(session = changed)
        battleContextCache = updated
        directDamageCache.clear()
        directAlternateCache.clear()
        directCalculationGeneration++
        if (message.isNotBlank()) publish(message)
        if (directOverlay.isVisible) showDirectHud(updated)
    }

    fun revealDirectHud() {
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        var currentContext = directContext
        if (state.directHud.mode == BattleDirectHudMode.HIDDEN) {
            val changed = directContext.session.copy(calculation = state.copy(
                directHud = state.directHud.copy(mode = BattleDirectHudMode.TYPE_MATCHUP),
            ))
            saveSession(changed)
            currentContext = directContext.copy(session = changed)
        }
        showDirectHud(currentContext)
    }

    /**
     * 头像识别结果：识别出来的形态（识别不出就是 null）+ 一行给日志看的分数。
     */
    data class IconRecognition(
        val ownForm: EntityValue?,
        val opponentForm: EntityValue?,
        val log: String,
    )

    private val spriteRecognition by lazy { SpriteRecognition(context) }

    /**
     * 从「计算伤害」页的两块名牌头像里识别形态（Mega / 地区形态 / 异色）。
     * 候选只取当前物种的家族，识别不出或分差不够就返回 null（调用方按基础形态算）。
     */
    fun recognizeIcons(
        ownIcon: Bitmap?,
        opponentIcon: Bitmap?,
        own: EntityValue,
        opponent: EntityValue,
    ): IconRecognition {
        val ownCandidates = presetRepository.formsFor(own).map { it.species.showdownId }
        val opponentCandidates = presetRepository.formsFor(opponent).map { it.species.showdownId }
        val ownMatch = runCatching {
            ownIcon?.let { spriteRecognition.recognize(it, ownCandidates) }
        }.onFailure { Log.e("BattleOverlay", "我方头像形态识别失败", it) }.getOrNull()
        val opponentMatch = runCatching {
            opponentIcon?.let { spriteRecognition.recognize(it, opponentCandidates) }
        }.onFailure { Log.e("BattleOverlay", "对方头像形态识别失败", it) }.getOrNull()
        val ownForm = ownMatch?.takeIf { it.applied }?.let { presetRepository.speciesForShowdownId(it.showdownId) }
        val opponentForm = opponentMatch?.takeIf { it.applied }
            ?.let { presetRepository.speciesForShowdownId(it.showdownId) }
        val log = "头像形态识别 我方[${spriteRecognition.describe(ownMatch)}] " +
            "对方[${spriteRecognition.describe(opponentMatch)}] " +
            "候选数 我方=${ownCandidates.size} 对方=${opponentCandidates.size}"
        return IconRecognition(ownForm, opponentForm, log)
    }

    /**
     * 选招页一键计算：只用画面识别到的我方当前宝可梦、四个招式和对手，直接开 HUD，不需要先确认阵容。
     */
    fun startSnapshotSession(
        ownSpecies: EntityValue,
        moves: List<MoveValue>,
        opponent: EntityValue,
        weather: String = "NONE",
        terrain: String = "NONE",
        recognized: IconRecognition? = null,
    ) {
        val localizedOwn = presetRepository.localizeSpecies(ownSpecies)
        val localizedOpponent = presetRepository.localizeSpecies(opponent)
        // 三颗 chip 都只是「状态」：这里一次性读取，套用到这次识别到的双方身上，读完就清空。
        // 我方 Mega 按记忆里的持有物决定形态（喷火龙吃「喷火龙进化石X」就是 X），没道具才取第一个；
        // 这只没有 Mega 或对不上就静默按不 mega 算，不提示。
        val ownMegaWanted = pendingOwnMega()
        // 图像识别出来的形态只当「默认值」：玩家点了 chip 就以玩家为准（那是本回合要进化、画面还没变的判断）。
        val ownMegaOptions = presetRepository.megaFormsFor(localizedOwn).map(presetRepository::localizeSpecies)
        val ownMegaForm = when {
            ownMegaWanted -> {
                val recordedItem = runCatching { TeamRepository.loadMyPokemon(context) }.getOrNull()
                    ?.pokemon?.firstOrNull { pokemon -> sameSpecies(pokemon.species, localizedOwn) }?.item
                presetRepository.pickMegaFormForOwn(localizedOwn, recordedItem)?.let(presetRepository::localizeSpecies)
            }
            recognized?.ownForm != null ->
                ownMegaOptions.firstOrNull { sameSpecies(it, recognized.ownForm) }
            else -> null
        }
        // 玩家可能先点了「对方MEGA」再点计算：这时只知道类别（普通/X/Y/Z），用后缀去识别到的家族里匹配；
        // 匹配不到（这只没有这类形态）就静默按不 mega 算。
        // 注意：每次点计算都重新开始，不沿用上一回合选的类别——对手可能已经换人，旧选择会套错对象。
        val pendingSuffix = pendingOpponentMegaSuffix()
        val opponentSuffix = pendingSuffix
        val opponentMegaOptions = presetRepository.megaFormsFor(localizedOpponent).map(presetRepository::localizeSpecies)
        val opponentMegaForm = when {
            opponentSuffix != null -> presetRepository.pickMegaFormForSuffix(localizedOpponent, opponentSuffix)
                ?.let(presetRepository::localizeSpecies)
            recognized?.opponentForm != null ->
                opponentMegaOptions.firstOrNull { sameSpecies(it, recognized.opponentForm) }
            else -> null
        }
        if (pendingSuffix != null) storePendingOpponentMegaSuffix(null)
        // 形态不再由 chip 指定：一律按这次头像识别到的形态匹配，识别不到就按基础形态算。
        val switchableForms = presetRepository.switchableFormsFor(localizedOpponent)
        val pickedForm = when {
            recognized?.opponentForm != null -> switchableForms
                .firstOrNull { sameSpecies(it.species, recognized.opponentForm) }
                ?.species
                ?.let(presetRepository::localizeSpecies)
            else -> null
        }
        val ownMegaOn = ownMegaForm != null
        val opponentMegaOn = opponentMegaForm != null
        val containingMoves = moves.take(4).ifEmpty {
            presetRepository.learnableMovesFor(localizedOwn).filter { (it.basePower ?: 0) > 0 }.take(4)
        }
        val roster = runCatching { TeamRepository.loadMyPokemon(context) }.getOrNull()?.pokemon.orEmpty()
        val recorded = roster.firstOrNull { sameSpecies(it.species, localizedOwn) }
        val zero = StatFields(hp = "0", atk = "0", def = "0", spa = "0", spd = "0", spe = "0")
        val config = recorded?.copy(moves = containingMoves) ?: PokemonConfig(
            species = localizedOwn,
            level = 50,
            actualStats = presetRepository.statsFor(localizedOwn, zero, null),
            statPoints = zero,
            ability = null,
            item = null,
            moves = containingMoves,
        )
        val name = "选招页 " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        // 「我的宝可梦」是一个不断增长的列表，按物种 upsert：算一次就补一条，不再每次新建队伍文件。
        val team = runCatching { TeamRepository.upsertMyPokemon(context, listOf(config)) }
            .onFailure { Log.e("BattleOverlay", "Could not upsert my pokemon", it) }
            .getOrNull() ?: run {
            publish("无法建立临时队伍，请重试")
            return
        }
        val slot = team.pokemon.indexOfFirst {
            sameSpecies(it.species, localizedOwn)
        }.coerceAtLeast(0)
        // 能力等级也是玩家的判断（OCR 读不出「几阶」）：chip 上点了什么，就在这一次计算里代入，
        // 代入完立刻归零——下一回合重新开始，不会再从上一局的文件里捞出个 -2 来。
        val pendingOwnStage = pendingStage(own = true)
        val pendingOpponentStage = pendingStage(own = false)
        val session = BattleSession(
            sessionId = "battle-${System.currentTimeMillis()}",
            createdAt = java.time.Instant.now().toString(),
            previewCapturedAt = "",
            selectedOwnTeamId = team.id,
            opponentTeam = listOf(localizedOpponent),
            calculation = BattleCalculationState(
                battleType = "SINGLE",
                spread = false,
                ownSlot = slot,
                // 左上角读到的天气/场地只描述这一回合，每次点「计算伤害」都会重新读一遍画面，
                // 场地结束后再点一次就会自动清掉。
                weather = weather,
                terrain = terrain,
                // Mega 是玩家的判断（名字 Mega 后也不变，OCR 读不出来），所以沿用上一轮 chip 的勾选。
                ownMega = ownMegaOn,
                opponentMega = opponentMegaOn,
                ownMegaFormId = ownMegaForm?.showdownId,
                opponentMegaFormId = opponentMegaForm?.showdownId,
                opponentMegaSuffix = if (opponentMegaForm != null) opponentSuffix else null,
                ownFormOverrides = ownMegaForm?.let { mapOf(slot to it) }.orEmpty(),
                // Mega 与形态互斥：两个 chip 同时勾着时 Mega 优先（Mega 改的是基础物种本身）。
                opponentFormOverrides = when {
                    opponentMegaForm != null -> mapOf(0 to opponentMegaForm)
                    pickedForm != null -> mapOf(0 to pickedForm)
                    else -> emptyMap()
                },
                ownConditions = if (pendingOwnStage != 0) {
                    mapOf(slot to BattlePokemonCondition(
                        // def 也一起代入：扑击按「我方防御」结算，能力等级要落在防御上；
                        // 其余招式只读 atk / spa，多填一个 def 不影响。
                        stages = BattleStatStages(
                            atk = pendingOwnStage,
                            spa = pendingOwnStage,
                            def = pendingOwnStage,
                        ),
                    ))
                } else {
                    emptyMap()
                },
                opponentConditions = if (pendingOpponentStage != 0) {
                    mapOf(0 to BattlePokemonCondition(
                        // atk 也一起代入：欺诈按「对方攻击」结算，其余招式不受影响。
                        stages = BattleStatStages(
                            def = pendingOpponentStage,
                            spd = pendingOpponentStage,
                            atk = pendingOpponentStage,
                        ),
                    ))
                } else {
                    emptyMap()
                },
                // 快照流程就是「按当前画面算伤害」，必须一进来就是计算模式，
                // 否则 HUD 只会摆空红框，数字永远不排下去。
                directHud = BattleDirectHudState(mode = BattleDirectHudMode.CALCULATION),
            ),
        )
        runCatching { sessionRepository.save(session) }.onFailure {
            Log.e("BattleOverlay", "Could not save snapshot session", it)
            publish("无法开始计算，请重试")
            return
        }
        battleContextCache = null
        // 代进去就清空：下一回合 chip 从 0 重新点，不会变成「默认 -2」。
        storePendingStage(own = true, 0)
        storePendingStage(own = false, 0)
        // 我方 Mega 也一样：这一算已经决定要不要 Mega 了，chip 立即归零，下一回合要 Mega 得重新点。
        storePendingOwnMega(false)
        // 伤害缓存保留：相同阵容组合下一回合直接命中。
        // 玩家点过对方 Mega、但这只没有对应形态时，唯一提示一次「实际按谁算」；匹配得上就正常算、不提示。
        if (pendingSuffix != null && opponentMegaForm == null) {
            publish("对手没有 ${opponentChipLabel(pendingSuffix)} 形态，按 ${localizedOpponent.displayName}（不 Mega）计算")
        } else {
            val opponentLabelText = (pickedForm ?: opponentMegaForm)?.displayName ?: localizedOpponent.displayName
            publish("按当前画面计算：${localizedOwn.displayName} 对 $opponentLabelText")
        }
        // 欺诈吃的是对方攻击，对方的加点/性格对局里读不出来：统一按 0 点、中性结算，这里只做一次说明。
        if (containingMoves.any { moveUsesDefenderAttack(it.entity.showdownId) }) {
            publish("欺诈按对方攻击 0 点 / 性格 ×1.0 计算，实际请按对方的加点自行判断")
        }
        showDirectHud()
    }

    /**
     * 攻击方是坚盾剑怪（盾 / Both）时换成剑形态的配置：出招会先切剑再结算。
     * 本来就是剑、或者不是坚盾剑怪时返回 null。
     */
    private fun aegislashAttackConfig(own: PokemonConfig): PokemonConfig? {
        val key = normalizeShowdownId(own.species.showdownId)
        if (key != AEGISLASH_SHIELD_ID && key != "aegislashboth") return null
        val blade = presetRepository.speciesForShowdownId("Aegislash-Blade") ?: return null
        return presetRepository.effectiveOwnPokemon(own, blade)
    }

    /** 防守方是坚盾剑怪时另一种姿态（盾→剑 / 剑→盾）；Both 不参与。 */
    private fun aegislashOtherStance(species: EntityValue): Pair<EntityValue, String>? =
        when (normalizeShowdownId(species.showdownId)) {
            AEGISLASH_SHIELD_ID -> presetRepository.speciesForShowdownId("Aegislash-Blade")?.let { it to "剑" }
            AEGISLASH_BLADE_ID -> presetRepository.speciesForShowdownId("Aegislash-Shield")?.let { it to "盾" }
            else -> null
        }

    /** 对方是坚盾剑怪：按另一种姿态再准备一份同样的请求，用来补算那一行。 */
    private fun prepareAlternateStanceDamage(
        session: BattleSession,
        ownTeam: SavedTeam,
    ): Pair<PreparedDirectDamage, String>? {
        val state = session.calculation
        val current = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val (other, label) = aegislashOtherStance(current) ?: return null
        val altState = state.copy(
            opponentFormOverrides = state.opponentFormOverrides + (state.opponentSlot to other),
            // 坚盾剑怪没有 Mega，保险把对方 Mega 关掉，避免覆盖成别的形态。
            opponentMega = false,
            opponentMegaFormId = null,
        )
        return prepareDirectDamage(session.copy(calculation = altState), ownTeam) to label
    }

    private fun normalizeSpecies(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 同一个物种判等：先比 showdownId；再把 Mega 等形态归到基础物种；最后容忍名字只差一个字
     * （OCR 常把「龟足巨铠」读成「鱼足巨铠」，不能因此多出一只）。
     */
    private fun sameSpecies(a: EntityValue, b: EntityValue): Boolean {
        val keyA = normalizeSpecies(a.showdownId)
        val keyB = normalizeSpecies(b.showdownId)
        if (keyA == keyB) return true
        if (baseSpeciesKey(keyA) == baseSpeciesKey(keyB)) return true
        return namesWithinOneEdit(a.displayName, b.displayName)
    }

    private fun baseSpeciesKey(normalized: String): String =
        normalized.substringBefore("mega").ifBlank { normalized }

    /** 编辑距离 ≤ 1。 */
    private fun namesWithinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 2 || b.length < 2) return false
        val short = if (a.length <= b.length) a else b
        val long = if (a.length <= b.length) b else a
        if (long.length - short.length > 1) return false
        var index = 0
        while (index < short.length && short[index] == long[index]) index++
        return if (short.length == long.length) {
            short.substring(index + 1) == long.substring(index + 1)
        } else {
            short.substring(index) == long.substring(index + 1)
        }
    }

    /**
     * 不识别双方阵容也能开局：用已录入的我方队伍 + 玩家选定的当前对手，直接建立对局并打开 HUD。
     */
    fun startQuickSession(ownTeamId: String?, opponent: EntityValue) {
        val teams = runCatching { TeamRepository.load(context) }.getOrElse {
            publish("无法读取我的队伍，请返回 App 后重试")
            return
        }.filter { it.pokemon.size == 6 }.map { completeTeamDefaults(it) }
        if (teams.isEmpty()) {
            publish("还没有录入我方队伍，请先在对局页录入或手动创建一支 6 只的队伍")
            return
        }
        val team = teams.firstOrNull { it.id == ownTeamId } ?: teams.first()
        val localized = presetRepository.localizeSpecies(opponent)
        val session = BattleSession(
            sessionId = "battle-${System.currentTimeMillis()}",
            createdAt = java.time.Instant.now().toString(),
            previewCapturedAt = "",
            selectedOwnTeamId = team.id,
            opponentTeam = listOf(localized),
            calculation = BattleCalculationState(battleType = "SINGLE", spread = false),
        )
        runCatching { sessionRepository.save(session) }
            .onFailure {
                Log.e("BattleOverlay", "Could not save quick battle session", it)
                publish("无法开始对局，请重试")
                return
            }
        battleContextCache = null
        panelDamageCache.clear()
        directDamageCache.clear()
        directAlternateCache.clear()
        publish("快速对局已开始：我方 ${team.name}，对手 ${localized.displayName}（对方按三档估算）")
        showDirectHud()
    }

    fun showDirectHudEntry(revealHiddenHud: Boolean = true) {
        // 启动助手时不再恢复上一局的会话：对手数据留在磁盘里会误导（还没进对局就显示上一局的宝可梦）。
        // 真正的对局数据只由这一次「计算伤害 / 识别队伍」重新识别生成。
        directCalculationGeneration++
        directOverlay.show(BattleDirectHudModel(
            battleType = "SINGLE",
            ownTeamNames = emptyList(),
            opponentTeamNames = emptyList(),
            ownSlots = emptyList(),
            opponentSlots = emptyList(),
            selectedOwnSlot = 0,
            selectedOpponentSlot = 0,
            speedActions = emptyList(),
            trickRoom = false,
            statusText = "等待双方阵容",
            assumptionOptions = emptyList(),
            selectedAssumptionId = "",
            mode = BattleDirectHudMode.TYPE_MATCHUP,
            sessionReady = false,
            ownTeamRecognition = ownTeamRecognitionHudState,
        ))
        onOverlayVisible(true)
    }

    private fun recognizeOwnTeamFromDirectHud() {
        onRecognizeOwnTeam()
    }

    private fun loadDirectHudContext(): BattleContext? {
        battleContextCache?.let { return it }
        val loaded = runCatching { sessionRepository.loadSession() }.getOrElse {
            Log.e("BattleOverlay", "Could not load direct HUD session", it)
            publish("无法读取当前对局，请重新核对双方阵容")
            return null
        } ?: run {
            publish("请先识别并确认双方阵容")
            return null
        }
        val teams = runCatching { TeamRepository.load(context) }.getOrElse {
            Log.e("BattleOverlay", "Could not load teams for direct HUD", it)
            publish("无法读取我的队伍，请返回 App 后重试")
            return null
        }.filter { it.pokemon.isNotEmpty() }
            .map { team -> completeTeamDefaults(team) }
            .filter { it.damageReady }
        if (teams.isEmpty()) {
            discardStaleSession()
            return null
        }
        val localized = loaded.copy(
            opponentTeam = loaded.opponentTeam.map(presetRepository::localizeSpecies),
            calculation = loaded.calculation.copy(
                ownFormOverrides = loaded.calculation.ownFormOverrides.mapValues { (_, form) ->
                    presetRepository.localizeSpecies(form)
                },
                opponentFormOverrides = loaded.calculation.opponentFormOverrides.mapValues { (_, form) ->
                    presetRepository.localizeSpecies(form)
                },
            ),
        )
        val ownTeam = teams.firstOrNull { it.id == localized.selectedOwnTeamId } ?: run {
            discardStaleSession()
            return null
        }
        val corrected = ensureValidState(localized, ownTeam)
        if (corrected != loaded) sessionRepository.save(corrected)
        return BattleContext(corrected, teams, ownTeam).also { battleContextCache = it }
    }

    private fun discardStaleSession() {
        battleContextCache = null
        runCatching { sessionRepository.clearSession() }
            .onFailure { Log.w("BattleOverlay", "Could not clear stale battle session", it) }
        publish("上一次对局引用的我方队伍已不存在，请重新识别并确认双方阵容")
    }

    private fun saveSession(session: BattleSession) {
        sessionRepository.save(session)
        battleContextCache = battleContextCache?.let { cached ->
            val ownTeam = cached.teams.firstOrNull { it.id == session.selectedOwnTeamId }
                ?: return@let null
            cached.copy(session = session, ownTeam = ownTeam)
        }
    }

    private fun showDirectHudSection(section: BattleDirectHudSection) {
        directCalculationGeneration++
        directOverlay.dismiss()
        val directContext = loadDirectHudContext() ?: return
        val session = directContext.session
        val teams = directContext.teams
        renderPanel(session, teams)
        when (section) {
            BattleDirectHudSection.BATTLEFIELD -> showConditions(session, teams)
            BattleDirectHudSection.SPEED_LINE -> showSpeedLine(session, teams)
            BattleDirectHudSection.OPPONENT_CONFIG -> {
                val state = session.calculation
                val opponent = state.opponentFormOverrides[state.opponentSlot]
                    ?: session.opponentTeam[state.opponentSlot]
                val profiles = presetRepository.profilesFor(opponent)
                val basePreset = selectAvailableOpponentPreset(profiles, state.opponentPresetId())
                showOpponentEditor(session, teams, opponent, basePreset)
            }
        }
    }

    private fun directHudStatusText(state: BattleCalculationState): String {
        val active = buildList {
            when (state.weather.uppercase(Locale.ROOT)) {
                "RAIN" -> add("雨")
                "SUN" -> add("晴")
                "SAND" -> add("沙暴")
                "SNOW" -> add("雪")
            }
            when (state.terrain.uppercase(Locale.ROOT)) {
                "ELECTRIC" -> add("电场")
                "GRASSY" -> add("青草场地")
                "PSYCHIC" -> add("精神场地")
                "MISTY" -> add("薄雾场地")
            }
            if (state.speedLine.ownTailwind) add("我方顺风")
            if (state.speedLine.opponentTailwind) add("对方顺风")
            if (state.speedLine.trickRoom) add("戏法空间")
            if (state.ownReflect || state.ownLightScreen || state.ownAuroraVeil) add("我方墙")
            if (state.opponentReflect || state.opponentLightScreen || state.opponentAuroraVeil) add("对方墙")
        }
        return "状态：${active.ifEmpty { listOf("默认") }.joinToString(" · ")}"
    }

    private fun selectDirectHudSlot(side: SpeedSide, teamSlot: Int) {
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        val changedState = when (side) {
            SpeedSide.OWN -> state.copy(ownSlot = teamSlot, selectedMoveId = null)
            SpeedSide.OPPONENT -> state.withOpponentSlot(teamSlot).copy(
                selectedMoveId = null,
            )
        }
        val changed = ensureValidState(directContext.session.copy(calculation = changedState), directContext.ownTeam)
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    private fun applyDirectHudChange(side: SpeedSide, teamSlot: Int, actionId: String) {
        val targetFormId = battleDirectHudFormShowdownId(actionId) ?: return
        val directContext = loadDirectHudContext() ?: return
        val session = directContext.session
        val state = session.calculation
        val currentSpecies = when (side) {
            SpeedSide.OWN -> directContext.ownTeam.pokemon.getOrNull(teamSlot)?.let { pokemon ->
                presetRepository.effectiveOwnPokemon(pokemon, state.ownFormOverrides[teamSlot]).species
            }
            SpeedSide.OPPONENT -> session.opponentTeam.getOrNull(teamSlot)?.let { pokemon ->
                state.opponentFormOverrides[teamSlot] ?: pokemon
            }
        } ?: return
        val selectedForm = presetRepository.formsFor(currentSpecies)
            .map(SpeciesFormOption::species)
            .firstOrNull { normalize(it.showdownId) == normalize(targetFormId) }
            ?: return
        if (normalize(selectedForm.showdownId) == normalize(currentSpecies.showdownId)) return

        val changedState = pokemonFormChangedState(
            session = session,
            ownTeam = directContext.ownTeam,
            side = side,
            slot = teamSlot,
            selectedForm = selectedForm,
        )
        val changed = ensureValidState(session.copy(calculation = changedState), directContext.ownTeam)
        if (changed == session) return
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    private fun selectDirectHudPreset(profileId: String) {
        val directContext = loadDirectHudContext() ?: return
        val session = directContext.session
        val state = session.calculation
        val opponent = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val selected = presetRepository.profilesFor(opponent).firstOrNull { it.profileId == profileId } ?: return
        val hasManualOverride = state.opponentManualOverrides.containsKey(state.opponentSlot)
        if (selected.profileId == state.selectedPresetId && !hasManualOverride) return
        val changed = session.copy(calculation = applyOpponentPresetSelection(state, selected))
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    private fun replaceDirectHudSlot(side: SpeedSide, displayIndex: Int, teamSlot: Int) {
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        val direct = state.directHud
        val changedState = when (side) {
            SpeedSide.OWN -> state.copy(
                ownSlot = teamSlot,
                selectedMoveId = null,
                directHud = direct.copy(ownSlots = replaceBattleDirectHudSlot(direct.ownSlots, displayIndex, teamSlot)),
            )
            SpeedSide.OPPONENT -> state.withOpponentSlot(teamSlot).copy(
                selectedMoveId = null,
                directHud = direct.copy(opponentSlots = replaceBattleDirectHudSlot(direct.opponentSlots, displayIndex, teamSlot)),
            )
        }
        val changed = ensureValidState(directContext.session.copy(calculation = changedState), directContext.ownTeam)
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    private fun cycleDirectHudMode() {
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        val nextMode = nextBattleDirectHudMode(state.directHud.mode)
        if (nextMode == BattleDirectHudMode.CALCULATION) {
            // 每回合画面都不同（换前场、掉血、招式次数变化），所以点「计算伤害」
            // 必须重新抓帧识别，而不是拿上一回合的 session 直接算。
            onRecalculateFromScreen()
            return
        }
        val changed = directContext.session.copy(calculation = state.copy(
            directHud = state.directHud.copy(mode = nextMode),
        ))
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    private fun toggleDirectHudBattleType() {
        val directContext = loadDirectHudContext() ?: return
        val state = directContext.session.calculation
        val nextBattleType = if (state.battleType == "DOUBLE") "SINGLE" else "DOUBLE"
        var changedState = state.withBattleTypeDefaults(nextBattleType)
        if (nextBattleType == "SINGLE") {
            changedState = changedState.copy(
                directHud = changedState.directHud.copy(
                    ownSlots = prioritizeBattleDirectHudSlot(
                        changedState.directHud.ownSlots,
                        changedState.ownSlot,
                        directContext.ownTeam.pokemon.size,
                    ),
                    opponentSlots = prioritizeBattleDirectHudSlot(
                        changedState.directHud.opponentSlots,
                        changedState.opponentSlot,
                        directContext.session.opponentTeam.size,
                    ),
                ),
            )
        }
        val changed = ensureValidState(
            directContext.session.copy(calculation = changedState),
            directContext.ownTeam,
        )
        saveSession(changed)
        showDirectHud(directContext.copy(session = changed))
    }

    /**
     * HUD 速度行：只给四个数。
     * 1) 我方当前宝可梦实际速度；2) 对方 2 点速度；3) 对方 32 点速度；
     * 4) 对方 32 点速度 + 性格 ×1.1。
     */
    private fun directHudSpeedValues(
        state: BattleCalculationState,
        effectiveOwnTeam: List<PokemonConfig>,
        effectiveOpponentTeam: List<EntityValue>,
    ): List<String> {
        val own = effectiveOwnTeam.getOrNull(state.ownSlot)
        val ownSpeed = own?.actualStats?.spe?.toIntOrNull()?.takeIf { it > 0 }
            ?: own?.let {
                presetRepository.speedStatFor(
                    it.species,
                    it.statPoints.spe.toIntOrNull() ?: 0,
                    natureBoost = false,
                )
            }
        val opponent = effectiveOpponentTeam.getOrNull(state.opponentSlot)
        val opponentSpeeds = if (opponent == null) {
            listOf(null, null, null)
        } else {
            listOf(
                presetRepository.speedStatFor(opponent, 2, natureBoost = false),
                presetRepository.speedStatFor(opponent, 32, natureBoost = false),
                presetRepository.speedStatFor(opponent, 32, natureBoost = true),
            )
        }
        return listOf(ownSpeed?.toString().orEmpty()) + opponentSpeeds.map { it?.toString().orEmpty() }
    }

    private fun directHudSpeedActions(session: BattleSession, ownTeam: SavedTeam): List<SpeedLineAction> {
        val state = session.calculation
        val speed = state.speedLine
        val slotsPerSide = battleDirectHudSlotsPerSide(state.battleType)
        val ownSlots = if (slotsPerSide == 1) {
            prioritizeBattleDirectHudSlot(state.directHud.ownSlots, state.ownSlot, ownTeam.pokemon.size)
        } else {
            state.directHud.ownSlots
        }
        val opponentSlots = if (slotsPerSide == 1) {
            prioritizeBattleDirectHudSlot(state.directHud.opponentSlots, state.opponentSlot, session.opponentTeam.size)
        } else {
            state.directHud.opponentSlots
        }
        val ownInputs = ownSlots.take(slotsPerSide).distinct().mapNotNull { slot ->
            val base = ownTeam.pokemon.getOrNull(slot) ?: return@mapNotNull null
            val pokemon = presetRepository.effectiveOwnPokemon(base, state.ownFormOverrides[slot])
            val knownSpeed = pokemon.actualStats.spe.toIntOrNull()?.takeIf { it > 0 }
            SpeedLinePokemonInput(
                side = SpeedSide.OWN,
                slot = slot,
                name = pokemon.species.displayName,
                baseSpeed = knownSpeed?.let { it..it }
                    ?: presetRepository.possibleSpeedRangeFor(pokemon.species)
                    ?: 1..1,
                modifiers = speed.ownPokemon[slot] ?: SpeedPokemonModifiers(),
                tailwind = speed.ownTailwind,
                knownChoiceScarf = normalize(pokemon.item?.showdownId.orEmpty()) == "choicescarf",
                exactBaseSpeed = knownSpeed != null,
            )
        }
        val opponentInputs = opponentSlots.take(slotsPerSide).distinct().mapNotNull { slot ->
            val base = session.opponentTeam.getOrNull(slot) ?: return@mapNotNull null
            val pokemon = state.opponentFormOverrides[slot] ?: base
            SpeedLinePokemonInput(
                side = SpeedSide.OPPONENT,
                slot = slot,
                name = pokemon.displayName,
                baseSpeed = presetRepository.possibleSpeedRangeFor(pokemon) ?: 1..1,
                modifiers = speed.opponentPokemon[slot] ?: SpeedPokemonModifiers(),
                tailwind = speed.opponentTailwind,
                exactBaseSpeed = false,
            )
        }
        return buildSpeedLineActions(ownInputs + opponentInputs, speed.trickRoom)
    }

    private data class PreparedDirectDamage(
        val request: String,
        val configuredMoves: List<MoveValue>,
        val cacheKey: String,
    )

    private fun prepareDirectDamage(
        session: BattleSession,
        ownTeam: SavedTeam,
        singleMoveId: String? = null,
    ): PreparedDirectDamage {
        val state = session.calculation
        val baseOwn = ownTeam.pokemon[state.ownSlot]
        val own = presetRepository.effectiveOwnPokemon(baseOwn, state.ownFormOverrides[state.ownSlot])
        // 坚盾剑怪：队伍识别 / 单只识别读到的都是「盾」的数值（图鉴与状态页显示的也是盾），
        // 但它出招时会先切剑再结算，所以攻击方一律换成剑形态的数值（照原加点与性格等比换算）。
        val attackOwn = aegislashAttackConfig(own)
        val attackTeam = if (attackOwn != null) {
            ownTeam.copy(pokemon = ownTeam.pokemon.toMutableList().also { it[state.ownSlot] = attackOwn })
        } else {
            ownTeam
        }
        val attackState = if (attackOwn != null) state.copy(ownFormOverrides = state.ownFormOverrides - state.ownSlot) else state
        val configuredMoves = actualConfiguredMoves((attackOwn ?: own).moves)
        val opponent = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val profiles = presetRepository.profilesFor(opponent)
        val basePreset = profiles.firstOrNull { it.profileId == state.selectedPresetId } ?: profiles.first()
        val preset = presetRepository.effectivePreset(
            opponent,
            basePreset,
            state.opponentManualOverrides[state.opponentSlot],
        )
        val directSession = session.copy(calculation = attackState.copy(
            direction = "OWN_TO_OPPONENT",
            selectedMoveId = singleMoveId,
        ))
        val request = buildBattleDamageRequest(
            directSession,
            attackTeam,
            preset,
            emptyList(),
            presetRepository,
            allOwnMoves = singleMoveId == null,
            tierDefenderProfile = true,
        )
        val parsedMoves = if (singleMoveId == null) {
            configuredMoves
        } else {
            val key = singleMoveId.lowercase().replace(Regex("[^a-z0-9]+"), "")
            configuredMoves.filter {
                it.entity.showdownId.lowercase().replace(Regex("[^a-z0-9]+"), "") == key
            }
        }
        return PreparedDirectDamage(
            request,
            parsedMoves,
            battleDamageCacheKey(request) + "|" + (singleMoveId ?: "ALL"),
        )
    }

    private fun scheduleDirectDamage(
        session: BattleSession,
        ownTeam: SavedTeam,
        retry: Int = 0,
        generation: Int = ++directCalculationGeneration,
    ) {
        if (!runtime.isReady) {
            handler.postDelayed({
                if (generation != directCalculationGeneration || !directOverlay.isCalculationShown) return@postDelayed
                directOverlay.updateDamage(List(4) { "" })
                if (retry < 12) scheduleDirectDamage(session, ownTeam, retry + 1, generation)
                else directOverlay.updateDamage(List(4) { "" })
            }, if (retry == 0) 100 else 350)
            return
        }

        val prepared = runCatching { prepareDirectDamage(session, ownTeam) }.getOrElse {
            Log.e("BattleOverlay", "Could not prepare direct HUD damage", it)
            directOverlay.updateDamage(List(4) { "" })
            return
        }
        // 每次重新算都先清掉上一轮的坚盾剑怪补算行，避免换人后还挂着旧姿态的数字。
        if (retry == 0) directOverlay.updateDamageAlternate(emptyList(), "")
        directDamageCache[prepared.cacheKey]?.let { cached ->
            Log.i(
                "BattleOverlay",
                "Direct HUD damage (cache) key=${prepared.cacheKey} moves=${prepared.configuredMoves.map { it.entity.displayName }} values=$cached",
            )
            directOverlay.updateDamage(cached)
            fillAlternateStanceDamage(session, ownTeam, generation)
            return
        }

        handler.postDelayed({
            if (generation != directCalculationGeneration || !directOverlay.isCalculationShown) return@postDelayed
            runtime.calculate(prepared.request) { rawResult ->
                if (generation != directCalculationGeneration || !directOverlay.isCalculationShown) return@calculate
                rawResult.fold(
                    onSuccess = { raw ->
                        runCatching { parseBattleDirectDamageValues(raw, prepared.configuredMoves) }
                            .onSuccess { values ->
                                Log.i(
                                    "BattleOverlay",
                                    "Direct HUD damage key=${prepared.cacheKey} " +
                                        "moves=${prepared.configuredMoves.map { it.entity.displayName }} values=$values",
                                )
                                directOverlay.updateDamage(values)
                                fillAlternateStanceDamage(session, ownTeam, generation)
                                fillMissingDirectDamage(session, ownTeam, prepared, values, generation)
                            }
                            .onFailure {
                                Log.e("BattleOverlay", "Could not parse direct HUD damage", it)
                                directOverlay.updateDamage(List(4) { "" })
                            }
                    },
                    onFailure = {
                        Log.e("BattleOverlay", "Direct HUD damage calculation failed", it)
                        directOverlay.updateDamage(List(4) { "" })
                    },
                )
            }
        }, if (retry == 0) 100 else 0)
    }

    /**
     * 坚盾剑怪作为防守方时，补算另一种姿态的同一批招式，显示在每个伤害框的第二行。
     * 不是坚盾剑怪就直接跳过（不占任何时间）。
     */
    private fun fillAlternateStanceDamage(
        session: BattleSession,
        ownTeam: SavedTeam,
        generation: Int,
    ) {
        if (!runtime.isReady) return
        val alternate = runCatching { prepareAlternateStanceDamage(session, ownTeam) }
            .onFailure { Log.e("BattleOverlay", "Could not prepare alternate stance damage", it) }
            .getOrNull() ?: return
        val (prepared, label) = alternate
        directAlternateCache[prepared.cacheKey]?.let { cached ->
            directOverlay.updateDamageAlternate(cached, label)
            return
        }
        runtime.calculate(prepared.request) { rawResult ->
            if (generation != directCalculationGeneration || !directOverlay.isCalculationShown) return@calculate
            rawResult.onSuccess { raw ->
                runCatching { parseBattleDirectDamageValues(raw, prepared.configuredMoves) }
                    .onSuccess { values ->
                        Log.i(
                            "BattleOverlay",
                            "Alternate stance damage key=${prepared.cacheKey} label=$label values=$values",
                        )
                        directAlternateCache[prepared.cacheKey] = values
                        directOverlay.updateDamageAlternate(values, label)
                    }
                    .onFailure { Log.e("BattleOverlay", "Could not parse alternate stance damage", it) }
            }.onFailure { Log.e("BattleOverlay", "Alternate stance calculation failed", it) }
        }
    }

    /**
     * 一次全招计算里，如果只回来了一部分招式（引擎按招式命中或识别时漏了招式），
     * 这里对缺的那几栏单独补算，保证四个红框都尽量有数；变化招不补算。
     */
    private fun fillMissingDirectDamage(
        session: BattleSession,
        ownTeam: SavedTeam,
        prepared: PreparedDirectDamage,
        initial: List<String>,
        generation: Int,
        merged: MutableList<String> = initial.toMutableList(),
        remaining: MutableList<Int> = (0 until 4).filter { index ->
            val move = prepared.configuredMoves.getOrNull(index)
            (move?.basePower ?: 0) > 0 && initial.getOrNull(index).orEmpty().isBlank()
        }.toMutableList(),
    ) {
        if (remaining.isEmpty()) {
            directDamageCache[prepared.cacheKey] = merged.toList()
            return
        }
        val slot = remaining.removeAt(0)
        val move = prepared.configuredMoves.getOrNull(slot)
        if (move == null) {
            handler.post { fillMissingDirectDamage(session, ownTeam, prepared, initial, generation, merged, remaining) }
            return
        }
        val single = runCatching { prepareDirectDamage(session, ownTeam, move.entity.showdownId) }.getOrNull()
        if (single == null || single.request.isEmpty()) {
            handler.post { fillMissingDirectDamage(session, ownTeam, prepared, initial, generation, merged, remaining) }
            return
        }
        runtime.calculate(single.request) { rawResult ->
            rawResult.onSuccess { raw ->
                runCatching { parseBattleDirectDamageValues(raw, single.configuredMoves).firstOrNull() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { merged[slot] = it }
            }
            handler.post {
                if (generation != directCalculationGeneration || !directOverlay.isCalculationShown) return@post
                directOverlay.updateDamage(merged)
                fillMissingDirectDamage(session, ownTeam, prepared, initial, generation, merged, remaining)
            }
        }
    }

    fun closeAll() {
        directCalculationGeneration++
        directOverlay.dismiss()
        dismissSpeciesSearch(showPrevious = false)
        dismissOpponentEditor(showPanel = false)
        dismissConditions(showPanel = false)
        dismissSpeedLine(showPanel = false)
        dismissPanel(showBubble = false)
        panelNavigation.collapse()
        onOverlayVisible(false)
    }

    fun onSafeAreaChanged() {
        directOverlay.reflow()
        listOf(
            Triple(panelView, panelWindowState, battlePanelPositionState),
            Triple(conditionsView, conditionsWindowState, battlePanelPositionState),
            Triple(opponentEditorView, opponentEditorWindowState, battlePanelPositionState),
            Triple(speciesSearchView, searchWindowState, null),
            Triple(speedLineView, speedLineWindowState, battlePanelPositionState),
        ).forEach { (view, state, sharedPositionState) ->
            view?.let { reflowOverlay(it, state, sharedPositionState) }
        }
    }

    private fun renderPanel(session: BattleSession, teams: List<SavedTeam>) {
        panelNavigation.show(BattlePanelPage.DAMAGE)
        calculationGeneration++
        val rememberedPanelScrollY = panelWindowState.scrollY
        val existingRoot = panelView as? LinearLayout
        val existingParams = existingRoot?.layoutParams as? WindowManager.LayoutParams
        val reuseWindow = existingRoot?.isAttachedToWindow == true && existingParams != null
        dismissOpponentEditor(showPanel = false)
        dismissConditions(showPanel = false)
        dismissSpeedLine(showPanel = false)
        panelWindowState.rememberScroll(rememberedPanelScrollY)
        if (!reuseWindow) onOverlayVisible(true)

        val ownTeam = teams.first { it.id == session.selectedOwnTeamId }
        val state = session.calculation
        val currentOwnBase = ownTeam.pokemon[state.ownSlot]
        val currentOwn = presetRepository.effectiveOwnPokemon(currentOwnBase, state.ownFormOverrides[state.ownSlot])
        val opponent = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val profiles = presetRepository.profilesFor(opponent)
        val basePreset = selectAvailableOpponentPreset(profiles, state.opponentPresetId())
        val manualOverride = state.opponentManualOverrides[state.opponentSlot]
        val preset = presetRepository.effectivePreset(opponent, basePreset, manualOverride)
        val legalMoves = presetRepository.movesFor(opponent, basePreset.moves)
        val ownMoves = actualConfiguredMoves(currentOwn.moves)
        val moveOptions = sortMoves(
            moves = if (state.direction == "OWN_TO_OPPONENT") ownMoves else legalMoves,
            mode = moveSortMode,
            typeOf = presetRepository::moveTypeFor,
        )

        val root = existingRoot?.takeIf { reuseWindow } ?: compactPanelRoot()
        val params = existingParams?.takeIf { reuseWindow } ?: rightRailPanelParams(
            panelWindowState,
            widthDp = 340,
            sharedPositionState = battlePanelPositionState,
        )
        if (reuseWindow) {
            root.removeAllViews()
            root.visibility = View.VISIBLE
        }

        fun titleBar(title: String) = horizontal(spacing = 6).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(vertical(spacing = 0).apply {
                addView(bodyText(title, bold = true).apply { textSize = 16f })
                addView(bodyText(
                    if (state.direction == "OWN_TO_OPPONENT") {
                        "${currentOwn.species.displayName}  →  ${opponent.displayName}"
                    } else {
                        "${opponent.displayName}  →  ${currentOwn.species.displayName}"
                    },
                    color = TEXT_MUTED,
                ).apply { textSize = 11f })
            }, weighted(weight = 1f))
            addView(miniButton("收起", secondary = true) { collapsePanel() })
        }

        fun directionSelector() = horizontal(spacing = 4).apply {
            addView(miniButton("我方输出", selected = state.direction == "OWN_TO_OPPONENT") {
                val current = currentPanelSession(session)
                if (current.calculation.direction != "OWN_TO_OPPONENT") {
                    val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                    updateSession(current.copy(calculation = defaultsForDirection(current, currentTeam, "OWN_TO_OPPONENT")), teams)
                }
            }, weighted(weight = 1f))
            addView(miniButton("我方承伤", selected = state.direction == "OPPONENT_TO_OWN") {
                val current = currentPanelSession(session)
                if (current.calculation.direction != "OPPONENT_TO_OWN") {
                    val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                    updateSession(current.copy(calculation = defaultsForDirection(current, currentTeam, "OPPONENT_TO_OWN")), teams)
                }
            }, weighted(weight = 1f))
        }

        fun teamSelector() = compactLabeledPicker(
            label = "队伍",
            options = teams.map { it.name },
            selected = teams.indexOfFirst { it.id == session.selectedOwnTeamId }.coerceAtLeast(0),
        ) { position ->
            val selected = teams[position]
            val current = currentPanelSession(session)
            if (selected.id != current.selectedOwnTeamId) {
                val changed = switchOwnTeam(current, selected.id)
                updateSession(ensureValidState(changed, selected), teams)
            }
        }

        fun ownSelector() = compactLabeledPicker(
            label = "我方",
            options = ownTeam.pokemon.mapIndexed { slot, pokemon ->
                "${slot + 1}. ${presetRepository.effectiveOwnPokemon(pokemon, state.ownFormOverrides[slot]).species.displayName}"
            },
            selected = state.ownSlot,
        ) { slot ->
            val current = currentPanelSession(session)
            val currentState = current.calculation
            if (slot != currentState.ownSlot) {
                val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                val changed = current.copy(calculation = currentState.copy(ownSlot = slot, selectedMoveId = null))
                updateSession(ensureValidState(changed, currentTeam), teams)
            }
        }

        fun opponentSelector() = compactLabeledPicker(
            label = "对手",
            options = session.opponentTeam.mapIndexed { slot, pokemon ->
                "${slot + 1}. ${(state.opponentFormOverrides[slot] ?: pokemon).displayName}"
            },
            selected = state.opponentSlot,
        ) { slot ->
            val current = currentPanelSession(session)
            val currentState = current.calculation
            if (slot != currentState.opponentSlot) {
                val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                val changed = current.copy(calculation = currentState.withOpponentSlot(slot).copy(
                    selectedMoveId = null,
                ))
                updateSession(ensureValidState(changed, currentTeam), teams)
            }
        }

        fun ownSelectorWithForm() = horizontal(spacing = 3).apply {
            val forms = presetRepository.formsFor(currentOwn.species)
            addView(ownSelector(), weighted(weight = if (forms.size > 1) 0.62f else 1f))
            if (forms.size > 1) {
                val selectedFormIndex = forms.indexOfFirst {
                    normalize(it.species.showdownId) == normalize(currentOwn.species.showdownId)
                }.coerceAtLeast(0)
                val formPicker = spinner(forms.map { "形态：${it.species.displayName}" }, selectedFormIndex)
                formPicker.onItemSelected { position ->
                    val selectedForm = forms[position].species
                    if (normalize(selectedForm.showdownId) != normalize(currentOwn.species.showdownId)) {
                        val current = currentPanelSession(session)
                        val currentState = current.calculation
                        val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                        val changedState = pokemonFormChangedState(
                            session = current,
                            ownTeam = currentTeam,
                            side = SpeedSide.OWN,
                            slot = currentState.ownSlot,
                            selectedForm = selectedForm,
                        )
                        updateSession(current.copy(calculation = changedState), teams)
                    }
                }
                addView(formPicker, weighted(weight = 0.38f))
            }
        }

        fun opponentSelectorWithForm() = horizontal(spacing = 3).apply {
            val forms = presetRepository.formsFor(opponent)
            addView(opponentSelector(), weighted(weight = if (forms.size > 1) 0.62f else 1f))
            if (forms.size > 1) {
                val selectedFormIndex = forms.indexOfFirst {
                    normalize(it.species.showdownId) == normalize(opponent.showdownId)
                }.coerceAtLeast(0)
                val formPicker = spinner(forms.map { "形态：${it.species.displayName}" }, selectedFormIndex)
                formPicker.onItemSelected { position ->
                    val selectedForm = forms[position].species
                    if (normalize(selectedForm.showdownId) != normalize(opponent.showdownId)) {
                        val current = currentPanelSession(session)
                        val currentState = current.calculation
                        val currentTeam = teams.first { it.id == current.selectedOwnTeamId }
                        val changedState = pokemonFormChangedState(
                            session = current,
                            ownTeam = currentTeam,
                            side = SpeedSide.OPPONENT,
                            slot = currentState.opponentSlot,
                            selectedForm = selectedForm,
                        )
                        updateSession(current.copy(calculation = changedState), teams)
                    }
                }
                addView(formPicker, weighted(weight = 0.38f))
            }
        }

        fun moveSelector() = vertical(spacing = 2).apply {
            if (moveOptions.isEmpty()) {
                addView(bodyText("当前没有可用伤害招式", color = ACCENT_AMBER))
            } else {
                val presetMoveIds = basePreset.moves.map { normalize(it.entity.showdownId) }.toSet()
                val labels = moveOptions.map { move ->
                    val typeLabel = presetRepository.moveTypeLabel(move)
                    if (state.direction == "OPPONENT_TO_OWN") {
                        "${if (normalize(move.entity.showdownId) in presetMoveIds) "配置招式" else "可选招式"} · [$typeLabel] ${move.entity.displayName}"
                    } else {
                        "[$typeLabel] ${move.entity.displayName}"
                    }
                }
                val selectedMoveIndex = moveOptions.indexOfFirst {
                    normalize(it.entity.showdownId) == normalize(state.selectedMoveId.orEmpty())
                }.coerceAtLeast(0)
                addView(horizontal(spacing = 4).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(bodyText("招式", color = TEXT_MUTED).apply { textSize = 12f }, weighted(width = dp(34)))
                    val movePicker = spinner(labels, selectedMoveIndex)
                    movePicker.onItemSelected { position ->
                        val id = moveOptions[position].entity.showdownId
                        updatePanelCalculation(teams) { current ->
                            current.copy(calculation = current.calculation.copy(selectedMoveId = id))
                        }
                    }
                    addView(movePicker, weighted(weight = 1f))
                    addView(miniButton(moveSortMode.label, secondary = true) {
                        moveSortMode = MoveSortMode.entries.toList().next(moveSortMode)
                        renderPanel(currentPanelSession(session), teams)
                    })
                })
            }
        }

        fun presetSelector() = compactLabeledPicker(
            label = "配置",
            options = profiles.map(::profileLabel),
            selected = profiles.indexOfFirst { it.profileId == basePreset.profileId }.coerceAtLeast(0),
        ) { position ->
            val selected = profiles[position]
            val current = currentPanelSession(session)
            val currentState = current.calculation
            if (selected.profileId != currentState.selectedPresetId) {
                updateSession(current.copy(calculation = applyOpponentPresetSelection(currentState, selected)), teams)
            }
        }

        fun abilityPreview() = horizontal(spacing = 4).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(bodyText("特性", color = TEXT_MUTED).apply { textSize = 12f }, weighted(width = dp(34)))
            val abilities = presetRepository.abilitiesFor(opponent)
            if (abilities.isEmpty()) {
                addView(bodyText("暂无候选", color = ACCENT_AMBER), weighted(weight = 1f))
            } else {
                val selectedAbility = abilities.indexOfFirst {
                    normalize(it.showdownId) == normalize(preset.ability?.showdownId.orEmpty())
                }.coerceAtLeast(0)
                addView(spinner(abilities.map { "可能：${it.displayName}" }, selectedAbility), weighted(weight = 1f))
            }
        }

        val resultValue = TextView(context).apply {
            text = if (runtime.isReady) "正在计算…" else "正在加载…"
            textSize = 24f
            setTextColor(PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setSingleLine()
        }
        val resultDetails = bodyText("修改选项后自动刷新", color = TEXT_MUTED).apply {
            textSize = 11f
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        fun resultCard(compact: Boolean = false) = vertical(spacing = 2).apply {
            setPadding(dp(9), dp(7), dp(9), dp(7))
            background = roundedBackground(SURFACE, SURFACE_BORDER, 10f)
            addView(bodyText("实时伤害", color = ACCENT_TEAL, bold = true).apply { textSize = 12f })
            addView(resultValue.apply { textSize = if (compact) 21f else 26f })
            addView(resultDetails.apply { maxLines = if (compact) 2 else 3 })
        }

        fun environmentSelectors() = horizontal(spacing = 4).apply {
            addView(compactPicker(
                "天气",
                BATTLE_WEATHER_VALUES.map(::weatherLabel),
                BATTLE_WEATHER_VALUES.indexOf(state.weather),
            ) { position ->
                val selected = BATTLE_WEATHER_VALUES[position]
                updatePanelCalculation(teams) { current ->
                    current.copy(calculation = current.calculation.copy(weather = selected))
                }
            }, weighted(weight = 1f))
            addView(compactPicker(
                "场地",
                BATTLE_TERRAIN_VALUES.map(::terrainLabel),
                BATTLE_TERRAIN_VALUES.indexOf(state.terrain),
            ) { position ->
                val selected = BATTLE_TERRAIN_VALUES[position]
                updatePanelCalculation(teams) { current ->
                    current.copy(calculation = current.calculation.copy(terrain = selected))
                }
            }, weighted(weight = 1f))
        }

        fun quickToolbar() = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(horizontal(spacing = 4).apply {
        addView(miniButton("战场状态", secondary = true) { showConditions(currentPanelSession(session), teams) })
        addView(miniButton(if (manualOverride == null) "对手配置" else "对手配置*", secondary = true) {
                    showOpponentEditor(currentPanelSession(session), teams, opponent, basePreset)
                })
                addView(miniButton("速度线", secondary = true) { showSpeedLine(currentPanelSession(session), teams) })
        addView(miniButton("重新识别", secondary = true) { onRecognizeOwnTeam() })
            })
        }

        val header = titleBar("伤害面板")
        makeDraggable(header.getChildAt(0), root, params, panelWindowState, battlePanelPositionState)
        root.addView(header)
        val content = vertical(spacing = 4).apply {
            addView(directionSelector())
            addView(ownSelectorWithForm())
            addView(opponentSelectorWithForm())
            addView(moveSelector())
            addView(teamSelector())
            addView(presetSelector())
            addView(abilityPreview())
            addView(resultCard(compact = true))
            addView(environmentSelectors())
            addView(quickToolbar())
        }
        // Only the title and resize footer stay fixed. Keeping every control in one
        // scroll surface prevents short remembered windows from clipping selectors
        // behind the result card while leaving the footer available to grow again.
        root.addView(
            scroll(content, panelWindowState),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        root.addView(resizeHandle(root, params, panelWindowState))

        if (!reuseWindow) addOverlay(root, params)
        panelView = root
        panelSession = session
        panelCalculationBinding = PanelCalculationBinding(
            ownTeam = ownTeam,
            preset = preset,
            legalMoves = legalMoves,
            valueView = resultValue,
            detailsView = resultDetails,
        )
        scheduleCalculation(session, ownTeam, preset, legalMoves, resultValue, resultDetails)
    }

    @Suppress("unused")
    private fun renderLegacyPanel(session: BattleSession, teams: List<SavedTeam>) {
        dismissOpponentEditor(showPanel = false)
        dismissConditions(showPanel = false)
        dismissSpeedLine(showPanel = false)
        dismissPanel(showBubble = false)
        onOverlayVisible(true)
        val ownTeam = teams.first { it.id == session.selectedOwnTeamId }
        val state = session.calculation
        val currentOwnBase = ownTeam.pokemon[state.ownSlot]
        val currentOwn = presetRepository.effectiveOwnPokemon(currentOwnBase, state.ownFormOverrides[state.ownSlot])
        val opponent = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val profiles = presetRepository.profilesFor(opponent)
        val basePreset = selectAvailableOpponentPreset(profiles, state.opponentPresetId())
        val manualOverride = state.opponentManualOverrides[state.opponentSlot]
        val preset = presetRepository.effectivePreset(opponent, basePreset, manualOverride)
        val legalMoves = presetRepository.movesFor(opponent, basePreset.moves)

        val root = panelRoot()
        val params = largePanelParams(panelWindowState, defaultWidthDp = 900, defaultHeightDp = 640)
        val header = header("伤害面板", "选择攻防双方与招式，结果会自动更新") {
            dismissPanel()
        }
        makeDraggable(header.getChildAt(0), root, params, panelWindowState, battlePanelPositionState)
        root.addView(header)
        val content = vertical(spacing = 12)

        content.addView(horizontal(spacing = 8).apply {
            addView(toggleButton("我方输出", state.direction == "OWN_TO_OPPONENT") {
                updateSession(session.copy(calculation = defaultsForDirection(session, ownTeam, "OWN_TO_OPPONENT")), teams)
            })
            addView(toggleButton("我方承伤", state.direction == "OPPONENT_TO_OWN") {
                updateSession(session.copy(calculation = defaultsForDirection(session, ownTeam, "OPPONENT_TO_OWN")), teams)
            })
            addView(actionButton("速度线", secondary = true) { showSpeedLine(session, teams) })
            addView(actionButton("重新识别我方", secondary = true) { onRecognizeOwnTeam() })
        })

        val sides = horizontal(spacing = 12)
        val ownColumn = cardColumn().apply {
            addView(label("我方队伍"))
            val teamIndex = teams.indexOfFirst { it.id == session.selectedOwnTeamId }
            val teamPicker = spinner(teams.map { it.name }, teamIndex)
            teamPicker.onItemSelected { position ->
                val selected = teams[position]
                if (selected.id != session.selectedOwnTeamId) {
                    val changed = switchOwnTeam(session, selected.id)
                    updateSession(ensureValidState(changed, selected), teams)
                }
            }
            addView(teamPicker)
            addView(bodyText("选择当前我方宝可梦", color = TEXT_MUTED))
            val ownPicker = spinner(ownTeam.pokemon.mapIndexed { slot, pokemon ->
                "${slot + 1}. ${presetRepository.effectiveOwnPokemon(pokemon, state.ownFormOverrides[slot]).species.displayName}"
            }, state.ownSlot)
            ownPicker.onItemSelected { slot ->
                if (slot != state.ownSlot) {
                    val changed = session.copy(calculation = state.copy(ownSlot = slot, selectedMoveId = null))
                    updateSession(ensureValidState(changed, ownTeam), teams)
                }
            }
            addView(ownPicker)
            val ownForms = presetRepository.formsFor(currentOwn.species)
            if (ownForms.size > 1) {
                addView(bodyText("当前形态", color = TEXT_MUTED))
                val selectedFormIndex = ownForms.indexOfFirst {
                    normalize(it.species.showdownId) == normalize(currentOwn.species.showdownId)
                }.coerceAtLeast(0)
                val formPicker = spinner(ownForms.map { it.species.displayName }, selectedFormIndex)
                formPicker.onItemSelected { position ->
                    val selectedForm = ownForms[position].species
                    if (normalize(selectedForm.showdownId) != normalize(currentOwn.species.showdownId)) {
                        val changedState = pokemonFormChangedState(
                            session = session,
                            ownTeam = ownTeam,
                            side = SpeedSide.OWN,
                            slot = state.ownSlot,
                            selectedForm = selectedForm,
                        )
                        updateSession(session.copy(calculation = changedState), teams)
                    }
                }
                addView(formPicker)
            }
            addView(bodyText(ownPokemonSummary(currentOwn, currentOwnBase), color = TEXT_MUTED))
        }
        val opponentColumn = cardColumn().apply {
            addView(label("本局对手"))
            addView(bodyText("来自已确认的对手阵容", color = TEXT_MUTED))
            addView(bodyText("选择当前对手宝可梦", color = TEXT_MUTED))
            val opponentPicker = spinner(session.opponentTeam.mapIndexed { slot, pokemon ->
                "${slot + 1}. ${(state.opponentFormOverrides[slot] ?: pokemon).displayName}"
            }, state.opponentSlot)
            opponentPicker.onItemSelected { slot ->
                if (slot != state.opponentSlot) {
                    val changed = session.copy(calculation = state.withOpponentSlot(slot).copy(
                        selectedMoveId = null,
                    ))
                    updateSession(ensureValidState(changed, ownTeam), teams)
                }
            }
            addView(opponentPicker)
            val opponentForms = presetRepository.formsFor(opponent)
            if (opponentForms.size > 1) {
                addView(bodyText("当前形态", color = TEXT_MUTED))
                val selectedFormIndex = opponentForms.indexOfFirst {
                    normalize(it.species.showdownId) == normalize(opponent.showdownId)
                }.coerceAtLeast(0)
                val formPicker = spinner(opponentForms.map { it.species.displayName }, selectedFormIndex)
                formPicker.onItemSelected { position ->
                    val selectedForm = opponentForms[position].species
                    if (normalize(selectedForm.showdownId) != normalize(opponent.showdownId)) {
                        val changedState = pokemonFormChangedState(
                            session = session,
                            ownTeam = ownTeam,
                            side = SpeedSide.OPPONENT,
                            slot = state.opponentSlot,
                            selectedForm = selectedForm,
                        )
                        updateSession(session.copy(calculation = changedState), teams)
                    }
                }
                addView(formPicker)
            }
            addView(bodyText("当前选择：${opponent.displayName}\n队伍预览无法显示详细配置，请在下方选择一种可能配置。", color = TEXT_MUTED))
            val abilities = presetRepository.abilitiesFor(opponent)
            if (abilities.isEmpty()) {
                addView(bodyText("可能特性：暂无候选数据", color = ACCENT_AMBER))
            } else {
                addView(bodyText("队伍预览无法确认特性；可在“自定义配置”中选择。", color = TEXT_MUTED))
                val selectedAbility = abilities.indexOfFirst {
                    normalize(it.showdownId) == normalize(preset.ability?.showdownId.orEmpty())
                }.coerceAtLeast(0)
                addView(spinner(abilities.map(EntityValue::displayName), selectedAbility))
            }
        }
        sides.addView(ownColumn, weighted(weight = 1f))
        sides.addView(opponentColumn, weighted(weight = 1f))
        content.addView(sides)

        val selectionCard = cardColumn()
        val moveOptions = sortMoves(
            moves = if (state.direction == "OWN_TO_OPPONENT") currentOwn.moves else legalMoves,
            mode = moveSortMode,
            typeOf = presetRepository::moveTypeFor,
        )
        val selectedMoveIndex = moveOptions.indexOfFirst { normalize(it.entity.showdownId) == normalize(state.selectedMoveId.orEmpty()) }
            .coerceAtLeast(0)
        selectionCard.addView(label(if (state.direction == "OWN_TO_OPPONENT") "我方招式" else "选择对手招式"))
        if (moveOptions.isEmpty()) {
            selectionCard.addView(bodyText("这只对手宝可梦没有可选的伤害招式；请切换宝可梦，或先查看我方输出。", color = ACCENT_AMBER))
        } else {
            selectionCard.addView(horizontal(spacing = 8).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(bodyText("排序方式", color = TEXT_MUTED), weighted(weight = 1f))
                MoveSortMode.entries.forEach { mode ->
                    addView(toggleButton(mode.label, moveSortMode == mode) {
                        if (moveSortMode != mode) {
                            moveSortMode = mode
                            renderPanel(session, teams)
                        }
                    })
                }
            })
            val presetMoveIds = basePreset.moves.map { normalize(it.entity.showdownId) }.toSet()
            val moveLabels = moveOptions.map { move ->
                val typeLabel = presetRepository.moveTypeLabel(move)
                if (state.direction == "OPPONENT_TO_OWN") {
                    "${if (normalize(move.entity.showdownId) in presetMoveIds) "配置招式" else "可选招式"} · [$typeLabel] ${move.entity.displayName}"
                } else "[$typeLabel] ${move.entity.displayName}"
            }
            val movePicker = spinner(moveLabels, selectedMoveIndex)
            movePicker.onItemSelected { position ->
                val id = moveOptions[position].entity.showdownId
                if (normalize(id) != normalize(state.selectedMoveId.orEmpty())) {
                    updateSession(session.copy(calculation = state.copy(selectedMoveId = id)), teams)
                }
            }
            selectionCard.addView(movePicker)
        }
        selectionCard.addView(horizontal(spacing = 8).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label("对手配置"), weighted(weight = 1f))
            addView(actionButton(if (manualOverride == null) "自定义配置" else "修改自定义配置", secondary = true) {
                showOpponentEditor(session, teams, opponent, basePreset)
            })
        })
        val presetIndex = profiles.indexOfFirst { it.profileId == basePreset.profileId }.coerceAtLeast(0)
        val presetPicker = spinner(profiles.map { profileLabel(it) }, presetIndex)
        presetPicker.onItemSelected { position ->
                val selected = profiles[position]
                if (selected.profileId != state.selectedPresetId) {
                updateSession(session.copy(calculation = applyOpponentPresetSelection(state, selected)), teams)
            }
        }
        selectionCard.addView(presetPicker)
        selectionCard.addView(bodyText(presetSummary(preset), color = TEXT_MUTED))
        content.addView(selectionCard)

        val quick = horizontal(spacing = 8)
        quick.addView(compactPicker("天气", BATTLE_WEATHER_VALUES.map(::weatherLabel), BATTLE_WEATHER_VALUES.indexOf(state.weather)) { position ->
            val selected = BATTLE_WEATHER_VALUES[position]
            if (selected != state.weather) updateSession(session.copy(calculation = state.copy(weather = selected)), teams)
        }, weighted(weight = 1f))
        quick.addView(compactPicker("场地", BATTLE_TERRAIN_VALUES.map(::terrainLabel), BATTLE_TERRAIN_VALUES.indexOf(state.terrain)) { position ->
            val selected = BATTLE_TERRAIN_VALUES[position]
            if (selected != state.terrain) updateSession(session.copy(calculation = state.copy(terrain = selected)), teams)
        }, weighted(weight = 1f))
        quick.addView(actionButton("战场状态", secondary = true) { showConditions(session, teams) })
        content.addView(quick)

        val resultCard = cardColumn()
        val resultTitle = label("实时伤害")
        val resultValue = TextView(context).apply {
            text = if (runtime.isReady) "正在计算…" else "正在准备伤害计算…"
            textSize = 28f
            setTextColor(PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val resultDetails = bodyText("修改任一选项后会自动刷新。")
        resultCard.addView(resultTitle)
        resultCard.addView(resultValue)
        resultCard.addView(resultDetails)
        content.addView(resultCard)

        root.addView(scroll(content, panelWindowState), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(resizeHandle(root, params, panelWindowState))
        addOverlay(root, params)
        panelView = root
        scheduleCalculation(session, ownTeam, preset, legalMoves, resultValue, resultDetails)
    }

    private fun showConditions(session: BattleSession, teams: List<SavedTeam>) {
        panelNavigation.show(BattlePanelPage.CONDITIONS)
        dismissConditions(showPanel = false)
        panelView?.visibility = View.INVISIBLE
        val original = session.calculation
        var draft = original
        val root = compactPanelRoot()
        val params = rightRailPanelParams(
            conditionsWindowState,
            widthDp = 360,
            sharedPositionState = battlePanelPositionState,
        )
        val applyAndRecalculate = {
            updateSession(session.copy(calculation = draft), teams)
        }
        val header = header(
            "战场状态与能力变化",
            "保存后立即更新伤害结果",
            applyAndRecalculate = applyAndRecalculate,
            collapse = ::collapsePanel,
        ) {
            dismissConditions()
        }
        makeDraggable(header.getChildAt(0), root, params, conditionsWindowState, battlePanelPositionState)
        root.addView(header)
        val content = vertical(spacing = 10)
        content.addView(label("天气与场地"))
        content.addView(horizontal(spacing = 8).apply {
            addView(compactPicker(
                "天气",
                BATTLE_WEATHER_VALUES.map(::weatherLabel),
                BATTLE_WEATHER_VALUES.indexOf(draft.weather),
            ) { position ->
                draft = draft.copy(weather = BATTLE_WEATHER_VALUES[position])
            }, weighted(weight = 1f))
            addView(compactPicker(
                "场地",
                BATTLE_TERRAIN_VALUES.map(::terrainLabel),
                BATTLE_TERRAIN_VALUES.indexOf(draft.terrain),
            ) { position ->
                draft = draft.copy(terrain = BATTLE_TERRAIN_VALUES[position])
            }, weighted(weight = 1f))
        })
        content.addView(bodyText("选择后点击顶部或底部“应用并重算”。", color = TEXT_MUTED))
        content.addView(label("基础规则"))
        lateinit var helpingHandCheck: CheckBox
        lateinit var spreadCheck: CheckBox
        content.addView(checkRow("双打", draft.battleType == "DOUBLE") {
            draft = draft.withBattleTypeDefaults(if (it) "DOUBLE" else "SINGLE")
            helpingHandCheck.isChecked = draft.helpingHand
            helpingHandCheck.isEnabled = it
            helpingHandCheck.alpha = if (it) 1f else 0.62f
            spreadCheck.isChecked = draft.spread
            spreadCheck.isEnabled = it
            spreadCheck.alpha = if (it) 1f else 0.62f
        })
        helpingHandCheck = checkRow("帮助加成", draft.helpingHand) {
            draft = draft.copy(helpingHand = it && draft.battleType == "DOUBLE")
        }.apply {
            isEnabled = draft.battleType == "DOUBLE"
            alpha = if (isEnabled) 1f else 0.62f
        }
        content.addView(helpingHandCheck)
        content.addView(checkRow("会心", draft.critical) { draft = draft.copy(critical = it) })
        spreadCheck = checkRow("范围招式修正", draft.spread) {
            draft = draft.copy(spread = it && draft.battleType == "DOUBLE")
        }.apply {
            isEnabled = draft.battleType == "DOUBLE"
            alpha = if (isEnabled) 1f else 0.62f
        }
        content.addView(spreadCheck)
        content.addView(label("我方状态"))
        content.addView(checkRow("反射壁", draft.ownReflect) { draft = draft.copy(ownReflect = it) })
        content.addView(checkRow("光墙", draft.ownLightScreen) { draft = draft.copy(ownLightScreen = it) })
        content.addView(checkRow("极光幕", draft.ownAuroraVeil) { draft = draft.copy(ownAuroraVeil = it) })
        content.addView(checkRow("守住", draft.ownProtected) { draft = draft.copy(ownProtected = it) })
        var ownCondition = draft.ownCondition()
        content.addView(checkRow("烧伤", ownCondition.burned) {
            ownCondition = ownCondition.copy(burned = it)
            draft = draft.withOwnCondition(condition = ownCondition)
        })
        val ownStageHolder = arrayOf(ownCondition.stages)
        content.addView(stageEditor("我方当前宝可梦能力等级", ownStageHolder) {
            ownCondition = ownCondition.copy(stages = it)
            draft = draft.withOwnCondition(condition = ownCondition)
        })
        content.addView(label("对手状态"))
        content.addView(checkRow("反射壁", draft.opponentReflect) { draft = draft.copy(opponentReflect = it) })
        content.addView(checkRow("光墙", draft.opponentLightScreen) { draft = draft.copy(opponentLightScreen = it) })
        content.addView(checkRow("极光幕", draft.opponentAuroraVeil) { draft = draft.copy(opponentAuroraVeil = it) })
        content.addView(checkRow("守住", draft.opponentProtected) { draft = draft.copy(opponentProtected = it) })
        var opponentCondition = draft.opponentCondition()
        content.addView(checkRow("烧伤", opponentCondition.burned) {
            opponentCondition = opponentCondition.copy(burned = it)
            draft = draft.withOpponentCondition(condition = opponentCondition)
        })
        val opponentStageHolder = arrayOf(opponentCondition.stages)
        content.addView(stageEditor("对手当前宝可梦能力等级", opponentStageHolder) {
            opponentCondition = opponentCondition.copy(stages = it)
            draft = draft.withOpponentCondition(condition = opponentCondition)
        })
        content.addView(horizontal(spacing = 10).apply {
            gravity = Gravity.END
            addView(actionButton("全部重置", secondary = true) {
                draft = BattleCalculationState(
                    direction = original.direction,
                    ownSlot = original.ownSlot,
                    opponentSlot = original.opponentSlot,
                    selectedPresetId = original.selectedPresetId,
                    opponentPresetIds = original.opponentPresetIds,
                    selectedMoveId = original.selectedMoveId,
                    ownFormOverrides = original.ownFormOverrides,
                    opponentFormOverrides = original.opponentFormOverrides,
                    opponentManualOverrides = original.opponentManualOverrides,
                    speedLine = original.speedLine,
                ).withBattleTypeDefaults(original.battleType)
                updateSession(session.copy(calculation = draft), teams)
            })
            addView(actionButton("应用并重算", action = applyAndRecalculate))
        })
        root.addView(scroll(content), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(resizeHandle(root, params, conditionsWindowState))
        addOverlay(root, params)
        conditionsView = root
    }

    private fun showSpeedLine(session: BattleSession, teams: List<SavedTeam>) {
        panelNavigation.show(BattlePanelPage.SPEED_LINE)
        dismissSpeedLine(showPanel = false)
        panelView?.visibility = View.INVISIBLE
        onOverlayVisible(true)
        val ownTeam = teams.firstOrNull { it.id == session.selectedOwnTeamId } ?: teams.first()
        val speedState = session.calculation.speedLine
        speedEditorSlot = speedEditorSlot.coerceIn(0, 5)
        val root = compactPanelRoot()
        val params = rightRailPanelParams(
            speedLineWindowState,
            widthDp = 400,
            sharedPositionState = battlePanelPositionState,
        )
        val applyAndRecalculate = {
            persistSpeedLine(session, teams, speedState)
        }
        val header = header(
            "双方速度线",
            "修改后自动更新；也可手动应用并重算",
            applyAndRecalculate = applyAndRecalculate,
            collapse = ::collapsePanel,
        ) { dismissSpeedLine() }
        makeDraggable(header.getChildAt(0), root, params, speedLineWindowState, battlePanelPositionState)
        root.addView(header)
        val content = vertical(spacing = 10)

        content.addView(cardColumn().apply {
            addView(label("全局与队伍效果"))
            addView(horizontal(spacing = 12).apply {
                addView(checkRow("我方顺风（速度×2）", speedState.ownTailwind) {
                    persistSpeedLine(session, teams, speedState.copy(ownTailwind = it))
                }, weighted(weight = 1f))
            addView(checkRow("对手顺风（速度×2）", speedState.opponentTailwind) {
                    persistSpeedLine(session, teams, speedState.copy(opponentTailwind = it))
                }, weighted(weight = 1f))
                addView(checkRow("戏法空间", speedState.trickRoom) {
                    persistSpeedLine(session, teams, speedState.copy(trickRoom = it))
                }, weighted(weight = 1f))
            })
            addView(bodyText(
                if (speedState.trickRoom) "戏法空间已开启：只反转同一先制度内的快慢顺序，先制度本身不反转。"
                else "戏法空间未开启：同一先制度内速度更高者先行动。",
                color = TEXT_MUTED,
            ))
        })

        val actions = speedLineActions(session, ownTeam)
        content.addView(cardColumn().apply {
            addView(label("行动条"))
            addView(bodyText(
                "蓝点＝我方实际速度；橙条＝对手速度范围。非守住类先制招式另列行动点。",
                color = TEXT_MUTED,
            ).apply { textSize = 10f })
            val chart = SpeedLineChartView(context, actions, speedState.trickRoom)
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = true
                addView(chart)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        content.addView(cardColumn().apply {
            addView(horizontal(spacing = 8).apply {
                addView(label("逐只调整"), weighted(weight = 1f))
                addView(actionButton("全部重置", secondary = true) {
                    persistSpeedLine(session, teams, SpeedLineState())
                })
            })
            addView(horizontal(spacing = 8).apply {
                addView(toggleButton("我方", speedEditorSide == SpeedSide.OWN) {
                    if (speedEditorSide != SpeedSide.OWN) {
                        speedEditorSide = SpeedSide.OWN
                        showSpeedLine(session, teams)
                    }
                }, weighted(weight = 1f))
            addView(toggleButton("对手", speedEditorSide == SpeedSide.OPPONENT) {
                    if (speedEditorSide != SpeedSide.OPPONENT) {
                        speedEditorSide = SpeedSide.OPPONENT
                        showSpeedLine(session, teams)
                    }
                }, weighted(weight = 1f))
            })
            val pokemonLabels = if (speedEditorSide == SpeedSide.OWN) {
                ownTeam.pokemon.mapIndexed { slot, pokemon ->
                    val current = presetRepository.effectiveOwnPokemon(pokemon, session.calculation.ownFormOverrides[slot])
                    "${slot + 1}. ${current.species.displayName} · 速度 ${current.actualStats.spe.ifBlank { "未知" }}"
                }
            } else {
                session.opponentTeam.mapIndexed { slot, pokemon ->
                    val current = session.calculation.opponentFormOverrides[slot] ?: pokemon
                    val range = presetRepository.possibleSpeedRangeFor(current)
                    "${slot + 1}. ${current.displayName} · ${range?.let { "${it.first}–${it.last}" } ?: "速度未知"}"
                }
            }
            val pokemonPicker = spinner(pokemonLabels, speedEditorSlot)
            pokemonPicker.onItemSelected { slot ->
                if (slot != speedEditorSlot) {
                    speedEditorSlot = slot
                    showSpeedLine(session, teams)
                }
            }
            addView(pokemonPicker)

            val baseForm = if (speedEditorSide == SpeedSide.OWN) {
                ownTeam.pokemon[speedEditorSlot].species
            } else {
                session.opponentTeam[speedEditorSlot]
            }
            val currentForm = if (speedEditorSide == SpeedSide.OWN) {
                session.calculation.ownFormOverrides[speedEditorSlot] ?: baseForm
            } else {
                session.calculation.opponentFormOverrides[speedEditorSlot] ?: baseForm
            }
            val formOptions = presetRepository.formsFor(baseForm)
            if (formOptions.size > 1) {
                addView(bodyText("当前形态（同步到伤害面板）", color = TEXT_MUTED))
                val selectedFormIndex = formOptions.indexOfFirst {
                    normalize(it.species.showdownId) == normalize(currentForm.showdownId)
                }.coerceAtLeast(0)
                val formPicker = spinner(formOptions.map { it.species.displayName }, selectedFormIndex)
                formPicker.onItemSelected { position ->
                    val selectedForm = formOptions[position].species
                    if (normalize(selectedForm.showdownId) != normalize(currentForm.showdownId)) {
                        updateSpeedLineForm(
                            session = session,
                            teams = teams,
                            ownTeam = ownTeam,
                            side = speedEditorSide,
                            slot = speedEditorSlot,
                            selectedForm = selectedForm,
                        )
                    }
                }
                addView(formPicker)
            }

            val modifiers = if (speedEditorSide == SpeedSide.OWN) {
                speedState.ownPokemon[speedEditorSlot] ?: SpeedPokemonModifiers()
            } else {
                speedState.opponentPokemon[speedEditorSlot] ?: SpeedPokemonModifiers()
            }
            val knownScarf = speedEditorSide == SpeedSide.OWN && normalize(
                ownTeam.pokemon[speedEditorSlot].item?.showdownId.orEmpty(),
            ) == "choicescarf"
            fun replaceModifiers(next: SpeedPokemonModifiers?) {
                val own = speedState.ownPokemon.toMutableMap()
                val opponent = speedState.opponentPokemon.toMutableMap()
                val target = if (speedEditorSide == SpeedSide.OWN) own else opponent
                if (next == null) target.remove(speedEditorSlot) else target[speedEditorSlot] = next
                persistSpeedLine(session, teams, speedState.copy(ownPokemon = own, opponentPokemon = opponent))
            }
            addView(horizontal(spacing = 8).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(bodyText("速度能力等级  ${signed(modifiers.stage)}", bold = true), weighted(weight = 1f))
                addView(actionButton("−", secondary = true) {
                    replaceModifiers(modifiers.copy(stage = (modifiers.stage - 1).coerceAtLeast(-6)))
                })
                addView(actionButton("＋", secondary = true) {
                    replaceModifiers(modifiers.copy(stage = (modifiers.stage + 1).coerceAtMost(6)))
                })
                addView(actionButton("重置当前", secondary = true) { replaceModifiers(null) })
            })
            addView(horizontal(spacing = 12).apply {
                addView(checkRow("麻痹（×0.5）", modifiers.paralyzed) {
                    replaceModifiers(modifiers.copy(paralyzed = it))
                }, weighted(weight = 1f))
                addView(checkRow("速度翻倍", modifiers.doubled) {
                    replaceModifiers(modifiers.copy(doubled = it))
                }, weighted(weight = 1f))
                addView(checkRow(
                    if (knownScarf && modifiers.choiceScarf == null) "讲究围巾（队伍已知）" else "讲究围巾（×1.5）",
                    modifiers.choiceScarf ?: knownScarf,
                ) {
                    replaceModifiers(modifiers.copy(choiceScarf = it))
                }, weighted(weight = 1f))
            })
            if (speedEditorSide == SpeedSide.OPPONENT) {
            addView(bodyText("对手速度显示为可能范围，依据当前形态、0～32 速度点和性格计算；只有你手动确认的状态才会作为已知条件。", color = TEXT_MUTED))
            }
        })

        root.addView(scroll(content), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(resizeHandle(root, params, speedLineWindowState))
        addOverlay(root, params)
        speedLineView = root
    }

    private fun opponentFormChangedState(
        state: BattleCalculationState,
        slot: Int,
        currentSpecies: EntityValue,
        targetSpecies: EntityValue,
        formOverrides: Map<Int, EntityValue>,
    ): BattleCalculationState {
        val updated = retainOpponentFormConfiguration(
            state = state,
            slot = slot,
            targetProfiles = presetRepository.profilesFor(targetSpecies),
            sharesConfiguration = presetRepository.sharesOpponentConfigurationAcrossForms(
                currentSpecies,
                targetSpecies,
            ),
        ) { override, targetBaseProfileId ->
            presetRepository.adaptManualOverrideForSharedForm(
                targetSpecies = targetSpecies,
                targetBaseProfileId = targetBaseProfileId,
                override = override,
            )
        }
        return updated.copy(
            opponentFormOverrides = formOverrides,
        )
    }

    private fun pokemonFormChangedState(
        session: BattleSession,
        ownTeam: SavedTeam,
        side: SpeedSide,
        slot: Int,
        selectedForm: EntityValue,
    ): BattleCalculationState {
        val state = session.calculation
        return when (side) {
            SpeedSide.OWN -> {
                val base = ownTeam.pokemon[slot].species
                state.copy(
                    ownFormOverrides = state.ownFormOverrides.toMutableMap().apply {
                        if (normalize(selectedForm.showdownId) == normalize(base.showdownId)) remove(slot)
                        else put(slot, selectedForm)
                    },
                )
            }
            SpeedSide.OPPONENT -> {
                val base = session.opponentTeam[slot]
                val currentSpecies = state.opponentFormOverrides[slot] ?: base
                val overrides = state.opponentFormOverrides.toMutableMap().apply {
                    if (normalize(selectedForm.showdownId) == normalize(base.showdownId)) remove(slot)
                    else put(slot, selectedForm)
                }
                opponentFormChangedState(
                    state = state,
                    slot = slot,
                    currentSpecies = currentSpecies,
                    targetSpecies = selectedForm,
                    formOverrides = overrides,
                )
            }
        }
    }

    private fun updateSpeedLineForm(
        session: BattleSession,
        teams: List<SavedTeam>,
        ownTeam: SavedTeam,
        side: SpeedSide,
        slot: Int,
        selectedForm: EntityValue,
    ) {
        val changedState = pokemonFormChangedState(session, ownTeam, side, slot, selectedForm)
        val changed = ensureValidState(session.copy(calculation = changedState), ownTeam)
        saveSession(changed)
        showSpeedLine(changed, teams)
    }

    private fun persistSpeedLine(session: BattleSession, teams: List<SavedTeam>, speedLine: SpeedLineState) {
        val changed = session.copy(calculation = session.calculation.copy(speedLine = speedLine))
        val ownTeam = teams.firstOrNull { it.id == changed.selectedOwnTeamId } ?: teams.first()
        val corrected = ensureValidState(changed, ownTeam)
        saveSession(corrected)
        showSpeedLine(corrected, teams)
    }

    private fun speedLineActions(session: BattleSession, ownTeam: SavedTeam): List<SpeedLineAction> {
        val state = session.calculation
        val speed = state.speedLine
        val ownInputs = ownTeam.pokemon.mapIndexed { slot, base ->
            val pokemon = presetRepository.effectiveOwnPokemon(base, state.ownFormOverrides[slot])
            val knownSpeed = pokemon.actualStats.spe.toIntOrNull()?.takeIf { it > 0 }
            val fallback = presetRepository.possibleSpeedRangeFor(pokemon.species) ?: 1..1
            val priorityMoves = pokemon.moves.filter(presetRepository::isSpeedLinePriorityMove)
                .map { SpeedLineMove(it.entity.displayName, presetRepository.movePriority(it)) }
            SpeedLinePokemonInput(
                side = SpeedSide.OWN,
                slot = slot,
                name = pokemon.species.displayName,
                baseSpeed = knownSpeed?.let { it..it } ?: fallback,
                modifiers = speed.ownPokemon[slot] ?: SpeedPokemonModifiers(),
                tailwind = speed.ownTailwind,
                knownChoiceScarf = normalize(pokemon.item?.showdownId.orEmpty()) == "choicescarf",
                priorityMoves = priorityMoves,
                exactBaseSpeed = knownSpeed != null,
            )
        }
        val opponentInputs = session.opponentTeam.mapIndexed { slot, base ->
            val pokemon = state.opponentFormOverrides[slot] ?: base
            val range = presetRepository.possibleSpeedRangeFor(pokemon) ?: 1..1
            val priorityMoves = presetRepository.speedLinePriorityMovesFor(pokemon).map {
                SpeedLineMove(it.entity.displayName, presetRepository.movePriority(it))
            }
            SpeedLinePokemonInput(
                side = SpeedSide.OPPONENT,
                slot = slot,
                name = pokemon.displayName,
                baseSpeed = range,
                modifiers = speed.opponentPokemon[slot] ?: SpeedPokemonModifiers(),
                tailwind = speed.opponentTailwind,
                priorityMoves = priorityMoves,
                exactBaseSpeed = false,
            )
        }
        return buildSpeedLineActions(ownInputs + opponentInputs, speed.trickRoom)
    }

    private fun showOpponentEditor(
        session: BattleSession,
        teams: List<SavedTeam>,
        opponent: EntityValue,
        basePreset: OpponentPreset,
    ) {
        panelNavigation.show(BattlePanelPage.OPPONENT_EDITOR)
        dismissOpponentEditor(showPanel = false)
        panelView?.visibility = View.INVISIBLE
        val state = session.calculation
        val existing = state.opponentManualOverrides[state.opponentSlot]
            ?.takeIf { it.baseProfileId == basePreset.profileId }
        val initialPoints = existing?.statPoints ?: basePreset.statPoints
        val initialNature = existing?.statAlignment ?: basePreset.statAlignment
        val initialAbility = if (existing != null) existing.ability else basePreset.ability
        val initialItemOverrideEnabled = existing?.itemOverrideEnabled ?: false
        val initialItem = existing?.item
        val values = initialPoints.asMap().mapValuesTo(linkedMapOf()) { (_, value) ->
            (value.toIntOrNull() ?: 0).coerceIn(0, 32).toString()
        }

        val root = compactPanelRoot()
        val params = rightRailPanelParams(
            opponentEditorWindowState,
            widthDp = 380,
            sharedPositionState = battlePanelPositionState,
        )
        val content = vertical(spacing = 10)
        content.addView(bodyText("当前配置：${profileLabel(basePreset)}", color = TEXT_MUTED))

        content.addView(label("能力点（每项 0–32）"))
        val inputs = linkedMapOf<String, EditText>()
        val statGrid = GridLayout(context).apply { columnCount = 3 }
        STAT_LABELS.forEachIndexed { index, (key, name) ->
            val input = EditText(context).apply {
                setText(values.getValue(key))
                setTextColor(TEXT)
                setHintTextColor(TEXT_MUTED)
                textSize = 16f
                gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
                finishInputOnImeDone()
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = roundedBackground(SURFACE_ALT, SURFACE_BORDER, 8f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                        values[key] = text?.toString().orEmpty()
                    }
                    override fun afterTextChanged(text: Editable?) = Unit
                })
            }
            inputs[key] = input
            statGrid.addView(vertical(spacing = 4).apply {
                addView(bodyText(name, color = TEXT_MUTED).apply { gravity = Gravity.CENTER })
                addView(input)
            }, GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % 3, 1f)
                rowSpec = GridLayout.spec(index / 3)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        content.addView(statGrid)

        fun applyPointTemplate(points: Map<String, Int>) {
            inputs.forEach { (key, input) -> input.setText((points[key] ?: 0).toString()) }
        }
        content.addView(bodyText("快速模板", color = TEXT_MUTED))
        content.addView(vertical(spacing = 6).apply {
            addView(horizontal(spacing = 6).apply {
                addView(actionButton("清零", secondary = true) { applyPointTemplate(emptyMap()) }, weighted(weight = 1f))
                addView(actionButton("物耐", secondary = true) { applyPointTemplate(mapOf("hp" to 32, "def" to 32)) }, weighted(weight = 1f))
                addView(actionButton("特耐", secondary = true) { applyPointTemplate(mapOf("hp" to 32, "spd" to 32)) }, weighted(weight = 1f))
            })
            addView(horizontal(spacing = 6).apply {
                addView(actionButton("物攻", secondary = true) { applyPointTemplate(mapOf("atk" to 32, "spe" to 32)) }, weighted(weight = 1f))
                addView(actionButton("特攻", secondary = true) { applyPointTemplate(mapOf("spa" to 32, "spe" to 32)) }, weighted(weight = 1f))
            })
        })

        content.addView(label("性格数值修正"))
        val statAdjustmentOptions = listOf(
            null to "不调整（中性）",
            "atk" to "攻击",
            "def" to "防御",
            "spa" to "特攻",
            "spd" to "特防",
            "spe" to "速度",
        )
        val initialNatureOption = presetRepository.natures.firstOrNull {
            normalize(it.entity.showdownId) == normalize(initialNature?.showdownId.orEmpty())
        }
        val initialPlus = initialNatureOption?.plus?.takeUnless { it == initialNatureOption.minus }
        val initialMinus = initialNatureOption?.minus?.takeUnless { it == initialNatureOption.plus }
        val plusPicker = spinner(
            statAdjustmentOptions.map { it.second },
            statAdjustmentOptions.indexOfFirst { it.first == initialPlus }.coerceAtLeast(0),
        )
        val minusPicker = spinner(
            statAdjustmentOptions.map { it.second },
            statAdjustmentOptions.indexOfFirst { it.first == initialMinus }.coerceAtLeast(0),
        )
        content.addView(horizontal(spacing = 10).apply {
            addView(vertical(spacing = 4).apply {
                addView(bodyText("↑ 上升属性", color = ACCENT_TEAL, bold = true))
                addView(plusPicker)
            }, weighted(weight = 1f))
            addView(vertical(spacing = 4).apply {
                addView(bodyText("↓ 下降属性", color = ACCENT_AMBER, bold = true))
                addView(minusPicker)
            }, weighted(weight = 1f))
        })
        val natureHint = bodyText("", color = TEXT_MUTED)
        fun selectedNature(): NatureOption? {
            val plus = statAdjustmentOptions[plusPicker.selectedItemPosition].first
            val minus = statAdjustmentOptions[minusPicker.selectedItemPosition].first
            return if (plus == null || minus == null || plus == minus) null else {
                presetRepository.natures.firstOrNull { it.plus == plus && it.minus == minus }
            }
        }
        fun refreshNatureHint() {
            val plus = statAdjustmentOptions[plusPicker.selectedItemPosition].first
            val minus = statAdjustmentOptions[minusPicker.selectedItemPosition].first
            when {
                plus == null && minus == null -> {
                    natureHint.text = "中性：所有属性均不修正。"
                    natureHint.setTextColor(TEXT_MUTED)
                }
                plus == null || minus == null -> {
                    natureHint.text = "请同时选择上升属性和下降属性。"
                    natureHint.setTextColor(ACCENT_AMBER)
                }
                plus == minus -> {
                    natureHint.text = "上升和下降不能是同一属性；如需中性请两边都选“不调整”。"
                    natureHint.setTextColor(ERROR)
                }
                else -> {
                    val nature = selectedNature()
                    natureHint.text = nature?.let { "对应性格：${it.entity.displayName}" } ?: "找不到对应的标准性格。"
                    natureHint.setTextColor(if (nature == null) ERROR else ACCENT_TEAL)
                }
            }
        }
        plusPicker.onItemSelected { refreshNatureHint() }
        minusPicker.onItemSelected { refreshNatureHint() }
        refreshNatureHint()
        content.addView(natureHint)

        content.addView(label("特性"))
        val abilityOptions = (listOf<EntityValue?>(null) + listOfNotNull(initialAbility) +
            presetRepository.abilitiesFor(opponent)).distinctBy { normalize(it?.showdownId.orEmpty()) }
        val abilityIndex = abilityOptions.indexOfFirst {
            normalize(it?.showdownId.orEmpty()) == normalize(initialAbility?.showdownId.orEmpty())
        }.coerceAtLeast(0)
        val abilityPicker = spinner(abilityOptions.map { it?.displayName ?: "未指定" }, abilityIndex)
        content.addView(abilityPicker)

        content.addView(label("道具"))
        val itemOptions = (listOfNotNull(initialItem, basePreset.item) + presetRepository.itemCatalog)
            .distinctBy { normalize(it.showdownId) }
        val itemLabels = buildList {
            add("沿用当前配置：${basePreset.item?.displayName ?: "未指定"}")
            add("无道具")
            addAll(itemOptions.map(EntityValue::displayName))
        }
        val itemIndex = when {
            !initialItemOverrideEnabled -> 0
            initialItem == null -> 1
            else -> itemOptions.indexOfFirst { normalize(it.showdownId) == normalize(initialItem.showdownId) }
                .takeIf { it >= 0 }?.plus(2) ?: 1
        }
        val itemPicker = spinner(itemLabels, itemIndex)
        content.addView(itemPicker)
        content.addView(bodyText("可选择已观察到的讲究头带、讲究眼镜、讲究围巾、突击背心等道具，也可以设为无道具。", color = TEXT_MUTED))

        fun readManualOverride(): OpponentManualOverride? {
            val plus = statAdjustmentOptions[plusPicker.selectedItemPosition].first
            val minus = statAdjustmentOptions[minusPicker.selectedItemPosition].first
            val nature = selectedNature()
            val incomplete = (plus == null) != (minus == null)
            val invalidPair = plus != null && (plus == minus || nature == null)
            if (incomplete || invalidPair) {
                refreshNatureHint()
                publish("请确认对手的上升属性和下降属性")
                return null
            }
            val points = StatFields.fromMap(values.mapValues { (_, raw) ->
                (raw.toIntOrNull() ?: 0).coerceIn(0, 32).toString()
            })
            val selectedItemIndex = itemPicker.selectedItemPosition
            return OpponentManualOverride(
                baseProfileId = basePreset.profileId,
                statPoints = points,
                statAlignment = nature?.entity,
                ability = abilityOptions[abilityPicker.selectedItemPosition],
                itemOverrideEnabled = selectedItemIndex > 0,
                item = itemOptions.getOrNull(selectedItemIndex - 2),
            )
        }

        val applyAndRecalculate: () -> Unit = apply@{
            val manual = readManualOverride() ?: return@apply
            val overrides = state.opponentManualOverrides.toMutableMap().apply { put(state.opponentSlot, manual) }
            updateSession(session.copy(calculation = state.copy(opponentManualOverrides = overrides)), teams)
        }
        val header = header(
            "调整对手配置 · ${opponent.displayName}",
            "可应用到当前对局，也可另存为长期预设",
            applyAndRecalculate = applyAndRecalculate,
            collapse = ::collapsePanel,
        ) {
            dismissOpponentEditor()
        }
        makeDraggable(header.getChildAt(0), root, params, opponentEditorWindowState, battlePanelPositionState)
        root.addView(header)

        content.addView(label("保存为常用预设"))
        val presetNameInput = EditText(context).apply {
            hint = "给预设起名，例如：围巾极速"
            setHintTextColor(TEXT_MUTED)
            setTextColor(TEXT)
            textSize = 15f
            setSingleLine(true)
            finishInputOnImeDone()
            filters = arrayOf(InputFilter.LengthFilter(24))
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = roundedBackground(SURFACE_ALT, SURFACE_BORDER, 8f)
        }
        content.addView(presetNameInput)
        content.addView(bodyText("保存后只会出现在这只宝可梦的配置列表中；所有用户预设都会排在内置配置之前。", color = TEXT_MUTED))
        content.addView(actionButton("保存为预设", secondary = true) {
            val name = presetNameInput.text.toString().trim()
            if (name.isBlank()) {
                presetNameInput.requestFocus()
                publish("请先给预设起名")
                return@actionButton
            }
            val manual = readManualOverride() ?: return@actionButton
            val current = presetRepository.effectivePreset(opponent, basePreset, manual)
            val saved = runCatching {
                presetRepository.saveUserPreset(opponent, name, current)
            }.getOrElse { error ->
                Log.e("BattleOverlay", "Could not save opponent preset", error)
                publish(error.message ?: "保存对手预设失败")
                return@actionButton
            }
            updateSession(
                session.copy(calculation = applyOpponentPresetSelection(state, saved)),
                teams,
            )
            publish("已保存预设“${saved.profileName}”")
        })

        content.addView(bodyText("直接应用时，这些调整只对当前对局生效；切换其他配置后会恢复所选配置的设置。", color = TEXT_MUTED))
        content.addView(horizontal(spacing = 10).apply {
            gravity = Gravity.END
            if (existing != null) addView(actionButton("恢复原配置", secondary = true) {
                val overrides = state.opponentManualOverrides.toMutableMap().apply { remove(state.opponentSlot) }
                updateSession(session.copy(calculation = state.copy(opponentManualOverrides = overrides)), teams)
            })
            addView(actionButton("取消", secondary = true) { dismissOpponentEditor() })
            addView(actionButton("应用并重算", action = applyAndRecalculate))
        })

        root.addView(scroll(content), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(resizeHandle(root, params, opponentEditorWindowState))
        addOverlay(root, params)
        opponentEditorView = root
    }

    private fun showSpeciesSearch(
        title: String,
        current: EntityValue?,
        suggestions: List<EntityValue>,
        onSelected: (EntityValue) -> Unit,
    ) {
        dismissSpeciesSearch(showPrevious = false)
        panelView?.visibility = View.INVISIBLE
        val root = compactPanelRoot()
        val params = rightRailPanelParams(searchWindowState, widthDp = 360)
        val header = header(title, "输入中文名搜索，也支持英文名") { dismissSpeciesSearch() }
        makeDraggable(header.getChildAt(0), root, params, searchWindowState)
        root.addView(header)
        val search = EditText(context).apply {
            hint = "例如：大嘴娃、沙奈朵、超级大嘴娃"
            setHintTextColor(TEXT_MUTED)
            setTextColor(TEXT)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            finishInputOnImeSearch()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = roundedBackground(SURFACE_ALT, ACCENT_TEAL, 10f)
        }
        root.addView(search)
        val list = ListView(context).apply {
            dividerHeight = dp(1)
            setBackgroundColor(SURFACE)
        }
        val adapter = OverlaySpinnerAdapter(context, emptyList())
        list.adapter = adapter
        var visible = emptyList<EntityValue>()
        val priority = (listOfNotNull(current) + suggestions).map(presetRepository::localizeSpecies)
        val all = (priority + presetRepository.speciesCatalog).distinctBy { normalize(it.showdownId) }
        fun refresh(query: String) {
            val text = query.trim()
            val normalized = normalize(text)
            visible = all.asSequence().filter { species ->
                text.isBlank() || species.displayName.contains(text, ignoreCase = true) ||
                    (normalized.isNotBlank() && normalize(species.showdownId).contains(normalized))
            }.take(if (text.isBlank()) 60 else 100).toList()
            adapter.clear()
            adapter.addAll(visible.map(EntityValue::displayName))
            adapter.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = refresh(text?.toString().orEmpty())
            override fun afterTextChanged(text: Editable?) = Unit
        })
        list.setOnItemClickListener { _, _, position, _ ->
            visible.getOrNull(position)?.let { selected ->
                onSelected(selected)
                dismissSpeciesSearch()
            }
        }
        refresh("")
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        root.addView(resizeHandle(root, params, searchWindowState))
        addOverlay(root, params, initiallyFocusable = true)
        speciesSearchView = root
        handler.post {
            search.requestFocus()
            val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            keyboard?.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun compactPicker(title: String, options: List<String>, selected: Int, onSelected: (Int) -> Unit): View =
        vertical(spacing = 4).apply {
            addView(bodyText(title, color = TEXT_MUTED))
            val picker = spinner(options, selected.coerceAtLeast(0))
            picker.onItemSelected(onSelected)
            addView(picker)
        }

    private fun stageEditor(
        title: String,
        holder: Array<BattleStatStages>,
        onChange: (BattleStatStages) -> Unit,
    ): View = cardColumn().apply {
        addView(label(title))
        listOf("攻击" to "atk", "防御" to "def", "特攻" to "spa", "特防" to "spd", "速度" to "spe").forEach { (name, key) ->
            val row = horizontal(spacing = 8).apply { gravity = Gravity.CENTER_VERTICAL }
            val value = bodyText("", bold = true).apply { gravity = Gravity.CENTER }
            fun current() = when (key) {
                "atk" -> holder[0].atk
                "def" -> holder[0].def
                "spa" -> holder[0].spa
                "spd" -> holder[0].spd
                else -> holder[0].spe
            }
            fun set(delta: Int) {
                val next = (current() + delta).coerceIn(-6, 6)
                holder[0] = when (key) {
                    "atk" -> holder[0].copy(atk = next)
                    "def" -> holder[0].copy(def = next)
                    "spa" -> holder[0].copy(spa = next)
                    "spd" -> holder[0].copy(spd = next)
                    else -> holder[0].copy(spe = next)
                }
                value.text = signed(next)
                onChange(holder[0])
            }
            value.text = signed(current())
            row.addView(bodyText(name), weighted(weight = 1f))
            row.addView(actionButton("−", secondary = true) { set(-1) }, weighted(width = dp(54)))
            row.addView(value, weighted(width = dp(54)))
            row.addView(actionButton("+", secondary = true) { set(1) }, weighted(width = dp(54)))
            addView(row)
        }
    }

    private fun scheduleCalculation(
        session: BattleSession,
        ownTeam: SavedTeam,
        preset: OpponentPreset,
        legalMoves: List<MoveValue>,
        valueView: TextView,
        detailsView: TextView,
        retry: Int = 0,
    ) {
        val generation = ++calculationGeneration
        if (!runtime.isReady) {
            handler.postDelayed({
                if (generation != calculationGeneration || panelView == null) return@postDelayed
                valueView.text = if (retry < 12) "正在准备伤害计算…" else "伤害计算暂时不可用"
                if (retry < 12) scheduleCalculation(session, ownTeam, preset, legalMoves, valueView, detailsView, retry + 1)
            }, if (retry == 0) 140 else 350)
            return
        }

        val request = runCatching {
            buildBattleDamageRequest(session, ownTeam, preset, legalMoves, presetRepository)
        }.getOrElse { error ->
            Log.e("BattleOverlay", "Could not prepare damage calculation", error)
            valueView.text = "计算失败"
            detailsView.text = "请检查当前宝可梦、招式和对手配置后重试"
            valueView.setTextColor(ERROR)
            return
        }
        val cacheKey = battleDamageCacheKey(request)
        panelDamageCache[cacheKey]?.let { cached ->
            applyOverlayResult(valueView, detailsView, cached)
            return
        }

        handler.postDelayed({
            if (generation != calculationGeneration || panelView == null) return@postDelayed
            runtime.calculate(request) { rawResult ->
                if (generation != calculationGeneration || panelView == null) return@calculate
                rawResult.fold(
                    onSuccess = { raw ->
                        runCatching { parseOverlayResult(raw) }
                            .onSuccess { parsed ->
                                if (!parsed.error) panelDamageCache[cacheKey] = parsed
                                applyOverlayResult(valueView, detailsView, parsed)
                            }
                            .onFailure { error ->
                                Log.e("BattleOverlay", "Could not parse damage result", error)
                                valueView.text = "计算失败"
                                detailsView.text = "请检查当前宝可梦、招式和对手配置后重试"
                                valueView.setTextColor(ERROR)
                            }
                    },
                    onFailure = { error ->
                        Log.e("BattleOverlay", "Damage calculation failed", error)
                        valueView.text = "计算失败"
                        detailsView.text = "请稍后重试；如持续失败，请重新确认双方阵容"
                        valueView.setTextColor(ERROR)
                    },
                )
            }
        }, if (retry == 0) 140 else 0)
    }

    private fun applyOverlayResult(valueView: TextView, detailsView: TextView, result: OverlayResult) {
        valueView.text = result.range
        detailsView.text = result.details
        valueView.setTextColor(if (result.error) ERROR else PRIMARY)
    }

    private fun parseOverlayResult(raw: String): OverlayResult {
        val envelope = JSONObject(raw)
        if (!envelope.optBoolean("ok")) {
            return OverlayResult("计算失败", "请检查当前宝可梦、招式和对手配置后重试", true)
        }
        val result = envelope.getJSONObject("result")
        val moves = result.getJSONArray("moveResults")
        val warnings = result.getJSONArray("warnings")
        if (moves.length() == 0) {
            val warningText = (0 until warnings.length()).joinToString("\n") { index ->
                "• ${overlayWarning(warnings.getJSONObject(index).optString("code"))}"
            }
            return OverlayResult("没有直接伤害结果", warningText.ifBlank { "请检查招式和对手配置。" }, true)
        }
        val move = moves.getJSONObject(0)
        val range = move.getJSONObject("selectedProfileRange")
        val ko = move.getJSONObject("koSummary").optString("text")
        val attacker = result.getJSONObject("attackerSummary").optString("speciesName")
        val defender = result.getJSONObject("defenderIdentity").getJSONObject("species").optString("displayName")
        val warningText = (0 until warnings.length()).map { warnings.getJSONObject(it).optString("code") }
            .filterNot { it == "ACTUAL_STATS_APPROXIMATED" }
            .distinct()
            .joinToString("\n") { "• ${overlayWarning(it)}" }
        val percent = String.format(Locale.US, "%.1f%% – %.1f%%", range.getDouble("minPercent"), range.getDouble("maxPercent"))
        val details = buildString {
            append("$attacker → $defender · ${move.optString("moveName")}\n")
            append("${range.optInt("minDamage")} – ${range.optInt("maxDamage")} HP · ${localizeKo(ko)}")
            if (warningText.isNotBlank()) append("\n$warningText")
        }
        return OverlayResult(percent, details, false)
    }

    private fun ensureValidState(session: BattleSession, ownTeam: SavedTeam): BattleSession {
        var state = session.calculation.copy(
            ownSlot = session.calculation.ownSlot.coerceIn(0, ownTeam.pokemon.lastIndex),
            opponentSlot = session.calculation.opponentSlot.coerceIn(0, session.opponentTeam.lastIndex),
        )
        val ownOverrides = state.ownFormOverrides.filter { (slot, form) ->
            val base = ownTeam.pokemon.getOrNull(slot)?.species ?: return@filter false
            presetRepository.formsFor(base).any { normalize(it.species.showdownId) == normalize(form.showdownId) }
        }
        val opponentOverrides = state.opponentFormOverrides.filter { (slot, form) ->
            val base = session.opponentTeam.getOrNull(slot) ?: return@filter false
            presetRepository.formsFor(base).any { normalize(it.species.showdownId) == normalize(form.showdownId) }
        }
        val manualOverrides = state.opponentManualOverrides.filter { (slot, override) ->
            val base = session.opponentTeam.getOrNull(slot) ?: return@filter false
            val species = opponentOverrides[slot] ?: base
            presetRepository.profilesFor(species).any { it.profileId == override.baseProfileId }
        }
        val opponentPresetIds = state.opponentPresetIds.filter { (slot, profileId) ->
            val base = session.opponentTeam.getOrNull(slot) ?: return@filter false
            val species = opponentOverrides[slot] ?: base
            presetRepository.profilesFor(species).any { it.profileId == profileId }
        }
        state = state.copy(
            ownFormOverrides = ownOverrides,
            opponentFormOverrides = opponentOverrides,
            opponentManualOverrides = manualOverrides,
            opponentPresetIds = opponentPresetIds,
            directHud = state.directHud.copy(
                ownSlots = includeBattleDirectHudSlot(state.directHud.ownSlots, state.ownSlot, ownTeam.pokemon.size),
                opponentSlots = includeBattleDirectHudSlot(
                    state.directHud.opponentSlots,
                    state.opponentSlot,
                    session.opponentTeam.size,
                ),
            ),
            speedLine = state.speedLine.copy(
                ownPokemon = state.speedLine.ownPokemon.filterKeys { it in ownTeam.pokemon.indices },
                opponentPokemon = state.speedLine.opponentPokemon.filterKeys { it in session.opponentTeam.indices },
            ),
        )
        val opponent = state.opponentFormOverrides[state.opponentSlot] ?: session.opponentTeam[state.opponentSlot]
        val profiles = presetRepository.profilesFor(opponent)
        val manual = state.opponentManualOverrides[state.opponentSlot]
        val preset = profiles.firstOrNull { it.profileId == state.opponentPresetId() }
            ?: profiles.firstOrNull { it.profileId == manual?.baseProfileId }
            ?: if (state.direction == "OPPONENT_TO_OWN") {
            profiles.firstOrNull { it.moves.isNotEmpty() } ?: profiles.first()
        } else profiles.first()
        val moves = if (state.direction == "OWN_TO_OPPONENT") {
            val ownPokemon = presetRepository.effectiveOwnPokemon(
                ownTeam.pokemon[state.ownSlot],
                state.ownFormOverrides[state.ownSlot],
            )
            actualConfiguredMoves(ownPokemon.moves)
        } else {
            presetRepository.movesFor(opponent, preset.moves)
        }
        state = state.withOpponentPreset(preset.profileId).copy(
            selectedMoveId = chooseCompatibleMoveId(
                moves = moves,
                selectedMoveId = state.selectedMoveId,
                preferDamagingDefault = state.direction == "OPPONENT_TO_OWN",
            ),
        )
        return session.copy(calculation = state)
    }

    private fun defaultsForDirection(session: BattleSession, ownTeam: SavedTeam, direction: String): BattleCalculationState {
        return ensureValidState(
            session.copy(calculation = session.calculation.copy(
                direction = direction,
                selectedPresetId = null,
                selectedMoveId = null,
            )),
            ownTeam,
        ).calculation
    }

    private fun currentPanelSession(fallback: BattleSession): BattleSession = panelSession ?: fallback

    private fun updatePanelCalculation(
        teams: List<SavedTeam>,
        transform: (BattleSession) -> BattleSession,
    ) {
        val before = panelSession ?: return
        val candidate = transform(before)
        val ownTeam = teams.firstOrNull { it.id == candidate.selectedOwnTeamId } ?: teams.first()
        val corrected = ensureValidState(candidate, ownTeam)
        if (corrected == before) return
        saveSession(corrected)
        panelSession = corrected

        val binding = panelCalculationBinding
        if (
            panelView == null ||
            binding == null ||
            binding.ownTeam.id != ownTeam.id ||
            !isBattlePanelCalculationOnlyChange(before, corrected)
        ) {
            renderPanel(corrected, teams)
            return
        }
        binding.valueView.apply {
            text = if (runtime.isReady) "正在计算…" else "正在加载…"
            setTextColor(PRIMARY)
        }
        binding.detailsView.text = "修改选项后自动刷新"
        scheduleCalculation(
            corrected,
            binding.ownTeam,
            binding.preset,
            binding.legalMoves,
            binding.valueView,
            binding.detailsView,
        )
    }

    private fun updateSession(session: BattleSession, teams: List<SavedTeam>) {
        val pageToRestore = panelNavigation.visibleSubpageForRefresh()
        val correctedTeam = teams.firstOrNull { it.id == session.selectedOwnTeamId } ?: teams.first()
        val corrected = ensureValidState(session, correctedTeam)
        saveSession(corrected)
        renderPanel(corrected, teams)
        restorePanelSubpage(pageToRestore, corrected, teams)
    }

    private fun restorePanelSubpage(
        page: BattlePanelPage?,
        session: BattleSession,
        teams: List<SavedTeam>,
    ) {
        when (page) {
            BattlePanelPage.CONDITIONS -> showConditions(session, teams)
            BattlePanelPage.SPEED_LINE -> showSpeedLine(session, teams)
            BattlePanelPage.OPPONENT_EDITOR -> {
                val state = session.calculation
                val opponent = state.opponentFormOverrides[state.opponentSlot]
                    ?: session.opponentTeam[state.opponentSlot]
                val profiles = presetRepository.profilesFor(opponent)
                val basePreset = selectAvailableOpponentPreset(profiles, state.opponentPresetId())
                showOpponentEditor(session, teams, opponent, basePreset)
            }
            BattlePanelPage.DAMAGE, null -> Unit
        }
    }

    private fun switchOwnTeam(session: BattleSession, selectedTeamId: String): BattleSession {
        if (session.selectedOwnTeamId == selectedTeamId) return session
        val state = session.calculation
        return session.copy(
            selectedOwnTeamId = selectedTeamId,
            calculation = state.copy(
                ownSlot = 0,
                selectedMoveId = null,
                ownFormOverrides = emptyMap(),
                ownConditions = emptyMap(),
                directHud = state.directHud.copy(ownSlots = listOf(0, 1)),
                speedLine = state.speedLine.copy(ownPokemon = emptyMap()),
            ),
        )
    }

    /** 缺什么补什么：特性、招式、六项实际能力值都按图鉴默认补齐，尽量让队伍可用于计算。 */
    private fun completeTeamDefaults(team: SavedTeam): SavedTeam {
        var changed = false
        val pokemon = team.pokemon.map { config ->
            val completed = completeConfigDefaults(config)
            if (completed != config) changed = true
            completed
        }
        return if (!changed) {
            team
        } else {
            team.copy(
                pokemon = pokemon,
                damageReady = pokemon.all { it.isDamageReady() },
                readinessIssues = pokemon.flatMap { it.damageReadinessIssues() }.distinct(),
            )
        }
    }

    private fun completeConfigDefaults(config: PokemonConfig): PokemonConfig {
        val ability = config.ability ?: presetRepository.abilitiesFor(config.species).firstOrNull()
        val moves = if (config.moves.isEmpty()) {
            presetRepository.learnableMovesFor(config.species).filter { (it.basePower ?: 0) > 0 }.take(4)
        } else {
            config.moves
        }
        val actualStats = if (config.hasCompleteActualStats()) {
            config.actualStats
        } else {
            presetRepository.statsFor(config.species, config.statPoints, config.statAlignment)
        }
        return config.copy(ability = ability, moves = moves, actualStats = actualStats)
    }

    private fun compactPanelRoot() = vertical(spacing = 6).apply {
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = roundedBackground(BACKGROUND, PRIMARY, 16f)
        elevation = dp(18).toFloat()
    }

    private fun compactLabeledPicker(
        label: String,
        options: List<String>,
        selected: Int,
        onSelected: (Int) -> Unit,
    ) = horizontal(spacing = 4).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(bodyText(label, color = TEXT_MUTED).apply { textSize = 12f }, weighted(width = dp(34)))
        val picker = spinner(options, selected)
        picker.onItemSelected(onSelected)
        addView(picker, weighted(weight = 1f))
    }

    private fun miniButton(
        text: String,
        secondary: Boolean = false,
        selected: Boolean? = null,
        action: () -> Unit,
    ) = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 11f
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(9), dp(4), dp(9), dp(4))
        val emphasized = selected ?: !secondary
        setTextColor(if (emphasized) Color.rgb(38, 30, 0) else TEXT)
        backgroundTintList = ColorStateList.valueOf(if (emphasized) PRIMARY else SURFACE_ALT)
        setOnClickListener { action() }
    }

    private fun rightRailPanelParams(
        state: OverlayWindowState,
        widthDp: Int,
        sharedPositionState: OverlayWindowState? = null,
    ): WindowManager.LayoutParams {
        val hasRememberedPosition = sharedPositionState?.let(state::rememberPositionFrom) == true ||
            state.positionInitialized
        val reference = state.takeIf { hasRememberedPosition }?.let {
            OverlayBounds(
                it.x,
                it.y,
                it.x + it.width.coerceAtLeast(1),
                it.y + it.height.coerceAtLeast(1),
            )
        }
        val bounds = safeArea.currentRegion(reference, preferEnd = true).inset(dp(8))
        val availableWidth = bounds.width.coerceAtLeast(1)
        val availableHeight = bounds.height.coerceAtLeast(1)
        val minWidth = minOf(dp(280), availableWidth)
        val minHeight = minOf(dp(240), availableHeight)
        state.width = (state.width.takeIf { it > 0 } ?: minOf(dp(widthDp), availableWidth))
            .coerceIn(minWidth, availableWidth)
        state.height = (state.height.takeIf { it > 0 } ?: availableHeight)
            .coerceIn(minHeight, availableHeight)
        if (!hasRememberedPosition) {
            state.rememberPosition(
                x = (bounds.right - state.width).coerceAtLeast(bounds.left),
                y = bounds.top,
            )
        } else {
            state.rememberPosition(
                x = state.x.coerceIn(bounds.left, (bounds.right - state.width).coerceAtLeast(bounds.left)),
                y = state.y.coerceIn(bounds.top, (bounds.bottom - state.height).coerceAtLeast(bounds.top)),
            )
        }
        sharedPositionState?.rememberPositionFrom(state)
        return WindowManager.LayoutParams(
            state.width,
            state.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            overlayPanelWindowFlags(focusable = false),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = state.x
            y = state.y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
    }

    private fun panelRoot() = vertical(spacing = 0).apply {
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = roundedBackground(BACKGROUND, PRIMARY, 18f)
        elevation = dp(18).toFloat()
    }

    private fun header(
        title: String,
        subtitle: String,
        applyAndRecalculate: (() -> Unit)? = null,
        collapse: (() -> Unit)? = null,
        close: () -> Unit,
    ) = horizontal(spacing = 6).apply {
        setPadding(0, 0, 0, dp(6))
        gravity = Gravity.CENTER_VERTICAL
        addView(vertical(spacing = 1).apply {
            addView(TextView(context).apply {
                text = title
                textSize = 16f
                setTextColor(TEXT)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(bodyText(subtitle, color = TEXT_MUTED).apply { textSize = 11f })
        }, weighted(weight = 1f))
        applyAndRecalculate?.let { action ->
            addView(miniButton("应用并重算") { action() })
        }
        addView(miniButton("返回", secondary = true) { close() })
        collapse?.let { action ->
            addView(miniButton("收起", secondary = true) { action() })
        }
    }

    private fun cardColumn() = vertical(spacing = 6).apply {
        setPadding(dp(8), dp(7), dp(8), dp(7))
        background = roundedBackground(SURFACE, SURFACE_BORDER, 10f)
    }

    private fun scroll(child: View, state: OverlayWindowState? = null) = ScrollView(context).apply {
        isFillViewport = true
        addView(child, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        state?.let { windowState ->
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                windowState.rememberScroll(scrollY)
            }
            post { scrollTo(0, windowState.scrollY) }
        }
    }

    private fun vertical(spacing: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (spacing > 0) setPadding(0, 0, 0, dp(spacing))
    }.also { layout ->
        if (spacing > 0) layout.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                (child?.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                    if (layout.childCount > 1) params.topMargin = dp(spacing)
                }
            }
            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }

    private fun horizontal(spacing: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                (child?.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                    if (childCount > 1) params.marginStart = dp(spacing)
                }
            }
            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }

    private fun label(text: String) = bodyText(text, bold = true).apply { textSize = 14f }

    private fun bodyText(text: String, color: Int = TEXT, bold: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun actionButton(text: String, secondary: Boolean = false, action: () -> Unit) = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(36)
        minimumHeight = dp(36)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        setTextColor(if (secondary) TEXT else Color.rgb(38, 30, 0))
        backgroundTintList = ColorStateList.valueOf(if (secondary) SURFACE_ALT else PRIMARY)
        setOnClickListener { action() }
    }

    private fun toggleButton(text: String, selected: Boolean, action: () -> Unit) = actionButton(text, secondary = !selected, action)

    private fun checkRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = CheckBox(context).apply {
        this.text = text
        isChecked = checked
        textSize = 12f
        minHeight = dp(34)
        minimumHeight = dp(34)
        setTextColor(TEXT)
        buttonTintList = ColorStateList.valueOf(ACCENT_TEAL)
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

    private fun spinner(options: List<String>, selected: Int): Spinner = Spinner(context).apply {
        adapter = OverlaySpinnerAdapter(context, options)
        setSelection(selected.coerceIn(0, options.lastIndex.coerceAtLeast(0)), false)
        backgroundTintList = null
        background = OverlaySpinnerBackgroundDrawable(
            fillColor = SURFACE_ALT,
            strokeColor = SURFACE_BORDER,
            arrowColor = ACCENT_TEAL,
            density = density,
        )
        setPadding(0, 0, dp(20), 0)
    }

    private fun Spinner.onItemSelected(action: (Int) -> Unit) {
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = action(position)
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private fun roundedBackground(color: Int, stroke: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp.roundToInt()).toFloat()
        setStroke(dp(1).coerceAtLeast(1), stroke)
    }

    private fun addOverlay(
        view: View,
        params: WindowManager.LayoutParams,
        initiallyFocusable: Boolean = false,
    ) {
        configureOverlayFocus(context, windowManager, view, params, initiallyFocusable)
        windowManager.addView(view, params)
    }

    private fun makeDraggable(
        handle: View,
        overlay: View,
        params: WindowManager.LayoutParams,
        state: OverlayWindowState,
        sharedPositionState: OverlayWindowState? = null,
    ) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val position = safeArea.clampPosition(
                        proposedX = startX + (event.rawX - downX).roundToInt(),
                        proposedY = startY + (event.rawY - downY).roundToInt(),
                        width = params.width,
                        height = params.height,
                    )
                    params.x = position.x
                    params.y = position.y
                    state.rememberPosition(params.x, params.y)
                    sharedPositionState?.rememberPositionFrom(state)
                    runCatching { windowManager.updateViewLayout(overlay, params) }
                    true
                }
                MotionEvent.ACTION_UP -> true
                else -> false
            }
        }
    }

    private fun resizeHandle(
        overlay: View,
        params: WindowManager.LayoutParams,
        state: OverlayWindowState,
    ): View = bodyText("↘ 缩放", color = TEXT_MUTED).apply {
        textSize = 11f
        minHeight = dp(30)
        minimumHeight = dp(30)
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(4), 0)
        var downX = 0f
        var downY = 0f
        var startWidth = 0
        var startHeight = 0
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startWidth = params.width
                    startHeight = params.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val bounds = safeArea.currentRegion(
                        OverlayBounds(params.x, params.y, params.x + params.width, params.y + params.height),
                    )
                    val size = boundedOverlaySize(
                        startWidth = startWidth,
                        startHeight = startHeight,
                        deltaWidth = (event.rawX - downX).roundToInt(),
                        deltaHeight = (event.rawY - downY).roundToInt(),
                        requestedMinWidth = dp(280),
                        requestedMinHeight = dp(240),
                        availableWidth = bounds.right - params.x - dp(8),
                        availableHeight = bounds.bottom - params.y - dp(8),
                    )
                    params.width = size.width
                    params.height = size.height
                    state.rememberSize(params.width, params.height)
                    text = "↘ ${(params.width / density).roundToInt()}×${(params.height / density).roundToInt()}"
                    runCatching { windowManager.updateViewLayout(overlay, params) }
                    true
                }
                MotionEvent.ACTION_UP -> true
                else -> false
            }
        }
    }

    private fun largePanelParams(state: OverlayWindowState, defaultWidthDp: Int, defaultHeightDp: Int): WindowManager.LayoutParams =
        panelParams(state, defaultWidthDp, defaultHeightDp, marginDp = 24)

    private fun mediumPanelParams(state: OverlayWindowState, defaultWidthDp: Int, defaultHeightDp: Int): WindowManager.LayoutParams =
        panelParams(state, defaultWidthDp, defaultHeightDp, marginDp = 48)

    private fun panelParams(
        state: OverlayWindowState,
        defaultWidthDp: Int,
        defaultHeightDp: Int,
        marginDp: Int,
    ): WindowManager.LayoutParams {
        val reference = state.takeIf { it.positionInitialized && it.width > 0 && it.height > 0 }?.let {
            OverlayBounds(it.x, it.y, it.x + it.width, it.y + it.height)
        }
        val bounds = safeArea.currentRegion(reference, preferEnd = true).inset(dp(marginDp) / 2)
        val maxWidth = bounds.width.coerceAtLeast(1)
        val maxHeight = bounds.height.coerceAtLeast(1)
        if (state.width <= 0) state.width = minOf(dp(defaultWidthDp), maxWidth)
        if (state.height <= 0) state.height = minOf(dp(defaultHeightDp), maxHeight)
        state.width = state.width.coerceIn(minOf(dp(560), maxWidth), maxWidth)
        state.height = state.height.coerceIn(minOf(dp(440), maxHeight), maxHeight)
        if (!state.positionInitialized) {
            state.rememberPosition(
                x = bounds.left + (bounds.width - state.width) / 2,
                y = bounds.top + (bounds.height - state.height) / 2,
            )
        } else {
            state.rememberPosition(
                x = state.x.coerceIn(bounds.left, (bounds.right - state.width).coerceAtLeast(bounds.left)),
                y = state.y.coerceIn(bounds.top, (bounds.bottom - state.height).coerceAtLeast(bounds.top)),
            )
        }
        return WindowManager.LayoutParams(
            state.width,
            state.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            overlayPanelWindowFlags(focusable = false),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = state.x
            y = state.y
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
    }

    private fun reflowOverlay(
        view: View,
        state: OverlayWindowState,
        sharedPositionState: OverlayWindowState? = null,
    ) {
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        sharedPositionState?.let(state::rememberPositionFrom)
        val proposedX = state.x.takeIf { state.positionInitialized } ?: params.x
        val proposedY = state.y.takeIf { state.positionInitialized } ?: params.y
        val reference = OverlayBounds(
            proposedX,
            proposedY,
            proposedX + params.width.coerceAtLeast(view.width),
            proposedY + params.height.coerceAtLeast(view.height),
        )
        val bounds = safeArea.currentRegion(reference).inset(dp(8))
        params.width = (state.width.takeIf { it > 0 } ?: params.width)
            .coerceIn(1, bounds.width.coerceAtLeast(1))
        params.height = (state.height.takeIf { it > 0 } ?: params.height)
            .coerceIn(1, bounds.height.coerceAtLeast(1))
        val position = safeArea.clampPosition(
            proposedX,
            proposedY,
            params.width,
            params.height,
        )
        params.x = position.x
        params.y = position.y
        state.rememberPosition(params.x, params.y)
        sharedPositionState?.rememberPositionFrom(state)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun weighted(width: Int = 0, weight: Float = 0f) = LinearLayout.LayoutParams(
        if (width > 0) width else 0,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        weight,
    )

    private fun dp(value: Int) = (value * density).roundToInt()

    private fun dismissPanel(showBubble: Boolean = true) {
        calculationGeneration++
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        panelSession = null
        panelCalculationBinding = null
        if (showBubble && conditionsView == null && opponentEditorView == null && speciesSearchView == null && speedLineView == null) onOverlayVisible(false)
    }

    private fun collapsePanel() {
        panelNavigation.collapse()
        dismissConditions(showPanel = false)
        dismissOpponentEditor(showPanel = false)
        dismissSpeedLine(showPanel = false)
        dismissPanel()
        showDirectHud()
    }

    private fun dismissConditions(showPanel: Boolean = true) {
        conditionsView?.let { runCatching { windowManager.removeView(it) } }
        conditionsView = null
        if (showPanel) {
            panelNavigation.show(BattlePanelPage.DAMAGE)
            panelView?.let {
                reflowOverlay(it, panelWindowState, battlePanelPositionState)
                it.visibility = View.VISIBLE
            }
        }
        if (panelView == null && opponentEditorView == null && speciesSearchView == null && speedLineView == null) onOverlayVisible(false)
    }

    private fun dismissOpponentEditor(showPanel: Boolean = true) {
        opponentEditorView?.let { runCatching { windowManager.removeView(it) } }
        opponentEditorView = null
        if (showPanel) {
            panelNavigation.show(BattlePanelPage.DAMAGE)
            panelView?.let {
                reflowOverlay(it, panelWindowState, battlePanelPositionState)
                it.visibility = View.VISIBLE
            }
        }
        if (panelView == null && conditionsView == null && speciesSearchView == null && speedLineView == null) onOverlayVisible(false)
    }

    private fun dismissSpeciesSearch(showPrevious: Boolean = true) {
        speciesSearchView?.let { runCatching { windowManager.removeView(it) } }
        speciesSearchView = null
        if (showPrevious) {
                panelView?.visibility = View.VISIBLE
        }
        if (panelView == null && conditionsView == null && opponentEditorView == null && speedLineView == null) onOverlayVisible(false)
    }

    private fun dismissSpeedLine(showPanel: Boolean = true) {
        speedLineView?.let { runCatching { windowManager.removeView(it) } }
        speedLineView = null
        if (showPanel && panelView != null) {
            panelNavigation.show(BattlePanelPage.DAMAGE)
            showPanel()
        }
        if (panelView == null && conditionsView == null && opponentEditorView == null && speciesSearchView == null) {
            onOverlayVisible(false)
        }
    }

    private fun profileLabel(preset: OpponentPreset): String = when (preset.source) {
        "OPEN_SOURCE_PRESET" -> preset.profileName
        else -> preset.profileName
    }

    private fun ownPokemonSummary(current: PokemonConfig, saved: PokemonConfig): String = buildString {
        append("Lv.${current.level}")
        append(" · 特性 ${current.ability?.displayName ?: "未知"}")
        append(" · 道具 ${current.item?.displayName ?: "无"}")
        append("\n实际能力值：${statsSummary(current.actualStats)}")
        append("\n加点：${pointsSummary(current.statPoints)}")
        if (current.moves.isNotEmpty()) append("\n招式：${current.moves.joinToString(" / ") { it.entity.displayName }}")
        if (normalize(current.species.showdownId) != normalize(saved.species.showdownId)) {
            append("\n形态变化后的实际能力值按已保存的加点与性格换算。")
        }
    }

    private fun presetSummary(preset: OpponentPreset): String {
        return buildString {
            if (preset.source == "MANUAL_CURRENT") append("本局自定义配置已生效\n")
            if (preset.source == OpponentUserPresetStore.USER_PRESET_SOURCE) append("用户保存的常用预设\n")
            append("Lv.${preset.level}")
            append(" · 特性 ${preset.ability?.displayName ?: "未知"}")
            append(" · 道具 ${preset.item?.displayName ?: "未知"}")
            append(" · 性格 ${preset.statAlignment?.displayName ?: "未指定"}")
            append("\n能力值：${statsSummary(preset.actualStats)}")
            val points = pointsSummary(preset.statPoints)
            append("\n加点：${if (points == "未设置" && preset.source == "GENERATED_TEMPLATE") "无投入" else points}")
            if (preset.moves.isNotEmpty()) append("\n配置招式：${preset.moves.joinToString(" / ") { it.entity.displayName }}")
            append("\n对手的实际配置可能不同。")
        }
    }

    private fun statsSummary(stats: StatFields): String = STAT_LABELS.joinToString("  ") { (key, label) ->
        "$label ${stats.asMap()[key].orEmpty().ifBlank { "?" }}"
    }

    private fun pointsSummary(stats: StatFields): String {
        val values = STAT_LABELS.mapNotNull { (key, label) ->
            stats.asMap()[key]?.toIntOrNull()?.takeIf { it > 0 }?.let { "$label+$it" }
        }
        return values.takeIf(List<String>::isNotEmpty)?.joinToString("  ") ?: "未设置"
    }

    private fun overlayWarning(code: String) = when (code) {
        "NO_OPPONENT_MOVE_SELECTED" -> "请选择对手招式"
        "LEGAL_MOVE_POOL_MISSING" -> "缺少对手招式数据"
        "ILLEGAL_OPPONENT_MOVE" -> "所选招式不在当前宝可梦的可选招式中"
        "MOVE_NOT_FOUND" -> "暂不支持当前招式"
        "SPECIES_NOT_FOUND" -> "暂不支持当前宝可梦或形态"
        "NO_ATTACKER_MOVES" -> "当前攻击方没有可计算招式"
        "MOVE_REDIRECTED_BY_ACTIVE_ABILITY" -> "招式被场上的避雷针或引水改换了目标"
        "MOVE_BLOCKED_BY_ACTIVE_ABILITY" -> "招式被场上的特性阻止"
        "ABILITIES_SUPPRESSED_BY_NEUTRALIZING_GAS" -> "场上化学变化气体正在压制特性"
        "WEATHER_SUPPRESSED_BY_ACTIVE_ABILITY" -> "天气效果被无关天气或气闸压制"
        else -> "当前配置暂时无法计算"
    }

    private fun localizeKo(value: String): String {
        if (value.equals("No direct damage.", true)) return "无直接伤害"
        val match = Regex("possible (\\d+)HKO", RegexOption.IGNORE_CASE).matchEntire(value)
        if (match != null) return "可能 ${match.groupValues[1]} 次击倒"
        val guaranteed = Regex("guaranteed (\\d+)HKO", RegexOption.IGNORE_CASE).matchEntire(value)
        if (guaranteed != null) return "稳定 ${guaranteed.groupValues[1]} 次击倒"
        val chance = Regex("([0-9.]+)% chance to (\\d+)HKO", RegexOption.IGNORE_CASE).matchEntire(value)
        return chance?.let { "${it.groupValues[1]}% 几率 ${it.groupValues[2]} 次击倒" } ?: value
    }

    private fun weatherLabel(value: String) = mapOf("NONE" to "无", "Sun" to "晴", "Rain" to "雨", "Sand" to "沙暴", "Snow" to "雪")[value] ?: value
    private fun terrainLabel(value: String) = mapOf("NONE" to "无", "Electric" to "电气", "Grassy" to "青草", "Psychic" to "精神", "Misty" to "薄雾")[value] ?: value
    private fun signed(value: Int) = if (value > 0) "+$value" else value.toString()
    private fun normalize(value: String) = value.lowercase().replace(Regex("[^a-z0-9]+"), "")
    private fun <T> List<T>.next(current: T): T = get((indexOf(current).takeIf { it >= 0 } ?: 0).plus(1) % size)

    private data class OverlayResult(val range: String, val details: String, val error: Boolean)

    private class OverlaySpinnerAdapter(context: Context, values: List<String>) : ArrayAdapter<String>(context, 0, values.toMutableList()) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = textView(position, convertView, false)
        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View = textView(position, convertView, true)

        private fun textView(position: Int, convertView: View?, dropdown: Boolean): TextView = (convertView as? TextView ?: TextView(context)).apply {
            text = getItem(position)
            textSize = 12f
            setTextColor(if (dropdown) Color.rgb(25, 29, 40) else TEXT)
            setBackgroundColor(if (dropdown) Color.WHITE else Color.TRANSPARENT)
            val density = resources.displayMetrics.density
            val horizontal = (10 * density).roundToInt()
            val vertical = ((if (dropdown) 10 else 7) * density).roundToInt()
            setPadding(horizontal, vertical, horizontal, vertical)
        }
    }

    private class OverlaySpinnerBackgroundDrawable(
        fillColor: Int,
        strokeColor: Int,
        arrowColor: Int,
        density: Float,
    ) : Drawable() {
        private val radius = 6f * density
        private val strokeWidth = density.coerceAtLeast(1f)
        private val arrowHalfWidth = 4f * density
        private val arrowHalfHeight = 2.5f * density
        private val arrowInset = 12f * density
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            this.strokeWidth = this@OverlaySpinnerBackgroundDrawable.strokeWidth
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = arrowColor
            style = Paint.Style.FILL
        }
        private val rect = RectF()
        private val arrow = Path()

        override fun draw(canvas: Canvas) {
            val inset = strokeWidth / 2f
            rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)

            val centerX = bounds.right - arrowInset
            val centerY = bounds.exactCenterY()
            arrow.reset()
            arrow.moveTo(centerX - arrowHalfWidth, centerY - arrowHalfHeight)
            arrow.lineTo(centerX + arrowHalfWidth, centerY - arrowHalfHeight)
            arrow.lineTo(centerX, centerY + arrowHalfHeight)
            arrow.close()
            canvas.drawPath(arrow, arrowPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
            arrowPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
            arrowPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val PREFS = "battle-overlay-prefs"
        private const val AEGISLASH_SHIELD_ID = "aegislashshield"
        private const val AEGISLASH_BLADE_ID = "aegislashblade"
        private const val KEY_OPPONENT_MEGA_SUFFIX = "opponent-mega-suffix"
        private const val KEY_OWN_MEGA = "own-mega"
        private const val KEY_OWN_STAGE = "own-stat-stage"
        private const val KEY_OPPONENT_STAGE = "opponent-stat-stage"
        private val BACKGROUND = Color.rgb(14, 20, 32)

        private val SURFACE = Color.rgb(24, 33, 49)
        private val SURFACE_ALT = Color.rgb(42, 54, 76)
        private val SURFACE_BORDER = Color.rgb(65, 80, 105)
        private val TEXT = Color.rgb(241, 244, 255)
        private val TEXT_MUTED = Color.rgb(180, 190, 210)
        private val PRIMARY = Color.rgb(255, 213, 79)
        private val ACCENT_TEAL = Color.rgb(119, 215, 196)
        private val ACCENT_AMBER = Color.rgb(255, 183, 77)
        private val ERROR = Color.rgb(255, 120, 120)
        private val STAT_LABELS = listOf(
            "hp" to "HP",
            "atk" to "攻",
            "def" to "防",
            "spa" to "特攻",
            "spd" to "特防",
            "spe" to "速",
        )
    }
}
