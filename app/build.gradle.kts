plugins {
    id("com.android.application")
}

android {
    namespace = "com.hacknyang.pvm"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.hacknyang.pvm"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-techcheck"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all {
            // Argon2id at 64 MiB needs headroom in the test JVM.
            it.maxHeapSize = "1g"
            it.systemProperty("pvm.interopDir", layout.buildDirectory.dir("interop").get().asFile.path)
        }
    }
}

dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("app.keemobile:kotpass:0.13.0")
    implementation("com.squareup.okio:okio:3.15.0")
    implementation("androidx.biometric:biometric:1.4.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test-junit"))
}
