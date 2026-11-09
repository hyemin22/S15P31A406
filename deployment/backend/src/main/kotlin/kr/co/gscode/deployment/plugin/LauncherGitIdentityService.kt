package kr.co.gscode.deployment.plugin

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.member.repository.MemberRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class LauncherGitIdentityService(
    private val tickets: LauncherDownloadTickets,
    private val members: MemberRepository,
    private val bundles: PluginBundleService,
) {
    @Transactional(readOnly = true)
    fun resolve(ticket: String): InstallerGitIdentity {
        val member =
            members.findByIdOrNull(tickets.verifyIdentity(ticket, bundles.installer("gscode").sha256))?.takeIf { it.isActive }
                ?: throw BusinessException(ErrorCode.PLUGIN_DOWNLOAD_TICKET_INVALID)
        return InstallerGitIdentity(member.name, member.email)
    }
}

data class InstallerGitIdentity(
    val name: String,
    val email: String,
) {
    override fun toString(): String = "InstallerGitIdentity(redacted)"
}
