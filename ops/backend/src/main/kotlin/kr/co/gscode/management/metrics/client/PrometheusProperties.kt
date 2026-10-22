package kr.co.gscode.management.metrics.client

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Prometheus 조회 설정입니다(`gscode.prometheus.*`, 기능 명세서 9.1.6).
 *
 * @property url Prometheus 주소. 비우면 조회하지 않고 데이터 없음으로 답합니다(로컬).
 * @property username 기본 인증 사용자 이름(Prometheus web config). 비우면 인증 없이 부릅니다.
 * @property password 기본 인증 비밀번호(비밀값)
 */
@ConfigurationProperties("gscode.prometheus")
data class PrometheusProperties(
    val url: String = "",
    val username: String = "",
    val password: String = "",
) {
    // 비밀번호가 로그·오류 메시지에 찍히지 않게 가립니다.
    override fun toString(): String = "PrometheusProperties(url=$url, username=$username, password=***)"
}
