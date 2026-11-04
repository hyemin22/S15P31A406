# syntax=docker/dockerfile:1
# 배포 플랫폼 API. 빌드 컨텍스트는 저장소 루트입니다(루트 Gradle 멀티 프로젝트, ADR 0008).
#   docker buildx build --platform linux/arm64 -f deployment/backend/Dockerfile -t gscode-deployment-backend:local .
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
RUN sed -i 's/$//' gradlew && chmod +x gradlew
COPY common/auth-token/src/main/ common/auth-token/src/main/
COPY common/rules/src/main/ common/rules/src/main/
COPY common/notification-webhook/src/main/ common/notification-webhook/src/main/
COPY rag/src/main/ rag/src/main/
COPY deployment/backend/src/main/ deployment/backend/src/main/
# GUIDE-05 설치 ZIP의 원본도 서버 jar에 포함해야 합니다.
COPY tools/start-launcher/ tools/start-launcher/
COPY development-guardrail/plugins/ development-guardrail/plugins/
# 테스트(Testcontainers)는 CI의 검증 단계에서 따로 돌립니다.
RUN --mount=type=cache,target=/root/.gradle ./gradlew :deployment:bootJar --no-daemon     && find deployment/backend/build/libs -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \;

# 앱 DB 복제·백업(ADR 0035)에 PostgreSQL 16 pg_dump·pg_restore가 필요합니다. 운영 관리 이미지와 같은 방식으로
# 두 공식 이미지를 TARGETPLATFORM으로 고르고, PostgreSQL 클라이언트와 그 공유 라이브러리를 함께 유지합니다.
# 같은 이미지가 앱 마이그레이션 Job의 size-guard 컨테이너도 됩니다(kr.co.gscode.deployment.appdb.guard.SizeGuardMainKt).
FROM eclipse-temurin:21-jre-jammy AS jre
FROM postgres:16-bookworm AS runtime
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="/opt/java/openjdk/bin:${PATH}"
WORKDIR /app
# 거버넌스 RAG 임베딩 모델(multilingual-e5-small int8, MIT, ADR 0044). 커밋을 고정하고 SHA-256을 확인해 받으며 RUN 없이 넣습니다.
# 앱 jar보다 먼저 두어 코드만 바뀌면 이 층을 다시 받지 않습니다. 값은 rag/build.gradle.kts의 downloadE5Model과 같게 둡니다.
# 실행 중에는 외부에서 내려받지 않습니다. RAG를 끈 환경(RAG_ENABLED=false)은 이 파일을 읽지 않습니다.
# URL에서 받은 파일은 기본 권한이 600이라, 실행 계정(10001)이 읽도록 소유자를 10001로 둡니다(--chmod는 만든 폴더에도 적용돼 쓰지 않음).
ARG E5_MODEL_URL=https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78
ADD --chown=10001:10001 --checksum=sha256:f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193 ${E5_MODEL_URL}/onnx/model_quantized.onnx /app/models/e5-small/model_quantized.onnx
ADD --chown=10001:10001 --checksum=sha256:0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39 ${E5_MODEL_URL}/tokenizer.json /app/models/e5-small/tokenizer.json
COPY --from=build --chown=10001:10001 /workspace/app.jar /app/app.jar
# 계정을 만들지 않고 숫자 UID로 실행합니다(실행 단계에 RUN을 두지 않기 위해).
USER 10001:10001
ENV HOME=/tmp SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8080
EXPOSE 8080
# PostgreSQL 이미지의 서버 시작 명령과 SIGINT를 상속하지 않습니다. size-guard는 command로 이 진입점을 바꿉니다.
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
CMD []
