package kr.co.gscode.management.lifecycle.client

import kr.co.gscode.management.app.client.DeploymentInfoProperties
import kr.co.gscode.management.global.http.timeoutRequestFactory
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.service.client.CONFIGURED
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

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

    override fun setExecution(
        projectId: Long,
        env: AppEnv,
        running: Boolean,
        operationId: Long,
    ) {
        restClient
            .put()
            .uri("/internal/v1/projects/{projectId}/execution", projectId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("env" to env.name, "running" to running, "operationId" to operationId))
            .retrieve()
            .toBodilessEntity()
    }

    override fun cancelReview(
        projectId: Long,
        reason: String,
        actorId: Long?,
        operationId: Long,
    ) {
        restClient
            .post()
            .uri(
                "/internal/v1/projects/{projectId}/publish-requests/cancel",
                projectId,
            ).contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("reason" to reason, "actorId" to actorId, "operationId" to operationId))
            .retrieve()
            .toBodilessEntity()
    }

    private val restClient =
        RestClient
            .builder()
            .baseUrl(properties.url)
            .requestFactory(
                timeoutRequestFactory(CONNECT_TIMEOUT, READ_TIMEOUT),
            ).defaultHeaders { it.setBearerAuth(properties.internalToken) }
            .build()

    private val databaseClient =
        restClient
            .mutate()
            .requestFactory(timeoutRequestFactory(CONNECT_TIMEOUT, Duration.ofMinutes(12)))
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

    override fun checkRestart(projectId: Long): List<RestartBlocker> {
        val body =
            restClient
                .get()
                .uri("/internal/v1/projects/{projectId}/restart-check", projectId)
                .retrieve()
                .body(JsonNode::class.java)
        val items = body?.path("data")
        check(items != null && items.isArray) { "재시작 전 점검 응답에 data 목록이 없습니다. projectId=$projectId" }
        // JsonNode의 map은 Jackson 멤버 함수라, 목록으로 바꾼 뒤 Kotlin 함수를 씁니다.
        return items.toList().map { item ->
            RestartBlocker(
                AppEnv.valueOf(item.path("env").stringValue()),
                item.path("reason").stringValue(),
                item.path("action").stringValue(),
            )
        }
    }

    override fun revertDevRelease(projectId: Long): DevReleaseRevert =
        try {
            val data =
                restClient
                    .post()
                    .uri("/internal/v1/projects/{projectId}/dev-release/revert", projectId)
                    .retrieve()
                    .body(JsonNode::class.java)
                    ?.path("data")
            check(data != null && data.isObject) { "실패한 release 정리 응답에 data가 없습니다. projectId=$projectId" }
            DevReleaseRevert.Reverted(data.path("revertedFrom").stringValue(), data.path("revertedTo").stringValue())
        } catch (e: HttpClientErrorException.Conflict) {
            // 배포 플랫폼이 상태 때문에 거절한 것(409)은 관리자에게 그 이유를 그대로 보여 줍니다. 그 밖의 실패는 예외로 둡니다.
            val error = runCatching { e.getResponseBodyAs(JsonNode::class.java) }.getOrNull()?.path("error")
            DevReleaseRevert.Refused(
                error?.path("code")?.stringValue() ?: "ERR-SVC-01",
                error?.path("message")?.stringValue() ?: "배포 플랫폼이 실패한 release 정리를 거절했습니다.",
            )
        }

    override fun startupFailure(
        projectId: Long,
        env: AppEnv,
        since: OffsetDateTime,
    ): String? {
        val body =
            restClient
                .get()
                .uri {
                    it
                        .path(
                            "/internal/v1/projects/{projectId}/startup-failure",
                        ).queryParam("env", env.name)
                        .queryParam("since", "{since}")
                        .build(projectId, since.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                }.retrieve()
                .body(JsonNode::class.java)
        return body
            ?.path("data")
            ?.path("reason")
            ?.takeIf { it.isString }
            ?.stringValue()
    }

    override fun deleteResources(projectId: Long) {
        restClient
            .delete()
            .uri("/internal/v1/projects/{projectId}/resources", projectId)
            .retrieve()
            .toBodilessEntity()
    }

    override fun deleteAppDatabases(
        projectId: Long,
        backupKey: String?,
        operationId: Long,
    ) = pendingAware {
        databaseClient
            .post()
            .uri("/internal/v1/projects/{projectId}/database/delete", projectId)
            .header("X-Operation-Id", operationId.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("backupKey" to backupKey))
            .retrieve()
            .toBodilessEntity()
    }

    override fun precheckStop(
        projectId: Long,
        operationId: Long,
    ) {
        try {
            restClient
                .post()
                .uri("/internal/v1/projects/{projectId}/stop-precheck", projectId)
                .header("X-Operation-Id", operationId.toString())
                .retrieve()
                .toBodilessEntity()
        } catch (e: HttpClientErrorException.Conflict) {
            val error = runCatching { e.getResponseBodyAs(JsonNode::class.java) }.getOrNull()?.path("error") ?: throw e
            if (error.path("code").text() != REJECTED_BACKUP_TARGET_CODE) throw e
            throw DeploymentRejectedException(error.path("message").text() ?: "중단 백업이 공개 주소가 쓰는 DB를 담지 못합니다")
        }
    }

    override fun quiesceApp(
        projectId: Long,
        operationId: Long,
    ) = pendingAware {
        restClient
            .post()
            .uri("/internal/v1/projects/{projectId}/quiesce", projectId)
            .header("X-Operation-Id", operationId.toString())
            .retrieve()
            .toBodilessEntity()
    }

    override fun restoreAppDatabases(
        projectId: Long,
        backupKey: String,
        operationId: Long,
    ) = pendingAware {
        databaseClient
            .post()
            .uri("/internal/v1/projects/{projectId}/database/restore", projectId)
            .header("X-Operation-Id", operationId.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("backupKey" to backupKey))
            .retrieve()
            .toBodilessEntity()
    }

    override fun purgeApp(
        projectId: Long,
        operationId: Long,
    ) = pendingAware {
        databaseClient
            .delete()
            .uri("/internal/v1/projects/{projectId}/purge", projectId)
            .header("X-Operation-Id", operationId.toString())
            .retrieve()
            .toBodilessEntity()
    }

    /**
     * 중단·최종 삭제 내부 계약(INT-09~12)을 부릅니다. 409 ERR-SVC-05는 앞 단계가 아직 반영되지 않은 대기라 [DeploymentPendingException]으로 바꿉니다.
     * 늦게 도착한 이전 작업(409 ERR-SVC-01)과 그 밖의 실패는 예외를 그대로 던집니다.
     */
    private fun pendingAware(call: () -> Unit) {
        try {
            call()
        } catch (e: HttpClientErrorException.Conflict) {
            val error = runCatching { e.getResponseBodyAs(JsonNode::class.java) }.getOrNull()?.path("error") ?: throw e
            if (error.path("code").text() != PENDING_CODE) throw e
            val reason =
                error
                    .path("fields")
                    .firstOrNull { it.path("field").text() == "state" }
                    ?.path("reason")
                    ?.text() ?: error.path("message").text()
            throw DeploymentPendingException(reason ?: "배포 플랫폼의 앞 단계가 아직 반영되지 않았습니다")
        }
    }

    private fun JsonNode.text(): String? = takeIf { it.isString }?.stringValue()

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
        const val PENDING_CODE = "ERR-SVC-05"
        const val REJECTED_BACKUP_TARGET_CODE = "ERR-ADB-15"
    }
}
