package kr.co.gscode.deployment.manifest

import java.time.OffsetDateTime

/**
 * 배포 정의 저장소의 한 브랜치를 읽고 고칩니다. 경로는 저장소 루트 기준(`apps/oil-stock-3/routing.yaml`)입니다.
 * 호출에 실패하면 ERR-COMMON-07(502)을 던집니다.
 */
interface DeployManifestStore {
    /** 저장소를 쓸 수 있게 설정됐는지입니다. 아니면 배포 정의를 다루지 않습니다. */
    val isEnabled: Boolean

    /** 파일 내용입니다. 없으면 null입니다. */
    fun read(path: String): String?

    /** [commit] 바로 앞(첫 부모 커밋)의 파일 내용입니다. 그때 없었거나 첫 커밋이면 null입니다. 실패한 배포를 되돌릴 때 이전 release를 찾습니다. */
    fun readBefore(
        path: String,
        commit: String,
    ): String?

    /** [commit]이 끝난 뒤의 파일 내용입니다. 그때 없었으면 null입니다. 재시작할 때 지워진 release를 되살립니다. */
    fun readAt(
        path: String,
        commit: String,
    ): String?

    /** 디렉터리 아래의 파일 경로(하위 디렉터리 포함)입니다. 디렉터리가 없으면 빈 목록입니다. */
    fun listFiles(directory: String): List<String>

    /** 여러 파일의 변경을 커밋 하나로 올리고, 새 커밋을 돌려줍니다. */
    fun commit(
        message: String,
        changes: List<FileChange>,
    ): ManifestCommit

    /**
     * 그 경로에 파일을 만든 커밋입니다. 파일이 지워졌어도 이력에서 찾습니다. 한 번도 없었으면 null입니다.
     * 이름 바뀜·복사로 이어진 다른 경로(내용이 비슷한 이전 release 파일)의 커밋은 보지 않습니다.
     */
    fun findCreatingCommit(path: String): ManifestCommit?

    /** 파일을 마지막으로 바꾼 커밋. 중단 설정을 반영하기 전의 Synced 응답을 구별한다. */
    fun findLatestCommit(path: String): ManifestCommit? = null

    /** [ancestor] 커밋이 [descendant] 커밋과 같거나 그 이전 이력에 있는지입니다. */
    fun isAncestor(
        ancestor: String,
        descendant: String,
    ): Boolean
}

/** 파일 하나의 변경입니다. [previous]가 null이면 새로 만들고, [content]가 null이면 지웁니다. */
data class FileChange(
    val path: String,
    val content: String?,
    val previous: String?,
) {
    val isNoop: Boolean
        get() = content == previous
}

data class ManifestCommit(
    val sha: String,
    val committedAt: OffsetDateTime,
)
