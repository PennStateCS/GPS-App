// Standalone consumer of the published GeoKit artifacts: NOT part of the libs build and never includeBuild'd. It
// resolves io.github.pennstatecs.geokit:* only from the local test repository written by
//   ./gradlew -p libs publishAllPublicationsToLocalTestRepository
// so a missing or mis-scoped dependency in the published metadata fails here, as it would for an outside project.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("org.jetbrains.kotlin.jvm") version "2.4.21"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            name = "geokitLocal"
            url = file("../build/local-repo").toURI()
            content { includeGroup("io.github.pennstatecs.geokit") }
        }
        mavenCentral { content { excludeGroup("io.github.pennstatecs.geokit") } }
    }
}

rootProject.name = "geokit-consumer-check"
