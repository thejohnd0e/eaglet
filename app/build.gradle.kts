plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The owner's permanent key comes only from the environment. The debug key is for the emulator.
val signingEnv = listOf(
    "EAGLET_KEYSTORE_FILE",
    "EAGLET_KEYSTORE_PASSWORD",
    "EAGLET_KEY_ALIAS",
    "EAGLET_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }
val missingSigning: List<String> = signingEnv.filterValues { it == null }.keys.toList()

android {
    namespace = "com.thejohnd0e.eaglet"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.thejohnd0e.eaglet"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (missingSigning.isEmpty()) {
            create("owner") {
                storeFile = file(signingEnv.getValue("EAGLET_KEYSTORE_FILE")!!)
                storePassword = signingEnv.getValue("EAGLET_KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("EAGLET_KEY_ALIAS")
                keyPassword = signingEnv.getValue("EAGLET_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("owner")
        }
        // A debug build for real devices: signed with the release key, so an update keeps the profile.
        create("device") {
            initWith(getByName("debug"))
            signingConfig = signingConfigs.findByName("owner")
            matchingFallbacks += "debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The fake Eagle and SMB share are used by both JVM and device tests.
    sourceSets {
        getByName("test").kotlin.directories.add("src/sharedTest/java")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/java")
    }

    lint {
        // targetSdk 36 is deliberate until local network access is checked on API 37.
        disable += "OldTargetApi"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(17)
}

val checkOwnerSigning = tasks.register("checkOwnerSigning") {
    description = "Stops a device or release build when the permanent key is not set."
    val missing = missingSigning
    doFirst {
        if (missing.isNotEmpty()) throw GradleException("The permanent signing key is not set: ${missing.joinToString()}")
    }
}
tasks.configureEach {
    if (name == "preReleaseBuild" || name == "preDeviceBuild") dependsOn(checkOwnerSigning)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.smbj)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}
