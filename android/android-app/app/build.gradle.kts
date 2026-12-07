import groovy.json.JsonSlurper
import java.security.KeyStore
import java.security.MessageDigest
import org.gradle.api.tasks.Sync

val packageMetadataFile = rootProject.layout.projectDirectory.file("../package.json")
val packageMetadata = JsonSlurper().parseText(
    providers.fileContents(packageMetadataFile).asText.get(),
) as Map<*, *>
val appVersionName = packageMetadata["version"] as? String
    ?: error("package.json must define a string version")
val appVersionCode = (packageMetadata["androidVersionCode"] as? Number)?.toInt()
    ?: error("package.json must define a numeric androidVersionCode")
val releaseVariantFile = rootProject.layout.projectDirectory.file("../config/android-release-variant.txt")
val releaseVariant = providers.fileContents(releaseVariantFile).asText.get()
    .trim()
check(releaseVariant in setOf("standard", "replay")) {
    "config/android-release-variant.txt must be either standard or replay"
}
val teamCodeGuestUuid = providers.gradleProperty("teamCodeGuestUuid")
    .orElse(providers.environmentVariable("POKEMON_CHAMPIONS_TEAM_CODE_GUEST_UUID"))
    .orElse("6pRYms5COTckyNxTau6aKz4xDxBtHqEX1788532952")
    .get()
check(teamCodeGuestUuid.matches(Regex("[A-Za-z0-9]{42}"))) {
    "teamCodeGuestUuid must be the 42-character anonymous Pokemon Champions guest identity"
}
val teamCodeGuestUuidBuildConfigValue = teamCodeGuestUuid
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("\r", "\\r")
    .replace("\n", "\\n")

fun requiredSigningEnvironment(name: String): String? = System.getenv(name)?.takeIf(String::isNotBlank)

val stableSigningStorePath = requiredSigningEnvironment("POKEMON_CHAMPIONS_SIGNING_STORE_FILE")
val stableSigningStorePassword = requiredSigningEnvironment("POKEMON_CHAMPIONS_SIGNING_STORE_PASSWORD")
val stableSigningKeyAlias = requiredSigningEnvironment("POKEMON_CHAMPIONS_SIGNING_KEY_ALIAS")
val stableSigningKeyPassword = requiredSigningEnvironment("POKEMON_CHAMPIONS_SIGNING_KEY_PASSWORD")
val signingValues = listOf(
    stableSigningStorePath,
    stableSigningStorePassword,
    stableSigningKeyAlias,
    stableSigningKeyPassword,
)
val hasStableSigningConfiguration = signingValues.all { it != null }
check(signingValues.all { it == null } || hasStableSigningConfiguration) {
    "Release signing configuration is incomplete. Provision it with tools/android/provision-release-signing.ps1."
}
val stableSigningStore = stableSigningStorePath?.let(::file)
val expectedStableSignerSha256 = rootProject.file("../config/release-signing-certificate.sha256")
    .readText(Charsets.UTF_8).trim().uppercase()
val requestedReleaseBuild = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val hasStableSigningStore = stableSigningStore?.isFile == true

check(!requestedReleaseBuild || hasStableSigningStore) {
    "Stable Pokemon Champions signing key is required for release builds: ${stableSigningStore?.absolutePath ?: "not configured"}"
}

if (hasStableSigningConfiguration && hasStableSigningStore) {
    val stableSigningKeyStore = KeyStore.getInstance("PKCS12").apply {
        stableSigningStore!!.inputStream().use { load(it, stableSigningStorePassword!!.toCharArray()) }
    }
    val stableSigningCertificate = stableSigningKeyStore.getCertificate(stableSigningKeyAlias!!)
        ?: error("Signing alias '$stableSigningKeyAlias' is missing from ${stableSigningStore!!.absolutePath}")
    val stableSignerSha256 = MessageDigest.getInstance("SHA-256")
        .digest(stableSigningCertificate.encoded)
        .joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    check(stableSignerSha256 == expectedStableSignerSha256) {
        "Stable Pokemon Champions signing key fingerprint mismatch: $stableSignerSha256"
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val supportedAndroidAbis = listOf("arm64-v8a", "x86_64")
val requestedAndroidAbis = providers.gradleProperty("androidAbis").orNull
    ?.split(',')
    ?.map(String::trim)
    ?.filter(String::isNotEmpty)
    ?: supportedAndroidAbis
check(requestedAndroidAbis.isNotEmpty() && requestedAndroidAbis.all(supportedAndroidAbis::contains)) {
    "androidAbis must contain only: ${supportedAndroidAbis.joinToString()}"
}

android {
    namespace = "com.bark.championsassistant"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bark.championsassistant"
        minSdk = 33
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "RELEASE_VARIANT", "\"$releaseVariant\"")
        buildConfigField("String", "TEAM_CODE_GUEST_UUID", "\"$teamCodeGuestUuidBuildConfigValue\"")
    }

    val stableUpdateSigning = if (hasStableSigningConfiguration && hasStableSigningStore) {
        signingConfigs.create("stableUpdate") {
            storeFile = stableSigningStore
            storePassword = stableSigningStorePassword
            keyAlias = stableSigningKeyAlias
            keyPassword = stableSigningKeyPassword
        }
    } else {
        null
    }

    buildTypes {
        getByName("debug") {
            // 自用测试包：不加 .debug 后缀、不加 -debug 版本后缀，覆盖安装同一支应用。
            isMinifyEnabled = false
        }
        getByName("release") {
            stableUpdateSigning?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // 本项目没有引入 androidx.fragment（纯 Activity + Compose），但 activity 的这条检查
        // 仍会把 registerForActivityResult 判为「Fragment 版本过低」。只在 release 的
        // lintVital 里拦构建，属于误报，按规则名关掉，不影响其他检查。
        disable += "InvalidFragmentVersionForActivityResult"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    splits {
        abi {
            isEnable = true
            reset()
            if (requestedAndroidAbis == supportedAndroidAbis) {
                include("arm64-v8a", "x86_64")
            } else {
                include(*requestedAndroidAbis.toTypedArray())
            }
            isUniversalApk = false
        }
    }

    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.get().asFile.resolve("generated/recognitionAssets"))
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.get().asFile.resolve("generated/legalAssets"))
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.get().asFile.resolve("generated/releaseMetadata"))
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.get().asFile.resolve("generated/teamCodeAssets"))
}

val syncReleaseMetadata by tasks.registering(Sync::class) {
    from(rootProject.file("../config/android-release-variant.txt")) {
        rename { "release-variant.txt" }
    }
    into(layout.buildDirectory.dir("generated/releaseMetadata"))
}

val syncRecognitionAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../src/data/localization/zh-Hans.json"))
    from(rootProject.file("../src/data/recognition/team-preview.safe-zone-roi.zh-Hans.v2.json"))
    from(rootProject.file("../src/data/recognition/android/team-preview-templates-v2.bin"))
    from(rootProject.file("../src/data/recognition/android/team-preview-templates-v2.json"))
    into(layout.buildDirectory.dir("generated/recognitionAssets/recognition"))
}

val validateRecognitionFeaturePack by tasks.registering {
    val binaryFile = rootProject.file("../src/data/recognition/android/team-preview-templates-v2.bin")
    val metadataFile = rootProject.file("../src/data/recognition/android/team-preview-templates-v2.json")
    val roiFile = rootProject.file("../src/data/recognition/team-preview.safe-zone-roi.zh-Hans.v2.json")
    inputs.files(binaryFile, metadataFile, roiFile)
    doLast {
        fun sha256(file: java.io.File): String = MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        check(binaryFile.isFile && binaryFile.length() > 0) {
            "Required Android recognition feature pack is missing: ${binaryFile.absolutePath}"
        }
        check(metadataFile.isFile && metadataFile.length() > 0) {
            "Required Android recognition feature metadata is missing: ${metadataFile.absolutePath}"
        }
        val metadata = JsonSlurper().parse(metadataFile) as Map<*, *>
        check(metadata["binaryFormat"] == "PTVFEAT2") { "Unexpected recognition feature pack format" }
        val binary = metadata["binary"] as? Map<*, *> ?: error("Recognition metadata is missing binary details")
        val expectedBytes = (binary["bytes"] as? Number)?.toLong()
            ?: error("Recognition metadata is missing binary byte count")
        val expectedSha256 = binary["sha256"] as? String
            ?: error("Recognition metadata is missing binary SHA-256")
        check(binaryFile.length() == expectedBytes) {
            "Recognition feature pack size mismatch: expected $expectedBytes, found ${binaryFile.length()}"
        }
        check(sha256(binaryFile).equals(expectedSha256, ignoreCase = true)) {
            "Recognition feature pack SHA-256 does not match its metadata"
        }
        val roi = metadata["roi"] as? Map<*, *> ?: error("Recognition metadata is missing ROI details")
        val expectedRoiSha256 = roi["sha256"] as? String ?: error("Recognition metadata is missing ROI SHA-256")
        check(sha256(roiFile).equals(expectedRoiSha256, ignoreCase = true)) {
            "Recognition ROI SHA-256 does not match feature pack metadata"
        }
    }
}

syncRecognitionAssets.configure { dependsOn(validateRecognitionFeaturePack) }

val syncDamageAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../src/data/damage")) {
        include("champions-presets.json")
        include("champions-typechart.json")
        include("champions-ability-defense.json")
    }
    into(layout.buildDirectory.dir("generated/recognitionAssets/damage"))
}

/** 冠军百科数据（招式/特性/持有物描述 + 持有物图标），来自 gamewith 冠军工具离线页。 */
val syncCodexAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../src/data/codex")) {
        include("*.json")
        include("item-icons/*.png")
        include("type-icons/*.png")
        include("move-class/*.png")
    }
    into(layout.buildDirectory.dir("generated/recognitionAssets/codex"))
}

/** Champions 菜单图标（形态识别 / 图鉴用）：786 张 PNG + showdownId 索引。 */
val syncSpriteAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../src/data/pokemon-icons/champions-menu-sprites")) {
        include("*.png", "sprite-index.json")
    }
    into(layout.buildDirectory.dir("generated/recognitionAssets/sprites"))
}

val validateTeamCodeEntityMap by tasks.registering {
    val teamCodeEntityMapFile = rootProject.file(
        "../tools/team-code-resolver/data/champions-entity-map.v18.json",
    )
    inputs.file(teamCodeEntityMapFile)
    doLast {
        check(teamCodeEntityMapFile.isFile && teamCodeEntityMapFile.length() > 0) {
            "Required team-code entity map is missing: ${teamCodeEntityMapFile.absolutePath}"
        }
        val entityMap = JsonSlurper().parse(teamCodeEntityMapFile) as? Map<*, *>
            ?: error("Team-code entity map must be a JSON object")
        check(entityMap["schemaVersion"] == 1) { "Unexpected team-code entity-map schema" }
        check(entityMap["masterDataVersion"] == 18) { "Unexpected team-code master-data version" }
        check((entityMap["species"] as? Map<*, *>)?.size == 396) {
            "Team-code entity map must contain all 396 Champions species forms"
        }
        check((entityMap["moves"] as? Map<*, *>)?.isNotEmpty() == true) {
            "Team-code entity map has no moves"
        }
        check((entityMap["abilities"] as? Map<*, *>)?.isNotEmpty() == true) {
            "Team-code entity map has no abilities"
        }
        check((entityMap["items"] as? Map<*, *>)?.isNotEmpty() == true) {
            "Team-code entity map has no items"
        }
    }
}

val syncTeamCodeAssets by tasks.registering(Sync::class) {
    dependsOn(validateTeamCodeEntityMap)
    from(rootProject.file("../tools/team-code-resolver/data/champions-entity-map.v18.json"))
    into(layout.buildDirectory.dir("generated/teamCodeAssets/team-code"))
}

val syncLegalAssets by tasks.registering(Sync::class) {
    from(rootProject.file("../THIRD_PARTY_NOTICES.md")) {
        into("licenses")
    }
    from(rootProject.file("../third_party/licenses")) {
        include("*.txt")
        into("licenses")
    }
    from(rootProject.file("../src/data/localization/sources/42arch-pokemon-dataset-zh/LICENSE")) {
        rename { "42arch-pokemon-dataset-zh-MIT.txt" }
        into("licenses")
    }
    into(layout.buildDirectory.dir("generated/legalAssets"))
}

tasks.named("preBuild").configure {
    dependsOn(syncReleaseMetadata)
    dependsOn(syncRecognitionAssets)
    dependsOn(syncDamageAssets)
    dependsOn(syncSpriteAssets)
    dependsOn(syncCodexAssets)
    dependsOn(syncLegalAssets)
    dependsOn(syncTeamCodeAssets)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.03.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.window:window-java:1.5.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("org.opencv:opencv:4.13.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("com.google.android.play:integrity:1.6.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
