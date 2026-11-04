# syntax=docker/dockerfile:1
# 운영 관리 API. 빌드 컨텍스트는 저장소 루트입니다(루트 Gradle 멀티 프로젝트, ADR 0008).
#   docker buildx build --platform linux/arm64 -f ops/backend/Dockerfile -t gscode-ops-backend:local .
# 운영 노드(EKS t4g)는 arm64입니다. jar는 아키텍처와 상관없으므로 빌드 단계는 빌드하는 머신 아키텍처($BUILDPLATFORM)로 돌리고,
# 실행 단계에는 RUN을 두지 않아 x86 Runner에서도 에뮬레이션 없이 arm64 이미지를 만듭니다.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /workspace

COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle/ gradle/
# settings.gradle.kts가 포함하는 모듈은 빌드 파일이 있어야 하므로, 소스 없이 빌드 파일만 복사합니다.
COPY auth/build.gradle.kts auth/
COPY deployment/backend/build.gradle.kts deployment/backend/
COPY ops/backend/build.gradle.kts ops/backend/
COPY common/auth-token/build.gradle.kts common/auth-token/
COPY common/rules/build.gradle.kts common/rules/
COPY common/notification-webhook/build.gradle.kts common/notification-webhook/
COPY rag/build.gradle.kts rag/
# settings.gradle.kts가 :oidc-probe(로컬 OIDC 확인 도구)를 포함하므로 빌드 스크립트만 둡니다. 이미지에는 들어가지 않습니다.
COPY tools/oidc-probe/build.gradle.kts tools/oidc-probe/
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew
COPY common/auth-token/src/main/ common/auth-token/src/main/
COPY common/rules/src/main/ common/rules/src/main/
COPY common/notification-webhook/src/main/ common/notification-webhook/src/main/
COPY ops/backend/src/main/ ops/backend/src/main/
# 테스트(Testcontainers)는 CI의 검증 단계에서 따로 돌립니다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew :ops:bootJar --no-daemon     && find ops/backend/build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \;

# 두 공식 이미지 모두 TARGETPLATFORM으로 선택합니다. PostgreSQL 클라이언트와 그 공유 라이브러리를 함께 유지합니다.
FROM eclipse-temurin:21-jre-jammy AS jre
FROM postgres:16-bookworm AS runtime
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="/opt/java/openjdk/bin:${PATH}"
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/app.jar /app/app.jar
# 계정을 만들지 않고 숫자 UID로 실행합니다(실행 단계에 RUN을 두지 않기 위해).
USER 10001:10001
ENV HOME=/tmp SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8080
EXPOSE 8080
# PostgreSQL 이미지의 서버 시작 명령과 SIGINT를 상속하지 않습니다. 외부 공용 DB에 연결하는 Java 앱만 실행합니다.
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
CMD []
