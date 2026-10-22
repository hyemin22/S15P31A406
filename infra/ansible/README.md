# Ansible

SSAFY EC2(Terraform 범위 밖)를 구성합니다. 지금은 Docker를 설치하고 [GSCode CI Jenkins](../jenkins/README.md)를 Docker Compose로 띄웁니다. 결정 배경은 [ADR 0009](../../docs/wiki/02-architecture/adr/0009-ssafy-ec2-ansible-docker-compose.md)에 있습니다.

> 플레이북은 공유 서버를 바꿉니다. **팀원 확인을 받은 뒤** 실행합니다(AGENTS.md 보안 규칙).

- 대상 OS: Ubuntu (x86_64, aarch64). SSAFY EC2 t4g.xlarge는 aarch64입니다.
- 실행 환경: ansible-core 2.17 이상, 컬렉션 `community.docker` 4.x. Windows에서는 WSL에서 실행합니다.

## 구조

```text
infra/ansible/
├── ansible.cfg
├── requirements.yml                 # community.docker 컬렉션
├── jenkins.yml                      # 플레이북: docker → jenkins 역할
├── inventory/
│   ├── hosts.example.yml            # 대상 서버와 Jenkins 주소 (hosts.yml로 복사, 커밋 금지)
│   ├── vault.example.yml            # 비밀값 키 목록 (group_vars/jenkins/vault.yml로 복사·암호화, 커밋 금지)
│   └── group_vars/jenkins/vars.yml  # Vault 값을 역할 변수로 연결
└── roles/
    ├── docker/                      # Docker 공식 apt 저장소로 Docker Engine·Compose 플러그인 설치
    └── jenkins/                     # infra/jenkins를 /opt/gscode/jenkins로 복사, .env 생성, compose up
```

## 하는 일

| 역할 | 작업 |
| --- | --- |
| `docker` | Docker가 **없을 때만** 공식 저장소를 등록해 설치합니다. 이미 있으면(다른 컨테이너가 돌고 있을 수 있음) 건드리지 않고, Compose 플러그인이 있는지만 확인합니다. `docker_users`에 넣은 계정을 docker 그룹에 넣습니다 |
| `jenkins` | 필수 값을 확인하고, `infra/jenkins`의 Dockerfile·설정을 복사하고, `.env`(0600)를 만든 뒤 `docker compose up`을 실행합니다. 설정 파일이 바뀌었을 때만 이미지를 다시 빌드합니다. 마지막에 Jenkins가 응답하는지, 익명 요청이 막혔는지(403) 확인합니다 |

다시 실행해도 바뀐 것이 없으면 아무것도 바꾸지 않습니다.

## 실행

```sh
cd infra/ansible
ansible-galaxy collection install -r requirements.yml

cp inventory/hosts.example.yml inventory/hosts.yml       # 서버 주소, SSH 키, Jenkins 주소, 웹훅 주소
cp inventory/vault.example.yml inventory/group_vars/jenkins/vault.yml
#   관리자·플랫폼 계정 비밀번호와 웹훅 토큰을 채운 뒤 암호화합니다
ansible-vault encrypt inventory/group_vars/jenkins/vault.yml

ansible-playbook jenkins.yml --check --diff --ask-vault-pass   # 바뀔 내용 미리 보기
ansible-playbook jenkins.yml --ask-vault-pass
```

- 웹훅 토큰은 충분히 긴 임의 값(예: `openssl rand -hex 32`)을 쓰고, 배포 플랫폼의 `JENKINS_WEBHOOK_TOKEN`에도 같은 값을 넣습니다.
- 처음 띄운 뒤 `gscode-platform` 계정의 API 토큰을 발급해 배포 플랫폼에 넣습니다([Jenkins README](../jenkins/README.md#배포-플랫폼-연결)).
- EC2 보안 그룹에서 Jenkins 포트(기본 8090)를 팀원 IP와 EKS NAT 공인 IP에만 엽니다.

| 변수 | 위치 | 내용 |
| --- | --- | --- |
| `jenkins_url` | hosts.yml | 사용자가 접속하는 Jenkins 주소 |
| `jenkins_platform_webhook_url` | hosts.yml | 배포 플랫폼 웹훅(HOOK-01) 주소 |
| `vault_jenkins_admin_password` | vault.yml | `admin` 비밀번호 |
| `vault_jenkins_platform_password` | vault.yml | `gscode-platform` 비밀번호 |
| `vault_jenkins_platform_webhook_token` | vault.yml | 웹훅 시크릿 토큰 |
| `jenkins_gitlab_base_url` | hosts.yml | 앱 저장소를 받을 GitLab 주소. Clone 토큰은 이 주소 아래 저장소에만 보냅니다 |
| `jenkins_image_registry` | hosts.yml | 산출물을 올릴 ECR 레지스트리 호스트(`<계정>.dkr.ecr.<리전>.amazonaws.com`) |
| `jenkins_static_bucket` | hosts.yml | 정적 앱 파일을 올릴 S3 버킷. 비어 있으면 정적 앱의 Push Image 단계가 실패합니다 |
| `vault_jenkins_gitlab_clone_token` | vault.yml | 앱 저장소 Clone용 GitLab 토큰(`read_repository`) |
| `vault_jenkins_ecr_push_access_key_id`, `vault_jenkins_ecr_push_secret_access_key` | vault.yml | ECR Push·S3 업로드용 IAM 사용자(Terraform의 `jenkins` 사용자) 액세스 키 |
| `jenkins_port`, `jenkins_dir`, `jenkins_admin_id` | 역할 기본값 | 8090, `/opt/gscode/jenkins`, `admin` |

## 확인한 범위

Ubuntu 24.04(systemd) 컨테이너를 대상 서버로 써서 플레이북을 처음부터 실행했습니다. Docker 설치, Jenkins 기동, Job 생성, 익명 접근 403, 두 번째 실행 `changed=0`, 설정 파일을 바꿨을 때 이미지 재빌드·컨테이너 재생성을 확인했습니다. 실제 SSAFY EC2(aarch64)에서는 아직 실행하지 않았습니다.
