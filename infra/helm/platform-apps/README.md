# 플랫폼 앱 차트

인증·배포·운영 앱을 배포하는 차트입니다. 운영 반영은 배포 정의 저장소의 플랫폼 값과 Argo CD를 사용합니다([ADR 0023](../../../docs/wiki/02-architecture/adr/0023-platform-ci-gitlab-runner-gitops.md)). 비밀값을 values에 넣지 않습니다.

## 운영 관리 가짜 구현 허용

운영 관리 API에는 가짜 구현(배포 플랫폼 런타임 제어·담당 변경, 앱 백업, 공용 DB 앱 테이블 삭제)이 남아 있습니다. `FakeImplementationGuard`는 플랫폼 JWT를 검증하는 환경에서 `OPS_ALLOW_FAKES=true`가 없으면 기동을 막으므로, 차트는 `ops.allowFakes`(기본 true)를 ops 컨테이너의 `OPS_ALLOW_FAKES`로 넣고 `replicas.opsBackend: 1`로 띄웁니다(S15P31A406-269). 실제 구현 전까지 중지·보관·폐기와 담당 변경은 기록만 바뀝니다. 남은 가짜 목록은 [운영 인프라 매뉴얼 10-3](../../../docs/wiki/03-conventions/aws-infra-setup.md#10-3-배포와-argo-cd-토큰)에 있습니다. 가짜가 모두 실제 구현으로 바뀌면 false로 돌립니다.

## 운영 관리 DDL 실행 끔

앱은 운영 DB에서 DDL을 실행하지 않습니다([ADR 0026](../../../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md)). 운영 관리 API는 더 이상 기동할 때 `schema.sql`을 실행하지 않지만, 실행하던 이전 이미지로 되돌려도 공유 테이블을 건드리지 않게 차트가 `SQL_INIT_MODE=never`를 넣습니다. 운영 관리 전용 테이블·함수는 운영 관리 API를 띄우기 전에 [DB 변경 이력](../../../docs/wiki/02-architecture/db-changes/README.md)의 up SQL로 RDS에 먼저 적용합니다.

```yaml
ops:
  allowFakes: true
```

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
node --test infra/helm/platform-apps/tests/*.test.mjs
```

`service-token.test.mjs`는 기본 비활성화, SSM 경로, 양쪽의 동일 Secret 참조, 인증 서버 제외, Secret 이름·환경별 prefix 변경을 검사합니다. `ops-backend.test.mjs`는 운영 관리 pod 수와 `OPS_ALLOW_FAKES`·`SQL_INIT_MODE`, `rules-bucket.test.mjs`는 두 백엔드의 규칙 버킷을 검사합니다. `service-token-tools` CI 잡에서 발급·등록 도구 테스트와 함께 실행합니다.
