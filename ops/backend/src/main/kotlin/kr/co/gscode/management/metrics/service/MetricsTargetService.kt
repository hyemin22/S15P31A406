package kr.co.gscode.management.metrics.service

import kr.co.gscode.management.health.repository.HealthCheckTargetRepository
import kr.co.gscode.management.metrics.dto.MetricsTargetGroup
import kr.co.gscode.management.service.service.ServiceUrlProperties
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Prometheus가 지표(`/actuator/prometheus`)를 수집할 대상을 만듭니다(S15P31A406-178).
 * 대상 규칙은 헬스체크와 같아서(기능 명세서 9.1.4) 헬스체크 대상 조회를 그대로 씁니다.
 */
@Service
@Transactional(readOnly = true)
class MetricsTargetService(
    private val healthCheckTargetRepository: HealthCheckTargetRepository,
    private val serviceUrlProperties: ServiceUrlProperties,
) {
    /**
     * 수집 대상을 조회한다.
     *
     * @return 앱 ID, 환경 순으로 정렬한 대상
     */
    fun targets(): List<MetricsTargetGroup> =
        healthCheckTargetRepository.findTargets().map {
            MetricsTargetGroup(
                targets = listOf(serviceUrlProperties.hostOf(it.domain, it.env)),
                labels = mapOf("app_id" to it.appId.toString(), "app" to it.domain, "env" to it.env.name),
            )
        }
}
