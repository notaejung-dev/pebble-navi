// 자동 시험용 가짜 네이버지도 앱 빌드 설정 (태정님 폰에는 설치하지 않음)
// 도우미는 패키지 이름 com.nhn.android.nmap 의 알림만 읽으므로, 시험용으로 같은 이름을 씀
plugins {
    id("com.android.application")
}

android {
    namespace = "dev.notaejung.fakenmap"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.nhn.android.nmap"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// 코틀린 컴파일 대상: 자바 17
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
