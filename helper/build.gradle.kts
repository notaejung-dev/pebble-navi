// 폰 도우미 앱(길안내 도우미) 빌드 설정
plugins {
    id("com.android.application")
}

android {
    namespace = "dev.notaejung.navihelper"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.notaejung.navihelper"
        minSdk = 26          // 안드로이드 8 이상
        targetSdk = 35
        versionCode = 4
        versionName = "0.4"
    }

    // 서명: 빌드할 때마다 같은 열쇠로 서명해야 새 버전을 지우지 않고 덮어 설치할 수 있음
    // (빌드 컴퓨터가 ci/signing.keystore.b64 를 풀어 helper/signing.keystore 로 만들어 둠)
    signingConfigs {
        create("fixed") {
            storeFile = file("signing.keystore")
            storePassword = "navihelper"
            keyAlias = "navihelper"
            keyPassword = "navihelper"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // 시계 앱과 주고받기 (Pebble 앱 ↔ 이 앱): PebbleKit Android 2
    implementation("io.rebble.pebblekit2:client:1.3.2")
}

// 코틀린 컴파일 대상: 자바 17
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
