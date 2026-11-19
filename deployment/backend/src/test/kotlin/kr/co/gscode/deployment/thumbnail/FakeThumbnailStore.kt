package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/** 테스트용 썸네일 저장소입니다. 올린 이미지를 [objects]에 키별로 둡니다. [failOnPut]·[failOnDelete]로 실패를 흉내 냅니다. */
class FakeThumbnailStore : ThumbnailStore {
    @Volatile
    var failOnPut = false

    @Volatile
    var failOnDelete = false

    val objects: MutableMap<String, ByteArray> = ConcurrentHashMap()

    override val isEnabled: Boolean = true

    fun reset() {
        failOnPut = false
        failOnDelete = false
        objects.clear()
    }

    override fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        if (failOnPut) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        objects[key] = bytes
    }

    override fun open(key: String): ThumbnailObject? = objects[key]?.let { ThumbnailObject(ByteArrayInputStream(it), it.size.toLong()) }

    override fun delete(key: String) {
        if (failOnDelete) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        objects.remove(key)
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeThumbnailConfiguration {
    @Bean
    @Primary
    fun fakeThumbnailStore(): FakeThumbnailStore = FakeThumbnailStore()
}
