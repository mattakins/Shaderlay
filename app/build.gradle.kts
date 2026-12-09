import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.shaderlay.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.shaderlay.app"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0-alpha.1"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Release signing comes from a git-ignored keystore.properties (storeFile, storePassword,
    // keyAlias, keyPassword). Without it, release builds come out unsigned rather than signed
    // with the debug key, which anyone can sign updates with.
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }
    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    androidResources {
        // Shader sources and LUTs must stay uncompressed-agnostic; keep everything.
        ignoreAssetsPattern = "!.git:!.DS_Store"
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Build the Rust engine with cargo-ndk and drop it into jniLibs.
val buildEngine by tasks.registering(Exec::class) {
    val engineDir = rootProject.file("engine")
    val outDir = file("src/main/jniLibs")
    inputs.dir(engineDir.resolve("src"))
    inputs.file(engineDir.resolve("Cargo.toml"))
    outputs.dir(outDir)
    workingDir = engineDir
    val home = System.getProperty("user.home")
    val ndkDir = android.ndkDirectory
    environment("ANDROID_NDK_HOME", ndkDir.absolutePath)
    // glslang and SPIRV-Cross are C++ and need the shared C++ runtime next to the engine.
    doLast {
        val host = ndkDir.resolve("toolchains/llvm/prebuilt").listFiles()!!.first()
        copy {
            from(host.resolve("sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"))
            into(outDir.resolve("arm64-v8a"))
        }
    }
    // Prefer rustup's stable toolchain directly: a Homebrew rustc earlier on PATH can be too old.
    val toolchain = File("$home/.rustup/toolchains").listFiles()
        ?.firstOrNull { it.name.startsWith("stable-") }?.resolve("bin")
    val cargo = listOfNotNull(toolchain?.resolve("cargo"), File("$home/.cargo/bin/cargo"))
        .firstOrNull { it.exists() }?.absolutePath ?: "cargo"
    environment("PATH", listOfNotNull(toolchain?.path, "$home/.cargo/bin", System.getenv("PATH")).joinToString(":"))
    commandLine(
        cargo, "ndk",
        "-t", "arm64-v8a", "-P", "30",
        "-o", outDir.absolutePath,
        "build", "--release",
    )
}

tasks.named("preBuild") { dependsOn(buildEngine) }
