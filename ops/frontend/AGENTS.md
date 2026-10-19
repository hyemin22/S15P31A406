# AGENTS.md (운영 관리 Frontend)

> 운영 관리 프론트엔드에서 작업할 때의 진입점입니다. 상위 규칙은 [운영 관리 AGENTS.md](../AGENTS.md)와 [루트 AGENTS.md](../../AGENTS.md)를 따릅니다.
> 실행 방법은 [README](README.md)를 봅니다.

## 작업 전에 읽을 문서

| 작업 | 먼저 읽을 문서 |
| --- | --- |
| 화면·컴포넌트·스토어 추가, 폴더 위치 판단 | [아키텍처 개요](docs/architecture/overview.md) |
| 코드 작성 (컴포넌트, 스타일, 상태, 테스트) | [코드 컨벤션](docs/conventions/code.md) |
| API 호출, 응답 타입, 오류 표시 | [API 연동 규칙](docs/conventions/api.md), [API 명세](../../docs/wiki/02-architecture/api-spec.md) |
| 환경 변수 추가 | [환경 변수 규칙](docs/conventions/environment.md) |
| 문서 추가·수정 | [문서 작성 규칙](docs/conventions/documentation.md) |

## 놓치기 쉬운 규칙

- UI는 shadcn-vue로만 만들고, 아이콘은 Lucide, 폰트는 npm 패키지 Pretendard만 씁니다([ADR 0004](../../docs/wiki/02-architecture/adr/0004-shadcn-vue-ui.md)).
- 화면에서 메뉴·버튼을 숨기는 것은 편의일 뿐입니다. 권한 판단은 서버가 합니다.
- `VITE_`로 시작하는 환경 변수는 브라우저 번들에 들어갑니다. 비밀값을 넣지 않습니다.
- HTTP 클라이언트, 토큰 처리, 공통 레이아웃은 아직 정해지지 않았습니다. 각 문서의 "미결 사항"을 보고, 임의로 정하지 말고 사람에게 확인합니다.

## 완료 전 검사

이 디렉터리(`ops/frontend`)에서 실행합니다.

```sh
npm run format       # Prettier 포맷
npm run lint         # Oxlint → ESLint (자동 수정 포함)
npx vitest run       # 단위 테스트 1회 실행
npm run build        # vue-tsc 타입 체크 + 프로덕션 빌드
```
