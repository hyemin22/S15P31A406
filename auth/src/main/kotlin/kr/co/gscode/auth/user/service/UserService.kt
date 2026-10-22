package kr.co.gscode.auth.user.service

import kr.co.gscode.auth.accesscache.service.AccessCacheService
import kr.co.gscode.auth.mcp.McpConnectionService
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.user.dto.UserPage
import kr.co.gscode.auth.user.dto.UserResponse
import kr.co.gscode.auth.user.repository.UserRepository
import kr.co.gscode.common.auth.PlatformRole
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@PreAuthorize("@platformAuthorization.isAdmin(authentication)")
class UserService(
    private val users: UserRepository,
    private val sessions: SessionService,
    private val mcpConnections: McpConnectionService,
    private val cache: AccessCacheService,
) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(
        keyword: String,
        role: PlatformRole?,
        page: Int,
        size: Int,
    ): UserPage {
        if (page < 1) throw UserException(400, "ERR-COMMON-01", "page는 1 이상이어야 합니다.", "page")
        if (size !in 1..100) throw UserException(400, "ERR-COMMON-01", "size는 1~100이어야 합니다.", "size")
        if (keyword.length > 100) throw UserException(400, "ERR-COMMON-01", "검색어는 100자 이하여야 합니다.", "keyword")
        val query = keyword.trim()
        return UserPage(users.search(query, role, page, size), page, users.count(query, role))
    }

    fun detail(userId: Long): UserResponse = users.find(userId) ?: throw UserException(404, "ERR-USER-01", "사용자를 찾을 수 없습니다.")

    @Transactional(timeout = 10)
    fun changeRole(
        actorId: Long,
        sessionId: UUID,
        userId: Long,
        role: PlatformRole,
    ): UserResponse {
        users.lockRoleChanges()
        // 보안 필터를 통과한 뒤 다른 관리자가 호출자의 권한을 회수했을 수 있습니다.
        val actor = users.find(actorId)
        if (actor?.role != PlatformRole.ADMIN || !sessions.isActiveFresh(sessionId, actorId)) {
            throw UserException(401, "ERR-AUTH-03", "로그인 상태가 변경되었습니다. 다시 로그인해 주세요.")
        }
        if (actorId == userId) throw UserException(403, "ERR-USER-04", "자신의 역할은 변경할 수 없습니다.")
        val target = detail(userId)
        if (target.role == role) return target
        if (target.role == PlatformRole.ADMIN && target.status == "ACTIVE" && users.activeAdminCount() <= 1) {
            throw UserException(409, "ERR-USER-05", "마지막 관리자의 역할은 변경할 수 없습니다.")
        }
        users.changeRole(target.userId, role)
        sessions.revokeMember(userId)
        // AI 도구(MCP) 연결도 끊어 다음 토큰부터 새 역할로 다시 동의받게 합니다(ADR 0020).
        mcpConnections.disconnectAll(userId)
        cache.invalidateMembersAfterCommit()
        return detail(userId)
    }
}
