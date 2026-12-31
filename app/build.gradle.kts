import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.opsdeck.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.opsdeck.app"
        minSdk = 24
        targetSdk = 35
        // versionCode = major*10_000_000 + minor*100_000 + patch*1_000 + stage*100 + N
        // (stage: 0 = pre, 1 = rc, 2 = final). Replaces the pre.N scheme, which topped out at 1_000_099.
        versionCode = 10_100_121
        versionName = "1.1.0-rc.21"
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
    // The log of the CI has to say what was wrong, because the report is a download
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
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
    implementation(project(":core:ops"))
    implementation(project(":core:vpn"))
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    // Declares the empty ComponentActivity that the device tests draw into (debug builds only)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.mina)
    testImplementation(libs.sshd.sftp)
    testImplementation(libs.eddsa)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(composeBom)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.work.testing)
    testRuntimeOnly(libs.slf4j.simple)

    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work.runtime)

    // Real SSH, SFTP and JSON parsing (Upgraded to latest JSch for modern ciphers like chacha20-poly1305)
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    implementation(libs.gson)
    implementation(libs.okhttp)
    // Real QR encoding for the proxy share dialog (pure Java, no transitive dependencies)
    implementation(libs.zxing)
    // Local native AARs (drop libv2ray.aar from 2dust/AndroidLibXrayLite Releases into app/libs/)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    debugImplementation(libs.compose.ui.tooling)
}


tasks.register("verifyQualityGate") {
    group = "verification"
    description = "Enforces zero !!, zero GlobalScope/runBlocking, and <= 900 LOC per main Kotlin file."
    doLast {
        val sourceRoots = (listOf(file("src/main/java")) +
            listOf("common", "ssh", "ops", "vpn").map { rootProject.file("core/$it/src/main/kotlin") }).filter { it.exists() }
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
