// Shared configuration for the geokit libraries.
//
// Coverage (every Kotlin/JVM module):
//   ./gradlew -p libs test jacocoTestReport
//   Reports: libs/<module>/build/reports/jacoco/test/html/index.html (and jacocoTestReport.xml).
//   `test` does not depend on the report, so a plain `./gradlew -p libs test` costs nothing extra.
//
// Java 17 (every Kotlin/JVM module): compiled against the Java 17 API (`release` / `-Xjdk-release`), not only to
// Java 17 bytecode, so a newer JDK running Gradle cannot let a JDK 18+ API call through.
//
// API baseline (production modules): `./gradlew -p libs checkKotlinAbi` / `updateKotlinAbi` (see below).
//
// Local publishing (the five production modules only; never to a remote repository):
//   ./gradlew -p libs publishAllPublicationsToLocalTestRepository   → libs/build/local-repo
//   ./gradlew -p libs publishToMavenLocal                            → ~/.m2 (optional)
//   Binary + sources JARs, POM with the GPL-3.0 licence, LICENSE and NOTICE.md (third-party / dataset provenance)
//   inside each JAR. No signing: not a release.
//   libs/consumer-check resolves these artifacts as an outside project would (see its README).
plugins {
    // On the root classpath only (version from settings.gradle.kts), so the shared block below can name its types.
    id("org.jetbrains.kotlin.jvm") apply false
    // API reference for the five libraries, aggregated here: `./gradlew -p libs dokkaGenerate` → libs/build/dokka/html.
    alias(libs.plugins.dokka)
}

val productionModules = setOf("geokit-core", "geokit-gnss", "geokit-receiver-emlid", "geokit-ar", "geokit-models")
val localTestRepo = layout.buildDirectory.dir("local-repo")
val licenseFile = layout.projectDirectory.file("../LICENSE")
val noticeFile = layout.projectDirectory.file("NOTICE.md")

subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        apply(plugin = "jacoco")
        tasks.named<JacocoReport>("jacocoTestReport") {
            dependsOn(tasks.named("test"))
            reports {
                xml.required.set(true)
                html.required.set(true)
            }
        }

        tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
            compilerOptions { freeCompilerArgs.add("-Xjdk-release=17") }
        }

        if (project.name in productionModules) {
            // Public API baseline (KGP's built-in, experimental ABI validation; no extra plugin): the reference dump
            // libs/<module>/api/<module>.api is committed, `checkKotlinAbi` fails on any difference and
            // `updateKotlinAbi` rewrites it, so every public API change shows up in review. No stability promise.
            extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
                @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
                abiValidation()
            }
            tasks.named("check") { dependsOn("checkKotlinAbi") }
            apply(plugin = "org.jetbrains.dokka")
            extensions.configure<org.jetbrains.dokka.gradle.DokkaExtension> {
                moduleName.set(project.name)
                dokkaSourceSets.configureEach {
                    includes.from(rootProject.layout.projectDirectory.file("dokka/${project.name}.md"))
                    sourceLink {
                        localDirectory.set(project.layout.projectDirectory.dir("src/main/kotlin"))
                        remoteUrl("https://github.com/PennStateCS/GPS-App/tree/main/libs/${project.name}/src/main/kotlin")
                        remoteLineSuffix.set("#L")
                    }
                }
            }
            apply(plugin = "maven-publish")
            extensions.configure<JavaPluginExtension> { withSourcesJar() }
            tasks.named<Jar>("jar") {
                from(licenseFile) { into("META-INF") }
                from(noticeFile) { into("META-INF") }
                manifest {
                    attributes(
                        "Implementation-Title" to project.name,
                        "Implementation-Version" to project.version.toString(),
                        "Automatic-Module-Name" to "io.github.pennstatecs.${project.name.replace('-', '.')}",
                    )
                }
            }
            tasks.named<Jar>("sourcesJar") {
                from(licenseFile) { into("META-INF") }
                from(noticeFile) { into("META-INF") }
            }
            extensions.configure<PublishingExtension> {
                publications {
                    create<MavenPublication>("maven") {
                        from(components["java"])
                        pom {
                            name.set(project.name)
                            description.set(project.description ?: "GeoKit ${project.name}")
                            url.set("https://github.com/PennStateCS/GPS-App")
                            licenses {
                                license {
                                    name.set("GNU General Public License v3.0")
                                    url.set("https://www.gnu.org/licenses/gpl-3.0.txt")
                                    distribution.set("repo")
                                }
                            }
                            scm {
                                url.set("https://github.com/PennStateCS/GPS-App")
                                connection.set("scm:git:https://github.com/PennStateCS/GPS-App.git")
                            }
                        }
                    }
                }
                repositories {
                    maven {
                        name = "localTest"
                        url = localTestRepo.get().asFile.toURI()
                    }
                }
            }
        }
    }
}

dependencies {
    productionModules.forEach { dokka(project(":$it")) }
}

dokka {
    moduleName.set("GeoKit")
    pluginsConfiguration.html {
        footerMessage.set("GeoKit developer preview (0.1.0-SNAPSHOT): no API stability promise. GPL-3.0.")
    }
}
