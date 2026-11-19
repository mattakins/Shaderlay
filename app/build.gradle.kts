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
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    val toolchain = "$home/.rustup/toolchains/stable-${if (System.getProperty("os.arch") == "aarch64") "aarch64" else "x86_64"}-apple-darwin/bin"
    environment("PATH", "$toolchain:$home/.cargo/bin:/opt/homebrew/bin:/usr/local/bin:" + System.getenv("PATH"))
    commandLine(
        "$toolchain/cargo", "ndk",
        "-t", "arm64-v8a", "-P", "30",
        "-o", outDir.absolutePath,
        "build", "--release",
    )
}

tasks.named("preBuild") { dependsOn(buildEngine) }
