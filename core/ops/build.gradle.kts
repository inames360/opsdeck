plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.opsdeck.app.core.ops"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:ssh"))
    testImplementation(libs.junit)
}
