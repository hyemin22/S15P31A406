package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.services.ssm.SsmClient
import software.amazon.awssdk.services.ssm.SsmServiceClientConfiguration
import software.amazon.awssdk.services.ssm.model.DeleteParametersRequest
import software.amazon.awssdk.services.ssm.model.DeleteParametersResponse
import software.amazon.awssdk.services.ssm.model.GetParameterRequest
import software.amazon.awssdk.services.ssm.model.GetParameterResponse
import software.amazon.awssdk.services.ssm.model.GetParametersByPathRequest
import software.amazon.awssdk.services.ssm.model.GetParametersByPathResponse
import software.amazon.awssdk.services.ssm.model.Parameter
import software.amazon.awssdk.services.ssm.model.ParameterNotFoundException
import software.amazon.awssdk.services.ssm.model.ParameterType
import software.amazon.awssdk.services.ssm.model.PutParameterRequest
import software.amazon.awssdk.services.ssm.model.PutParameterResponse
import software.amazon.awssdk.services.ssm.model.SsmException
import java.time.Instant
import java.util.TreeMap
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parameter Store 저장소 단위 테스트입니다. SSM은 파라미터를 메모리에 둔 가짜 클라이언트로 바꿉니다. */
@ExtendWith(OutputCaptureExtension::class)
class SsmAppEnvStoreTest {
    private val ssm = InMemorySsm()
    private val store = SsmAppEnvStore("/gscode/prod/apps") { ssm }

    @Test
    fun `비밀정보는 SecureString, 일반 값은 String으로 앱 경로 아래에 쓴다`() {
        store.put(3, "API_BASE_URL", "https://api.example.com", secret = false)
        store.put(3, "WEATHER_API_KEY", "k-123", secret = true)

        assertEquals(ParameterType.STRING, ssm.parameters["/gscode/prod/apps/3/API_BASE_URL"]!!.type())
        assertEquals(ParameterType.SECURE_STRING, ssm.parameters["/gscode/prod/apps/3/WEATHER_API_KEY"]!!.type())
        assertTrue(ssm.puts.all { it.overwrite() && it.keyId() == null })
    }

    @Test
    fun `목록은 복호화하지 않고 읽어 비밀정보 값을 돌려주지 않는다`() {
        store.put(3, "WEATHER_API_KEY", "k-123", secret = true)
        store.put(3, "API_BASE_URL", "https://api.example.com", secret = false)
        store.put(30, "OTHER", "x", secret = false)

        val listed = store.list(3)

        assertEquals(listOf("API_BASE_URL", "WEATHER_API_KEY"), listed.map { it.key })
        assertEquals("https://api.example.com", listed[0].value)
        assertNull(listed[1].value)
        assertTrue(listed[1].secret)
        assertEquals("1", listed[1].version)
        assertTrue(ssm.listRequests.all { !it.withDecryption() && !it.recursive() && it.path() == "/gscode/prod/apps/3" })
    }

    @Test
    fun `덮어쓰면 버전이 오르고 형식을 바꿀 때는 지운 뒤 새로 만든다`() {
        store.put(3, "TOKEN_URL", "a", secret = false)
        store.put(3, "TOKEN_URL", "b", secret = false)
        assertEquals("2", store.list(3).single().version)

        store.put(3, "TOKEN_URL", "c", secret = true)

        assertEquals(listOf(listOf("/gscode/prod/apps/3/TOKEN_URL")), ssm.deletes)
        assertEquals(ParameterType.SECURE_STRING, ssm.parameters["/gscode/prod/apps/3/TOKEN_URL"]!!.type())
    }

    @Test
    fun `여러 이름은 10개씩 나눠 지운다`() {
        repeat(12) { store.put(3, "KEY_$it", "v", secret = false) }

        store.deleteAll(3)

        assertEquals(listOf(10, 2), ssm.deletes.map { it.size })
        assertTrue(store.list(3).isEmpty())
    }

    @Test
    fun `실패하면 외부 연동 실패로 알리고 값과 AWS 오류 메시지를 로그에 남기지 않는다`(output: CapturedOutput) {
        ssm.failWith = "Value 'k-secret-123' at 'value' failed to satisfy constraint"

        val error = assertFailsWith<BusinessException> { store.put(3, "WEATHER_API_KEY", "k-secret-123", secret = true) }

        assertEquals(ErrorCode.EXTERNAL_SYSTEM_ERROR, error.errorCode)
        assertTrue(output.all.contains("code=ValidationException"))
        assertFalse(output.all.contains("k-secret-123"))
    }

    /** GetParametersByPath(이어 읽기 토큰), GetParameter, PutParameter, DeleteParameters만 흉내 냅니다. */
    private class InMemorySsm : SsmClient {
        val parameters = TreeMap<String, Parameter>()
        val puts = mutableListOf<PutParameterRequest>()
        val deletes = mutableListOf<List<String>>()
        val listRequests = mutableListOf<GetParametersByPathRequest>()
        var failWith: String? = null

        override fun getParametersByPath(request: GetParametersByPathRequest): GetParametersByPathResponse {
            listRequests += request
            val matched =
                parameters.values.filter {
                    it.name().substringBeforeLast('/') == request.path() && (request.nextToken() == null || it.name() > request.nextToken())
                }
            val page = matched.take(2)
            return GetParametersByPathResponse
                .builder()
                .parameters(
                    page.map { if (it.type() == ParameterType.SECURE_STRING) it.toBuilder().value("AQICAH-encrypted").build() else it },
                ).nextToken(if (matched.size > page.size) page.last().name() else null)
                .build()
        }

        override fun getParameter(request: GetParameterRequest): GetParameterResponse {
            val parameter = parameters[request.name()] ?: throw ParameterNotFoundException.builder().message("not found").build()
            return GetParameterResponse.builder().parameter(parameter).build()
        }

        override fun putParameter(request: PutParameterRequest): PutParameterResponse {
            failWith?.let {
                throw SsmException
                    .builder()
                    .message(it)
                    .awsErrorDetails(
                        AwsErrorDetails
                            .builder()
                            .errorCode("ValidationException")
                            .errorMessage(it)
                            .build(),
                    ).build()
            }
            puts += request
            val version = (parameters[request.name()]?.version() ?: 0) + 1
            parameters[request.name()] =
                Parameter
                    .builder()
                    .name(request.name())
                    .value(request.value())
                    .type(request.type())
                    .version(version)
                    .lastModifiedDate(Instant.parse("2026-10-28T01:00:00Z"))
                    .build()
            return PutParameterResponse.builder().version(version).build()
        }

        override fun deleteParameters(request: DeleteParametersRequest): DeleteParametersResponse {
            deletes += request.names()
            request.names().forEach { parameters.remove(it) }
            return DeleteParametersResponse.builder().deletedParameters(request.names()).build()
        }

        override fun serviceName(): String = "ssm"

        override fun close() = Unit

        override fun serviceClientConfiguration(): SsmServiceClientConfiguration = throw UnsupportedOperationException()
    }
}
