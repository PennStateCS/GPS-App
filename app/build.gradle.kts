// Module: app
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)   // ✅ apply in this module
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.dokka)
    // Developer API reference docs (Dokka Gradle Plugin v2). HTML, published to GitHub Pages by CI.
}

// ── Git / build metadata ──────────────────────────────────────────────────────
// Uses providers.exec{} — the configuration-cache-safe API for external processes.
// Returns empty string on any failure so the build never breaks without Git.
fun gitCommand(vararg args: String): String {
    val cmd = if (System.getProperty("os.name").lowercase().contains("windows"))
        listOf("cmd", "/c") + args.toList()
    else
        args.toList()
    return try {
        providers.exec {
            commandLine(cmd)
            workingDir = rootProject.projectDir
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim()
    } catch (_: Exception) { "" }
}

val gitHash    = gitCommand("git", "rev-parse", "--short", "HEAD").ifEmpty { "no-git" }
val gitBranch  = gitCommand("git", "rev-parse", "--abbrev-ref", "HEAD").ifEmpty { "unknown" }
val gitDirty   = gitCommand("git", "status", "--porcelain").isNotEmpty()
val buildTime  = SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date())
// Use git commit count as the local build number; fall back to 1 if git is absent.
val buildNumber = gitCommand("git", "rev-list", "--count", "HEAD").toIntOrNull() ?: 1

// Load local.properties (for Maps key etc.)
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(localPropertiesFile.inputStream())
}

// Shared DEBUG keystore committed to the repo so every developer signs local debug builds with the
// same SHA-1 (required for the Google Maps API key Android restriction). DEBUG ONLY — never used
// for release signing. See docs/development-setup.md for generation instructions.
val sharedDebugKeystore = rootProject.file("keystores/shared-debug.keystore")

android {
    namespace = "app.surrealar"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.surrealar"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0-dev"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Local build metadata — stamped at compile time from the git working tree.
        // Change versionName above manually for human-readable release tagging.
        // These change on every build (time) or commit, so they are string resources read by BuildInfo
        // at startup, not BuildConfig constants: a BuildConfig change makes Kotlin recompile its users.
        resValue("string", "build_git_hash", gitHash)
        resValue("string", "build_git_branch", gitBranch)
        resValue("string", "build_git_dirty", gitDirty.toString())
        resValue("string", "build_time", buildTime)
        resValue("string", "build_number", buildNumber.toString())
        // Where testers send diagnostic reports: -PDIAG_REPORT_EMAIL=… / gradle.properties / local.properties.
        // Blank (default) leaves the email's To field empty.
        val diagReportEmail = (providers.gradleProperty("DIAG_REPORT_EMAIL").orNull
            ?: localProperties.getProperty("DIAG_REPORT_EMAIL", "")).trim().replace("\"", "")
        buildConfigField("String",  "DIAG_REPORT_EMAIL", "\"$diagReportEmail\"")
        // Room's destructive fallback wipes saved coordinates/models on a schema mismatch. Field
        // testers run debug builds, so it is off unless a developer opts in with
        // -PALLOW_DESTRUCTIVE_MIGRATION=true (or the same key in gradle.properties).
        val allowDestructiveMigration = providers.gradleProperty("ALLOW_DESTRUCTIVE_MIGRATION")
            .orNull?.trim()?.toBoolean() ?: false
        buildConfigField("boolean", "ALLOW_DESTRUCTIVE_MIGRATION", "$allowDestructiveMigration")

        manifestPlaceholders["GOOGLE_MAPS_API_KEY"] =
            localProperties.getProperty("GOOGLE_MAPS_API_KEY", "YOUR_API_KEY_HERE")
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*"
            )
        }
    }

    signingConfigs {
        // Override the auto-generated per-developer debug key with the shared, committed one so
        // all local debug builds have an identical SHA-1. storeFile is read lazily by AGP, so a
        // missing file does not break configuration — the verifyDebugKeystore task below fails
        // first with a clear message. RELEASE signing is intentionally NOT configured here.
        getByName("debug") {
            storeFile = sharedDebugKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // Release uses the default/none signing config — NOT the shared debug keystore.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk { debugSymbolLevel = "symbol_table" }
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
            ndk { debugSymbolLevel = "symbol_table" }
            // First-party (JaCoCo-backed) unit-test coverage. Generates the
            // `createDebugUnitTestCoverageReport` task with HTML/XML output. No extra plugin.
            enableUnitTestCoverage = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { viewBinding = true; buildConfig = true; resValues = true }

    lint {
        // Baseline created 2026-12-01 after removing unused resources. The remaining warnings
        // (i18n HardcodedText/SetTextI18n, RTL-symmetry layout hints, accessibility copy, and
        // Kotlin/style idioms) are acknowledged here rather than failing the build. To resurface
        // and re-triage them, delete lint-baseline.xml and re-run :app:lintDebug.
        baseline = file("lint-baseline.xml")
    }

    bundle {
        language { enableSplit = true }
        density { enableSplit = true }
        abi { enableSplit = true }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Pure-JVM unit tests touch production code that logs via android.util.Log. Return defaults
        // (Log.w -> 0, etc.) for unmocked framework calls instead of throwing "not mocked".
        unitTests.isReturnDefaultValues = true
    }

    // Coverage for Robolectric tests: Robolectric loads app classes through its own class loader, and
    // those classes have no code-source location, so JaCoCo ignored them by default (backup/import,
    // Room DAOs and migrations read 0% even though tests run them). jdk.internal is excluded because
    // instrumenting it breaks with includeNoLocationClasses. Registered once AGP has applied the
    // jacoco plugin (enableUnitTestCoverage), so the task extension exists.
    pluginManager.withPlugin("jacoco") {
        tasks.withType<Test>().configureEach {
            extensions.configure<JacocoTaskExtension> {
                isIncludeNoLocationClasses = true
                excludes = listOf("jdk.internal.*")
            }
        }
    }

    // Expose the exported Room schemas to instrumented tests so MigrationTestHelper can load them.
    sourceSets {
        getByName("androidTest") {
            assets.directories.add("$projectDir/schemas")
        }
        // The NMEA fixtures live with geokit-gnss; LogBudgetTest and AndroidGnssLoggerTest replay them too.
        getByName("test") {
            resources.directories.add("$rootDir/libs/geokit-gnss/src/test/resources")
        }
    }
}

// :geokit-receiver-emlid ships org.json:json at runtime for plain JVM consumers. Android provides
// org.json on the platform, so keep that artifact out of every app configuration (APK and tests).
configurations.configureEach {
    exclude(group = "org.json", module = "json")
}

// Instrumented-test-only serialization lift. Room 2.8.5's MigrationTestHelper parses the exported
// schema JSON with kotlinx-serialization; room-migration-jvm:2.8.5 is compiled against
// serialization 1.8.1, whose generated bundle serializers (e.g. FieldBundle$$serializer) call a
// GeneratedSerializer method absent from 1.7.3. By default AGP "consistent resolution" pins the
// androidTest classpath to the app runtime's serialization 1.7.3 (the Kotlin 2.4.21 toolchain's
// serialization-bom alignment), so MigrationTestHelper.createDatabase throws AbstractMethodError
// before any migration SQL runs. Force just the *AndroidTest classpaths to 1.8.1; this does not
// touch the APK, the app runtime classpath, or the load-bearing Kotlin pin — the shipped app
// declares no kotlinx-serialization and Room does not parse schema JSON at app runtime.
configurations.matching { it.name.contains("AndroidTest") }.configureEach {
    resolutionStrategy.force(
        "org.jetbrains.kotlinx:kotlinx-serialization-bom:1.8.1",
        "org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1",
        "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.8.1",
        "org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1",
        "org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.8.1",
    )
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.play.services.maps)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)

    // 3D rendering (Filament)
    implementation(libs.filament.android)
    implementation(libs.filament.utils.android)

    // Room (KSP)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.play.services.location)
    implementation(libs.arcore)
    implementation(libs.androidx.swiperefreshlayout)

    // Hilt (KSP)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    // (Optional for tests using Hilt)
    // kspAndroidTest(libs.hilt.compiler)
    // kspTest(libs.hilt.compiler)

    // Coroutines / DataStore / misc
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jmdns)

    // Socket.IO client for Reach RS2+ live data (navigation/stream_status broadcasts) now comes in
    // through :geokit-receiver-emlid (pinned to 1.0.1 for the Reach's EIO=3 protocol - see libs.versions.toml).

    // Android-free geodesy (ellipsoids, datum, projections, geoid, local frames, accuracy, heading)
    // geokit is the included build libs/ (settings.gradle.kts); Gradle substitutes these coordinates
    // with its projects, so no version is needed.
    implementation("io.github.pennstatecs.geokit:geokit-core")
    implementation("io.github.pennstatecs.geokit:geokit-gnss")
    implementation("io.github.pennstatecs.geokit:geokit-ar")
    implementation("io.github.pennstatecs.geokit:geokit-models")
    // Emlid Reach receiver status (HTTP API + socket.io) behind ReceiverDevice.
    implementation("io.github.pennstatecs.geokit:geokit-receiver-emlid")

    // Desugaring
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // --- Testing ---
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.mockito.core)
    // Pure-JVM unit tests: the mockable android.jar's org.json stubs return null under
    // unitTests.isReturnDefaultValues, so test against Android's own org.json API (android-json),
    // exactly as the geokit library modules do. Not org.json:json, which stays excluded above.
    testImplementation(libs.android.json)
    debugImplementation(libs.androidx.fragment.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    // Room migration testing (MigrationTestHelper)
    androidTestImplementation(libs.androidx.room.testing)

}

// KSP args
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
    arg("room.incremental", "true")
}

// Fail debug builds with a clear, actionable message when the shared debug keystore is missing,
// instead of a confusing keystore-not-found stack trace at signing time. Wired only to debug
// builds (preDebugBuild), so release builds are unaffected. Config-cache safe.
val verifyDebugKeystore = tasks.register("verifyDebugKeystore") {
    val keystore = sharedDebugKeystore
    val relativePath = keystore.relativeTo(rootProject.projectDir).path.replace('\\', '/')
    doFirst {
        if (!keystore.exists()) {
            throw GradleException(
                "Missing $relativePath. Generate it with the keytool command in " +
                    "docs/development-setup.md (\"Shared Debug Keystore for Google Maps\")."
            )
        }
    }
}

// Wire to the debug signing-validation task so the friendly error fires right before AGP would
// otherwise throw a confusing keystore-not-found error — and only when actually producing a signed
// debug build (assemble/install/Run). Compile-only and unit-test tasks don't require the keystore.
tasks.matching { it.name == "validateSigningDebug" }.configureEach {
    dependsOn(verifyDebugKeystore)
}

// ── Developer API documentation (Dokka v2) ─────────────────────────────────────
// Generates HTML developer reference for the `main` source set only (tests/generated code are
// excluded by default). Output: app/build/dokka/html. Run with `:app:dokkaGenerate`.
dokka {
    moduleName.set("SurReal AR Developer API")
    dokkaPublications.html {
        outputDirectory.set(layout.buildDirectory.dir("dokka/html"))
    }
    // AGP's built-in Kotlin integration can leave Dokka without discoverable Android source sets.
    // Define one explicit production source set; suppress any automatically discovered variants.
    dokkaSourceSets.configureEach {
        suppress.set(name != "surrealMain")
    }
    dokkaSourceSets.register("surrealMain") {
        displayName.set("Android")
        sourceRoots.from(file("src/main/java"), file("src/main/kotlin"))
        includes.from("dokka/module.md")
        // Dokka's JVM analyzer needs class JARs, not the Android AAR containers.
        val androidClassJars = configurations.named("debugCompileClasspath").map { configuration ->
            configuration.incoming.artifactView {
                attributes.attribute(
                    org.gradle.api.attributes.Attribute.of("artifactType", String::class.java),
                    "android-classes-jar"
                )
            }.files
        }
        classpath.from(androidClassJars)
        // Kotlin multiplatform JVM variants can expose ordinary JARs whose
        // nested types are not fully represented by the Android artifact view.
        // Retain original JAR artifacts as well; never pass raw AARs to Dokka.
        classpath.from(configurations.named("debugCompileClasspath").map { configuration ->
            configuration.filter { it.extension.equals("jar", ignoreCase = true) }
        })
        classpath.from(androidComponents.sdkComponents.bootClasspath)
        // Compiled application output supplies generated View Binding, R, BuildConfig
        // and other generated classes without documenting them as public source roots.
        // Task outputs preserve the dependency on compilation and avoid AGP-specific paths.
        classpath.from(tasks.named("compileDebugKotlin"))
        classpath.from(tasks.named("compileDebugJavaWithJavac"))
        classpath.from(tasks.named("processDebugResources"))
        sourceLink {
            localDirectory.set(file("src/main/java"))
            remoteUrl.set(URI("https://github.com/PennStateCS/GPS-App/tree/main/app/src/main/java"))
            remoteLineSuffix.set("#L")
        }
    }
    // Footer on every generated page. Provided by the built-in HTML output (dokka-base) — no extra
    // plugin required.
    pluginsConfiguration.html {
        footerMessage.set("Generated from the main branch. Developer reference only.")
    }
}
