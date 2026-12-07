plugins {
    id("com.android.application")
    // AGP 9 compiles Kotlin itself (built-in Kotlin), so org.jetbrains.kotlin.android is gone.
    // The Compose compiler plugin still has to be applied explicitly.
    id("org.jetbrains.kotlin.plugin.compose")
}

// Payload = kernel module + owly. Produced by the kernel/userspace CI (see README).
val payloadDir = file(providers.gradleProperty("payload.dir").orElse("../payload").get())
val payloadAssets = layout.buildDirectory.dir("generated/payloadAssets")

val syncPayload by tasks.registering(Copy::class) {
    from(payloadDir) { include("metroid-airdrop.ko", "owly") }
    // single source of truth for the compat gate, shared with the kernel build (see kernel/abi/)
    from(file("../../kernel/abi/supported.json"))
    into(payloadAssets)
    doFirst {
        val missing = listOf("metroid-airdrop.ko", "owly").filter { !File(payloadDir, it).isFile }
        if (missing.isNotEmpty() && !providers.gradleProperty("allowEmptyPayload").isPresent) {
            throw GradleException(
                "Missing payload file(s) in $payloadDir: $missing. " +
                    "Copy metroid-airdrop.ko and owly there, or pass -PallowEmptyPayload (UI-only build)."
            )
        }
    }
}

android {
    namespace = "com.namvunhatle.metroidairdrop"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.namvunhatle.metroidairdrop"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        // CI may provide a real keystore through env vars; otherwise the debug key is used.
        val ks = System.getenv("ANDROID_KEYSTORE_FILE")
        if (ks != null && file(ks).isFile) {
            create("ci") {
                storeFile = file(ks)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("ci") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // AGP 9 rejects Provider instances in the SourceSet API; resolve to a File.
    // The syncPayload task wiring below still guarantees it is populated first.
    sourceSets["main"].assets.srcDir(payloadAssets.get().asFile)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Built-in Kotlin takes jvmTarget from compileOptions.targetCompatibility (17).
    buildFeatures { compose = true }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        // payload binaries must stay byte-identical
        jniLibs { useLegacyPackaging = false }
    }
    androidResources { noCompress += listOf("ko", "") }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(syncPayload) }
tasks.matching { it.name.contains("lintVital", true) || it.name.contains("lintAnalyze", true) }.configureEach { dependsOn(syncPayload) }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    testImplementation("junit:junit:4.13.2")
}
