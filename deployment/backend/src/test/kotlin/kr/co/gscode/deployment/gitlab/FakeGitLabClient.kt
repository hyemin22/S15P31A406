package kr.co.gscode.deployment.gitlab

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** 통합 테스트용 GitLab입니다. 저장소와 브랜치를 메모리에 두고, Fork·초대·브랜치 보호·이름 변경·삭제 요청을 기록합니다. */
class FakeGitLabClient : GitLabClient {
    private val projects = ConcurrentHashMap<String, GitLabProject>()
    private val branches = ConcurrentHashMap<String, List<GitLabBranch>>()

    /** 저장소 경로(소문자)별 이름입니다. GitLab처럼 같은 네임스페이스 안에서 이름도 유일해야 합니다. */
    private val names = ConcurrentHashMap<String, String>()
    private val nextId = AtomicLong(1000)
    val forkRequests = CopyOnWriteArrayList<ForkRequest>()
    val invitations = CopyOnWriteArrayList<Invitation>()
    val protections = CopyOnWriteArrayList<Protection>()
    val renames = CopyOnWriteArrayList<Pair<String, String>>()
    val deleted = CopyOnWriteArrayList<String>()

    /** 커밋 비교(compare) 결과입니다. 넣어 두지 않은 비교는 커밋을 찾지 못한 것(null)으로 봅니다. */
    val comparisons = ConcurrentHashMap<Comparison, List<GitLabCommit>>()

    /** 켜면 회원 초대가 실패합니다(ERR-COMMON-07). */
    @Volatile
    var failOnInvite = false

    /** 켜면 저장소 삭제가 실패합니다(ERR-COMMON-07). */
    @Volatile
    var failOnDelete = false

    /** 켜면 커밋 비교가 실패합니다(ERR-COMMON-07). */
    @Volatile
    var failOnCompare = false

    /** 0보다 크면 Fork가 그 횟수만큼 이름·경로가 겹친 것처럼 실패합니다(ERR-REPO-04). */
    @Volatile
    var forkConflicts = 0

    /** 저장소 파일입니다. 키는 `<저장소 경로>:<파일 경로>`이고 ref는 보지 않습니다. */
    val files = ConcurrentHashMap<String, String>()

    fun reset() {
        projects.clear()
        branches.clear()
        names.clear()
        forkRequests.clear()
        invitations.clear()
        protections.clear()
        renames.clear()
        deleted.clear()
        comparisons.clear()
        files.clear()
        failOnInvite = false
        failOnDelete = false
        failOnCompare = false
        forkConflicts = 0
    }

    fun exists(path: String): Boolean = projects.containsKey(path.lowercase())

    /** 저장소를 둡니다. [name]을 주지 않으면 경로의 마지막 부분을 이름으로 씁니다. */
    fun addProject(
        path: String,
        branches: List<GitLabBranch> = emptyList(),
        name: String = path.substringAfterLast('/'),
    ): GitLabProject {
        val project =
            GitLabProject(
                id = nextId.incrementAndGet(),
                pathWithNamespace = path,
                defaultBranch = branches.firstOrNull { it.isDefault }?.name ?: "main",
                webUrl = "https://gitlab.example.com/$path",
                httpUrlToRepo = "https://gitlab.example.com/$path.git",
            )
        projects[path.lowercase()] = project
        names[path.lowercase()] = name
        this.branches[path.lowercase()] = branches
        return project
    }

    override fun findProject(path: String): GitLabProject? = projects[path.lowercase()]

    override fun forkProject(
        sourceProjectId: Long,
        name: String,
        path: String,
        namespacePath: String?,
        description: String?,
    ): GitLabProject {
        check(projects.values.any { it.id == sourceProjectId }) { "Fork할 저장소가 없습니다: $sourceProjectId" }
        val namespace = namespacePath ?: TOKEN_OWNER_NAMESPACE
        val target = "$namespace/$path"
        val nameTaken = names.any { (other, otherName) -> other.substringBeforeLast('/') == namespace.lowercase() && otherName == name }
        if (forkConflicts > 0 || projects.containsKey(target.lowercase()) || nameTaken) {
            if (forkConflicts > 0) forkConflicts--
            throw BusinessException(ErrorCode.REPO_PATH_DUPLICATED)
        }
        forkRequests.add(ForkRequest(sourceProjectId, name, path, namespacePath, description))
        return addProject(target, name = name)
    }

    override fun inviteMember(
        projectPath: String,
        email: String,
        accessLevel: GitLabAccessLevel,
    ) {
        if (failOnInvite) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        check(exists(projectPath)) { "초대할 저장소가 없습니다: $projectPath" }
        invitations.add(Invitation(projectPath, email, accessLevel))
    }

    override fun protectBranch(
        projectPath: String,
        branch: String,
        pushLevel: GitLabAccessLevel,
    ) {
        check(exists(projectPath)) { "보호할 저장소가 없습니다: $projectPath" }
        protections.add(Protection(projectPath, branch, pushLevel))
    }

    override fun renameProject(
        projectPath: String,
        name: String,
    ) {
        check(exists(projectPath)) { "이름을 바꿀 저장소가 없습니다: $projectPath" }
        renames.add(projectPath to name)
    }

    override fun deleteProject(projectPath: String) {
        if (failOnDelete) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        projects.remove(projectPath.lowercase())
        names.remove(projectPath.lowercase())
        branches.remove(projectPath.lowercase())
        deleted.add(projectPath)
    }

    override fun listBranches(projectPath: String): List<GitLabBranch>? =
        if (projects.containsKey(projectPath.lowercase())) branches[projectPath.lowercase()].orEmpty() else null

    /** 브랜치 이름이나 브랜치 최근 커밋의 SHA(전체 또는 앞부분)로 찾습니다. */
    override fun findCommit(
        projectPath: String,
        ref: String,
    ): GitLabCommit? {
        val commits = listBranches(projectPath) ?: return null
        return commits.firstOrNull { it.name == ref }?.commit
            ?: commits.map { it.commit }.firstOrNull { ref.length >= MIN_SHA_LENGTH && it.id.startsWith(ref) }
    }

    override fun readFile(
        projectPath: String,
        ref: String,
        path: String,
    ): String? = if (exists(projectPath)) files["${projectPath.lowercase()}:$path"] else null

    /** [projectPath] 저장소에 파일을 둡니다. */
    fun putFile(
        projectPath: String,
        path: String,
        content: String,
    ) {
        files["${projectPath.lowercase()}:$path"] = content
    }

    override fun compareCommits(
        projectPath: String,
        from: String,
        to: String,
        fromProjectId: Long?,
    ): List<GitLabCommit>? {
        if (failOnCompare) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        return if (exists(projectPath)) comparisons[Comparison(projectPath, from, to, fromProjectId)] else null
    }

    data class Comparison(
        val projectPath: String,
        val from: String,
        val to: String,
        val fromProjectId: Long? = null,
    )

    data class Invitation(
        val projectPath: String,
        val email: String,
        val accessLevel: GitLabAccessLevel,
    )

    data class Protection(
        val projectPath: String,
        val branch: String,
        val pushLevel: GitLabAccessLevel,
    )

    data class ForkRequest(
        val sourceProjectId: Long,
        val name: String,
        val path: String,
        val namespacePath: String?,
        val description: String?,
    )

    companion object {
        const val TOKEN_OWNER_NAMESPACE = "platform-bot"

        /** 앱 DB 마이그레이션 전용 실행을 지원하는 표준 템플릿의 `gscode.yaml`입니다(S15P31A406-345·390). */
        const val MANIFEST_WITH_MIGRATE_ONLY = "type: fullstack\ncapabilities: [app-db-migrate-only]\n"
        private const val MIN_SHA_LENGTH = 7

        fun branch(
            name: String,
            committedAt: String,
            isDefault: Boolean = false,
        ) = GitLabBranch(
            name = name,
            isDefault = isDefault,
            isProtected = isDefault,
            commit =
                GitLabCommit(
                    id = "$name-0123456789abcdef",
                    shortId = "$name-0123",
                    title = "$name 최근 커밋",
                    authorName = "개발자",
                    committedDate = OffsetDateTime.parse(committedAt),
                ),
        )
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FakeGitLabConfiguration {
    @Bean
    @Primary
    fun fakeGitLabClient(): FakeGitLabClient = FakeGitLabClient()
}
