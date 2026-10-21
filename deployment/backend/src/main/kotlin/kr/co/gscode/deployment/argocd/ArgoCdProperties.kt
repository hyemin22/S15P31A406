package kr.co.gscode.deployment.argocd

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Argo CD 연동 설정입니다. 값은 환경 변수(`ARGOCD_BASE_URL`, `ARGOCD_TOKEN`)로 넣습니다.
 * 토큰은 Application을 읽을 수만 있는 플랫폼 계정(`gscode-platform`)으로 발급합니다.
 */
@ConfigurationProperties("gscode.argocd")
data class ArgoCdProperties(
    val baseUrl: String = "",
    val token: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && token.isNotBlank()
}
