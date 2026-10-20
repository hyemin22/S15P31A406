# 문서 작성 규칙

> 운영 관리 프론트엔드에서 어떤 내용을 어느 문서에 쓰는지 정하는 기준입니다.
> 원칙과 ADR 작성 기준은 [백엔드 문서 작성 규칙](../../../backend/docs/conventions/documentation.md)과 같습니다. 이 문서는 프론트엔드의 문서 위치만 다룹니다.

## 핵심 원칙

1. **단일 진실 원천**: 한 종류의 정보는 한 곳에만 둡니다. 다른 곳에서는 복사하지 않고 링크합니다.
2. **지연 생성**: 빈 파일과 빈 섹션은 만들지 않습니다. 필요해지는 시점에 만듭니다.
3. **역할 분리**: 문서는 왜(Why), 코드는 무엇(What)을 설명합니다. 설정 파일(ESLint, Prettier, tsconfig)에 있는 규칙은 문서에 옮겨 적지 않습니다.
4. **정해지지 않은 것은 규칙으로 쓰지 않습니다.** 각 문서의 "미결 사항"에 적고, 결정되면 규칙으로 옮기거나 ADR을 씁니다.

---

## 문서 위치

| 정보 | 위치 | 범위 |
| --- | --- | --- |
| 화면 기획, 요구사항 | [`docs/wiki/01-project/`](../../../../docs/wiki/01-project/) | 저장소 공통 |
| 운영 관리 동작 규칙 | [기능 명세서](../../../운영관리_기능명세서_v0.7.md) | 운영 관리 |
| 운영 관리 API 목록·오류 코드 | [API 명세서](../../../운영관리_API명세서_v0.7.md) (팀 [API 명세](../../../../docs/wiki/02-architecture/api-spec.md)와 다른 점은 API 명세서의 "팀 문서와 맞출 점") | 운영 관리 |
| 팀 공통 컨벤션 (Git, 코드, 개발 환경) | [`docs/wiki/03-conventions/`](../../../../docs/wiki/03-conventions/README.md) | 저장소 공통 |
| 저장소 전체 결정 (예: UI 라이브러리) | [`docs/wiki/02-architecture/adr/`](../../../../docs/wiki/02-architecture/adr/README.md) | 저장소 공통 |
| AI 에이전트 진입점, FE·BE 공통 규칙, 완료 전 검사 | [`ops/AGENTS.md`](../../../AGENTS.md) | 운영 관리 |
| 폴더 구조, 의존 방향, 화면–view 대응 | [`architecture/overview.md`](../architecture/overview.md) | 운영 관리 프론트엔드 |
| 코드·API 연동·환경 변수 규칙 | `conventions/` (이 폴더) | 운영 관리 프론트엔드 |
| 프론트엔드 전용 결정 | `adr/` (첫 결정이 생길 때 만듦) | 운영 관리 프론트엔드 |
| 실행 방법, 스크립트, 트러블슈팅 | [프론트엔드 README](../../README.md) | 운영 관리 프론트엔드 |

- **ADR 위치**: 운영 관리 프론트엔드에만 영향을 주면 `docs/adr/`, 배포 포털 등 다른 프론트엔드에도 영향을 주면 저장소 ADR에 씁니다. 처음 만들 때 `docs/adr/README.md`에 목록 표를 함께 둡니다.
- **`ops/AGENTS.md`**: FE·BE가 함께 쓰는 에이전트 진입점 하나입니다. 문서를 찾아가는 표와 놓치기 쉬운 규칙만 두고, 규칙 본문은 `docs/`에 쓰고 링크합니다. 모듈 폴더에 `AGENTS.md`를 따로 만들지 않습니다. `ops/CLAUDE.md`는 `@AGENTS.md` 한 줄만 둡니다.

---

## 검증 체크리스트

MR을 올리기 전에 확인합니다.

- [ ] 새 폴더·화면을 추가했다면 [`architecture/overview.md`](../architecture/overview.md)의 구조와 화면 표를 고쳤는가?
- [ ] 새 규칙이나 결정을 `docs/`에 적고, 필요하면 `ops/AGENTS.md`의 Frontend 표에 링크했는가?
- [ ] 환경 변수를 추가했다면 `.env.example`에 의미 주석을 적었는가?
- [ ] 같은 내용을 두 곳에 복사하지 않고 링크했는가?
- [ ] 해결된 미결 사항을 규칙이나 ADR로 옮기고 지웠는가?
