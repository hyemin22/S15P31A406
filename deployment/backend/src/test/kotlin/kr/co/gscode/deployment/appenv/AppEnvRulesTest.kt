package kr.co.gscode.deployment.appenv

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 앱 환경 변수 이름·값 규칙과 배포 정의에 적는 버전 단위 테스트입니다. */
class AppEnvRulesTest {
    @Test
    fun `대문자로 시작하고 대문자·숫자·밑줄만 쓴 64자 이하 이름만 받는다`() {
        listOf("API_BASE_URL", "A", "WEATHER_KEY_2", "A" + "B".repeat(63)).forEach { assertNull(AppEnvRules.keyViolation(it), it) }
        listOf("", "api_key", "1KEY", "_KEY", "API-KEY", "API KEY", "키", "A" + "B".repeat(64)).forEach {
            assertNotNull(AppEnvRules.keyViolation(it), it)
        }
        assertNotNull(AppEnvRules.keyViolation(null))
    }

    @Test
    fun `플랫폼·차트·런타임이 쓰는 이름과 접두어는 받지 않는다`() {
        // 차트가 넣는 이름(LOGGING_STRUCTURED_FORMAT_CONSOLE)과 Pod Identity 자격 증명 이름도 막힙니다.
        listOf(
            "GSCODE_ANYTHING",
            "AWS_CONTAINER_CREDENTIALS_FULL_URI",
            "KUBERNETES_SERVICE_HOST",
            "SPRING_PROFILES_ACTIVE",
            "JAVA_TOOL_OPTIONS",
            "LOGGING_STRUCTURED_FORMAT_CONSOLE",
            "SERVER_PORT",
            "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE",
            "PATH",
            "HOME",
            "HOSTNAME",
            "PORT",
            "DB_HOST",
            "DB_USER",
        ).forEach { assertNotNull(AppEnvRules.keyViolation(it), it) }
        assertEquals("GSCODE_로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다.", AppEnvRules.keyViolation("GSCODE_X"))
        // 접두어와 이름이 겹치기만 하는 이름은 받습니다.
        listOf("AWSOME", "DB_HOSTNAME", "SPRINGBOARD", "PATHS", "LDAP_URL").forEach { assertNull(AppEnvRules.keyViolation(it), it) }
    }

    @Test
    fun `런타임이 실행 옵션으로 읽는 이름은 예약 접두어가 아니어도 받지 않는다`() {
        // JAVA_ 접두어를 피해 JVM 옵션·디버그 포트·프로필을 바꾸거나, 동적 링커로 라이브러리를 끼워 넣는 이름입니다(V2-DEP-CORE-01).
        listOf(
            "JDK_JAVA_OPTIONS",
            "JAVA_OPTS",
            "_JAVA_OPTIONS",
            "CATALINA_OPTS",
            "NODE_OPTIONS",
            "LD_PRELOAD",
            "LD_LIBRARY_PATH",
            "LD_AUDIT",
        ).forEach { assertNotNull(AppEnvRules.keyViolation(it), it) }
        assertEquals("플랫폼이 쓰는 이름이라 등록할 수 없습니다.", AppEnvRules.keyViolation("JDK_JAVA_OPTIONS"))
        assertEquals("LD_로 시작하는 이름은 플랫폼이 쓰므로 등록할 수 없습니다.", AppEnvRules.keyViolation("LD_PRELOAD"))
    }

    @Test
    fun `값은 1바이트 이상 4096바이트 이하이고 이유에 값을 넣지 않는다`() {
        assertNull(AppEnvRules.valueViolation("x"))
        assertNull(AppEnvRules.valueViolation("a".repeat(4096)))
        assertNotNull(AppEnvRules.valueViolation(""))
        assertNotNull(AppEnvRules.valueViolation(null))
        // 한글은 3바이트라 1366자면 4098바이트입니다.
        val reason = AppEnvRules.valueViolation("가".repeat(1366))
        assertEquals("4096바이트 이하로 입력해 주세요.", reason)
    }

    @Test
    fun `비밀정보로 보이는 이름을 알아본다`() {
        listOf("DB_PASSWORD", "OPENAI_API_KEY", "CLIENT_SECRET", "SLACK_TOKEN", "AWSKEY_ACCESS_KEY", "GOOGLE_CREDENTIALS").forEach {
            assertTrue(AppEnvRules.looksSecret(it), it)
        }
        listOf("API_BASE_URL", "FEATURE_FLAG", "SORT_KEY").forEach { assertFalse(AppEnvRules.looksSecret(it), it) }
    }

    @Test
    fun `버전은 이름·비밀정보 여부·저장소 버전으로 만들고 값으로 만들지 않는다`() {
        val v1 = AppEnvRelease.of(listOf(stored("B", "1"), stored("A", "1")))!!
        assertEquals(listOf("A", "B"), v1.keys)
        assertTrue(v1.version.matches(Regex("^v[0-9a-f]{12}$")))

        // 같은 버전이면 값이 달라도(목록은 비밀정보 값을 모름) 같고, 저장소 버전이 바뀌면 달라집니다.
        assertEquals(v1, AppEnvRelease.of(listOf(stored("A", "1", value = "other"), stored("B", "1"))))
        assertNotEquals(v1.version, AppEnvRelease.of(listOf(stored("A", "2"), stored("B", "1")))!!.version)
        assertNotEquals(v1.version, AppEnvRelease.of(listOf(stored("A", "1", secret = true), stored("B", "1")))!!.version)
        assertNull(AppEnvRelease.of(emptyList()))
    }

    @Test
    fun `저장된 변수를 문자열로 바꿔도 값이 나오지 않는다`() {
        val text =
            stored("API_KEY", "3", value = "super-secret-value").toString() + AppEnvChange("API_KEY", "super-secret-value", true).toString()
        assertFalse(text.contains("super-secret-value"), text)
        assertFalse(SetAppEnvValueRequest("super-secret-value").toString().contains("super-secret-value"))
    }

    private fun stored(
        key: String,
        version: String,
        value: String? = "v",
        secret: Boolean = false,
    ) = StoredAppEnv(key, value, secret, version, null)
}
