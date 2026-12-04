plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.btbattery"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.btbattery"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "5.0"
        manifestPlaceholders["btBatteryAppLabel"] = "耳机电量"
    }

    buildTypes {
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            manifestPlaceholders["btBatteryAppLabel"] = "耳机电量预览"
            matchingFallbacks.add("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
