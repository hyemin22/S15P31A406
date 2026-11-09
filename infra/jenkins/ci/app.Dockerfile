# 컨테이너 앱(FE_BE, FE_BE_DB)의 실행 이미지입니다. 사용자 저장소의 Dockerfile은 쓰지 않습니다.
# ci/push.sh가 빌드한 실행 jar(app.jar)와 이 파일만 담은 컨텍스트로 ARM64 이미지를 만듭니다.
FROM eclipse-temurin:21.0.12.1_1-jre-noble
# 기반 이미지가 아직 담지 못한 Ubuntu 보안 업데이트를 이미지를 만들 때 넣습니다(G-07, ADR 0053).
# 기반 이미지는 몇 주에 한 번 다시 만들어져, 그 사이 고칠 버전이 나온 OS 패키지 취약점이 앱 배포를 막기 때문입니다.
# ARM64 이미지라 x86_64 Jenkins 서버에서는 QEMU 에뮬레이션으로 실행합니다(Ansible jenkins 역할이 qemu-user-static을 설치).
# GSCODE_OS_PATCH_DATE는 push.sh가 날짜(UTC)를 넘깁니다. 같은 날 빌드는 이 층을 캐시에서 다시 쓰고, 날짜가 바뀌면 다시 받습니다.
# 사용자 코드(app.jar)를 넣기 전에 실행하므로 사용자 코드는 이 단계에 관여하지 않습니다.
ARG GSCODE_OS_PATCH_DATE=unset
RUN apt-get update \
  && DEBIAN_FRONTEND=noninteractive apt-get -y --no-install-recommends upgrade \
  && apt-get clean \
  && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY app.jar /app/app.jar
# 템플릿의 백엔드 포트입니다(application.yaml의 server.port).
EXPOSE 8080
USER 1000:1000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
