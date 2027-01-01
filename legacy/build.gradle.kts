/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 只共享与 Android 版本无关的协议、图标和两首内置配乐。
val shared = layout.buildDirectory.dir("generated/legacyShared")
val prepareLegacySources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main")) {
        include("java/com/nasphoto/tv/data/fn/FnOsCrypto.kt",
            "java/com/nasphoto/tv/data/fn/FnOsSigner.kt",
            "java/com/nasphoto/tv/data/fn/FnOsReqId.kt",
            "java/com/nasphoto/tv/data/fn/NasAddress.kt",
            "java/com/nasphoto/tv/data/MediaUrls.kt",
            "java/com/nasphoto/tv/data/model/RawExtensions.kt",
            "res/mipmap-*/ic_launcher.png", "res/drawable/app_banner.png",
            "res/raw/slide_dawn.m4a", "res/raw/slide_breeze.m4a")
    }
    into(shared)
}
tasks.named("preBuild").configure { dependsOn(prepareLegacySources) }

android {
    namespace = "com.nasphoto.tv.legacy"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.nasphoto.tv.legacy"
        minSdk = 14
        targetSdk = 34
        versionCode = 24
        versionName = "1.2.18"
    }
    sourceSets.getByName("main") {
        java.srcDir(shared.map { it.dir("java") })
        res.srcDir(shared.map { it.dir("res") })
    }
    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
        create("release") {
            val key = rootProject.file("keystore/release.jks")
            val pass = rootProject.file("keystore/pass.txt")
            if (key.exists() && pass.exists()) {
                storeFile = key
                storePassword = pass.readText().trim()
                keyAlias = "nasphototv"
                keyPassword = storePassword
            }
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    buildTypes.getByName("release") {
        signingConfig = signingConfigs.getByName("release")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
