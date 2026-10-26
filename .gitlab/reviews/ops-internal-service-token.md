# ops 배포 플랫폼 내부 호출 인증 셀프 리뷰

`feat/S15P31A406-173-ops-internal-service-token`의 서비스 토큰 발급·검증 변경을 검토했습니다. 관련 요구사항은 운영 관리의 서비스 현황 조회·Lifecycle 관리이며, 인증 기반은 S15P31A406-173과 ADR 0021에 연결합니다.

검토 범위에서 P0·P1 코드 결함은 발견하지 못했습니다. JWT 용도 간 격리·현재 Secret 비교와 SSM 등록·ExternalSecret 생성·양쪽 환경변수 주입은 구현되어 있습니다. 실제 SSM 등록·GitOps 활성화와 ops 실제 클라이언트·내부 API 연결은 운영 적용 단계로 남아 있습니다.

## 운영 연결에서 남은 항목

### Secret 생성과 환경변수 주입

[application.yaml](../../deployment/backend/src/main/resources/application.yaml#L45)은 `OPS_DEPLOYMENT_INTERNAL_TOKEN`을 읽고, 미설정 시 빈 값으로 시작합니다. [검증 코드](../../deployment/backend/src/main/kotlin/kr/co/gscode/deployment/global/auth/DeploymentInternalTokenDecoder.kt#L32)는 빈 토큰 설정에서 모든 내부 호출을 거절합니다.

현재 [백엔드 차트](../../infra/helm/platform-apps/templates/backends.yaml)와 [ExternalSecret 목록](../../infra/helm/platform-apps/templates/externalsecrets.yaml)은 `opsDeploymentInternal.enabled=true`일 때 같은 Secret의 `token` 키를 ops·배포 플랫폼에 주입합니다. 기본값 false에서는 새 Secret에 의존하지 않습니다. SSM 등록 전에 활성화하면 해당 Pod가 필수 Secret을 기다리므로 적용 순서를 지켜야 합니다.

[등록 도구](../../auth/scripts/publish-ops-internal-token.mjs)는 JWT의 RS256 서명·발급자·용도·만료와 예상 AWS 계정을 확인한 뒤 SecureString으로 등록합니다. 기본값은 덮어쓰기 금지이며 `--replace`로 명시한 경우만 교체합니다. JWT는 임시 파일 경로로 AWS CLI에 전달하고 성공·실패 모두 정리합니다. 원본 JWT 파일은 보존하며 원문을 명령 인자·로그로 출력하지 않습니다. 실제 생성·적용은 공유 인프라 변경이므로 루트 AGENTS.md의 사람 확인 규칙을 따릅니다.

### P2 ops 호출 주소와 내부 API 경로 계약이 필요함

이번 토큰의 허용 범위는 배포 플랫폼 `/internal/**`입니다. 기존 명세의 [PROJ-06와 DEP-11](../../docs/wiki/02-architecture/api-spec.md)은 `/api/v1/projects/...`이므로 이 JWT로 직접 호출하면 401입니다. ops의 [담당 변경 클라이언트](../../ops/backend/src/main/kotlin/kr/co/gscode/management/service/client/FakeDeploymentProjectClient.kt)는 아직 실제 HTTP 호출을 하지 않습니다.

기능 담당자와 담당 변경·마지막 배포 시각·리소스 상한의 내부 호출 경로를 정해야 합니다. 배포 플랫폼에서 기존 사용자 API의 권한을 넓히지 않고, 내부 컨트롤러에서 필요한 서비스를 호출하도록 연결합니다. 서비스 JWT의 `sub=ops-backend`는 회원 ID가 아니므로 내부 컨트롤러는 사용자용 `CurrentMemberProvider`에 의존하지 않아야 합니다. 작업을 수행한 사람의 ID가 필요하면 별도 요청 필드와 감사 기록 규칙을 정합니다.

ops는 외부 포털 주소 대신 Kubernetes 내부 Service 주소로 호출해야 합니다. 현재 [외부 HTTPRoute](../../infra/helm/platform-apps/templates/httproutes.yaml)는 `/api`, `/mcp`, `/.well-known`만 배포 백엔드에 연결하며 `/internal`은 연결하지 않습니다.

## 환경변수와 Secret 계약

| 설정 | 사용 위치 | 현재 상태 또는 제안 |
| --- | --- | --- |
| `OPS_DEPLOYMENT_INTERNAL_TOKEN` | 배포 플랫폼 검증, ops 호출 | 차트가 양쪽에 같은 Secret 키를 주입함. 배포 플랫폼 검증은 구현됨. ops 실제 HTTP 클라이언트는 같은 이름을 읽도록 연결 필요 |
| `DEPLOYMENT_BASE_URL` | ops의 실제 HTTP 클라이언트 | 새 이름 제안. 같은 네임스페이스에서는 `http://deployment-backend:8080`. ops 설정 바인딩과 차트 연결은 아직 없음 |
| `AUTH_JWT_ISSUER` | 기존 JWT 검증 | 기존 인증 서버 발급자 유지. 별도 내부 호출 발급자 설정은 추가하지 않음 |
| `AUTH_JWT_PUBLIC_KEY_LOCATION` | 배포 플랫폼의 서명 검증 | 기존 인증 서버 공개키 파일 유지. 개인키 공유 없음 |
| `AUTH_JWT_AUDIENCE` | 기존 사용자 JWT 검증 | 기존 플랫폼 대상 유지. 내부 호출용 `aud`는 enum에 고정되어 있으므로 이 환경변수를 `gscode-deployment-internal`로 바꾸지 않음 |
| `AUTH_INSTRUMENTATION_TOKEN_TTL` | 인증 서버 발급 | 기존 기본 90일·최대 365일 유지 제안. 현재는 네 용도가 같은 설정을 사용하므로 내부 호출 토큰만 다른 만료를 쓰려면 추가 설계 필요 |

Secret 참조 계약은 네임스페이스 `gscode`, 이름 `gscode-ops-deployment-internal-v1`, 키 `token`입니다. 아직 실제로 생성되지 않았습니다. JWT는 `purpose=OPS_DEPLOYMENT_INTERNAL`로 한 번 발급받아 양쪽에 같은 값을 주입해야 합니다. 같은 purpose로 두 번 발급하면 `jti`가 달라 서로 다른 토큰이 됩니다.

저장 방식은 기존 플랫폼 구성과 같은 **SSM SecureString → ExternalSecret → Kubernetes Secret → 컨테이너 환경변수**입니다. 기본 SSM 경로는 `/gscode/prod/service-tokens/ops-deployment-internal`이며 등록 도구와 차트의 prefix를 일치시켜야 합니다. 차트 활성화 시점·교체 담당자는 운영 담당자와 확정해야 합니다. 토큰 원문은 Git·리뷰·채팅에 남기지 않습니다.

토큰 교체 시에는 ExternalSecret 동기화를 확인하고 ops와 배포 플랫폼을 함께 재시작합니다. 환경변수는 Secret 변경만으로 실행 중 프로세스에 반영되지 않습니다. 두 프로세스가 서로 다른 JWT를 읽는 동안에는 401이 발생할 수 있으므로 교체 시점을 조율해야 합니다. 만료 전 재발급 시점과 담당자도 정해야 합니다.

## 검증 범위

현재 Gradle 테스트 결과는 17개 통과입니다. 공통 JWT 9개, 인증 서버 발급·컨트롤러 3개, 배포 플랫폼 디코더·실제 보안 필터 5개이며 실패·오류는 없습니다. 발급·SSM 등록 도구 테스트 13개, 실제 Helm 렌더링 테스트 3개, 세 모듈의 `ktlintCheck`도 통과했습니다. CI의 `service-token-tools` 잡이 Node 도구와 차트를 함께 검증합니다.

검증한 내용은 전용 클레임 발급, 내부 경로의 GET·POST·PUT·PATCH·DELETE 통과, 사용자·MCP·계측 토큰 교차 사용 거절, 만료·잘못된 서명·Secret 불일치 거절입니다.

등록 도구 테스트는 잘못된 서명·클레임·만료·AWS 계정의 등록 차단, 덮어쓰기 기본 금지, 교체 옵션, JWT 원문 비노출, 실패 시 임시 파일 정리를 확인합니다. 차트 테스트는 기본 비활성화, 활성화 시 SSM 경로·동일 Secret 키 주입, 인증 서버 제외, ops replicas 유지, 환경별 prefix·Secret 이름 변경을 확인합니다. AWS 쓰기는 테스트에서 대체했고 실제 운영 등록·클러스터 동기화는 실행하지 않았습니다.

신규 [발급 컨트롤러 테스트](../../auth/src/test/kotlin/kr/co/gscode/auth/InstrumentationTokenControllerTests.kt#L16)는 `standaloneSetup`으로 실행하므로 보안 필터와 `@PreAuthorize`를 검증하지 않습니다. ADMIN 제한은 기존 [보안 설정](../../auth/src/main/kotlin/kr/co/gscode/auth/security/SecurityConfiguration.kt#L72)과 [UserManagementTests](../../auth/src/test/kotlin/kr/co/gscode/auth/UserManagementTests.kt#L61)가 담당합니다. 이 통합 테스트는 모든 enum 용도를 순회하지만 이번 실행에는 포함하지 않았습니다. 전체 ADMIN 발급·실제 Secret 주입·ops HTTP 호출은 운영 연동 검증 전까지 확인이 필요합니다.

local 프로필은 기존 임시 인증으로 모든 요청을 통과시킵니다. 실제 서비스 토큰 인증 검증은 local 이외의 프로필에서 진행해야 합니다.

## 적용 순서

1. 운영 담당자와 적용할 계정·리전·클러스터·교체 담당자를 확인합니다.
2. 담당 변경·런타임 제어·배포 정보의 내부 경로와 실제 ops 클라이언트를 각 기능 작업에서 연결합니다.
3. 인증 서버와 배포 플랫폼에 새 코드를 배포하고 ADMIN 발급 API로 JWT를 발급합니다.
4. 등록 도구로 SSM에 JWT를 넣고 GitOps 값의 `opsDeploymentInternal.enabled=true`를 반영합니다. ExternalSecret 동기화와 프로세스 교체를 운영 담당자가 확인합니다.
5. 실제 호출 성공과 잘못된 토큰·이전 토큰 거절을 확인합니다. ops의 다른 기동 조건까지 충족한 뒤 replicas를 조정합니다.
