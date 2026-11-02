package kr.co.gscode.auth.appaccess.service

import kr.co.gscode.auth.appaccess.config.AppAccessProperties
import kr.co.gscode.auth.appaccess.repository.AppAccess
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.stereotype.Component
import java.net.URI

data class AppAddress(
    val host: String,
    val domain: String,
    val development: Boolean,
)

@Component
class AppAccessPolicy(
    private val properties: AppAccessProperties,
) {
    fun address(host: String?): AppAddress {
        if (host == null || host.length > 253 || host != host.lowercase() || host.endsWith('.')) throw AppAccessFailure(404)
        val suffix = "." + properties.baseDomain
        if (!host.endsWith(suffix)) throw AppAccessFailure(404)
        val label = host.removeSuffix(suffix)
        val development = label.endsWith(".dev")
        val domain = if (development) label.removeSuffix(".dev") else label
        if (!domain.matches(Regex("[a-z][a-z0-9-]{1,28}[a-z0-9]")) ||
            domain in setOf("auth", "admin", "www", "api", "mcp", "dev")
        ) {
            throw AppAccessFailure(404)
        }
        return AppAddress(host, domain, development)
    }

    fun deployed(
        address: AppAddress,
        app: AppAccess,
    ) {
        // 중지 중인 앱은 중지된 앱처럼 닫습니다. 중지 절차가 백업하는 동안 쓰기가 들어오지 않게 합니다.
        // 중지를 마친 앱은 담당자가 고쳐 확인용 배포를 할 수 있으므로 확인용 주소만 엽니다. 공개 주소는 닫힌 채입니다(S15P31A406-399).
        val visible =
            !app.stopping &&
                if (address.development) {
                    (app.status in setOf("DEVELOPING", "OPERATING") || (app.status == "STOPPED" && !app.inOperation && !app.starting)) &&
                        !app.developmentImage.isNullOrBlank()
                } else {
                    app.status == "OPERATING" && !app.publicImage.isNullOrBlank()
                }
        if (!visible) throw AppAccessFailure(404)
    }

    /**
     * 헬스체크·지표 서비스 토큰이 앱 주소를 부를 수 있는지 판정합니다. 운영 관리가 재시작하는 동안에는 상태가 아직 `STOPPED`여도
     * 그 주소의 산출물이 있으면 엽니다. 작업이 앱의 기동을 확인해야 하기 때문입니다(운영 관리 기능 명세 9.3.10).
     * 사용자 요청은 [deployed]로 판정하므로 작업이 끝나 상태가 바뀔 때까지 닫혀 있습니다.
     */
    fun instrumentable(
        address: AppAddress,
        app: AppAccess,
    ) {
        val image = if (address.development) app.developmentImage else app.publicImage
        if (app.starting && !image.isNullOrBlank()) return
        deployed(address, app)
    }

    /**
     * 배포 상태를 확인한 뒤 권한을 봅니다. 승인자·관리자와 앱 담당 현업자는 두 주소 모두 엽니다. 그 밖의 사용자는 확인용(dev) 주소를 열 수 없고,
     * 운영 주소는 앱의 공개 범위([AppAccess.accessScope])가 사내 전체이거나, 회원의 부서나 회원 ID가 범위에 있을 때만 엽니다(S15P31A406-418).
     */
    fun authorize(
        address: AppAddress,
        app: AppAccess,
        memberId: Long,
        role: PlatformRole,
        department: String?,
    ) {
        deployed(address, app)
        if (role in setOf(PlatformRole.REVIEWER, PlatformRole.ADMIN) || app.ownerId == memberId) return
        val scope = app.accessScope
        val allowed =
            !address.development &&
                (scope.companyWide || (department != null && department in scope.departments) || memberId in scope.memberIds)
        if (!allowed) throw AppAccessFailure(403)
    }

    fun returnPath(path: String): String {
        if (path.length > 4096 ||
            !path.startsWith('/') ||
            path.startsWith("//") ||
            path.any { it.isISOControl() || it == '\\' } ||
            Regex("%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)", RegexOption.IGNORE_CASE).containsMatchIn(path)
        ) {
            throw AppAccessFailure(400)
        }
        val uri =
            try {
                URI(path)
            } catch (_: java.net.URISyntaxException) {
                throw AppAccessFailure(400)
            }
        if (uri.isAbsolute ||
            uri.rawAuthority != null ||
            uri.rawFragment != null ||
            uri.rawPath.startsWith("/_gscode/")
        ) {
            throw AppAccessFailure(400)
        }
        return path
    }
}

class AppAccessFailure(
    val status: Int,
) : RuntimeException()
