# 아키텍처 개요

> 운영 관리 백엔드의 패키지 구조와 계층 책임입니다. 코딩 규칙은 [`../conventions/code.md`](../conventions/code.md), API 규칙은 [`../conventions/api.md`](../conventions/api.md)를 봅니다.

## 1. 패키지 구조

Base: `kr.co.gscode.management` (도메인 패키지: `kr.co.gscode.management.<domain>.{controller,service,repository,domain,dto}`)

> **팀 컨벤션과 다른 점**: 팀 코드 컨벤션의 기본 패키지는 `com.gscode`이지만, 운영 관리 백엔드는 `kr.co.gscode.management`를 씁니다(2026-10-16 결정). 팀 컨벤션은 바꾸지 않았으므로 다른 모듈은 `com.gscode`를 따릅니다. 하위 구조(`<domain>.{controller,service,repository,domain,dto}`)는 팀 컨벤션과 같습니다.

```text
kr/co/gscode/management/
├── OpsApplication.kt
├── global/                         # 공통 인프라 (도메인 무관)
│   ├── auth/                       # CurrentMemberProvider (요청한 회원: 플랫폼 JWT 또는 로컬 X-Member-Id), 지표 수집 토큰 검증
│   ├── config/                     # OpenAPI(Swagger), WebMvc, Security(SSO 연동 시 추가)
│   ├── exception/                  # BusinessException, ErrorCode, GlobalExceptionHandler (배포 플랫폼과 같은 형식)
│   ├── http/                       # 외부 호출 클라이언트가 함께 쓰는 시간 제한 요청 팩토리(timeoutRequestFactory)
│   ├── leader/                     # 리더 판단(LeaderElection, PostgreSQL advisory lock). 주기 실행은 리더에서만
│   └── response/                   # ApiResponse, ErrorResponse
└── {domain}/                       # 도메인 패키지 (필요할 때 만든다). 예: service, usage, lifecycle
    ├── controller/                 # 엔드포인트
    ├── service/                    # 비즈니스 로직, 트랜잭션
    ├── repository/                 # Spring Data JPA
    ├── client/                     # 다른 모듈 API 호출 (필요할 때)
    ├── domain/                     # JPA 엔티티, 도메인 열거형
    ├── dto/                        # Request/Response DTO
    └── channel/                    # 외부 시스템 연동 어댑터 (예: notification/channel의 Teams·Outlook webhook)
```

- 도메인 이름은 영어 단수형 소문자로 씁니다(예: `service`, `usage`).
- 응답·오류 형식(`data` 래핑, `error.code` = `ERR-{분류}-{번호}`, `error.fields`)은 [`../conventions/code.md`](../conventions/code.md) §6을 따릅니다.

---

## 2. 계층별 책임

| 계층 | 역할 | 핵심 규칙 |
|---|---|---|
| **Controller** | HTTP 라우팅, `@Valid` 검증, Swagger 문서화 | 엔티티를 노출하지 않고 DTO를 반환합니다. 로직은 Service에 위임합니다. |
| **Service** | 비즈니스 로직, 트랜잭션 경계 | DTO ↔ 엔티티 변환과 외부 API 조율을 맡습니다. 클래스에 `@Transactional(readOnly = true)`를 두고, 쓰기 메서드에만 `@Transactional`을 붙입니다. |
| **Repository** | DB 접근 (`JpaRepository`) | N+1을 막기 위해 `fetch join` 또는 `@EntityGraph`를 씁니다. |
| **Domain (엔티티)** | 도메인 데이터와 상태 변경 | 프로퍼티는 `val` 또는 `var ... protected set`으로 두고, 상태는 도메인 메서드로만 바꿉니다. 엔티티에 `data class`를 쓰지 않습니다. |
| **DTO** | 데이터 전송 | `val`만 가진 `data class`로 씁니다. 요청 DTO의 필수 값은 nullable 타입에 `@field:NotNull`·`@field:NotBlank`를 붙여, 누락되면 검증 오류(`error.fields`)로 응답합니다. 기본값으로 누락을 숨기지 않습니다. |

- `!!`를 쓰지 않습니다. 값이 없을 수 있으면 타입(`?`)으로 표현하고, 없으면 안 되는 경우는 `BusinessException`으로 처리합니다.
- `spring.jpa.open-in-view=false`이므로 지연 로딩은 트랜잭션 안에서만 동작합니다. 엔티티 → DTO 변환은 Service 안에서 끝냅니다.

---

## 3. 의존성 원칙

- **단방향 흐름**: `Controller → Service → Repository → Domain(엔티티)`
- **계층 참조**: 도메인 패키지 → `global` 참조는 허용합니다. `global` → 도메인 패키지 역참조는 금지합니다.
- **도메인 간 협력**: 다른 도메인의 엔티티를 직접 참조하지 않고, 그 도메인의 Service를 호출해 협력합니다.
- **예외 — 다른 도메인 Repository 직접 주입**: 아래 경우에만 허용합니다. 그 외에는 Service를 부릅니다.
  - **집계 조회**: 한 응답이 여러 도메인의 행을 조인해 만들어지고, 중간 Service가 그 조합을 그대로 넘기기만 하는 경우.
