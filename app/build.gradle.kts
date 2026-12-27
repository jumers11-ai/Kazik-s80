plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kazik.diagvolvo"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kazik.diagvolvo"
        minSdk = 24
        targetSdk = 34
        versionCode = 12
        versionName = "2.1"
    }

    // Stały klucz, dzięki któremu nową wersję instaluje się na starą. Hasło jest tylko w sekretach GitHuba.
    val keyPassword = System.getenv("KEY_PASSWORD").orEmpty()
    if (keyPassword.isNotEmpty()) signingConfigs.create("kazik") {
        storeFile = rootProject.file("signing/kazik.p12")
        storeType = "PKCS12"
        storePassword = keyPassword
        keyAlias = "kazik"
        this.keyPassword = keyPassword
    }

    buildTypes {
        debug {
            signingConfigs.findByName("kazik")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
