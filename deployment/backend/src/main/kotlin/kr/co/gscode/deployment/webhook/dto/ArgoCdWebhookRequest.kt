package kr.co.gscode.deployment.webhook.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import jakarta.validation.constraints.NotBlank

/**
 * Argo CD 웹훅(HOOK-04)의 사용자 앱 Application 상태 알림입니다. Argo CD Notifications의 템플릿(infra/k8s/eks/argocd-values.yaml의
 * `template.gscode-app-state`)이 만듭니다. 플랫폼은 [application]만 믿고, 상태는 Argo CD API로 다시 읽어 판정합니다.
 * 나머지 값은 로그에만 남깁니다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class ArgoCdWebhookRequest(
    /** Application 이름입니다(`<도메인>-<프로젝트 ID>-r<해시>` 또는 `<도메인>-<프로젝트 ID>-routing`). */
    @field:NotBlank(message = "필수 값입니다.")
    val application: String?,
    val revision: String? = null,
    val syncStatus: String? = null,
    val healthStatus: String? = null,
)
