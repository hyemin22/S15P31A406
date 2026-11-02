package kr.co.gscode.management.rule.service

import kr.co.gscode.common.rules.PolicyManifest
import kr.co.gscode.common.rules.RuleBundle
import kr.co.gscode.common.rules.RuleBundleWriter
import kr.co.gscode.common.rules.RuleBundles
import kr.co.gscode.common.rules.RuleChecks
import kr.co.gscode.common.rules.RuleFile
import kr.co.gscode.common.rules.RuleFileParser
import kr.co.gscode.common.rules.RuleFormatException
import kr.co.gscode.common.rules.RuleObjectExistsException
import kr.co.gscode.common.rules.RuleResponse
import kr.co.gscode.common.rules.RuleVersionInUseException
import kr.co.gscode.common.rules.RulesResponse
import kr.co.gscode.common.rules.WritableRuleStore
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.rule.dto.RuleAutoCheckChange
import kr.co.gscode.management.rule.dto.RuleBundleResponse
import kr.co.gscode.management.rule.dto.RuleChange
import kr.co.gscode.management.rule.dto.RuleChangeType
import kr.co.gscode.management.rule.dto.RuleCurrentResponse
import kr.co.gscode.management.rule.dto.RuleDraftRequest
import kr.co.gscode.management.rule.dto.RuleFileItem
import kr.co.gscode.management.rule.dto.RuleOverviewResponse
import kr.co.gscode.management.rule.dto.RulePreviewResponse
import kr.co.gscode.management.rule.dto.RulePublisher
import kr.co.gscode.management.rule.dto.RuleVersionItem
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 개발 규칙 관리(OPS-14~19, 기능 명세서 9.5)입니다. 배포 플랫폼의 get_rules·get_rule(RULE-01·02)이 돌려주는 규칙 묶음의 원본을 관리합니다.
 * 묶음은 S3의 불변 버전이고, 발행은 새 버전을 올린 뒤 현재 버전 포인터(current.json)를 바꾸며, 되돌리기는 포인터만 지난 버전으로 바꿉니다.
 * 현재 버전이 아닌 묶음은 지울 수 있고, 지운 버전 이름은 다시 쓰지 않습니다.
 * 초안은 브라우저에 두고 서버는 초안을 저장하지 않습니다. 모든 API는 관리자만 부를 수 있습니다.
 */
@Service
class RuleAdminService(
    private val store: WritableRuleStore,
    jsonMapper: JsonMapper,
    private val currentMemberService: CurrentMemberService,
    private val memberRepository: MemberRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val bundles = RuleBundles(store, jsonMapper)
    private val writer = RuleBundleWriter(store, jsonMapper)

    /**
     * OPS-14 현재 버전과 올린 묶음 목록. 묶음 목록(manifest)이 없는, 올리다 멈춘 버전은 빼고 최근 발행 순으로 줍니다.
     * 첫 묶음을 발행하기 전의 빈 저장소(current.json 없음)는 오류가 아니라 현재 버전 null, 묶음 0개입니다.
     */
    fun overview(): RuleOverviewResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        return storageCall {
            val current = bundles.currentVersion()
            val manifests = store.versionNames().mapNotNull { bundles.manifest(it) }
            val names = publisherNames(manifests)
            RuleOverviewResponse(
                currentVersion = current,
                latestCheckRef = RuleChecks.latestCheckRef,
                checkableRuleIds = RuleChecks.implementedRuleIds(RuleChecks.latestCheckRef),
                versions =
                    manifests
                        .sortedWith(compareByDescending<PolicyManifest> { it.publishedAt }.thenByDescending { it.policySetVersion })
                        .map {
                            RuleVersionItem(
                                policySetVersion = it.policySetVersion,
                                checkRef = it.effectiveCheckRef(),
                                autoCheckedRuleIds = it.effectiveCheckedRuleIds(it.files.map(::ruleIdOf)),
                                basedOn = it.basedOn,
                                publishedAt = it.publishedAt?.let(::seoul),
                                publishedBy = it.publishedBy?.let { id -> RulePublisher(id, names[id]) },
                                ruleCount = it.files.size,
                                current = it.policySetVersion == current,
                            )
                        },
            )
        }
    }

    /** OPS-15 묶음 하나의 규칙과 원문. 없는 버전은 404 ERR-RULE-02입니다. */
    fun bundle(version: String): RuleBundleResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        if (!RuleBundles.validVersion(version)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
        return storageCall {
            val bundle = bundles.load(version) ?: throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
            val manifest = bundle.manifest
            val checked = manifest.effectiveCheckedRuleIds(bundle.rules.map { it.ruleId }).toSet()
            val sources = bundle.files.associateBy { it.path }
            RuleBundleResponse(
                policySetVersion = version,
                checkRef = manifest.effectiveCheckRef(),
                basedOn = manifest.basedOn,
                publishedAt = manifest.publishedAt?.let(::seoul),
                publishedBy = manifest.publishedBy?.let { RulePublisher(it, publisherNames(listOf(manifest))[it]) },
                current = bundles.currentVersion() == version,
                rules =
                    manifest.files
                        .map { path ->
                            val rule = bundle.rules.first { "${it.ruleId}.md" == path.substringAfterLast('/') }
                            RuleFileItem(
                                path = path,
                                ruleId = rule.ruleId,
                                ruleVersion = rule.ruleVersion,
                                title = rule.title,
                                severity = rule.severity,
                                appTypes = rule.appTypes,
                                autoChecked = rule.ruleId in checked,
                                source = sources.getValue(path).source,
                            )
                        }.sortedBy { it.ruleId },
            )
        }
    }

    /** OPS-16 초안 미리보기. 발행과 같은 검증을 하고, AI가 받을 get_rules·get_rule 응답 모양과 바뀐 점·주의할 점을 줍니다. */
    fun preview(request: RuleDraftRequest): RulePreviewResponse {
        currentMemberService.requireRole(MemberRole.ADMIN)
        return storageCall {
            val draft = draft(request)
            RulePreviewResponse(
                policySetVersion = draft.version,
                checkRef = draft.checkRef,
                getRules =
                    RuleFileParser.APP_TYPES.associateWith { type ->
                        RulesResponse(
                            policySetVersion = draft.version,
                            rules = draft.rules.filter { type in it.appTypes }.map { it.summary() },
                        )
                    },
                rules = draft.rules,
                autoCheckedRuleIds = draft.checkedRuleIds,
                changes = draft.changes,
                autoCheckChanges = draft.autoCheckChanges,
                warnings = draft.warnings,
            )
        }
    }

    /**
     * OPS-17 발행. 초안을 새 버전으로 올리고 현재 버전으로 바꿉니다. 다음 배포 요청부터 새 묶음으로 판정합니다.
     * 초안의 바탕 묶음이 지금 적용 중인 묶음이 아니거나, 같은 버전을 그사이 다른 관리자가 올렸으면 409 ERR-RULE-04입니다.
     * 현재 버전이 없는 빈 저장소에서는 바탕 없이(baseVersion null) 첫 묶음을 발행합니다.
     */
    fun publish(request: RuleDraftRequest): RuleCurrentResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        return storageCall {
            val draft = draft(request)
            if (bundles.currentVersion() != request.baseVersion) throw BusinessException(ErrorCode.RULE_BASE_CHANGED)
            try {
                writer.publish(
                    draft.files,
                    PolicyManifest(
                        policySetVersion = draft.version,
                        files = draft.files.map { it.path },
                        checkRef = draft.checkRef,
                        checkedRuleIds = draft.checkedRuleIds,
                        basedOn = request.baseVersion,
                        publishedAt = Instant.now(clock),
                        publishedBy = admin.id,
                    ),
                )
            } catch (_: RuleObjectExistsException) {
                throw BusinessException(ErrorCode.RULE_BASE_CHANGED)
            }
            log.info(
                "개발 규칙 묶음을 발행했습니다. version={} basedOn={} checkRef={} memberId={}",
                draft.version,
                request.baseVersion,
                draft.checkRef,
                admin.id,
            )
            RuleCurrentResponse(draft.version, draft.checkRef)
        }
    }

    /**
     * OPS-18 현재 버전 바꾸기(되돌리기). 새 버전을 만들지 않고 포인터만 이미 올린 묶음으로 바꿉니다.
     * 검사 버전과 자동 검사 규칙도 그 묶음의 것을 그대로 씁니다.
     */
    fun activate(version: String): RuleCurrentResponse {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        if (!RuleBundles.validVersion(version)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
        return storageCall {
            try {
                writer.activate(version)
            } catch (_: NoSuchElementException) {
                throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
            } catch (e: RuleFormatException) {
                invalid("policySetVersion", e.reason)
            }
            val checkRef = checkNotNull(bundles.manifest(version)).effectiveCheckRef()
            log.info("개발 규칙 현재 버전을 바꿨습니다. version={} checkRef={} memberId={}", version, checkRef, admin.id)
            RuleCurrentResponse(version, checkRef)
        }
    }

    /**
     * OPS-19 지난 묶음 지우기. 현재 버전은 409 ERR-RULE-05, 없는 버전은 404 ERR-RULE-02입니다.
     * 지운 버전은 목록·되돌리기·get_rule(그 버전 지정)에서 찾을 수 없게 됩니다.
     */
    fun delete(version: String) {
        val admin = currentMemberService.requireRole(MemberRole.ADMIN)
        if (!RuleBundles.validVersion(version)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
        storageCall {
            try {
                writer.delete(version, admin.id, Instant.now(clock))
            } catch (_: NoSuchElementException) {
                throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
            } catch (_: RuleVersionInUseException) {
                throw BusinessException(ErrorCode.RULE_VERSION_IN_USE)
            }
            log.info("개발 규칙 묶음을 지웠습니다. version={} memberId={}", version, admin.id)
        }
    }

    private class Draft(
        val version: String,
        val checkRef: String,
        val files: List<RuleFile>,
        val rules: List<RuleResponse>,
        val checkedRuleIds: List<String>,
        val changes: List<RuleChange>,
        val autoCheckChanges: List<RuleAutoCheckChange>,
        val warnings: List<String>,
    )

    /**
     * 초안을 바탕 묶음과 비교해 검증합니다. 형식 오류와 규칙 version을 올리지 않은 변경은 400입니다.
     * 바탕이 없는 첫 묶음은 모든 규칙이 새 규칙입니다. 검사 버전은 바탕과 관계없이 Jenkins가 지원하는 마지막 검사 버전이고,
     * 자동 검사 규칙은 머리말 `auto_check: true` 중 그 검사 버전에 구현이 있는 규칙입니다. 구현이 없는 규칙의 true는 경고하고
     * AI 안내만 하도록 머리말을 false로 바꿔 올립니다. 자동 검사만 바꾼 규칙은 내용 변경이 아니어서 version을 올리지 않아도 됩니다.
     */
    private fun draft(request: RuleDraftRequest): Draft {
        val base: RuleBundle? =
            request.baseVersion?.let {
                if (!RuleBundles.validVersion(it)) throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
                bundles.load(it) ?: throw BusinessException(ErrorCode.RULE_VERSION_NOT_FOUND)
            }
        val baseCheckRef = base?.manifest?.effectiveCheckRef()
        val checkRef = RuleChecks.latestCheckRef
        val version = nextVersion()
        val drafted = request.files.map { RuleFile(it.path.trim(), it.source.replace("\r\n", "\n")) }
        val rules =
            try {
                bundles.validate(drafted, version)
            } catch (e: RuleFormatException) {
                invalid(e.path ?: "files", e.reason)
            }
        val requested = drafted.filter { RuleFileParser.autoCheck(it.source) }.map { ruleIdOf(it.path) }
        val checked = RuleChecks.checkedRuleIds(checkRef, requested)
        val files = drafted.map { it.copy(source = RuleFileParser.withAutoCheck(it.source, ruleIdOf(it.path) in checked)) }
        val baseRules = base?.rules.orEmpty().associateBy { it.ruleId }
        val baseSources = base?.files.orEmpty().associate { ruleIdOf(it.path) to RuleFileParser.withoutAutoCheck(it.source) }
        val baseChecked = base?.let { it.manifest.effectiveCheckedRuleIds(it.rules.map { rule -> rule.ruleId }) }.orEmpty()
        val sources = files.associateBy { ruleIdOf(it.path) }
        val changes =
            rules.mapNotNull { rule ->
                val before = baseRules[rule.ruleId] ?: return@mapNotNull RuleChange(rule.ruleId, RuleChangeType.ADDED)
                val file = sources.getValue(rule.ruleId)
                if (RuleFileParser.withoutAutoCheck(file.source) == baseSources[rule.ruleId]) return@mapNotNull null
                if (rule.ruleVersion <= before.ruleVersion) {
                    invalid(file.path, "내용을 바꾸면 version을 ${before.ruleVersion}보다 크게 올려야 합니다.")
                }
                RuleChange(rule.ruleId, RuleChangeType.MODIFIED)
            } + baseRules.keys.filter { it !in sources }.map { RuleChange(it, RuleChangeType.DELETED) }
        val moved =
            files.any { file ->
                base?.files.orEmpty().none { it.path == file.path } &&
                    ruleIdOf(file.path) in baseRules
            }
        val autoCheckChanges =
            (checked - baseChecked.toSet()).map { RuleAutoCheckChange(it, true) } +
                (baseChecked - checked.toSet()).filter { it in sources }.map { RuleAutoCheckChange(it, false) }
        if (changes.isEmpty() && !moved && checkRef == baseCheckRef && autoCheckChanges.isEmpty()) {
            invalid("files", "바탕 묶음과 바뀐 내용이 없습니다.")
        }
        val implemented = RuleChecks.implementedRuleIds(checkRef)
        val unsupported =
            requested.filter { it !in implemented }.sorted().map {
                "${it}는 검사 버전 $checkRef 에 검사 구현이 없어 auto_check: true를 쓸 수 없습니다. 자동 검사 없이 AI 안내만 합니다."
            }
        val changeWarnings =
            changes.sortedBy { it.ruleId }.mapNotNull { change ->
                when {
                    change.type == RuleChangeType.ADDED && change.ruleId !in implemented && change.ruleId !in requested ->
                        "${change.ruleId}는 자동 검사가 없어 AI 안내만 합니다. 배포 검사에 넣으려면 Jenkins 검사 구현을 새 검사 버전으로 배포해야 합니다."
                    change.type == RuleChangeType.MODIFIED && change.ruleId in checked ->
                        "${change.ruleId}는 자동 검사 규칙입니다. 문장을 바꿔도 검사 내용은 검사 버전 $checkRef 그대로입니다."
                    else -> null
                }
            }
        return Draft(
            version = version,
            checkRef = checkRef,
            files = files,
            rules = rules,
            checkedRuleIds = checked,
            changes = changes.sortedBy { it.ruleId },
            autoCheckChanges = autoCheckChanges.sortedBy { it.ruleId },
            warnings = unsupported + changeWarnings,
        )
    }

    /** `common/G-01.md` → `G-01` */
    private fun ruleIdOf(path: String): String = path.substringAfterLast('/').removeSuffix(".md")

    /** 서버가 정하는 다음 버전 이름입니다. `policy-v<주>.<부>` 중 가장 큰 버전의 부 번호를 1 올립니다. 올리다 멈춘 버전도 피합니다. */
    private fun nextVersion(): String {
        val latest = store.versionNames().mapNotNull(::versionOrder).maxWithOrNull(compareBy({ it.first }, { it.second }))
        return latest?.let { "policy-v${it.first}.${it.second + 1}" } ?: "policy-v1.0"
    }

    private fun versionOrder(version: String): Pair<Int, Int>? =
        VERSION_PATTERN.matchEntire(version)?.destructured?.let { (major, minor) ->
            (major.toIntOrNull() ?: return null) to (minor.toIntOrNull() ?: return null)
        }

    private fun publisherNames(manifests: List<PolicyManifest>): Map<Long, String> {
        val ids = manifests.mapNotNull { it.publishedBy }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return memberRepository.findAllById(ids).associate { requireNotNull(it.id) to it.name }
    }

    private fun invalid(
        field: String,
        reason: String,
    ): Nothing = throw BusinessException(ErrorCode.INVALID_REQUEST, listOf(ErrorResponse.FieldError(field, reason)))

    /** 규칙 저장소(S3) 장애는 502 ERR-COMMON-07입니다. 빈 묶음이나 임의 버전으로 대신하지 않습니다. */
    private fun <T> storageCall(block: () -> T): T =
        try {
            block()
        } catch (e: BusinessException) {
            throw e
        } catch (e: Exception) {
            log.warn("개발 규칙 저장소를 처리하지 못했습니다. exception={} message={}", e.javaClass.simpleName, e.message)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
        }

    private fun seoul(instant: Instant): OffsetDateTime = instant.atZone(SEOUL).toOffsetDateTime()

    private companion object {
        val VERSION_PATTERN = Regex("policy-v(\\d+)\\.(\\d+)")
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
