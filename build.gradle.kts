plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt)
}

// Finds code that grew too long and code that nobody uses. What was there before is in the baseline, so only new
// findings fail. After repairing old ones: ./gradlew detektBaseline
detekt {
    source.setFrom("app/src/main/java", "core/common/src/main/kotlin", "core/ssh/src/main/kotlin", "core/vpn/src/main/kotlin")
    config.setFrom("config/detekt.yml")
    baseline = file("config/detekt-baseline.xml")
    parallel = true
}
