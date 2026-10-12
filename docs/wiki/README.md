# GSCode Wiki

GSCode 팀의 지식 저장소입니다. 결정, 설계, 규칙, 회의 내용을 이곳에 모읍니다.

## 목차

### 01. 프로젝트
- [프로젝트 개요](01-project/overview.md): 배경, 목표, 벤치마킹, 기대 가치
- [요구사항](01-project/requirements.md): GSC 요구명세서, 기능 정의
- [화면 기획](01-project/screens.md): Low-Fidelity 프로토타입, 사용자 시나리오

### 02. 아키텍처
- [시스템 아키텍처](02-architecture/system-architecture.md): 인프라 구성, 배포·사용자 흐름
- [기술 스택](02-architecture/tech-stack.md): 선정 기술과 용도
- [저장소 구조](02-architecture/repository-structure.md): 모노레포 디렉터리 구성 (예정)
- [ADR](02-architecture/adr/README.md): 아키텍처 결정 기록

### 03. 컨벤션
- [컨벤션 개요](03-conventions/README.md)
- [Git 컨벤션](03-conventions/git-convention.md): 브랜치, 커밋, MR
- [코드 컨벤션](03-conventions/code-convention.md): Kotlin, TypeScript/Vue, API

### 04. 팀
- [팀 개요](04-team/README.md): 역할 분담, 협업 도구
- [개발 일정](04-team/schedule.md)
- [예산·인프라 자원](04-team/budget.md)

### 05. 회의록
- [회의록 목록](05-meetings/README.md)
- 템플릿: [멘토링 일지](05-meetings/_mentoring-template.md) · [주간 보고](05-meetings/_weekly-report-template.md) · [회의록](05-meetings/_template.md)

### 기타
- [용어집](glossary.md)

## 작성 규칙

- 파일 이름은 `kebab-case.md`로 씁니다. 회의록은 `YYYY-MM-DD-주제.md` 형식입니다.
- 이미지는 `docs/assets/<분류>/`에 두고 상대 경로로 연결합니다.
- 다이어그램은 가능하면 Mermaid로 작성해 diff로 리뷰할 수 있게 합니다.
- 문서를 추가하면 이 목차에도 추가합니다.
- 고객사 제공 데이터, 사내 시스템 정보, 비밀값, 개인정보는 적지 않습니다.
