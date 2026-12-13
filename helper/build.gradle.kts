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
        versionCode = 10
        versionName = "1.0"
    }

    // 서명: 빌드할 때마다 같은 열쇠로 서명해야 새 버전을 지우지 않고 덮어 설치할 수 있음
    // 열쇠와 비밀번호는 저장소에 두지 않고 GitHub Secrets에서 받음
    //  - 빌드 컴퓨터가 Secrets의 SIGNING_KEYSTORE_B64 를 풀어 helper/signing.keystore 로 만들어 둠
    //  - 비밀번호는 환경 변수 SIGNING_PASSWORD 로 받음
    // 열쇠 파일이 없으면(Secrets 미등록, 다른 사람이 직접 빌드) 안드로이드 기본 시험용 열쇠로 서명
    val fixedKeystore = file("signing.keystore")
    signingConfigs {
        if (fixedKeystore.exists()) {
            create("fixed") {
                storeFile = fixedKeystore
                storePassword = System.getenv("SIGNING_PASSWORD")
                keyAlias = "navihelper"
                keyPassword = System.getenv("SIGNING_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("debug") {
            // 고정 열쇠가 있을 때만 그 열쇠로 서명
            signingConfigs.findByName("fixed")?.let { signingConfig = it }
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
