package kr.co.gscode.common.rules

import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/**
 * 새 규칙 묶음을 올리고 현재 버전 포인터를 바꿉니다. 운영 관리(발행·되돌리기·삭제)와 첫 묶음 업로드 도구가 씁니다.
 * 올린 묶음은 바꾸지 않고, 지울 때는 현재 버전이 아닌 묶음만 통째로 지웁니다. 파일을 모두 올린 뒤 묶음 목록,
 * 마지막에 current.json을 바꾸므로 중간에 실패해도 배포 백엔드는 이전 묶음을 계속 읽습니다.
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

    /**
     * 현재 버전이 아닌 묶음을 지웁니다. 지운 버전 이름을 다시 쓰지 않도록 `policies/<버전>/deleted.json`만 남깁니다.
     * 묶음 목록을 먼저 지워 목록·되돌리기·get_rule에서 빼고, 그사이 현재 버전이 되었으면 목록을 되살리고 거절합니다.
     * 파일을 지우다 실패하면 남은 파일은 올리다 멈춘 버전처럼 목록에 나오지 않습니다.
     *
     * @throws NoSuchElementException 묶음이 없을 때
     * @throws RuleVersionInUseException 현재 버전일 때. 아무것도 지우지 않습니다.
     */
    fun delete(
        version: String,
        deletedBy: Long?,
        deletedAt: Instant,
    ) {
        if (bundles.currentVersion() == version) throw RuleVersionInUseException(version)
        val manifestKey = RuleBundles.manifestKey(version)
        val manifest = store.read(manifestKey) ?: throw NoSuchElementException("규칙 묶음이 없습니다: $version")
        val tombstoneKey = RuleBundles.tombstoneKey(version)
        store.put(tombstoneKey, jsonMapper.writeValueAsBytes(PolicyTombstone(version, deletedAt, deletedBy)))
        store.delete(manifestKey)
        if (bundles.currentVersion() == version) {
            store.put(manifestKey, manifest.toByteArray(Charsets.UTF_8))
            store.delete(tombstoneKey)
            throw RuleVersionInUseException(version)
        }
        store.keys("${RuleBundles.POLICIES_PREFIX}$version/").filter { it != tombstoneKey }.forEach(store::delete)
    }
}

class RuleVersionInUseException(
    version: String,
) : IllegalStateException("현재 적용 중인 규칙 묶음은 지울 수 없습니다: $version")
