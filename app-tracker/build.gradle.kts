import java.util.Properties

plugins {
    alias(libs.plugins.trace.android.application)
    alias(libs.plugins.google.services)
}

val localProperties =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.isFile) {
            file.inputStream().use(::load)
        }
    }

fun localPropAsBuildConfigString(key: String): String {
    val raw = localProperties.getProperty(key)?.trim().orEmpty()
    val escaped = raw.replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

android {
    namespace = "com.livetracker.tracker"

    buildFeatures {
        buildConfig = true
    }

    lint {
        // Binding decision (final-plan.md): headless tracker posts ZERO notifications and
        // strips POST_NOTIFICATIONS. FCM messages to trackers are strictly data-only, so
        // com.google.firebase.messaging.DisplayNotification is never invoked.
        disable += "NotificationPermission"
    }

    defaultConfig {
        applicationId = "com.livetracker.tracker"
        versionCode = 2
        versionName = "0.1.1"
        buildConfigField("String", "SUPABASE_URL", localPropAsBuildConfigString("SUPABASE_URL"))
        buildConfigField(
            "String",
            "SUPABASE_PUBLISHABLE_KEY",
            localPropAsBuildConfigString("SUPABASE_PUBLISHABLE_KEY"),
        )
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:domain"))
    implementation(project(":core:data-supabase"))
    implementation(project(":core:data-local"))
    implementation(project(":core:navigation"))
    implementation(libs.tink.android)
    implementation(libs.play.services.location)
    implementation(libs.work.runtime.ktx)
    implementation(libs.firebase.messaging)
    implementation(libs.stream.webrtc.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
