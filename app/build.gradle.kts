plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.motif.player"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "app.motif.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        ndk.abiFilters += listOf("arm64-v8a", "x86_64")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    if (providers.gradleProperty("motif.isolatedQa").orNull == "true") {
        buildTypes.getByName("debug").applicationIdSuffix = ".verify"
        sourceSets.getByName("debug").manifest.srcFile("src/isolatedQa/AndroidManifest.xml")
    }

    buildTypes {
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isProfileable = true
            matchingFallbacks += "release"
            if (providers.gradleProperty("motif.collectBaselineProfile").orNull == "true") {
                isShrinkResources = false
                isMinifyEnabled = false
            }
        }
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

dependencies {
    implementation(project(":designsystem"))
    implementation(project(":library"))
    implementation(project(":playback"))
    implementation(project(":lyrics"))
    implementation(project(":import"))
    implementation(project(":download"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.ui)
    implementation(libs.bundles.runtime)
    implementation(libs.androidx.palette)
    implementation(libs.androidx.profiles)
    implementation(libs.paging.compose)
    implementation(libs.coil.network)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.bundles.compose.test)
    androidTestImplementation(libs.media3.common)
    androidTestImplementation(libs.media3.session)
    androidTestImplementation(libs.guava)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
