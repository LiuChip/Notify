import com.android.build.api.artifact.SingleArtifact
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
}

// A separate unsigned APK for installations that predate Notify and have no reachable exporter.
// Never reuse Notify's signing configuration for the old application identity.
val legacyExport = providers.gradleProperty("legacyExport").orNull == "true"
val acceptanceTarget = providers.gradleProperty("acceptanceTarget").orNull

// Advance the batch once per development delivery. Rebuilding the same batch keeps the
// same version. Start a new release series at batch 1, independent of the legacy exporter.
val notifyMajor = 1
val notifyMinor = 1
val notifyBatch = 10
require(notifyMinor in 0..99 && notifyBatch in 1..999) { "Notify version components overlap" }

if (legacyExport) {
    require(acceptanceTarget == null) { "Legacy export and acceptance targets cannot be combined" }
    layout.buildDirectory.set(layout.projectDirectory.dir("build/legacy-export"))
    androidComponents.beforeVariants { variant ->
        if (variant.buildType != "release") variant.enable = false
    }
    tasks.matching { it.name == "bundleRelease" || it.name == "installRelease" }.configureEach {
        doFirst { error("The legacy exporter is for manual offline signing and APK installation only") }
    }
}

// ===== Release 签名配置 =====
// 从 local.properties 读取（该文件已 gitignore，不入库）。
// CI 环境没有该文件时 hasSigningConfig=false，构建照常进行（只是不生成签名包）。
val keystoreProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasSigningConfig = !legacyExport &&
    !keystoreProps.getProperty("RELEASE_KEY_ALIAS").isNullOrBlank() &&
    !keystoreProps.getProperty("RELEASE_STORE_FILE").isNullOrBlank() &&
    !keystoreProps.getProperty("RELEASE_STORE_PASSWORD").isNullOrBlank() &&
    !keystoreProps.getProperty("RELEASE_KEY_PASSWORD").isNullOrBlank()

val task33NativeLauncherSpike = providers.gradleProperty("task33NativeLauncherSpike").orNull == "true"
val task33CpythonSpike = providers.gradleProperty("task33CpythonSpike").orNull == "true"
val termuxPayload = providers.gradleProperty("termuxPayloadDir").orNull?.let { rootProject.file(it) }
val termuxAssets = layout.buildDirectory.dir("generated/termuxAssets")

if (termuxPayload != null) {
    require(!task33NativeLauncherSpike && !task33CpythonSpike) {
        "Build the packaged Termux runtime separately from the Task 33 probes"
    }
    val requiredFiles = listOf(
        "bootstrap-arm64-v8a.zip", "bootstrap-arm64-v8a.zip.sha256", "jniLibs/arm64-v8a/libpython3.so"
    )
    require(requiredFiles.all { termuxPayload.resolve(it).isFile }) {
        "Incomplete Termux payload in $termuxPayload; build and verify it before setting termuxPayloadDir"
    }
    val archive = termuxPayload.resolve(requiredFiles[0])
    val checksum = termuxPayload.resolve(requiredFiles[1])
    val stageTermuxAssets = tasks.register<Sync>("stageTermuxAssets") {
        from(termuxPayload) { include(requiredFiles.take(2)) }
        from(termuxPayload) { include("LICENSE-CPython.txt"); into("licenses") }
        into(termuxAssets)
        doFirst {
            require(archive.length() <= 128L * 1024 * 1024) { "Bootstrap archive exceeds size limit" }
            val record = checksum.inputStream().use { it.readNBytes(128).decodeToString() }
            val expected = Regex("([0-9a-f]{64}) [ *]bootstrap-arm64-v8a\\.zip\n?")
                .matchEntire(record)?.groupValues?.get(1)
            require(expected != null) { "Invalid bootstrap checksum manifest" }
            val hash = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            val actual = hash.digest().joinToString("") { "%02x".format(it) }
            require(actual == expected) { "Bootstrap archive SHA-256 mismatch" }
        }
    }
    tasks.named("preBuild").configure { dependsOn(stageTermuxAssets) }
}

android {
    if (legacyExport) {
        sourceSets.getByName("main") {
            manifest.srcFile("src/legacyExport/AndroidManifest.xml")
            kotlin.srcDir("src/legacyExport/java")
        }
    } else if (acceptanceTarget == "automation") {
        sourceSets.getByName("debug").kotlin.srcDir("src/legacyExport/java")
        sourceSets.getByName("androidTest").kotlin.srcDir("src/legacyExportAndroidTest/java")
    }
    sourceSets.getByName("main").assets.srcDir("src/main/python")
    sourceSets.getByName("debug").assets.srcDir("src/debug/python")
    if (termuxPayload != null) {
        sourceSets.getByName("main").assets.srcDir(termuxAssets.get().asFile)
        sourceSets.getByName("main").jniLibs.srcDir(termuxPayload.resolve("jniLibs"))
    }

    if (task33NativeLauncherSpike) {
        sourceSets.getByName("debug").jniLibs.srcDir(rootProject.file(".tooling/task33-native-launcher/jniLibs"))
        sourceSets.getByName("androidTest").java.srcDir(rootProject.file("tools/task33-native-launcher/androidTest"))
    }

    if (task33CpythonSpike) {
        val payload = rootProject.file(".tooling/task33-cpython-spike")
        sourceSets.getByName("debug").jniLibs.srcDir(payload.resolve("jniLibs"))
        sourceSets.getByName("debug").assets.srcDir(payload.resolve("assets"))
        sourceSets.getByName("androidTest").java.srcDir(rootProject.file("tools/task33-cpython-spike/androidTest"))
        sourceSets.getByName("androidTest").kotlin.srcDir(rootProject.file("tools/task33-cpython-spike/androidTest"))
    }

    namespace = "com.example.qqaihelper"
    buildFeatures { buildConfig = true }
    compileSdk {
        version = release(37)
    }
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.github.liuchip.notify"
        if (legacyExport) applicationId = "com.example.qqaihelper"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 26
        targetSdk = 37
        // Reserve two decimal digits for the series and three for the batch (1.1.9 = 101009).
        versionCode = if (legacyExport) 10 else notifyMajor * 100_000 + notifyMinor * 1_000 + notifyBatch
        versionName = if (legacyExport) "1.0" else "$notifyMajor.$notifyMinor.$notifyBatch"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // 本地模型插件仅提供 arm64-v8a 预编译库
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        // 仅当 local.properties 提供了完整签名信息时才创建（CI 无此文件则跳过）
        if (hasSigningConfig) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("RELEASE_STORE_FILE"))
                storePassword = keystoreProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = keystoreProps.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Instrumentation owns its database and may finish activities between tests.
            when (val target = acceptanceTarget) {
                null -> Unit
                "manual", "automation" -> {
                    applicationIdSuffix = if (target == "manual") ".acceptance" else ".automation"
                    manifestPlaceholders["appLabel"] = if (target == "manual") "Notify QA" else "Notify AUTOTEST"
                }
                else -> error("acceptanceTarget must be manual or automation")
            }
        }
        release {
            if (hasSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
            optimization {
                enable = false
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // 本地模型权重体积很大，禁止压缩打包（否则构建/运行都会出问题）
    androidResources {
        noCompress += listOf("mnn", "weight", "json", "txt", "bin")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

/** Measure final files, including any optional runtime or signing overhead. MB is decimal. */
abstract class VerifyReleaseSize : DefaultTask() {
    @get:InputFiles
    abstract val artifacts: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val limit = 100_000_000L
        val packages = artifacts.asFileTree.matching { include("**/*.apk", "**/*.aab") }.files
        check(packages.isNotEmpty()) { "Release artifact missing" }
        for (file in packages) {
            val bytes = file.length()
            logger.lifecycle("${file.name}: $bytes bytes (maximum $limit bytes)")
            check(bytes in 1..limit) { "${file.name} is empty or exceeds the 100 MB release limit" }
        }
    }
}

/** Verifies the real APK asset table, rather than inferring packaging from source paths. */
abstract class VerifyDocumentAssetsTask : DefaultTask() {
    @get:InputDirectory
    abstract val apkDirectory: DirectoryProperty

    @get:InputDirectory
    abstract val debugAssetToolsDirectory: DirectoryProperty

    @get:InputDirectory
    abstract val debugConverterDirectory: DirectoryProperty

    @get:InputDirectory
    abstract val mainConverterDirectory: DirectoryProperty

    @get:InputDirectory
    abstract val mainDocumentAssetsDirectory: DirectoryProperty

    @get:Input
    abstract val expectsDocumentFixtures: Property<Boolean>

    @TaskAction
    fun verify() {
        val mainConverters = listOf("pdf_to_markdown.py", "excel_to_markdown.py", "chat_python.py", "install_wheels.py")
        val debugConverters = listOf("docx_to_markdown.py")
        val documentAssets = listOf("python-dependencies.zip")
        val noticeAssets = listOf(
            "THIRD-PARTY-NOTICES.txt",
            "licenses/GPL-3.0.txt",
            "licenses/Apache-2.0.txt",
            "licenses/BSD-3-Clause.txt",
            "licenses/MNN-3.6.1-LICENSE.txt",
            "licenses/NanoHTTPD-2.3.1-LICENSE.md",
            "licenses/whisper.cpp-1.9.6-LICENSE.txt",
        )
        val fixtures = debugConverters + listOf("docx_health_sample.docx", "docx_expected.sha256")
        val organizerScripts = listOf(
            "organize_list_events.py", "organize_list_items.py", "organize_effective_items.py",
            "organize_similar_items.py", "organize_create_event.py", "organize_begin_transaction.py",
            "organize_rollback_transaction.py", "organize_stage_operation.py", "organize_commit.py",
            "organize_undo.py", "organize_apply_operations.py", "organize_commit_guard.py",
            "organize_refresh_event.py", "organize_reminder_outbox.py",
        )
        val apks = apkDirectory.get().asFile.walkTopDown().filter { it.isFile && it.extension == "apk" }.toList()
        require(apks.size == 1) { "Expected one APK, found ${apks.map { it.name }}" }
        val packagedApk = apks.single()
        ZipFile(packagedApk).use { archive ->
            val entryCounts = archive.entries().asSequence().filterNot { it.isDirectory }
                .groupingBy { it.name }.eachCount()
            fun assetEntry(name: String) = "assets/tools/$name"
            organizerScripts.forEach { name ->
                require(entryCounts[assetEntry(name)] == 1) {
                    "APK must contain exactly one ${assetEntry(name)}"
                }
            }
            mainConverters.forEach { name ->
                require(entryCounts[assetEntry(name)] == 1) { "APK must contain exactly one ${assetEntry(name)}" }
            }
            documentAssets.forEach { name ->
                require(entryCounts["assets/$name"] == 1) { "APK must contain exactly one assets/$name" }
            }
            noticeAssets.forEach { name ->
                val apkPath = "assets/$name"
                require(entryCounts[apkPath] == 1) { "APK must contain exactly one $apkPath" }
                val source = mainDocumentAssetsDirectory.get().asFile.resolve(name)
                require(source.isFile) { "Missing third-party notice: $source" }
                val packaged = archive.getInputStream(archive.getEntry(apkPath)).use { it.readBytes() }
                require(packaged.contentEquals(source.readBytes())) { "Packaged $apkPath differs from source" }
            }
            mainConverters.forEach { name ->
                val source = mainConverterDirectory.get().asFile.resolve(name)
                require(source.isFile) { "Missing production document converter: $source" }
                val packaged = archive.getInputStream(archive.getEntry(assetEntry(name))).use { it.readBytes() }
                require(packaged.contentEquals(source.readBytes())) { "Packaged ${assetEntry(name)} does not match $source" }
            }
            documentAssets.forEach { name ->
                val source = mainDocumentAssetsDirectory.get().asFile.resolve(name)
                require(source.isFile) { "Missing document dependency asset: $source" }
                val packaged = archive.getInputStream(archive.getEntry("assets/$name")).use { it.readBytes() }
                require(packaged.contentEquals(source.readBytes())) { "Packaged assets/$name does not match $source" }
            }
            fixtures.forEach { name ->
                val expectedCount = if (expectsDocumentFixtures.get()) 1 else 0
                val actualCount = entryCounts[assetEntry(name)] ?: 0
                require(actualCount == expectedCount) {
                    "APK ${assetEntry(name)} count=$actualCount, expected=$expectedCount"
                }
            }
            if (expectsDocumentFixtures.get()) {
                fixtures.forEach { name ->
                    val sourceDirectory = if (name in debugConverters) debugConverterDirectory.get().asFile
                    else debugAssetToolsDirectory.get().asFile
                    val sourceFile = sourceDirectory.resolve(name)
                    require(sourceFile.isFile) { "Missing debug document source asset: $sourceFile" }
                    val packaged = archive.getInputStream(archive.getEntry(assetEntry(name))).use { it.readBytes() }
                    require(packaged.contentEquals(sourceFile.readBytes())) {
                        "Packaged ${assetEntry(name)} does not match $sourceFile"
                    }
                }
            }
        }
        logger.lifecycle("${packagedApk.name}: document fixtures=${expectsDocumentFixtures.get()}, organizer runtime preserved")
    }
}

androidComponents.onVariants { variant ->
    if (variant.name == "release") {
        val apkSize = tasks.register<VerifyReleaseSize>("verifyReleaseApkSize") {
            artifacts.from(variant.artifacts.get(SingleArtifact.APK))
        }
        val bundleSize = tasks.register<VerifyReleaseSize>("verifyReleaseBundleSize") {
            artifacts.from(variant.artifacts.get(SingleArtifact.BUNDLE))
        }
        tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(apkSize) }
        tasks.matching { it.name == "bundleRelease" }.configureEach { finalizedBy(bundleSize) }
    }
    if (variant.name == "debug" || variant.name == "release") {
        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        val verification = tasks.register<VerifyDocumentAssetsTask>("verify${suffix}DocumentAssets") {
            apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
            debugAssetToolsDirectory.set(layout.projectDirectory.dir("src/debug/assets/tools"))
            debugConverterDirectory.set(layout.projectDirectory.dir("src/debug/python/tools"))
            mainConverterDirectory.set(layout.projectDirectory.dir("src/main/python/tools"))
            mainDocumentAssetsDirectory.set(layout.projectDirectory.dir("src/main/assets"))
            expectsDocumentFixtures.set(variant.name == "debug")
        }
        tasks.matching { it.name == "assemble$suffix" }.configureEach { dependsOn(verification) }
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // 本地模型插件（MNN 推理 + 模型资源 + 本地 OpenAI 兼容服务）
    implementation(project(":localllm"))
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    // 任务 9：OpenAiCompatibleClient 的 JVM 传输测试（无真网），版本与 OkHttp 4.12.0 对齐。
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation("androidx.work:work-testing:2.10.1")
    // WorkManager 的 ListenableFuture 在设备上由 concurrent-futures 提供；
    // instrumented 测试直接调用 .get() 需要该类在测试编译类路径上。
    androidTestImplementation("androidx.concurrent:concurrent-futures:1.1.0")
}
