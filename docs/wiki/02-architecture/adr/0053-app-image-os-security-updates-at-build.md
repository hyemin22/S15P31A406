# 0053. 컨테이너 앱의 실행 이미지는 만들 때 OS 보안 업데이트를 넣고, x86_64 Jenkins는 QEMU로 ARM64 명령을 실행한다

- 상태: 제안
- 날짜: 2026-11-09
- 결정자: (팀 검토 전)
- 관련: 개발 가드레일 G-07(취약점), [ADR 0013](0013-ci-disposable-build-containers.md)(결정 중 「Dockerfile에 RUN이 없다」를 바꿈), [ADR 0047](0047-app-build-lint-trivy-and-publish-review-results.md), [ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md)

## 배경

- 컨테이너 앱(FE_BE, FE_BE_DB)의 실행 이미지는 `infra/jenkins/ci/app.Dockerfile` 하나로 만듭니다. 기반 이미지는 `eclipse-temurin:21.0.12.1_1-jre-noble`(Ubuntu 24.04)이고, ADR 0013에 따라 `RUN` 없이 `COPY`만 해서 x86_64 Jenkins 서버에서도 에뮬레이션 없이 ARM64(운영 EKS t4g) 이미지를 만들었습니다.
- Security Scan 단계(ADR 0047)는 고칠 버전이 있는 CRITICAL·HIGH를 실패로 봅니다. 기반 이미지의 OS 패키지도 같은 기준이고, 이 경우는 플랫폼 팀이 기반 이미지를 올려 고치기로 했습니다.
- 2026-11-09 운영의 「월별 매출·부서 실적 대시보드」(`monthly-sales-performance-32`) 확인용 배포가 Security Scan에서 실패했습니다. 앱 jar의 라이브러리는 깨끗했고, 기반 이미지의 `apt`·`libapt-pkg6.0t64` 2.8.3에 고칠 버전(2.8.4ubuntu0.1)이 있는 HIGH(CVE-2026-109518)가 있었습니다.
- 같은 날 Docker Hub의 `eclipse-temurin:21.0.12.1_1-jre-noble`, `21-jre-noble`, `21.0.12.1_1-jre-jammy`, `ubuntu:24.04`를 같은 Trivy(0.76.1)로 검사해도 모두 같은 HIGH가 남아 있었습니다. 공식 이미지는 몇 주에 한 번 다시 만들어지므로, **기반 이미지 태그를 올리는 방법으로는 그 사이 모든 컨테이너 앱의 배포가 막힙니다.**
- Jenkins 서버(SSAFY EC2)는 x86_64이고, ARM64 에뮬레이션(binfmt)이 등록되어 있지 않습니다.

## 검토한 선택지

1. **이미지를 만들 때 `apt-get upgrade`를 실행하고, Jenkins 서버에 QEMU 에뮬레이션을 설치하기**: 기반 이미지가 다시 만들어지기 전에도 Ubuntu가 낸 보안 업데이트가 바로 들어갑니다. 같은 Temurin JRE·Ubuntu를 그대로 쓰므로 앱 동작이 바뀌지 않습니다. / 단점: x86_64 서버에서 ARM64 명령을 에뮬레이션하므로 업데이트 층을 만드는 데 약 2분이 걸립니다(날짜별 캐시로 하루 한 번). 서버에 `qemu-user-static`을 설치해야 하고(Ansible), 같은 날 만든 이미지는 같은 업데이트를 담지만 날짜가 다르면 OS 패키지 버전이 다를 수 있습니다.
2. 기반 이미지를 바꾸기: 같은 날 검사에서 `eclipse-temurin:*-jre-alpine`은 고칠 버전이 있는 CRITICAL 1·HIGH 4, `ubuntu/jre:21-24.04_stable`(chiselled)은 Go 표준 라이브러리 HIGH 4가 남아 바로 실패했습니다. `*-jre-ubi9-minimal`·`gcr.io/distroless/java21-debian13`은 실패는 없지만 고칠 버전 없는 HIGH가 22건·8건이라 승인자가 볼 경고가 크게 늘고, 뒤의 것은 JRE 배포판도 바뀝니다. 어느 쪽도 다음 OS 취약점이 나왔을 때 기반 이미지 갱신을 기다려야 하는 문제는 그대로입니다.
3. `apt`를 이미지에서 지우기(멀티 스테이지로 파일·dpkg 상태를 고치기): 이번 취약점은 사라지지만 다른 OS 패키지 취약점에는 소용이 없고, dpkg 상태를 손으로 고치는 방식이라 깨지기 쉽습니다.
4. 기반 이미지 갱신을 기다리기: 그 사이 모든 컨테이너 앱의 확인용 배포가 막힙니다.

## 결정

선택지 1을 채택합니다.

1. `app.Dockerfile`은 기반 이미지 다음, `app.jar`를 넣기 전에 `apt-get update && apt-get -y --no-install-recommends upgrade`를 실행하고 패키지 목록을 지웁니다. 사용자 코드(`app.jar`)를 넣기 전이므로 사용자 코드는 이 단계에 관여하지 않습니다.
2. `push.sh`는 `GSCODE_OS_PATCH_DATE`(UTC 날짜)를 빌드 인자로 넘깁니다. 같은 날 빌드는 업데이트 층을 BuildKit 캐시에서 다시 쓰고, 날짜가 바뀌면 다시 받습니다.
3. x86_64 Jenkins 서버에는 Ansible `jenkins` 역할이 Ubuntu `qemu-user-static`을 설치하고 `systemd-binfmt`로 등록합니다. 이 패키지는 `F`(fix-binary) 플래그로 등록하므로 Docker 빌드 컨테이너 안에서도 쓰이고 재부팅 뒤에도 남습니다. 역할은 마지막에 `/proc/sys/fs/binfmt_misc/qemu-aarch64`가 켜져 있고 `F` 플래그가 있는지 확인합니다.
4. 에뮬레이션이 없어 빌드가 `exec format error`로 실패하면 `push.sh`가 Jenkins 서버의 QEMU를 확인하라고 알립니다.
5. 기반 이미지 태그는 지금처럼 고정하고, Temurin 새 버전이 나오면 플랫폼 팀이 올립니다. 업데이트 층은 그 사이의 OS 보안 업데이트를 채우는 역할입니다.

## 영향

- 2026-11-09 같은 앱 jar로 만든 ARM64 이미지를 같은 Trivy로 검사하면 고칠 버전이 있는 취약점이 0건입니다(HIGH 2→0, MEDIUM 27→20, LOW 4→4). 컨테이너는 같은 Temurin 21.0.12.1, uid 1000으로 정상 기동했습니다.
- 운영 Jenkins에 반영하려면 사용자가 Ansible `jenkins.yml`을 다시 실행해야 합니다(`qemu-user-static` 설치, `ci/` 갱신). 반영 전에는 지금처럼 기반 이미지 HIGH로 실패하고, `ci/`만 먼저 반영하면 `exec format error` 안내로 실패합니다.
- 컨테이너 앱의 Push Image 단계가 그날 첫 빌드에서 약 2분 늘어납니다. 같은 날 다음 빌드는 캐시를 씁니다.
- 로컬 통합 테스트는 amd64 노드면 `IMAGE_PLATFORM=linux/amd64`라 에뮬레이션 없이 돕니다. Apple Silicon은 `linux/arm64`라 원래 에뮬레이션이 필요 없습니다. amd64 PC에서 `linux/arm64`로 만들려면 Docker Desktop에 ARM64 에뮬레이션이 있어야 합니다.
- 기반 이미지에 남는 고칠 버전 없는 취약점(MEDIUM·LOW)은 ADR 0047대로 경고로 남습니다.
