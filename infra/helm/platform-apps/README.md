# 플랫폼 앱 차트

인증·배포·운영 앱을 배포하는 차트입니다. 운영 반영은 배포 정의 저장소의 플랫폼 값과 Argo CD를 사용합니다([ADR 0023](../../../docs/wiki/02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)). 비밀값을 values에 넣지 않습니다.

## ops 내부 호출 Secret

`opsDeploymentInternal.enabled`의 기본값은 false입니다. 인증 서버가 발급한 `OPS_DEPLOYMENT_INTERNAL` JWT를 SSM에 등록한 뒤 운영 담당자가 활성화합니다. 발급·공개키 검증·등록 명령은 [인증 서버 README](../../../auth/README.md#ops-내부-호출-secret-생성)를 따릅니다.

```yaml
opsDeploymentInternal:
  enabled: true
  secretName: gscode-ops-deployment-internal-v1
```

활성화하면 ExternalSecret이 `<global.ssmPrefix>/service-tokens/ops-deployment-internal`을 읽어 `secretName`의 `token` 키를 만듭니다. ops와 배포 플랫폼의 컨테이너에는 같은 키를 `OPS_DEPLOYMENT_INTERNAL_TOKEN` 환경변수로 주입합니다. 인증 서버에는 이 토큰을 주입하지 않습니다. 차트는 ops replicas와 외부 경로를 바꾸지 않습니다.

SSM 값이 없거나 ExternalSecret 동기화가 실패하면 필수 Secret을 참조하는 Pod가 시작을 기다립니다. SSM 등록을 먼저 끝내고 활성화합니다. 실행 중인 프로세스는 Secret 변경만으로 환경변수를 다시 읽지 않으므로, 교체·재시작은 운영 담당자가 진행합니다. 자동 재발급·자동 재시작 설정은 없습니다.

## 검증

Helm·Node 24가 있는 환경에서 저장소 루트에서 실행합니다. 클러스터·AWS에는 접근하지 않고 차트를 로컬 렌더링합니다. Helm 경로는 `HELM_BINARY`로 지정할 수 있습니다.

```sh
node --test infra/helm/platform-apps/tests/service-token.test.mjs
```

기본 비활성화, SSM 경로, 양쪽의 동일 Secret 참조, 인증 서버 제외, Secret 이름·환경별 prefix 변경을 검사합니다. `service-token-tools` CI 잡에서 발급·등록 도구 테스트와 함께 실행합니다.
