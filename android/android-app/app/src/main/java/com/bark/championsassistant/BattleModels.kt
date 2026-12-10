package com.bark.championsassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

data class BattleStatStages(
    val atk: Int = 0,
    val def: Int = 0,
    val spa: Int = 0,
    val spd: Int = 0,
    val spe: Int = 0,
) {
    fun toJson() = JSONObject().apply {
        if (atk != 0) put("atk", atk.coerceIn(-6, 6))
        if (def != 0) put("def", def.coerceIn(-6, 6))
        if (spa != 0) put("spa", spa.coerceIn(-6, 6))
        if (spd != 0) put("spd", spd.coerceIn(-6, 6))
        if (spe != 0) put("spe", spe.coerceIn(-6, 6))
    }

    companion object {
        fun fromJson(json: JSONObject?) = BattleStatStages(
            atk = json?.optInt("atk") ?: 0,
            def = json?.optInt("def") ?: 0,
            spa = json?.optInt("spa") ?: 0,
            spd = json?.optInt("spd") ?: 0,
            spe = json?.optInt("spe") ?: 0,
        )
    }
}

data class SpeedPokemonModifiers(
    val stage: Int = 0,
    val paralyzed: Boolean = false,
    val doubled: Boolean = false,
    val choiceScarf: Boolean? = null,
) {
    fun toJson() = JSONObject().apply {
        put("stage", stage.coerceIn(-6, 6))
        put("paralyzed", paralyzed)
        put("doubled", doubled)
        choiceScarf?.let { put("choiceScarf", it) }
    }

    companion object {
        fun fromJson(json: JSONObject) = SpeedPokemonModifiers(
            stage = json.optInt("stage").coerceIn(-6, 6),
            paralyzed = json.optBoolean("paralyzed"),
            doubled = json.optBoolean("doubled"),
            choiceScarf = if (json.has("choiceScarf")) json.optBoolean("choiceScarf") else null,
        )
    }
}

data class SpeedLineState(
    val ownTailwind: Boolean = false,
    val opponentTailwind: Boolean = false,
    val trickRoom: Boolean = false,
    val ownPokemon: Map<Int, SpeedPokemonModifiers> = emptyMap(),
    val opponentPokemon: Map<Int, SpeedPokemonModifiers> = emptyMap(),
) {
    fun toJson() = JSONObject().apply {
        put("ownTailwind", ownTailwind)
        put("opponentTailwind", opponentTailwind)
        put("trickRoom", trickRoom)
        put("ownPokemon", ownPokemon.toSpeedModifiersJson())
        put("opponentPokemon", opponentPokemon.toSpeedModifiersJson())
    }

    companion object {
        fun fromJson(json: JSONObject?) = if (json == null) SpeedLineState() else SpeedLineState(
            ownTailwind = json.optBoolean("ownTailwind"),
            opponentTailwind = json.optBoolean("opponentTailwind"),
            trickRoom = json.optBoolean("trickRoom"),
            ownPokemon = json.optJSONObject("ownPokemon").toSpeedModifiers(),
            opponentPokemon = json.optJSONObject("opponentPokemon").toSpeedModifiers(),
        )
    }
}

enum class BattleDirectHudMode(val wireName: String) {
    TYPE_MATCHUP("TYPE_MATCHUP"),
    CALCULATION("CALCULATION"),
    HIDDEN("HIDDEN"),
    ;

    companion object {
        fun fromWireName(value: String?): BattleDirectHudMode = values().firstOrNull {
            it.wireName == value
        } ?: TYPE_MATCHUP
    }
}

internal fun nextBattleDirectHudMode(mode: BattleDirectHudMode): BattleDirectHudMode = when (mode) {
    BattleDirectHudMode.TYPE_MATCHUP -> BattleDirectHudMode.CALCULATION
    BattleDirectHudMode.CALCULATION -> BattleDirectHudMode.HIDDEN
    BattleDirectHudMode.HIDDEN -> BattleDirectHudMode.TYPE_MATCHUP
}

internal fun battleDirectHudToggleLabel(sessionReady: Boolean, mode: BattleDirectHudMode): String = when {
    !sessionReady -> "等待阵容"
    mode == BattleDirectHudMode.TYPE_MATCHUP -> "计算伤害"
    mode == BattleDirectHudMode.CALCULATION -> "收起"
    else -> "计算伤害"
}

internal data class BattleDirectHudToggleColors(
    val backgroundColor: Int,
    val textColor: Int,
)

internal fun battleDirectHudToggleColors(enabled: Boolean): BattleDirectHudToggleColors =
    if (enabled) {
        BattleDirectHudToggleColors(0xFFF4C542.toInt(), 0xFF0E141B.toInt())
    } else {
        BattleDirectHudToggleColors(0xDE0E141B.toInt(), 0xFFF4F8FB.toInt())
    }

data class BattleDirectHudState(
    val ownSlots: List<Int> = listOf(0, 1),
    val opponentSlots: List<Int> = listOf(0, 1),
    val mode: BattleDirectHudMode = BattleDirectHudMode.TYPE_MATCHUP,
) {
    val visible: Boolean get() = mode != BattleDirectHudMode.HIDDEN

    fun toJson() = JSONObject().apply {
        put("ownSlots", JSONArray().apply { ownSlots.take(2).forEach(::put) })
        put("opponentSlots", JSONArray().apply { opponentSlots.take(2).forEach(::put) })
        put("mode", mode.wireName)
        put("visible", visible)
    }

    companion object {
        fun fromJson(json: JSONObject?) = if (json == null) {
            BattleDirectHudState()
        } else {
            BattleDirectHudState(
                ownSlots = json.optJSONArray("ownSlots").toHudSlots(),
                opponentSlots = json.optJSONArray("opponentSlots").toHudSlots(),
                mode = if (json.has("mode")) {
                    BattleDirectHudMode.fromWireName(json.optString("mode"))
                } else if (json.optBoolean("visible", true)) {
                    BattleDirectHudMode.CALCULATION
                } else {
                    BattleDirectHudMode.HIDDEN
                },
            )
        }

        private fun JSONArray?.toHudSlots(): List<Int> = this?.let { array ->
            (0 until array.length()).map(array::optInt).take(2)
        }.orEmpty().takeIf { it.size == 2 } ?: listOf(0, 1)
    }
}

data class OpponentManualOverride(
    val baseProfileId: String,
    val statPoints: StatFields,
    val statAlignment: EntityValue?,
    val ability: EntityValue?,
    val itemOverrideEnabled: Boolean = false,
    val item: EntityValue? = null,
) {
    fun toJson() = JSONObject().apply {
        put("baseProfileId", baseProfileId)
        put("statPoints", statPoints.toJson(includeZero = true))
        statAlignment?.let { put("statAlignment", it.toJson()) }
        ability?.let { put("ability", it.toJson()) }
        put("itemOverrideEnabled", itemOverrideEnabled)
        if (itemOverrideEnabled) item?.let { put("item", it.toJson()) }
    }

    companion object {
        fun fromJson(json: JSONObject) = OpponentManualOverride(
            baseProfileId = json.getString("baseProfileId"),
            statPoints = json.optJSONObject("statPoints").toStatFields(),
            statAlignment = json.optJSONObject("statAlignment")?.toEntityValue(),
            ability = json.optJSONObject("ability")?.toEntityValue(),
            itemOverrideEnabled = json.optBoolean("itemOverrideEnabled", json.has("item")),
            item = json.optJSONObject("item")?.toEntityValue(),
        )
    }
}

data class BattlePokemonCondition(
    val burned: Boolean = false,
    val stages: BattleStatStages = BattleStatStages(),
) {
    fun toJson() = JSONObject().apply {
        put("burned", burned)
        put("stages", stages.toJson())
    }

    companion object {
        fun fromJson(json: JSONObject?) = if (json == null) BattlePokemonCondition() else BattlePokemonCondition(
            burned = json.optBoolean("burned"),
            stages = BattleStatStages.fromJson(json.optJSONObject("stages")),
        )
    }
}

data class BattleCalculationState(
    val direction: String = "OWN_TO_OPPONENT",
    val ownSlot: Int = 0,
    val opponentSlot: Int = 0,
    val selectedPresetId: String? = null,
    val opponentPresetIds: Map<Int, String> = emptyMap(),
    val selectedMoveId: String? = null,
    val ownFormOverrides: Map<Int, EntityValue> = emptyMap(),
    val opponentFormOverrides: Map<Int, EntityValue> = emptyMap(),
    val opponentManualOverrides: Map<Int, OpponentManualOverride> = emptyMap(),
    val battleType: String = "SINGLE",
    val weather: String = "NONE",
    val terrain: String = "NONE",
    val ownReflect: Boolean = false,
    val ownLightScreen: Boolean = false,
    val ownAuroraVeil: Boolean = false,
    val opponentReflect: Boolean = false,
    val opponentLightScreen: Boolean = false,
    val opponentAuroraVeil: Boolean = false,
    val ownProtected: Boolean = false,
    val opponentProtected: Boolean = false,
    val helpingHand: Boolean = false,
    val critical: Boolean = false,
    val spread: Boolean = false,
    val ownConditions: Map<Int, BattlePokemonCondition> = emptyMap(),
    val opponentConditions: Map<Int, BattlePokemonCondition> = emptyMap(),
    val speedLine: SpeedLineState = SpeedLineState(),
    val directHud: BattleDirectHudState = BattleDirectHudState(),
    /** 手动勾选的「这回合按超级进化算」；名字和头像 Mega 后不变，只能由玩家点 chip 决定。 */
    val ownMega: Boolean = false,
    val opponentMega: Boolean = false,
    /** 多形态家族（喷火龙 X/Y 等）上次选的形态，用来在下次勾选时沿用。 */
    val ownMegaFormId: String? = null,
    val opponentMegaFormId: String? = null,
    /**
     * 对手这一局用的是哪一类超级进化（"" 普通 / "X" / "Y" / "Z"）。
     * 对手是谁、什么道具都不知道，只让玩家先选类别；等画面识别出宝可梦后再按这类别去家族里匹配。
     */
    val opponentMegaSuffix: String? = null,
) {
    fun ownCondition(slot: Int = ownSlot): BattlePokemonCondition = ownConditions[slot] ?: BattlePokemonCondition()

    fun opponentCondition(slot: Int = opponentSlot): BattlePokemonCondition =
        opponentConditions[slot] ?: BattlePokemonCondition()

    fun withOwnCondition(slot: Int = ownSlot, condition: BattlePokemonCondition): BattleCalculationState = copy(
        ownConditions = ownConditions.withCondition(slot, condition),
    )

    fun withOpponentCondition(slot: Int = opponentSlot, condition: BattlePokemonCondition): BattleCalculationState = copy(
        opponentConditions = opponentConditions.withCondition(slot, condition),
    )

    fun opponentPresetId(slot: Int = opponentSlot): String? = opponentPresetIds[slot]
        ?: selectedPresetId.takeIf { slot == opponentSlot }

    fun withOpponentPreset(profileId: String?, slot: Int = opponentSlot): BattleCalculationState {
        val remembered = opponentPresetIds.toMutableMap().apply {
            if (profileId.isNullOrBlank()) remove(slot) else put(slot, profileId)
        }
        return copy(
            selectedPresetId = if (slot == opponentSlot) profileId else selectedPresetId,
            opponentPresetIds = remembered,
        )
    }

    fun withOpponentSlot(slot: Int): BattleCalculationState {
        val remembered = opponentPresetIds.toMutableMap().apply {
            selectedPresetId?.takeIf(String::isNotBlank)?.let { put(opponentSlot, it) }
        }
        return copy(
            opponentSlot = slot,
            selectedPresetId = remembered[slot],
            opponentPresetIds = remembered,
        )
    }

    fun withBattleTypeDefaults(nextBattleType: String): BattleCalculationState {
        val normalizedBattleType = if (nextBattleType == "DOUBLE") "DOUBLE" else "SINGLE"
        return copy(
            battleType = normalizedBattleType,
            spread = normalizedBattleType == "DOUBLE",
            helpingHand = helpingHand && normalizedBattleType == "DOUBLE",
        )
    }

    fun toJson() = JSONObject().apply {
        put("direction", direction)
        put("ownSlot", ownSlot)
        put("opponentSlot", opponentSlot)
        selectedPresetId?.let { put("selectedPresetId", it) }
        put("opponentPresetIds", opponentPresetIds.toMutableMap().apply {
            selectedPresetId?.takeIf(String::isNotBlank)?.let { put(opponentSlot, it) }
        }.toStringMapJson())
        selectedMoveId?.let { put("selectedMoveId", it) }
        put("ownFormOverrides", ownFormOverrides.toJson())
        put("opponentFormOverrides", opponentFormOverrides.toJson())
        put("opponentManualOverrides", opponentManualOverrides.toManualOverridesJson())
        put("battleType", battleType)
        put("weather", weather)
        put("terrain", terrain)
        put("ownReflect", ownReflect)
        put("ownLightScreen", ownLightScreen)
        put("ownAuroraVeil", ownAuroraVeil)
        put("opponentReflect", opponentReflect)
        put("opponentLightScreen", opponentLightScreen)
        put("opponentAuroraVeil", opponentAuroraVeil)
        put("ownProtected", ownProtected)
        put("opponentProtected", opponentProtected)
        put("helpingHand", helpingHand)
        put("critical", critical)
        put("spread", spread)
        put("ownConditions", ownConditions.toConditionsJson())
        put("opponentConditions", opponentConditions.toConditionsJson())
        put("speedLine", speedLine.toJson())
        put("directHud", directHud.toJson())
        if (ownMega) put("ownMega", true)
        if (opponentMega) put("opponentMega", true)
        ownMegaFormId?.let { put("ownMegaFormId", it) }
        opponentMegaFormId?.let { put("opponentMegaFormId", it) }
        opponentMegaSuffix?.let { put("opponentMegaSuffix", it) }
    }

    companion object {
        fun fromJson(json: JSONObject?): BattleCalculationState {
            if (json == null) return BattleCalculationState()
            val ownSlot = json.optInt("ownSlot", 0)
            val opponentSlot = json.optInt("opponentSlot", 0)
            val legacySelectedPresetId = json.optString("selectedPresetId").takeIf(String::isNotBlank)
            val opponentPresetIds = json.optJSONObject("opponentPresetIds").toStringMap().toMutableMap().apply {
                legacySelectedPresetId?.let { putIfAbsent(opponentSlot, it) }
            }
            val ownConditions = json.optJSONObject("ownConditions").toConditions().ifEmpty {
                val legacy = BattlePokemonCondition(
                    burned = json.optBoolean("ownBurned"),
                    stages = BattleStatStages.fromJson(json.optJSONObject("ownStages")),
                )
                if (legacy.isDefault()) emptyMap() else mapOf(ownSlot to legacy)
            }
            val opponentConditions = json.optJSONObject("opponentConditions").toConditions().ifEmpty {
                val legacy = BattlePokemonCondition(
                    burned = json.optBoolean("opponentBurned"),
                    stages = BattleStatStages.fromJson(json.optJSONObject("opponentStages")),
                )
                if (legacy.isDefault()) emptyMap() else mapOf(opponentSlot to legacy)
            }
            return BattleCalculationState(
            direction = json.optString("direction", "OWN_TO_OPPONENT"),
            ownSlot = ownSlot,
            opponentSlot = opponentSlot,
            selectedPresetId = legacySelectedPresetId ?: opponentPresetIds[opponentSlot],
            opponentPresetIds = opponentPresetIds,
            selectedMoveId = json.optString("selectedMoveId").takeIf(String::isNotBlank),
            ownFormOverrides = json.optJSONObject("ownFormOverrides").toEntityOverrides(),
            opponentFormOverrides = json.optJSONObject("opponentFormOverrides").toEntityOverrides(),
            opponentManualOverrides = json.optJSONObject("opponentManualOverrides").toManualOverrides(),
            battleType = json.optString("battleType", "SINGLE"),
            weather = json.optString("weather", "NONE"),
            terrain = json.optString("terrain", "NONE"),
            ownReflect = json.optBoolean("ownReflect"),
            ownLightScreen = json.optBoolean("ownLightScreen"),
            ownAuroraVeil = json.optBoolean("ownAuroraVeil"),
            opponentReflect = json.optBoolean("opponentReflect"),
            opponentLightScreen = json.optBoolean("opponentLightScreen"),
            opponentAuroraVeil = json.optBoolean("opponentAuroraVeil"),
            ownProtected = json.optBoolean("ownProtected"),
            opponentProtected = json.optBoolean("opponentProtected"),
            helpingHand = json.optBoolean("helpingHand"),
            critical = json.optBoolean("critical"),
            spread = json.optBoolean("spread"),
            ownConditions = ownConditions,
            opponentConditions = opponentConditions,
            speedLine = SpeedLineState.fromJson(json.optJSONObject("speedLine")),
            directHud = BattleDirectHudState.fromJson(json.optJSONObject("directHud")),
            ownMega = json.optBoolean("ownMega"),
            opponentMega = json.optBoolean("opponentMega"),
            ownMegaFormId = json.optString("ownMegaFormId").takeIf(String::isNotBlank),
            opponentMegaFormId = json.optString("opponentMegaFormId").takeIf(String::isNotBlank),
            opponentMegaSuffix = json.optString("opponentMegaSuffix").takeIf(String::isNotEmpty),
        )
        }
    }
}

data class BattleSession(
    val sessionId: String,
    val createdAt: String,
    val previewCapturedAt: String,
    val selectedOwnTeamId: String,
    val opponentTeam: List<EntityValue>,
    val calculation: BattleCalculationState = BattleCalculationState(),
)

internal fun clearTransientBattleState(filesDir: File) {
    val battleDirectory = filesDir.resolve("battle-session")
    listOf("current-battle-session.json", "current-team-preview.json").forEach { name ->
        val file = battleDirectory.resolve(name)
        check(!file.exists() || file.delete()) { "无法清除上一场对局缓存：$name" }
    }
}

class BattleSessionRepository(private val context: Context) {
    private val directory get() = context.filesDir.resolve("battle-session")
    private val sessionFile get() = directory.resolve("current-battle-session.json")

    fun loadSession(): BattleSession? {
        if (!sessionFile.isFile) return null
        val root = JSONObject(sessionFile.readText(Charsets.UTF_8))
        return BattleSession(
            sessionId = root.getString("sessionId"),
            createdAt = root.getString("createdAt"),
            previewCapturedAt = root.optString("previewCapturedAt"),
            selectedOwnTeamId = root.getString("selectedOwnTeamId"),
            opponentTeam = root.getJSONArray("opponentTeam").toObjects().map(JSONObject::toEntityValue),
            calculation = BattleCalculationState.fromJson(root.optJSONObject("calculationSelection")),
        )
    }

    fun save(session: BattleSession) {
        val root = JSONObject().apply {
            put("schemaVersion", 6)
            put("kind", "BattleSession")
            put("sessionId", session.sessionId)
            put("createdAt", session.createdAt)
            put("previewCapturedAt", session.previewCapturedAt)
            put("selectedOwnTeamId", session.selectedOwnTeamId)
            put("opponentTeam", JSONArray().apply { session.opponentTeam.forEach { put(it.toJson()) } })
            put("calculationSelection", session.calculation.toJson())
        }
        sessionFile.writeUtf8Atomically(root.toString(2))
    }

    fun clearSession() {
        sessionFile.delete()
    }

    fun clearTransientBattleState() {
        clearTransientBattleState(context.filesDir)
    }
}

data class OpponentPreset(
    val profileId: String,
    val profileName: String,
    val source: String,
    val level: Int,
    val statPoints: StatFields,
    val actualStats: StatFields,
    val statAlignment: EntityValue?,
    val ability: EntityValue?,
    val item: EntityValue?,
    val moves: List<MoveValue>,
) {
    fun toProfileJson(stages: BattleStatStages, burned: Boolean) = JSONObject().apply {
        put("profileId", profileId)
        put("profileName", profileName)
        put("source", source)
        put("isSelected", true)
        put("includedInEnvelope", true)
        put("level", level)
        put("statPoints", statPoints.toJson(includeZero = true))
        if (actualStats.toJson().length() > 0) put("actualStats", actualStats.toJson())
        statAlignment?.let { put("statAlignment", it.toJson()) }
        ability?.let { put("ability", it.toJson()) }
        item?.let { put("item", it.toJson()) }
        if (moves.isNotEmpty()) put("moves", JSONArray().apply {
            moves.forEach { move -> put(JSONObject().put("move", move.entity.toJson()).put("source", "PROFILE_PRESET")) }
        })
        if (stages.toJson().length() > 0) put("statStages", stages.toJson())
        if (burned) put("status", "brn")
    }
}

data class UserOpponentPresetEntry(
    val species: EntityValue,
    val preset: OpponentPreset,
)

internal fun blankUserOpponentPresetDraft(species: EntityValue) = UserOpponentPresetEntry(
    species = species,
    preset = OpponentPreset(
        profileId = "user.draft.${normalizeShowdownId(species.showdownId)}",
        profileName = "",
        source = OpponentUserPresetStore.USER_PRESET_SOURCE,
        level = 50,
        statPoints = StatFields(),
        actualStats = StatFields(),
        statAlignment = null,
        ability = null,
        item = null,
        moves = emptyList(),
    ),
)

data class SpeciesFormOption(
    val familyId: String,
    val configurationShareGroupId: String?,
    val species: EntityValue,
    val types: List<String> = emptyList(),
    val typeMatchups: Map<String, List<String>> = emptyMap(),
    val baseStats: StatFields,
    val defaultAbility: EntityValue?,
    val abilities: List<EntityValue>,
    val learnableMoves: List<MoveValue>,
)

private val MEGA_FORM_SUFFIX = Regex("-mega(?:-[a-z0-9]+)*$", RegexOption.IGNORE_CASE)

internal fun isMegaSpeciesForm(showdownId: String): Boolean =
    MEGA_FORM_SUFFIX.containsMatchIn(showdownId)

internal fun userOpponentPresetSharingForms(
    selected: SpeciesFormOption,
    family: List<SpeciesFormOption>,
): List<SpeciesFormOption> {
    val familyForms = family.filter { it.familyId == selected.familyId }
    val shareGroupId = selected.configurationShareGroupId
    if (shareGroupId != null) {
        return familyForms.filter { it.configurationShareGroupId == shareGroupId }
    }
    val nonMegaForms = familyForms.filterNot { isMegaSpeciesForm(it.species.showdownId) }

    fun baseKey(form: SpeciesFormOption): String {
        if (!isMegaSpeciesForm(form.species.showdownId)) {
            return normalizeShowdownId(form.species.showdownId)
        }
        val stem = form.species.showdownId.replace(MEGA_FORM_SUFFIX, "")
        val base = nonMegaForms.firstOrNull {
            normalizeShowdownId(it.species.showdownId) == normalizeShowdownId(stem)
        } ?: nonMegaForms.firstOrNull {
            normalizeShowdownId(it.species.showdownId) == normalizeShowdownId(form.familyId)
        }
        return normalizeShowdownId(base?.species?.showdownId ?: form.species.showdownId)
    }

    val selectedBaseKey = baseKey(selected)
    return familyForms.filter { baseKey(it) == selectedBaseKey }
}

internal fun adaptSharedUserOpponentPreset(
    preset: OpponentPreset,
    targetActualStats: StatFields,
    targetAbilities: List<EntityValue>,
    targetDefaultAbility: EntityValue?,
): OpponentPreset {
    val ability = preset.ability?.takeIf { saved ->
        targetAbilities.any {
            normalizeShowdownId(it.showdownId) == normalizeShowdownId(saved.showdownId)
        }
    } ?: targetDefaultAbility ?: targetAbilities.firstOrNull()
    return preset.copy(
        actualStats = targetActualStats,
        ability = ability,
    )
}

internal fun adaptSharedOpponentManualOverride(
    override: OpponentManualOverride,
    targetBaseProfileId: String,
    targetAbilities: List<EntityValue>,
    targetDefaultAbility: EntityValue?,
): OpponentManualOverride {
    val ability = override.ability?.let { saved ->
        targetAbilities.firstOrNull {
            normalizeShowdownId(it.showdownId) == normalizeShowdownId(saved.showdownId)
        } ?: targetDefaultAbility ?: targetAbilities.firstOrNull()
    }
    return override.copy(
        baseProfileId = targetBaseProfileId,
        ability = ability,
    )
}

internal fun retainOpponentFormConfiguration(
    state: BattleCalculationState,
    slot: Int,
    targetProfiles: List<OpponentPreset>,
    sharesConfiguration: Boolean,
    adaptManualOverride: (OpponentManualOverride, String) -> OpponentManualOverride,
): BattleCalculationState {
    if (!sharesConfiguration) {
        return state.withOpponentPreset(null, slot).copy(
            opponentManualOverrides = state.opponentManualOverrides.toMutableMap().apply { remove(slot) },
        )
    }
    val retainedProfile = targetProfiles.firstOrNull { it.profileId == state.opponentPresetId(slot) }
    val currentManual = state.opponentManualOverrides[slot]
    val targetBaseProfile = retainedProfile ?: currentManual?.let {
        targetProfiles.firstOrNull { profile -> profile.profileId == "generated.default" }
            ?: targetProfiles.firstOrNull()
    }
    val updated = state.withOpponentPreset(targetBaseProfile?.profileId, slot)
    return updated.copy(
        opponentManualOverrides = updated.opponentManualOverrides.toMutableMap().apply {
            if (currentManual != null && targetBaseProfile != null) {
                put(slot, adaptManualOverride(currentManual, targetBaseProfile.profileId))
            } else {
                remove(slot)
            }
        },
    )
}

data class NatureOption(
    val entity: EntityValue,
    val plus: String?,
    val minus: String?,
)

class OpponentPresetRepository(private val context: Context) {
    val speciesCatalog: List<EntityValue>
    val itemCatalog: List<EntityValue>
    val natures: List<NatureOption>
    val allForms: List<SpeciesFormOption>
    val legalMovePoolVersion: String
    val legalMovePoolSource: String
    val legalMovePoolDataDate: String?
    private val speciesByShowdown: Map<String, EntityValue>
    private val abilityByShowdown: Map<String, EntityValue>
    private val itemByShowdown: Map<String, EntityValue>
    private val moveByShowdown: Map<String, EntityValue>
    private val presetsBySpecies: Map<String, List<OpponentPreset>>
    private val formBySpecies: Map<String, SpeciesFormOption>
    private val formsByFamily: Map<String, List<SpeciesFormOption>>
    private val moveTypeByShowdown: Map<String, String>
    private val moveCategoryByShowdown: Map<String, String>
    private val movePriorityByShowdown: Map<String, Int>
    private val typeNameByShowdown: Map<String, String>
    private val userPresetStore = OpponentUserPresetStore(context.filesDir.resolve(USER_OPPONENT_PRESETS_FILE))

    init {
        val localization = JSONArray(context.assets.open("recognition/zh-Hans.json").bufferedReader().use { it.readText() })
        val localizedEntities = localization.toObjects()
        speciesCatalog = localizedEntities
            .filter { it.optString("entityType") == "species" }
            .map(JSONObject::toEntityValue)
            .sortedBy(EntityValue::displayName)
        itemCatalog = localizedEntities
            .filter { it.optString("entityType") == "item" }
            .map(JSONObject::toEntityValue)
            .sortedBy(EntityValue::displayName)
        abilityByShowdown = localizedEntities
            .filter { it.optString("entityType") == "ability" }
            .map(JSONObject::toEntityValue)
            .associateBy { normalizeShowdownId(it.showdownId) }
        itemByShowdown = itemCatalog.associateBy { normalizeShowdownId(it.showdownId) }
        moveByShowdown = localizedEntities
            .filter { it.optString("entityType") == "move" }
            .map(JSONObject::toEntityValue)
            .associateBy { normalizeShowdownId(it.showdownId) }
        typeNameByShowdown = localizedEntities
            .filter { it.optString("entityType") == "type" }
            .map(JSONObject::toEntityValue)
            .associate { normalizeShowdownId(it.showdownId) to it.displayName }
        speciesByShowdown = speciesCatalog.associateBy { normalizeShowdownId(it.showdownId) }

        val root = JSONObject(context.assets.open("damage/champions-presets.json").bufferedReader().use { it.readText() })
        legalMovePoolVersion = root.getString("learnsetRulesetVersion")
        legalMovePoolSource = root.getString("learnsetPoolSource")
        legalMovePoolDataDate = root.optString("learnsetDataDate").takeIf(String::isNotBlank)
        val moveTypes = root.optJSONObject("moveTypes") ?: JSONObject()
        moveTypeByShowdown = moveTypes.keys().asSequence().associateWith(moveTypes::getString)
        val moveMetadata = root.optJSONObject("moveMetadata") ?: JSONObject()
        moveCategoryByShowdown = moveMetadata.keys().asSequence().mapNotNull { key ->
            moveMetadata.optJSONObject(key)?.optString("category")?.takeIf(String::isNotBlank)?.let { key to it }
        }.toMap()
        val movePriorities = root.optJSONObject("movePriorities") ?: JSONObject()
        movePriorityByShowdown = movePriorities.keys().asSequence().associateWith(movePriorities::getInt)
        val forms = root.getJSONArray("speciesForms").toObjects().map { entry ->
            SpeciesFormOption(
                familyId = entry.getString("familyId"),
                configurationShareGroupId = entry.optString("configurationShareGroupId")
                    .takeIf(String::isNotBlank),
                species = entry.getJSONObject("species").toEntityValue(),
                types = entry.optJSONArray("types").toStrings(),
                typeMatchups = entry.optJSONObject("typeMatchups").toStringLists(),
                baseStats = entry.getJSONObject("baseStats").toStatFields(),
                defaultAbility = entry.optJSONObject("defaultAbility")?.toEntityValue(),
                abilities = entry.optJSONArray("abilities").toObjects().map(JSONObject::toEntityValue),
                learnableMoves = entry.optJSONArray("learnableMoves").toObjects().mapNotNull(::parseMove),
            )
        }
        formBySpecies = forms.associateBy { normalizeShowdownId(it.species.showdownId) }
        allForms = forms.sortedWith(
            compareBy<SpeciesFormOption> { if (isMegaSpeciesForm(it.species.showdownId)) 1 else 0 }
                .thenBy { it.species.displayName },
        )
        formsByFamily = forms.groupBy(SpeciesFormOption::familyId).mapValues { (_, family) ->
            family.sortedWith(compareBy<SpeciesFormOption> { if (isMegaSpeciesForm(it.species.showdownId)) 1 else 0 }
                .thenBy { it.species.displayName })
        }
        presetsBySpecies = root.getJSONArray("species").toObjects().associate { entry ->
            normalizeShowdownId(entry.getJSONObject("species").getString("showdownId")) to
                entry.getJSONArray("profiles").toObjects().map(::parsePreset)
        }
        natures = root.optJSONArray("natures").toObjects().map { entry ->
            NatureOption(
                entity = entry.getJSONObject("nature").toEntityValue(),
                plus = entry.optString("plus").takeIf(String::isNotBlank),
                minus = entry.optString("minus").takeIf(String::isNotBlank),
            )
        }
    }

    fun localizeSpecies(species: EntityValue): EntityValue {
        // 词库条目本身不带性别，换成本地名时要把识别到的性别带过去，否则会被悄悄清空。
        val localized = speciesByShowdown[normalizeShowdownId(species.showdownId)] ?: return species
        return if (species.gender == null) localized else localized.copy(gender = species.gender)
    }

    fun formsFor(species: EntityValue): List<SpeciesFormOption> {
        val selected = formBySpecies[normalizeShowdownId(species.showdownId)] ?: return emptyList()
        return formsByFamily[selected.familyId].orEmpty()
    }

    /** showdownId 反查词库条目（图像识别给出 id 后要拿回带本地化名字的 EntityValue）。 */
    fun speciesForShowdownId(showdownId: String): EntityValue? =
        speciesByShowdown[normalizeShowdownId(showdownId)]

    /**
     * 这只宝可梦能超级进化成什么：按 showdownId 前缀挑家族里的 Mega 形态。
     * 超能妙喵的 Mega 按性别拆成雄/雌两条，这里用 species.gender 选（没性别默认雄性）。
     */
    fun megaFormsFor(species: EntityValue): List<EntityValue> {
        val family = formsFor(species).map { it.species }
        val mega = family.filter { normalizeShowdownId(it.showdownId).contains("mega") }
        if (mega.isEmpty()) return emptyList()
        // 性别拆分（Meowstic-M-Mega / Meowstic-F-Mega）
        val maleMega = mega.firstOrNull { it.showdownId.contains("-M-Mega", ignoreCase = true) }
        val femaleMega = mega.firstOrNull { it.showdownId.contains("-F-Mega", ignoreCase = true) }
        if (maleMega != null && femaleMega != null) {
            val isFemale = species.gender == "F" ||
                normalizeShowdownId(species.showdownId).endsWith("f")
            return listOf(if (isFemale) femaleMega else maleMega)
        }
        val base = normalizeShowdownId(species.showdownId)
        val direct = mega.filter { normalizeShowdownId(it.showdownId).startsWith(base) }
        return direct.ifEmpty { mega }
    }

    /**
     * 同名但属性/种族值不同的可切换形态（洛托姆家电型、地区形态、肯泰罗三种、南瓜怪人尺寸等）。
     *
     * 数据驱动，不写名单：同一家族里排除 Mega（Mega 有单独的 chip）、排除纯性别拆分
     * （爱管侍/超能妙喵/幽尾玄鱼靠性别徽章判断）、排除属性与种族值都相同的纯外观型
     * （彩粉蝶花纹、霜奶仙、怒鹦哥配色等）。剩下 ≥2 项才返回，第 0 项固定是基础形态。
     */
    fun switchableFormsFor(species: EntityValue): List<SpeciesFormOption> {
        val family = formsFor(species)
            .filter { !isMegaSpeciesForm(it.species.showdownId) }
            .filter { !it.species.displayName.contains("雌性") && !it.species.displayName.contains("雄性") }
            .distinctBy { normalizeShowdownId(it.species.showdownId) }
        if (family.size < 2) return emptyList()
        val base = family.firstOrNull {
            normalizeShowdownId(it.species.showdownId) == normalizeShowdownId(species.showdownId)
        } ?: family.first()
        // 除了基础形态之外，必须还有「属性或种族值不同」的兄弟形态；都相同就是纯外观（彩粉蝶花纹之类）。
        val variants = family.filter { it.types != base.types || it.baseStats != base.baseStats }
        if (variants.isEmpty()) return emptyList()
        // 基础形态永远排第 0 项（玩家用它退回基础口径），其余按稳定顺序追加。
        return (listOf(base) + variants.filter {
            normalizeShowdownId(it.species.showdownId) != normalizeShowdownId(base.species.showdownId)
        }).distinctBy { normalizeShowdownId(it.species.showdownId) }
    }

    /** 从候选里挑一个：优先上次选过的形态，否则取第一个。 */
    fun pickMegaForm(species: EntityValue, preferredId: String?): EntityValue? {
        val options = megaFormsFor(species)
        if (options.isEmpty()) return null
        return options.firstOrNull { normalizeShowdownId(it.showdownId) == normalizeShowdownId(preferredId.orEmpty()) }
            ?: options.first()
    }

    /**
     * 这个 Mega 形态需要哪块进化石（道具表里的 showdownId）。
     * 数据里没有 direct 字段，只能按名字推：Charizard-Mega-X → Charizardite X、Absol-Mega-Z → Absolite Z、
     * Abomasnow-Mega → Abomasite（缩写）；对不上就返回 null。
     */
    fun megaStoneIdFor(mega: EntityValue): String? {
        val id = mega.showdownId
        val base = id.substringBefore("-Mega", id).ifBlank { id }
        val suffix = when {
            id.endsWith("-Mega-X", ignoreCase = true) -> "X"
            id.endsWith("-Mega-Y", ignoreCase = true) -> "Y"
            id.endsWith("-Mega-Z", ignoreCase = true) -> "Z"
            else -> ""
        }
        val itemSuffix = suffix.lowercase()
        val baseNorm = normalizeShowdownId(base)
        return itemCatalog.firstOrNull { item ->
            val norm = normalizeShowdownId(item.showdownId)
            if (!norm.endsWith("ite$itemSuffix")) return@firstOrNull false
            val stem = norm.removeSuffix(itemSuffix).removeSuffix("ite")
            stem.length >= 5 && (baseNorm.startsWith(stem) || stem.startsWith(baseNorm))
        }?.showdownId
    }

    /** 我方：按持有的进化石决定 Mega 形态（喷火龙 X/Y 靠道具区分），没道具/对不上就取第一个。 */
    fun pickMegaFormForOwn(species: EntityValue, item: EntityValue?): EntityValue? {
        val options = megaFormsFor(species)
        if (options.isEmpty()) return null
        val itemId = item?.showdownId
        if (itemId != null) {
            options.firstOrNull { megaStoneIdFor(it)?.equals(itemId, ignoreCase = true) == true }?.let { return it }
        }
        return pickMegaForm(species, null)
    }

    /**
     * 对手：只知道「用了普通 Mega / X / Y / Z」这一类别，用后缀去家族里找对应形态。
     * null 代表不 mega；找不到就按不 mega 算（静默）。
     */
    fun pickMegaFormForSuffix(species: EntityValue, suffix: String?): EntityValue? {
        if (suffix == null) return null
        val options = megaFormsFor(species)
        if (options.isEmpty()) return null
        val wanted = suffix.uppercase()
        return options.firstOrNull { megaFormSuffix(it.showdownId) == wanted }
    }

    /** "Charizard-Mega-X" → "X"，"Garchomp-Mega-Z" → "Z"，普通 Mega → ""。 */
    fun megaFormSuffix(showdownId: String): String = when {
        showdownId.endsWith("-Mega-X", ignoreCase = true) -> "X"
        showdownId.endsWith("-Mega-Y", ignoreCase = true) -> "Y"
        showdownId.endsWith("-Mega-Z", ignoreCase = true) -> "Z"
        else -> ""
    }

    fun typeMatchupsFor(species: EntityValue): Map<String, List<String>> =
        formBySpecies[normalizeShowdownId(species.showdownId)]?.typeMatchups.orEmpty()

    fun effectiveOwnPokemon(config: PokemonConfig, override: EntityValue?): PokemonConfig {
        val selected = override ?: config.species
        if (normalizeShowdownId(selected.showdownId) == normalizeShowdownId(config.species.showdownId)) return config
        val sourceForm = formBySpecies[normalizeShowdownId(config.species.showdownId)] ?: return config.copy(species = selected)
        val targetForm = formBySpecies[normalizeShowdownId(selected.showdownId)] ?: return config.copy(species = selected)
        return config.copy(
            species = targetForm.species,
            actualStats = transformActualStats(config.actualStats, sourceForm.baseStats, targetForm.baseStats),
            ability = targetForm.defaultAbility ?: config.ability,
        )
    }

    fun profilesFor(species: EntityValue): List<OpponentPreset> = orderOpponentProfiles(
        userPresets = sharedUserProfilesFor(species),
        generatedPresets = generatedProfiles(species),
        builtInPresets = presetsBySpecies[normalizeShowdownId(species.showdownId)].orEmpty(),
    )

    fun sharesOpponentConfigurationAcrossForms(
        currentSpecies: EntityValue,
        targetSpecies: EntityValue,
    ): Boolean {
        val currentForm = formBySpecies[normalizeShowdownId(currentSpecies.showdownId)] ?: return false
        val targetForm = formBySpecies[normalizeShowdownId(targetSpecies.showdownId)] ?: return false
        if (currentForm.familyId != targetForm.familyId) return false
        val sharedForms = userOpponentPresetSharingForms(
            selected = currentForm,
            family = formsByFamily[currentForm.familyId].orEmpty(),
        )
        return sharedForms.any {
            normalizeShowdownId(it.species.showdownId) == normalizeShowdownId(targetSpecies.showdownId)
        }
    }

    fun adaptManualOverrideForSharedForm(
        targetSpecies: EntityValue,
        targetBaseProfileId: String,
        override: OpponentManualOverride,
    ): OpponentManualOverride {
        val form = formBySpecies[normalizeShowdownId(targetSpecies.showdownId)]
        val targetAbilities = form?.let {
            (listOfNotNull(it.defaultAbility) + it.abilities)
                .distinctBy { ability -> normalizeShowdownId(ability.showdownId) }
        }.orEmpty()
        return adaptSharedOpponentManualOverride(
            override = override,
            targetBaseProfileId = targetBaseProfileId,
            targetAbilities = targetAbilities,
            targetDefaultAbility = form?.defaultAbility,
        )
    }

    fun saveUserPreset(
        species: EntityValue,
        name: String,
        current: OpponentPreset,
    ): OpponentPreset {
        val normalizedName = name.trim()
        require(normalizedName.isNotBlank()) { "请填写预设名称" }
        require(normalizedName.length <= 24) { "预设名称最多 24 个字符" }
        val points = sanitizedPoints(current.statPoints)
        val form = formBySpecies[normalizeShowdownId(species.showdownId)]
        val saved = current.copy(
            profileId = "user.${UUID.randomUUID()}",
            profileName = normalizedName,
            source = OpponentUserPresetStore.USER_PRESET_SOURCE,
            statPoints = points,
            actualStats = form?.let { calculateStats(it.baseStats, points, current.statAlignment) }
                ?: current.actualStats,
        )
        userPresetStore.save(species.showdownId, saved)
        return saved
    }

    fun userPresets(): List<UserOpponentPresetEntry> = userPresetStore.all().map { stored ->
        val species = speciesByShowdown[normalizeShowdownId(stored.speciesId)] ?: EntityValue(
            canonicalId = "species.${stored.speciesId}",
            showdownId = stored.speciesId,
            displayName = stored.speciesId,
            entityType = "species",
        )
        UserOpponentPresetEntry(species, stored.preset)
    }

    fun userPresetStorageProblem(): String? = userPresetStore.storageProblem()?.message

    fun preserveCorruptedUserPresetFileAndReset(): String =
        userPresetStore.preserveCorruptedFileAndReset().name

    fun updateUserPreset(
        species: EntityValue,
        preset: OpponentPreset,
    ): OpponentPreset {
        val points = sanitizedPoints(preset.statPoints)
        val form = formBySpecies[normalizeShowdownId(species.showdownId)]
        val updated = preset.copy(
            profileName = preset.profileName.trim(),
            source = OpponentUserPresetStore.USER_PRESET_SOURCE,
            statPoints = points,
            actualStats = form?.let { calculateStats(it.baseStats, points, preset.statAlignment) }
                ?: preset.actualStats,
        )
        userPresetStore.update(species.showdownId, updated)
        return updated
    }

    fun deleteUserPreset(profileId: String): Boolean {
        val deleted = userPresetStore.delete(profileId)
        if (deleted) clearBattleSessionPresetReferences(profileId)
        return deleted
    }

    fun abilitiesFor(species: EntityValue): List<EntityValue> {
        val form = formBySpecies[normalizeShowdownId(species.showdownId)] ?: return emptyList()
        return (listOfNotNull(form.defaultAbility) + form.abilities)
            .distinctBy { normalizeShowdownId(it.showdownId) }
    }

    fun movesFor(species: EntityValue, preferred: List<MoveValue> = emptyList()): List<MoveValue> =
        prioritizeLegalMoves(
            preferredMoves = preferred + profilesFor(species).flatMap(OpponentPreset::moves),
            legalMoves = formBySpecies[normalizeShowdownId(species.showdownId)]?.learnableMoves.orEmpty(),
        )

    fun configuredMoveOptionsFor(
        species: EntityValue,
        configuredMoves: List<MoveValue>,
    ): List<MoveValue> = configuredMoveOptions(configuredMoves, movesFor(species))

    fun moveTypeFor(move: MoveValue): String? = move.type
        ?: moveTypeByShowdown[normalizeShowdownId(move.entity.showdownId)]

    fun moveCategoryFor(move: MoveValue): String = move.category
        ?: moveCategoryByShowdown[normalizeShowdownId(move.entity.showdownId)]
        ?: "Status"

    fun typeDisplayName(type: String?): String = type
        ?.let { typeNameByShowdown[normalizeShowdownId(it)] ?: it }
        ?: "未知"

    fun formFor(species: EntityValue): SpeciesFormOption? =
        formBySpecies[normalizeShowdownId(species.showdownId)]

    /**
     * 选招页名牌上带 ♂/♀ 时，把物种换成对应形态并记下性别：
     * 超能妙喵、爱管侍、幽尾玄鱼这类雌雄是两条独立记录，♀ 必须落到「-F」，否则种族值和招式池都是雄性的。
     */
    fun speciesWithGender(species: EntityValue, rawLineText: String): EntityValue {
        val gender = detectGenderMark(rawLineText) ?: return species
        if (species.entityType != "species" || gender != "F") return species.copy(gender = gender)
        val female = speciesByShowdown[normalizeShowdownId("${species.showdownId}-F")]
            ?: return species.copy(gender = gender)
        return female.copy(gender = gender)
    }

    fun learnableMovesFor(species: EntityValue): List<MoveValue> =
        formBySpecies[normalizeShowdownId(species.showdownId)]?.learnableMoves.orEmpty()

    fun moveTypeLabel(move: MoveValue): String = moveTypeFor(move)
        ?.let { typeNameByShowdown[normalizeShowdownId(it)] ?: it }
        ?: "未知"

    fun movePriority(move: MoveValue): Int =
        movePriorityByShowdown[normalizeShowdownId(move.entity.showdownId)] ?: 0

    fun isSpeedLinePriorityMove(move: MoveValue): Boolean =
        movePriority(move) > 0 && !isProtectivePriorityMove(move.entity.showdownId)

    fun speedLinePriorityMovesFor(species: EntityValue, preferred: List<MoveValue> = emptyList()): List<MoveValue> =
        movesFor(species, preferred).filter(::isSpeedLinePriorityMove)

    fun possibleSpeedRangeFor(species: EntityValue): IntRange? {
        val baseSpeed = formBySpecies[normalizeShowdownId(species.showdownId)]
            ?.baseStats?.spe?.toIntOrNull() ?: return null
        val minimum = ((baseSpeed + 20) * 9) / 10
        val maximum = ((baseSpeed + 52) * 11) / 10
        return minimum..maximum
    }

    /** 基础速度（种族速度），用于 HUD 速度行按投入点数换算。 */
    fun baseSpeedFor(species: EntityValue): Int? =
        formBySpecies[normalizeShowdownId(species.showdownId)]?.baseStats?.spe?.toIntOrNull()

    /** 速度能力值：floor(性格修正 × (种族速度 + 投入点数 + 20))。 */
    fun speedStatFor(species: EntityValue, points: Int, natureBoost: Boolean): Int? =
        baseSpeedFor(species)?.let { base ->
            val multiplier = if (natureBoost) 1.1 else 1.0
            kotlin.math.floor(multiplier * (base + points.coerceIn(0, 32) + 20)).toInt()
        }

    fun recommendedProfile(species: EntityValue): OpponentPreset {
        val profiles = profilesFor(species)
        return profiles.firstOrNull { preset -> preset.moves.any { (it.basePower ?: 0) > 0 } }
            ?: profiles.first()
    }

    fun configFor(species: EntityValue, profile: OpponentPreset = recommendedProfile(species)): PokemonConfig {
        val form = formBySpecies[normalizeShowdownId(species.showdownId)]
        val actualStats = if (profile.actualStats.toJson().length() > 0) profile.actualStats
            else form?.let { calculateStats(it.baseStats, profile.statPoints, profile.statAlignment) } ?: StatFields()
        val legalMoves = movesFor(species, profile.moves)
        val moves = if (profile.moves.isEmpty()) {
            legalMoves.filter { (it.basePower ?: 0) > 0 }.take(4)
        } else {
            legalMoves.take(4)
        }
        return PokemonConfig(
            species = localizeSpecies(species),
            level = profile.level,
            actualStats = actualStats,
            statPoints = profile.statPoints,
            ability = profile.ability ?: abilitiesFor(species).firstOrNull(),
            item = profile.item,
            moves = moves,
            statAlignment = profile.statAlignment,
        )
    }

    fun effectivePreset(
        species: EntityValue,
        base: OpponentPreset,
        override: OpponentManualOverride?,
    ): OpponentPreset {
        if (override == null || override.baseProfileId != base.profileId) return base
        val points = sanitizedPoints(override.statPoints)
        val form = formBySpecies[normalizeShowdownId(species.showdownId)]
        val nature = override.statAlignment
        return base.copy(
            profileId = "${base.profileId}.manual",
            profileName = "自定义配置（基于 ${base.profileName}）",
            source = "MANUAL_CURRENT",
            statPoints = points,
            actualStats = form?.let { calculateStats(it.baseStats, points, nature) } ?: base.actualStats,
            statAlignment = nature,
            ability = override.ability,
            item = if (override.itemOverrideEnabled) override.item else base.item,
        )
    }

    private fun generatedProfiles(species: EntityValue) = listOf(
        generated(species, "generated.default", "无加点", StatFields()),
        generated(species, "generated.physical-bulk", "偏物耐", StatFields(hp = "32", def = "32")),
        generated(species, "generated.special-bulk", "偏特耐", StatFields(hp = "32", spd = "32")),
        generated(species, "generated.physical-offense", "物攻与速度", StatFields(atk = "32", spe = "32")),
        generated(species, "generated.special-offense", "特攻与速度", StatFields(spa = "32", spe = "32")),
    )

    private fun sharedUserProfilesFor(species: EntityValue): List<OpponentPreset> {
        val targetForm = formBySpecies[normalizeShowdownId(species.showdownId)]
            ?: return userPresetStore.profilesFor(species.showdownId)
        val sharedForms = userOpponentPresetSharingForms(
            selected = targetForm,
            family = formsByFamily[targetForm.familyId].orEmpty(),
        )
        val targetAbilities = (listOfNotNull(targetForm.defaultAbility) + targetForm.abilities)
            .distinctBy { normalizeShowdownId(it.showdownId) }
        return userPresetStore.entriesFor(sharedForms.map { it.species.showdownId }).map { stored ->
            if (normalizeShowdownId(stored.speciesId) == normalizeShowdownId(species.showdownId)) {
                stored.preset
            } else {
                val points = sanitizedPoints(stored.preset.statPoints)
                adaptSharedUserOpponentPreset(
                    preset = stored.preset,
                    targetActualStats = calculateStats(targetForm.baseStats, points, stored.preset.statAlignment),
                    targetAbilities = targetAbilities,
                    targetDefaultAbility = targetForm.defaultAbility,
                )
            }
        }
    }

    private fun generated(species: EntityValue, id: String, name: String, points: StatFields) = OpponentPreset(
        profileId = id,
        profileName = name,
        source = "GENERATED_TEMPLATE",
        level = 50,
        statPoints = points,
        actualStats = formBySpecies[normalizeShowdownId(species.showdownId)]?.baseStats
            ?.let { calculateStats(it, points, null) } ?: StatFields(),
        statAlignment = null,
        ability = null,
        item = null,
        moves = emptyList(),
    )

    private fun parsePreset(json: JSONObject) = OpponentPreset(
        profileId = json.getString("profileId"),
        profileName = "常用配置：${json.getString("profileName")}",
        source = json.optString("source", "OPEN_SOURCE_PRESET"),
        level = json.optInt("level", 50),
        statPoints = json.optJSONObject("statPoints").toStatFields(),
        actualStats = json.optJSONObject("actualStats").toStatFields(),
        statAlignment = json.optJSONObject("statAlignment")?.toEntityValue(),
        ability = json.optJSONObject("ability")?.toEntityValue(),
        item = json.optJSONObject("item")?.toEntityValue(),
        moves = json.optJSONArray("moves").toObjects().mapNotNull(::parseMove),
    )

    private fun parseMove(json: JSONObject): MoveValue? = json.optJSONObject("move")?.let {
        val entity = it.toEntityValue()
        val key = normalizeShowdownId(entity.showdownId)
        MoveValue(
            entity = entity,
            basePower = json.optInt("basePower").takeIf { value -> value > 0 },
            type = json.optString("type").takeIf(String::isNotBlank) ?: moveTypeByShowdown[key],
            category = json.optString("category").takeIf(String::isNotBlank) ?: moveCategoryByShowdown[key],
        )
    }

    private fun transformActualStats(actual: StatFields, sourceBase: StatFields, targetBase: StatFields): StatFields {
        val actualValues = actual.asMap().mapValues { it.value.toIntOrNull() }
        if (actualValues.values.any { it == null }) return actual
        val source = sourceBase.asMap().mapValues { it.value.toIntOrNull() ?: return actual }
        val target = targetBase.asMap().mapValues { it.value.toIntOrNull() ?: return actual }
        val natureCandidates = listOf(null to null) + NON_HP_STATS.flatMap { plus ->
            NON_HP_STATS.filter { it != plus }.map { minus -> plus to minus }
        }
        val best = natureCandidates.minByOrNull { (plus, minus) ->
            STATS.sumOf { stat ->
                val expected = actualValues.getValue(stat)!!
                (0..32).minOf { points -> kotlin.math.abs(championsStat(stat, source.getValue(stat), points, plus, minus) - expected) }
            }
        } ?: (null to null)
        val points = STATS.associateWith { stat ->
            val expected = actualValues.getValue(stat)!!
            (0..32).minByOrNull { value ->
                kotlin.math.abs(championsStat(stat, source.getValue(stat), value, best.first, best.second) - expected)
            } ?: 0
        }
        return StatFields.fromMap(STATS.associateWith { stat ->
            championsStat(stat, target.getValue(stat), points.getValue(stat), best.first, best.second).toString()
        })
    }

    /** 按种族值 + 加点 + 性格推算实际能力值，用于计算器输入框的即时联动。 */
    fun statsFor(species: EntityValue, points: StatFields, nature: EntityValue?): StatFields {
        val form = formBySpecies[normalizeShowdownId(species.showdownId)] ?: return StatFields()
        return calculateStats(form.baseStats, sanitizedPoints(points), nature)
    }

    /** 按种族值 + 加点 + 单一性格系数（0.9 / 1.0 / 1.1）推算实际能力值。 */
    fun statsWithNatureMultiplier(
        species: EntityValue,
        points: StatFields,
        stat: String,
        multiplier: Double,
    ): StatFields {
        val form = formBySpecies[normalizeShowdownId(species.showdownId)] ?: return StatFields()
        val bases = form.baseStats.asMap()
        val pointValues = sanitizedPoints(points).asMap()
        val plus = stat.takeIf { multiplier > 1.0 }
        val minus = stat.takeIf { multiplier < 1.0 }
        return StatFields.fromMap(STATS.associateWith { key ->
            championsStat(
                key,
                bases[key]?.toIntOrNull() ?: 0,
                pointValues[key]?.toIntOrNull() ?: 0,
                plus,
                minus,
            ).toString()
        })
    }

    /** 同时给多项能力套性格系数：陀螺球既要攻击项性格、也要速度性格。 */
    fun statsWithNatureMultipliers(
        species: EntityValue,
        points: StatFields,
        multipliers: Map<String, Double>,
    ): StatFields {
        val form = formBySpecies[normalizeShowdownId(species.showdownId)] ?: return StatFields()
        val bases = form.baseStats.asMap()
        val pointValues = sanitizedPoints(points).asMap()
        return StatFields.fromMap(STATS.associateWith { key ->
            val base = bases[key]?.toIntOrNull() ?: 0
            val value = pointValues[key]?.toIntOrNull() ?: 0
            if (key == "hp") {
                (if (base == 1) 1 else base + value + 75).toString()
            } else {
                val multiplier = multipliers[key] ?: 1.0
                kotlin.math.floor(multiplier * (base + value + 20)).toInt().toString()
            }
        })
    }

    private fun calculateStats(base: StatFields, points: StatFields, nature: EntityValue?): StatFields {        val bases = base.asMap()
        val pointValues = points.asMap()
        val natureOption = natures.firstOrNull {
            normalizeShowdownId(it.entity.showdownId) == normalizeShowdownId(nature?.showdownId.orEmpty())
        }
        val plus = natureOption?.plus?.takeUnless { it == natureOption.minus }
        val minus = natureOption?.minus?.takeUnless { it == natureOption.plus }
        return StatFields.fromMap(STATS.associateWith { stat ->
            championsStat(stat, bases[stat]?.toIntOrNull() ?: 0, pointValues[stat]?.toIntOrNull() ?: 0, plus, minus).toString()
        })
    }

    private fun sanitizedPoints(points: StatFields) = StatFields.fromMap(points.asMap().mapValues { (_, value) ->
        (value.toIntOrNull() ?: 0).coerceIn(0, 32).toString()
    })

    private fun clearBattleSessionPresetReferences(profileId: String) {
        runCatching {
            val sessions = BattleSessionRepository(context)
            val session = sessions.loadSession() ?: return
            sessions.save(session.copy(
                calculation = removeOpponentPresetReferences(session.calculation, profileId),
            ))
        }
    }

    private fun championsStat(stat: String, base: Int, points: Int, plus: String?, minus: String?): Int {
        if (stat == "hp") return if (base == 1) 1 else base + points + 75
        val multiplier = when (stat) { plus -> 1.1; minus -> 0.9; else -> 1.0 }
        return kotlin.math.floor(multiplier * (base + points + 20)).toInt()
    }

    private companion object {
        val STATS = listOf("hp", "atk", "def", "spa", "spd", "spe")
        val NON_HP_STATS = listOf("atk", "def", "spa", "spd", "spe")
    }
}

internal fun orderOpponentProfiles(
    userPresets: List<OpponentPreset>,
    generatedPresets: List<OpponentPreset>,
    builtInPresets: List<OpponentPreset>,
): List<OpponentPreset> = userPresets + generatedPresets + builtInPresets

internal fun selectAvailableOpponentPreset(
    profiles: List<OpponentPreset>,
    profileId: String?,
): OpponentPreset = profiles.firstOrNull { it.profileId == profileId } ?: profiles.first()

internal fun removeOpponentPresetReferences(
    state: BattleCalculationState,
    profileId: String,
): BattleCalculationState {
    val removedSlots = state.opponentPresetIds
        .filterValues { it == profileId }
        .keys
    return state.copy(
        selectedPresetId = state.selectedPresetId.takeUnless { it == profileId },
        opponentPresetIds = state.opponentPresetIds.filterValues { it != profileId },
        opponentManualOverrides = state.opponentManualOverrides.filterNot { (slot, override) ->
            slot in removedSlots || override.baseProfileId == profileId
        },
    )
}

internal data class ActiveBattlePokemonEffectSource(
    val ability: String,
    val item: String? = null,
)

internal data class ActiveBattleAbilityEffects(
    val neutralizingGas: Boolean,
    val fairyAura: Boolean,
    val darkAura: Boolean,
    val auraBreak: Boolean,
    val beadsOfRuin: Boolean,
    val swordOfRuin: Boolean,
    val tabletsOfRuin: Boolean,
    val vesselOfRuin: Boolean,
    val weatherSuppressed: Boolean,
    val damp: Boolean,
    val attackingBattery: Boolean,
    val attackingPowerSpot: Boolean,
    val attackingSteelySpirit: Boolean,
    val attackingFlowerGift: Boolean,
    val defendingFlowerGift: Boolean,
    val defendingFriendGuard: Boolean,
    val attackingPlusMinus: Boolean,
    val attackingUnnerve: Boolean,
    val defendingUnnerve: Boolean,
    val defendingPriorityProtection: Boolean,
    val electricMoveRedirected: Boolean,
    val waterMoveRedirected: Boolean,
)

private val neutralizingGasImmuneAbilityIds = setOf(
    "asoneglastrier",
    "asonespectrier",
    "battlebond",
    "comatose",
    "commander",
    "disguise",
    "gulpmissile",
    "hungerswitch",
    "iceface",
    "multitype",
    "neutralizinggas",
    "powerconstruct",
    "rkssystem",
    "schooling",
    "shieldsdown",
    "stancechange",
    "terashift",
    "terashell",
    "teraformzero",
    "zerotohero",
    "zenmode",
)

internal fun resolveActiveBattleAbilityEffects(
    battleType: String,
    calculationDirection: String,
    ownSlot: Int,
    opponentSlot: Int,
    activeOwnPokemon: Map<Int, ActiveBattlePokemonEffectSource>,
    activeOpponentPokemon: Map<Int, ActiveBattlePokemonEffectSource>,
): ActiveBattleAbilityEffects {
    fun Iterable<String>.hasAbility(showdownId: String): Boolean =
        any { normalizeShowdownId(it) == normalizeShowdownId(showdownId) }

    val allSources = activeOwnPokemon.values + activeOpponentPokemon.values
    val neutralizingGas = allSources.map { it.ability }.hasAbility("Neutralizing Gas")
    fun activeAbility(source: ActiveBattlePokemonEffectSource): String? {
        if (!neutralizingGas) return source.ability
        if (normalizeShowdownId(source.item.orEmpty()) == "abilityshield") return source.ability
        return source.ability.takeIf { normalizeShowdownId(it) in neutralizingGasImmuneAbilityIds }
    }
    fun effectiveAbilities(sources: Map<Int, ActiveBattlePokemonEffectSource>) = sources
        .mapNotNull { (slot, source) -> activeAbility(source)?.let { slot to it } }
        .toMap()

    val activeOwnAbilities = effectiveAbilities(activeOwnPokemon)
    val activeOpponentAbilities = effectiveAbilities(activeOpponentPokemon)
    val allActiveAbilities = activeOwnAbilities.values + activeOpponentAbilities.values
    val attackingAbilities: Map<Int, String>
    val defendingAbilities: Map<Int, String>
    val attackingSlot: Int
    val defendingSlot: Int
    if (calculationDirection == "OWN_TO_OPPONENT") {
        attackingAbilities = activeOwnAbilities
        defendingAbilities = activeOpponentAbilities
        attackingSlot = ownSlot
        defendingSlot = opponentSlot
    } else {
        attackingAbilities = activeOpponentAbilities
        defendingAbilities = activeOwnAbilities
        attackingSlot = opponentSlot
        defendingSlot = ownSlot
    }

    fun Map<Int, String>.partnerHas(selectedSlot: Int, showdownId: String): Boolean =
        battleType == "DOUBLE" && any { (slot, ability) ->
            slot != selectedSlot && normalizeShowdownId(ability) == normalizeShowdownId(showdownId)
        }

    val attackerAbility = attackingAbilities[attackingSlot]
    val attackingPlusMinus = when (normalizeShowdownId(attackerAbility.orEmpty())) {
        "plus" -> allActiveAbilities.hasAbility("Minus")
        "minus" -> allActiveAbilities.hasAbility("Plus")
        else -> false
    }
    val priorityProtectionAbilities = setOf("armortail", "dazzling", "queenlymajesty")
    return ActiveBattleAbilityEffects(
        neutralizingGas = neutralizingGas,
        fairyAura = allActiveAbilities.hasAbility("Fairy Aura"),
        darkAura = allActiveAbilities.hasAbility("Dark Aura"),
        auraBreak = allActiveAbilities.hasAbility("Aura Break"),
        beadsOfRuin = allActiveAbilities.hasAbility("Beads of Ruin"),
        swordOfRuin = allActiveAbilities.hasAbility("Sword of Ruin"),
        tabletsOfRuin = allActiveAbilities.hasAbility("Tablets of Ruin"),
        vesselOfRuin = allActiveAbilities.hasAbility("Vessel of Ruin"),
        weatherSuppressed = allActiveAbilities.hasAbility("Air Lock") ||
            allActiveAbilities.hasAbility("Cloud Nine"),
        damp = allActiveAbilities.hasAbility("Damp"),
        attackingBattery = attackingAbilities.partnerHas(attackingSlot, "Battery"),
        attackingPowerSpot = attackingAbilities.partnerHas(attackingSlot, "Power Spot"),
        attackingSteelySpirit = attackingAbilities.partnerHas(attackingSlot, "Steely Spirit"),
        attackingFlowerGift = attackingAbilities.partnerHas(attackingSlot, "Flower Gift"),
        defendingFlowerGift = defendingAbilities.partnerHas(defendingSlot, "Flower Gift"),
        defendingFriendGuard = defendingAbilities.partnerHas(defendingSlot, "Friend Guard"),
        attackingPlusMinus = attackingPlusMinus,
        attackingUnnerve = attackingAbilities.values.hasAbility("Unnerve"),
        defendingUnnerve = defendingAbilities.values.hasAbility("Unnerve"),
        defendingPriorityProtection = defendingAbilities.values.any {
            normalizeShowdownId(it) in priorityProtectionAbilities
        },
        electricMoveRedirected = defendingAbilities.partnerHas(defendingSlot, "Lightning Rod"),
        waterMoveRedirected = attackingAbilities.partnerHas(attackingSlot, "Storm Drain") ||
            defendingAbilities.partnerHas(defendingSlot, "Storm Drain"),
    )
}

internal fun activeBattleSlots(
    state: BattleCalculationState,
    teamSize: Int,
    ownSide: Boolean,
): List<Int> {
    if (teamSize <= 0) return emptyList()
    val selectedSlot = (if (ownSide) state.ownSlot else state.opponentSlot).coerceIn(0, teamSize - 1)
    if (state.battleType != "DOUBLE") return listOf(selectedSlot)
    val configuredSlots = if (ownSide) state.directHud.ownSlots else state.directHud.opponentSlots
    return includeBattleDirectHudSlot(configuredSlots, selectedSlot, teamSize).take(2).distinct()
}

private fun activeOwnPokemonEffects(
    state: BattleCalculationState,
    ownTeam: SavedTeam,
    presetRepository: OpponentPresetRepository,
): Map<Int, ActiveBattlePokemonEffectSource> = activeBattleSlots(
    state,
    ownTeam.pokemon.size,
    ownSide = true,
).mapNotNull { slot ->
    val pokemon = ownTeam.pokemon.getOrNull(slot) ?: return@mapNotNull null
    val effective = presetRepository.effectiveOwnPokemon(pokemon, state.ownFormOverrides[slot])
    effective.ability?.showdownId?.let { ability ->
        slot to ActiveBattlePokemonEffectSource(ability, effective.item?.showdownId)
    }
}.toMap()

private fun activeOpponentPokemonEffects(
    session: BattleSession,
    selectedPreset: OpponentPreset,
    presetRepository: OpponentPresetRepository,
): Map<Int, ActiveBattlePokemonEffectSource> {
    val state = session.calculation
    return activeBattleSlots(state, session.opponentTeam.size, ownSide = false).mapNotNull { slot ->
        val baseSpecies = session.opponentTeam.getOrNull(slot) ?: return@mapNotNull null
        val species = state.opponentFormOverrides[slot] ?: baseSpecies
        val effectivePreset = if (slot == state.opponentSlot) {
            selectedPreset
        } else {
            val profiles = presetRepository.profilesFor(species)
            val manualOverride = state.opponentManualOverrides[slot]
            val basePreset = profiles.firstOrNull { it.profileId == state.opponentPresetId(slot) }
                ?: profiles.firstOrNull { it.profileId == manualOverride?.baseProfileId }
                ?: profiles.first()
            presetRepository.effectivePreset(species, basePreset, manualOverride)
        }
        val ability = effectivePreset.ability
            ?: presetRepository.abilitiesFor(species).singleOrNull()
        ability?.showdownId?.let { abilityId ->
            slot to ActiveBattlePokemonEffectSource(abilityId, effectivePreset.item?.showdownId)
        }
    }.toMap()
}

fun buildBattleDamageRequest(
    session: BattleSession,
    ownTeam: SavedTeam,
    preset: OpponentPreset,
    legalMoves: List<MoveValue>,
    presetRepository: OpponentPresetRepository,
    allOwnMoves: Boolean = false,
    tierDefenderProfile: Boolean = false,
): String {
    val state = session.calculation
    val ownSlot = state.ownSlot.coerceIn(0, ownTeam.pokemon.lastIndex)
    val opponentSlot = state.opponentSlot.coerceIn(0, session.opponentTeam.lastIndex)
    val own = presetRepository.effectiveOwnPokemon(ownTeam.pokemon[ownSlot], state.ownFormOverrides[ownSlot])
    val opponent = state.opponentFormOverrides[opponentSlot] ?: session.opponentTeam[opponentSlot]
    val ownCondition = state.ownCondition(ownSlot)
    val opponentCondition = state.opponentCondition(opponentSlot)
    val activeAbilityEffects = resolveActiveBattleAbilityEffects(
        battleType = state.battleType,
        calculationDirection = state.direction,
        ownSlot = ownSlot,
        opponentSlot = opponentSlot,
        activeOwnPokemon = activeOwnPokemonEffects(state, ownTeam, presetRepository),
        activeOpponentPokemon = activeOpponentPokemonEffects(session, preset, presetRepository),
    )
    val ownBuild = PokemonEditorState.from(own).toBuildJson("OWN_BUILD").apply {
        if (ownCondition.stages.toJson().length() > 0) put("statStages", ownCondition.stages.toJson())
        if (ownCondition.burned) put("status", "brn")
        if (state.direction == "OWN_TO_OPPONENT" && activeAbilityEffects.attackingPlusMinus) {
            put("abilityOn", true)
        }
    }
    val opponentEntity = opponent.toJson()
    val battle = JSONObject().apply {
        put("battleType", state.battleType)
        put("weather", state.weather)
        put("terrain", state.terrain)
        put("isCritical", state.critical)
        put("isSpreadMove", state.battleType == "DOUBLE" && state.spread)
        put("isAuraBreak", activeAbilityEffects.auraBreak)
        put("isFairyAura", activeAbilityEffects.fairyAura)
        put("isDarkAura", activeAbilityEffects.darkAura)
        put("isWeatherSuppressed", activeAbilityEffects.weatherSuppressed)
        put("isNeutralizingGas", activeAbilityEffects.neutralizingGas)
        put("isDamp", activeAbilityEffects.damp)
        put("isElectricMoveRedirected", activeAbilityEffects.electricMoveRedirected)
        put("isWaterMoveRedirected", activeAbilityEffects.waterMoveRedirected)
        put("ruinAbilities", JSONObject().apply {
            put("beadsOfRuin", activeAbilityEffects.beadsOfRuin)
            put("swordOfRuin", activeAbilityEffects.swordOfRuin)
            put("tabletsOfRuin", activeAbilityEffects.tabletsOfRuin)
            put("vesselOfRuin", activeAbilityEffects.vesselOfRuin)
        })
    }
    return JSONObject().apply {
        put("requestId", "android-battle-${System.currentTimeMillis()}")
        put("calculationDirection", state.direction)
        put("calculationMode", "TEMPLATE")
        put("battle", battle)
        if (state.direction == "OWN_TO_OPPONENT") {
            put("attackerSide", "OWN")
            put("defenderSide", "OPPONENT")
            put("attacker", ownBuild)
            put("defenderIdentity", JSONObject().put("species", opponentEntity))
            put("defenderProfileSet", if (tierDefenderProfile) {
                // 对手的「能力等级」按承受那一项传进四个档位（物攻招吃防御、特攻招吃特防）。
                tierDefenderProfileSet(opponentEntity, opponentCondition.stages.toJson())
            } else {
                JSONObject().apply {
                    put("defenderSpecies", opponentEntity)
                    put("selectedProfileId", preset.profileId)
                    put("profiles", JSONArray().put(preset.toProfileJson(opponentCondition.stages, opponentCondition.burned)))
                }
            })
            put("moveSelection", JSONObject().apply {
                put("mode", if (allOwnMoves) "ALL_ATTACKER_MOVES" else "ONE_MOVE")
                if (!allOwnMoves) state.selectedMoveId?.let { put("moveId", it) }
            })
            battle.put("attackerSideConditions", JSONObject().apply {
                put("helpingHand", state.battleType == "DOUBLE" && state.helpingHand)
                put("battery", activeAbilityEffects.attackingBattery)
                put("powerSpot", activeAbilityEffects.attackingPowerSpot)
                put("steelySpirit", activeAbilityEffects.attackingSteelySpirit)
                put("flowerGift", activeAbilityEffects.attackingFlowerGift)
                put("unnerve", activeAbilityEffects.attackingUnnerve)
            })
            battle.put("defenderSideConditions", JSONObject().apply {
                put("reflect", state.opponentReflect)
                put("lightScreen", state.opponentLightScreen)
                put("auroraVeil", state.opponentAuroraVeil)
                put("protected", state.opponentProtected)
                put("flowerGift", activeAbilityEffects.defendingFlowerGift)
                put("friendGuard", activeAbilityEffects.defendingFriendGuard)
                put("unnerve", activeAbilityEffects.defendingUnnerve)
                put("priorityProtection", activeAbilityEffects.defendingPriorityProtection)
            })
        } else {
            put("attackerSide", "OPPONENT")
            put("defenderSide", "OWN")
            put("attackerIdentity", JSONObject().put("species", opponentEntity))
            put("attackerProfileSet", JSONObject().apply {
                put("attackerSpecies", opponentEntity)
                put("selectedProfileId", preset.profileId)
                put("profiles", JSONArray().put(
                    preset.toProfileJson(opponentCondition.stages, opponentCondition.burned).apply {
                        if (activeAbilityEffects.attackingPlusMinus) put("abilityOn", true)
                    },
                ))
            })
            put("attackerLegalMovePool", JSONObject().apply {
                put("species", opponentEntity)
                put("rulesetVersion", presetRepository.legalMovePoolVersion)
                put("source", presetRepository.legalMovePoolSource)
                presetRepository.legalMovePoolDataDate?.let { put("dataDate", it) }
                put("learnableMoves", JSONArray().apply { legalMoves.forEach { put(it.entity.toJson()) } })
            })
            put("defender", ownBuild)
            put("moveSelection", JSONObject().apply {
                put("mode", "ONE_MOVE")
                state.selectedMoveId?.let { put("moveId", it) }
                put("source", "OPPONENT_LEGAL_MOVE_POOL")
                put("legalMovePoolVersion", presetRepository.legalMovePoolVersion)
            })
            battle.put("attackerSideConditions", JSONObject().apply {
                put("helpingHand", state.battleType == "DOUBLE" && state.helpingHand)
                put("battery", activeAbilityEffects.attackingBattery)
                put("powerSpot", activeAbilityEffects.attackingPowerSpot)
                put("steelySpirit", activeAbilityEffects.attackingSteelySpirit)
                put("flowerGift", activeAbilityEffects.attackingFlowerGift)
                put("unnerve", activeAbilityEffects.attackingUnnerve)
            })
            battle.put("defenderSideConditions", JSONObject().apply {
                put("reflect", state.ownReflect)
                put("lightScreen", state.ownLightScreen)
                put("auroraVeil", state.ownAuroraVeil)
                put("protected", state.ownProtected)
                put("flowerGift", activeAbilityEffects.defendingFlowerGift)
                put("friendGuard", activeAbilityEffects.defendingFriendGuard)
                put("unnerve", activeAbilityEffects.defendingUnnerve)
                put("priorityProtection", activeAbilityEffects.defendingPriorityProtection)
            })
        }
    }.toString()
}

internal fun EntityValue.toJson() = JSONObject().apply {
    put("entityType", entityType.lowercase())
    put("canonicalId", canonicalId)
    put("showdownId", engineEntityId(entityType, showdownId))
    put("displayName", displayName)
    gender?.let { put("gender", it) }
    put("source", "user")
}

private fun JSONObject.toEntityValue(): EntityValue {
    val localizedName = optJSONObject("localizedNames")
        ?.optJSONArray("zh-Hans")
        ?.optString(0)
        ?.takeIf(String::isNotBlank)
    return EntityValue(
        canonicalId = getString("canonicalId"),
        showdownId = getString("showdownId"),
        displayName = optString("displayName").takeIf(String::isNotBlank)
            ?: localizedName
            ?: getString("showdownId"),
        entityType = optString("entityType", "species").lowercase(),
        gender = optString("gender").takeIf(String::isNotBlank),
    )
}

private fun JSONObject?.toStatFields(): StatFields {
    fun value(key: String) = if (this?.has(key) == true) optInt(key).toString() else ""
    return StatFields(value("hp"), value("atk"), value("def"), value("spa"), value("spd"), value("spe"))
}

private fun Map<Int, EntityValue>.toJson() = JSONObject().apply {
    this@toJson.forEach { (slot, entity) -> put(slot.toString(), entity.toJson()) }
}

private fun Map<Int, String>.toStringMapJson() = JSONObject().apply {
    this@toStringMapJson.forEach { (slot, value) ->
        if (value.isNotBlank()) put(slot.toString(), value)
    }
}

private fun JSONObject?.toStringMap(): Map<Int, String> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        val value = optString(key).takeIf(String::isNotBlank) ?: return@mapNotNull null
        key.toIntOrNull()?.let { slot -> slot to value }
    }.toMap()
}

private fun JSONObject?.toEntityOverrides(): Map<Int, EntityValue> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        key.toIntOrNull()?.let { slot -> optJSONObject(key)?.let { slot to it.toEntityValue() } }
    }.toMap()
}

private fun Map<Int, OpponentManualOverride>.toManualOverridesJson() = JSONObject().apply {
    this@toManualOverridesJson.forEach { (slot, override) -> put(slot.toString(), override.toJson()) }
}

private fun Map<Int, SpeedPokemonModifiers>.toSpeedModifiersJson() = JSONObject().apply {
    forEach { (slot, modifiers) -> put(slot.toString(), modifiers.toJson()) }
}

private fun BattlePokemonCondition.isDefault(): Boolean = !burned && stages == BattleStatStages()

private fun Map<Int, BattlePokemonCondition>.withCondition(
    slot: Int,
    condition: BattlePokemonCondition,
): Map<Int, BattlePokemonCondition> = toMutableMap().apply {
    if (condition.isDefault()) remove(slot) else put(slot, condition)
}

private fun Map<Int, BattlePokemonCondition>.toConditionsJson() = JSONObject().apply {
    this@toConditionsJson.forEach { (slot, condition) -> put(slot.toString(), condition.toJson()) }
}

private fun JSONObject?.toConditions(): Map<Int, BattlePokemonCondition> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        key.toIntOrNull()?.let { slot ->
            optJSONObject(key)?.let(BattlePokemonCondition::fromJson)?.takeUnless { it.isDefault() }?.let { slot to it }
        }
    }.toMap()
}

private fun JSONObject?.toSpeedModifiers(): Map<Int, SpeedPokemonModifiers> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        key.toIntOrNull()?.let { slot -> slot to SpeedPokemonModifiers.fromJson(getJSONObject(key)) }
    }.toMap()
}

private fun JSONObject?.toManualOverrides(): Map<Int, OpponentManualOverride> {
    if (this == null) return emptyMap()
    return keys().asSequence().mapNotNull { key ->
        key.toIntOrNull()?.let { slot -> optJSONObject(key)?.let { slot to OpponentManualOverride.fromJson(it) } }
    }.toMap()
}

private fun JSONArray?.toObjects(): List<JSONObject> = if (this == null) emptyList() else
    (0 until length()).mapNotNull(::optJSONObject)

private fun JSONArray?.toStrings(): List<String> = if (this == null) emptyList() else
    (0 until length()).mapNotNull { index -> optString(index).takeIf(String::isNotBlank) }

private fun JSONObject?.toStringLists(): Map<String, List<String>> {
    if (this == null) return emptyMap()
    return keys().asSequence().associateWith { key -> optJSONArray(key).toStrings() }
}

/**
 * 规范化 showdownId：小写 + 只保留 a-z0-9（"Trick Room" → "trickroom"）。
 * 用逐字符过滤而不是 Regex：这个方法在学会表遍历里会被调用上万次，
 * 原来每次 new 一个 Regex 会白烧上百毫秒（图鉴进页 205ms 的主因）。
 */
internal fun normalizeShowdownId(value: String): String {
    val builder = StringBuilder(value.length)
    value.forEach { ch ->
        val lower = ch.lowercaseChar()
        if (lower in 'a'..'z' || lower in '0'..'9') builder.append(lower)
    }
    return builder.toString()
}

/**
 * 引擎招式表里会「换一项能力值来结算」的招式，App 侧要跟着换标签、换加点项、换能力等级、
 * 以及换对手的三档档位。引擎自己已经按 override*Stat 算，所以这里只负责 UI 与输入口径。
 */
internal fun moveUsesAttackerDefense(moveId: String): Boolean =
    normalizeShowdownId(moveId) == "bodypress"

/** 特殊招但打对手「防御」：精神冲击 / 精神击破 / 神秘之剑。 */
internal fun moveUsesDefenderDefense(moveId: String): Boolean =
    normalizeShowdownId(moveId) in DEFENDER_DEF_MOVES

/** 欺诈：拿对手的「攻击」当攻击力，攻击方自己的攻击加点与等级都不参与。 */
internal fun moveUsesDefenderAttack(moveId: String): Boolean =
    normalizeShowdownId(moveId) == "foulplay"

/** 威力取决于双方速度：电球 / 陀螺球，界面要把双方速度点数与速度性格都拿出来。 */
internal fun moveNeedsBothSpeeds(moveId: String): Boolean =
    normalizeShowdownId(moveId) in setOf("electroball", "gyroball")

/** 威力按「能力上升次数」放大：辅助力量 / 嚣张。 */
internal fun moveUsesBoostCount(moveId: String): Boolean =
    normalizeShowdownId(moveId) in setOf("storedpower", "powertrip")

internal fun storedPowerBasePower(boostCount: Int): Int = 20 + 20 * boostCount.coerceAtLeast(0)

private val MULTI_HIT_VARIABLE_MOVES = setOf(    "barrage", "cometpunch", "doubleslap", "furyattack", "furyswipes",
    "pinmissile", "spikecannon", "bonerush", "armthrust", "bulletseed",
    "iciclespear", "rockblast", "tailslap", "watershuriken", "scaleshot",
)

private val MULTI_HIT_FIXED_MOVES = mapOf(
    "doublekick" to 2, "bonemerang" to 2, "twineedle" to 2, "doublehit" to 2,
    "geargrind" to 2, "dualchop" to 2, "dragondarts" to 2, "dualwingbeat" to 2,
    "doubleironbash" to 2, "tachyoncutter" to 2,
    "surgingstrikes" to 3, "tripleaxel" to 3, "triplekick" to 3,
    "populationbomb" to 10,
)

/**
 * 多段招式的段数区间；不是多段招式返回 null。
 * 连续攻击（Skill Link）会把 2~5 段固定成 5 段，引擎自己也是这么处理的。
 */
internal fun multiHitRange(moveId: String, abilityId: String?): IntRange? {
    val id = normalizeShowdownId(moveId)
    if (id in MULTI_HIT_VARIABLE_MOVES) {
        return if (normalizeShowdownId(abilityId.orEmpty()) == "skilllink") 5..5 else 2..5
    }
    val fixed = MULTI_HIT_FIXED_MOVES[id] ?: return null
    return fixed..fixed
}

/** 威力随「我方剩余 HP」变化的招式：喷火 / 喷水 / 巨龙威能 / 抓狂 / 起死回生。 */
internal fun moveUsesAttackerHp(moveId: String): Boolean =
    normalizeShowdownId(moveId) in setOf(
        "eruption", "waterspout", "dragonenergy", "flail", "reversal",
    )

/** 威力随「对方剩余 HP」变化的招式：紧压（Hard Press）。 */
internal fun moveUsesDefenderHp(moveId: String): Boolean =
    normalizeShowdownId(moveId) == "hardpress"

/** 与引擎同口径的威力换算，用于界面上的「剩余 HP% → 威力 N」提示。 */
internal fun hpDependentPower(moveId: String, hpPercent: Int): Int? {
    val id = normalizeShowdownId(moveId)
    val pct = hpPercent.coerceIn(1, 100)
    return when (id) {
        "eruption", "waterspout", "dragonenergy" -> (150 * pct) / 100
        "hardpress" -> pct.coerceAtLeast(1)
        "flail", "reversal" -> {
            val band = (48 * pct) / 100
            when {
                band <= 1 -> 200
                band <= 4 -> 150
                band <= 9 -> 100
                band <= 16 -> 80
                band <= 32 -> 40
                else -> 20
            }
        }
        else -> null
    }
}

/**
 * 特性自带的天气 / 场地：选中这类特性时计算器顶部自动带上对应条件。
 * 只覆盖「出场即开」的特性，受击触发类（沙穴、落雷等）不在此列。
 */
internal fun impliedWeatherForAbility(abilityShowdownId: String?): String? =
    when (normalizeShowdownId(abilityShowdownId.orEmpty())) {
        "drought", "orichalcumpulse" -> "Sun"
        "drizzle", "primordialsea" -> "Rain"
        "sandstream" -> "Sand"
        "snowwarning" -> "Snow"
        else -> null
    }

internal fun impliedTerrainForAbility(abilityShowdownId: String?): String? =
    when (normalizeShowdownId(abilityShowdownId.orEmpty())) {
        "electricsurge", "hadronengine" -> "Electric"
        "grassysurge" -> "Grassy"
        "mistysurge" -> "Misty"
        "psychicsurge" -> "Psychic"
        else -> null
    }

/**
 * 界面提示用的接地判定，口径同引擎：
 * 重力 / 黑色铁球一定接地；飞行系、浮游特性、气球不接地。
 * 只影响「状态加成」的文案，实际计算仍由引擎负责。
 */
internal fun isGroundedForHints(
    typeShowdownIds: List<String>,
    abilityShowdownId: String?,
    itemShowdownId: String?,
    gravity: Boolean,
): Boolean {
    if (gravity) return true
    val item = normalizeShowdownId(itemShowdownId.orEmpty())
    if (item == "ironball") return true
    if (item == "airballoon") return false
    if (normalizeShowdownId(abilityShowdownId.orEmpty()) == "levitate") return false
    return typeShowdownIds.none { normalizeShowdownId(it) == "flying" }
}



private val DEFENDER_DEF_MOVES = setOf("psyshock", "psystrike", "secretsword")

/** 对手三档包络里该取哪一档：吃防御的招取防御档，其余特殊招取特防档。 */
internal fun damageTierProfileId(moveId: String, moveCategory: String): String = when {
    moveUsesDefenderDefense(moveId) -> TIER_PROFILE_PHYSICAL
    moveCategory == "Special" -> TIER_PROFILE_SPECIAL
    else -> TIER_PROFILE_PHYSICAL
}

