package kr.co.gscode.management.global.fake

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationContext
import org.springframework.stereotype.Component

/**
 * 기동할 때 [FakeImplementation] 빈이 켜져 있는지 확인합니다.
 *
 * 플랫폼 JWT를 검증하는 환경(배포 환경, 로컬 통합 테스트)에서는 `OPS_ALLOW_FAKES=true`로 명시하지 않으면 기동하지 않습니다.
 * 가짜가 켜진 채 운영되면 중지·폐기 등이 실제로 되지 않았는데 완료로 기록되기 때문입니다.
 * 로컬 모드(`X-Member-Id`, JWT 공개키 없음)는 경고만 남깁니다.
 */
@Component
class FakeImplementationGuard(
    private val applicationContext: ApplicationContext,
    @param:Value("\${gscode.auth.jwt.public-key-location:}") private val jwtPublicKeyLocation: String,
    @param:Value("\${gscode.fakes.allowed:false}") private val fakesAllowed: Boolean,
) : SmartInitializingSingleton {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun afterSingletonsInstantiated() {
        val fakes =
            applicationContext.getBeanNamesForAnnotation(FakeImplementation::class.java).map { name ->
                "$name(${applicationContext.findAnnotationOnBean(name, FakeImplementation::class.java)?.replacement})"
            }
        if (fakes.isEmpty()) return
        check(jwtPublicKeyLocation.isBlank() || fakesAllowed) {
            "플랫폼 JWT를 검증하는 환경에서 가짜 구현이 켜져 있습니다: $fakes. " +
                "실제 구현으로 바꾸거나, 개발·시연 환경이면 OPS_ALLOW_FAKES=true로 명시하세요."
        }
        log.warn("가짜 구현으로 동작합니다. 외부 시스템을 실제로 바꾸지 않습니다: {}", fakes)
    }
}
