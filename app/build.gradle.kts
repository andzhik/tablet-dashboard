plugins {
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "dev.tabletdashboard"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.tabletdashboard"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // The only target is one sideloaded tablet, so store and localisation checks don't apply.
        disable += setOf("SetTextI18n", "HardcodedText")
    }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.protobuf:protobuf-javalite:4.37.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
