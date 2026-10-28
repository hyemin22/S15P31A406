package kr.co.gscode.deployment.applog

import kr.co.gscode.deployment.deploy.domain.BuildLogMasker

/**
 * 앱 로그를 사람과 AI 도구가 읽기 좋게 줄입니다(LOG-01).
 *
 * - 비밀값을 가립니다. 빌드 로그(DEP-10)와 같은 [BuildLogMasker]를 써서 토큰·비밀번호·키 형식을 `****`로 바꿉니다.
 * - 같은 오류(중요도, 출처, 로거, 메시지, 예외 첫 줄이 같음)를 한 항목으로 묶고 횟수와 처음·마지막 시각을 둡니다.
 *   다시 시작을 되풀이하는 앱(CrashLoop)은 같은 기동 실패가 수십 번 찍히기 때문입니다.
 * - 예외 스택은 예외 줄(`Caused by:` 포함)마다 위치 [FRAMES_PER_CAUSE]줄만 남기고 나머지는 생략 표시로 바꿉니다. 원인은 보통 `Caused by:`에 있습니다.
 */
object AppLogDigest {
    const val MAX_MESSAGE = 1_000
    const val MAX_STACK_TRACE = 4_000
    private const val FRAMES_PER_CAUSE = 5
    private const val MAX_STACK_LINES = 60

    /** 최신순 로그를 가리고 묶어 마지막 시각이 최근인 항목부터 돌려준다. */
    fun entries(lines: List<OpsAppLogLine>): List<AppLogEntryResponse> =
        lines
            .map { line ->
                line.copy(
                    logger = line.logger?.let(BuildLogMasker::mask),
                    message = BuildLogMasker.mask(line.message).take(MAX_MESSAGE),
                    stackTrace = line.stackTrace?.let { compactStackTrace(BuildLogMasker.mask(it)) },
                )
            }.groupBy { listOf(it.level, it.source, it.logger, it.message, it.stackTrace?.lineSequence()?.first()) }
            .values
            .map { group ->
                val latest = group.maxBy { it.at }
                AppLogEntryResponse(
                    level = latest.level,
                    source = latest.source,
                    logger = latest.logger,
                    message = latest.message,
                    stackTrace = latest.stackTrace,
                    count = group.size,
                    firstAt = group.minOf { it.at },
                    lastAt = latest.at,
                )
            }.sortedByDescending { it.lastAt }

    /** 예외 줄마다 위치 몇 줄만 남깁니다. */
    fun compactStackTrace(stackTrace: String): String {
        val kept = mutableListOf<String>()
        var frames = 0
        var skipped = 0

        fun flushSkipped() {
            if (skipped > 0) kept += "\t... ${skipped}줄 생략"
            skipped = 0
        }
        for (line in stackTrace.lines()) {
            val isFrame = line.trimStart().let { it.startsWith("at ") || (it.startsWith("... ") && it.endsWith(" more")) }
            if (!isFrame) {
                flushSkipped()
                frames = 0
                kept += line
            } else if (frames < FRAMES_PER_CAUSE) {
                frames++
                kept += line
            } else {
                skipped++
            }
        }
        flushSkipped()
        val text = kept.take(MAX_STACK_LINES).joinToString("\n")
        return if (kept.size > MAX_STACK_LINES || text.length > MAX_STACK_TRACE) text.take(MAX_STACK_TRACE) + "\n\t... 생략" else text
    }
}
