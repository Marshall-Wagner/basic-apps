plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.montb.basicphone"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.montb.basicphone"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.4"

        // ROG Phone 6 is arm64 only.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // AGP 9 compiles Kotlin itself (no kotlin-android plugin), and the Kotlin JVM target
    // follows targetCompatibility above, so there is no separate kotlinOptions block.
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)

    // Local JVM unit tests (voicemail-number matching, spam-hint labels). Run: ./gradlew test
    testImplementation("junit:junit:4.13.2")
}
