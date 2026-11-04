# GSCode CI Jenkins 이미지입니다. 플러그인, JCasC 설정, 파이프라인 Job 정의를 이미지에 넣습니다.
# 설정을 바꾸면 이미지를 다시 빌드하고 컨테이너를 새로 만듭니다(compose up --build). 빌드 기록은 jenkins_home 볼륨에 남습니다.
FROM jenkins/jenkins:2.580.1-lts-jdk21

# 설치 마법사를 건너뛰고, 시작할 때마다 JCasC 설정을 적용합니다.
ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false" \
    CASC_JENKINS_CONFIG=/opt/gscode/casc/jenkins.yaml

# 빌드 컨텍스트의 파일 권한과 관계없이 jenkins 사용자가 읽을 수 있게 합니다.
# 설정을 못 읽으면 Jenkins가 보안 설정 없이(익명 접근 허용) 뜨므로, 플러그인이 없으면 빌드를 실패시킵니다.
COPY --chmod=644 plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt \
    && test -f /usr/share/jenkins/ref/plugins/configuration-as-code.jpi \
    && test -f /usr/share/jenkins/ref/plugins/matrix-auth.jpi

USER root
RUN apt-get update && apt-get install -y --no-install-recommends jq && rm -rf /var/lib/apt/lists/*
# 파이프라인은 호스트의 Docker로 사용자 코드를 일회용 컨테이너에서 실행하고 이미지를 만듭니다(ADR 0013).
# Docker 엔진은 넣지 않고 CLI와 buildx 플러그인만 넣습니다. 소켓은 compose.yaml에서 붙입니다.
COPY --from=docker:29.9.1-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=docker:29.9.1-cli /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx
# 백엔드 Lint 단계가 쓰는 ktlint CLI입니다(ci/lib.sh의 KTLINT_VERSION과 같은 버전). Maven Central의 jar를 SHA-256으로 확인해 받습니다.
ADD --checksum=sha256:a27854622198800f50971a049dcdba38f2105d47e7e7258786c7d28045c5735d \
    https://repo1.maven.org/maven2/com/pinterest/ktlint/ktlint-cli/1.5.0/ktlint-cli-1.5.0-all.jar \
    /opt/gscode/tools/ktlint-cli-1.5.0-all.jar
COPY casc/ /opt/gscode/casc/
COPY jobs/ /opt/gscode/jobs/
COPY pipelines/ /opt/gscode/pipelines/
COPY ci/ /opt/gscode/ci/
RUN chmod -R a+rX /opt/gscode \
    && docker --version && docker buildx version
USER jenkins
