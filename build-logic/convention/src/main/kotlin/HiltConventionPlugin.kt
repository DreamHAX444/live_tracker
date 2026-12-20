import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Defined in Phase 1; applied to Controller/DI modules in Phases 3–5.
 * Note: Tracker :bg uses manual DI (never Hilt).
 */
class HiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")
        }
    }
}
