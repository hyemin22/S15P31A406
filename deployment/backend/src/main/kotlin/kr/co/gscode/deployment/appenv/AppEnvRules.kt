package kr.co.gscode.deployment.appenv

/**
 * 앱 환경 변수의 이름·값 규칙입니다([ADR 0034](docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)).
 * 규칙을 바꿀 때는 이 파일과 ADR, 포털의 같은 규칙(deployment/frontend `src/lib/appEnvRules.ts`)을 함께 고칩니다.
 */
object AppEnvRules {
    /** 앱마다 둘 수 있는 변수 수입니다. ERR-ENV-02 문구와 같아야 합니다. */
    const val MAX_VARIABLES = 50

    /** 값 하나의 UTF-8 바이트 수 상한입니다. Parameter Store Standard 파라미터의 값 한도(4KB)와 같습니다. */
    const val MAX_VALUE_BYTES = 4096

    /** 대문자로 시작하고 대문자·숫자·밑줄만 쓰며 64자 이하입니다. 셸·Spring Boot·Kubernetes가 모두 그대로 읽는 이름입니다. */
    private val KEY_FORMAT = Regex("^[A-Z][A-Z0-9_]{0,63}$")

    /**
     * 플랫폼·차트·런타임이 쓰는 접두어입니다. 앱이 이 이름을 덮어쓰면 자격 증명·로그·상태 확인이 깨집니다.
     * - `GSCODE_`: 플랫폼 예약
     * - `AWS_`: Pod Identity 자격 증명(`AWS_CONTAINER_*` 등)
     * - `KUBERNETES_`: 클러스터가 넣는 서비스 주소
     * - `SPRING_`, `JAVA_`: 실행 설정(프로필·데이터 소스·JVM 옵션)을 바꿔 플랫폼 기본값을 우회함
     * - `LOGGING_`: 차트가 넣는 구조화 로그 설정(`LOGGING_STRUCTURED_FORMAT_CONSOLE`, 가드레일 G-11)
     * - `SERVER_`, `MANAGEMENT_`: 템플릿이 고정한 포트 8080과 상태 확인·지표 주소(가드레일 G-06)
     * - `LD_`: 동적 링커 설정(`LD_PRELOAD`·`LD_LIBRARY_PATH` 등). 실행 파일에 다른 라이브러리를 끼워 넣음
     */
    val RESERVED_PREFIXES = listOf("GSCODE_", "AWS_", "KUBERNETES_", "SPRING_", "JAVA_", "LOGGING_", "SERVER_", "MANAGEMENT_", "LD_")

    /**
     * 운영체제·클러스터가 정하는 이름, 앱 전용 DB(S15P31A406-288)에서 플랫폼이 넣을 수 있는 이름,
     * 그리고 접두어로는 막히지 않지만 런타임이 실행 옵션으로 읽는 이름(JVM `JDK_JAVA_OPTIONS`, Tomcat `CATALINA_OPTS`, Node.js `NODE_OPTIONS`)입니다.
     * `_JAVA_OPTIONS`는 이름 형식(대문자로 시작)에서 막힙니다.
     */
    val RESERVED_NAMES =
        setOf("PATH", "HOME", "HOSTNAME", "PORT", "DB_HOST", "DB_USER", "JDK_JAVA_OPTIONS", "CATALINA_OPTS", "NODE_OPTIONS")

    /**
     * 이름에 이 낱말이 들어가면 비밀정보로 봅니다. AI 도구(MCP)로 일반 값을 넣을 때만 씁니다(ERR-ENV-03).
     * 포털은 사용자가 비밀정보 여부를 직접 고르므로 이 규칙을 쓰지 않습니다.
     */
    private val SECRET_LIKE_WORDS =
        listOf("PASSWORD", "PASSWD", "SECRET", "TOKEN", "API_KEY", "APIKEY", "PRIVATE_KEY", "CREDENTIAL", "ACCESS_KEY")

    /** 이름이 규칙에 맞지 않으면 사람이 읽을 이유를, 맞으면 null을 돌려줍니다. */
    fun keyViolation(key: String?): String? =
        when {
            key.isNullOrEmpty() -> "필수 값입니다."
            !KEY_FORMAT.matches(key) -> "대문자로 시작하고 대문자·숫자·밑줄(_)만 써서 64자 이하로 입력해 주세요."
            key in RESERVED_NAMES -> "플랫폼이 쓰는 이름이라 등록할 수 없습니다."
            RESERVED_PREFIXES.any { key.startsWith(it) } ->
                "${RESERVED_PREFIXES.first { key.startsWith(it) }}로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다."
            else -> null
        }

    /** 값이 규칙에 맞지 않으면 이유를, 맞으면 null을 돌려줍니다. 값 자체는 이유에 넣지 않습니다. */
    fun valueViolation(value: String?): String? =
        when {
            value.isNullOrEmpty() -> "필수 값입니다."
            value.toByteArray(Charsets.UTF_8).size > MAX_VALUE_BYTES -> "${MAX_VALUE_BYTES}바이트 이하로 입력해 주세요."
            else -> null
        }

    fun looksSecret(key: String): Boolean = SECRET_LIKE_WORDS.any { key.contains(it) }
}
