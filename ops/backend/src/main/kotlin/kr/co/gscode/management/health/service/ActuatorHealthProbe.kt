package kr.co.gscode.management.health.service

import org.slf4j.LoggerFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

/** 백엔드의 `/actuator/health`를 불러 정상인지 확인합니다(기능 명세서 9.1.4, 템플릿 규칙 G-06). */
@Component
class ActuatorHealthProbe {
    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(TIMEOUT).build()).apply {
                    setReadTimeout(TIMEOUT)
                },
            ).build()

    /**
     * 검사 주소를 한 번 부른다.
     *
     * @param url 검사 주소
     * @return 200이고 본문의 `status`가 `UP`이면 true. 오류 응답, 로그인 화면 같은 다른 응답, 시간 초과, 연결 실패는 false
     */
    fun isUp(url: String): Boolean =
        try {
            restClient
                .get()
                .uri(URI.create(url))
                .retrieve()
                .body(Map::class.java)
                ?.get("status") == "UP"
        } catch (e: Exception) {
            log.debug("헬스체크 요청이 실패했습니다. url={}, reason={}", url, e.message)
            false
        }

    private companion object {
        /** 검사 하나의 제한 시간(기능 명세서 9.1.4) */
        val TIMEOUT: Duration = Duration.ofSeconds(5)
    }
}
