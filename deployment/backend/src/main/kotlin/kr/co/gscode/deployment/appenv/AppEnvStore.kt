package kr.co.gscode.deployment.appenv

import java.security.MessageDigest
import java.time.OffsetDateTime

/**
 * 앱 환경 변수 값의 원본입니다([ADR 0034](docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)).
 * 운영은 AWS SSM Parameter Store([SsmAppEnvStore]), 로컬 E2E는 Docker Desktop Kubernetes의 Secret([KubectlAppEnvStore])이고, 테스트는 가짜로 바꿉니다.
 *
 * - 비밀정보 값은 쓰기만 합니다. [list]는 비밀정보의 값을 돌려주지 않으므로 플랫폼도 저장한 비밀정보를 읽지 못합니다.
 * - 값은 어떤 로그·예외 메시지에도 넣지 않습니다. 실패하면 ERR-COMMON-07(502)을 던집니다.
 */
interface AppEnvStore {
    /** 저장소가 설정됐는지입니다. 아니면 환경 변수 API는 ERR-ENV-04이고, 배포에는 환경 변수를 넣지 않습니다. */
    val isEnabled: Boolean

    /** 앱의 변수를 이름 순으로 돌려줍니다. 비밀정보는 [StoredAppEnv.value]가 null입니다. */
    fun list(projectId: Long): List<StoredAppEnv>

    /** 변수를 만들거나 덮어씁니다. 비밀정보 여부가 바뀌어도 같은 이름으로 다시 씁니다. */
    fun put(
        projectId: Long,
        key: String,
        value: String,
        secret: Boolean,
    )

    /** 변수를 지웁니다. 없는 이름은 건너뜁니다. */
    fun delete(
        projectId: Long,
        keys: Collection<String>,
    )

    /** 앱의 변수를 모두 지웁니다(앱 폐기). 이미 없으면 아무것도 하지 않습니다. */
    fun deleteAll(projectId: Long) {
        if (!isEnabled) return
        delete(projectId, list(projectId).map { it.key })
    }
}

/**
 * 저장된 변수 하나입니다. [version]은 값을 쓸 때마다 바뀌는 저장소의 버전(Parameter Store의 Version)이고,
 * 배포 정의의 환경 변수 버전([AppEnvRelease.version])을 만들 때 씁니다.
 */
data class StoredAppEnv(
    val key: String,
    val value: String?,
    val secret: Boolean,
    val version: String,
    val updatedAt: OffsetDateTime?,
) {
    // 값은 로그에 남기지 않습니다.
    override fun toString(): String = "StoredAppEnv(key=$key, secret=$secret, version=$version)"
}

/**
 * 배포 정의(release의 `values.yaml`)에 적는 환경 변수 정보입니다. 값은 적지 않고 이름과 버전만 적습니다.
 * 앱 차트는 이름으로 ExternalSecret을 만들고, [version]이 바뀌면 Secret 이름과 pod 주석이 바뀌어 pod가 새 값으로 다시 뜹니다.
 */
data class AppEnvRelease(
    val keys: List<String>,
    val version: String,
) {
    companion object {
        /**
         * 변수가 없으면 null입니다. 버전은 `v`와 이름·비밀정보 여부·저장소 버전의 SHA-256 앞 12자입니다(값으로 만들지 않음).
         * `v`를 붙여 YAML이 숫자(`012345678901`, `1e5…`)로 읽지 않게 합니다.
         */
        fun of(variables: List<StoredAppEnv>): AppEnvRelease? {
            if (variables.isEmpty()) return null
            val sorted = variables.sortedBy { it.key }
            val digest =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(sorted.joinToString("\n") { "${it.key}:${it.secret}:${it.version}" }.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            return AppEnvRelease(sorted.map { it.key }, "v" + digest.take(12))
        }
    }
}

/** 저장소 설정이 없을 때입니다. 조회는 빈 목록이고, 쓰기는 호출하는 쪽이 [isEnabled]로 먼저 막습니다. */
object DisabledAppEnvStore : AppEnvStore {
    override val isEnabled: Boolean = false

    override fun list(projectId: Long): List<StoredAppEnv> = emptyList()

    override fun put(
        projectId: Long,
        key: String,
        value: String,
        secret: Boolean,
    ) = throw IllegalStateException("환경 변수 저장소가 설정되지 않았습니다.")

    override fun delete(
        projectId: Long,
        keys: Collection<String>,
    ) = Unit
}
