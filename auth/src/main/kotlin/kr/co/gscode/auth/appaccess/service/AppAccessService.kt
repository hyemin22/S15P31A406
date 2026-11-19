package kr.co.gscode.auth.appaccess.service

import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.auth.appaccess.repository.AppAccessRepository
import kr.co.gscode.auth.appaccess.repository.AppAccessSnapshotRepository
import kr.co.gscode.auth.appaccess.repository.AppLoginFlow
import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.repository.BrowserIdentity
import kr.co.gscode.auth.appaccess.repository.BrowserSessionRepository
import kr.co.gscode.auth.instrumentation.AppInstrumentationTokens
import kr.co.gscode.auth.session.repository.Member
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.stereotype.Service

/** 앱 주소의 플랫폼 머리말(ADR 0024)이 보여 줄 앱 이름·로그인 사용자·주소 종류(확인용 DEV, 공개 PROD)입니다. 토큰·회원 ID는 담지 않습니다. */
data class AppShellProfile(
    val appName: String,
    val memberName: String,
    val role: PlatformRole,
    val environment: AppAccessEnvironment,
)

@Service
class AppAccessService(
    private val policy: AppAccessPolicy,
    private val cache: AccessCacheService,
    private val browsers: BrowserSessionRepository,
    private val sessions: SessionService,
    private val properties: AppAccessProperties,
    private val flows: AppLoginFlowRepository,
    private val instrumentation: AppInstrumentationTokens,
    private val apps: AppAccessRepository,
    private val snapshots: AppAccessSnapshotRepository,
) {
    fun deployed(host: String): AppAddress {
        val address = policy.address(host)
        deployedApp(address)
        return address
    }

    /**
     * 브라우저 요청은 로그인 → 배포 상태 → 권한 순서로 판정합니다(S15P31A406-253). 로그인하지 않은 사용자는
     * 앱이 없거나 멈췄어도 먼저 로그인으로 가고, 404·403은 로그인한 사용자만 봅니다.
     * 앱의 모든 요청이 거치므로 필요한 Redis 값(브라우저 세션, 로그인 세션, 회원 세대, 앱 캐시)을 한 번에 읽고
     * 같은 순서·규칙으로 판정합니다(S15P31A406-598).
     */
    fun authorize(
        host: String,
        token: String?,
    ): AuthorizedAppAccess {
        val address = policy.address(host)
        val snapshot = snapshots.read(token, host, address.domain)
        val identity = snapshot?.identity ?: throw AppAccessFailure(401)
        val member =
            sessions.activeMember(snapshot.session, identity.memberId, snapshot.memberEpoch) ?: throw AppAccessFailure(401)
        val app = (cache.app(address.domain, snapshot.app) ?: throw AppAccessFailure(404)).also { policy.deployed(address, it) }
        policy.authorize(address, app, member.id, member.role, member.department)
        return AuthorizedAppAccess(app.appId, environment(address), identity.memberId)
    }

    fun authorizeService(
        host: String,
        authorization: String?,
        method: String,
        path: String,
        query: String?,
    ) {
        // 서비스 토큰도 미등록·미배포·중지된 앱을 통과시키지 않습니다. 헬스체크·지표 토큰만 재시작 중인 앱을 통과합니다.
        val address = policy.address(host)
        val app = cache.app(address.domain) ?: throw AppAccessFailure(404)
        if (instrumentation.isInstrumentationPath(path)) {
            policy.instrumentable(address, app)
            instrumentation.authorize(authorization, method, path, query)
        } else {
            policy.deployed(address, app)
            instrumentation.authorizeCapture(address, app, authorization, method)
        }
    }

    /** 앱 요청과 같은 판정(배포 상태·로그인 세션·권한)을 통과한 사용자만 이름과 역할을 받습니다. */
    fun shell(
        host: String,
        token: String?,
    ): AppShellProfile {
        val address = policy.address(host)
        val identity = browsers.find(token, host) ?: throw AppAccessFailure(401)
        val (_, member) = authorizeIdentity(address, identity)
        val names = apps.shellNames(address.domain, member.id) ?: throw AppAccessFailure(404)
        return AppShellProfile(names.appName, names.memberName, member.role, environment(address))
    }

    /** 앱 주소의 쿠키가 가리키는 로그인 세션을 끝냅니다. 같은 세션의 플랫폼·다른 앱 쿠키도 다음 요청부터 거부됩니다. */
    fun logout(
        host: String,
        token: String?,
    ) {
        policy.address(host)
        sessions.logoutBrowser(token, host)
    }

    fun central(token: String?): BrowserIdentity? =
        browsers.find(token, properties.authHost)?.takeIf { sessions.isActive(it.sessionId, it.memberId) }

    fun login(
        flow: AppLoginFlow,
        token: String,
    ): String {
        val address = policy.address(flow.host)
        val identity = browsers.find(token, properties.authHost) ?: throw AppAccessFailure(401)
        authorizeIdentity(address, identity)
        val code = flows.bind(flow, identity)
        return "https://" + flow.host + "/_gscode/auth/callback?state=" + flow.id + "&code=" + code
    }

    fun complete(
        id: String,
        code: String,
        flowCookie: String?,
        host: String,
    ): Triple<String, BrowserIdentity, String> {
        val completion = flows.consume(id, code, flowCookie, host)
        val address = policy.address(host)
        authorizeIdentity(address, completion.identity)
        return Triple(browsers.create(completion.identity), completion.identity, completion.path)
    }

    private fun environment(address: AppAddress) = if (address.development) AppAccessEnvironment.DEV else AppAccessEnvironment.PROD

    private fun deployedApp(address: AppAddress): AppAccess =
        (cache.app(address.domain) ?: throw AppAccessFailure(404)).also { policy.deployed(address, it) }

    // 로그인 세션을 먼저 확인하고 그다음 앱의 배포 상태와 권한을 봅니다. 앱 쿠키는 이 판정을 모두 통과해야 발급합니다.
    private fun authorizeIdentity(
        address: AppAddress,
        identity: BrowserIdentity,
    ): Pair<AppAccess, Member> {
        val member = sessions.activeMember(identity.sessionId, identity.memberId) ?: throw AppAccessFailure(401)
        val app = deployedApp(address)
        policy.authorize(address, app, member.id, member.role, member.department)
        return app to member
    }
}
