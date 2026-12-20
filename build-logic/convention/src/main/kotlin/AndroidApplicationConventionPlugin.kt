import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            configureQualityPlugins()

            extensions.configure<ApplicationExtension> {
                compileSdk = TraceAndroidConfig.COMPILE_SDK
                compileSdkMinor = TraceAndroidConfig.COMPILE_SDK_MINOR

                defaultConfig {
                    minSdk = TraceAndroidConfig.MIN_SDK
                    targetSdk = TraceAndroidConfig.TARGET_SDK
                }

                compileOptions {
                    sourceCompatibility = TraceAndroidConfig.JAVA_VERSION
                    targetCompatibility = TraceAndroidConfig.JAVA_VERSION
                }

                // arm64-v8a ABI split pinned in docs/constitution.md §3 (Q6).
                splits {
                    abi {
                        isEnable = true
                        reset()
                        include("arm64-v8a")
                        isUniversalApk = false
                    }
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
