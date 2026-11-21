# 운영 AWS 종료 기록 (2026-11-20)

프로젝트를 마무리하며 프로젝트 AWS 계정(794726756392, us-east-2)의 운영 자원을 모두 삭제했습니다(S15P31A406-616).
삭제 전에 다시 만들 수 없는 데이터는 저장소 [`backups/aws-final-20261120/`](../../../backups/aws-final-20261120/README.md)에 백업했습니다(S15P31A406-614).
**이 날짜부터 운영 환경(`gscode.co.kr`, `auth.gscode.co.kr`, `admin.gscode.co.kr`, 사용자 앱 주소)은 없습니다.**

계정 자체는 닫지 않고 비워 두었습니다. 다시 올려야 하면 [AWS 인프라 구축 매뉴얼](aws-infra-setup.md)을 처음부터 따르고, DB는 백업 폴더 README의 복원 방법으로 채웁니다.

## 지운 것

| 순서 | 대상 | 방법 |
| --- | --- | --- |
| 1 | Argo CD 컨트롤러, 플랫폼·앱 워크로드 | 자동 복구(selfHeal)가 다시 만들지 않도록 application-controller·applicationset-controller를 0으로 줄이고, 플랫폼·앱 Namespace의 워크로드를 0으로 줄임 |
| 2 | ALB(`k8s-envoygat-…`), 대상 그룹, ALB 보안 그룹·공인 IP | Ingress `gscode-gateway`를 지워 Load Balancer Controller가 정리. Terraform 밖 자원이라 VPC 삭제 전에 먼저 지움 |
| 3 | RDS 삭제 보호 | `-target=aws_db_instance.main -var db_deletion_protection=false` apply. 최종 스냅샷(`gscode-final`)을 만들지 않게 함 |
| 4 | S3 버킷 7개의 모든 버전·삭제 마커 | 버전 관리가 켜져 있어 Terraform이 지우지 못하므로 CLI로 비움 |
| 5 | ECR 저장소 17개(플랫폼 5, 앱 `apps/*` 12) | `aws ecr delete-repository --force`. 앱 저장소는 플랫폼이 만든 것이라 Terraform 밖 |
| 6 | IAM 사용자 `gscode-jenkins`·`gscode-platform-ci`의 액세스 키, Athena 작업 그룹 4개(`gscode-app-29/30/33`, `gscode-dummy`), SSM 파라미터 40개 | CLI. 액세스 키가 남으면 사용자 삭제가 실패함 |
| 7 | 나머지 184개(EKS·노드 그룹, VPC·NAT, RDS·자동 백업, Route 53 호스팅 영역, ACM, IAM 역할·정책, 경보·SNS, 예산, Glue, 버킷) | `terraform plan -destroy` 확인 뒤 `terraform apply` (오류 없음) |
| 8 | Terraform state 버킷 `gscode-tfstate-794726756392` | bootstrap 로컬 state가 없어 CLI로 비우고 삭제 |
| 9 | 팀원 CLI IAM 사용자 3개 | 액세스 키·정책·그룹을 떼고 삭제. 관리자 확인용 `cli-user-yejun614` 하나만 남김 |

## 남은 것

| 대상 | 이유 |
| --- | --- |
| AWS 계정(구성원 계정)과 Organizations·SSO 기본 역할 4개 | 계정은 닫지 않기로 함. 역할은 Organizations가 관리하며 요금이 없음 |
| IAM 사용자 `cli-user-yejun614` | 종료 후 확인용 |
| 리전마다 있는 기본 VPC, Athena `primary`, Glue `default` | AWS 기본 자원, 요금 없음 |
| KMS 키 `gscode cluster encryption key` | 이전에 이미 삭제 대기 상태(대기 중에는 요금 없음). 2026-11-22에 AWS가 지움 |

삭제 뒤 모든 리전에서 EC2, EBS 볼륨·스냅샷, AMI, 탄력적 IP, NAT, 기본이 아닌 VPC, VPC 엔드포인트, ENI, ELB, 대상 그룹, RDS(인스턴스·클러스터·스냅샷·자동 백업), EKS, ECR, ElastiCache, Lambda, 로그 그룹, 경보, SNS, Secrets Manager, SSM, ACM, 활성 KMS 키, Athena 작업 그룹, Glue DB, DynamoDB, EFS가 없는 것을 읽기 전용 명령으로 확인했습니다.
전역 자원(S3, Route 53, CloudFront, 직접 만든 IAM 정책, 예산)도 없습니다. 요금은 2026-11-22 관리 계정 청구서로 확인했습니다. 11월 사용 160.31 − 크레딧 41.01 + 부가세 11.93 = **131.23 USD**(Pending)이고, 11-20 이후는 자원이 없어 하루 0.00 USD입니다([예산](../04-team/budget.md#11월-최종-청구-2026-11-22-확인)).

## AWS 밖에 남는 영향

| 대상 | 상태 |
| --- | --- |
| GitLab CI 변수 | AWS 관련 5개(`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `ECR_REGISTRY`, `LAUNCHER_S3_BUCKET`, `RULES_BUCKET`)를 지움. 2026-11-22에 `.gitlab-ci.yml`도 지워 파이프라인 자체를 껐으므로 master에 병합해도 이 잡들은 돌지 않습니다(S15P31A406-618) |
| 배포 정의 저장소 `gscode/gscode-deploy-manifests`, 사용자 앱 저장소 | GitLab에 그대로 남음. 배포할 클러스터가 없음 |
| GitLab Runner | 맥북 추가 Runner(2292)를 해제하고 맥북의 Runner 컨테이너·캐시·설정을 지웠습니다. 2026-11-22에 SSAFY EC2 Runner(2234)도 삭제해 프로젝트 Runner가 없습니다. MR은 파이프라인 없이 병합됩니다(S15P31A406-618) |
| SSAFY EC2(Jenkins, Grafana·Prometheus·Loki) | SSAFY가 관리하는 별도 AWS. Jenkins의 ECR Push·정적 파일 업로드 키는 지워져 실패하고, EKS 지표·로그는 더 들어오지 않음 |
| 도메인 `gscode.co.kr` | Route 53 밖의 등록업체에 있음. 네임서버가 지운 호스팅 영역을 가리키므로 응답하지 않음. 등록 갱신은 따로 결정 |
| Microsoft Entra 앱 등록 | 리디렉션 주소가 운영 주소를 가리키지만 쓰이지 않음 |
