package kr.co.gscode.app.clienterror.controller

import kr.co.gscode.app.clienterror.dto.ClientErrorRequest
import kr.co.gscode.app.clienterror.service.ClientErrorService
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

// 화면이 navigator.sendBeacon으로 보내는 오류를 받습니다(가드레일 규칙 G-12).
// 앱 주소의 로그인 보호를 그대로 쓰며 이 경로에 별도 인증을 더하지 않습니다.
@RestController
@RequestMapping("/api/client-errors")
class ClientErrorController(
    private val clientErrorService: ClientErrorService,
    private val jsonMapper: JsonMapper,
) {
    // sendBeacon은 문자열 본문을 text/plain으로 보내므로 문자열로 받아 JSON으로 읽습니다.
    // sendBeacon은 응답을 읽지 않으므로 본문이 잘못돼도 400 대신 204로 받고 버립니다.
    @PostMapping(consumes = [MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun report(
        @RequestBody(required = false) body: String?,
    ) {
        if (body.isNullOrBlank() || body.length > MAX_BODY_LENGTH) return
        val request: ClientErrorRequest? =
            try {
                jsonMapper.readValue(body, ClientErrorRequest::class.java)
            } catch (e: JacksonException) {
                null
            }
        if (request != null) clientErrorService.record(request)
    }

    companion object {
        // message 500자와 stack 4000자를 JSON으로 감싼 길이보다 넉넉하게 잡습니다.
        private const val MAX_BODY_LENGTH = 16_000
    }
}
