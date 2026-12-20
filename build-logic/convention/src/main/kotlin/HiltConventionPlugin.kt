import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/**
 * Defined in Phase 1; applied to Controller/DI modules in Phases 3–5.
 * Note: Tracker :bg uses manual DI (never Hilt).
 */
class HiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")

            // Hilt 2.61's transitive kotlin-metadata-jvm lags behind Kotlin 2.5.0 metadata;
            // force the catalog's kotlin-metadata-jvm on Hilt annotation-processor classpaths.
            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val metadataLib = libs.findLibrary("kotlin-metadata-jvm").get()
            configurations.configureEach {
                resolutionStrategy {
                    force(metadataLib)
                }
            }
            dependencies.add("annotationProcessor", metadataLib)
        }
    }
}
