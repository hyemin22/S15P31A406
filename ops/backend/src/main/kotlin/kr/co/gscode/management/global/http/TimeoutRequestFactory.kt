package kr.co.gscode.management.global.http

import org.springframework.http.client.JdkClientHttpRequestFactory
import java.net.http.HttpClient
import java.time.Duration

/**
 * 연결·읽기 시간 제한을 둔 HTTP 요청 팩토리(JDK HttpClient)를 만듭니다. 외부 호출 클라이언트는 `RestClient`에 이 팩토리를 넣어
 * 시간 제한을 지정합니다(코드 컨벤션 「외부 연동」).
 *
 * @param connectTimeout 연결 시간 제한
 * @param readTimeout 응답을 기다리는 시간 제한
 */
fun timeoutRequestFactory(
    connectTimeout: Duration,
    readTimeout: Duration,
): JdkClientHttpRequestFactory =
    JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build()).apply {
        setReadTimeout(readTimeout)
    }
