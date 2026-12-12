// 전체 공통: 안드로이드·코틀린 플러그인 버전
plugins {
    id("com.android.application") version "9.5.2" apply false
    // AGP 9는 코틀린을 내장으로 쓰지만, 내장 코틀린 버전을 2.4로 맞추려고 목록에만 올려 둠
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}
