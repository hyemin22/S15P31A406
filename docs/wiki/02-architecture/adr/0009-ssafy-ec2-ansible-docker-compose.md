# 0009. SSAFY EC2를 Ansible로 구성하고 Jenkins를 Docker Compose로 띄운다

- 상태: 채택
- 날짜: 2026-10-19
- 결정자: 팀 OS
- 관련: CI/CD 자동 배포, S15P31A406-17

## 배경

Jenkins는 SSAFY 계정의 EC2(x86_64, 4 vCPU·16GiB) 한 대에서 ClickHouse·Prometheus·Loki와 함께 돌립니다([시스템 아키텍처](../system-architecture.md#3-인프라-아키텍처)).
이 서버는 Terraform 범위 밖이라([ADR 0003](0003-terraform-iac.md)) 지금까지는 손으로 구성해야 했습니다.
손으로 설치하면 플러그인·계정·권한·Job 설정이 기록에 남지 않고, 서버를 다시 만들거나 GS칼텍스 내부로 옮길 때 재현하기 어렵습니다.
Jenkins 화면에서 바꾼 설정은 리뷰도 거치지 않습니다.

## 검토한 선택지

1. **손으로 설치(apt 패키지 + 화면 설정)**: 빠르지만 설정이 기록되지 않고 재현이 어렵습니다.
2. **셸 스크립트**: 의존성이 없지만 다시 실행했을 때 안전한지(멱등성), 실패했을 때 어디까지 됐는지를 직접 챙겨야 합니다.
3. **Ansible + Docker Compose, Jenkins 설정은 JCasC·Job DSL**: 에이전트 없이 SSH로 실행하고, 다시 실행해도 바뀐 것만 바꿉니다. Jenkins 설정·플러그인·Job을 저장소 파일로 관리합니다. Ansible을 새로 익혀야 하고 Windows에서는 WSL이 필요합니다.
4. **Terraform으로 EC2까지 관리**: SSAFY 계정 권한이 없어 쓸 수 없습니다.

## 결정

선택지 3을 채택합니다.

- `infra/ansible/`에 플레이북을 둡니다. `docker` 역할은 Docker가 없을 때만 공식 apt 저장소로 설치하고, 이미 있으면 같은 서버의 다른 컨테이너를 위해 건드리지 않습니다.
- `infra/jenkins/`에 Jenkins 이미지(Dockerfile, 버전 고정 플러그인), JCasC 설정, Job DSL, 파이프라인을 둡니다. 설정은 이미지에 넣고 시작할 때마다 적용하므로, 화면에서 바꾼 설정은 재시작하면 되돌아갑니다.
- 비밀값(관리자·플랫폼 계정 비밀번호, 웹훅 토큰)은 Ansible Vault 파일로 넣고 커밋하지 않습니다. 서버에는 권한 0600의 `.env`로만 둡니다.
- 배포 플랫폼은 전용 계정(`gscode-platform`, Job 읽기·실행 권한만)의 API 토큰으로 Jenkins를 부르고, Jenkins는 시크릿 토큰 헤더로 플랫폼 웹훅(HOOK-01)을 부릅니다.

## 영향

- 플레이북은 공유 서버를 바꾸므로 사람의 확인을 받은 뒤 실행합니다(AGENTS.md 보안 규칙).
- Jenkins 설정을 바꾸려면 저장소의 `infra/jenkins/`를 고치고 MR을 거쳐 플레이북을 다시 실행합니다.
- JCasC 설정을 못 읽으면 Jenkins가 보안 설정 없이 뜰 수 있습니다. 이미지 빌드에서 필수 플러그인을 확인하고, 플레이북 마지막에 익명 접근이 막혔는지 검사합니다.
- API 토큰은 JCasC로 만들 수 없어, 처음 띄운 뒤 한 번 사람이 발급해 배포 플랫폼에 넣습니다.
- 파이프라인은 지금 컨트롤러에서 실행하는 더미입니다. 실제 빌드(S15P31A406-52)를 넣을 때 에이전트 분리와 이미지 빌드 방식(Docker 소켓 공유 여부)을 다시 정합니다. → [ADR 0013](0013-ci-disposable-build-containers.md)에서 정했습니다(Jenkins에 Docker 소켓, 사용자 코드는 일회용 컨테이너).
