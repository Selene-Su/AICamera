// LiteRT 2.3.0 publishes Kotlin 2.4 metadata. Use AGP's documented KGP override
// while retaining built-in Kotlin (no metadata-check suppression or legacy plugin).
buildscript {
    repositories { google(); mavenCentral() }
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") }
}

plugins {
    alias(libs.plugins.android.application) apply false
}
