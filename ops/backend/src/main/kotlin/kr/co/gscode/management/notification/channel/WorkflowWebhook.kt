package kr.co.gscode.management.notification.channel

import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/**
 * Power Automate 워크플로 webhook에 JSON을 한 번 POST합니다. Teams·Outlook 채널이 함께 씁니다.
 *
 * @param url webhook URL. 서명(`sig`)이 들어 있는 비밀값이라 로그나 응답에 남기지 않습니다. 비어 있으면 꺼진 것으로 봅니다.
 */
internal class WorkflowWebhook(
    url: String,
) {
    private val url = url.trim()

    /** URL이 설정되어 있는지입니다. */
    val configured: Boolean
        get() = url.isNotEmpty()

    private val restClient =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()).apply {
                    setReadTimeout(READ_TIMEOUT)
                },
            ).build()

    /**
     * 본문을 JSON으로 보냅니다.
     *
     * @throws org.springframework.web.client.RestClientResponseException webhook이 오류로 응답했을 때
     */
    fun post(body: Any) {
        check(configured) { "webhook URL이 설정되지 않았습니다." }
        restClient
            .post()
            // URL의 서명(`sig`)과 인코딩된 경로(`%2F`)를 그대로 보내야 하므로 템플릿으로 다시 인코딩하지 않습니다.
            .uri(URI.create(url))
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toBodilessEntity()
    }

    private companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
