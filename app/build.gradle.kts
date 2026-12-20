import java.net.URL
import java.security.MessageDigest
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.dparadox.vaultx"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dparadox.vaultx"
        minSdk = 26
        targetSdk = 34
        versionCode = 37
        versionName = "0.4.3"
        // TDLib ships ~20 MB of native code per CPU type; keep only what phones need.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("VAULTX_KEYSTORE") ?: "../mykeystore"
            storeFile = file(ks)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            // R8: code + resource shrinking. Rules live in proguard-rules.pro (app code and reflection-heavy
            // libraries are kept, everything else is shrunk). Obfuscation stays off so crash reports are readable.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // TDLib AAR may ship newer Kotlin metadata than the compiler
        freeCompilerArgs += "-Xskip-metadata-version-check"
    }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging {
        // Needed so libcloudflared.so is extracted to nativeLibraryDir and can be executed.
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}", "META-INF/INDEX.LIST", "META-INF/DEPENDENCIES",
                "META-INF/io.netty.versions.properties", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/versions/**", "**/module-info.class"
            )
        }
    }
}

// pdfbox-android pulls the old Bouncy Castle "jdk15to18" jars, which contain the same classes as the
// "jdk18on" jars used by the APK signer. Keep only the newer set, otherwise the build fails with duplicate classes.
configurations.all {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    val bom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    // Media compressor: video re-encoding (Transformer) and photo orientation (EXIF)
    implementation("androidx.media3:media3-transformer:1.3.1")
    implementation("androidx.media3:media3-effect:1.3.1")
    implementation("androidx.media3:media3-common:1.3.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // PDF tools: merge / split that keep text and links (Apache 2.0)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    implementation("io.coil-kt:coil-compose:2.6.0")
    implementation("io.coil-kt:coil-video:2.6.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-cio:2.3.12")
    implementation("io.ktor:ktor-server-partial-content:2.3.12")
    implementation("org.slf4j:slf4j-nop:2.0.13")

    // TDLib 1.8.61 prebuilt for Android (JitPack). Same artifact as Paradox Uploader, which is known to work.
    implementation("com.github.fazilus:tdlib-android:1.8.61")

    // Pure-JVM SSH client used for the localhost.run tunnel fallback (no native binary, uses Android DNS)
    implementation("com.github.mwiede:jsch:0.2.26") // pinned (was dynamic 0.2.+); last 0.2.x release

    // Shizuku: optional system file access (Android/data) without root
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // App clone + APK sign: binary manifest/resources.arsc rewrite (ARSCLib),
    // V1/V2/V3 signing (AOSP apksig), self-signed cert generation (Bouncy Castle PKIX)
    implementation("io.github.reandroid:ARSCLib:1.4.0")
    implementation("com.android.tools.build:apksig:8.5.2")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    implementation("org.apache.commons:commons-compress:1.26.2")
    implementation("org.tukaani:xz:1.9")
}

// ---------------------------------------------------------------------------
// Auto-download cloudflared (ARM64) at build time and package it as lib/arm64-v8a/libcloudflared.so.
// - Output goes to build/generated/cloudflared (registered with AGP, so task ordering is correct).
// - If you put your own binary at app/src/main/jniLibs/arm64-v8a/libcloudflared.so, the download is skipped.
// - HARDENED (fork): version is PINNED and the download is verified against a known SHA-256.
//   A hash mismatch fails the build (fail closed) instead of packaging an unverified binary.
//   To update: bump CLOUDFLARED_VERSION and CLOUDFLARED_SHA256 together from the official
//   cloudflare/cloudflared release notes checksum list.
// - If the download itself fails (offline), the build continues without the tunnel binary.
// ---------------------------------------------------------------------------
abstract class FetchCloudflaredTask : DefaultTask() {
    companion object {
        const val CLOUDFLARED_VERSION = "2026.12.2"
        const val CLOUDFLARED_SHA256 = "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947"
        fun sha256Hex(f: File): String =
            MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    }

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Internal
    abstract val manualFile: RegularFileProperty

    init {
        outputs.upToDateWhen {
            val f = outputDir.get().file("arm64-v8a/libcloudflared.so").asFile
            // Only reuse a previously downloaded binary if it still matches the pinned hash.
            f.exists() && f.length() > 1_000_000 && sha256Hex(f) == CLOUDFLARED_SHA256
        }
    }

    @TaskAction
    fun fetch() {
        if (manualFile.get().asFile.exists()) {
            println("cloudflared: using manual binary, download skipped")
            return
        }
        val dir = outputDir.get().dir("arm64-v8a").asFile
        dir.mkdirs()
        val out = File(dir, "libcloudflared.so")
        val tmp = File(dir, "libcloudflared.so.tmp")
        val url = URL("https://github.com/cloudflare/cloudflared/releases/download/$CLOUDFLARED_VERSION/cloudflared-linux-arm64")
        try {
            url.openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
            tmp.delete(); out.delete()
            logger.warn("cloudflared download skipped (${e.message}). Public share links via cloudflared will be unavailable.")
            return
        }
        val actual = sha256Hex(tmp)
        if (actual != CLOUDFLARED_SHA256) {
            tmp.delete(); out.delete()
            throw GradleException(
                "cloudflared $CLOUDFLARED_VERSION SHA-256 mismatch: expected $CLOUDFLARED_SHA256, got $actual. " +
                "Refusing to package an unverified binary."
            )
        }
        tmp.renameTo(out)
        println("cloudflared $CLOUDFLARED_VERSION downloaded and SHA-256 verified: ${out.length() / 1024} KB")
    }
}

val fetchCloudflared = tasks.register<FetchCloudflaredTask>("fetchCloudflared") {
    outputDir.set(layout.buildDirectory.dir("generated/cloudflared"))
    manualFile.set(layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libcloudflared.so"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(fetchCloudflared, FetchCloudflaredTask::outputDir)
    }
}
