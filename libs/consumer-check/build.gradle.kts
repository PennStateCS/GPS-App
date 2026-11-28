// Depends on the published GeoKit coordinates only (no project(...) references, no Android). Version from
// libs/gradle.properties, the libraries' single GEOKIT_VERSION.
plugins {
    id("org.jetbrains.kotlin.jvm")
    java
}

val geokitVersion: String = file("../gradle.properties").readLines()
    .first { it.startsWith("GEOKIT_VERSION=") }.substringAfter('=').trim()

tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17); freeCompilerArgs.add("-Xjdk-release=17") } }

dependencies {
    // geokit-gnss arrives through geokit-receiver-emlid (api); geokit-core is declared because its types are used here.
    testImplementation("io.github.pennstatecs.geokit:geokit-core:$geokitVersion")
    testImplementation("io.github.pennstatecs.geokit:geokit-receiver-emlid:$geokitVersion")
    testImplementation("io.github.pennstatecs.geokit:geokit-ar:$geokitVersion")
    testImplementation("io.github.pennstatecs.geokit:geokit-models:$geokitVersion")
    testImplementation("junit:junit:4.13.2")
}

// Recorded NMEA captures (data only) from geokit-gnss's test resources.
sourceSets.named("test") { resources.srcDir("../geokit-gnss/src/test/resources") }
