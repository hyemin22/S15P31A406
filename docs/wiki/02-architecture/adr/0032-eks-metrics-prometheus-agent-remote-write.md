# 0032. 운영 EKS의 노드·pod 지표는 클러스터 안의 Prometheus Agent가 모아 SSAFY EC2의 Prometheus로 remote_write한다

- 상태: 제안
- 날짜: 2026-10-28
- 결정자: 정예준
- 관련: S15P31A406-309, S15P31A406-359(노드 그룹별 pod 수), S15P31A406-308(Grafana), S15P31A406-205(Prometheus·Loki 서버), [ADR 0009](0009-ssafy-ec2-ansible-docker-compose.md), [ADR 0021](0021-app-monitoring-service-tokens.md), [ADR 0023](0023-platform-ci-gitlab-runner-gitops.md), [ADR 0030](0030-fluent-bit-log-collector.md)

## 배경

- SSAFY EC2의 Prometheus는 지금 사용자 앱의 `/actuator/prometheus`만 앱 주소로 수집합니다(ADR 0021, `job="gscode-apps"`). EKS 노드의 CPU·메모리, pod 재시작·준비 상태, Deployment replica 같은 **클러스터 지표는 어디에도 모이지 않습니다.** 노드가 늘어나는 이유(Cluster Autoscaler)나 pod가 다시 뜨는 이유를 볼 곳이 없습니다.
- 플랫폼 개발자는 SSAFY EC2의 Grafana(S15P31A406-308)로 Prometheus·Loki를 봅니다. 클러스터 지표도 같은 곳에서 보려고 합니다.
- 비용 때문에 CloudWatch를 끄는 방향으로 운영합니다(제어 평면 로그 끔, ADR 0030). 2026-10-28 사용자 결정: **EKS 안에 수집기를 두고 SSAFY EC2의 Prometheus로 보낸다.** AWS 별도 서비스 요금 없이 NAT 처리량만 듭니다. CloudWatch Container Insights는 쓰지 않습니다.
- 수집기는 기술 스택 밖이라 ADR로 정합니다.

## 검토한 선택지

수집 방식

1. **클러스터 안의 수집기가 모아 EC2 Prometheus로 remote_write**
   - 장점: 클러스터 밖으로 여는 것이 없습니다. 나가는 연결 하나(NAT → EC2 `:9090`)만 있고, EC2 방화벽은 이미 NAT 공인 IP를 받습니다(`GSCODE-MONITORING`). 보낼 지표를 클러스터 안에서 줄인 뒤 보내 전송량이 작습니다. 로그 수집기(ADR 0030)와 같은 모양입니다.
   - 단점: 수집기 pod 하나만큼 노드 자원을 씁니다. EC2 Prometheus에 쓰기 경로(remote_write 수신)를 열어야 합니다.
2. **EC2 Prometheus가 EKS를 직접 긁기**(API 서버 프록시 또는 kubelet·kube-state-metrics를 밖으로 노출)
   - 장점: 클러스터 안에 수집기가 없습니다.
   - 단점: kubelet은 사설 서브넷에 있어 밖에서 닿지 않습니다. API 서버 프록시로 긁으려면 EC2에 클러스터 자격 증명(`nodes/proxy` 권한 — kubelet의 exec 등 다른 API까지 열림)을 두고, 공개 API 엔드포인트 허용 목록(`cluster_endpoint_public_access_cidrs`)에 SSAFY EC2 IP를 더해야 합니다. 걸러지지 않은 cAdvisor 원본(노드마다 수천 줄)이 30초마다 NAT 반대 방향(인터넷 → EKS 공개 엔드포인트)으로 오가고, API 서버에 부하가 갑니다.
3. **CloudWatch Container Insights**
   - 장점: AWS가 관리합니다.
   - 단점: 지표마다 요금(사용자 결정으로 제외)이고, Grafana에서 보려면 CloudWatch 데이터 소스와 IAM을 따로 둬야 합니다.

수집기

1. **Prometheus Agent 모드**(`prometheus --agent`, 공식 차트 `prometheus-community/prometheus`)
   - 장점: EC2와 같은 Prometheus v3.15.1이라 설정 문법·relabel·수집 동작이 같고, `promtool check config --agent`로 검사합니다. 저장·조회·규칙 평가를 하지 않아 메모리가 작고, WAL로 EC2가 멈춘 동안 쌓았다가 다시 보냅니다. 공식 차트가 kube-state-metrics를 서브차트로 함께 줘 Argo CD Application 하나로 둘 다 버전을 고정합니다.
   - 단점: 차트 기본값(넓은 ClusterRole, node-exporter·Alertmanager·Pushgateway)을 꺼야 합니다.
2. **Grafana Alloy**
   - 단점: 범용 수집기라 더 무겁고 설정 언어(River)를 따로 익혀야 합니다. 로그는 이미 Fluent Bit가 맡습니다(ADR 0030).
3. **OpenTelemetry Collector, vmagent**
   - 단점: Prometheus 수집 기능은 같지만 우리 스택(Prometheus·Grafana)에 없는 도구를 하나 더 들입니다. vmagent는 VictoriaMetrics 쪽 도구입니다.
4. **kube-prometheus-stack**
   - 단점: Prometheus Operator, Alertmanager, node-exporter, 규칙·대시보드 수십 개를 함께 설치해 노드 3대(t4g.medium)에 비해 큽니다.

플랫폼 백엔드(인증·배포·운영 관리)의 `/actuator/prometheus`

- 이번에는 **수집하지 않습니다.** 배포 플랫폼과 운영 관리는 의존성만 있고 `prometheus` 엔드포인트를 노출하지 않으며(클러스터 안의 다른 Pod가 토큰 없이 읽지 못하게 2026-11-10 닫음, S15P31A406-557), 인증 서버는 의존성이 없습니다. 사용자 앱처럼 운영 관리 수집 대상 목록에 들어 있지도 않습니다. 모으려면 세 앱이 같은 방식으로 엔드포인트를 열고(보호 포함) Agent에 `gscode` 네임스페이스 대상(네임스페이스 한정 Role)을 더해야 해 범위가 다릅니다. 후속 이슈로 둡니다.
- 그전에도 플랫폼 앱의 CPU·메모리(cAdvisor), 재시작·준비 상태·replica(kube-state-metrics), 로그(Loki, `namespace="gscode"`)는 Grafana에서 봅니다.

## 결정

**클러스터 안에서 Prometheus Agent(pod 하나)와 kube-state-metrics(pod 하나)를 띄워 30초마다 수집하고, 줄인 지표를 SSAFY EC2의 Prometheus로 remote_write합니다.** 노드마다 띄우는 node-exporter는 두지 않고 노드 CPU·메모리는 cAdvisor의 노드 전체(cgroup 루트) 값으로 봅니다.

- **설치**: `infra/k8s/eks/bootstrap.sh`가 Argo CD Application `gscode-metrics-collector`를 등록합니다. 차트는 `prometheus-community/prometheus` 29.39.0(Prometheus v3.15.1, kube-state-metrics 8.7.1·v2.20.0)이고, 차트 값(`values.yaml`)과 Namespace(`monitoring`)·RBAC·ExternalSecret(kustomize)은 플랫폼 저장소 `infra/k8s/eks/metrics-collector`에서 읽습니다. 플랫폼 노드 그룹(`gscode.kr/zone=platform`)에 둡니다.
- **설정 파일**: Prometheus 설정은 환경 변수를 읽지 못합니다. 서버 주소를 저장소에 두지 않으려고 **설정 파일 전체를 ExternalSecret 템플릿**으로 두고, External Secrets가 Parameter Store의 `ops/prometheus-url`(운영 관리와 같은 주소)과 `monitoring/metrics-push-password`로 채워 Secret `metrics-agent-config`를 만듭니다. 차트는 이 Secret을 설정으로 마운트하고(`configFromSecret`), sidecar가 바뀐 설정을 다시 읽게 합니다.
- **수집 대상**

  | job | 대상 | 보내는 지표 |
  | --- | --- | --- |
  | `kubernetes-cadvisor` | 노드 kubelet `:10250/metrics/cadvisor` | `container_cpu_usage_seconds_total`, `container_memory_working_set_bytes` — 컨테이너별과 노드 전체(`id="/"`)만 |
  | `kubernetes-kubelet` | 노드 kubelet `:10250/metrics` | `kubelet_running_pods`, `kubelet_volume_stats_{used,capacity}_bytes` |
  | `kube-state-metrics` | Service `kube-state-metrics.monitoring.svc:8080` | 노드 정보·Ready·CPU·메모리 용량·pod 상한(allocatable pods)·노드 그룹(`kube_node_labels`), pod 상태·Ready·놓인 노드(`kube_pod_info`)·재시작·대기 이유·CPU·메모리 requests·limits, Deployment 원하는·가용 replica |
  | `metrics-agent` | 자신(`localhost:9090`) | 보낸 바이트·샘플, 실패, 밀림(전송량 측정용) |

- **권한(RBAC)**: 차트의 ClusterRole은 끄고 `nodes` list·watch와 `nodes/metrics` get만 줍니다. kubelet은 API 서버 프록시(`nodes/proxy`, exec 등까지 열림)가 아니라 노드 주소로 직접 부르고, 서비스 계정 토큰과 클러스터 CA로 인증합니다. kube-state-metrics는 Service 주소로 부르므로 Service·Endpoints 권한이 없습니다. kube-state-metrics 자신은 `nodes`·`pods`·`deployments` list·watch만 가집니다.
- **카디널리티(전송량)**: 값이 계속 바뀌거나 긴 라벨은 지웁니다.
  - cAdvisor: pod 단위 합계(`container=""`)·pause 컨테이너·시스템 cgroup을 버리고, `id`(cgroup 경로)·`name`(런타임 ID)·`image`를 지웁니다. 노드 전체 줄만 `id="/"`를 남깁니다.
  - kube-state-metrics: 서브차트의 `--resources`·`--metric-allowlist`로 대시보드가 쓰는 14개 지표만 내고, 수집 때 노드 상태는 `Ready`만, 용량·requests·limits는 CPU·메모리만(예약 가능량은 pod 상한도) 남기고 `uid`를 지웁니다.
  - 노드 그룹별 pod 수(S15P31A406-359): `kube_pod_info`(pod → 노드)와 `kube_node_labels`(노드 → 노드 그룹)를 더 냅니다. 노드 라벨은 `--metric-labels-allowlist=nodes=[eks.amazonaws.com/nodegroup]`로 노드 그룹 하나만 내고, 수집 때 `nodegroup` 라벨(`platform`·`service`, Terraform이 노드 그룹 이름 뒤에 붙인 26자를 뗌)로 옮깁니다. `kube_pod_info`는 `namespace`·`pod`·`node`만 남기고 주소(`host_ip`·`pod_ip`)·소유자(`created_by_*`)·`priority_class`·`host_network`를 지웁니다. pod 하나에 1개, 노드 하나에 2개(`kube_node_labels`, pod 상한)가 늘어 지금 규모에서 80개 안팎입니다.
  - 수집기 자신의 지표는 6개만, 서버 주소 라벨(`url`)을 지웁니다. 지표 설명(metadata)은 보내지 않습니다.
  - 사용자 앱 네임스페이스(`app-<ID>`)에는 Loki·앱 지표와 같은 `app_id` 라벨을 붙입니다(새 시계열은 생기지 않음).
  - 수집 대상별 `sample_limit`(노드당 cAdvisor 3,000, kubelet 500, kube-state-metrics 10,000)을 넘으면 그 수집을 버려 전송량이 갑자기 늘지 않게 합니다.
- **라벨**: 모든 시계열에 외부 라벨 `cluster="gscode-eks"`를 붙여 EC2가 직접 수집한 것(`job="gscode-apps"` 등)과 나눕니다. 노드 지표는 `node`(노드 이름)·`zone`(`platform`·`service`) 라벨을 가집니다. 노드 그룹은 `kube_node_labels`의 `nodegroup` 라벨로 `node`에 붙여 봅니다.
- **전송**: `https://<tls_domain>:9090/api/v1/write`, 계정 `gscode-metrics-collector`(Ansible vault `vault_monitoring_metrics_push_password` = Parameter Store `monitoring/metrics-push-password`). 30초마다 모아 보내고(`batch_send_deadline`), EC2가 멈추면 WAL(emptyDir 1Gi)에 2시간까지 두었다가 다시 보냅니다.
- **EC2 Prometheus**: `--web.enable-remote-write-receiver`로 수신을 켭니다. 앞의 Nginx가 9090 포트에서 `POST /api/v1/write`만 지표 전송 계정으로 받고, 나머지는 지금처럼 조회 계정의 GET만 받습니다. 방화벽(`GSCODE-MONITORING`, EKS NAT IP 포함)은 그대로입니다. 계정 셋(조회·로그 전송·지표 전송)과 Grafana 관리자 비밀번호는 모두 다른 값이어야 하며, 플레이북이 검사합니다.
- **자원**: Agent requests CPU 50m·메모리 128Mi(상한 384Mi), 설정 다시 읽기 sidecar 5m·16Mi(상한 32Mi), kube-state-metrics 10m·32Mi(상한 128Mi). 모두 합쳐 CPU 65m·메모리 176Mi를 예약합니다. taint가 없는 플랫폼 노드에 두므로 toleration은 없습니다.

## 영향

- Grafana(S15P31A406-308)의 「EKS 인프라」 대시보드로 노드 그룹별 노드·pod 수와 pod 상한 사용률, 앱(`app-<ID>`)별 pod 수, 노드·네임스페이스·pod 자원, 재시작·준비 상태, Deployment replica, 수집기 전송량을 봅니다. 「앱 지표」 대시보드의 pod 자원 패널도 이 값을 씁니다.
- **전송량(추정)**: 지금 규모(노드 3대, pod 70개 안팎)에서 보내는 시계열은 1,600개 안팎(노드 그룹별 pod 수용 80개 안팎 포함), 30초마다 초당 53샘플쯤입니다. remote_write(snappy 압축, 라벨 포함)는 샘플당 20~40바이트로 보면 하루 0.09~0.18GB, HTTPS·헤더를 더해 **하루 약 0.1~0.2GB, 월 3~6GB**입니다. NAT 처리 요금(GB당 0.045 USD)으로 **월 0.14~0.27 USD**이고, 인터넷 전송은 계정 전체 월 100GB 무료 안이라 0입니다. 운영에 켠 뒤 「EKS 인프라」의 「최근 하루 전송량」(`prometheus_remote_storage_bytes_total`)으로 재서 [예산](../../04-team/budget.md)을 고칩니다. pod 수에 거의 비례해 늘어납니다.
  - **측정 결과(2026-11-02, S15P31A406-406)**: 「최근 하루 전송량」은 하루 약 72.6MiB, 월 약 2.2GB로 추정보다 적었습니다. NAT 처리 요금으로 월 약 0.10 USD이고, 30초 수집 간격을 유지합니다.
- EC2 Prometheus에 하루 수 MB가 더 쌓입니다(보관 15일 또는 10GB 안).
- EC2 Prometheus가 쓰기를 받게 되므로, 지표 전송 비밀번호가 새면 가짜 지표를 넣을 수 있습니다. 계정을 따로 두고 9090 포트는 허용 IP만 받으므로, 비밀번호가 새면 vault와 Parameter Store를 함께 바꿉니다.
- kubelet 서빙 인증서는 EKS가 클러스터 CA로 서명해 주는 것을 전제로 CA를 검증합니다. 운영에서 `up{job="kubernetes-cadvisor"} == 0`이고 수집기 로그에 인증서 오류가 나오면, 원인을 확인한 뒤 그 job에만 `insecure_skip_verify`를 검토합니다. 노드 보안 그룹은 노드끼리 1025~65535 포트를 열어(terraform-aws-modules/eks 기본 규칙) pod에서 다른 노드의 10250에 닿는다고 봅니다.
- 컨테이너를 다시 띄우는 순간 이전 컨테이너의 cAdvisor 줄이 잠시 함께 나오면, `id`·`name`을 지워 같은 라벨이 되어 한쪽 샘플이 버려질 수 있습니다(수집기 로그의 duplicate 경고). 잠깐이라 대시보드에는 영향이 없습니다.
- 노드 디스크 사용량은 node-exporter가 없어 보지 못합니다. PVC 사용량은 `kubelet_volume_stats_*`로 봅니다.
- 차트 버전을 올리면 `bootstrap.sh`의 `METRICS_CHART_VERSION`과 `metrics-collector/tests`의 버전을 함께 바꿉니다.
