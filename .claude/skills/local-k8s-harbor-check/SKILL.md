---
name: local-k8s-harbor-check
description: 이 저장소의 로컬 통합 테스트에서 사용자가 "Harbor 연결 확인해줘", "pod가 이미지를 못 받아", "ImagePullBackOff 났어", "registry-mirror 오류", "로컬 쿠버네티스 이미지 확인"처럼 말할 때 쓴다. Docker Desktop Kubernetes의 노드가 Harbor에서 이미지를 직접 받는지 검증 스크립트로 확인하고, 실패하면 원인을 진단해 고친다.
---

# 로컬 Kubernetes ↔ Harbor 연결 확인

배경과 실험 기록은 [로컬 Kubernetes와 Harbor 연결](../../../docs/wiki/03-conventions/local-k8s-harbor.md)에 있다. 먼저 그 문서의 "요약"을 읽는다. 명령은 저장소 루트의 Git Bash 기준이다.

## 꼭 알아야 할 사실

- Docker Desktop Kubernetes(kind 방식)의 노드는 모든 레지스트리를 **내장 미러 `registry-mirror:1273`** 으로 받는다. 이 미러는 Docker 엔진에 있는 이미지만 준다. Harbor에만 있는 이미지는 노드의 containerd에 `certs.d/host.docker.internal:18084/hosts.toml`이 있어야 받는다.
- Harbor 주소는 `host.docker.internal:18084`이다. 호스트에서는 이 이름으로 닿지 않는다(랜 IP로 풀림). 호스트에서는 `localhost:18084`로 열고, 이미지는 컨테이너(crane, oras) 안에서 올린다.
- 노드에 같은 digest가 이미 있으면 kubelet이 레지스트리에 묻지 않는다. "받아졌다"만으로 Harbor 연결을 판단하지 않는다. Harbor 접근 로그에 `containerd/` 사용자 에이전트의 요청이 있어야 한다.

## 반드시 지킬 것

- `docker-desktop` 컨텍스트에서만 작업한다. 다른 컨텍스트(운영 EKS 등)에서 노드 설정을 바꾸지 않는다.
- `.env`를 `cat`하지 않는다. `HARBOR_ADMIN_PASSWORD`, `HARBOR_ROBOT_SECRET`를 출력하지 않는다.
- 노드 파일은 `bootstrap.sh`와 `check-harbor.sh`가 쓰는 방식(hostPath를 마운트한 일회성 pod)으로만 다룬다. `_default/hosts.toml`(Docker Desktop 미러 설정)은 고치지 않는다.
- Kubernetes 초기화(Reset Kubernetes Cluster)나 `helm uninstall`은 사용자가 요청할 때만 한다.

## 진행 순서

1. **검증 스크립트를 실행한다.**

   ```sh
   bash infra/k8s/local/check-harbor.sh
   ```

   다섯 단계(Harbor 응답, 노드 설정, 로봇 계정 Push, pod의 digest Pull, Harbor 접근 로그)를 확인하고, 만든 pod와 이미지는 지운다. 모두 통과하면 결과를 알리고 끝낸다.

2. **실패하면 원인별로 고친다.**

   | 실패한 단계 | 흔한 원인 | 조치 |
   | --- | --- | --- |
   | Kubernetes 연결 | Docker Desktop의 Kubernetes가 꺼짐 | 사용자에게 Docker Desktop 설정에서 켜 달라고 알린다 |
   | Harbor 응답 | Harbor가 설치되지 않았거나 pod가 뜨는 중 | `kubectl --context docker-desktop -n harbor get pods`. 없으면 `bash infra/k8s/local/bootstrap.sh` |
   | 노드 설정 | Kubernetes를 초기화함, Docker Desktop을 새로 설치함 | `bash infra/k8s/local/bootstrap.sh` (노드 설정을 다시 넣음) |
   | 로봇 계정 Push | `.env`의 `HARBOR_ROBOT_*`가 Harbor와 다름(Harbor를 다시 설치함) | `.env`에서 `HARBOR_ROBOT_NAME`, `HARBOR_ROBOT_SECRET` 줄을 지우고 `bootstrap.sh` 실행 |
   | pod Pull, 이벤트에 `registry-mirror` | 노드 설정이 없음 | `bootstrap.sh` 실행 |
   | pod Pull, `401`·`unauthorized` | `apps` 프로젝트가 공개가 아님 | Harbor 화면(`http://localhost:18084`)에서 `apps`를 공개로 바꾸거나 `bootstrap.sh` 실행 |
   | pod Pull, `connection refused`·`no such host` | Harbor LoadBalancer가 18084로 열리지 않음 | `kubectl --context docker-desktop -n harbor get svc harbor`의 포트 확인, 다른 프로그램이 18084를 쓰는지 `netstat -ano \| grep ':18084 '` |
   | Harbor 접근 로그만 실패 | 노드 캐시에서 받음, 로그 보존 시간 지남 | 스크립트를 한 번 더 실행. 계속 실패하면 노드 설정 확인 |

   고친 뒤 1단계를 다시 실행해 모두 통과하는지 확인한다.

3. **보고한다.** 통과·실패한 단계, 원인, 한 조치를 알린다. 문서에 없는 새 원인을 찾았으면 [로컬 Kubernetes와 Harbor 연결](../../../docs/wiki/03-conventions/local-k8s-harbor.md)의 실험 기록이나 알려진 제약에 더할지 사용자에게 묻는다.

## 노드 파일을 직접 볼 때

스크립트로 원인이 분명하지 않을 때만 읽는다. Git Bash에서는 `MSYS_NO_PATHCONV=1`을 붙인다. 디버그 pod는 끝나면 지운다.

```sh
MSYS_NO_PATHCONV=1 kubectl --context docker-desktop debug node/desktop-control-plane --image=busybox:1.37 --profile=sysadmin -- \
  chroot /host sh -c 'ls /etc/containerd/certs.d; cat "/etc/containerd/certs.d/host.docker.internal:18084/hosts.toml"'
kubectl --context docker-desktop get pods -o name | grep node-debugger | xargs -r kubectl --context docker-desktop delete
```
