package kr.co.gscode.management.service.client

import kr.co.gscode.management.global.fake.FakeImplementation
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 배포 플랫폼 PROJ-06과 서비스 간 인증(기능 명세서 미결 15)이 생기기 전까지 쓰는 가짜 클라이언트입니다.
 * 실제로는 담당자를 바꾸지 않고 로그만 남깁니다. 실제 클라이언트를 만들면 지웁니다.
 */
@Component
@FakeImplementation("배포 플랫폼 PROJ-06(담당 변경)")
class FakeDeploymentProjectClient : DeploymentProjectClient {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun changeOwner(
        projectId: Long,
        ownerId: Long,
    ) {
        log.warn("[가짜 배포 플랫폼] 담당자 변경을 요청했지만 실제로 바꾸지 않습니다. projectId={}, ownerId={}", projectId, ownerId)
    }
}
