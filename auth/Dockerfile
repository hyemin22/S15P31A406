# syntax=docker/dockerfile:1
# 빌드 컨텍스트는 저장소 루트입니다: docker build -f auth/Dockerfile -t gscode-auth:local .
FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace

COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle/ gradle/
# settings.gradle.kts가 포함하는 모듈은 빌드 파일이 있어야 하므로, 소스 없이 빌드 파일만 복사합니다.
COPY deployment/backend/build.gradle.kts deployment/backend/
COPY ops/backend/build.gradle.kts ops/backend/
COPY common/auth-token/build.gradle.kts common/auth-token/
COPY auth/build.gradle.kts auth/
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
COPY common/auth-token/src/main/ common/auth-token/src/main/
COPY auth/src/main/ auth/src/main/
# Testcontainers 테스트는 Docker 빌드 전에 별도 실행합니다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew :auth:bootJar --no-daemon \
    && find auth/build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \;

FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app
RUN groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home app
COPY --from=build --chown=10001:10001 /workspace/app.jar /app/app.jar
USER 10001:10001
ENV SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8082
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
