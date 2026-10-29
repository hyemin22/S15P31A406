package kr.co.gscode.deployment.appenv

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/** 테스트용 앱 환경 변수 저장소입니다. 값을 메모리에 두고, 쓸 때마다 버전을 1씩 올립니다. 기본은 켜져 있습니다. */
class FakeAppEnvStore : AppEnvStore {
    @Volatile
    var enabled = true

    @Volatile
    var failOnWrite = false

    /** 켜면 목록을 읽을 때 ERR-COMMON-07을 던집니다(권한 없음 등 Parameter Store 장애). */
    @Volatile
    var failOnList = false

    /** 프로젝트 ID → 이름 → 저장된 변수(비밀정보 값 포함) */
    val values = ConcurrentHashMap<Long, MutableMap<String, Stored>>()

    override val isEnabled: Boolean
        get() = enabled

    fun reset() {
        enabled = true
        failOnWrite = false
        failOnList = false
        values.clear()
    }

    override fun list(projectId: Long): List<StoredAppEnv> =
        if (failOnList) {
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        } else {
            listStored(projectId)
        }

    private fun listStored(projectId: Long): List<StoredAppEnv> =
        values[projectId]
            .orEmpty()
            .values
            .sortedBy { it.key }
            .map { StoredAppEnv(it.key, if (it.secret) null else it.value, it.secret, it.version.toString(), UPDATED_AT) }

    override fun put(
        projectId: Long,
        key: String,
        value: String,
        secret: Boolean,
    ) {
        if (failOnWrite) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        val app = values.getOrPut(projectId) { ConcurrentHashMap() }
        app[key] = Stored(key, value, secret, (app[key]?.version ?: 0) + 1)
    }

    override fun delete(
        projectId: Long,
        keys: Collection<String>,
    ) {
        if (failOnWrite) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        values[projectId]?.keys?.removeAll(keys.toSet())
    }

    data class Stored(
        val key: String,
        val value: String,
        val secret: Boolean,
        val version: Long,
    )

    companion object {
        val UPDATED_AT: OffsetDateTime = OffsetDateTime.parse("2026-10-28T10:00:00+09:00")
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeAppEnvConfiguration {
    @Bean
    @Primary
    fun fakeAppEnvStore(): FakeAppEnvStore = FakeAppEnvStore()
}
