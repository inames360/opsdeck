plugins {
    id("com.android.library")
}

android {
    namespace = "com.opsdeck.app.core.ssh"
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
    testImplementation("junit:junit:4.13.2")
}
