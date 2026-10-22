package kr.co.gscode.auth.saml

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import org.springframework.security.saml2.provider.service.authentication.AbstractSaml2AuthenticationRequest
import org.springframework.security.saml2.provider.service.web.HttpSessionSaml2AuthenticationRequestRepository
import java.io.Serializable
import java.time.Duration
import java.time.Instant

/** RelayState마다 요청을 보관해 다른 탭의 인증 요청을 덮어쓰지 않습니다. */
class ConcurrentSamlRequestRepository(
    private val flows: AppLoginFlowRepository,
) : HttpSessionSaml2AuthenticationRequestRepository() {
    private data class Pending(
        val authentication: AbstractSaml2AuthenticationRequest,
        val appState: String?,
        val expiresAt: Instant,
    ) : Serializable

    fun validateStart(request: HttpServletRequest) {
        val session = request.getSession(false)
        if (session != null) {
            synchronized(session) {
                if (entries(request).size >= 8) {
                    throw kr.co.gscode.auth.appaccess.service
                        .AppAccessFailure(429)
                }
            }
        }
        request.getParameter("appState")?.let { flows.find(it) }
    }

    override fun saveAuthenticationRequest(
        authenticationRequest: AbstractSaml2AuthenticationRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val appState = request.getParameter("appState")?.also { flows.find(it) }
        val session = request.getSession(true)
        synchronized(session) {
            val entries = entries(request)
            if (entries.size >= 8) {
                throw kr.co.gscode.auth.appaccess.service
                    .AppAccessFailure(429)
            }
            entries[requireNotNull(authenticationRequest.relayState)] =
                Pending(authenticationRequest, appState, Instant.now().plus(PENDING_TTL))
            session.setAttribute(KEY, entries)
        }
    }

    /** 서명 검증 전에 한 요청만 선점합니다. 위조 응답도 해당 요청만 소모하고 다른 탭은 보존합니다. */
    fun claim(request: HttpServletRequest): AbstractSaml2AuthenticationRequest? {
        val session = request.getSession(false) ?: return null
        return synchronized(session) {
            val authentication = loadAuthenticationRequest(request) ?: return@synchronized null
            val entries = entries(request)
            val pending = entries.remove(authentication.relayState) ?: return@synchronized null
            session.setAttribute(KEY, entries)
            request.setAttribute(CLAIMED, pending)
            authentication
        }
    }

    override fun loadAuthenticationRequest(request: HttpServletRequest): AbstractSaml2AuthenticationRequest? {
        (request.getAttribute(CLAIMED) as? Pending)?.let { return it.authentication }
        val session = request.getSession(false) ?: return null
        return synchronized(session) {
            val entries = entries(request)
            val pending =
                request.getParameter("RelayState")?.let { entries[it] }
                    ?: if (request.getParameter("RelayState") == null) entries.values.singleOrNull() else null
            pending?.appState?.let { request.setAttribute(APP_STATE, it) }
            pending?.authentication
        }
    }

    override fun removeAuthenticationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): AbstractSaml2AuthenticationRequest? {
        (request.getAttribute(CLAIMED) as? Pending)?.let { return it.authentication }
        val session = request.getSession(false) ?: return null
        return synchronized(session) {
            val authentication = loadAuthenticationRequest(request) ?: return@synchronized null
            val entries = entries(request)
            entries.remove(authentication.relayState)
            session.setAttribute(KEY, entries)
            authentication
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun entries(request: HttpServletRequest): MutableMap<String, Pending> {
        val entries = (request.getSession(false)?.getAttribute(KEY) as? Map<String, Pending>).orEmpty().toMutableMap()
        entries.entries.removeIf { !it.value.expiresAt.isAfter(Instant.now()) }
        return entries
    }

    companion object {
        /** ForceAuthn으로 Azure에서 암호·MFA를 다시 입력하는 시간까지 기다립니다. HTTP 세션 타임아웃(10분)과 맞춥니다. */
        private val PENDING_TTL: Duration = Duration.ofMinutes(10)
        private const val KEY = "gscode.saml.requests"
        private const val CLAIMED = "gscode.saml.claimed"
        const val APP_STATE = "gscode.saml.app-state"
        const val BROWSER_TOKEN = "gscode.saml.browser-token"
    }
}
