# ---- 빌드 ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

# 의존성만 먼저 받는다. 소스만 바뀌면 이 레이어까지는 캐시를 그대로 쓴다.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
RUN ./gradlew --no-daemon dependencies --configuration runtimeClasspath

COPY src ./src
# 테스트는 MySQL 컨테이너가 필요해 이미지 빌드 안에서 돌릴 수 없다. CI가 따로 돌린다.
RUN ./gradlew --no-daemon bootJar

# ---- 실행 ----
# 컴파일러가 빠진 JRE만 담아 이미지를 줄인다.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system viw
COPY --from=build /app/build/libs/*.jar app.jar
USER viw

# 컨테이너 메모리 한도가 크면 JVM이 힙도 크게 잡는다. 메모리를 쓴 만큼 내는 곳에 올리므로 상한을 직접 정한다.
# 힙이 바닥나면 일부 스레드만 죽은 채 버티지 않고 끝내서, 플랫폼이 다시 띄우게 한다.
ENV JAVA_TOOL_OPTIONS="-Xmx384m -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080

# 배열 형식이어야 java가 PID 1이 되어 SIGTERM을 직접 받는다. 문자열 형식은 셸이 PID 1이 되어
# 신호가 전달되지 않을 수 있고, 그러면 종료할 때 하는 월드 저장이 실행되지 않는다.
ENTRYPOINT ["java", "-jar", "app.jar"]
