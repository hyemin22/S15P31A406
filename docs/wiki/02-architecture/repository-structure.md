# 저장소 구조

> 상태: **제안**. 모듈을 추가할 때 이 문서와 `AGENTS.md`를 함께 갱신합니다.

하나의 GitLab 저장소(`S15P31A406`)를 모노레포로 사용하는 안입니다.

```text
.
├── ops/                 # 운영 관리 (모니터링, 활용도 분석, Lifecycle) — 추가됨
│   ├── frontend/        #   Vue 3 + TypeScript + Vite, Vue Router, Pinia (포트 5173)
│   └── backend/         #   Spring Boot 4 + Kotlin, Gradle Kotlin DSL (포트 8080)
├── frontend/            # 배포 포털 (Vue 3 + TypeScript + Vite)
├── backend/             # 플랫폼 API (Spring Boot + Kotlin, Gradle Kotlin DSL)
├── guardrail/           # 하네스 가드레일
│   ├── rules/           #   AI 코딩 도구용 규칙 파일 (AGENTS.md, skills 등)
│   ├── templates/       #   표준 프로젝트 템플릿 (Vue 3 + Spring Boot/Kotlin)
│   └── guides/          #   개발 가이드
├── rag/                 # GSC 거버넌스 RAG
├── infra/
│   ├── helm/            #   플랫폼·앱 공통 Helm 차트
│   ├── k8s/             #   클러스터 공통 매니페스트
│   ├── jenkins/         #   Jenkinsfile, 공유 라이브러리
│   └── terraform/       #   AWS 리소스 (도입 시)
├── samples/             # 가드레일 검증용 샘플 대시보드 3종
└── docs/                # 지식 저장소
```

## 고려 사항

- 가드레일 템플릿(`guardrail/templates`)은 사용자가 클론하는 대상입니다. 나중에 별도 저장소로 분리할 수 있습니다.
  - [기능 명세](../01-project/feature-spec.md#프로젝트-등록)는 프로젝트 등록 시 GitLab API로 표준 템플릿 저장소를 Fork하도록 정했습니다.
  - 템플릿 저장소 구조안(`gscode-template`)은 [개발 가드레일 설계](guardrail-design.md#템플릿-하나와-규칙-여덟-개-제안)에 있습니다.
- 샘플 대시보드는 "외부 사용자가 만든 앱"을 흉내 내므로 플랫폼 코드에 의존하지 않게 합니다.
- Jenkins 파이프라인은 경로별 변경 감지로 해당 모듈만 빌드합니다.
