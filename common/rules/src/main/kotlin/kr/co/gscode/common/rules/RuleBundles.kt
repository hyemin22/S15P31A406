package kr.co.gscode.common.rules

import tools.jackson.databind.json.JsonMapper

/**
 * 규칙 묶음의 검증과 읽기입니다. 저장 위치(S3·SeaweedFS·테스트용 메모리)와 관계없이 같은 키 형식을 씁니다.
 *
 * - `current.json`: 지금 적용 중인 묶음 버전([PolicyPointer])
 * - `policies/<버전>/manifest.json`: 묶음 목록([PolicyManifest]). 파일을 모두 올린 뒤 마지막에 올립니다.
 * - `policies/<버전>/<common|frontend|backend>/G-xx.md`: 규칙 원문
 * - `policies/<버전>/deleted.json`: 지운 묶음의 표시([PolicyTombstone]). 묶음 목록과 파일은 없습니다.
 */
class RuleBundles(
    private val store: RuleStore,
    private val jsonMapper: JsonMapper,
) {
    private val parser = RuleFileParser()

    /**
     * 현재 버전 포인터를 읽습니다. 포인터가 없으면(첫 묶음을 발행하기 전의 빈 저장소) null입니다.
     * 포인터의 형식이 틀리면 예외를 던집니다. 권한·네트워크 오류는 저장소 예외 그대로 던집니다.
     */
    fun currentVersion(): String? {
        val pointer = jsonMapper.readValue(store.read(CURRENT_KEY) ?: return null, PolicyPointer::class.java)
        check(validVersion(pointer.policySetVersion)) { "${CURRENT_KEY}의 버전 형식이 올바르지 않습니다." }
        return pointer.policySetVersion
    }

    /** 묶음 목록이 없으면 null입니다. 목록이 있는데 형식이 틀리거나 파일이 빠졌으면 예외를 던집니다. */
    fun manifest(version: String): PolicyManifest? {
        require(validVersion(version))
        val manifest = jsonMapper.readValue(store.read(manifestKey(version)) ?: return null, PolicyManifest::class.java)
        check(manifest.policySetVersion == version && validVersion(manifest.effectiveCheckRef()))
        return manifest
    }

    /** 묶음을 읽고 모든 파일을 다시 검증합니다. 묶음 목록이 없으면 null입니다. */
    fun load(version: String): RuleBundle? {
        val manifest = manifest(version) ?: return null
        val files =
            manifest.files.map { path ->
                check(path.matches(FILE_PATH))
                RuleFile(path, checkNotNull(store.read("$POLICIES_PREFIX$version/$path")))
            }
        return RuleBundle(manifest, files, validate(files, version))
    }

    /**
     * 묶음에 넣을 파일을 검증하고 규칙을 ID 순서로 돌려줍니다. 경로 형식, 크기, 머리말·절, 파일 이름과 ID, ID 중복을 봅니다.
     *
     * @throws RuleFormatException 하나라도 틀렸을 때. 메시지 앞에 문제가 된 파일 경로를 붙입니다.
     */
    fun validate(
        files: List<RuleFile>,
        version: String? = null,
    ): List<RuleResponse> {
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
                        parser.parse(file.source, version)
                    } catch (e: RuleFormatException) {
                        fail(e.reason)
                    }
                if (file.path.substringAfterLast('/') != "${rule.ruleId}.md") fail("파일 이름과 id(${rule.ruleId})가 다릅니다.")
                if (!ids.add(rule.ruleId)) fail("${rule.ruleId}가 다른 파일에도 있습니다.")
                rule
            }.sortedBy { it.ruleId }
    }

    companion object {
        const val CURRENT_KEY = "current.json"
        const val POLICIES_PREFIX = "policies/"
        const val MAX_FILES = 100
        const val MAX_FILE_BYTES = 65_536
        val FILE_PATH = Regex("(common|frontend|backend)/G-\\d{2}\\.md")

        fun manifestKey(version: String) = "$POLICIES_PREFIX$version/manifest.json"

        /** 지운 묶음의 표시입니다. 이 폴더에는 묶음 목록이 없어 목록에 나오지 않고, 버전 이름은 다시 쓰지 않습니다. */
        fun tombstoneKey(version: String) = "$POLICIES_PREFIX$version/deleted.json"

        fun validVersion(version: String): Boolean = version.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) && ".." !in version
    }
}
