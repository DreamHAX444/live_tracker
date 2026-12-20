plugins {
    alias(libs.plugins.trace.android.library)
}

android {
    namespace = "com.livetracker.core.datasupabase"
}

dependencies {
    implementation(project(":core:domain"))
}
