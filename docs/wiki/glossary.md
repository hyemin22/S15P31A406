# 용어집

| 용어 | 설명 |
| --- | --- |
| GSC | GS칼텍스 (GS Caltex) |
| GSCode | 이 프로젝트(플랫폼)의 이름 |
| 하네스 엔지니어링 (Harness Engineering) | AI 코딩 에이전트에 규칙, 도구, 검증 절차를 씌워서 결과물이 원하는 표준을 따르게 만드는 방법 |
| 가드레일 (Guardrail) | 이 프로젝트에서 표준 템플릿, 정책, AI 코딩 도구용 규칙 파일, 로컬 검사, 개발 가이드를 묶어 부르는 말. 코드는 저장소의 `development-guardrail/`에 둡니다 ([설계](02-architecture/guardrail-design.md)). |
| 세 칸 원칙 | 가드레일 장치를 저장소 밖(A), 템플릿 저장소(B), CI·플랫폼(C) 중 어디에 둘지 정하는 기준. 강제는 C만 합니다. |
| Scaffold | 표준 기술 스택과 보안·배포 설정이 반영된 프로젝트 초기 골격 |
| 현업 사용자 / 현업 개발자 | IT 부서가 아닌 업무 부서(기획, 마케팅, 영업, 인사 등)에서 AI로 서비스를 만드는 사용자 |
| 전문 개발자 | IT 부서 개발자 |
| 개발 배포 (확인용 배포) | 승인 없이 개발자가 확인용으로 하는 배포. 주소는 `{프로젝트명}.dev.gscode.co.kr`. 프로토타입 화면에서는 "확인용 배포"로 표기합니다. |
| 공개 배포 | 공개 요청 후 승인을 통과해야 하는 운영 배포. 주소는 `{프로젝트명}.gscode.co.kr`. 다시 배포하지 않고, 심사한 개발 pod를 승인 시점에 운영 pod로 승격합니다([ADR 0011](02-architecture/adr/0011-promote-dev-pod-on-approval.md)). |
| 공개 요청 / 배포 승인 | 개발 배포에서 확인한 버전을 운영에 올려 달라는 요청과, 승인자가 이를 판정하는 단계. "공개 심사"라고도 합니다. 앱마다 진행 중인 심사는 하나뿐이고, 심사 중에는 개발 배포를 할 수 없습니다. |
| 공개 범위 | 공개 주소(운영)를 열 수 있는 대상. 공개 요청마다 사내 전체·부서·사용자 중 하나 이상을 새로 고르고, 앱에는 가장 최근에 승인된 요청의 범위가 적용됩니다. 승인자·관리자와 담당 현업자는 공개 범위와 상관없이 늘 열 수 있고, 확인용 주소에는 적용하지 않습니다(S15P31A406-418). 그 전에는 공개된 앱을 로그인한 사내 사용자 모두에게 열었습니다(S15P31A406-239). |
| 승격 | 승인된 개발 pod로 공개 주소의 라우팅을 바꿔 운영 pod로 쓰는 것. 이전 운영 pod는 삭제합니다. |
| 공용 데이터 DB | (제안) 관리자가 회사 데이터를 테이블로 두는 공용 RDS 안의 읽기 전용 DB(`gscode_data`). 데이터 소스(공용 PostgreSQL, 테이블명, 읽기)로 등록하고, 공개 승인된 앱의 공개 pod만 읽습니다. 확인용 pod는 쓰지 못합니다([ADR 0041](02-architecture/adr/0041-shared-data-database.md)). |
| 앱 전용 DB (공개 DB / 테스트 DB) | (제안) 현업자 앱이 데이터를 저장하는 공용 RDS 안의 앱별 DB. 공개 주소의 pod가 쓰는 공개 DB와, 확인용 배포마다 공개 DB를 복제해 만드는 테스트 DB가 있습니다. 공개 승인 때 공개 DB를 새로 복제해 마이그레이션한 뒤 전환합니다([ADR 0035](02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)). |
| 배포 정의 저장소 | 앱마다 지금 떠 있는 release와 개발·공개 주소가 가리킬 release를 적어 두는 GitLab 저장소(`gscode-deploy-manifests`). 배포 플랫폼만 커밋하고 Argo CD가 클러스터에 반영합니다 ([ADR 0014](02-architecture/adr/0014-gitops-deploy-repo-argocd.md)). |
| Nginx 정적 게이트웨이 | 모든 정적 앱이 함께 쓰는 Nginx. Envoy Gateway가 인증을 마친 요청을 받아 비공개 S3의 정적 파일을 제공합니다 ([ADR 0015](02-architecture/adr/0015-envoy-gateway-nginx-static-gateway.md)). |
| 보완 요청 / 반려 | 보완 요청은 승인자 판정 결과로, 현업자가 구현 단계부터 다시 진행합니다. 판정은 승인과 보완 요청 두 가지이고, 반려(사유를 기록하고 요청을 끝냄)는 S15P31A406-289에서 없애 지난 기록에만 있습니다. |
| 현업자 / 승인자 / 관리자 | 플랫폼 권한 역할. 코드는 `DEVELOPER` / `REVIEWER` / `ADMIN` ([요구사항](01-project/requirements.md#3-역할권한-정의) 참고) |
| 요청자 | 현업자와 같은 뜻. 배포를 요청하는 사람 |
| 앱 스토어 | 사내에 공개된 앱을 찾아보는 포털 화면. 중복 개발을 막기 위해 새 앱을 만들기 전에 먼저 봅니다. |
| Lifecycle 관리(정리) | 미접속 23일째 중단 예고 → 예고 7일 뒤와 미접속 30일째 중 늦은 날 백업·검증 후 중단(`STOPPED`) → 중단 90일 뒤 전용 리소스 삭제(`DISPOSED`·`PURGED`). 삭제도 7일 전에 예고하며 늦은 예고는 기한을 미룬다. [ADR 0039](02-architecture/adr/0039-stop-backup-restore-delete.md), [안전성 보완](02-architecture/adr/0051-lifecycle-safety-and-collection-health.md) |
| 미접속 서비스 | 30일 연속 접속이 없는 서비스(헬스체크·관리자 접속 제외). 예전 화면에서는 「비활성 서비스」라 불렀습니다(S15P31A406-370) |
| 비활성 서비스 | 이전 정책의 `DISPOSED` 앱을 가리키는 호환 용어. 기존 백업 만료일 전 관리자 백업 복구(LC-04)만 가능하다. 신규 정리는 중단·삭제 두 단계이며 최종 삭제 후 복구할 수 없다. |
| 최종 정리 | 비활성 서비스의 백업 삭제일에 실행 자원·주소·정적 앱 파일을 지우는 것(`PURGED`). 이 뒤로는 복구할 수 없고, 이름·도메인을 새 프로젝트가 쓸 수 있습니다 |
| 거버넌스 RAG | GSC 데이터·보안 정책 문서 기반 질의응답 기능 |
| MCP | Model Context Protocol. AI 코딩 도구가 GSCode 기능(유사 프로젝트 검색, 프로젝트 등록, 개발 배포 요청 등)을 호출하는 통로 |
| AI 도구 연결 | AI 코딩 도구(Codex·Claude Code)가 MCP로 플랫폼을 부를 수 있게 사용자가 브라우저에서 동의한 연결. 토큰은 도구가 보관·갱신하며 사용자는 다루지 않습니다. 7일 동안 쓰지 않으면 정리되고, 포털 「내 설정 > AI 도구 연결」에서 끊을 수 있습니다([ADR 0020](02-architecture/adr/0020-mcp-oauth-browser-consent.md)). 이전의 개인 액세스 토큰(연결 키)을 대신합니다. |
| 기획 스킬 (`gscode-plan`) | 현업자의 아이디어를 기획서(`PLAN.md`)와 매니페스트(`gscode.yaml`)로 정리하는 AI 코딩 도구용 스킬 |
| 배포 스킬 (`gscode-deploy`) | GSCode 플러그인에 들어 있는, 개발 배포 요청과 실패 대응을 돕는 스킬 |
| GSCode 플러그인 | Claude Code와 Codex에 설치하는 GSCode 플러그인. 기획 스킬, 배포 스킬, MCP 연결 설정을 묶었고, 원본은 `development-guardrail/plugins/`에 있습니다. 설치 이름은 `gscode@gscode`입니다. |
| `gscode.yaml` | 앱 저장소의 매니페스트. 앱 형태(`type`), 사용 데이터, 리소스 한도를 선언합니다. CI는 `type`으로 구조를 검사하고, 사용 데이터(`data`)는 개발 중인 AI가 회사 규칙 G-02에 따라 선언합니다. 데이터 사용 승인의 원본은 플랫폼에 등록된 앱 데이터입니다. 이름, 경로, 빌드 명령과 공개 범위(공개 요청마다 고름)는 넣지 않습니다. |
| 앱 형태 (`frontend` / `fullstack`) | `gscode.yaml`의 `type` 값. 정적 앱(`frontend`, Vue 빌드 결과물을 S3에 올려 Nginx 정적 게이트웨이로 제공)과 FE+BE+DB 앱(`fullstack`, Spring Boot가 프론트엔드까지 담은 이미지 하나 + DB)을 구분하며, 프로젝트를 만들 때 골라 템플릿도 이에 따라 정해집니다. 저장, 서버 쪽 가공, 비밀키가 필요한 호출이 있으면 `fullstack`입니다. 플랫폼의 앱 타입(`app.type`)은 템플릿이 정해 `frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE`이고, `FE_ONLY`·`FE_BE_DB`는 새로 만들지 않습니다([앱 타입](02-architecture/erd.md#앱-타입)). |
| 정책 (`policies/`) | 가드레일 규칙(G-01 등)의 원본. 사용자 프로젝트에는 복사하지 않고, Jenkins가 공유 라이브러리로 이 원본을 읽어 판정합니다. |
| `PLAN.md` | 기획 스킬이 만든 기획서. 구현 단계의 AI와 승인자가 읽습니다. |
| 하네스 로컬 검사 | 배포 요청 전에 로컬에서 파이프라인과 같은 기준의 검사(구조, Lint, 빌드, 비밀정보)를 실행하는 것. 명령은 `npm run gscode:check`이며, 결과는 플랫폼에 넘기지 않고 CI가 다시 검사합니다. 비밀정보 검사는 commit 전 Hook에서도 실행해 commit을 막습니다. |
| 오피넷 | 유가 공공 데이터를 API로 제공하는 사이트. 샘플 대시보드의 데이터 출처 |
| IDP | Internal Developer Platform, 내부 개발자 플랫폼 |
| Citizen Developer | 전문 개발자가 아니면서 도구로 직접 앱을 만드는 사용자 |
| Shadow IT | IT 부서의 승인·관리 밖에서 쓰이는 소프트웨어와 서비스 |
| DA# | 고객사 개발 환경의 데이터 모델링 도구 |
| ADR | Architecture Decision Record, 아키텍처 결정 기록 |
