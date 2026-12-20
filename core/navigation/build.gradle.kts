plugins {
    alias(libs.plugins.trace.android.library)
}

android {
    namespace = "com.livetracker.core.navigation"
}

dependencies {
    implementation(project(":core:common"))
}
