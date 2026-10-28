package kr.co.gscode.auth.oidc

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessFailure
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import java.io.Serializable
import java.time.Duration
import java.time.Instant

/** state별 요청을 한 번만 소비하여 다른 탭의 로그인과 앱 복귀 정보를 보존합니다. */
class ConcurrentOidcRequestRepository(
    private val flows: AppLoginFlowRepository,
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private data class Pending(
        val authentication: OAuth2AuthorizationRequest,
        val appState: String?,
        val expiresAt: Instant,
    ) : Serializable

    fun validateStart(request: HttpServletRequest) {
        requireSingle(request, "appState")
        request.getSession(false)?.let { session ->
            synchronized(session) {
                if (entries(request).size >= MAX_PENDING) throw AppAccessFailure(429)
            }
        }
        request.getParameter("appState")?.let { flows.find(it) }
    }

    override fun saveAuthorizationRequest(
        authorizationRequest: OAuth2AuthorizationRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        requireSingle(request, "appState")
        val appState = request.getParameter("appState")?.also { flows.find(it) }
        val session = request.getSession(true)
        synchronized(session) {
            val pending = entries(request)
            if (pending.size >= MAX_PENDING) throw AppAccessFailure(429)
            pending[requireNotNull(authorizationRequest.state)] = Pending(authorizationRequest, appState, Instant.now().plus(TTL))
            session.setAttribute(KEY, pending)
        }
    }

    override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? {
        val state = state(request) ?: return null
        val session = request.getSession(false) ?: return null
        return synchronized(session) { entries(request)[state]?.authentication }
    }

    override fun removeAuthorizationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): OAuth2AuthorizationRequest? {
        val state = state(request) ?: return null
        val session = request.getSession(false) ?: return null
        return synchronized(session) {
            val pending = entries(request)
            val claimed = pending.remove(state) ?: return@synchronized null
            session.setAttribute(KEY, pending)
            claimed.appState?.let { request.setAttribute(APP_STATE, it) }
            claimed.authentication
        }
    }

    private fun state(request: HttpServletRequest): String? =
        request.getParameterValues("state")?.singleOrNull()?.takeIf { request.method == "GET" && it.isNotBlank() }

    private fun requireSingle(
        request: HttpServletRequest,
        name: String,
    ) {
        if ((request.getParameterValues(name)?.size ?: 0) > 1) throw AppAccessFailure(400)
    }

    @Suppress("UNCHECKED_CAST")
    private fun entries(request: HttpServletRequest): MutableMap<String, Pending> =
        (request.getSession(false)?.getAttribute(KEY) as? Map<String, Pending>)
            .orEmpty()
            .filterValues { it.expiresAt.isAfter(Instant.now()) }
            .toMutableMap()

    companion object {
        private val TTL = Duration.ofMinutes(10)
        private const val MAX_PENDING = 8
        private const val KEY = "gscode.oidc.requests"
        const val APP_STATE = "gscode.oidc.app-state"
        const val BROWSER_TOKEN = "gscode.oidc.browser-token"
    }
}
