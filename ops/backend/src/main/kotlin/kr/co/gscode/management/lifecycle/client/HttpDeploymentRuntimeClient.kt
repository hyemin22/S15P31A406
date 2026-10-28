package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.service.client.CONFIGURED
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

/**
 * 배포 플랫폼 런타임 제어 내부 API(`/internal/v1/projects/{projectId}/...`, S15P31A406-237)를 부릅니다.
 * 운영 관리 내부 호출 토큰(`OPS_DEPLOYMENT_INTERNAL_TOKEN`)을 `Authorization: Bearer`로 붙입니다.
 * 배포 플랫폼 주소와 토큰을 모두 설정했을 때만 쓰고, 아니면(로컬) [FakeDeploymentRuntimeClient]를 씁니다.
 * 실패하면 예외를 그대로 던지고, 정리 절차의 단계가 실패·재시도로 처리합니다.
 *
 * 배포 플랫폼은 배포 정의 저장소에 커밋하고 Argo CD가 반영하므로 응답은 커밋까지 기다립니다. 타임아웃을 조회 API보다 넉넉히 둡니다.
 */
@Component
@ConditionalOnExpression(CONFIGURED)
class HttpDeploymentRuntimeClient(
    properties: DeploymentInfoProperties,
) : DeploymentRuntimeClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient =
        RestClient
            .builder()
            .baseUrl(properties.url)
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply {
                    setReadTimeout(READ_TIMEOUT)
                },
            ).defaultHeaders { it.setBearerAuth(properties.internalToken) }
            .build()

    override fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
    ) {
        restClient
            .post()
            .uri("/internal/v1/projects/{projectId}/publish-requests/cancel", projectId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("reason" to reason, "actorId" to actorId))
            .retrieve()
            .toBodilessEntity()
    }

    override fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
    ) {
        restClient
            .put()
            .uri("/internal/v1/projects/{projectId}/execution", projectId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("env" to env.name, "running" to running))
            .retrieve()
            .toBodilessEntity()
    }

    override fun deleteResources(projectId: Long) {
        restClient
            .delete()
            .uri("/internal/v1/projects/{projectId}/resources", projectId)
            .retrieve()
            .toBodilessEntity()
    }

    /** 배포 플랫폼에 재배포 API가 아직 없습니다. 보관 복구는 이 단계에서 실패하고 보관 상태로 되돌립니다(ADR 0033 제안: 보관 복구를 없앰). */
    override fun redeploy(
        projectId: Long,
        env: AppEnv,
    ): Unit = throw UnsupportedOperationException("배포 플랫폼에 재배포 API가 없습니다")

    /** 앱 차트에 데이터 볼륨이 없어 지울 것이 없습니다(10/28 확인, 기능 명세 미결 13). */
    override fun deleteDataVolume(projectId: Long) {
        log.info("앱 차트에 데이터 볼륨이 없어 지우지 않습니다. projectId={}", projectId)
    }

    /** 앱 차트에 앱 설정·비밀정보가 없어 지울 것이 없습니다(10/28 확인). */
    override fun deleteConfig(projectId: Long) {
        log.info("앱 차트에 앱 설정·비밀정보가 없어 지우지 않습니다. projectId={}", projectId)
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
