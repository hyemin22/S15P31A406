# 0030. 운영 EKS의 컨테이너 로그는 노드마다 도는 Fluent Bit가 모아 SSAFY EC2의 Loki로 보내고, 환경은 이미지 digest로 고른다

- 상태: 제안
- 날짜: 2026-10-27
- 결정자: 정예준
- 관련: S15P31A406-227, S15P31A406-205(Loki 서버), [ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md), [ADR 0011](0011-promote-dev-pod-on-approval.md), [ADR 0023](0023-platform-ci-gitlab-runner-gitops.md), 운영 관리 기능 명세 9.1.7(OPS-04)

## 배경

- 비용 때문에 EKS 제어 평면 로그와 CloudWatch 로그를 꺼 두었습니다. pod가 다시 뜨거나 노드가 바뀌면 그 전 로그가 사라집니다.
- 운영 관리의 오류 조회(OPS-04)는 Loki에서 사용자 앱의 오류 로그를 찾습니다. Loki 서버는 SSAFY EC2에 있습니다(S15P31A406-205). HTTPS와 전송 전용 기본 인증 계정으로 받고, 14일 보관하며, 7일 넘은 로그는 거절합니다.
- 앱은 표준 출력에만 로그를 씁니다. 앱 코드와 템플릿에 Loki 주소나 비밀번호를 넣지 않으므로, 노드에서 컨테이너 로그를 읽어 보내는 수집기(DaemonSet)가 필요합니다.
- 수집기는 기술 스택 밖이라 ADR로 정합니다.
- 공개 승인은 개발 pod를 다시 빌드하지 않고 그대로 공개 주소로 올립니다(ADR 0011). 앱마다 네임스페이스 `app-<프로젝트 ID>` 하나에 개발·공개 release가 함께 있고, pod 하나가 두 환경을 함께 맡기도 합니다. 그래서 **pod 라벨로는 환경(DEV·PROD)을 정할 수 없습니다.**

## 검토한 선택지

1. **Fluent Bit (공식 Helm 차트)**
   - 장점: C로 만든 가벼운 수집기라 노드당 메모리가 수십 MB입니다. Loki 출력, 쿠버네티스 메타데이터, 파일 버퍼, Lua 가공을 기본으로 갖췄습니다. CNCF 졸업 프로젝트이고 EKS에서 많이 씁니다.
   - 단점: 설정이 Fluent Bit 고유 형식이고, 라벨 가공은 Lua로 짜야 합니다.
2. **Grafana Alloy**
   - 장점: Loki와 같은 회사가 만들어 Loki 라벨·구조화 메타데이터를 다루기 쉽습니다.
   - 단점: Go로 만든 범용 수집기라 노드당 메모리가 더 듭니다. 설정 언어(River)를 따로 익혀야 하고, 지표 수집은 이미 SSAFY EC2의 Prometheus가 하므로 범용성이 필요 없습니다.
3. **Promtail**
   - 장점: Loki 전용이라 단순합니다.
   - 단점: 지원이 끝나(Alloy로 대체) 새로 들일 이유가 없습니다.
4. **CloudWatch Logs(Fluent Bit for AWS) → 필요할 때 조회**
   - 장점: AWS가 관리합니다.
   - 단점: 수집 요금이 GB당 붙어 끈 이유(비용)와 맞지 않고, 운영 관리가 Loki로 조회하는 구조와 맞지 않습니다.

환경 구분은 다음을 검토했습니다.

1. **이미지 digest를 구조화 메타데이터로 보내고, 운영 관리가 그 환경의 이미지 digest로 거른다**
   - 장점: 수집기가 배포 상태(routing)를 몰라도 됩니다. 승격해도 pod를 다시 띄우지 않습니다. 같은 pod면 두 환경에 같은 로그가 보여, 앱 주소로 수집하는 지표(OPS-03)와 의미가 같습니다.
   - 단점: 새로 배포하면 이전 이미지의 로그는 그 환경 조회에서 빠집니다.
2. **pod에 env 라벨을 붙인다**
   - 단점: 승격 때 pod 라벨을 바꾸면 pod가 다시 떠서 ADR 0011(승격 때 다시 배포하지 않음)과 맞지 않습니다. pod 하나가 두 환경을 맡을 때 값을 하나로 정할 수 없습니다.
3. **release(배포 ID)를 라벨로 보내고 운영 관리가 env → release를 찾는다**
   - 단점: 운영 관리 DB에는 release가 없고 이미지 이름만 있습니다. 배포 정의 저장소를 읽어야 합니다.

## 결정

**Fluent Bit**(공식 차트 `fluent/fluent-bit` 0.58.3, Fluent Bit 5.1.3)를 DaemonSet으로 두고, 환경은 **이미지 digest(구조화 메타데이터 `image_digest`)**로 고릅니다.

- **설치**: `infra/k8s/eks/bootstrap.sh`가 Argo CD Application `gscode-log-collector`를 등록합니다. 차트는 Fluent Bit 공식 Helm 저장소에서 버전을 고정해 받고, 차트 값(`values.yaml`)과 Namespace(`logging`)·ExternalSecret(kustomize)은 플랫폼 저장소 `infra/k8s/eks/log-collector`에서 읽습니다. 설정을 바꾸면 MR이 `master`에 병합될 때 반영됩니다(ADR 0023).
- **수집**: 노드의 `/var/log/containers/*.log`(CRI 형식)를 읽습니다. 수집기 자신의 로그는 읽지 않습니다. 사용자 앱(`app-*`)과 플랫폼 앱(`gscode`)은 모두 보내고, 그 밖의 네임스페이스(`kube-system`, `argocd`, 게이트웨이 등)는 오류·경고만 보냅니다. 헬스체크·지표 수집 요청 줄(`/actuator/`, `kube-probe`, `ELB-HealthChecker`)은 오류가 아니면 버립니다.
- **라벨**(값이 계속 늘어나는 것은 라벨로 두지 않습니다)

  | 대상 | 라벨 | 값 |
  | --- | --- | --- |
  | 공통 | `job` | `eks` |
  | 사용자 앱(`app-<id>`) | `app_id` | 네임스페이스의 프로젝트 ID |
  | | `source` | `BE`. 백엔드가 JSON `source="FE"`로 남긴 줄은 `FE`(가드레일 G-12) |
  | 그 밖의 네임스페이스 | `namespace`, `app` | `app`은 pod 라벨 `app.kubernetes.io/name` → `app` → `k8s-app` → 컨테이너 이름 순 |
  | 공통 | `level` | `error`·`warn`·`info`·`debug`·`trace`. JSON의 `level`, klog(`E1027`), logfmt(`level=`), Nginx(`[error]`), Spring Boot 기본 형식(` ERROR `) 순으로 찾고 없으면 `info` |

  구조화 메타데이터: `pod`, `container`, `node`, `image_digest`(컨테이너 이미지의 `sha256:…`). Loki 3.7·schema v13이라 따로 켜지 않아도 받습니다.
- **로그 줄**: 원문을 그대로 보냅니다. Spring Boot 기본 텍스트 형식의 예외 스택(여러 줄)은 앞의 로그 줄과 한 줄로 묶습니다.
- **운영 관리 질의**: `{app_id="<id>",level="error",source=~"FE|BE"} | image_digest="<그 환경의 develop_image_name·deploy_image_name의 digest>"`. 이미지 이름에 digest가 없으면(로컬 더미) 앱 전체를 봅니다. 5xx 건수(Prometheus)의 `status`·`uri` 조건은 지표 라벨이라 Loki와 관계없습니다.
- **전송**: `https://<tls_domain>:3100/loki/api/v1/push`, 계정 `gscode-log-collector`. Loki 주소는 운영 관리와 같은 Parameter Store `ops/loki-url`에서 호스트만 꺼내고, 비밀번호는 `monitoring/loki-push-password`(Ansible vault `vault_monitoring_push_password`와 같은 값)에서 ExternalSecret으로 넣습니다. 서버 주소는 저장소에 두지 않습니다.
- **버퍼·재시도**: 읽은 위치(DB)와 보내지 못한 로그를 노드의 `/var/fluent-bit/state`에 둡니다. 수집기 pod가 다시 떠도 이어서 보내고, Loki가 멈춰도 노드 디스크 1GB까지 쌓아 두고 계속 다시 보냅니다. 7일 넘은 로그는 Loki가 400으로 거절하고 수집기는 버립니다.
- **자원**: 노드당 requests CPU 50m·메모리 64Mi, 메모리 상한 128Mi. 모든 노드에 뜨도록 taint를 무시하고 `system-node-critical` 우선순위를 씁니다.

## 영향

- 플랫폼 앱과 사용자 앱 로그가 pod 재시작·노드 교체 뒤에도 Loki에 14일 남습니다.
- **새로 배포하면 이전 이미지의 오류 로그는 운영 관리 오류 조회에서 빠지고** 현재 이미지의 오류만 보입니다. 이전 로그도 Loki에는 보관 기간 동안 남아 Loki에서 직접 조회할 수 있습니다.
- 로그는 NAT를 거쳐 나가므로 NAT 처리 요금(GB당 0.045 USD)이 늘어납니다. 하루 전송량은 운영 적용 뒤 재서 [예산](../../04-team/budget.md)에 적습니다.
- 노드마다 CPU 50m·메모리 64Mi를 예약해 사용자 앱이 쓸 자리가 그만큼 줄어듭니다(`t4g.medium` 기준 CPU 2.5%, 메모리 약 2%).
- 가드레일 G-11대로 배포 정의 저장소의 앱 차트가 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)의 컨테이너에 `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash`를 넣어 사용자 앱 백엔드 로그를 JSON 한 줄로 바꿉니다([배포 정의 저장소 MR !7](https://lab.ssafy.com/gscode/gscode-deploy-manifests/-/merge_requests/7), S15P31A406-333). 병합하면 운영 Argo CD가 모든 백엔드 앱 pod를 롤링 재시작하므로 병합 시점은 사람이 정합니다. 그전에 뜬 앱의 Spring Boot 기본 텍스트 형식 로그에서도 레벨을 찾아 동작합니다.
- 브라우저 JavaScript 오류는 노드 로그에 남지 않아 이 수집기로 모을 수 없습니다. 앱 백엔드가 받아 `source="FE"`로 남기는 경로(G-12)는 fullstack 표준 템플릿에 기본으로 들어 있고(S15P31A406-334), 정적 앱은 오류 로그가 없습니다(운영 관리 기능 명세 9.1.7).
- Fluent Bit 차트 버전을 올리면 `bootstrap.sh`의 `FLUENT_BIT_CHART_VERSION`, `values.yaml`의 `image.tag`, `log-collector/tests`의 버전을 함께 바꿉니다.
