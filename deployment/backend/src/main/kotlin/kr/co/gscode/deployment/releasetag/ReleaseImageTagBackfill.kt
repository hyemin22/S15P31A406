package kr.co.gscode.deployment.releasetag

import java.sql.Connection
import java.sql.DriverManager
import kotlin.system.exitProcess

/**
 * 이미 공개 승인된(APPROVED) 모든 요청의 산출물에 `release-{공개 요청 ID}` 태그를 소급해 붙입니다(S15P31A406-445, 1회성).
 * 배포 플랫폼이 승인 때 붙이는 것과 같은 코드([EcrReleaseImageTagger], [ApprovedReleases])입니다. Spring을 띄우지 않습니다.
 * 기본은 미리보기로 붙일 태그만 보여 주고, `--yes`를 주면 붙입니다.
 *
 * 배포 플랫폼 이미지로 클러스터 안 임시 Job(`infra/k8s/eks/release-image-tags.sh`)이 실행합니다. 서비스 계정 `gscode-platform`의
 * Pod Identity로 ECR을, 배포 플랫폼과 같은 환경 변수(`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`)로 DB를 읽습니다.
 * ```
 * java -cp /app/app.jar -Dloader.main=kr.co.gscode.deployment.releasetag.ReleaseImageTagBackfillKt \
 *      org.springframework.boot.loader.launch.PropertiesLauncher [--yes]
 * ```
 */
fun main(args: Array<String>) {
    exitProcess(runBackfill(args.toList(), System.getenv(), EcrReleaseImageTagger(), ::connect) { println(it) })
}

/** 종료 코드를 돌려줍니다. 하나라도 실패하면 1입니다. 비밀번호는 출력하지 않습니다. */
fun runBackfill(
    args: List<String>,
    env: Map<String, String>,
    tagger: ReleaseImageTagger,
    connector: (Map<String, String>) -> Connection,
    out: (String) -> Unit,
): Int {
    val unknown = args.filter { it != "--yes" }
    if (unknown.isNotEmpty()) {
        out("알 수 없는 옵션: ${unknown.joinToString(" ")} (사용법: [--yes])")
        return 2
    }
    val apply = "--yes" in args
    val releases =
        try {
            connector(env).use { ApprovedReleases.read(it) }
        } catch (e: Exception) {
            out("승인 요청을 읽지 못했습니다. ${e.javaClass.simpleName}: ${e.message}")
            return 1
        }
    out(if (apply) "공개 승인 이미지에 release- 태그를 붙입니다." else "미리보기입니다. 붙이려면 --yes를 주고 다시 실행합니다.")
    val counts = linkedMapOf<String, Int>()
    releases.forEach { release ->
        val result =
            try {
                tagger.tag(release.publishRequestId, release.imageName, apply).label
            } catch (e: Exception) {
                "실패(${e.javaClass.simpleName}: ${e.message})"
            }
        counts.merge(result.substringBefore('('), 1, Int::plus)
        out(
            "publishRequestId=${release.publishRequestId} projectId=${release.projectId} " +
                "tag=${EcrReleaseImageTagger.tagOf(release.publishRequestId)} image=${release.imageName} → $result",
        )
    }
    out("합계 ${releases.size}건: " + counts.entries.joinToString { "${it.key} ${it.value}" })
    return if (counts.keys.any { it.startsWith("실패") }) 1 else 0
}

private fun connect(env: Map<String, String>): Connection {
    fun required(name: String): String = env[name]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("$name 환경 변수가 없습니다.")
    return DriverManager.getConnection(required("DB_URL"), required("DB_USERNAME"), required("DB_PASSWORD")).apply { isReadOnly = true }
}
