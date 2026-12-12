import java.util.Properties
import java.io.FileInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20"
    alias(libs.plugins.ksp)
    // Chaquopy 17.0.0: AGP 9.0-9.2 に対応した最初のバージョン (#1096)。
    // 16.1.0 は AGP 8.13 までしか対応しておらず、AGP 9.1 との組み合わせで
    // 「Unable to load class 'org.gradle.util.VersionNumber'」エラー
    // (Gradle 9.0 で当該クラスが削除されたことによる非互換) が発生するため必須の更新。
    id("com.chaquo.python") version "17.0.0"
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(FileInputStream(localPropertiesFile))
}

fun envOrLocal(key: String): String? =
    System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty(key)?.takeIf { it.isNotBlank() }

fun gitShortRevision(repository: File): String = runCatching {
    ProcessBuilder("git", "-C", repository.absolutePath, "rev-parse", "--short=12", "HEAD")
        .redirectErrorStream(true)
        .start()
        .let { process ->
            process.inputStream.bufferedReader().use { reader ->
                val revision = reader.readText().trim()
                check(process.waitFor() == 0 && revision.isNotEmpty())
                revision
            }
        }
}.getOrDefault("unknown")

val llamaCppVersion = gitShortRevision(rootProject.file("app/src/main/vendor/llama.cpp"))

val releaseStoreFilePath = envOrLocal("STORE_FILE")
val releaseStorePassword = envOrLocal("STORE_PASSWORD")
val releaseKeyAlias = envOrLocal("KEY_ALIAS")
val releaseKeyPassword = envOrLocal("KEY_PASSWORD")

// Sentry DSN はリポジトリにコミットしない。未設定ならテレメトリは全面的に無効化される
// (TelemetryGate 側で空文字を検知して初期化自体をスキップする)。
val sentryDsn = envOrLocal("SENTRY_DSN") ?: ""

val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    File(releaseStoreFilePath).exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.nezumi_ai"
    compileSdk = 37
    ndkVersion = "30.0.14904198"

    defaultConfig {
        applicationId = "com.nezumi_ai"
        minSdk = 30
        targetSdk = 37
        versionCode = 22
        versionName = "2.4.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        manifestPlaceholders["appAuthRedirectScheme"] = "nezumiai"

        // -----------------------------------------------------------------------
        // Safety Layer フラグ
        // 全層のセーフティガードを無効化する場合は下記の値を false に変更する。
        // Google Play 審査やデバッグ目的以外は必ず true のままにすること。
        //
        // SAFETY_PROMPT_FILTER_ENABLED  : 前段テキストガード (PromptFilter)
        // SAFETY_IMAGE_GUARD_ENABLED    : 後段画像ガード (ImageSafetyChecker / ONNX)
        // -----------------------------------------------------------------------


        val safetyPromptEnabled = true
        val safetyImageEnabled  = true


        buildConfigField(
            "boolean",
            "SAFETY_PROMPT_FILTER_ENABLED",
            "$safetyPromptEnabled"
        )

        buildConfigField(
            "boolean",
            "SAFETY_IMAGE_GUARD_ENABLED",
            "$safetyImageEnabled"
        )

        // appNameはビルド状態に依存させず固定（UIと安全機構を分離）
        if (safetyPromptEnabled && safetyImageEnabled) {
            manifestPlaceholders["appName"] = "ネズミAI"
        } else {
            manifestPlaceholders["appName"] = "ネズミAI Open"
        }

        // openビルド判定はビルド識別として扱う（安全フラグとは分離）
        if (!safetyPromptEnabled || !safetyImageEnabled) {
            applicationIdSuffix = ".open"
        }

        buildConfigField("String", "LITERTLM_VERSION", "\"0.19.0\"")
        buildConfigField("String", "LLAMACPP_VERSION", "\"$llamaCppVersion\"")

        // テレメトリ (Sentry) の DSN。空文字の場合、TelemetryGate は初期化を行わない。
        buildConfigField("String", "SENTRY_DSN", "\"$sentryDsn\"")

        ndk {
            abiFilters.add("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments.add("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
                // AGP は CMake の全 SHARED/MODULE を ninja に渡す。EXCLUDE_FROM_ALL
                // では止まらず、NDK clang が armv9.2 repack.cpp でクラッシュする。
                // armv8.6_1 (dotprod+i8mm) を上限にする。
                targets.addAll(
                    listOf(
                        "llama_bridge",
                        "llama",
                        "llama-common",
                        "mtmd",
                        "ggml",
                        "ggml-base",
                        "ggml-cpu-android_armv8.0_1",
                        "ggml-cpu-android_armv8.2_1",
                        "ggml-cpu-android_armv8.2_2",
                        "ggml-cpu-android_armv8.6_1",
                        "ggml-opencl",
                        "ggml-vulkan",
                        "ggml-rpc",
                        "cllayerinfo",
                    )
                )
            }
        }

        // ─────────────────────────────────────────────
        // Chaquopy (Python-on-Android) 用の ABI 設定は、
        // 上の ndk { abiFilters.add("arm64-v8a") } がそのまま適用される
        // （Chaquopy は独自の abiFilters を持たず、AGP の ndk.abiFilters を参照する）。
        // Python 本体の設定 (buildPython / pip) はトップレベルの
        // chaquopy { defaultConfig { ... } } ブロックで行う
        // （Kotlin DSL では android.defaultConfig.python{} という旧 Groovy 専用 DSL は
        // 使用できないため、必ずファイル末尾の独立した chaquopy{} ブロックを使うこと）。
        // ─────────────────────────────────────────────
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".devicetest"
            isMinifyEnabled = false
        }

        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                println("Release signing config not found. Building unsigned release APK.")
            }

            isMinifyEnabled = true
            isShrinkResources = true

            ndk {
                debugSymbolLevel = "NONE"
            }

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // cmake 出力と jniLibs コピーが両方乗ってもマージを止めない
            pickFirsts += "lib/arm64-v8a/libggml-*.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    testOptions {
        unitTests {
            // android.util.Log などのスタブが「not mocked」で例外を投げるのを防ぐ。
            isReturnDefaultValues = true
        }
    }

    buildFeatures {
        compose = true
        viewBinding = true
        buildConfig = true
        // GGUF / LiteRT-LM 推論エンジンのプロセス分離用に
        // IRemoteInferenceEngine 等の AIDL スタブを生成する。
        aidl = true
    }

    lint {
        baseline = file("lint-baseline.xml")
    }
}

// ggml の CPU バリアントは MODULE ライブラリなので、AGP が主 .so と一緒に
// パッケージしないことがある。cmake が書き出した libggml-*.so を jniLibs に載せる。
val ggmlJniOutputDir = objects.directoryProperty().apply {
    set(layout.buildDirectory.dir("generated/nezumiJni"))
}

fun org.gradle.api.tasks.Copy.flattenGgmlBackends() {
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.INCLUDE
    into(ggmlJniOutputDir.dir("arm64-v8a"))
    from(fileTree(projectDir.resolve(".cxx")) {
        include("**/nezumi-ggml-backends/libggml-*.so")
        exclude("**/libggml-cpu-android_armv9*.so")
    })
    eachFile {
        path = name
    }
    includeEmptyDirs = false
}

val syncGgmlBackendsDebug = tasks.register<Copy>("syncGgmlBackendsDebug") {
    flattenGgmlBackends()
    dependsOn(tasks.matching { it.name == "externalNativeBuildDebug" })
}

val syncGgmlBackendsRelease = tasks.register<Copy>("syncGgmlBackendsRelease") {
    flattenGgmlBackends()
    dependsOn(tasks.matching { it.name == "externalNativeBuildRelease" })
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(syncGgmlBackendsDebug) {
            ggmlJniOutputDir
        }
    }
    onVariants(selector().withBuildType("release")) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(syncGgmlBackendsRelease) {
            ggmlJniOutputDir
        }
    }
}

tasks.configureEach {
    when (name) {
        "mergeDebugJniLibFolders" -> dependsOn(syncGgmlBackendsDebug)
        "mergeReleaseJniLibFolders" -> dependsOn(syncGgmlBackendsRelease)
        "mergeDebugNativeLibs" -> dependsOn("syncGgmlBackendsDebug")
        "mergeReleaseNativeLibs" -> dependsOn("syncGgmlBackendsRelease")
    }
}

// ─────────────────────────────────────────────
// Chaquopy (Python-on-Android) 設定
// PDF/Word/Excel → Markdown 変換 (MarkItDown) を実行するために使用。
//
// 重要: Kotlin DSL (build.gradle.kts) では、android.defaultConfig.python{} という
// 旧 Groovy 専用 DSL は使えない。必ずこのファイル末尾に独立して置く
// トップレベルの chaquopy { defaultConfig { ... } } ブロック（新DSL）を使うこと。
// ABI の絞り込みは android.defaultConfig.ndk.abiFilters 側（上の android ブロック）で
// 行われており、Chaquopy はそれをそのまま参照するため、ここでの指定は不要。
// ─────────────────────────────────────────────
chaquopy {
    defaultConfig {
        // ランタイム Python バージョンを明示的に 3.13 に指定する。
        //
        // 理由:
        //   1. buildPython の自動検出は「アプリのランタイム Python と同じ
        //      メジャー.マイナーバージョン」のインタプリタしかビルドマシン上で
        //      受け付けない。デフォルトのランタイムは 3.10 だが、多くの開発機
        //      （特に最近セットアップした Windows 環境）には 3.10 系が無く、
        //      py ランチャーには最新の 3.13 系のみが入っていることが多い。
        //      version="3.13" にすることで、この不一致を解消する。
        //   2. Android 15 の 16KB ページサイズ要件に対応する上でも、
        //      Chaquopy 17.0.0 + Python 3.13 以降の組み合わせが推奨されている
        //      （3.12 以前のビルド済み .so は 16KB ページ非対応のものが多いため）。
        //
        // ビルドマシン側に Python 3.13 系が無い場合は、この値を実際にインストール
        // 済みのバージョン（例: "3.11", "3.12"）に合わせて変更するか、
        // buildPython() で絶対パスを指定すること。
        version = "3.13"
        buildPython(localProperties.getProperty("python.path") ?: "python")

        pip {
            // MarkItDown 本体（PDF/Word/Excel/PowerPoint/HTML等 → Markdown 変換）。
            // markitdown[pdf,docx,xlsx,pptx] は依存として pdfminer.six / python-docx /
            // openpyxl / python-pptx 等を自動的に引き込む。初回ビルドは pip 解決に
            // 数分かかることがある。
            // Chaquopy 17.0 は pip --only-binary を使うため、Android 向け wheel が
            // 存在しない純粋 Python 以外のパッケージは失敗し得る点に注意。
            install("markitdown[pdf,docx,xlsx,pptx]")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
    }
}

// Sherpa の JNI は VERS_1.28.2 版の OrtGetApiBase を要求するが、アプリは Java 用に
// onnxruntime-android 1.31.1 (VERS_1.31.1) を使うため、同名 libonnxruntime.so を共有すると
// "cannot locate symbol OrtGetApiBase" で dlopen に失敗する。Sherpa 同梱の ORT を
// 同じ長さの別 SONAME (libsherpa_ort1.so) に改名し、NEEDED も合わせて両者を共存させる。
val sherpaAarWithoutBundledOrt by tasks.registering {
    val inputAar = file("libs/sherpa-onnx-2.0.3.aar")
    val outputAar = layout.buildDirectory.file("generated/tts/sherpa-onnx-2.0.3-private-ort.aar")
    inputs.file(inputAar)
    outputs.file(outputAar)
    doLast {
        val oldName = "libonnxruntime.so".toByteArray(Charsets.US_ASCII)
        val newName = "libsherpa_ort1.so".toByteArray(Charsets.US_ASCII)
        require(oldName.size == newName.size)
        fun patch(bytes: ByteArray): ByteArray {
            val out = bytes.copyOf()
            var i = 0
            while (i <= out.size - oldName.size) {
                var match = true
                for (j in oldName.indices) {
                    if (out[i + j] != oldName[j]) { match = false; break }
                }
                if (match) {
                    newName.copyInto(out, i)
                    i += oldName.size
                } else {
                    i++
                }
            }
            return out
        }
        val dest = outputAar.get().asFile
        dest.parentFile.mkdirs()
        ZipFile(inputAar).use { zip ->
            ZipOutputStream(dest.outputStream().buffered()).use { zos ->
                for (entry in zip.entries()) {
                    val name = entry.name
                    val isNativeLib = name.startsWith("jni/") && name.endsWith(".so")
                    val outName = if (isNativeLib && name.endsWith("/libonnxruntime.so")) {
                        name.removeSuffix("libonnxruntime.so") + "libsherpa_ort1.so"
                    } else name
                    zos.putNextEntry(ZipEntry(outName))
                    if (!entry.isDirectory) {
                        val data = zip.getInputStream(entry).readBytes()
                        zos.write(if (isNativeLib) patch(data) else data)
                    }
                    zos.closeEntry()
                }
            }
        }
    }
}
val sherpaAarDependency = files(layout.buildDirectory.file("generated/tts/sherpa-onnx-2.0.3-private-ort.aar"))
    .builtBy(sherpaAarWithoutBundledOrt)

dependencies {
    // KMP 共有モジュール。プロンプト構築・パーサ系の純粋 Kotlin ロジックを
    // commonMain に移設した受け皿 (iOS 化の土台)。
    implementation(project(":shared"))

    implementation("androidx.core:core-ktx:1.19.0")

    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.webkit:webkit:1.17.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-text-android")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    implementation(libs.compose.richtext.commonmark)
    implementation(libs.compose.richtext.ui.material3)
    implementation("ru.noties:jlatexmath-android:0.2.0")
    // コードブロックのシンタックスハイライト (Highlight.js ベース, MIT)
    implementation("dev.hossain:compose-highlight:0.40.0")

    implementation("androidx.navigation:navigation-fragment-ktx:2.9.8")
    implementation("androidx.navigation:navigation-ui-ktx:2.10.0")

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.1")

    implementation("androidx.biometric:biometric:1.1.0")
    implementation("net.openid:appauth:0.11.1")

    implementation("io.coil-kt.coil3:coil-compose:3.4.0")
    implementation("io.coil-kt.coil3:coil-network-ktor3:3.4.0")
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)

    // クラウドプロバイダ用 API キー / Base URL を暗号化して保存するために使用。
    // Android Keystore の AES-256 マスターキーで EncryptedSharedPreferences を
    // 生成する。HfAuthManager が使う平文 SharedPreferences とは別ファイルに分離する。
    implementation("androidx.security:security-crypto:1.1.0")
    testImplementation("org.bouncycastle:bcpkix-jdk15to18:1.72")

    // テレメトリ (クラッシュ収集 + パフォーマンス計測)。
    // 自動初期化 (ContentProvider) を無効化し、TelemetryGate から明示的に
    // Sentry.init() を呼ぶ運用にするため、Sentry Android Gradle Plugin は使わず
    // このライブラリ単体を追加する (AndroidManifest.xml で auto-init を off にしている)。
    implementation(libs.sentry.android)

    // ─────────────────────────────────────────────
    // ページ取得ツール (URL → HTML 取得 + Markdown 変換)
    // jsoup: HTML の取得・解析 / flexmark-html2md-converter: HTML → Markdown 変換
    // web_search (Brave Search API) で見つけたページ本文を読むために使用。
    // 注意: flexmark-java 0.64.8 の HTML → Markdown 変換の実体は
    // flexmark-html2md-converter (com.vladsch.flexmark.html2md.converter.FlexmarkHtmlConverter)。
    // "flexmark-html2md" というアーティファクトには jar が存在しないため、
    // 変換器モジュールを直接指定する。
    // ─────────────────────────────────────────────
    implementation("org.jsoup:jsoup:1.23.2")
    implementation("com.vladsch.flexmark:flexmark-html2md-converter:0.64.8")

    // VOICEVOX integration
    implementation(files("../java_packages/jp/hiroshiba/voicevoxcore/voicevoxcore-android/0.17.1/voicevoxcore-android-0.17.1.aar"))
    // Sherpa は同梱 ORT 1.28.2 を別名 (libsherpa_ort1.so) で使う。Java 用 ORT 1.31.1 とは共有しない。
    implementation(sherpaAarDependency)

    // ─────────────────────────────────────────────
    // Markdown → Word(.docx) / Excel(.xlsx) 生成用 (Apache POI)
    // Android では素の POI に加え poi-ooxml が必要。XML処理は Android 標準実装と
    // 衝突しやすいため、Xerces/Xalan 系の重複クラスを excludeし、
    // Android の内蔵 XML パーサ実装との競合を避ける。
    //
    // 注意: curvesapi は明示バージョン指定しない（POI 5.4.0 の POM が要求する
    // 推移的バージョンにそのまま従わせる）。Maven Central 上の curvesapi は
    // "1.06", "1.07", "1.08" のようにゼロ埋め表記のみが公開されており、
    // "1.8" のような表記のバージョンは存在しないため、明示指定すると
    // 解決エラーになる。
    // ─────────────────────────────────────────────
    implementation("org.apache.poi:poi:5.5.1")
    implementation("org.apache.poi:poi-ooxml:5.4.0") {
        exclude(group = "org.apache.xmlbeans", module = "xmlbeans")
    }
    implementation("org.apache.xmlbeans:xmlbeans:5.4.0")
    // POI の一部クラスが依存する javax.xml.stream (StAX) 実装。Android には
    // 標準搭載されていないため明示的に追加する。
    implementation("org.codehaus.woodstox:stax2-api:4.2.2")
    implementation("com.fasterxml.woodstox:woodstox-core:6.7.0")

    // ─────────────────────────────────────────────
    // Markdown → PDF 生成用 (Android移植版 PDFBox)
    // ─────────────────────────────────────────────
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    // android.jar の org.json はスタブ (not mocked) なので、JVM 単体テスト用に実装を入れる。
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Room スキーマを出力する（マイグレーション検証用の基準、app/schemas/ にコミットする）
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
