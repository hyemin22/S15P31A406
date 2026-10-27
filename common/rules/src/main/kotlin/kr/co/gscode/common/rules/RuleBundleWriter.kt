package kr.co.gscode.common.rules

import tools.jackson.databind.json.JsonMapper

/**
 * 새 규칙 묶음을 올리고 현재 버전 포인터를 바꿉니다. 운영 관리(발행·되돌리기)와 첫 묶음 업로드 도구가 씁니다.
 * 올린 묶음은 바꾸거나 지우지 않습니다. 파일을 모두 올린 뒤 묶음 목록, 마지막에 current.json을 바꾸므로
 * 중간에 실패해도 배포 백엔드는 이전 묶음을 계속 읽습니다.
 */
class RuleBundleWriter(
    private val store: WritableRuleStore,
    private val jsonMapper: JsonMapper,
) {
    private val bundles = RuleBundles(store, jsonMapper)

    /**
     * 묶음을 검증해 새 버전으로 올리고 현재 버전으로 바꿉니다.
     *
     * @throws RuleFormatException 파일이나 검사 버전이 틀렸을 때. 아무것도 올리지 않습니다.
     * @throws RuleObjectExistsException 같은 버전이 이미 있을 때. 현재 버전은 바꾸지 않습니다.
     */
    fun publish(
        files: List<RuleFile>,
        manifest: PolicyManifest,
    ) {
        val version = manifest.policySetVersion
        if (!RuleBundles.validVersion(version)) throw RuleFormatException("규칙 묶음 버전 형식이 올바르지 않습니다: $version")
        if (!RuleChecks.supports(manifest.effectiveCheckRef())) {
            throw RuleFormatException("Jenkins가 지원하지 않는 검사 버전입니다: ${manifest.effectiveCheckRef()}")
        }
        val sorted = files.sortedBy { it.path }
        bundles.validate(sorted, version)
        sorted.forEach { store.create("${RuleBundles.POLICIES_PREFIX}$version/${it.path}", it.source.toByteArray(Charsets.UTF_8)) }
        store.create(RuleBundles.manifestKey(version), jsonMapper.writeValueAsBytes(manifest.copy(files = sorted.map { it.path })))
        activate(version)
    }

    /**
     * 이미 올린 묶음을 현재 버전으로 바꿉니다(되돌리기). 묶음을 끝까지 읽고 검증한 뒤에만 바꿉니다.
     *
     * @throws NoSuchElementException 묶음이 없을 때
     * @throws RuleFormatException 묶음의 검사 버전을 Jenkins가 지원하지 않을 때
     */
    fun activate(version: String) {
        val bundle = bundles.load(version) ?: throw NoSuchElementException("규칙 묶음이 없습니다: $version")
        val checkRef = bundle.manifest.effectiveCheckRef()
        if (!RuleChecks.supports(checkRef)) throw RuleFormatException("Jenkins가 지원하지 않는 검사 버전입니다: $checkRef")
        store.put(RuleBundles.CURRENT_KEY, jsonMapper.writeValueAsBytes(PolicyPointer(version)))
    }
}
