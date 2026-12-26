plugins {
    kotlin("jvm") version "2.4.21"
    // Spring은 프록시를 만들려고 클래스를 상속한다. Kotlin 클래스는 기본이 final이라,
    // 이 플러그인이 @Component·@Configuration 등이 붙은 클래스를 자동으로 open으로 바꾼다.
    kotlin("plugin.spring") version "2.4.21"
    // JPA는 엔티티를 기본 생성자로 만든 뒤 필드를 채운다. Kotlin 클래스에는 기본 생성자가 없어서,
    // 이 플러그인이 @Entity·@Embeddable·@MappedSuperclass 클래스에 (코드에서는 부를 수 없는) 기본 생성자를 만들어 준다.
    kotlin("plugin.jpa") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
    // Spring Boot가 검증한 의존성 버전 묶음(BOM)을 적용한다. 그래서 아래 의존성에는 버전을 쓰지 않는다.
    id("io.spring.dependency-management") version "1.1.7"
}

group = "dev.viw"
version = "0.0.1-SNAPSHOT"

java {
    // PC의 기본 JDK와 상관없이 21로 컴파일한다. 설치된 JDK 21이 없으면
    // settings.gradle.kts의 foojay 플러그인이 내려받는다.
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // /actuator/health 같은 운영용 엔드포인트
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // 내장 Tomcat + Spring MVC
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // 같은 Tomcat 위에서 WebSocket을 받는다. /ws 경로만 HTTP에서 WebSocket으로 업그레이드된다.
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    // 월드 상태를 코루틴 하나(WorldActor)가 맡고, 세션들은 Channel로 메시지를 넣는다.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    // 월드 저장. Spring Data JPA + Hibernate. 커넥션 풀(HikariCP)과 트랜잭션도 함께 들어온다.
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    // 서버가 뜰 때 db/migration의 SQL을 버전 순서대로 한 번씩 적용한다. MySQL 지원은 별도 모듈이다.
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-mysql")
    runtimeOnly("com.mysql:mysql-connector-j")
    // bootRun 때 compose.yaml의 MySQL을 띄우고 접속 정보를 자동으로 넣는다. 배포 jar에는 들어가지 않는다.
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    // runTest와 가상 시간 — 코루틴 코드를 실제 스레드 없이 순서대로 돌려 본다
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    // 테스트마다 실제 MySQL 컨테이너를 띄운다. H2 같은 대용 DB는 SQL 문법(ON DUPLICATE KEY 등)이 달라
    // 테스트가 통과해도 MySQL에서 실패할 수 있다.
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-mysql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Hibernate는 엔티티를 상속한 프록시로 지연 로딩을 한다. Kotlin 클래스는 기본이 final이라 상속할 수 없으므로 open으로 바꾼다.
// (plugin.spring이 @Component 등에 하는 일과 같다. @Embeddable은 프록시를 만들지 않아 넣지 않는다.)
allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
}

kotlin {
    compilerOptions {
        // Spring API의 @Nullable 표시를 Kotlin 타입(T?)으로 엄격하게 반영한다.
        freeCompilerArgs.addAll("-Xjsr305=strict")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}
