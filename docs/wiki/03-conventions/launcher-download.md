# Windows 설치기 다운로드

관련: GUIDE-05, S15P31A406-500, [ADR 0046](../02-architecture/adr/0046-launcher-download-ticket-cache.md). 설치 확인·AI 연결 복구(S15P31A406-486)는 [시작 도우미](start-launcher.md)에 있다. EXE 코드 서명은 이번 범위에서 제외했다.

1.1.18부터 EXE 파일명은 사용자와 무관한 `GSCode-Setup-<버전>.exe`입니다. 사용자 정보는 다운로드·설치와 분리하여 포털의 설치 확인에서 연결합니다([ADR 0057](../02-architecture/adr/0057-launcher-identity-loopback.md)). 아래 120초 다운로드 권한은 파일 전송에만 사용합니다.

## 인증과 전송

1. 포털이 기존 Bearer 인증으로 `POST /api/v1/plugins/gscode/download-tickets`를 호출한다. 서버는 설치기를 검증한 뒤 downloadUrl·ticket·filename·sha256·expiresAt을 반환한다.
2. 프론트는 고정된 같은 Origin의 `/api/v1/plugins/gscode/installer`만 허용한다. 파일명·해시·유효기간·티켓 형식을 검사하고 숨은 같은 Origin iframe을 대상으로 폼 POST한다. 액세스 토큰과 단기 티켓 모두 URL·방문 기록·Referrer에 넣지 않는다. 티켓은 폼 본문에만 전송하고 폼을 제거한다.
3. 이 POST만 JWT 대신 설치기 전용 티켓으로 인증한다. 120초 동안 EXE 한 릴리스만 허용하며 만료·변조·다른 릴리스는 403이다. 티켓 발급·기존 GET 다운로드·그 밖의 API는 기존 Bearer 인증을 유지한다. 파일 전체 수신은 브라우저 다운로드 관리자가 처리하므로 공통 fetch의 12초 제한을 파일 전송에 적용하지 않는다. 검증이 필요한 티켓 준비 요청만 최대 60초를 기다린다.
4. 성공할 때만 EXE Content-Type·Content-Length·Content-Disposition·X-Content-SHA256을 반환한다. 실패는 attachment 없는 JSON이다. 새 POST는 SAMEORIGIN framing을 허용해 만료·전송 준비 실패를 포털에서 표시하며 그 밖의 API의 DENY 정책은 유지한다. 포털 문구는 다운로드 요청과 파일 저장 완료를 구분한다.

파일과 티켓 응답은 `Cache-Control: no-store`다. URL 쿼리를 받지 않으며 로그에 Authorization·티켓·원문 요청 본문을 기록하지 않는다. 티켓은 재시도용으로 유효기간 내 재사용할 수 있고 다른 API의 인증에는 사용할 수 없다. 다운로드 도중 끊긴 경우 브라우저의 실패 표시를 확인하고 포털에서 새 티켓을 요청한다. 준비·서명 검증·인증 실패를 EXE로 강제 저장하는 Blob 대체 경로는 없다. 새 포털과 백엔드를 함께 반영해야 한다.

## 공유 키와 다중 pod

`LAUNCHER_DOWNLOAD_TICKET_KEY`를 지정하면 독립 키를 사용한다. 미지정이면 운영에 이미 전달되는 `THUMBNAIL_CAPTURE_KEY`에서 다운로드 전용 HMAC-SHA256 키를 파생한다. 키 파생과 메시지에 서로 다른 고정 용도 문자열을 넣어 기존 썸네일 토큰·요청 ID의 서명과 분리한다. 새 AWS 권한·외부 서비스·DB 테이블·Redis 연결은 추가하지 않는다. 값은 코드·예제·로그에 적지 않는다.

키는 최소 32바이트이며 모든 pod가 같은 값을 사용해야 한다. 독립 키를 마련할 때는 충분한 난수로 생성한 비밀값을 기존 비밀정보 관리 절차로 전달한다. 기존 키를 같이 사용하는 동안에는 키 교체가 양쪽 기능에 영향을 준다. 둘 다 없으면 503으로 실패하며 프로세스마다 임의의 키를 생성하지 않는다. 재시작·다중 pod 라우팅에서도 유효한 티켓을 검증할 수 있고, 릴리스가 바뀌면 이전 파일 권한을 새 파일에 사용하지 못한다.

## 검증 캐시

S3는 기존 release.json 완료 표시를 확인한 뒤 메타데이터와 EXE를 읽는다. 서비스는 포털·MCP·GitLab 주소, 도우미·플러그인 버전, 원본 ZIP SHA-256, EXE SHA-256, MZ와 PE 서명을 검사한다. 이 검증을 통과한 불변 S3 릴리스만 프로세스별 한 건을 캐시한다. 키는 두 버전·원본 해시·서버 주소 전체다. 동시 최초 요청은 하나의 읽기로 합치며 실패는 캐시하지 않는다. 호출자에게 복사본을 돌려줘 캐시 원본 변경을 막는다.

새 JAR·릴리스·서버 설정은 다른 키를 사용한다. S3의 버전/해시 경로와 덮어쓰기 금지 발행 계약은 유지한다. 로컬 `LAUNCHER_INSTALLER_PATH`는 가변 파일이므로 캐시하지 않고 매 요청 검사한다. 운영 파일을 같은 경로에서 임의 교체하는 방식은 지원하지 않는다.

## 측정과 검증

브라우저 Performance 항목 `gscode.download.authentication`은 세션 준비, `response-headers`는 인증 후 서버 응답 헤더 대기, `prepared`는 티켓 준비 완료, `handed-to-browser`는 폼 제출 시점이다. 마지막 항목은 실제 다운로드 목록 표시나 디스크 저장 완료를 뜻하지 않는다. 서버 `Server-Timing`은 installer_cache(hit/miss), installer_load(S3/파일 읽기), installer_verify(메타데이터·EXE 검사)를 제공한다. 이 시간에는 인증값·주소·티켓을 넣지 않는다.

실제 다운로드 목록 표시는 Chrome의 downloadWillBegin 이벤트로 별도 측정한다. 프론트 폴더에서 다음 명령을 실행한다.

```powershell
node scripts/measure-installer-download.mjs
```

Node 24와 설치된 Chrome을 사용하며 `CHROME_PATH`로 실행 파일을 바꿀 수 있다. 사용자의 브라우저 프로필·로그인·운영 서버를 사용하지 않고 별도 임시 프로필과 localhost fixture만 사용한다. 기준 구현은 커밋 c8b38ae4의 Blob 다운로드이므로 해당 Git 이력이 필요하다. 인증 120ms·서버 대기 100ms·6.3MiB 파일을 64KiB/10ms 간격으로 전송하도록 조건을 고정했다.

2026-11-04 측정 예시:

| 구간 | 기존 Blob | 폼 직접 다운로드 |
| --- | ---: | ---: |
| 인증 대기 | 134ms | 121ms |
| 브라우저 다운로드 목록 표시 | 1,916ms | 282ms |
| 서버 마지막 전송 chunk 기록 | 1,910ms | 1,844ms |
| 전체 전송 전에 목록 표시 | 아니오 | 예 |

이는 격리 fixture의 실제 측정값이며 운영의 2~3초 원인을 분해한 값이 아니다. 운영에서는 추가한 Performance·Server-Timing과 브라우저 이벤트를 함께 기록해 세션 갱신·S3 읽기·검증·실제 네트워크 전송을 구분한다.

동일 Chrome fixture에서 native POST의 403 JSON이 포털 오류 콜백으로 전달되고 새 다운로드 파일을 만들지 않는 것도 확인한다(`transferErrorShown: true`, `errorCreatedDownload: false`).

자동 검사는 LauncherDownloadTicketsTest·LauncherDownloadSecurityTest·LauncherInstallerTest·S3LauncherInstallerStoreTest·McpCoverageTest 및 프론트 installerTicket·pluginDownload·NewAppGuideDialog 테스트를 사용한다. 인증·만료·변조·다른 키·다중 pod·재시도·파일 형식·서버 설정·원본 해시·동시 최초 캐시·실패 후 재시도·캐시 원본 보존을 확인한다. 실제 운영 다운로드나 운영 인프라 변경은 수행하지 않는다.

2026-11-04 검증: 프론트 전체 75개 파일·658개 테스트, 관련 백엔드 29개 테스트, Kotlin 린트, 변경 프론트 파일 Oxlint/ESLint·Prettier, 타입 검사와 포털·앱 머리말 production 빌드가 통과했다. 실제 Spring 보안 필터에서 기존 Bearer API와 native POST의 티켓 권한·동일 Origin 오류 표시 헤더를 확인했다. 기존 동작 회귀 검사는 PluginApiTest·DeploymentInternalSecurityTest를 포함한다.

## 운영 경계 추가 검증

2026-11-04 운영 포털의 공개 HTTPS 응답은 200이며, 현재 공개 정적 파일에는 기존 format=exe Blob 경로가 있고 새 download-tickets 경로는 없었다. 인증 없는 기존 EXE·티켓 발급·잘못된 native 티켓 요청은 모두 기존 인증 필터의 401 JSON이었다. 새 경로가 운영에 반영되지 않은 상태이므로 새 방식의 인증된 운영 다운로드 성공을 확인한 것으로 간주하지 않는다. 운영 API 문서는 의도적으로 꺼져 있으며 /v3/api-docs의 포털 HTML 200도 API 동작 증거가 아니다.

확인한 Kubernetes 컨텍스트는 로컬 docker-desktop뿐이며 운영 공유 키와 S3의 실제 상태는 이번에 확인하지 못했다. 사용자 브라우저 자동화도 현재 URL을 안전하게 확인하지 못해 중단됐다. 사용자 로그인·설정·운영 인프라는 변경하지 않았다. 따라서 운영의 실제 로그인·공유 키·S3 릴리스 일치 및 다운로드 전체 성공은 새 버전 반영 후 추가 확인이 필요하다.

배포 소스를 대조해 Envoy 기본 15초와 프론트 준비 대기 60초가 맞지 않는 점을 발견했다. [Envoy 공식 설명](https://gateway.envoyproxy.io/docs/tasks/traffic/http-timeouts/)의 request timeout은 응답 전체를 제한한다. 실제 운영 차트를 렌더링하고 그 경로·timeout을 기존 로컬 통합 검사와 같은 방식으로 Envoy 정적 설정에 옮겨, 실제 Envoy 1.39.1과 합성 HTTP 백엔드로 검사했다. 운영 Gateway/ALB를 통과한 실측은 아니다.

| 합성 요청 | 기존 차트 | 수정 차트 |
| --- | --- | --- |
| 최초 준비에 18초 소요 | 15.01초에 504 | 18.03초에 200 |
| 약 19초 동안 1MiB 전송 | HTTP 200 후 819,200바이트에서 중단 | 1,048,576바이트 전체 수신·해시 일치 |

HTTP 200만으로 다운로드 성공을 판정하면 안 된다. 다운로드 전용 경로 세 개만 조정했다. `/api/v1/plugins/gscode/download-tickets`는 65초, native `/installer`와 이전 `/download`는 600초다. 일반 API의 기본 제한은 유지한다. 120초 티켓은 요청 시작 때 검증하며 이미 시작한 전송을 120초에 취소하지 않는다. ALB의 유휴 제한은 별도이며, 데이터가 없는 동안의 실제 운영 지연은 반영 후 측정해야 한다.

49개 차트 테스트가 통과했고, 다음 명령으로 실제 로컬 Envoy 검사를 재현한다. Docker context는 로컬 pipe/socket만 허용하고 생성한 전용 컨테이너만 정리한다. 실제 사용자 토큰·S3 데이터는 사용하지 않는다. Node 24·Helm·Docker·curl.exe와 기준 커밋 46f29637의 Git 이력이 필요하다.

```powershell
node --test infra/helm/platform-apps/tests/installer-routes.test.mjs
node infra/helm/platform-apps/tests/installer-gateway.probe.mjs
```

보고서는 `build/production-download-audit/gateway-report.json`에 저장한다. 포털·백엔드 이미지뿐 아니라 이 HTTPRoute 변경도 함께 반영해야 한다. 배포 후에는 인증된 티켓 발급 → native POST → EXE 전체 수신·Content-Length·최종 SHA-256 일치 → 만료/잘못된 티켓의 attachment 없는 오류를 실제 운영 주소에서 확인한다. EXE를 실행하거나 실제 AI 설정을 바꾸는 검사는 포함하지 않는다.
