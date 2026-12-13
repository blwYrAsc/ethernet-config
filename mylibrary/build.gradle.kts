//plugins {
//    id("com.android.library")
//}
//
//android {
//    namespace = "com.example.mylibrary"
//    compileSdk {
//        version = release(37)
//    }
//
//    defaultConfig {
//        minSdk = 24
//
//        testInstrumentationRunner = "android.support.test.runner.AndroidJUnitRunner"
//    }
//    compileOptions {
//        sourceCompatibility = JavaVersion.VERSION_11
//        targetCompatibility = JavaVersion.VERSION_11
//    }
//    buildToolsVersion = "36.0.0"
//
//}
//
//dependencies {
//    implementation("com.android.support:appcompat-v7:28.0.0")
//    testImplementation("junit:junit:4.13.2")
//    androidTestImplementation("com.android.support.test.espresso:espresso-core:3.0.2")
//    androidTestImplementation("com.android.support.test:runner:1.0.2")
//}
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ethconfig.mylibrary"
    compileSdk = 34

    defaultConfig {
        minSdk = 31
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}