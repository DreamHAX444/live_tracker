plugins {
    alias(libs.plugins.trace.jvm.library)
}

dependencies {
    api(project(":core:common"))
    testImplementation(libs.junit)
    testImplementation(libs.konsist)
}
