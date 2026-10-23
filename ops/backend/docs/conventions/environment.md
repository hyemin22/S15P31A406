# 환경 변수 관리 규칙

> 설정값을 어디에 둘지 정하는 기준입니다. 실행 방법은 [백엔드 README](../../README.md)를 봅니다.

## 1. 설정값 위치 기준

| 성격 | 로컬 | 배포(EKS) | 규칙 |
| --- | --- | --- | --- |
| **비밀값** (DB 비밀번호, 토큰, 서명 키, SSO 인증서) | `.env` 또는 IntelliJ 실행 설정의 환경 변수 | Kubernetes Secret | 커밋 금지 |
| **환경별 가변값** (DB 주소, 포트, 외부 시스템 주소, SSO 콜백 URL) | 환경 변수 (없으면 `application.properties`의 로컬 기본값) | Kubernetes ConfigMap 또는 Helm values | 로컬·배포 분리 |
| **환경 무관 기본값** (로그 레벨, 타임아웃, JPA 옵션 등) | `application.properties` | `application.properties` | 직접 정의 |

> **판단 기준**: 비밀이거나 환경마다 다르면 환경 변수로 받고, 아니면 `application.properties`에 둡니다.

---

## 2. 파일별 역할

- **`application.properties`**: 환경 변수를 `${KEY:기본값}`으로 참조하고, 환경 무관 기본값을 정의합니다. 비밀값의 기본값은 비워 둡니다(`${DB_PASSWORD:}`). 변수 설명 주석은 `.env.example`에 둡니다.
- **`.env.example`**: 키 목록과 **각 키의 의미 주석**입니다. 값은 비우거나 로컬 예시만 적습니다. 커밋 대상입니다.
- **`.env`**: 실제 로컬 값입니다. 커밋하지 않습니다(저장소 루트 `.gitignore`가 제외합니다).
- **`compose.yaml`**: 로컬 PostgreSQL 컨테이너 설정입니다. 비밀번호는 `.env`에서 읽습니다.

### 주의: Spring Boot는 `.env`를 직접 읽지 않습니다

`.env`는 **Docker Compose만 읽습니다.** 앱이 받는 값은 실행 환경(OS 환경 변수, IntelliJ 실행 설정, Kubernetes)에서 들어옵니다.

- 로컬에서 `bootRun`이나 IntelliJ로 실행하면 `spring-boot-docker-compose`가 `compose.yaml`의 컨테이너에서 DB 접속 정보를 가져오므로, DB 값을 따로 넣지 않아도 됩니다.
- 외부 DB에 붙거나 다른 값을 바꾸려면 IntelliJ 실행 설정의 **환경 변수** 칸이나 셸 환경 변수로 넣습니다.
- IntelliJ로 `OpsApplication`을 실행할 때는 `OPS_LOCAL_AUTH=true`도 넣습니다. JWT 공개키가 없으면 로컬 모드를 명시해야 기동합니다(`bootRun`은 기본으로 켬).

---

## 3. 환경 변수 추가 절차

1. `.env.example`에 키를 추가하고 **의미 주석**을 씁니다. 생성 방법이 필요한 값(서명 키 등)은 생성 명령도 적습니다.
2. `application.properties`에서 같은 이름으로 참조합니다(`${KEY:기본값}`).
3. 컨테이너에 넘겨야 하면 `compose.yaml`의 변수 이름도 맞춥니다.
4. 배포에 필요한 값이면 Helm values(가변값) 또는 Kubernetes Secret(비밀값) 목록에도 추가합니다.

---

## 4. 보안 주의사항

- 비밀값은 환경 변수나 Kubernetes Secret으로만 주입합니다. 코드·문서·로그·AI 프롬프트에 넣지 않습니다.
- `.env`, `*.pem`, `*.key`, `kubeconfig` 같은 파일은 저장소와 애플리케이션 로그에 남기지 않습니다. 루트 `.gitignore`가 이미 제외하고 있으니 규칙을 지우지 않습니다.
- 사내 시스템 주소와 계정은 예시 값으로도 적지 않습니다.
