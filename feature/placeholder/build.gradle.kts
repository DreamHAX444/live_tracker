plugins {
    alias(libs.plugins.trace.android.library)
}

android {
    namespace = "com.livetracker.feature.placeholder"
}

// Proves docs/architecture.md §2: features depend on :core:* only, never other features or :app:*.
dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:domain"))
    implementation(project(":core:data-supabase"))
    implementation(project(":core:data-local"))
    implementation(project(":core:design-system"))
    implementation(project(":core:navigation"))
}
