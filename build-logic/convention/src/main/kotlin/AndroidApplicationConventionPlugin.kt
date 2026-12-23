import com.android.build.api.dsl.ApplicationExtension
import java.io.File
import java.util.Properties
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            configureQualityPlugins()

            val localProperties =
                Properties().apply {
                    val file = rootProject.file("local.properties")
                    if (file.isFile) {
                        file.inputStream().use(::load)
                    }
                }

            fun optionalSigningProp(key: String): String =
                localProperties.getProperty(key)?.trim().orEmpty()

            val releaseStoreFile = optionalSigningProp("RELEASE_STORE_FILE")
            val releaseStorePassword = optionalSigningProp("RELEASE_STORE_PASSWORD")
            val releaseKeyAlias = optionalSigningProp("RELEASE_KEY_ALIAS")
            val releaseKeyPassword = optionalSigningProp("RELEASE_KEY_PASSWORD")
            val hasReleaseSigning =
                releaseStoreFile.isNotEmpty() &&
                    releaseStorePassword.isNotEmpty() &&
                    releaseKeyAlias.isNotEmpty() &&
                    releaseKeyPassword.isNotEmpty()

            extensions.configure<ApplicationExtension> {
                compileSdk = TraceAndroidConfig.COMPILE_SDK
                compileSdkMinor = TraceAndroidConfig.COMPILE_SDK_MINOR

                defaultConfig {
                    minSdk = TraceAndroidConfig.MIN_SDK
                    targetSdk = TraceAndroidConfig.TARGET_SDK
                }

                if (hasReleaseSigning) {
                    signingConfigs {
                        create("release") {
                            storeFile = File(releaseStoreFile)
                            storePassword = releaseStorePassword
                            keyAlias = releaseKeyAlias
                            keyPassword = releaseKeyPassword
                        }
                    }

                    buildTypes {
                        getByName("release") {
                            signingConfig = signingConfigs.getByName("release")
                        }
                    }
                } else {
                    logger.warn(
                        "Release signing properties missing in local.properties; " +
                            "skipping release signingConfig (debug builds/tests remain enabled).",
                    )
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
