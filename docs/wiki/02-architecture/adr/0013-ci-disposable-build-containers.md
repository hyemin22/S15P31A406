# 0013. 표준 파이프라인은 사용자 코드를 단계마다 일회용 컨테이너에서 실행한다

- 상태: 제안
- 날짜: 2026-10-21
- 결정자: 팀 OS
- 관련: CI/CD 자동 배포, Jenkins 파이프라인, S15P31A406-52, [ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md), [ADR 0010](0010-jenkins-build-record-dispatch-job.md)

## 배경

모든 앱 Job은 Jenkins 이미지에 들어 있는 표준 파이프라인 하나(Verify → Build → Test → Push Image)를 씁니다. 현업자는 표준 템플릿만 쓰므로 사용자 저장소에는 Jenkinsfile이 없고, 빌드·테스트 명령도 파이프라인이 정합니다.
그런데 Build와 Test 단계는 결국 사용자 코드를 실행합니다. `build.gradle.kts`, 테스트 코드, npm 패키지의 설치 스크립트는 모두 AI가 쓰거나 고칠 수 있는 코드입니다.

[ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md)는 더미 파이프라인을 컨트롤러에서 돌리면서 "실제 빌드를 넣을 때 에이전트 분리와 이미지 빌드 방식(Docker 소켓 공유 여부)을 다시 정한다"고 남겨 두었습니다. 정해야 할 것은 다음과 같습니다.

- 사용자 코드가 Jenkins Credential(웹훅 토큰, GitLab Clone 토큰, ECR 키)과 다른 앱의 소스·빌드에 닿지 않게 하는 방법
- 컨테이너 이미지를 만드는 방법. Jenkins는 SSAFY EC2(x86_64) 한 대에서 ClickHouse·Prometheus·Loki와 함께 돌고, EKS 노드는 ARM64(t4g)입니다.

## 검토한 선택지

1. **컨트롤러에서 직접 실행**: JDK·Node·이미지 빌드 도구를 Jenkins 이미지에 넣습니다. 가장 단순하지만 사용자 코드가 `jenkins_home`의 Credential과 다른 앱의 작업 공간을 읽을 수 있습니다.
2. **빌드 전용 에이전트 컨테이너 하나**: 도구를 넣은 에이전트에서 빌드하고 컨트롤러는 빌드하지 않습니다. Docker 소켓은 필요 없습니다. 대신 여러 앱이 에이전트 하나를 함께 써서, 앞 빌드의 사용자 코드가 남긴 파일(Gradle init 스크립트, 도구 바이너리)이 다음 앱의 빌드와 Push 단계의 Credential에 영향을 줄 수 있습니다.
3. **Jenkins에 Docker 소켓을 주고, 사용자 코드는 명령마다 일회용 컨테이너에서 실행**: 사용자 코드를 실행하는 컨테이너에는 소켓도 Credential도 없고, 끝나면 사라집니다. 이미지는 사용자 코드가 모두 끝난 뒤 Jenkins가 직접 만듭니다. 대신 Jenkins 컨테이너가 소켓을 가지므로, Jenkins 자체가 뚫리면 호스트 권한까지 넘어갑니다.

## 결정

선택지 3을 채택합니다.

- Jenkins 컨테이너에 호스트 Docker 소켓과 Docker CLI(buildx 포함)를 줍니다. Docker 엔진은 넣지 않습니다.
- 사용자 코드를 실행하는 명령(`npm ci`, `vue-tsc`, `vite build`, `vitest`, `gradlew`)은 명령마다 새 컨테이너에서 실행합니다. 컨테이너에는 이 빌드의 볼륨과 이 앱의 캐시 볼륨만 붙이고, Docker 소켓·Credential·Jenkins 작업 공간은 붙이지 않습니다. uid 1000, `--cap-drop ALL`, `no-new-privileges`, CPU 2개, 메모리 4GiB로 실행합니다.
- 빌드 볼륨은 빌드마다 따로 만들고 끝나면 지웁니다. Gradle·npm 캐시 볼륨은 앱마다 따로 두어 다른 앱과 섞이지 않게 합니다.
- 소스는 Jenkins가 받습니다(사용자 코드 실행 없음). 심볼릭 링크는 일반 파일로 받아 Jenkins 쪽 파일을 가리킬 수 없게 하고, Verify에서 위반으로 막습니다.
- 이미지는 Push Image 단계에서 실행 jar와 표준 Dockerfile(`infra/jenkins/ci/app.Dockerfile`)만 담은 컨텍스트로 `docker buildx build --platform linux/arm64`로 만듭니다. ~~Dockerfile에 `RUN`이 없어 로컬(amd64)에서도 에뮬레이션 없이 ARM64 이미지를 만들 수 있습니다.~~ → [ADR 0053](0053-app-image-os-security-updates-at-build.md)으로 바뀜: 기반 이미지에 OS 보안 업데이트를 `RUN`으로 넣고, x86_64 Jenkins 서버는 QEMU 에뮬레이션으로 실행합니다. 사용자 저장소의 Dockerfile은 쓰지 않습니다.
- 정적 앱의 OCI 아티팩트는 ORAS 컨테이너로 올립니다([ADR 0005](0005-static-frontend-s3-cloudfront.md)). ECR 로그인과 S3 업로드도 AWS CLI 컨테이너로 하므로 Jenkins 이미지에 AWS 도구를 넣지 않습니다.
- ECR 키와 GitLab Clone 토큰은 쓰는 단계에서만 Credential로 꺼냅니다.

## 영향

- Jenkins 컨테이너가 뚫리면 호스트(같은 서버의 ClickHouse·Prometheus·Loki 포함)까지 넘어갑니다. Jenkins 화면과 Job 설정은 관리자만 바꿀 수 있고, 플랫폼 계정은 입구 Job 실행만 할 수 있다는 전제([ADR 0010](0010-jenkins-build-record-dispatch-job.md))가 더 중요해집니다.
- 사용자 코드 컨테이너는 의존성을 내려받으려고 네트워크를 씁니다. 같은 서버의 다른 서비스 포트와 EC2 메타데이터(IMDS)에 닿을 수 있으므로, EC2는 IMDSv2(hop limit 1)로 두고 서비스 포트는 보안 그룹으로 막아야 합니다. 네트워크를 의존성 저장소로만 제한하는 일은 하지 않았습니다.
- 빌드 도구 이미지(Node, JDK, AWS CLI, ORAS)를 `infra/jenkins/ci/lib.sh`에 고정합니다. 템플릿의 Node·Java 버전을 바꾸면 함께 올립니다.
- 앱 캐시 볼륨은 지우지 않으므로 서버 디스크를 차지합니다. 앱을 폐기할 때 정리하는 일은 폐기 자원 정리(S15P31A406-123)에서 다룹니다.
- 로컬 E2E(루트 `compose.yml`)의 Jenkins도 개발자 PC의 Docker로 실제 빌드를 합니다. 이미지 저장소를 설정하지 않으면 산출물을 만들기만 하고 올리지 않습니다.
