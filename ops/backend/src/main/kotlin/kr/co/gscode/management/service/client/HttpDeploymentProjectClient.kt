package kr.co.gscode.management.service.client

import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.http.timeoutRequestFactory
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.time.Duration

/**
 * 배포 플랫폼 내부 API로 담당 현업자를 바꿉니다(`PATCH /internal/v1/projects/{projectId}/owner`, S15P31A406-237).
 * 운영 관리 내부 호출 토큰(`OPS_DEPLOYMENT_INTERNAL_TOKEN`)을 `Authorization: Bearer`로 붙입니다.
 * 배포 플랫폼 주소와 토큰을 모두 설정했을 때만 쓰고, 아니면(로컬) [FakeDeploymentProjectClient]를 씁니다.
 * 호출하는 쪽(OPS-12)이 앱 행 잠금을 풀고 부르므로 타임아웃을 앱 상세의 배포 정보 조회보다 넉넉히 둡니다.
 */
@Component
@ConditionalOnExpression(CONFIGURED)
class HttpDeploymentProjectClient(
    properties: DeploymentInfoProperties,
) : DeploymentProjectClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient =
        RestClient
            .builder()
            .baseUrl(properties.url)
            .requestFactory(
                timeoutRequestFactory(CONNECT_TIMEOUT, READ_TIMEOUT),
            ).defaultHeaders { it.setBearerAuth(properties.internalToken) }
            .build()

    override fun changeOwner(
        projectId: Long,
        ownerId: Long,
    ) {
        try {
            restClient
                .patch()
                .uri("/internal/v1/projects/{projectId}/owner", projectId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(mapOf("ownerId" to ownerId))
                .retrieve()
                .toBodilessEntity()
        } catch (e: RestClientException) {
            log.error("배포 플랫폼에 담당자 변경을 요청하지 못했습니다. projectId={}, ownerId={}", projectId, ownerId, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)

        // 배포 플랫폼은 앱 행을 잠근 채 GitLab 권한을 옮기고 커밋합니다. 짧게 끊으면 응답만 놓치고 담당자는 나중에 바뀌어
        // 기록·알림이 빠지고 화면은 「그대로 두었습니다」라고 잘못 안내하므로 넉넉히 기다립니다(S15P31A406-527).
        val READ_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}

/** 배포 플랫폼 주소와 내부 호출 토큰을 모두 설정했는지(실제 클라이언트를 쓸지)입니다. */
internal const val CONFIGURED = "'\${gscode.deployment.url:}' != '' and '\${gscode.deployment.internal-token:}' != ''"
