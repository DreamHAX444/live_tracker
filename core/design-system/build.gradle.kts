plugins {
    alias(libs.plugins.trace.android.library)
}

android {
    namespace = "com.livetracker.core.designsystem"
}

dependencies {
    implementation(project(":core:common"))
}
