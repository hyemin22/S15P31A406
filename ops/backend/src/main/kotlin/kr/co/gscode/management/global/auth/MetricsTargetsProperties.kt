package kr.co.gscode.management.global.auth

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 지표 수집 대상 목록 API 설정입니다(`gscode.metrics.*`, S15P31A406-178).
 *
 * @property targetsToken Prometheus에 넣어 둔 지표 수집 토큰(인증 서버가 발급한 계측 전용 JWT, 비밀값). 이 값과 같은 토큰만 받습니다.
 *   비우면 목록 API를 모두 거절합니다.
 */
@ConfigurationProperties("gscode.metrics")
data class MetricsTargetsProperties(
    val targetsToken: String = "",
) {
    // 토큰이 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "MetricsTargetsProperties(targetsToken=***)"
}
