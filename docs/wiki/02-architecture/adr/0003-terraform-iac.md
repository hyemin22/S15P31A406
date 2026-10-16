# 0003. AWS 인프라를 Terraform으로 관리한다

- 상태: 제안
- 날짜: 2026-10-16
- 결정자: 팀 OS
- 관련: 인프라 구성, S15P31A406-13

## 배경

플랫폼은 VPC, EKS, RDS, ECR, S3, Route 53, ACM 등 여러 AWS 리소스를 사용합니다.
콘솔에서 손으로 만들면 팀원끼리 구성을 공유하거나 다시 만들기 어렵고,
GS칼텍스 내부로 이관할 때([시스템 아키텍처](../system-architecture.md) 멘토 피드백) 같은 구성을 재현하기 어렵습니다.
비용을 아끼려고 환경을 내렸다가 다시 올리는 일도 생깁니다.

## 검토한 선택지

1. **AWS 콘솔 수동 구성**: 배우기 쉽지만 기록이 남지 않고 재현이 어렵습니다.
2. **Terraform**: 클라우드 중립적이고 사용 사례·커뮤니티 모듈(`terraform-aws-modules`)이 많습니다. state 관리가 필요합니다.
3. **AWS CDK / CloudFormation**: AWS 전용입니다. CDK는 별도 언어(TS 등) 프로젝트가 늘어납니다.
4. **eksctl**: EKS는 빠르게 만들 수 있지만 RDS·S3·DNS 등 나머지 리소스를 함께 관리하지 못합니다.

## 결정

선택지 2(Terraform)를 채택합니다.

- 코드는 `infra/terraform/`에 둡니다. `bootstrap`(state 버킷)과 `platform`(플랫폼 인프라) 두 스택으로 나눕니다.
- 리전은 **us-east-2(오하이오)** 입니다.
- state는 S3에 두고, S3 네이티브 잠금(`use_lockfile`)을 사용해 DynamoDB 테이블을 두지 않습니다.
- VPC·EKS는 `terraform-aws-modules` 커뮤니티 모듈을 버전 고정해 사용합니다.
- 클러스터 안의 리소스(AWS Load Balancer Controller, 앱 배포)는 Terraform이 아니라 Helm으로 관리합니다. Terraform은 그에 필요한 IAM(Pod Identity)까지만 만듭니다.
- RDS 마스터 비밀번호는 `manage_master_user_password`로 Secrets Manager에 맡겨 코드·state에 남기지 않습니다.

## 영향

- `apply`는 공유 인프라를 바꾸므로 사람의 확인을 받은 뒤 실행합니다(AGENTS.md 보안 규칙).
- 계정 ID, IAM ARN, 허용 IP는 `terraform.tfvars`, `backend.hcl`에 두고 커밋하지 않습니다.
- Node Group은 `platform` / `service` 두 개로 나누고 라벨(`gscode.kr/zone`)로 구분하는 초안입니다. taint 적용 여부는 [미결 사항](../system-architecture.md#미결-사항)의 Node Group 분리 방식과 함께 정합니다.
- 팀원이 Terraform 기본 사용법(plan/apply, state)을 익혀야 합니다.
