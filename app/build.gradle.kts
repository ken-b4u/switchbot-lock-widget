plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.kenb4u.lockwidget"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.kenb4u.lockwidget"
        // BLE のアドレスの種類を読む BluetoothDevice.getAddressType() が API 35 から
        minSdk = 35
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        // 新しい版の有無は日によって変わり、ビルドの結果が再現しなくなるため検査しない
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
