package kr.co.gscode.deployment.staticfile

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** 테스트용 정적 앱 파일 저장소입니다. [keys]에 넣은 파일을 지우고, 지운 디렉터리를 [deleted]에 남깁니다. 기본은 켜져 있습니다. */
class FakeStaticFileStore : StaticFileStore {
    @Volatile
    var enabled = true

    @Volatile
    var failOnDelete = false

    val keys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val deleted: MutableList<String> = CopyOnWriteArrayList()

    override val isEnabled: Boolean
        get() = enabled

    fun reset() {
        enabled = true
        failOnDelete = false
        keys.clear()
        deleted.clear()
    }

    override fun deleteDirectory(directory: String): Int {
        if (!enabled) return 0
        if (failOnDelete) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        val matched = keys.filter { it.startsWith("$directory/") }
        keys.removeAll(matched.toSet())
        deleted += directory
        return matched.size
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeStaticFileConfiguration {
    @Bean
    @Primary
    fun fakeStaticFileStore(): FakeStaticFileStore = FakeStaticFileStore()
}
