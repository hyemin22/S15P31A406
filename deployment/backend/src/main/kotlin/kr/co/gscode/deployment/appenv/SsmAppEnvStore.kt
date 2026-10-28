package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ssm.SsmClient
import software.amazon.awssdk.services.ssm.model.DeleteParametersRequest
import software.amazon.awssdk.services.ssm.model.GetParameterRequest
import software.amazon.awssdk.services.ssm.model.GetParametersByPathRequest
import software.amazon.awssdk.services.ssm.model.ParameterNotFoundException
import software.amazon.awssdk.services.ssm.model.ParameterTier
import software.amazon.awssdk.services.ssm.model.ParameterType
import software.amazon.awssdk.services.ssm.model.PutParameterRequest
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * AWS SSM Parameter Store에 앱 환경 변수를 둡니다. 경로는 `<접두어>/<프로젝트 ID>/<이름>`이고, 비밀정보는 SecureString(기본 키 `aws/ssm`),
 * 일반 값은 String입니다. 모두 Standard 파라미터(값 4KB, 무료)입니다.
 *
 * - 목록은 복호화하지 않고 읽습니다(`WithDecryption=false`). 플랫폼 역할에는 `kms:Decrypt`가 없으므로 저장한 비밀정보를 다시 읽을 수 없습니다.
 * - 오류는 예외 종류와 AWS 오류 코드만 로그에 남깁니다. AWS 오류 메시지에 요청 값이 들어갈 수 있어 메시지는 남기지 않습니다.
 * - 클라이언트는 처음 쓸 때 만들고, 자격 증명은 기본 체인(운영은 Pod Identity)을 씁니다.
 */
class SsmAppEnvStore(
    private val prefix: String,
    clientFactory: () -> SsmClient,
) : AppEnvStore {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client: SsmClient by lazy(clientFactory)

    override val isEnabled: Boolean = true

    override fun list(projectId: Long): List<StoredAppEnv> =
        call("list", projectId) {
            client
                .getParametersByPathPaginator(
                    GetParametersByPathRequest
                        .builder()
                        .path(path(projectId))
                        .recursive(false)
                        .withDecryption(false)
                        .build(),
                ).flatMap { page -> page.parameters() }
                .map { parameter ->
                    val secret = parameter.type() == ParameterType.SECURE_STRING
                    StoredAppEnv(
                        key = parameter.name().substringAfterLast('/'),
                        value = if (secret) null else parameter.value(),
                        secret = secret,
                        version = parameter.version().toString(),
                        updatedAt = parameter.lastModifiedDate()?.let { OffsetDateTime.ofInstant(it, ZONE) },
                    )
                }.sortedBy { it.key }
        }

    override fun put(
        projectId: Long,
        key: String,
        value: String,
        secret: Boolean,
    ) {
        val type = if (secret) ParameterType.SECURE_STRING else ParameterType.STRING
        val name = name(projectId, key)
        call("put", projectId) {
            // 형식(String ↔ SecureString)을 바꿀 때는 지우고 새로 만듭니다. 덮어쓰기로 형식을 바꾸는 데 기대지 않습니다.
            val currentType =
                try {
                    client
                        .getParameter(
                            GetParameterRequest
                                .builder()
                                .name(name)
                                .withDecryption(false)
                                .build(),
                        ).parameter()
                        .type()
                } catch (_: ParameterNotFoundException) {
                    null
                }
            if (currentType != null && currentType != type) {
                client.deleteParameters(DeleteParametersRequest.builder().names(name).build())
            }
            client.putParameter(
                PutParameterRequest
                    .builder()
                    .name(name)
                    .value(value)
                    .type(type)
                    .tier(ParameterTier.STANDARD)
                    .overwrite(true)
                    .build(),
            )
        }
        log.info("앱 환경 변수를 저장했습니다. projectId={} key={} secret={}", projectId, key, secret)
    }

    override fun delete(
        projectId: Long,
        keys: Collection<String>,
    ) {
        if (keys.isEmpty()) return
        call("delete", projectId) {
            // DeleteParameters는 한 번에 10개까지 받고, 없는 이름은 InvalidParameters로 알려 줄 뿐 실패하지 않습니다.
            keys.map { name(projectId, it) }.chunked(MAX_NAMES_PER_DELETE).forEach { names ->
                client.deleteParameters(DeleteParametersRequest.builder().names(names).build())
            }
        }
        log.info("앱 환경 변수를 지웠습니다. projectId={} keys={}", projectId, keys.sorted())
    }

    private fun path(projectId: Long) = "$prefix/$projectId"

    private fun name(
        projectId: Long,
        key: String,
    ) = "${path(projectId)}/$key"

    private fun <T> call(
        action: String,
        projectId: Long,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: SdkException) {
            val code = (e as? AwsServiceException)?.awsErrorDetails()?.errorCode()
            log.error(
                "Parameter Store 호출에 실패했습니다. action={} projectId={} exception={} code={}",
                action,
                projectId,
                e.javaClass.simpleName,
                code,
            )
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }

    companion object {
        private const val MAX_NAMES_PER_DELETE = 10
        private val ZONE: ZoneId = ZoneId.of("Asia/Seoul")

        fun createClient(region: String): SsmClient =
            SsmClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}
