plugins {
    alias(libs.plugins.trace.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.livetracker.core.datasupabase"
}

dependencies {
    api(project(":core:domain"))
    api(platform(libs.supabase.bom))
    api(libs.supabase.auth)
    api(libs.supabase.postgrest)
    api(libs.supabase.realtime)
    api(libs.supabase.storage)
    api(libs.supabase.functions)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
