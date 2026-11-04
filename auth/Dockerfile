# syntax=docker/dockerfile:1
# 빌드 컨텍스트는 저장소 루트입니다: docker build -f auth/Dockerfile -t gscode-auth:local .
# 운영 노드(EKS t4g)는 arm64입니다: docker buildx build --platform linux/arm64 -f auth/Dockerfile .
# jar는 아키텍처와 상관없으므로 빌드 단계는 빌드하는 머신 아키텍처($BUILDPLATFORM)로 돌리고,
# 실행 단계에는 RUN을 두지 않아 x86 Runner에서도 에뮬레이션 없이 arm64 이미지를 만듭니다.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace

COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle/ gradle/
# settings.gradle.kts가 포함하는 모듈은 빌드 파일이 있어야 하므로, 소스 없이 빌드 파일만 복사합니다.
COPY deployment/backend/build.gradle.kts deployment/backend/
COPY ops/backend/build.gradle.kts ops/backend/
COPY common/auth-token/build.gradle.kts common/auth-token/
COPY common/rules/build.gradle.kts common/rules/
COPY common/notification-webhook/build.gradle.kts common/notification-webhook/
COPY rag/build.gradle.kts rag/
# settings.gradle.kts가 :oidc-probe(로컬 OIDC 확인 도구)를 포함하므로 빌드 스크립트만 둡니다. 이미지에는 들어가지 않습니다.
COPY tools/oidc-probe/build.gradle.kts tools/oidc-probe/
COPY auth/build.gradle.kts auth/
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
COPY common/auth-token/src/main/ common/auth-token/src/main/
COPY auth/src/main/ auth/src/main/
# Testcontainers 테스트는 Docker 빌드 전에 별도 실행합니다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew :auth:bootJar --no-daemon \
    && find auth/build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \;

FROM eclipse-temurin:21-jre-jammy AS runtime
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/app.jar /app/app.jar
# 계정을 만들지 않고 숫자 UID로 실행합니다(실행 단계에 RUN을 두지 않기 위해).
USER 10001:10001
ENV HOME=/tmp SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8082
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
