package kr.co.gscode.deployment.argocd

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Argo CD 연동 설정입니다. 값은 환경 변수(`ARGOCD_BASE_URL`, `ARGOCD_TOKEN`, `ARGOCD_WEBHOOK_TOKEN`)로 넣습니다.
 * 토큰은 Application을 읽을 수만 있는 플랫폼 계정(`gscode-platform`)으로 발급합니다.
 */
@ConfigurationProperties("gscode.argocd")
data class ArgoCdProperties(
    val baseUrl: String = "",
    val token: String = "",
    /**
     * Argo CD Notifications가 웹훅(HOOK-04)을 보낼 때 헤더에 담는 시크릿 토큰입니다. Argo CD의 `argocd-notifications-secret`과 같은 값입니다.
     * 비우면 반영 알림을 받지 않으므로, 확인용 배포는 Jenkins 빌드가 성공하면 바로 성공으로 기록합니다.
     */
    val webhookToken: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && token.isNotBlank()
}
