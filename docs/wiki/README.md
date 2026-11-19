# GSCode Wiki

GSCode 팀의 지식 저장소입니다. 결정, 설계, 규칙, 회의 내용을 이곳에 모읍니다.
기획·명세·회의록의 원본은 팀 Notion 「GS칼텍스 기업연계 프로젝트」이며, 마지막 동기화는 2026-10-16입니다.
회의록은 Notion에만 두고, 멘토님 피드백은 [요구사항](01-project/requirements.md#4-멘토링-피드백)과 관련 문서에 반영합니다.

## 목차

### 01. 프로젝트
- [프로젝트 개요](01-project/overview.md): 배경, 목표, 핵심 기능, 벤치마킹, 검증 계획
- [요구사항](01-project/requirements.md): GSC 요구명세서, 기능 정의 요약, 역할, 멘토링 피드백
- [기능 명세](01-project/feature-spec.md): 기능 75개(권한·우선순위·스프린트·JIRA), 주요 기준값
- [화면 기획](01-project/screens.md): GSCode_7 HTML 프로토타입 27개 화면

### 02. 아키텍처
- [시스템 아키텍처](02-architecture/system-architecture.md): 유저 플로우, 인프라 구성, 구성 요소
- [기술 스택](02-architecture/tech-stack.md): 선정 기술과 용도
- [API 명세](02-architecture/api-spec.md): 공통 규칙, API 74개, 오류 코드
- [ERD](02-architecture/erd.md): 테이블 설계 초안
- [개발 가드레일 설계](02-architecture/guardrail-design.md): 세 칸 원칙, 기획 스킬, 가드레일 저장소·사용자 프로젝트 구조, 정책과 검사
- [스킬 검증 설계](02-architecture/skill-evaluation.md): 트리거·동작·필수 실패 검증 방법, 합격 기준, 실행 규모와 진행 순서
- [벤치마크 기반 스킬·도구 개발 설계](02-architecture/benchmark-driven-skill-design.md): 업무 성과 중심의 설계 전환 제안, 과제·채점·비교 실험·채택 절차, 기존 실행기에서 시작하는 첫 단계 구조
- [서버 스트레스 테스트 계획과 병목 예측](02-architecture/stress-test-plan.md): 직원 3,120명(DART) 기준 병목 예측, 수용 규모 추정, 목표 3,000·챌린지 5,000 용량 설계, 테스트 시나리오(ST-00~09)와 예산
- [스트레스 테스트 측정 결과](02-architecture/stress-test-results/README.md): 측정마다 요약·발견 사항·단계별 표·그래프(k6, `tools/load-test/`)
- [스트레스 테스트 트러블슈팅과 회고](02-architecture/stress-test-retrospective.md): 11-17·11-19 측정 중 겪은 문제와 원인·해결, 회고, 다음 측정 전 점검표
- [개선 후 재측정 트러블슈팅·회고와 인사이트](02-architecture/stress-test-retest-retrospective.md): 11-20 재측정(목표 3,000명 합격)과 인증 서버 pod 3개 전환에서 겪은 문제, 측정에서 얻은 인사이트
- [챌린지 5,000명 용량 계획](02-architecture/stress-test-capacity-plan-5000.md): 재측정 단가로 계산한 5,000명 구성(측정하지 않음), 확인하지 않은 위험
- [저장소 구조](02-architecture/repository-structure.md): 모노레포 디렉터리 구성 (예정)
- [ADR](02-architecture/adr/README.md): 아키텍처 결정 기록

### 03. 컨벤션
- [컨벤션 개요](03-conventions/README.md)
- [Git 컨벤션](03-conventions/git-convention.md): 브랜치, 커밋, MR
- [코드 컨벤션](03-conventions/code-convention.md): Kotlin, TypeScript/Vue, API
- [개발 환경](03-conventions/dev-environment.md): Node·npm 버전, 의존성 설치(npm ci), 로컬 세팅
- [플랫폼 보안 취약점 점검·패치 기록 (2026-11)](03-conventions/security-review-2026-11.md): 점검 과정, 취약점과 원인, 수정 MR·운영 적용 순서, 트러블슈팅

### 04. 팀
- [팀 개요](04-team/README.md): 역할 분담, 팀 규칙, 협업 도구
- [개발 일정](04-team/schedule.md)
- [예산·인프라 자원](04-team/budget.md)

### 05. 보안
- [보안 개요](05-security/README.md)
- [에이전틱 모의해킹 하네스 설계](05-security/pentest-harness.md): 블랙박스 외부 점검, 격리 VM, 모델 래더, 가드레일 대응
- [교전 수칙(RoE)](05-security/rules-of-engagement.md): 모의해킹 티어가 매 런 로드하는 인가·범위·킬스위치 규칙

### 06. 인수인계·제출
- [포팅 매뉴얼](../../exec/porting-manual.md): 현재 소스 기준의 로컬 설치·실행, 운영 이관·배포, 환경변수와 검증 절차 초안

### 기타
- [용어집](glossary.md)

## 작성 규칙

- 파일 이름은 `kebab-case.md`로 씁니다.
- 이미지는 `docs/assets/<분류>/`에 두고 상대 경로로 연결합니다.
- 다이어그램은 가능하면 Mermaid로 작성해 diff로 리뷰할 수 있게 합니다.
- 문서를 추가하면 이 목차에도 추가합니다.
- 고객사 제공 데이터, 사내 시스템 정보, 비밀값, 개인정보는 적지 않습니다.
