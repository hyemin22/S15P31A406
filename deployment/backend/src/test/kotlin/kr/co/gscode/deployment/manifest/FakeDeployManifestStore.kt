package kr.co.gscode.deployment.manifest

import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 테스트용 배포 정의 저장소입니다. 브랜치 하나의 파일과 커밋 이력을 메모리에 둡니다. 커밋은 한 줄로 이어지므로, 앞선 커밋은 뒤 커밋의 조상입니다.
 * 기본은 꺼져 있어(설정 없음) 배포 정의를 다루지 않는 기존 흐름을 그대로 확인합니다. [enabled]를 켜면 커밋합니다.
 */
class FakeDeployManifestStore : DeployManifestStore {
    var enabled = false

    /** 켜면 커밋할 때 ERR-COMMON-07을 던집니다(GitLab 장애). */
    var failOnCommit = false

    var now: OffsetDateTime = OffsetDateTime.parse("2026-10-21T10:00:00+09:00")

    val files = ConcurrentHashMap<String, String>()
    val commits = CopyOnWriteArrayList<RecordedCommit>()

    fun reset() {
        enabled = false
        failOnCommit = false
        files.clear()
        commits.clear()
    }

    val head: String?
        get() = commits.lastOrNull()?.commit?.sha

    override val isEnabled: Boolean
        get() = enabled

    override fun read(path: String): String? = files[path]

    override fun readBefore(
        path: String,
        commit: String,
    ): String? = commits.firstOrNull { it.commit.sha == commit }?.before?.get(path)

    override fun readAt(
        path: String,
        commit: String,
    ): String? {
        val index = commits.indexOfFirst { it.commit.sha == commit }
        if (index < 0) return null
        // 다음 커밋 전의 파일이 이 커밋 뒤의 파일입니다. 마지막 커밋이면 지금 파일입니다.
        return if (index + 1 < commits.size) commits[index + 1].before[path] else files[path]
    }

    override fun listFiles(directory: String): List<String> = files.keys.filter { it.startsWith("$directory/") }.sorted()

    override fun commit(
        message: String,
        changes: List<FileChange>,
    ): ManifestCommit {
        if (failOnCommit) throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        val applied = changes.filterNot { it.isNoop }
        check(applied.isNotEmpty()) { "커밋할 변경이 없습니다." }
        val before = files.toMap()
        applied.forEach { change ->
            check(files[change.path] == change.previous) { "다른 커밋이 먼저 파일을 바꿨습니다: ${change.path}" }
            if (change.content == null) files.remove(change.path) else files[change.path] = change.content
        }
        val commit = ManifestCommit("commit-${commits.size + 1}", now)
        commits.add(RecordedCommit(commit, message, applied.map { it.path }.toSet(), before))
        return commit
    }

    override fun findCreatingCommit(path: String): ManifestCommit? = commits.firstOrNull { path in it.paths }?.commit

    override fun findLatestCommit(path: String): ManifestCommit? = commits.lastOrNull { path in it.paths }?.commit

    override fun isAncestor(
        ancestor: String,
        descendant: String,
    ): Boolean {
        val shas = commits.map { it.commit.sha }
        val a = shas.indexOf(ancestor)
        val d = shas.indexOf(descendant)
        return a >= 0 && d >= 0 && a <= d
    }

    data class RecordedCommit(
        val commit: ManifestCommit,
        val message: String,
        val paths: Set<String>,
        /** 이 커밋 전의 파일입니다. */
        val before: Map<String, String> = emptyMap(),
    )
}

@TestConfiguration(proxyBeanMethods = false)
class FakeDeployManifestConfiguration {
    @Bean
    @Primary
    fun fakeDeployManifestStore(): FakeDeployManifestStore = FakeDeployManifestStore()
}
