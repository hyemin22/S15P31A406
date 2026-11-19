package kr.co.gscode.auth.oidc

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import kr.co.gscode.auth.loginstate.LoginStateCodec
import kr.co.gscode.auth.loginstate.LoginStateType
import org.springframework.http.ResponseCookie
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * state별 로그인 진행 정보(PKCE 검증값, nonce, appState)를 서버에 두지 않고 JWE 쿠키 `__Host-gscode_oidc_<state>`에 담습니다(ADR 0060).
 * 시작과 콜백이 다른 인증 서버 pod로 가도 로그인이 이어지고, 로그인 전 요청은 서버에 아무것도 쌓지 않습니다.
 * 탭마다 쿠키가 따로라 다른 탭의 로그인과 앱 복귀 정보를 보존하며, 콜백에서 그 탭의 쿠키만 지웁니다.
 */
class ConcurrentOidcRequestRepository(
    private val flows: AppLoginFlowRepository,
    private val registrations: ClientRegistrationRepository,
    private val codec: LoginStateCodec,
    private val clock: Clock,
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    fun validateStart(request: HttpServletRequest) {
        requireSingle(request, "appState")
        if (pendingCount(request) >= MAX_PENDING) throw AppAccessFailure(429)
        request.getParameter("appState")?.let { flows.find(it) }
    }

    override fun saveAuthorizationRequest(
        authorizationRequest: OAuth2AuthorizationRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        requireSingle(request, "appState")
        if (pendingCount(request) >= MAX_PENDING) throw AppAccessFailure(429)
        val appFlow = request.getParameter("appState")?.let { flows.find(it) }
        val state = requireNotNull(authorizationRequest.state)
        require(STATE.matches(state)) { "로그인 state 형식이 올바르지 않습니다." }
        val registrationId = requireNotNull(authorizationRequest.getAttribute<String>(OAuth2ParameterNames.REGISTRATION_ID))
        val registration = requireNotNull(registrations.findByRegistrationId(registrationId))
        val values =
            buildMap {
                put(STATE_CLAIM, state)
                put(REGISTRATION_CLAIM, registrationId)
                put(VERIFIER_CLAIM, requireNotNull(authorizationRequest.getAttribute<String>(PkceParameterNames.CODE_VERIFIER)))
                put(NONCE_CLAIM, requireNotNull(authorizationRequest.getAttribute<String>(OidcParameterNames.NONCE)))
                // 등록 정보의 Redirect URI가 템플릿이라 요청마다 달라질 때만 담습니다. 보통은 등록 정보에서 다시 만듭니다.
                val redirectUri = requireNotNull(authorizationRequest.redirectUri)
                if (redirectUri != registration.redirectUri) put(REDIRECT_CLAIM, redirectUri)
                // 앱 로그인 state(JWE)를 통째로 넣지 않고 연 값만 담아 쿠키를 작게 둡니다.
                appFlow?.let {
                    put(APP_FLOW_ID_CLAIM, it.id)
                    put(APP_FLOW_HOST_CLAIM, it.host)
                    put(APP_FLOW_EXPIRY_CLAIM, it.expiresAt.epochSecond.toString())
                }
            }
        write(response, COOKIE_PREFIX + state, codec.seal(LoginStateType.OIDC_REQUEST, values, TTL), TTL)
        browserId(request) ?: write(response, BROWSER_COOKIE, LoginStateCodec.randomToken(), TTL)
    }

    override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? = pending(request)?.authorization

    override fun removeAuthorizationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): OAuth2AuthorizationRequest? {
        val state = state(request) ?: return null
        // 성공·실패와 관계없이 콜백을 받은 그 탭의 쿠키만 지웁니다. 같은 쿠키의 재사용은 성공 처리에서 한 번 더 막습니다.
        if (request.cookies.orEmpty().any { it.name == COOKIE_PREFIX + state }) write(response, COOKIE_PREFIX + state, "", Duration.ZERO)
        val claimed = pending(request) ?: return null
        request.setAttribute(LOGIN_STATE, claimed)
        claimed.appFlow?.let { request.setAttribute(APP_FLOW, it) }
        return claimed.authorization
    }

    /** 같은 브라우저의 여러 탭이 함께 로그인할 때 브라우저 토큰을 나눠 쓰는 식별자입니다. 쿠키가 없거나 형식이 다르면 null입니다. */
    fun browserId(request: HttpServletRequest): String? =
        request.cookies
            .orEmpty()
            .filter { it.name == BROWSER_COOKIE }
            .singleOrNull()
            ?.value
            ?.takeIf { STATE.matches(it) }

    private fun pending(request: HttpServletRequest): PendingLogin? {
        val state = state(request) ?: return null
        val cookies = request.cookies.orEmpty().filter { it.name == COOKIE_PREFIX + state }
        if (cookies.size > 1) throw BadCredentialsException("중복 로그인 진행 쿠키입니다.")
        val opened = codec.open(LoginStateType.OIDC_REQUEST, cookies.singleOrNull()?.value) ?: return null
        val values = opened.values
        // 쿠키 이름은 암호화되지 않으므로 JWE 안의 state가 콜백 주소의 state와 같아야 합니다.
        if (values[STATE_CLAIM] != state) return null
        val registration = values[REGISTRATION_CLAIM]?.let(registrations::findByRegistrationId) ?: return null
        val verifier = values[VERIFIER_CLAIM] ?: return null
        val nonce = values[NONCE_CLAIM] ?: return null
        val redirectUri = values[REDIRECT_CLAIM] ?: registration.redirectUri ?: return null
        val authorization =
            OAuth2AuthorizationRequest
                .authorizationCode()
                .authorizationUri(registration.providerDetails.authorizationUri ?: return null)
                .clientId(registration.clientId)
                .redirectUri(redirectUri)
                .scopes(registration.scopes)
                .state(state)
                .additionalParameters(
                    mapOf(
                        PkceParameterNames.CODE_CHALLENGE to LoginStateCodec.s256(verifier),
                        PkceParameterNames.CODE_CHALLENGE_METHOD to "S256",
                        OidcParameterNames.NONCE to LoginStateCodec.s256(nonce),
                    ),
                ).attributes(
                    mapOf(
                        OAuth2ParameterNames.REGISTRATION_ID to registration.registrationId,
                        PkceParameterNames.CODE_VERIFIER to verifier,
                        OidcParameterNames.NONCE to nonce,
                    ),
                ).build()
        val appFlow =
            values[APP_FLOW_ID_CLAIM]?.let { id ->
                AppLoginFlow(
                    id,
                    values[APP_FLOW_HOST_CLAIM] ?: return null,
                    Instant.ofEpochSecond(values[APP_FLOW_EXPIRY_CLAIM]?.toLongOrNull() ?: return null),
                )
            }
        return PendingLogin(state, authorization, appFlow, Duration.between(clock.instant(), opened.expiresAt))
    }

    private fun pendingCount(request: HttpServletRequest): Int =
        request.cookies.orEmpty().count { it.name.startsWith(COOKIE_PREFIX) && STATE.matches(it.name.removePrefix(COOKIE_PREFIX)) }

    private fun state(request: HttpServletRequest): String? =
        request.getParameterValues("state")?.singleOrNull()?.takeIf { request.method == "GET" && STATE.matches(it) }

    private fun requireSingle(
        request: HttpServletRequest,
        name: String,
    ) {
        if ((request.getParameterValues(name)?.size ?: 0) > 1) throw AppAccessFailure(400)
    }

    private fun write(
        response: HttpServletResponse,
        name: String,
        value: String,
        age: Duration,
    ) {
        // __Host-: Secure, Path=/, Domain 없음이라 다른 사이트·형제 도메인이 심거나 덮어쓸 수 없습니다(login CSRF 방지).
        // Entra 콜백은 다른 사이트에서 오는 GET 이동(response_mode=query)이라 SameSite=Lax로 전송됩니다.
        response.addHeader(
            "Set-Cookie",
            ResponseCookie
                .from(name, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(age)
                .build()
                .toString(),
        )
    }

    /** 콜백에서 연 로그인 진행 정보입니다. [remaining]은 쿠키가 만료되기까지 남은 시간입니다. */
    data class PendingLogin(
        val state: String,
        val authorization: OAuth2AuthorizationRequest,
        val appFlow: AppLoginFlow?,
        val remaining: Duration,
    )

    companion object {
        val TTL: Duration = Duration.ofMinutes(10)

        /**
         * 브라우저당 동시에 진행할 수 있는 로그인 수. 쿠키 하나가 약 0.55KB(이름 포함)라 8개면 Entra 콜백 요청(긴 인가 코드 포함)이
         * Tomcat 요청 헤더 기본 한도(8KB)를 넘을 수 있어 4개로 줄였습니다. OidcBrowserFlowTests가 크기를 확인합니다.
         */
        const val MAX_PENDING = 4
        const val COOKIE_PREFIX = "__Host-gscode_oidc_"
        const val BROWSER_COOKIE = "__Host-gscode_login_browser"
        const val APP_FLOW = "gscode.oidc.app-flow"
        const val LOGIN_STATE = "gscode.oidc.login-state"

        /** state와 브라우저 식별자는 32바이트 난수의 base64url(43자)입니다. 쿠키 이름에 그대로 씁니다. */
        val STATE = Regex("[A-Za-z0-9_-]{43}")
        private const val STATE_CLAIM = "st"
        private const val REGISTRATION_CLAIM = "rid"
        private const val VERIFIER_CLAIM = "cv"
        private const val NONCE_CLAIM = "n"
        private const val REDIRECT_CLAIM = "ru"
        private const val APP_FLOW_ID_CLAIM = "ai"
        private const val APP_FLOW_HOST_CLAIM = "ah"
        private const val APP_FLOW_EXPIRY_CLAIM = "ae"
    }
}
