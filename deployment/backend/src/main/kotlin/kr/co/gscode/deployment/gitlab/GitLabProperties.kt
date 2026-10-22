package kr.co.gscode.deployment.gitlab

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** GitLab 연동 설정입니다. 값은 환경 변수(`GITLAB_BASE_URL`, `GITLAB_TOKEN`, `GITLAB_FORK_NAMESPACE`)로 넣습니다. */
@ConfigurationProperties("gscode.gitlab")
data class GitLabProperties(
    val baseUrl: String = "",
    val token: String = "",
    /** Fork한 앱 저장소를 만들 네임스페이스입니다. 비우면 토큰 계정의 개인 네임스페이스에 만듭니다. */
    val forkNamespace: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && token.isNotBlank()

    /** 사용자가 넣은 저장소 주소가 이 GitLab의 것인지 확인할 때 씁니다. */
    val host: String?
        get() = baseUrl.takeIf { it.isNotBlank() }?.let { URI.create(it).host }

    /** 저장소 경로(`group/project`)의 웹 주소입니다. GitLab 주소가 없으면 null입니다. */
    fun webUrl(path: String): String? = baseUrl.takeIf { it.isNotBlank() }?.let { "${it.trimEnd('/')}/$path" }

    /** 저장소 경로의 HTTPS 클론 주소입니다. */
    fun cloneUrl(path: String): String? = webUrl(path)?.let { "$it.git" }
}
