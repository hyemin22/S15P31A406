# Ansible

SSAFY EC2(Terraform 범위 밖)를 구성합니다. Docker를 설치하고 [GSCode CI Jenkins](../jenkins/README.md)(현업자 앱 파이프라인), 플랫폼 저장소 전용 GitLab Runner(플랫폼 자체 CI, `.gitlab-ci.yml`), 운영 EKS 앱의 지표·로그와 EKS 클러스터 지표를 받는 Prometheus·Loki, 플랫폼 개발자용 Grafana를 Docker Compose로 띄웁니다. 밖에 여는 포트(Jenkins 8090, Prometheus 9090, Loki 3100, Grafana 8000)는 모두 Let's Encrypt 인증서로 HTTPS만 받습니다. 결정 배경은 [ADR 0009](../../docs/wiki/02-architecture/adr/0009-ssafy-ec2-ansible-docker-compose.md), [ADR 0023](../../docs/wiki/02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)에 있습니다.

> 플레이북은 공유 서버를 바꿉니다. **팀원 확인을 받은 뒤** 실행합니다(AGENTS.md 보안 규칙).

- 대상 OS: Ubuntu (x86_64, aarch64). SSAFY EC2는 Ubuntu 24.04, x86_64(4 vCPU, 16GiB)입니다.
- 실행 환경: ansible-core 2.17 이상, 컬렉션 `community.docker` 4.x. Windows에서는 WSL에서 실행합니다.
  - WSL의 `/mnt/c` 아래처럼 누구나 쓸 수 있는 폴더에서는 Ansible이 `ansible.cfg`를 무시합니다(인벤토리·컬렉션 경로를 못 찾음). 이 폴더를 리눅스 홈(`~/`) 아래로 복사해 실행합니다. `infra/jenkins`도 같은 상대 위치에 함께 둡니다.

## 구조

```text
infra/ansible/
├── ansible.cfg
├── requirements.yml                 # community.docker 컬렉션
├── jenkins.yml                      # 플레이북: docker → certbot → jenkins 역할
├── gitlab-runner.yml                # 플레이북: docker → gitlab_runner 역할
├── monitoring.yml                   # 플레이북: docker → certbot → monitoring 역할(Prometheus·Loki·Grafana)
├── inventory/
│   ├── hosts.example.yml            # 대상 서버와 Jenkins 주소 (hosts.yml로 복사, 커밋 금지)
│   ├── vault.example.yml            # 비밀값 키 목록 (group_vars/jenkins/vault.yml로 복사·암호화, 커밋 금지)
│   ├── group_vars/jenkins/vars.yml  # Vault 값을 역할 변수로 연결
│   ├── group_vars/gitlab_runner/vars.yml
│   └── group_vars/monitoring/vars.yml
└── roles/
    ├── docker/                      # Docker 공식 apt 저장소로 Docker Engine·Compose 플러그인 설치
    ├── certbot/                     # Let's Encrypt 인증서 발급·자동 갱신, 갱신 뒤 HTTPS 프록시 다시 읽기
    ├── jenkins/                     # infra/jenkins를 /opt/gscode/jenkins로 복사, .env 생성, HTTPS 프록시 덧붙임, compose up
    ├── gitlab_runner/               # /opt/gscode/gitlab-runner에 config.toml(0600)·compose, Runner 실행·연결 확인
    └── monitoring/                  # /opt/gscode/monitoring에 Prometheus·Loki·Grafana·인증 프록시(Nginx), 포트 접근 제한
        ├── files/dashboards/        # Grafana 대시보드 원본(EKS 인프라·앱 지표·로그 JSON)
        └── tests/                   # 대시보드·수신 설정 검사(node --test, Docker가 있으면 Grafana 프로비저닝·질의까지)
```

## 하는 일

| 역할 | 작업 |
| --- | --- |
| `docker` | Docker가 **없을 때만** 공식 저장소를 등록해 설치합니다. 이미 있으면(다른 컨테이너가 돌고 있을 수 있음) 건드리지 않고, Compose 플러그인이 있는지만 확인합니다. `docker_users`에 넣은 계정을 docker 그룹에 넣습니다 |
| `certbot` | certbot을 설치하고 `tls_domain`의 인증서가 **없을 때만** 받습니다. 자동 갱신 타이머를 켜고, 갱신되면 HTTPS 프록시가 새 인증서를 읽게 하는 hook을 넣습니다. 아래 「HTTPS 인증서」를 참고합니다 |
| `jenkins` | 필수 값을 확인하고, Jenkins 포트 접근 제한을 넣고, x86_64 서버면 ARM64 실행 이미지 빌드용 QEMU 에뮬레이션(`qemu-user-static`, `systemd-binfmt` 등록, [ADR 0053](../../docs/wiki/02-architecture/adr/0053-app-image-os-security-updates-at-build.md))을 설치해 `F` 플래그로 켜졌는지 확인하고, `infra/jenkins`의 Dockerfile·설정을 복사하고, `.env`(0600)와 HTTPS 프록시 덧붙임 파일을 만든 뒤 `docker compose up`을 실행합니다. 설정 파일이 바뀌었을 때만 이미지를 다시 빌드합니다. 마지막에 Jenkins가 응답하는지, 익명 요청이 막혔는지(403), `jobs/apps.groovy`의 폴더·Job을 Jenkins가 불러왔는지(배포 플랫폼 계정으로 조회, 404면 Jenkins를 한 번 더 다시 시작한 뒤 다시 확인), 접근 제한이 들어갔는지, 인증서가 도메인과 맞는지 확인합니다. Job 확인과 재시작은 `--check`에서는 건너뜁니다 |
| `gitlab_runner` | GitLab에서 만든 프로젝트 Runner의 인증 토큰(`glrt-…`)으로 `config.toml`(0600)을 만들고 Runner 컨테이너를 띄운 뒤 `gitlab-runner verify`로 연결을 확인합니다. Runner는 `config.toml`이 바뀌면 스스로 다시 읽습니다 |
| `monitoring` | 필수 값과 비밀번호(20자 이상, 모두 다른 값)를 확인하고, Prometheus·Loki·Grafana 포트 접근 제한을 넣고, 설정·기본 인증 계정 파일·Grafana 데이터 소스와 대시보드를 둔 뒤 `docker compose up`을 실행합니다. 설정이 바뀐 서비스만 다시 시작합니다. 마지막에 세 서비스가 응답하는지, 인증 없는 요청이 막혔는지(401), 지표 전송 계정만 remote_write를 보낼 수 있는지, Prometheus 자체 지표(`up`)가 조회되는지, 접근 제한이 들어갔는지, 인증서가 도메인과 맞는지 확인합니다 |

다시 실행해도 바뀐 것이 없으면 아무것도 바꾸지 않습니다.

## 실행

```sh
cd infra/ansible
ansible-galaxy collection install -r requirements.yml

cp inventory/hosts.example.yml inventory/hosts.yml       # 서버 주소, SSH 키, 인증서 도메인, Jenkins 주소, 웹훅 주소
cp inventory/vault.example.yml inventory/group_vars/jenkins/vault.yml
#   관리자·플랫폼 계정 비밀번호와 웹훅 토큰을 채운 뒤 암호화합니다
ansible-vault encrypt inventory/group_vars/jenkins/vault.yml

ansible-playbook jenkins.yml --check --diff --ask-vault-pass   # 바뀔 내용 미리 보기
ansible-playbook jenkins.yml --ask-vault-pass
```

- 웹훅 토큰은 충분히 긴 임의 값(예: `openssl rand -hex 32`)을 쓰고, 배포 플랫폼의 `JENKINS_WEBHOOK_TOKEN`에도 같은 값을 넣습니다.
- 처음 띄운 뒤 `gscode-platform` 계정의 API 토큰을 발급해 배포 플랫폼에 넣습니다([Jenkins README](../jenkins/README.md#배포-플랫폼-연결)).
- `infra/jenkins/jobs`에 새 Job을 더해 갱신한 뒤에는 Job 목록에 그 Job이 있는지 확인합니다. 없으면 Jenkins 컨테이너를 한 번 더 재시작합니다([새 Job을 처음 추가한 뒤 404가 나면](../jenkins/README.md#새-job을-처음-추가한-뒤-404가-나면)).
- Jenkins 포트(기본 8090)는 `jenkins_allowed_cidrs`(팀원 IP, EKS NAT 공인 IP)에서만 받습니다. 아래 「Jenkins 포트 접근 제한」을 참고합니다.

| 변수 | 위치 | 내용 |
| --- | --- | --- |
| `tls_domain` | hosts.yml | HTTPS 인증서 도메인. 서버 공인 IP를 가리켜야 합니다 |
| `certbot_email` | hosts.yml(선택) | Let's Encrypt 계정 메일. 비우면 메일 없이 등록합니다 |
| `jenkins_url` | hosts.yml | 사용자가 접속하는 Jenkins 주소. `https://<tls_domain>:8090/`이 아니면 실행을 멈춥니다 |
| `jenkins_platform_webhook_url` | hosts.yml | 배포 플랫폼 웹훅(HOOK-01) 주소 |
| `vault_jenkins_admin_password` | vault.yml | `admin` 비밀번호 |
| `vault_jenkins_platform_password` | vault.yml | `gscode-platform` 비밀번호 |
| `vault_jenkins_platform_webhook_token` | vault.yml | 웹훅 시크릿 토큰 |
| `jenkins_gitlab_base_url` | hosts.yml | 앱 저장소를 받을 GitLab 주소. Clone 토큰은 이 주소 아래 저장소에만 보냅니다 |
| `jenkins_image_registry` | hosts.yml | 산출물을 올릴 ECR 레지스트리 호스트(`<계정>.dkr.ecr.<리전>.amazonaws.com`) |
| `jenkins_allowed_cidrs` | hosts.yml | Jenkins 포트를 열어 줄 IPv4 CIDR 목록. 비어 있으면 실행을 멈춥니다 |
| `jenkins_static_bucket` | hosts.yml | 정적 앱 파일을 올릴 S3 버킷. 비어 있으면 정적 앱의 Push Image 단계가 실패합니다 |
| `vault_jenkins_gitlab_clone_token` | vault.yml | 앱 저장소 Clone용 GitLab 토큰(`read_repository`) |
| `vault_jenkins_ecr_push_access_key_id`, `vault_jenkins_ecr_push_secret_access_key` | vault.yml | ECR Push·S3 업로드용 IAM 사용자(Terraform의 `jenkins` 사용자) 액세스 키 |
| `jenkins_port`, `jenkins_dir`, `jenkins_admin_id` | 역할 기본값 | 8090, `/opt/gscode/jenkins`, `admin` |

## HTTPS 인증서

`certbot` 역할이 `tls_domain`의 Let's Encrypt 인증서를 받아 `/etc/letsencrypt/live/<도메인>/`에 둡니다. Jenkins와 Prometheus·Loki 앞의 Nginx가 이 폴더를 읽기 전용으로 마운트해 HTTPS를 받습니다. 포트마다 인증서를 따로 받지 않고 하나를 함께 씁니다.

- **받는 방식**: HTTP-01(standalone)입니다. Let's Encrypt가 `http://<도메인>/.well-known/acme-challenge/…`로 확인하므로 **80 포트가 인터넷에서 열려 있어야 합니다.** 허용 IP를 정할 수 없어서(Let's Encrypt는 확인 서버 주소를 공개하지 않음), 평소에는 닫아 두고 certbot hook이 받거나 갱신하는 동안만 ufw에서 엽니다(`/usr/local/sbin/gscode-certbot-open-http`, `…-close-http`).
- **갱신**: apt의 certbot이 설치한 `certbot.timer`가 하루 두 번 확인하고 만료 30일 전부터 갱신합니다. 갱신되면 `/etc/letsencrypt/renewal-hooks/deploy/gscode-reload-proxies`가 라벨 `kr.co.gscode.tls-reload=true`가 붙은 Nginx를 다시 읽게 합니다. 연결은 끊기지 않고 Jenkins·Prometheus·Loki는 다시 시작하지 않습니다.
- **Jenkins**: 저장소의 `infra/jenkins/compose.yaml`은 로컬 통합 테스트와 함께 쓰므로 그대로 두고, 서버에만 `compose.override.yaml`을 만들어 Jenkins 포트를 닫고 같은 포트(8090)에서 HTTPS를 받는 Nginx(`tls-proxy`)를 붙입니다. Nginx가 원래 주소(`X-Forwarded-Proto`·`Host`·`Port`)를 넘기므로 Jenkins가 만드는 주소(대기열 `Location`, 리다이렉트)도 `https://<도메인>:8090`입니다.

```sh
sudo certbot certificates                          # 인증서 도메인과 만료일
sudo certbot renew --dry-run                       # 갱신 연습(스테이징 서버, 80 포트를 잠깐 엽니다)
systemctl list-timers certbot.timer                # 다음 갱신 확인 시각
```

### Jenkins를 HTTP에서 HTTPS로 바꾸기

이미 HTTP로 운영 중인 Jenkins에 처음 적용할 때의 순서입니다. 플레이북을 적용한 순간부터 8090은 HTTPS만 받으므로, 배포 플랫폼이 새 주소로 다시 뜰 때까지 **개발 배포 요청과 진행 상황 조회가 실패합니다**(HTTP로 부르면 400, 플랫폼은 ERR-COMMON-07). 이 시간을 줄이려고 주소를 먼저 바꿔 두고, 플레이북을 적용하자마자 플랫폼을 다시 시작합니다. 중단은 1~3분이며, 배포가 없는 시간에 1~4를 이어서 진행합니다. 이미 돌고 있는 빌드는 계속되고, 끝나면 웹훅(Jenkins → 배포 플랫폼)으로 결과가 들어옵니다.

배포 플랫폼은 Jenkins 주소를 이렇게 받습니다. Parameter Store 값은 External Secrets Operator가 1시간마다 Secret `deployment-env`로 옮기고, Pod는 시작할 때만 Secret을 환경 변수로 읽습니다. 그래서 값을 바꾼 뒤 강제 동기화(바로 옮기기)와 재시작(새 값 읽기)이 모두 필요합니다.

1. Parameter Store `/gscode/prod/deployment/jenkins-base-url`을 `https://<tls_domain>:8090`으로 바꿉니다. 돌고 있는 Pod는 옛 값을 계속 쓰므로 아직 영향이 없습니다. 이 사이에 Pod가 다른 이유로 다시 뜨면 새 값으로 HTTP Jenkins를 불러 실패하므로, 2·3을 바로 이어서 합니다.
2. `hosts.yml`의 `jenkins_url`을 `https://<tls_domain>:8090/`으로 바꿉니다(`tls_domain`은 Prometheus·Loki를 세울 때 넣은 값, 없으면 지금 넣습니다). `ansible-playbook jenkins.yml --check --diff --ask-vault-pass`로 확인한 뒤 적용합니다. 처음에는 인증서를 받습니다. **이때부터 개발 배포가 실패합니다.**
3. 바로 Secret을 동기화하고 배포 플랫폼을 다시 시작합니다.

   ```sh
   kubectl -n gscode annotate externalsecret deployment-env force-sync=$(date +%s) --overwrite
   kubectl -n gscode get secret deployment-env -o jsonpath='{.data.JENKINS_BASE_URL}' | base64 -d; echo   # https://... 인지 확인
   kubectl -n gscode rollout restart deploy/deployment-backend
   kubectl -n gscode rollout status deploy/deployment-backend
   kubectl -n gscode exec deploy/deployment-backend -- printenv JENKINS_BASE_URL
   ```

   - `force-sync` 주석 값이 바뀌면 Operator가 Parameter Store를 바로 다시 읽습니다. Secret을 직접 고치면 다음 동기화 때 Parameter Store 값으로 되돌아가므로 원본(Parameter Store)을 고칩니다.
   - 재시작은 새 Pod가 Ready가 된 뒤 옛 Pod를 내리므로(기본 롤링 업데이트) 포털 API는 끊기지 않습니다. 노드에 Pod 하나가 더 들어갈 자리가 없으면 노드가 늘어날 때까지 몇 분 더 걸립니다.
   - 두 주석은 Git 매니페스트에 없는 필드라 Argo CD(selfHeal)가 되돌리지 않습니다. Argo CD 화면의 Deployment 「Restart」도 같은 일을 합니다.
   - Jenkins 주소는 비밀값이 아니라 출력해도 됩니다. 같은 Secret의 토큰 키는 출력하지 않습니다.

4. 포털에서 개발 배포를 한 번 요청해 진행 상황이 보이는지 확인합니다.

API 토큰·웹훅 토큰·허용 IP(EKS NAT 공인 IP)·포트는 그대로라 바꾸지 않습니다. 배포 플랫폼 런타임(Java 21)은 Let's Encrypt 루트(ISRG Root X1·X2)를 기본으로 믿으므로 인증서 설정을 더하지 않습니다.

## Jenkins 포트 접근 제한

Docker가 게시한 포트(`8090`)는 Docker가 iptables를 직접 고쳐 **ufw 규칙을 거치지 않습니다.** ufw에서 22번만 열어 두어도 Jenkins 포트는 열리므로, `jenkins` 역할이 Docker가 남겨 두는 `DOCKER-USER` 체인에서 거릅니다.

- `/usr/local/sbin/gscode-jenkins-firewall`이 `GSCODE-JENKINS` 체인을 만들어 `jenkins_allowed_cidrs`만 통과시키고 나머지는 버립니다. 외부 인터페이스(`jenkins_public_interface`, 기본 경로의 인터페이스)로 들어와 원래 목적지 포트(conntrack)가 Jenkins 포트인 요청만 이 체인을 거칩니다. 서버 안에서 `127.0.0.1:8090`으로 부르는 요청은 막지 않습니다.
- systemd 서비스 `gscode-jenkins-firewall`이 Docker가 시작될 때마다(재부팅 포함) 규칙을 다시 넣습니다.
- 주소를 더하거나 빼려면 `jenkins_allowed_cidrs`를 고치고 플레이북을 다시 실행합니다. 어떤 주소를 넣는지(EKS NAT 공인 IP는 필수)는 [AWS 인프라 구축 매뉴얼 14절](../../docs/wiki/03-conventions/aws-infra-setup.md#14-ip-접근-제한)에 있습니다.

```sh
sudo iptables -S GSCODE-JENKINS      # 허용 주소와 마지막 DROP
```

## GitLab Runner

플랫폼 저장소(`.gitlab-ci.yml`)의 파이프라인을 돌리는 프로젝트 전용 Runner입니다. 현업자 앱 빌드는 Jenkins가 맡습니다.

1. GitLab 프로젝트 Settings → CI/CD → Runners → **New project runner**로 Runner를 만듭니다. 태그 `gscode-platform`, `gscode-platform-light`(Testcontainers를 쓰지 않는 잡, 추가 Runner와 나눠 맡음, ADR 0023), 「Run untagged jobs」 끔, 「Protected」 끔(MR 파이프라인도 돌려야 함).
2. 받은 인증 토큰을 `inventory/group_vars/gitlab_runner/vault.yml`에 `vault_gitlab_runner_token`으로 넣고 `ansible-vault encrypt`합니다(Jenkins vault와 다른 파일, 같은 비밀번호를 써도 됩니다).
3. `hosts.yml`에 `gitlab_runner` 그룹이 있는지 봅니다(`hosts.example.yml` 참고).
4. `ansible-playbook gitlab-runner.yml --check --diff --ask-vault-pass` → `ansible-playbook gitlab-runner.yml --ask-vault-pass`

| 설정 | 값 | 이유 |
| --- | --- | --- |
| executor | Docker | job마다 깨끗한 컨테이너 |
| `volumes` | 호스트 `/var/run/docker.sock` | 백엔드 테스트의 Testcontainers(PostgreSQL·Redis), 이미지 빌드(`docker buildx`) |
| `network_mode` | `host` | Testcontainers가 띄운 컨테이너에 `localhost`로 붙습니다. 기본 브리지에서 호스트 주소(172.17.0.1)로 가는 요청은 ufw(INPUT 기본 거부)가 막습니다 |
| `concurrent` | 2 | Jenkins와 같은 서버(16GiB)를 씁니다 |

Docker 소켓과 호스트 네트워크를 쓰는 job은 사실상 서버의 root 권한을 가집니다. 이 Runner는 플랫폼 저장소 전용으로만 두고, 다른 프로젝트나 포크의 파이프라인에 열지 않습니다.

## Prometheus·Loki

운영 EKS 앱의 지표(Prometheus)와 로그(Loki), EKS 클러스터 지표(노드·pod, [ADR 0032](../../docs/wiki/02-architecture/adr/0032-eks-metrics-prometheus-agent-remote-write.md))를 받는 서버입니다. 운영 관리 백엔드가 이 두 곳을 조회해 성능 지표(OPS-03)와 오류(OPS-04)를 보여 줍니다. 플랫폼 개발자는 같은 서버의 Grafana로 둘을 직접 봅니다(S15P31A406-308). Jenkins와 같은 서버를 씁니다.

```text
운영 관리 백엔드(EKS) ──조회 계정──▶ :9090 ┐
EKS 로그 수집기 ─────────전송 계정──▶ :3100 ┤ proxy(Nginx, HTTPS·기본 인증) ──▶ prometheus / loki (Compose 네트워크 안)
EKS 지표 수집기 ────지표 전송 계정──▶ :9090 ┘   (POST /api/v1/write → prometheus의 remote_write 수신)
플랫폼 개발자(팀원 IP) ──Grafana 로그인──▶ :8000 ─ proxy(HTTPS) ──▶ grafana ──▶ prometheus / loki (Compose 네트워크 안)
Prometheus ──수집 JWT──▶ 앱 주소 /actuator/prometheus (대상은 운영 관리 목록 API, 목록 JWT)
```

- **인증**: Loki에는 자체 인증이 없어서 앞에 Nginx를 두고 두 포트 모두 HTTPS와 기본 인증을 받습니다. 계정은 셋입니다.

  | 계정 | 쓰는 곳 | 되는 것 | vault 키 |
  | --- | --- | --- | --- |
  | `gscode-ops`(조회) | 운영 관리 백엔드 | Prometheus·Loki GET | `vault_monitoring_query_password` |
  | `gscode-log-collector`(로그 전송) | EKS 로그 수집기(Fluent Bit, ADR 0030) | `POST :3100/loki/api/v1/push` | `vault_monitoring_push_password` |
  | `gscode-metrics-collector`(지표 전송) | EKS 지표 수집기(Prometheus Agent, ADR 0032) | `POST :9090/api/v1/write` | `vault_monitoring_metrics_push_password` |

  계정마다 되는 것만 됩니다. 조회 계정으로 전송하거나 전송 계정으로 조회하면 401이고, Prometheus 관리 API처럼 GET이 아닌 요청은 403입니다. Prometheus는 `--web.enable-remote-write-receiver`로 remote_write를 받지만, 밖에서는 지표 전송 계정의 `POST /api/v1/write`만 닿습니다.
- **접근 제한**: Jenkins와 같은 방식(DOCKER-USER)으로 `GSCODE-MONITORING` 체인을 만들어 `monitoring_allowed_cidrs`만 받습니다. systemd 서비스 `gscode-monitoring-firewall`이 재부팅 때 다시 넣습니다.
- **보관**: Prometheus는 15일 또는 10GB, Loki는 14일(336h)입니다. 데이터는 Docker 볼륨 `monitoring_prometheus-data`·`monitoring_loki-data`에 있어 컨테이너를 다시 만들어도 남습니다.
- **Grafana(플랫폼 개발자 전용)**: `https://<tls_domain>:8000`. Grafana 자체 로그인으로 관리자 계정 `gscode-admin` 하나만 두고(비밀번호는 vault의 `vault_monitoring_grafana_admin_password`), 가입·익명 접근은 끕니다. 팀원 계정이 필요하면 관리자가 Grafana 화면에서 만듭니다. 데이터 소스 Prometheus·Loki는 Compose 네트워크 안 주소로 미리 연결되고 화면에서 바꿀 수 없습니다(`templates/grafana-datasources.yaml.j2`). 포트는 `GSCODE-GRAFANA` 체인으로 `monitoring_grafana_allowed_cidrs`(팀원 IP만, EKS NAT IP 제외)에서만 받습니다. 대시보드·사용자는 Docker 볼륨 `monitoring_grafana-data`에 남습니다. vault 비밀번호를 바꾸면 플레이북이 `grafana cli admin reset-admin-password`로 맞춥니다.

### 처음 설치

1. 비밀번호 네 개(조회·로그 전송·지표 전송·Grafana 관리자)를 만들어(각각 `openssl rand -hex 24`, 서로 다른 값) `inventory/group_vars/monitoring/vault.yml`에 넣고 `ansible-vault encrypt`합니다(키는 `vault.example.yml`의 모니터링 부분).
2. `hosts.yml`에 `tls_domain`(서버 공인 IP를 가리키는 도메인)을 넣고, `monitoring` 그룹을 더하고 `monitoring_allowed_cidrs`에 EKS NAT 공인 IP와 팀원 IP를, `monitoring_grafana_allowed_cidrs`에 팀원 IP만 넣습니다(`hosts.example.yml` 참고). `monitoring_metrics_targets_url`은 비워 둡니다.
3. `ansible-playbook monitoring.yml --check --diff --ask-vault-pass` → `ansible-playbook monitoring.yml --ask-vault-pass`
4. 운영 관리 백엔드에 넘길 값입니다. Parameter Store `/gscode/prod/ops/...`에 넣고 플랫폼 차트에서 켭니다([운영 인프라 매뉴얼 10-5](../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)).

| 운영 관리 설정 | 값 |
| --- | --- |
| `PROMETHEUS_URL` | `https://<tls_domain>:9090` |
| `LOKI_URL` | `https://<tls_domain>:3100` |
| `PROMETHEUS_USERNAME`, `LOKI_USERNAME` | `gscode-ops` |
| `PROMETHEUS_PASSWORD`, `LOKI_PASSWORD` | `vault_monitoring_query_password`와 같은 값 |

운영 EKS의 로그 수집기(Fluent Bit DaemonSet, [ADR 0030](../../docs/wiki/02-architecture/adr/0030-fluent-bit-log-collector.md), S15P31A406-227)는 `https://<tls_domain>:3100/loki/api/v1/push`에 `gscode-log-collector`와 `vault_monitoring_push_password`로 보냅니다. 같은 비밀번호를 Parameter Store `/gscode/prod/monitoring/loki-push-password`에 넣으면 ExternalSecret이 수집기에 넣습니다. 설치·확인 방법은 [AWS 인프라 구축 매뉴얼 10-7](../../docs/wiki/03-conventions/aws-infra-setup.md#10-7-로그-수집기fluent-bit-켜기)에 있습니다. 비밀번호를 바꾸면 vault와 Parameter Store를 함께 바꿉니다.

운영 EKS의 지표 수집기(Prometheus Agent pod 하나와 kube-state-metrics, [ADR 0032](../../docs/wiki/02-architecture/adr/0032-eks-metrics-prometheus-agent-remote-write.md), S15P31A406-309)는 노드 kubelet(cAdvisor)과 kube-state-metrics를 30초마다 읽어 `https://<tls_domain>:9090/api/v1/write`에 `gscode-metrics-collector`와 `vault_monitoring_metrics_push_password`로 보냅니다. 모든 시계열에 `cluster="gscode-eks"`가 붙습니다. 같은 비밀번호를 Parameter Store `/gscode/prod/monitoring/metrics-push-password`에 넣으면 ExternalSecret이 수집기 설정에 넣습니다. 켜는 순서는 [AWS 인프라 구축 매뉴얼 10-8](../../docs/wiki/03-conventions/aws-infra-setup.md#10-8-지표-수집기prometheus-agent-켜기)에 있습니다. 비밀번호를 바꾸면 vault와 Parameter Store를 함께 바꿉니다.

### Grafana 대시보드

플레이북이 `files/dashboards`의 JSON을 Grafana의 **GSCode** 폴더에 넣습니다(파일 프로비저닝, `templates/grafana-dashboards.yaml.j2`). 데이터 소스는 uid(`gscode-prometheus`, `gscode-loki`)로 가리킵니다.

| 대시보드(uid) | 내용 | 데이터 |
| --- | --- | --- |
| EKS 인프라(`gscode-eks-infra`) | 노드 수·Ready, 노드 그룹별 노드·실행 중 pod 수와 pod 상한 사용률·pod 수 추이, 사용자 앱 실행 중 pod 수와 앱별 실행 중·준비되지 않은 pod, 노드별 CPU·메모리 사용률과 requests 예약률, 네임스페이스·pod별 CPU·메모리, 재시작·준비되지 않은 pod·실패/대기 pod·대기 이유, Deployment 원하는/가용 replica, 수집기 전송량·실패 | EKS 지표 수집기(`cluster="gscode-eks"`) |
| 앱 지표(`gscode-app-metrics`) | 앱(`app_id`)·환경(`env`) 선택, 초당 요청·5xx·5xx 비율, 응답 시간(p95·평균·최대), JVM 메모리·GC·CPU, 앱 pod의 CPU·메모리(상한 포함) | 앱 지표 수집(`job="gscode-apps"`, 아래 「앱 지표 수집 켜기」), pod 자원은 EKS 지표 수집기 |
| 로그(`gscode-logs`) | 네임스페이스·앱·앱 ID·출처·레벨·검색어 선택, 레벨별 건수, 대상별 오류 건수, 로그, 오류만 | EKS 로그 수집기(`job="eks"`) |

- 앱 지표는 앱 지표 수집을 켜야 생깁니다. 대시보드 맨 위 「데이터가 없으면」 패널이 이 절을 안내합니다. p95는 앱이 요청 히스토그램(`management.metrics.distribution.percentiles-histogram.http.server.requests=true`)을 낼 때만 나오고, 표준 템플릿은 꺼져 있어 평균·최대를 함께 보여 줍니다.
- 플랫폼 백엔드(인증·배포·운영 관리)의 `/actuator/prometheus`는 아직 수집하지 않습니다(ADR 0032). 플랫폼 앱은 「EKS 인프라」(CPU·메모리·재시작·replica, `namespace="gscode"`)와 「로그」로 봅니다.
- 화면에서 고쳐 저장할 수 있지만(`allowUiUpdates`), 원본 JSON이 바뀌면 덮어써집니다. 남길 변경은 대시보드 설정의 「JSON Model」을 복사해 `files/dashboards`에 반영하고 MR로 올립니다. 화면에서 지울 수는 없습니다(`disableDeletion`).
- JSON만 바꾸면 Grafana가 30초 안에 다시 읽으므로 다시 시작하지 않습니다. 저장소에서 지운 JSON은 서버 폴더(`/opt/gscode/monitoring/grafana/provisioning/dashboards/gscode`)에서 손으로 지웁니다.
- 검사: `node --test infra/ansible/roles/monitoring/tests/*.test.mjs`. Docker가 있으면 같은 이미지의 Prometheus·Loki·Grafana를 띄워 프로비저닝 오류가 없는지, 모든 패널·변수 질의가 실행되는지 봅니다.

### 앱 지표 수집 켜기

`monitoring_metrics_targets_url`을 넣으면 앱 수집 job(`gscode-apps`)이 켜집니다. 그 전에 계측 JWT 두 개(ADR 0021)를 EC2에 파일로 둡니다. 토큰은 Ansible·저장소·채팅을 거치지 않고, EC2에서 발급 도구로 바로 만듭니다([인증 서버 README](../../auth/README.md#관리자-발급-api와-파일-저장)).

```sh
# (EC2에서) 발급 도구로 PROMETHEUS·METRICS_TARGETS 용도 토큰을 만든 뒤 Prometheus(nobody, 65534)만 읽게 둡니다.
sudo install -o 65534 -g 65534 -m 0400 prometheus.token      /opt/gscode/monitoring/secrets/prometheus.token
sudo install -o 65534 -g 65534 -m 0400 metrics-targets.token /opt/gscode/monitoring/secrets/metrics-targets.token
shred -u prometheus.token metrics-targets.token
```

- `hosts.yml`의 `monitoring_metrics_targets_url`에 운영 관리 목록 API 주소(`https://admin.gscode.co.kr/internal/v1/metrics/targets`)를 넣고 플레이북을 다시 실행합니다. 파일이 없거나 소유자가 65534가 아니면 실행을 멈춥니다.
- 같은 용도의 JWT를 인증 서버(`AUTH_APP_ACCESS_PROMETHEUS_TOKEN`)와 운영 관리(`METRICS_TARGETS_TOKEN`)에도 넣어야 합니다. 다시 발급하면 값이 달라지므로, 여기 둔 바로 그 파일로 Parameter Store `service-tokens/prometheus`·`service-tokens/metrics-targets`에 등록합니다([운영 인프라 매뉴얼 10-5](../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)).
- Prometheus는 요청마다 토큰 파일을 읽으므로, 토큰을 바꿀 때는 파일만 교체하면 됩니다.

```sh
sudo iptables -S GSCODE-MONITORING    # 허용 주소와 마지막 DROP
sudo docker compose -f /opt/gscode/monitoring/compose.yaml ps
```

## 확인한 범위

Ubuntu 24.04(systemd) 컨테이너를 대상 서버로 써서 플레이북을 처음부터 실행했습니다. Docker 설치, Jenkins 기동, Job 생성, 익명 접근 403, 두 번째 실행 `changed=0`, 설정 파일을 바꿨을 때 이미지 재빌드·컨테이너 재생성을 확인했습니다. 실제 SSAFY EC2(aarch64)에서는 아직 실행하지 않았습니다.

`monitoring.yml`도 같은 방식(Ubuntu 24.04 systemd 컨테이너, ansible-core 2.18)으로 처음부터 실행했습니다. 확인한 것은 다음과 같습니다.

- 두 번째 실행과 `--check`가 `changed=0`입니다. 허용 주소만 바꾸면 접근 제한 스크립트만 바뀌고 컨테이너는 다시 시작하지 않습니다.
- 허용 목록 밖의 컨테이너에서는 9090·3100이 시간 초과(같은 서버의 22번은 응답)이고, 목록에 넣으면 인증 없이 401, 조회 계정으로 200입니다.
- 전송 계정으로 보낸 로그가 조회 계정의 `query_range`로 나옵니다. 조회 계정으로 전송, 전송 계정으로 조회는 401이고, Prometheus POST·관리 API는 403입니다.
- 서버를 다시 시작하면 컨테이너·접근 제한이 다시 뜨고, 전에 보낸 로그와 지표가 남아 있습니다.
- 토큰 파일 없이 `monitoring_metrics_targets_url`을 넣으면 실행을 멈추고, 파일을 두면 `gscode-apps` job이 들어갑니다.

HTTPS(`certbot` 역할)는 ufw를 켠(22만 허용) 같은 컨테이너에서 확인했습니다. Let's Encrypt는 로컬 컨테이너에 닿지 않으므로 인증서 받기는 건너뛰고, 서버가 믿는 시험용 CA로 만든 인증서를 같은 경로에 두었습니다.

- 두 플레이북 모두 다시 실행하면 `changed=0`이고, `jenkins_url`이 `http://`이면 실행을 멈춥니다.
- 8090·9090·3100이 인증서 이름 검사를 통과하고, 같은 포트로 HTTP를 부르면 400입니다. 허용 목록 밖에서는 세 포트 모두 시간 초과입니다.
- 배포 플랫폼이 하는 호출(API 토큰 발급, `buildWithParameters` 201, 대기열·Job 조회 200)을 curl과 Java 21 `HttpClient`로 했고, 대기열 `Location`과 리다이렉트가 `https://<도메인>:8090/…`으로 나왔습니다.
- certbot hook이 80 포트를 열고 닫고, 인증서를 바꾼 뒤 갱신 hook을 실행하면 세 포트 모두 새 인증서로 바뀝니다(컨테이너 재시작 없음). 서버를 다시 시작해도 HTTPS·접근 제한이 그대로입니다.

EKS 지표 수신과 Grafana 대시보드(S15P31A406-309)는 플레이북 전체를 다시 돌리지 않고 아래까지만 확인했습니다. 실제 SSAFY EC2에는 아직 적용하지 않았습니다.

- `monitoring.yml --syntax-check`(ansible-core 2.18, `community.docker`)가 통과하고, 비밀번호 검사 단계가 지표 전송 비밀번호가 비었거나 짧거나 다른 비밀번호와 같으면 멈춥니다.
- 역할 템플릿을 Ansible로 렌더링해 같은 Compose 구성(시험용 인증서)으로 띄웠습니다. `nginx -t`가 통과하고, 9090에서 인증 없는 `POST /api/v1/write`는 401, 지표 전송 계정은 400(Prometheus까지 닿음, 빈 본문), 조회·로그 전송 계정은 401, 지표 전송 계정의 GET은 403(쓰기만 허용)·조회는 401입니다.
- EKS 지표 수집기 설정(ExternalSecret 템플릿)으로 띄운 Prometheus Agent가 이 프록시에 HTTPS·지표 전송 계정으로 보낸 가짜 kubelet·kube-state-metrics 지표가 Prometheus에 `cluster="gscode-eks"`로 들어오고, 세 대시보드의 모든 패널 질의가 값을 돌려줍니다(로그는 로그 전송 계정으로 넣은 Loki 스트림).
- `--check`에서 새 폴더(`provisioning/dashboards/gscode`)로의 대시보드 복사·공급자 템플릿은 실패하지 않고 바뀜으로만 나옵니다. URI 확인 단계는 `--check`에서 건너뜁니다.
