import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.library")
            configureQualityPlugins()

            extensions.configure<LibraryExtension> {
                compileSdk = TraceAndroidConfig.COMPILE_SDK
                compileSdkMinor = TraceAndroidConfig.COMPILE_SDK_MINOR

                defaultConfig {
                    minSdk = TraceAndroidConfig.MIN_SDK
                }

                compileOptions {
                    sourceCompatibility = TraceAndroidConfig.JAVA_VERSION
                    targetCompatibility = TraceAndroidConfig.JAVA_VERSION
                }

                lint {
                    abortOnError = true
                    warningsAsErrors = false
                }
            }

            configureKotlinJvmTarget()
        }
    }
}
