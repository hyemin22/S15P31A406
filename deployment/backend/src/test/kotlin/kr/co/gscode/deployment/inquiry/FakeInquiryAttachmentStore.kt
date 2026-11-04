package kr.co.gscode.deployment.inquiry

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.inquiry.storage.InquiryAttachmentStore
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** 테스트용 문의 첨부 저장소입니다. 올린 파일을 [objects]에 키별로 둡니다. [failOnPut]으로 실패를 흉내 냅니다. */
class FakeInquiryAttachmentStore : InquiryAttachmentStore {
    @Volatile
    var failOnPut = false

    val objects: MutableMap<String, ByteArray> = ConcurrentHashMap()

    override val isEnabled: Boolean = true

    fun reset() {
        failOnPut = false
        objects.clear()
    }

    override fun put(
        key: String,
        content: InputStream,
        size: Long,
        contentType: String,
    ) {
        if (failOnPut) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        objects[key] = content.readAllBytes()
    }

    override fun open(key: String): InputStream? = objects[key]?.inputStream()
}

@TestConfiguration(proxyBeanMethods = false)
class FakeInquiryAttachmentConfiguration {
    @Bean
    @Primary
    fun fakeInquiryAttachmentStore(): FakeInquiryAttachmentStore = FakeInquiryAttachmentStore()
}
