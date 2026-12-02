plugins {
    // build.gradle.kts의 toolchain이 요구하는 JDK가 PC에 없으면 foojay API로 찾아 내려받는다.
    // 이 플러그인이 없으면 Gradle은 설치된 JDK 중에서만 고르고, 없으면 빌드가 실패한다.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "server"
