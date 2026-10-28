package kr.co.gscode.management.service.client

import kr.co.gscode.management.global.fake.FakeImplementation
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.stereotype.Component

/**
 * 배포 플랫폼 주소나 내부 호출 토큰을 설정하지 않은 환경(로컬)에서 쓰는 가짜 클라이언트입니다.
 * 실제로는 담당자를 바꾸지 않고 로그만 남깁니다. 설정하면 [HttpDeploymentProjectClient]를 씁니다.
 */
@Component
@ConditionalOnExpression("!($CONFIGURED)")
@FakeImplementation("배포 플랫폼 주소·내부 호출 토큰 설정(DEPLOYMENT_BASE_URL, OPS_DEPLOYMENT_INTERNAL_TOKEN)")
class FakeDeploymentProjectClient : DeploymentProjectClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun changeOwner(
        projectId: Long,
        ownerId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 담당자 변경을 요청했지만 실제로 바꾸지 않습니다. projectId={}, ownerId={}", projectId, ownerId)
    }
}
