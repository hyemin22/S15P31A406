package kr.co.gscode.management.health.service

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 공통 경로 장애 묶기 설정입니다(`gscode.health.common-outage.*`, S15P31A406-602).
 *
 * 헬스체크는 앱 공개 주소로 가므로 인증·Envoy·ALB 같은 공통 경로가 멈추면 앱이 멀쩡해도 모든 앱이 함께 실패합니다.
 * 한 회차(30초)에 [minFailedTargets]개 이상이면서 검사한 환경의 [minFailedRatio] 이상이 실패하면 공통 경로 장애로 보고,
 * 앱별 장애 알림 대신 관리자에게 「공통 경로」 장애 알림 하나를 보냅니다. 근거는 [스트레스 테스트 계획 7.6](docs/wiki/02-architecture/stress-test-plan.md)에 있습니다.
 *
 * @property enabled 끄면 지금처럼 앱마다 알립니다.
 * @property minFailedTargets 공통 경로 장애로 볼 최소 실패 환경 수. 앱이 적을 때 한두 앱의 실제 장애를 묶지 않게 합니다.
 * @property minFailedRatio 공통 경로 장애로 볼 최소 실패 비율(0~1). 재시작 작업 중인 환경은 분모·분자에서 뺍니다.
 * @property holdWindow 마지막으로 공통 경로 장애를 본 뒤 이 시간 동안은 계속 묶습니다. auth가 재시작을 반복해 성공·실패가 번갈아도
 *   앱별 알림이 쏟아지지 않게 하고, 이 시간이 지나도 열리지 않는 앱은 그때 앱별로 알립니다.
 */
@ConfigurationProperties("gscode.health.common-outage")
data class CommonOutageProperties(
    val enabled: Boolean = true,
    val minFailedTargets: Int = 3,
    val minFailedRatio: Double = 0.5,
    val holdWindow: Duration = Duration.ofMinutes(5),
)
