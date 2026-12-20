import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension

internal object TraceAndroidConfig {
    const val COMPILE_SDK = 37
    const val COMPILE_SDK_MINOR = 2
    const val TARGET_SDK = 36
    const val MIN_SDK = 34
    val JAVA_VERSION: JavaVersion = JavaVersion.VERSION_21
}

internal fun Project.configureQualityPlugins() {
    pluginManager.apply("dev.detekt")
    pluginManager.apply("org.jlleitschuh.gradle.ktlint")
}

internal fun Project.configureKotlinJvmTarget() {
    extensions.findByType(KotlinBaseExtension::class.java)?.let { kotlin ->
        kotlin.jvmToolchain(21)
    }
}
