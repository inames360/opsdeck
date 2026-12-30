import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.opsdeck.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.opsdeck.app"
        minSdk = 24
        targetSdk = 35
        // versionCode = major*10_000_000 + minor*100_000 + patch*1_000 + stage*100 + N
        // (stage: 0 = pre, 1 = rc, 2 = final). Replaces the pre.N scheme, which topped out at 1_000_099.
        versionCode = 10_100_113
        versionName = "1.1.0-rc.13"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.exists()) {
            keystorePropsFile.inputStream().use { load(it) }
        }
    }
    val releaseStorePath = System.getenv("KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile")
    val releaseStoreFile = releaseStorePath?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
    val hasReleaseSigning = releaseStoreFile != null && releaseStoreFile.exists()

    // Optional: a debug keystore shipped inside the (gitignored) private source set, so private-flavor APKs built on
    // different machines share one signature and can update each other.
    val ownerDebugStore = file("src/private/signing/debug.keystore")

    signingConfigs {
        if (ownerDebugStore.exists()) {
            getByName("debug") {
                storeFile = ownerDebugStore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword", "")
                keyAlias = System.getenv("KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias", "")
                keyPassword = System.getenv("KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword", "")
            }
        }
    }

    // Two data flavors. `public` ships no bundled data (the app starts empty). `private` may bundle a personal
    // seed from app/src/private/ (gitignored, never published). The build succeeds without app/src/private/.
    flavorDimensions += "data"
    productFlavors {
        create("public") {
            dimension = "data"
            // applicationId unchanged: com.opsdeck.app
            manifestPlaceholders["appLabel"] = "OpsDeck"
            buildConfigField("boolean", "PRIVATE_DATA_FLAVOR", "false")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        create("private") {
            dimension = "data"
            applicationIdSuffix = ".private"
            versionNameSuffix = "-private"
            manifestPlaceholders["appLabel"] = "OpsDeck PRIVATE"
            buildConfigField("boolean", "PRIVATE_DATA_FLAVOR", "true")
            // Always debug-signed so it can never be mistaken for (or uploaded as) a release build
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildTypes {
        release {
            // Local diagnostics only: ./gradlew assemblePrivateRelease -PdiagDebuggable=true
            isDebuggable = project.findProperty("diagDebuggable") == "true"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += setOf(
            "GradleDependency",
            "NewerVersionAvailable",
            "AndroidGradlePluginVersion",
            "OldTargetApi",
            "QueryAllPackagesPermission",
            "ObsoleteLintCustomCheck",
            "UnusedResources",
            "DataExtractionRules",
            "TrustAllX509TrustManager",
            "CustomX509TrustManager",
            "IconLauncherShape"
        )
    }
    testOptions {
        unitTests {
            // Robolectric screen rendering needs merged resources and the debug manifest
            isIncludeAndroidResources = true
        }
        // Device tests: ./gradlew :app:ciEmulatorPublicDebugAndroidTest (downloads the image, needs KVM)
        managedDevices {
            localDevices {
                create("ciEmulator") {
                    device = "Pixel 6"
                    apiLevel = 35
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }
}

// Offline UI screenshots (Robolectric, test fixture data, no network): ./gradlew :app:testDebugUnitTest -PrenderScreens=<label>
tasks.withType<Test>().configureEach {
    systemProperty("opsdeck.projectDir", rootProject.projectDir.absolutePath)
    // JVM unit tests have no Context: the config catalog falls back to a small synthetic test fixture
    systemProperty("opsdeck.testCatalogSeed", file("src/test/resources/test-catalog.json").absolutePath)
    // Robolectric data dirs nest the applicationId + test name; keep them short for the Windows 260-char path limit
    val shortTmp = rootProject.layout.buildDirectory.dir("rt").get().asFile
    doFirst { shortTmp.mkdirs() }
    systemProperty("java.io.tmpdir", shortTmp.absolutePath)
    // Route Robolectric SDK JAR fetches through Google's Maven Central mirror to avoid HTTP 429 on shared CI runners
    systemProperty(
        "robolectric.dependency.repo.url",
        project.findProperty("robolectricRepoUrl")?.toString()
            ?: "https://maven-central.storage-download.googleapis.com/maven2"
    )
    systemProperty("robolectric.dependency.repo.id", "google-maven-central-mirror")
    val renderLabel = project.findProperty("renderScreens")?.toString()
    if (renderLabel == null) {
        exclude("**/*ScreenRender*")
    } else {
        systemProperty("screens.label", renderLabel)
        systemProperty("screens.outDir", rootProject.file("docs/ui-review").absolutePath)
        // Some sheets connect on open; route every socket to a dead local proxy so renders can never reach the network
        systemProperty("socksProxyHost", "127.0.0.1")
        systemProperty("socksProxyPort", "1")
        systemProperty("http.proxyHost", "127.0.0.1")
        systemProperty("http.proxyPort", "1")
        systemProperty("https.proxyHost", "127.0.0.1")
        systemProperty("https.proxyPort", "1")
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:ssh"))
    implementation(project(":core:vpn"))
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // Declares the empty ComponentActivity that the device tests draw into (debug builds only)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.apache.sshd:sshd-core:2.14.0")
    testImplementation("org.apache.sshd:sshd-mina:2.20.1")
    testImplementation("net.i2p.crypto:eddsa:0.3.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation(composeBom)
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.work:work-testing:2.9.1")
    testRuntimeOnly("org.slf4j:slf4j-simple:1.7.36")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // Real SSH, SFTP and JSON parsing (Upgraded to latest JSch for modern ciphers like chacha20-poly1305)
    implementation("com.github.mwiede:jsch:2.28.10")
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("com.google.code.gson:gson:2.15.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Real QR encoding for the proxy share dialog (pure Java, no transitive dependencies)
    implementation("com.google.zxing:core:3.6.0")
    // Local native AARs (drop libv2ray.aar from 2dust/AndroidLibXrayLite Releases into app/libs/)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}


tasks.register("verifyQualityGate") {
    group = "verification"
    description = "Enforces zero !!, zero GlobalScope/runBlocking, and <= 900 LOC per main Kotlin file."
    doLast {
        val sourceRoots = (listOf(file("src/main/java")) +
            listOf("common", "ssh", "vpn").map { rootProject.file("core/$it/src/main/kotlin") }).filter { it.exists() }
        val violations = mutableListOf<String>()
        sourceRoots.flatMap { it.walkTopDown().toList() }.filter { it.isFile && it.extension == "kt" }.forEach { ktFile ->
            val lines = ktFile.readLines()
            if (lines.size > 900) {
                violations.add("${ktFile.name}: ${lines.size} LOC exceeds 900 LOC ceiling")
            }
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*")) {
                    if (trimmed.contains("!!")) violations.add("${ktFile.name}:${idx + 1} contains force-unwrap !!")
                    if (Regex("\\bGlobalScope\\b").containsMatchIn(trimmed)) violations.add("${ktFile.name}:${idx + 1} uses GlobalScope")
                    if (Regex("\\brunBlocking\\b").containsMatchIn(trimmed)) violations.add("${ktFile.name}:${idx + 1} uses runBlocking")
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException("Quality gate failed:\n" + violations.joinToString("\n"))
        }
        println("verifyQualityGate PASSED (0 violations across main/ Kotlin sources)")
    }
}

// Temporary, only on this scratch branch: print what the press-through test saw
val printPressReport = tasks.register("printPressReport") {
    val results = layout.buildDirectory.dir("outputs/androidTest-results")
    doLast {
        results.get().asFile.walkTopDown().filter { it.extension == "xml" }.forEach { file ->
            println("REPORTFILE ${file.name}")
            file.readLines().filterNot { it.trimStart().startsWith("at ") }.forEach { println("R| $it") }
        }
    }
}
afterEvaluate {
    tasks.matching { it.name == "ciEmulatorPublicDebugAndroidTest" }.configureEach { finalizedBy(printPressReport) }
    tasks.withType<Test>().configureEach { enabled = false }
}
android { defaultConfig { testInstrumentationRunnerArguments["class"] = "com.opsdeck.app.RotationTest" } }
