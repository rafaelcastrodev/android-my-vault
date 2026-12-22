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
        applicationId = "dev.myvault"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        // Version-freshness checks query remote repositories and are handled
        // manually when updating the version catalog.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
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

    /** Every requested permission must be in this set (ADR 0009: only USE_BIOMETRIC was added in M4). */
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
    }
}
