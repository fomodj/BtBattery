plugins {
    id("com.android.application") version "9.1.1"
}

android {
    namespace = "com.fomodj.bc1battery"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fomodj.bc1battery"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
