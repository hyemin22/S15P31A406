package kr.co.gscode.deployment.global.config

import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 감사 기록(앱 DB SQL 콘솔 SQL-01·02, ADB-03)에 남길 요청 IP를 정합니다(S15P31A406-556).
 *
 * 앞단 프록시는 받은 `X-Forwarded-For` 뒤에 자기가 본 상대 주소를 붙입니다. 운영은 ALB(사용자 주소를 붙임) → Envoy(ALB 주소를 붙임) → 백엔드라
 * 요청자가 보낸 값은 앞쪽에 남습니다. 그래서 첫 값을 믿지 않고, `X-Forwarded-For` 끝에 연결 주소(`remoteAddr`)를 더한 목록에서
 * 오른쪽부터 [trustedProxyHops]개(믿는 프록시)를 건너뛴 값을 씁니다. 0이면 헤더를 보지 않고 연결 주소만 씁니다(로컬, 프록시 없음).
 */
@Component
class ClientIpResolver(
    @Value("\${gscode.trusted-proxy-hops:0}") private val trustedProxyHops: Int,
) {
    fun resolve(request: HttpServletRequest): String? = clientIp(request.getHeader(FORWARDED_FOR), request.remoteAddr, trustedProxyHops)

    private companion object {
        const val FORWARDED_FOR = "X-Forwarded-For"
    }
}

/**
 * [ClientIpResolver]의 계산입니다. 믿는 프록시 수보다 주소가 적으면(프록시를 거치지 않은 요청) 헤더를 믿지 않고 연결 주소를 씁니다.
 */
internal fun clientIp(
    forwardedFor: String?,
    remoteAddr: String?,
    trustedProxyHops: Int,
): String? {
    if (trustedProxyHops <= 0) return remoteAddr
    val chain =
        forwardedFor
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() } + listOfNotNull(remoteAddr)
    return chain.getOrNull(chain.size - 1 - trustedProxyHops) ?: remoteAddr
}
