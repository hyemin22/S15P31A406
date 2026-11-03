package kr.co.gscode.common.rules

/** 규칙 파일 묶음의 검증입니다. 업로드 도구와 읽는 쪽(배포 플랫폼, 운영 관리)이 같은 규칙으로 검증합니다. */
object RuleFiles {
    const val MAX_FILES = 100
    const val MAX_FILE_BYTES = 65_536
    val FILE_PATH = Regex("(common|frontend|backend)/G-\\d{2}\\.md")

    private val parser = RuleFileParser()

    /**
     * 파일을 검증하고 규칙을 ID 순서로 돌려줍니다. 경로 형식, 크기, 머리말·절, 파일 이름과 ID, ID 중복을 봅니다.
     *
     * @throws RuleFormatException 하나라도 틀렸을 때. 메시지 앞에 문제가 된 파일 경로를 붙입니다.
     */
    fun validate(files: List<RuleFile>): List<RuleResponse> {
        if (files.size !in 1..MAX_FILES) throw RuleFormatException("규칙 파일은 1개 이상 ${MAX_FILES}개 이하여야 합니다.")
        val ids = mutableSetOf<String>()
        val paths = mutableSetOf<String>()
        return files
            .map { file ->
                fun fail(reason: String): Nothing = throw RuleFormatException(reason, file.path)
                if (!file.path.matches(FILE_PATH)) fail("경로는 common·frontend·backend 폴더 아래 G-xx.md여야 합니다.")
                if (!paths.add(file.path)) fail("같은 경로의 파일이 두 번 있습니다.")
                if (file.source.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES) fail("파일이 ${MAX_FILE_BYTES / 1024} KiB를 넘습니다.")
                val rule =
                    try {
                        parser.parse(file.source)
                    } catch (e: RuleFormatException) {
                        fail(e.reason)
                    }
                if (file.path.substringAfterLast('/') != "${rule.ruleId}.md") fail("파일 이름과 id(${rule.ruleId})가 다릅니다.")
                if (!ids.add(rule.ruleId)) fail("${rule.ruleId}가 다른 파일에도 있습니다.")
                rule
            }.sortedBy { it.ruleId }
    }
}
