plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.opsdeck.app.core.vpn"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.gson)
    testImplementation(libs.junit)
}
