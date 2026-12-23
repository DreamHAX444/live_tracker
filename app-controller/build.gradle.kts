import java.util.Properties

plugins {
    alias(libs.plugins.trace.android.application)
    alias(libs.plugins.trace.android.compose)
    alias(libs.plugins.trace.hilt)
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
    namespace = "com.livetracker.controller"

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    defaultConfig {
        applicationId = "com.livetracker.controller"
        versionCode = 2
        versionName = "0.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SUPABASE_URL", localPropAsBuildConfigString("SUPABASE_URL"))
        buildConfigField(
            "String",
            "SUPABASE_PUBLISHABLE_KEY",
            localPropAsBuildConfigString("SUPABASE_PUBLISHABLE_KEY"),
        )
        buildConfigField(
            "String",
            "GOOGLE_WEB_CLIENT_ID",
            localPropAsBuildConfigString("GOOGLE_WEB_CLIENT_ID"),
        )
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:domain"))
    implementation(project(":core:data-supabase"))
    implementation(project(":core:data-local"))
    implementation(project(":core:design-system"))
    implementation(project(":core:navigation"))
    implementation(project(":feature:auth"))
    implementation(project(":feature:map"))
    implementation(project(":feature:media"))
    implementation(project(":feature:files"))
    implementation(project(":feature:diagnostics"))
    implementation(project(":feature:updates"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.tink.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.firebase.messaging)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
