import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import org.gradle.api.tasks.testing.Test
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
    alias(libs.plugins.ksp.plugin)
    alias(libs.plugins.google.services)
    alias(libs.plugins.crashlytics)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi.plugin)
    alias(libs.plugins.compose.compiler)
}
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) localProperties.load(FileInputStream(localPropertiesFile))

android {
    namespace = "com.weathersync"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.weathersync"
        buildConfigField("boolean", "MULTIPASS_PLANNER", providers.gradleProperty("benchmarkMultipass").orNull.toBoolean().toString())
        minSdk = 28
        targetSdk = 34
        versionCode = 20
        versionName = "1.0.0-release"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        buildConfigField("String", "WEB_CLIENT_ID", "\"${localProperties.getProperty("WEB_CLIENT_ID", "")}\"")
        buildConfigField("String", "GEMINI_API_KEY", "\"\"")
        buildConfigField("String", "OPENAI_API_KEY", "\"\"")
        buildConfigField("String", "INTERSTITIAL_AD_UNIT_ID", "\"${localProperties.getProperty("INTERSTITIAL_AD_UNIT_ID")}\"")
        buildConfigField("String", "HOME_PROMO_AD_UNIT_ID", "\"${localProperties.getProperty("HOME_PROMO_AD_UNIT_ID")}\"")
        buildConfigField("String", "ACTIVITY_PLANNING_PROMO_AD_UNIT_ID", "\"${localProperties.getProperty("ACTIVITY_PLANNING_PROMO_AD_UNIT_ID")}\"")
    }
    buildFeatures.buildConfig = true
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    buildTypes {
        release {
            isDebuggable = false
            configure<CrashlyticsExtension> {
                nativeSymbolUploadEnabled = true
                unstrippedNativeLibsDir = file("${project.buildDir}/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib")
            }
            ndk.debugSymbolLevel = "FULL"
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("localDemo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".localdemo"
            matchingFallbacks += "debug"
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            configure<CrashlyticsExtension> {
                mappingFileUploadEnabled = false
                nativeSymbolUploadEnabled = false
            }
            ndk.abiFilters += setOf("arm64-v8a", "x86_64")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            listOf(
                "WEB_CLIENT_ID",
                "GEMINI_API_KEY",
                "OPENAI_API_KEY",
                "INTERSTITIAL_AD_UNIT_ID",
                "HOME_PROMO_AD_UNIT_ID",
                "ACTIVITY_PLANNING_PROMO_AD_UNIT_ID"
            ).forEach { buildConfigField("String", it, "\"\"") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.tracing)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    // Navigation
    implementation(libs.navigation.compose)

    implementation(libs.kotlinx.serialization.json)

    // Google auth
    implementation(libs.play.services.auth)

    // firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    debugImplementation(libs.firebase.crashlytics.ndk)
    releaseImplementation(libs.firebase.crashlytics.ndk)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)

    // location
    implementation(libs.play.services.location)

    // permissions
    implementation(libs.accompanist.permissions)

    // ktor
    implementation(libs.ktor.client.android)
    implementation(libs.ktor.client.json)
    implementation(libs.ktor.client.serialization)
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.client.logging)
    implementation(libs.ktor.client.cio)
    testImplementation(libs.ktor.client.mock)
    implementation(libs.ktor.client.content.negotiation)

    // room
    implementation(libs.room.runtime)
    androidTestImplementation(libs.androidx.espresso.intents)
    ksp(libs.room.compiler)
    implementation(libs.room.ktx)
    implementation(libs.gson)

    // datastore
    implementation(libs.datastore.preferences)

    // DI
    implementation(libs.koin)

    // AI
    implementation(libs.litertlm)
    implementation(libs.generative.ai)
    implementation(libs.openai.client)

    implementation(libs.splashscreen)
    implementation(libs.play.integrity)
    implementation(libs.appcheck.debug)

    // Billing
    implementation(libs.billing.client)

    // Ads
    implementation(libs.play.services.ads)

    // In-app review
    implementation(libs.play.review)
    implementation(libs.play.review.ktx)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.androidx.junit.ktx)
    testImplementation(libs.androidx.espresso.intents)
    testImplementation(libs.room.testing)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockk.agent)
    testImplementation(libs.mockk.android)
    testImplementation(libs.ui.test.junit)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    // A small testing library for kotlinx.coroutines Flow
    testImplementation(libs.turbine)
    testImplementation(libs.navigation.testing)


    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

tasks.matching { it.name == "processLocalDemoGoogleServices" }.configureEach {
    enabled = false
}

configurations.configureEach {
    if (name == "localDemoRuntimeClasspath") {
        exclude(group = "com.google.firebase")
        exclude(group = "com.google.ai.client.generativeai")
        exclude(group = "com.aallam.openai")
        exclude(group = "com.android.billingclient")
        exclude(group = "com.google.android.play")
        exclude(group = "com.google.android.gms", module = "play-services-auth")
        exclude(group = "com.google.android.gms", module = "play-services-ads")
    }
}

tasks.withType<Test>().configureEach {
    if (name == "testLocalDemoUnitTest") {
        filter.includeTestsMatching("com.weathersync.features.activityPlanning.local.*")
    }
}
