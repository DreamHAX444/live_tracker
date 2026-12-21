// settings.gradle.kts — Single Gradle 9.9.4 monorepo, build-logic included build (no buildSrc).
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

include(":app-tracker")
include(":app-controller")
include(":core:common")
include(":core:domain")
include(":core:design-system")
include(":core:data-supabase")
include(":core:data-local")
include(":core:navigation")
include(":feature:placeholder")
include(":feature:auth")
include(":feature:map")
include(":feature:media")
include(":feature:files")
include(":feature:diagnostics")
include(":feature:updates")
