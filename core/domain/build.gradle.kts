plugins {
    alias(libs.plugins.trace.jvm.library)
}

dependencies {
    implementation(project(":core:common"))
}
