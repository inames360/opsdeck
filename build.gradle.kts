plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
}

// Finds code that grew too long and code that nobody uses. What was there before is in the baselines, so only new
// findings fail. After repairing old ones, run the same tasks with "detektBaseline" instead of "detekt".
subprojects {
    if (!file("src").exists()) return@subprojects
    pluginManager.apply("dev.detekt")
    extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
        config.setFrom(rootProject.file("config/detekt.yml"))
        baseline = rootProject.file("config/detekt/${project.name}.xml")
        parallel = true
    }
}
