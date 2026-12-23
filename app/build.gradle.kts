import com.android.build.api.artifact.SingleArtifact
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room3)
}

android {
    namespace = "dev.myvault"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    defaultConfig {
        applicationId = "br.com.heavygo.maivault"
        minSdk = 33
        targetSdk = 37
        versionCode = 2
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Personal release key (ADR 0020, D4): a PKCS#12 file in the git-ignored signing/ folder,
    // never versioned. signing/release.sh passes its path and alias with -P and the password
    // only through the environment (`read -s`, no configuration cache). Without the password
    // the release stays unsigned, so `check assembleRelease` keeps working without the key.
    val releaseStoreFile = providers.gradleProperty("myvault.release.storeFile").orNull
    val releaseStorePassword = providers.environmentVariable("MYVAULT_KEYSTORE_PASSWORD").orNull
    val releaseSigning =
        if (releaseStoreFile != null && !releaseStorePassword.isNullOrEmpty()) {
            signingConfigs.create("release") {
                storeFile = file(releaseStoreFile)
                storeType = "pkcs12"
                storePassword = releaseStorePassword
                keyAlias = providers.gradleProperty("myvault.release.keyAlias").getOrElse("myvault")
                // PKCS#12 keeps a single password for the store and the key.
                keyPassword = releaseStorePassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        } else {
            null
        }

    buildTypes {
        debug {
            // Debug installs next to the personal release (ADR 0020, D3): the instrumented
            // suite wipes its vault and never touches br.com.heavygo.maivault.
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = releaseSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Single device, arm64 only (ADR 0019, D5); debug keeps every ABI for emulators.
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Version shown in Settings > Sobre without a PackageManager call (ADR 0019).
        buildConfig = true
    }

    // No dependency metadata block signed into the APK/AAB (ADR 0019): nothing is uploaded to a store.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        // Version-freshness checks query remote repositories and are handled
        // manually when updating the version catalog.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        // The release ships arm64-v8a only, for the single target phone (ADR 0019, D5).
        disable += "ChromeOsAbiSupport"
    }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

// A limited heap makes the streaming tests meaningful: a 512 MiB import must
// not fit in memory (ADR 0011, MediaImporterTest).
tasks.withType<Test>().configureEach {
    maxHeapSize = "256m"
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    // Align transitive kotlinx versions with kotlinx-coroutines-test and room3-testing:
    // the instrumented test APK resolves shared libraries against the app's runtime classpath.
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.androidx.room3.runtime)
    implementation(libs.sqlcipher.android)
    implementation(libs.tink.android)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.biometric.compose)
    // Image loading without the singleton `coil` artifact and without network modules (ADR 0013, D1).
    implementation(libs.coil.core)
    implementation(libs.coil.compose.core)
    // Paging without paging-runtime (RecyclerView/LiveData) and without room3-paging (ADR 0014, D1/D2).
    implementation(libs.androidx.paging.common)
    implementation(libs.androidx.paging.compose)
    // Video: ExoPlayer and the Compose surface/state holders only; no media3-ui (Views), no
    // media3-ui-compose-material3, no session or network data sources (ADR 0016, D1).
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)
    ksp(libs.androidx.room3.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.paging.testing)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room3.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.paging.testing)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

/**
 * Fails the build when the merged manifest of a variant requests a forbidden
 * permission or enables backup. Dependencies can add permissions through
 * manifest merging, so the merged output is checked rather than the source.
 */
abstract class VerifyManifestPrivacyTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** Every requested permission must be in this set (ADR 0009: USE_BIOMETRIC; ADR 0019: HIDE_OVERLAY_WINDOWS). */
    @get:Input
    abstract val allowedPermissions: SetProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val forbiddenPermissions =
            setOf(
                "android.permission.INTERNET",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.MANAGE_EXTERNAL_STORAGE",
                "android.permission.MANAGE_MEDIA",
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
                "android.permission.ACCESS_MEDIA_LOCATION",
            )
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(mergedManifest.get().asFile)
        val problems = mutableListOf<String>()

        val requested =
            listOf("uses-permission", "uses-permission-sdk-23").flatMap { tag ->
                val nodes = document.getElementsByTagName(tag)
                (0 until nodes.length).map { index ->
                    (nodes.item(index) as org.w3c.dom.Element).getAttributeNS(androidNs, "name")
                }
            }
        requested.filter { it in forbiddenPermissions }.forEach { problems += "forbidden permission: $it" }
        requested
            .filter { it !in forbiddenPermissions && it !in allowedPermissions.get() }
            .forEach { problems += "permission not in the allowlist: $it" }

        val application = document.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        if (application.getAttributeNS(androidNs, "allowBackup") != "false") {
            problems += "android:allowBackup must be \"false\""
        }
        if (application.getAttributeNS(androidNs, "dataExtractionRules").isEmpty()) {
            problems += "android:dataExtractionRules must be declared"
        }

        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(
            buildString {
                appendLine("requested permissions:")
                requested.sorted().forEach { appendLine("  $it") }
                appendLine("problems: ${problems.size}")
                problems.forEach { appendLine("  $it") }
            },
        )
        if (problems.isNotEmpty()) {
            throw GradleException("Manifest privacy check failed:\n" + problems.joinToString("\n"))
        }
    }
}

/**
 * Fails when the variant's runtime classpath contains a library that is not
 * listed in the in-app third-party notice (ADR 0019, D4): a new dependency
 * must be added to `res/raw/third_party_components.txt` with its license
 * before it can ship. Platforms (BOMs) and Kotlin Multiplatform root modules
 * (which only redirect to the `-android`/`-jvm` artifact) carry no code and
 * are skipped. Versions are not part of the check.
 */
abstract class VerifyThirdPartyNoticesTask : DefaultTask() {
    @get:Input
    abstract val libraries: SetProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notice: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val coordinate = Regex("^([A-Za-z0-9_.\\-]+:[A-Za-z0-9_.\\-]+)\\s")
        val listed =
            notice
                .get()
                .asFile
                .readLines()
                .mapNotNull { line -> coordinate.find(line)?.groupValues?.get(1) }
                .toSet()
        val shipped = libraries.get()
        val missing = (shipped - listed).sorted()
        val stale = (listed - shipped).sorted()
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText(
            buildString {
                appendLine("libraries on the runtime classpath: ${shipped.size}")
                appendLine("missing from the notice: ${missing.size}")
                missing.forEach { appendLine("  $it") }
                appendLine("listed but not shipped (informational): ${stale.size}")
                stale.forEach { appendLine("  $it") }
            },
        )
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Libraries missing from res/raw/third_party_components.txt:\n" + missing.joinToString("\n"),
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        val verifyTask =
            tasks.register<VerifyManifestPrivacyTask>("verify${variantName}ManifestPrivacy") {
                group = "verification"
                description =
                    "Checks the merged ${variant.name} manifest for forbidden permissions and backup settings."
                mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                allowedPermissions.set(
                    setOf(
                        "android.permission.USE_BIOMETRIC",
                        // Window.setHideOverlayWindows in MainActivity (ADR 0019, D6).
                        "android.permission.HIDE_OVERLAY_WINDOWS",
                        // Signature permission that androidx.core declares for non-exported receivers.
                        "${variant.applicationId.get()}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                    ),
                )
                report.set(layout.buildDirectory.file("reports/manifest-privacy/${variant.name}.txt"))
            }
        tasks.named("check") { dependsOn(verifyTask) }
        tasks.configureEach {
            if (name == "assemble$variantName") dependsOn(verifyTask)
        }

        if (variant.buildType == "release") {
            val runtime = variant.runtimeConfiguration
            val noticesTask =
                tasks.register<VerifyThirdPartyNoticesTask>("verify${variantName}ThirdPartyNotices") {
                    group = "verification"
                    description = "Checks that every library shipped in ${variant.name} is in the in-app notice."
                    libraries.set(
                        runtime.incoming.resolutionResult.rootComponent.map { root ->
                            collectComponents(root)
                                .filter { component ->
                                    val id = component.id
                                    id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                                        component.variants.none { v ->
                                            v.externalVariant.isPresent ||
                                                v.attributes
                                                    .getAttribute(
                                                        org.gradle.api.attributes.Attribute.of(
                                                            "org.gradle.category",
                                                            String::class.java,
                                                        ),
                                                    )?.let { it == "platform" || it == "enforced-platform" } == true
                                        }
                                }.map { component ->
                                    (component.id as org.gradle.api.artifacts.component.ModuleComponentIdentifier)
                                        .moduleIdentifier
                                        .toString()
                                }.toSet()
                        },
                    )
                    notice.set(layout.projectDirectory.file("src/main/res/raw/third_party_components.txt"))
                    report.set(layout.buildDirectory.file("reports/third-party/${variant.name}.txt"))
                }
            tasks.named("check") { dependsOn(noticesTask) }
            tasks.configureEach {
                if (name == "assemble$variantName") dependsOn(noticesTask)
            }
        }
    }
}

/** Every component reachable from [root] in a resolved graph. */
fun collectComponents(
    root: org.gradle.api.artifacts.result.ResolvedComponentResult,
): Sequence<org.gradle.api.artifacts.result.ResolvedComponentResult> {
    val seen = linkedSetOf<org.gradle.api.artifacts.result.ResolvedComponentResult>()
    val queue = ArrayDeque(listOf(root))
    while (queue.isNotEmpty()) {
        val next = queue.removeFirst()
        if (!seen.add(next)) continue
        next.dependencies
            .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
            .forEach { queue.addLast(it.selected) }
    }
    return seen.asSequence()
}
