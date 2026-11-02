# 로컬 URL 컨벤션

관련: S15P31A406-357, ADR 0028, ADR 0037. 운영 Helm의 `global.hosts`와 같은 구조를 사용하되 기본 도메인을 `gscode.localhost`로 바꿉니다. 운영 인프라와 회사 Entra 설정은 변경하지 않습니다.

| 역할 | 로컬 주소 |
| --- | --- |
| 사용자 포털 | `https://gscode.localhost:5173` |
| 운영 관리·관리자 | `https://admin.gscode.localhost:5174` |
| 인증 | `https://auth.gscode.localhost` |
| 공개 앱 | `https://<앱>.gscode.localhost` |
| 확인용 앱 | `https://<앱>.dev.gscode.localhost` |
| 배포 API 내부 연결 | `http://localhost:8080` |
| 운영 API 내부 연결 | `http://localhost:18081` |
| 인증 서버 내부 연결 | `https://localhost:8082` |

프론트의 5173·5174 포트는 유지합니다. 443은 로컬 Gateway가 앱·인증 도메인에 사용합니다. 브라우저가 접근하는 주소는 HTTPS이며 내부 API의 HTTP는 프론트 개발 서버가 프록시합니다. 8081은 이 PC의 다른 프로그램이 사용하므로 로컬 운영 API는 18081을 사용합니다.

## 함께 맞추는 설정

- 프론트는 `.local-certs/gscode-localhost.pem`과 키를 사용합니다. 인증서 SAN에 `gscode.localhost`, `*.gscode.localhost`, `*.dev.gscode.localhost`가 필요합니다. 인증 서버 내부 TLS 인증서는 `localhost`용을 유지합니다. CA 검증을 끄지 않습니다.
- `AUTH_ALLOWED_ORIGINS`: 포털·관리자 두 출처만 지정합니다. `AUTH_SUCCESS_URL`은 포털의 `/auth/callback`입니다.
- `AUTH_PUBLIC_ORIGIN`과 두 프론트의 `VITE_AUTH_BASE_URL`: `https://auth.gscode.localhost`입니다.
- MCP 연결 중 로그인 후 돌아갈 인가 주소도 `AUTH_PUBLIC_ORIGIN`을 사용합니다. 플랫폼 JWT issuer와 내부 TLS 주소로 복귀 주소를 만들면 포털의 출처 검증에서 거절되어 연결 동의 대신 기본 화면으로 이동합니다.
- 로컬 인증 HTTPRoute는 MCP 연결 동의에 쓰는 `/oauth2/authorize`와 도구 정보 조회 `/api/v1/oauth/clients`도 인증 서버로 전달합니다.
- `VITE_OPS_URL`, `VITE_PORTAL_URL`, `AUTH_MCP_PORTAL_URL`, `MCP_PORTAL_URL`, `OPS_WEB_BASE_URL`을 위 표에 맞춥니다. 기존 `.env.https.local`은 기본값보다 우선하므로 과거 주소를 직접 갱신해야 합니다.
- 두 프론트의 `OPS_API_TARGET`은 `http://localhost:18081`입니다. 포털 알림과 관리자 API가 같은 운영 백엔드를 사용해야 합니다.
- Argo CD 루트 Application의 `env.platformOrigin`은 포털 출처로 맞춥니다. 실제 앱 HTTPRoute의 `frame-ancestors`가 변경된 것을 확인해야 합니다.
- 정적 게이트웨이의 `GSCODE_HOME_URL`도 포털 주소로 맞춥니다. 앱 로그인 후 복귀와 오류 화면의 홈 링크에 사용합니다.
- Entra Web Redirect URI는 `https://auth.gscode.localhost/login/oauth2/code/entra-dev`(회사 Entra는 `.../entra-corp`)입니다. S15P31A406-360에서 등록 정보가 둘로 나뉘며 예전 `.../ent`에서 바뀌었습니다. 포털 주소 변경 때문에 플랫폼 JWT issuer·audience를 바꾸지 않습니다.

`localhost:5173`, `portal.gscode.localhost`, `ops.gscode.localhost`는 최종 접속 주소로 사용하지 않습니다. CSP 와일드카드, SameSite 완화, 토큰의 URL 전달로 호환시키지 않습니다.

## 적용과 검증

기존 프로세스의 작업 폴더를 확인한 뒤 해당 로컬 서버만 재시작합니다. 실행 중인 JAR을 빌드 산출물로 덮어쓰지 않도록 별도의 실행용 JAR을 복사합니다. 로컬 Kubernetes 변경도 적용 대상을 확인한 뒤 수행합니다. 운영 클러스터에는 적용하지 않습니다.

1. 포털·관리자 인증서 검증과 HTTPS 응답을 확인합니다.
2. 인증 시작 응답의 redirect_uri가 기존 Entra 등록 주소와 같고 쿠키가 Secure·HttpOnly인지 확인합니다.
3. 앱 HTTPRoute의 CSP, 정적 게이트웨이 홈 주소, 없는 앱의 포털 404 이동을 확인합니다.
4. 실제 계정으로 포털 로그인 → 앱 보기 → 최초 앱 인증 → 같은 포털 복귀를 확인합니다. HTTP 302만 확인한 경우 앱 표시 E2E 완료로 보고하지 않습니다.

회귀 검증: 프론트 `appFrame.spec.ts`·`AppShell.spec.ts`, `node --test infra/k8s/platform/tests/not-found.test.mjs`(Docker·kubectl·Helm 필요).
