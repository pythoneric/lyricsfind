import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Google's test ads. Debug builds always use them: tapping your own real ads can get the AdMob
// account suspended.
val testAdmob = mapOf(
    "appId" to "ca-app-pub-3940256099942544~3347511713",
    "bannerId" to "ca-app-pub-3940256099942544/9214589741",
    "interstitialId" to "ca-app-pub-3940256099942544/1033173712",
)
// Release builds take the real AdMob IDs from admob.properties when it exists. See README.
val admobProps = Properties().apply {
    val f = rootProject.file("admob.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun admob(key: String, release: Boolean) =
    (if (release) admobProps.getProperty(key) else null) ?: testAdmob.getValue(key)

// Release signing is read from keystore.properties (git-ignored) when it exists. See README.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.biteric.songfixer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.biteric.songfixer"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "0.8.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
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
            manifestPlaceholders["admobAppId"] = admob("appId", release = false)
            buildConfigField("String", "ADMOB_BANNER_ID", "\"${admob("bannerId", release = false)}\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"${admob("interstitialId", release = false)}\"")
        }
        release {
            manifestPlaceholders["admobAppId"] = admob("appId", release = true)
            buildConfigField("String", "ADMOB_BANNER_ID", "\"${admob("bannerId", release = true)}\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"${admob("interstitialId", release = true)}\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// SongFixer-debug.apk / SongFixer-release.apk
android.applicationVariants.all {
    val variantName = buildType.name
    outputs.all {
        (this as BaseVariantOutputImpl).outputFileName = "SongFixer-$variantName.apk"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.play.services.ads)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jaudiotagger)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.room.testing)
}
