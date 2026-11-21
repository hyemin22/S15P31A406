# 0023. 플랫폼 자체의 CI/CD는 GitLab CI(SSAFY EC2 Runner)로 하고, 운영 반영은 배포 정의 저장소 커밋(GitOps)으로 한다

- 상태: 제안
- 날짜: 2026-10-23
- 결정자: 정예준
- 관련: 플랫폼 자체를 자동 배포하기, S15P31A406-26, [ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md), [ADR 0014](0014-gitops-deploy-repo-argocd.md)

## 배경

시작 도우미 설치기(S15P31A406-412)는 GitLab CI에서 빌드·검증 후 Runner의 기존 인증으로 비공개 설치기 전용 버킷에 발행한다. master의 관련 변경은 자동, 그 외에는 수동이다. 버전/원본 ZIP 체크섬 경로만 사용하며 실제 job 인증의 GetObject·PutObject 권한과 버킷 변수는 담당자가 확인한다. 이 코드 변경에서 IAM 자원을 생성·적용하지 않는다. [발행 절차](../../../../tools/start-launcher/ci/README.md)를 참고한다.

배포 플랫폼은 현업자의 앱을 Jenkins 표준 파이프라인으로 검사·빌드하고 Argo CD로 배포합니다. 그런데 플랫폼 자체(인증 서버, 배포 플랫폼, 운영 관리의 백엔드·프론트 5개)에는 CI도 배포 경로도 없었습니다. 병합할 때 린트·테스트를 돌리는 곳이 없고, 운영에 올리려면 사람이 이미지를 만들어야 했습니다.

팀이 정한 방식은 다음과 같습니다.

- `develop`에 병합할 때는 린트·테스트 같은 **검증만** 합니다.
- `master`에 병합할 때는 **운영으로 자동 배포**합니다.
- 실행 환경은 SSAFY EC2(x86_64)에 두고, 운영 노드는 EKS arm64(t4g)입니다.

## 검토한 선택지

1. **GitLab CI + SSAFY EC2 프로젝트 Runner**
   - 장점: 저장소 안의 `.gitlab-ci.yml` 하나로 MR·브랜치 파이프라인, 결과 표시, 병합 조건까지 GitLab이 다룹니다. 플랫폼 코드와 파이프라인 정의가 같은 MR로 리뷰됩니다.
   - 단점: Jenkins와 별도로 Runner 하나를 운영합니다.
2. **Jenkins에 플랫폼용 Job 추가**
   - 장점: CI 서버가 하나입니다.
   - 단점: Jenkins는 현업자 앱용 표준 파이프라인을 일회용 컨테이너로 돌리도록 설계돼 있습니다(ADR 0013). 플랫폼 Job을 섞으면 권한(ECR 저장소, 배포 정의 커밋)과 설정이 섞이고, MR 결과를 GitLab에 돌려주는 연동을 따로 만들어야 합니다.
3. **운영 반영을 Runner가 직접(Helm·kubectl)**
   - 장점: 단순합니다.
   - 단점: Runner에 클러스터 관리 권한과 EKS API 접근(SSAFY EC2 IP 허용)을 줘야 합니다. 배포 이력과 되돌리기가 Git에 남지 않습니다.

## 결정

- 플랫폼 자체의 CI/CD는 **GitLab CI**로 하고, Runner는 **SSAFY EC2에 Ansible로 띄운 프로젝트 전용 Runner**(Docker executor, 태그 `gscode-platform`·`gscode-platform-light`)를 씁니다. 현업자 앱의 CI는 지금처럼 Jenkins가 맡습니다.
  - 대기를 줄이려고 팀원 맥북(Apple Silicon, Docker Desktop, 동시 4)을 추가 Runner로 둡니다. 태그는 EC2와 같이 둘 다 붙여 모든 잡을 나눠 맡습니다(S15P31A406-414, 2026-11-02).
    - 2026-11-20 프로젝트 마무리로 맥북 Runner를 해제했습니다(등록 해제, GitLab Runner 삭제, 맥북의 컨테이너·캐시 볼륨·이미지·설정 폴더 삭제, S15P31A406-616). 아래 맥북 관련 내용은 기록으로 남깁니다.
  - 2026-11-22 프로젝트 마무리로 남은 프로젝트 Runner(SSAFY EC2, id 2234)도 삭제하고 `.gitlab-ci.yml`을 지워 CI를 껐습니다(S15P31A406-618). 프로젝트 Runner가 없고 Auto DevOps도 꺼져 있어 MR·브랜치 파이프라인이 만들어지지 않으며, MR은 파이프라인 없이 병합됩니다. 파이프라인 정의는 git 이력(master `e2c775a5`)에서 되살릴 수 있지만, 다시 돌리려면 Runner를 새로 등록해야 합니다. 아래 CI 동작·Runner 설명은 기록으로 남깁니다.
  - Testcontainers를 쓰지 않는 잡(프론트엔드·가드레일·이미지 빌드·release·배포)에는 `gscode-platform-light`를 붙여 둡니다. 어느 Runner에서 Testcontainers가 안 되면 그 Runner의 태그를 `gscode-platform-light`만 남겨 백엔드 테스트 잡(`auth`, `deployment-backend`, `ops-backend`, `deployment-app-db-tests`)을 뺍니다.
  - 맥북 Docker Desktop에서는 Testcontainers가 호스트 포트를 비워 연 포트를 VM이 아니라 macOS 쪽에 엽니다. 그래서 job 컨테이너(host 네트워크)에서 `127.0.0.1`로는 닿지 않아 Ryuk 연결이 실패했습니다. 맥북 Runner의 `config.toml`에 `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal`을 넣어 해결했습니다.
  - 2026-11-03 그 경로(job 컨테이너 → macOS 포트 전달 → VM)가 VM 안 직접 경로보다 5~10배 느려(pgbench 2,455 대 13,787 TPS), CI 부하 때 테스트 DB 연결·pg_dump·컨테이너 대기가 시간 초과로 실패했습니다(앱 DB 통합 테스트 2건, 규칙 S3 테스트, 인증 마이그레이션 테스트). Docker Desktop 프록시 소켓을 거치면 비워 둔 호스트 포트가 macOS에만 열리고, VM의 원래 소켓(`/var/run/docker.sock.raw`)으로 만들면 VM 안에 열립니다. 그래서 맥북 Runner는 job 컨테이너에 `/var/run/docker.sock.raw:/var/run/docker.sock`을 넘기고 `TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1`을 씁니다(S15P31A406-477). 같은 설정으로 앱 DB·규칙 테스트 64개가 통과했습니다.
- MR과 `develop`: 바뀐 모듈만 컴파일·ktlint·테스트(Testcontainers), 프론트 린트·타입 검사·단위 테스트·빌드를 돌립니다. Dockerfile을 고친 MR은 arm64 이미지가 빌드되는지도 봅니다.
  - 가드레일(`development-guardrail/`)을 고친 MR은 가드레일 자체 테스트(`development-guardrail/tests/`: 배포 스킬 계약, 규칙 파일 형식, 템플릿 동기화 스크립트)를 Python 표준 라이브러리로 돌립니다(`guardrail-tests`, S15P31A406-248). 배포 스킬 계약 테스트가 읽는 배포 플랫폼 백엔드 소스(`deployment/backend/src/main/kotlin/`)와 Jenkins 파이프라인·CI 스크립트(`infra/jenkins/pipelines/gscode-pipeline.Jenkinsfile`, `infra/jenkins/ci/`의 `build.sh`·`test.sh`·`verify.sh`·`policies/policy-v1.0.sh`)만 바뀐 MR에서도 돌려 스킬과 플랫폼의 어긋남을 잡습니다.
- `master`: 검증한 뒤 이미지를 커밋 SHA 태그로 ECR에 올리고, **배포 정의 저장소의 플랫폼 앱 값에 이미지 태그를 커밋**합니다. Argo CD가 그 커밋을 반영합니다(ADR 0014와 같은 GitOps). Runner에는 클러스터 접근 권한을 주지 않습니다.
- 이미지는 x86 Runner에서 arm64로 만듭니다. 빌드 단계는 빌드 머신 아키텍처(`--platform=$BUILDPLATFORM`)로 돌리고, 실행 단계에는 `RUN`을 두지 않아 에뮬레이션이 필요 없습니다.
  - 운영 관리 백업 이미지(S15P31A406-224)는 대상 아키텍처의 공식 PostgreSQL 16 이미지에 JRE 21을 복사해 `pg_dump`·`pg_restore`와 라이브러리를 포함합니다. Java만 비루트로 실행하며 DB 서버는 시작하지 않습니다. 이미지 검증 잡은 arm64 빌드와 Runner 아키텍처의 도구 실행 확인을 함께 합니다.
  - `ops-backup-tests`는 기존 빌드와 별도로 PostgreSQL 16 임시 서버를 띄워 백업·삭제 테스트를 실행하고 JUnit 누락·skip을 실패로 처리합니다. host 네트워크의 고정 포트는 `resource_group`으로 잡을 직렬 실행해 충돌을 막습니다([실행 방법](../../../../ops/backend/README.md#실행-이미지와-ci-백업-검증)).

## 영향

- Runner는 호스트 Docker 소켓을 job 컨테이너에 넘기고(Testcontainers, 이미지 빌드), job 컨테이너는 호스트 네트워크를 씁니다. 사실상 서버의 root 권한이므로 **이 Runner는 플랫폼 저장소 전용**으로 두고, 포크·외부 MR의 파이프라인은 돌리지 않습니다.
- Runner 인증 토큰은 Vault에, ECR Push 키(IAM `gscode-platform-ci`, 플랫폼 저장소 Push만)와 배포 정의 저장소 쓰기 토큰(프로젝트 토큰, `write_repository`)은 GitLab CI/CD 변수(보호·마스킹)에 둡니다. 보호 변수라 `master` 파이프라인에서만 보입니다(구현: S15P31A406-223, `.gitlab-ci.yml`의 release·deploy 단계).
- 같은 서버에서 Jenkins와 Runner가 함께 돌므로, 동시 job 수(`concurrent`)를 서버 메모리에 맞춰 둡니다.
- 맥북 Runner는 Ansible 밖에서 직접 설정합니다(맥북 `~/gscode-gitlab-runner`의 Compose와 `config.toml`, EC2와 같은 Docker executor·host 네트워크·Docker 소켓).
  - release·deploy 잡도 맡으므로 그 잡이 도는 동안 보호 변수(ECR Push 키, 배포 정의 저장소 토큰)가 맥북에 들어갑니다. 팀 결정으로 받아들였습니다.
  - 맥북이 잠들거나 꺼지면 받아 간 잡은 시간 초과까지 멈춥니다. 쓰지 않을 때는 GitLab에서 Runner를 일시 정지합니다.
- **비밀값은 쓰는 곳에 따라 나눕니다.** 파이프라인이 쓰는 값(ECR Push 키, 배포 정의 저장소 쓰기 토큰)은 GitLab CI/CD 변수(보호·마스킹)에 두고, 운영 앱이 쓰는 값은 Git과 Runner를 거치지 않게 AWS에 둡니다.
- 운영 앱 비밀값은 **SSM Parameter Store(SecureString, `/gscode/prod/<앱>/<키>`)** 에 두고, External Secrets Operator가 Pod Identity로 읽어 클러스터 Secret으로 동기화합니다(플랫폼 앱 차트와 함께 다룹니다).
  - Secrets Manager도 검토했지만, 비밀값마다 월 0.40 USD를 내고 쓰지 않는 기능(자동 교체, 리전 복제, 계정 간 공유)에 비용을 냅니다. 우리 값은 20개 안팎, 각 4KB 미만이라 Parameter Store Standard(무료, 기본 KMS 키 `aws/ssm` 무료)로 충분합니다.
  - GitLab CI/CD 변수로 앱 비밀값까지 관리하면 파이프라인이 클러스터에 Secret을 만들어야 해서 Runner에 클러스터 권한이 필요하므로 쓰지 않습니다.
- **앱은 RDS 마스터 계정을 쓰지 않습니다.** 세 백엔드는 앱 전용 계정 `gscode_app`(테이블 소유자, 자동 교체 없음)을 함께 쓰고, 마스터 계정 `gscode_admin`은 사람이 스키마 적용·사고 대응에만 씁니다. RDS가 관리하던 마스터 비밀번호(Secrets Manager, 7일마다 자동 교체)는 앱이 쓰면 교체 때마다 새 연결이 실패하므로, 마스터 비밀번호도 Terraform write-only 인자(`password_wo`)로 정해 state에 남기지 않고 Parameter Store에 둡니다.
