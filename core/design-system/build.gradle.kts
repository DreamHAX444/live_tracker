plugins {
    alias(libs.plugins.trace.android.library)
    alias(libs.plugins.trace.android.compose)
}

android {
    namespace = "com.livetracker.core.designsystem"
}

dependencies {
    api(project(":core:common"))
    api(project(":core:domain"))

    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)

    testImplementation(libs.junit)
}
