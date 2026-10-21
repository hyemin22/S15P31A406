# 로컬 Kubernetes와 Harbor 연결

관련 이슈: S15P31A406-147. 로컬 통합 테스트에서 운영의 EKS·ECR 대신 **Docker Desktop Kubernetes**와 **Harbor**를 씁니다([로컬 통합 테스트 3-1절](local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)).
이 문서는 둘을 연결하면서 확인한 동작과 그에 맞춘 설정, 다시 확인하는 방법을 기록합니다.

## 요약

- Docker Desktop Kubernetes(kind 방식)의 노드는 이미지를 레지스트리에서 직접 받지 않고 **Docker Desktop 내장 미러**(`registry-mirror:1273`)로 받습니다. 이 미러는 **Docker 엔진에 이미 있는 이미지만** 줍니다.
- 그래서 Harbor에만 있는 이미지(Jenkins나 스크립트가 컨테이너 안에서 올린 이미지)는 `ImagePullBackOff`가 됩니다.
- 노드의 containerd에 **Harbor 주소 전용 설정**(`/etc/containerd/certs.d/host.docker.internal:18084/hosts.toml`)을 넣으면 그 주소만 미러를 거치지 않고 Harbor에서 직접 받습니다. `infra/k8s/local/bootstrap.sh`가 넣고, Kubernetes를 초기화하면 다시 넣어야 합니다.
- Harbor 주소는 컨테이너·노드·pod가 모두 같은 이름으로 닿는 **`host.docker.internal:18084`** 로 둡니다.
- 연결 상태는 **`bash infra/k8s/local/check-harbor.sh`** 로 확인합니다.

## 확인한 환경 (2026-10-20)

| 항목 | 값 |
| --- | --- |
| Docker Desktop | 4.82.0 (엔진 29.6.1), Windows 11, WSL2 |
| Kubernetes | v1.36.1, kind 방식(노드 `desktop-control-plane`, 노드 컨테이너는 `docker ps`에 보이지 않음) |
| 노드 런타임 | containerd 2.3.1 |
| Harbor | Helm 차트 `harbor/harbor` 1.19.4 (앱 2.15.4), 클러스터 안에 LoadBalancer로 설치 |

Docker Desktop은 Kubernetes를 kubeadm 방식(노드 하나, Docker 엔진을 그대로 씀)과 kind 방식 중 하나로 만듭니다. 아래 내용은 **kind 방식**의 동작입니다. kubeadm 방식이라면 노드가 Docker 엔진으로 이미지를 받으므로 결과가 다를 수 있습니다. 노드 이름이 `desktop-control-plane`이고 런타임이 `containerd`이면 kind 방식입니다.

```sh
kubectl --context docker-desktop get nodes -o wide
```

## 실험 기록

### 1. localhost 레지스트리 이미지는 받아진다 (하지만 착시)

임시 레지스트리(`registry:2`)를 `127.0.0.1:5099`로 띄우고, 호스트의 Docker로 `busybox`를 올린 뒤 pod로 받았습니다.

```sh
docker run -d --rm --name probe-registry -p 127.0.0.1:5099:5000 registry:2
docker tag busybox:1.37 localhost:5099/probe/busybox:1 && docker push localhost:5099/probe/busybox:1
kubectl --context docker-desktop run probe --image=localhost:5099/probe/busybox:1 --restart=Never --command -- echo ok
```

pod는 성공했습니다. 하지만 이 이미지는 **Docker 엔진에도 있는** 이미지라서, 레지스트리에서 받았는지 엔진에서 받았는지 구분되지 않습니다.

### 2. 레지스트리에만 있는 이미지는 받지 못한다

이미지를 레지스트리에 올린 뒤 Docker 엔진에서 지우고 다시 받았습니다.

```sh
docker tag alpine:3.22 localhost:5099/probe/alpine:only-in-registry
docker push localhost:5099/probe/alpine:only-in-registry
docker rmi localhost:5099/probe/alpine:only-in-registry alpine:3.22
kubectl --context docker-desktop run probe2 --image=localhost:5099/probe/alpine:only-in-registry --restart=Never --command -- echo ok
```

`ImagePullBackOff`였고, 이벤트는 다음과 같았습니다. 레지스트리 로그에는 요청이 하나도 없었습니다.

```text
failed to resolve reference "localhost:5099/probe/alpine:only-in-registry":
unexpected status from HEAD request to http://registry-mirror:1273/v2/probe/alpine/manifests/only-in-registry?ns=localhost%3A5099: 500 Internal Server Error
```

노드는 레지스트리 주소와 관계없이 내장 미러에 묻고, 미러는 Docker 엔진에 없는 이미지를 주지 못합니다.

### 3. 노드의 containerd 설정

`kubectl debug node`로 노드 파일을 읽었습니다(읽기만 함).

```sh
MSYS_NO_PATHCONV=1 kubectl --context docker-desktop debug node/desktop-control-plane --image=busybox:1.37 --profile=sysadmin -- \
  chroot /host sh -c 'grep -A1 config_path /etc/containerd/config.toml; cat /etc/containerd/certs.d/_default/hosts.toml'
```

```toml
# /etc/containerd/config.toml
[plugins."io.containerd.grpc.v1.cri".registry]
  config_path = "/etc/containerd/certs.d"

# /etc/containerd/certs.d/_default/hosts.toml (모든 레지스트리의 기본값)
[host."http://registry-mirror:1273"]
capabilities = ["pull", "resolve"]
skip_verify = true
```

containerd는 `certs.d/<레지스트리 주소>/hosts.toml`이 있으면 그 주소에는 `_default` 대신 그 파일을 씁니다. 파일은 containerd를 다시 시작하지 않아도 다음 이미지 받기부터 적용됩니다.
Git Bash에서는 `/host` 같은 경로가 Windows 경로로 바뀌므로 `MSYS_NO_PATHCONV=1`을 붙입니다.

### 4. Harbor 주소 전용 설정을 넣으면 Harbor에서 직접 받는다

Harbor 주소에 아래 파일을 넣고, Harbor에만 있는 이미지를 digest로 받았습니다.

```toml
# /etc/containerd/certs.d/host.docker.internal:18084/hosts.toml
server = "http://host.docker.internal:18084"

[host."http://host.docker.internal:18084"]
  capabilities = ["pull", "resolve"]
```

pod가 성공했고, Harbor 앞단 nginx 접근 로그에 노드의 요청이 남았습니다.

```text
"HEAD /v2/apps/harbor-check/manifests/sha256:9778… HTTP/1.1" 401 0 "-" "containerd/v2.3.1"
"HEAD /v2/apps/harbor-check/manifests/sha256:9778… HTTP/1.1" 200 0 "-" "containerd/v2.3.1"
```

처음 401은 토큰을 받기 전의 정상 응답이고, 공개 프로젝트라 익명 토큰으로 200을 받습니다.
이 파일을 지우면 2번과 같은 `registry-mirror` 오류로 돌아가는 것도 확인했습니다.

### 5. 어느 주소로 Harbor에 닿는가

| 접근하는 곳 | `localhost:18084` | `host.docker.internal:18084` |
| --- | --- | --- |
| 호스트(Windows) | 닿음 | **닿지 않음**. hosts 파일에서 랜 IP(예: 192.168.x.x)로 풀리는데, LoadBalancer는 루프백에만 열림 |
| 컨테이너(Jenkins, crane 등) | 컨테이너 자신 | 닿음 |
| 노드(containerd) | 노드 자신 | 닿음(192.168.65.254) |
| pod | pod 자신 | 닿음 |

Harbor는 이미지를 받을 때 토큰 발급 주소(`externalURL`)로 클라이언트를 보냅니다. 이 주소가 접근하는 곳마다 다르게 풀리면 인증이 실패합니다. 그래서 `externalURL`과 이미지 이름은 모두 `host.docker.internal:18084`로 쓰고, 이미지는 호스트가 아니라 **컨테이너 안에서** 올립니다(crane, oras). Harbor 화면은 호스트에서 `http://localhost:18084`로 엽니다.
같은 이유로 pod도 `host.docker.internal:<포트>`로 호스트에 publish한 서비스(SeaweedFS `18333` 등)에 닿습니다.

### 6. 로봇 계정 이름의 `$`

Harbor 로봇 계정의 기본 이름은 `robot$<이름>`입니다. `.env`를 읽는 Docker Compose가 `$<이름>`을 변수로 풀어 버리므로, `bootstrap.sh`는 Harbor 설정의 로봇 이름 접두사를 `robot-`으로 바꾼 뒤 계정(`robot-gscode`)을 만듭니다.

## 설정 (bootstrap.sh가 하는 일)

| 항목 | 값 | 이유 |
| --- | --- | --- |
| Harbor 노출 | LoadBalancer, 포트 18084, TLS 없음 | Docker Desktop이 LoadBalancer를 호스트 루프백에 엶 |
| `externalURL` | `http://host.docker.internal:18084` | 5번 |
| 노드 containerd | `certs.d/host.docker.internal:18084/hosts.toml` | 4번. hostPath를 마운트한 일회성 pod로 씀 |
| 프로젝트 | `apps`, 공개 | 노드가 Pull Secret 없이 받음. 운영 ECR의 `apps/` 접두사와 같음 |
| 로봇 계정 | `robot-gscode`, `apps`에 push·pull·태그 생성 | 6번. 비밀값은 만들 때만 보이므로 `.env`에 바로 넣음 |
| 취약점 검사(Trivy) | 끔 | 로컬 자원 절약. 운영은 ECR이 Push 때 검사 |

운영(EKS·ECR)에는 이 문제가 없습니다. EKS 노드는 ECR에서 직접 받고, 인증은 노드 IAM 역할이 맡습니다.

## 다시 확인하기

```sh
bash infra/k8s/local/check-harbor.sh
```

| 단계 | 확인 | 실패하면 |
| --- | --- | --- |
| 1 | Harbor가 `localhost:18084`에서 응답 | `bootstrap.sh` 실행 |
| 2 | 노드에 Harbor 주소 전용 `hosts.toml`이 있음 | Kubernetes를 초기화했거나 Docker Desktop을 새로 설치함. `bootstrap.sh` 다시 실행 |
| 3 | 로봇 계정으로 Harbor에만 있는 새 이미지를 올림(라벨에 시각을 넣어 매번 새 digest) | `.env`의 `HARBOR_ROBOT_*` 확인. 지우고 `bootstrap.sh`를 다시 실행하면 새로 만듦 |
| 4 | pod가 그 digest를 `imagePullPolicy: Always`로 받음 | 이벤트에 `registry-mirror`가 보이면 2단계 문제 |
| 5 | Harbor 접근 로그에 `containerd/` 사용자 에이전트로 그 digest를 200으로 받은 기록 | 미러나 노드 캐시에서 받은 것. 2단계 확인 |

- 4단계에서 `imagePullPolicy: Always`를 쓰는 이유: 노드에 같은 digest가 이미 있으면 kubelet이 레지스트리에 묻지 않아서 미러 문제를 놓칩니다.
- 5단계에서 사용자 에이전트를 보는 이유: 3단계에서 이미지를 올린 crane의 요청도 같은 digest로 로그에 남습니다.
- 스크립트는 만든 pod와 이미지(`apps/harbor-check`)를 끝나면 지웁니다.

## 알려진 제약

- Kubernetes를 초기화(Docker Desktop의 Reset Kubernetes Cluster)하면 노드 설정과 Harbor·Argo CD가 모두 사라집니다. `.env`의 `HARBOR_ROBOT_*` 줄을 지우고 `bootstrap.sh`를 다시 실행합니다.
- Docker Desktop을 다시 시작하는 것만으로는 노드 설정이 남는 것으로 보지만, 확인하지 못했습니다. 이미지를 받지 못하면 먼저 `check-harbor.sh`를 실행합니다.
- 로컬 노드의 아키텍처는 PC에 따라 다릅니다(Windows·Intel Mac은 amd64, Apple Silicon Mac은 arm64). `check-harbor.sh`는 노드 아키텍처에 맞는 이미지를 올립니다. 운영 EKS 노드(t4g)는 ARM64이므로 실제 파이프라인은 두 아키텍처를 함께 빌드해야 합니다(S15P31A406-52).
