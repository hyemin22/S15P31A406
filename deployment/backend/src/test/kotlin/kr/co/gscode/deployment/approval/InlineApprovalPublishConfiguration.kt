package kr.co.gscode.deployment.approval

import kr.co.gscode.deployment.approval.service.ApprovalPublisher
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean

/**
 * 통합 테스트에서 공개 승인 반영([ApprovalPublisher])을 승인 요청 안에서 끝내도록 바꿉니다. 승인 응답(202·PROMOTING)을 돌려주기 전에
 * 반영을 마치므로 응답 뒤 DB에는 반영 결과(APPROVED, 실패하면 PENDING)가 있습니다. 승인 트랜잭션이 커밋된 뒤의 처리라 별도 스레드에서 돌리고 기다립니다.
 * 테스트 트랜잭션(`@Transactional`) 안의 승인은 커밋되지 않아 반영이 시작되지 않으므로, 그런 테스트는 [ApprovalPublisher.publish]를 직접 부릅니다.
 */
@TestConfiguration
class InlineApprovalPublishConfiguration {
    companion object {
        val INLINE: (Runnable) -> Unit = { Thread(it).apply { start() }.join() }

        @JvmStatic
        @Bean
        fun inlineApprovalPublish(): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(
                    bean: Any,
                    beanName: String,
                ): Any {
                    if (bean is ApprovalPublisher) bean.dispatch = INLINE
                    return bean
                }
            }
    }
}
