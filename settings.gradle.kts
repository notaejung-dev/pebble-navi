// 프로젝트 설정: 플러그인·라이브러리를 받을 저장소와 모듈 목록
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "pebble-navi"
include(":helper")    // 폰 도우미 앱 (태정님 폰에 설치)
include(":fakenmap")  // 자동 시험용 가짜 네이버지도 알림 앱 (빌드 컴퓨터의 가상 폰에서만 사용)
