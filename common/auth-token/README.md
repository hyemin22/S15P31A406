# auth-token (플랫폼 JWT 공통 모듈)

인증 서버(`auth`)가 발급하는 플랫폼 액세스 JWT의 규칙을 한곳에 둔 라이브러리입니다. 인증 서버, 배포 플랫폼(`deployment/backend`), 운영 관리(`ops/backend`)가 같은 규칙으로 토큰을 검증하고 사용자 정보를 읽습니다. 배경과 결정은 [ADR 0008](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)에 있습니다.

- 실행 앱이 아닌 라이브러리입니다. Spring Boot 플러그인은 쓰지 않고, 의존성 버전만 Spring Boot BOM에 맞춥니다.
- 패키지: `kr.co.gscode.common.auth`

## 들어 있는 것

| 이름 | 하는 일 |
| --- | --- |
| `PlatformRole` | 플랫폼 역할(`DEVELOPER`, `REVIEWER`, `ADMIN`). JWT의 `roles`와 `member.role`이 같은 이름을 씁니다. |
| `PlatformClaims` | 플랫폼이 정한 클레임 이름: `sid`(세션 ID), `token_use`(`access`/`refresh`), `roles` |
| `PlatformPrincipal` | 검증된 토큰의 사용자 정보: 회원 ID(`sub`), 역할, 세션 ID, 토큰 ID(`jti`), 만료 |
| `PlatformJwt.decoder` | 액세스 토큰 디코더. RS256 서명, 발급자, 만료(오차 허용 없음), 클레임 규칙을 확인합니다. |
| `PlatformAccessTokenValidator` | 클레임 규칙: `token_use=access`, `aud`에 대상 포함, `iat` 있음, `sub`는 양수, `sid`·`jti`는 UUID, `roles`는 `PlatformRole` |
| `PlatformJwt.authenticationConverter` | `roles`를 `ROLE_DEVELOPER`처럼 Spring Security 권한으로 바꿉니다(`hasRole("ADMIN")`). |
| `PlatformJwt.readPublicKey` | X.509 PEM 공개키를 읽습니다. 2048비트보다 짧은 키는 거부합니다. |
| `PlatformJwtVerifierConfiguration` | 토큰을 검증하는 앱이 `@Import`하는 설정. 공개키·발급자·대상으로 `JwtDecoder` 빈을 만듭니다. |
| `TestPlatformJwts` (testFixtures) | 테스트용 토큰 발급기. 실행할 때마다 RSA 키를 새로 만듭니다. |

이 모듈은 서명과 클레임만 확인합니다. Redis 세션·폐기 목록 확인은 인증 서버만 `PlatformJwt.decoder`에 검증기를 더해서 합니다. 배포·운영 API 앞단(ALB·Gateway)에는 세션 확인이 없으므로, 로그아웃·폐기된 세션의 액세스 토큰도 만료(최대 15분)까지 배포·운영 API를 통과합니다. 현재 위험과 후속안은 [ADR 0008 「현재 상태」](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md#현재-상태-2026-11-10)에 있습니다.

## 쓰는 방법

### 의존성

```kotlin
// 모듈의 build.gradle.kts
dependencies {
    implementation(project(":auth-token"))
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    testImplementation(testFixtures(project(":auth-token")))
}
```

### 토큰 검증 설정

`PlatformJwtVerifierConfiguration`을 `@Import`하고, 보안 필터에서 리소스 서버로 씁니다.

```kotlin
@Configuration(proxyBeanMethods = false)
@Import(PlatformJwtVerifierConfiguration::class)
class JwtSecurityConfiguration {
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain =
        http
            .authorizeHttpRequests { it.anyRequest().authenticated() }
            .oauth2ResourceServer { it.jwt { jwt -> jwt.jwtAuthenticationConverter(PlatformJwt.authenticationConverter()) } }
            .build()
}
```

설정값은 인증 서버와 같은 환경 변수로 넣습니다. 공개키 위치가 없으면 `JwtDecoder` 빈을 만들 때 앱이 시작하지 않습니다.

| 설정 | 환경 변수 | 내용 |
| --- | --- | --- |
| `gscode.auth.jwt.issuer` | `AUTH_JWT_ISSUER` | 인증 서버의 JWT 발급자(`iss`) |
| `gscode.auth.jwt.audience` | `AUTH_JWT_AUDIENCE` | 인증 서버의 JWT 대상(`aud`) |
| `gscode.auth.jwt.public-key-location` | `AUTH_JWT_PUBLIC_KEY_LOCATION` | 인증 서버 서명키의 공개키(X.509 PEM) 위치. 예: `file:/etc/gscode/jwt-public.pem` |

```yaml
# application.yaml
gscode:
  auth:
    jwt:
      issuer: ${AUTH_JWT_ISSUER:}
      audience: ${AUTH_JWT_AUDIENCE:}
      public-key-location: ${AUTH_JWT_PUBLIC_KEY_LOCATION:}
```

### 사용자 정보 읽기

검증을 통과한 요청에서는 SecurityContext의 토큰으로 사용자 정보를 읽습니다.

```kotlin
val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
val principal = authentication?.let { PlatformPrincipal.fromOrNull(it.token) }
    ?: throw ... // 로그인하지 않은 요청

principal.memberId                    // 회원 ID (member.member_id)
principal.roles                       // Set<PlatformRole>
principal.hasRole(PlatformRole.ADMIN)
principal.sessionId                   // 로그인 세션 ID
```

배포 플랫폼은 이 코드를 `JwtCurrentMemberProvider`로 감싸서 씁니다(`deployment/backend`).

### 테스트

`TestPlatformJwts`로 인증 서버와 같은 모양의 토큰을 만듭니다. 테스트 앱에는 테스트용 공개키 위치와 발급자·대상을 넣습니다.

```kotlin
// 설정: 공개키 위치는 실행할 때 만든 파일이라 동적으로 넣습니다.
registry.add("gscode.auth.jwt.issuer") { TestPlatformJwts.ISSUER }
registry.add("gscode.auth.jwt.audience") { TestPlatformJwts.AUDIENCE }
registry.add("gscode.auth.jwt.public-key-location") { TestPlatformJwts.publicKeyLocation }

// 요청
mockMvc.get("/api/v1/...") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId = 1)) }

// 잘못된 토큰: 클레임을 바꿔서 만듭니다.
TestPlatformJwts.accessToken(1) { audience(listOf("other-service")) }
```

## 빌드·검사

저장소 루트에서 실행합니다.

```sh
./gradlew :auth-token:build          # 컴파일 + ktlintCheck + 테스트
./gradlew :auth-token:ktlintFormat   # Kotlin 포맷 자동 수정
```

규칙을 바꾸면 인증 서버와 배포·운영 모듈의 테스트도 함께 돌려 확인합니다(`./gradlew build`).
