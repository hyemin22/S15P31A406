package kr.co.gscode.auth.appaccess.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.appaccess.service.AppAccessPolicy
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.appaccess.service.AppDailyAccessRecorder
import kr.co.gscode.auth.security.SecurityErrors
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataAccessException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.transaction.TransactionException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@RestController
@ConditionalOnProperty(name = ["auth.app-access.enabled"], havingValue = "true")
class AppAccessController(
    private val access: AppAccessService,
    private val policy: AppAccessPolicy,
    private val flows: AppLoginFlowRepository,
    private val cookies: BrowserCookies,
    private val properties: AppAccessProperties,
    private val records: AppDailyAccessRecorder,
) {
    /**
     * Envoy HTTP ext_authz는 path 뒤에 원래 요청 경로를 붙이며 Host·메서드를 유지합니다.
     * OPTIONS를 명시하지 않으면 MVC가 인증 판정 없이 자동 200을 응답합니다.
     */
    @RequestMapping(
        value = ["/internal/v1/app-access/check", "/internal/v1/app-access/check/**"],
        method = [
            RequestMethod.GET,
            RequestMethod.HEAD,
            RequestMethod.POST,
            RequestMethod.PUT,
            RequestMethod.PATCH,
            RequestMethod.DELETE,
            RequestMethod.OPTIONS,
        ],
    )
    fun check(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val host = host(request)
        val authorization = request.getHeader("Authorization")
        try {
            val browserToken = cookies.read(request)
            val identity =
                if (browserToken == null && authorization != null) {
                    access.authorizeService(
                        host,
                        authorization.takeIf { request.getHeaders("Authorization").toList().size == 1 },
                        request.method,
                        request.requestURI.removePrefix("/internal/v1/app-access/check"),
                        request.queryString,
                    )
                    null
                } else {
                    access.authorize(host, browserToken)
                }
            val origin = request.getHeader("Origin")
            if ((origin != null && origin != "https://" + host) ||
                (request.method !in setOf("GET", "HEAD", "OPTIONS") && origin == null)
            ) {
                throw AppAccessFailure(403)
            }
            // 인증 쿠키와 플랫폼 토큰은 사용자 앱에 넘기지 않습니다. 앱 자체 쿠키는 유지합니다.
            response.setHeader(
                "Cookie",
                request.cookies
                    .orEmpty()
                    .filterNot {
                        it.name.startsWith("__Host-gscode_") ||
                            it.name == "gscode_refresh"
                    }.joinToString("; ") { it.name + "=" + it.value },
            )
            response.setHeader("Authorization", "")
            response.setHeader("X-GSCode-Member-Id", identity?.memberId?.toString() ?: "")
            response.status = 200
            if (identity != null && navigation(request)) {
                records.record(identity)
            }
        } catch (failure: AppAccessFailure) {
            // 포털 앱 보기의 iframe도 같은 로그인 왕복을 iframe 안에서 거칩니다(S15P31A406-362). API·정적 파일·변경 요청은 다시 보내지 않습니다.
            if (failure.status != 401 || authorization != null || !navigation(request)) {
                throw failure
            }
            val path =
                policy.returnPath(
                    request.requestURI.removePrefix("/internal/v1/app-access/check").ifEmpty { "/" } +
                        (request.queryString?.let { "?" + it } ?: ""),
                )
            response.sendRedirect("https://" + host + "/_gscode/auth/start?returnPath=" + encode(path))
        }
    }

    @GetMapping("/_gscode/auth/start")
    fun start(
        @RequestParam(defaultValue = "/") returnPath: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val host = host(request)
        // 배포 상태는 로그인한 뒤에 봅니다. 로그인하지 않은 사용자에게 앱이 있는지·멈췄는지 알려 주지 않습니다(S15P31A406-253).
        policy.address(host)
        // 돌아갈 경로는 흐름 쿠키에 담습니다. 너무 길면 쿠키가 커져 앱 주소 요청 헤더를 넘기므로 앱 첫 화면으로 돌아갑니다.
        val path = policy.returnPath(returnPath).takeIf { it.length <= MAX_FLOW_PATH } ?: "/"
        // 로그인 전 단계는 서버에 아무것도 남기지 않으므로(ADR 0060 보완) 이 상한은 브라우저 쿠키 크기만 지킵니다.
        val pending = request.cookies.orEmpty().filter { it.name.startsWith(BrowserCookies.FLOW_PREFIX) }
        if (pending.size >= MAX_FLOWS || pending.sumOf { it.name.length + it.value.length } > MAX_FLOW_COOKIE_BYTES) {
            throw AppAccessFailure(429)
        }
        val start = flows.create(host, path)
        cookies.flow(response, start.flow.id, start.cookie)
        response.sendRedirect(properties.authOrigin + "/api/v1/auth/apps/login?state=" + start.state)
    }

    @GetMapping("/api/v1/auth/apps/login")
    fun login(
        @RequestParam state: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        if (request.getHeader("Host") != properties.authAuthority) throw AppAccessFailure(404)
        val flow = flows.find(state)
        val token = cookies.read(request)
        val identity = access.central(token)
        if (identity == null || token == null) {
            // Entra 로그인 화면은 iframe에 뜨지 않습니다. 포털 앱 보기의 iframe이면 포털이 창 전체로 다시 열도록 알립니다.
            // Sec-Fetch-Dest는 페이지 스크립트가 바꿀 수 없고, 이 분기는 SSO로 보내는 대신 로그인 필요 화면만 줍니다.
            if (request.getHeader("Sec-Fetch-Dest") == "iframe") throw AppLoginRequired()
            response.sendRedirect("/api/v1/auth/sso/login?appState=" + state)
            return
        }
        response.sendRedirect(access.login(flow, token))
    }

    @GetMapping("/_gscode/auth/callback")
    fun callback(
        @RequestParam state: String,
        @RequestParam code: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        if (!AppLoginFlowRepository.FLOW_ID.matches(state)) throw AppAccessFailure(400)
        val flowCookie = cookies.read(request, BrowserCookies.FLOW_PREFIX + state) ?: throw AppAccessFailure(400)
        val (token, identity, path) = access.complete(state, code, flowCookie, host(request))
        cookies.set(response, token, identity.expiresAt)
        cookies.clearFlow(response, state)
        response.sendRedirect("https://" + identity.host + policy.returnPath(path))
    }

    /** 브라우저가 주소창·링크로 문서를 열거나 포털 앱 보기의 iframe을 여는 요청입니다. 헤더는 브라우저가 정하며 스크립트가 바꿀 수 없습니다. */
    private fun navigation(request: HttpServletRequest) =
        request.method == "GET" &&
            request.getHeader("Sec-Fetch-Mode") == "navigate" &&
            request.getHeader("Sec-Fetch-Dest") in setOf("document", "iframe")

    private fun host(request: HttpServletRequest): String =
        request.getHeader("Host")?.takeIf { it.isNotBlank() && ':' !in it && ',' !in it } ?: throw AppAccessFailure(404)

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8)

    companion object {
        /** 브라우저당 동시에 진행하는 앱 로그인 수와 흐름 쿠키 합계 크기(쿠키 헤더가 Tomcat 기본 8KB 안에 들도록). */
        const val MAX_FLOWS = 8
        const val MAX_FLOW_COOKIE_BYTES = 3072
        const val MAX_FLOW_PATH = 1024
    }
}

/** iframe 안의 앱 로그인에 중앙 로그인(Entra)이 필요합니다. 포털이 창 전체 이동으로 이어 갑니다. */
class AppLoginRequired : RuntimeException()

@RestControllerAdvice(assignableTypes = [AppAccessController::class, AppShellController::class])
class AppAccessErrors(
    private val page: AppErrorPage,
    private val errors: SecurityErrors,
) {
    @ExceptionHandler(AppAccessFailure::class)
    fun failure(
        failure: AppAccessFailure,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = write(request, response, failure.status)

    @ExceptionHandler(AppLoginRequired::class)
    fun loginRequired(response: HttpServletResponse) = page.loginRequired(response)

    @ExceptionHandler(BadCredentialsException::class)
    fun invalid(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = write(request, response, 401)

    @ExceptionHandler(DataAccessException::class, TransactionException::class)
    fun unavailable(response: HttpServletResponse) = write(response, 503)

    /** 브라우저 로그인 흐름(SSO 시작·복귀)처럼 늘 화면을 보여 주는 응답입니다. */
    fun write(
        response: HttpServletResponse,
        status: Int,
    ) {
        page.write(response, status)
    }

    /**
     * 화면 대신 데이터를 받는 요청(Accept가 JSON이거나 fetch·XHR의 `Sec-Fetch-Dest: empty`)의 401은 짧은 JSON으로 줍니다(S15P31A406-405).
     * 오류 화면은 폰트를 넣어 400KB가 넘으므로 API 호출마다 내려보내지 않습니다. 템플릿 앱은 이 401을 받으면 다시 로그인합니다.
     */
    fun write(
        request: HttpServletRequest,
        response: HttpServletResponse,
        status: Int,
    ) {
        if (status == 401 && wantsJson(request)) {
            errors.write(response, 401, "ERR-COMMON-02", "로그인이 필요합니다.")
        } else {
            page.write(response, status)
        }
    }

    private fun wantsJson(request: HttpServletRequest) =
        request.getHeader("Sec-Fetch-Dest") == "empty" ||
            request.getHeaders("Accept").toList().any { it.contains("application/json", ignoreCase = true) }
}
