plugins {
    alias(libs.plugins.trace.android.application)
}

android {
    namespace = "com.livetracker.tracker"

    defaultConfig {
        applicationId = "com.livetracker.tracker"
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:domain"))
    implementation(project(":core:data-supabase"))
    implementation(project(":core:data-local"))
    implementation(project(":core:navigation"))
    implementation(project(":feature:placeholder"))
}
