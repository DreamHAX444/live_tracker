// settings.gradle.kts — SKELETON (Phase 1 fills in the modules).
// Single Gradle 9.9.4 monorepo, build-logic included build (no buildSrc).
pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "trace"
// Phase 1 modules (uncomment as they are created):
// include(":app-tracker")
// include(":app-controller")
// include(":core:common")
// include(":core:domain")
// include(":core:design-system")
// include(":core:data-supabase")
// include(":core:data-local")
// include(":core:navigation")
// Feature modules: include(":feature:auth"), etc. — one per feature.
