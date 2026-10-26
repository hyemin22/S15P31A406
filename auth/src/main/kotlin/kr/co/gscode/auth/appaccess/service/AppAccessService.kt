package kr.co.gscode.auth.appaccess.service

import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.repository.BrowserIdentity
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.instrumentation.AppInstrumentationTokens
import kr.co.gscode.auth.session.service.SessionService
import org.springframework.stereotype.Service

@Service
class AppAccessService(
    private val policy: AppAccessPolicy,
    private val cache: AccessCacheService,
    private val browsers: BrowserSessionRepository,
    private val sessions: SessionService,
    private val properties: AppAccessProperties,
    private val flows: AppLoginFlowRepository,
    private val instrumentation: AppInstrumentationTokens,
) {
    fun deployed(host: String): AppAddress {
        val address = policy.address(host)
        deployedApp(address)
        return address
    }

    fun authorize(
        host: String,
        token: String?,
    ): AuthorizedAppAccess {
        val address = policy.address(host)
        val app = deployedApp(address)
        val identity = browsers.find(token, host) ?: throw AppAccessFailure(401)
        authorizeIdentity(address, app, identity)
        return AuthorizedAppAccess(
            app.appId,
            if (address.development) AppAccessEnvironment.DEV else AppAccessEnvironment.PROD,
            identity.memberId,
        )
    }

    fun authorizeService(
        host: String,
        authorization: String?,
        method: String,
        path: String,
        query: String?,
    ) {
        // 서비스 토큰도 미등록·미배포·중지된 앱을 통과시키지 않습니다.
        deployed(host)
        instrumentation.authorize(authorization, method, path, query)
    }

    fun central(token: String?): BrowserIdentity? =
        browsers.find(token, properties.authHost)?.takeIf { sessions.isActive(it.sessionId, it.memberId) }

    fun login(
        state: String,
        token: String,
    ): String {
        val flow = flows.find(state)
        val address = policy.address(flow.host)
        val app = deployedApp(address)
        val identity = browsers.find(token, properties.authHost) ?: throw AppAccessFailure(401)
        authorizeIdentity(address, app, identity)
        val code = flows.bind(state, identity)
        return "https://" + flow.host + "/_gscode/auth/callback?state=" + state + "&code=" + code
    }

    fun complete(
        state: String,
        code: String,
        verifier: String,
        host: String,
    ): Triple<String, BrowserIdentity, String> {
        val completion = flows.consume(state, code, verifier, host)
        val address = policy.address(host)
        authorizeIdentity(address, deployedApp(address), completion.identity)
        return Triple(browsers.create(completion.identity), completion.identity, completion.flow.path)
    }

    private fun deployedApp(address: AppAddress): AppAccess =
        (cache.app(address.domain) ?: throw AppAccessFailure(404)).also { policy.deployed(address, it) }

    private fun authorizeIdentity(
        address: AppAddress,
        app: AppAccess,
        identity: BrowserIdentity,
    ) {
        val member = sessions.activeMember(identity.sessionId, identity.memberId) ?: throw AppAccessFailure(401)
        policy.authorize(address, app, member.id, member.role)
    }
}
