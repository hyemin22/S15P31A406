package kr.co.gscode.management.rule

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.common.rules.MemoryRuleStore
import kr.co.gscode.common.rules.PolicyManifest
import kr.co.gscode.common.rules.PolicyPointer
import kr.co.gscode.common.rules.RuleBundles
import kr.co.gscode.common.rules.RuleFileParser
import kr.co.gscode.common.rules.TestRuleFiles
import kr.co.gscode.management.OpsIntegrationTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 개발 규칙 관리(OPS-14~19, 기능 명세서 9.5)를 메모리 규칙 저장소와 실제 PostgreSQL(회원)로 검증합니다. */
class RuleAdminApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var store: MemoryRuleStore

    @Autowired
    lateinit var jsonMapper: JsonMapper

    private var adminId = 0L
    private var reviewerId = 0L

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE notification, app_health, lifecycle_event, app_daily_access, app, template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("관리자", "A-0001", "ADMIN")
        reviewerId = insertMember("박승인", "R-0001", "REVIEWER")
        // Git에서 올린 첫 묶음(운영 관리 이전 형식: 버전과 파일 목록만 있음)
        store.objects.clear()
        store.unavailable = false
        val files = TestRuleFiles.git()
        files.forEach { store.objects["policies/policy-v1.0/${it.path}"] = it.source }
        store.objects[RuleBundles.manifestKey("policy-v1.0")] =
            jsonMapper.writeValueAsString(PolicyManifest("policy-v1.0", files.map { it.path }))
        store.objects[RuleBundles.CURRENT_KEY] = jsonMapper.writeValueAsString(PolicyPointer("policy-v1.0"))
    }

    @Test
    fun `현재 버전과 묶음 목록, 묶음의 원문과 자동 검사 여부를 준다`() {
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.currentVersion") { value("policy-v1.0") }
            jsonPath("$.data.latestCheckRef") { value("policy-v1.1") }
            jsonPath("$.data.checkableRuleIds") { value(org.hamcrest.Matchers.contains("G-04", "G-05", "G-14")) }
            jsonPath("$.data.versions[0].policySetVersion") { value("policy-v1.0") }
            jsonPath("$.data.versions[0].checkRef") { value("policy-v1.0") }
            jsonPath("$.data.versions[0].autoCheckedRuleIds") { value(org.hamcrest.Matchers.contains("G-04", "G-05")) }
            jsonPath("$.data.versions[0].ruleCount") { value(TestRuleFiles.git().size) }
            jsonPath("$.data.versions[0].current") { value(true) }
        }
        mockMvc.get("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.rules.length()") { value(TestRuleFiles.git().size) }
            jsonPath("$.data.rules[0].ruleId") { value("G-01") }
            jsonPath("$.data.rules[0].path") { value("common/G-01.md") }
            jsonPath("$.data.rules[0].autoChecked") { value(false) }
            jsonPath("$.data.rules[3].ruleId") { value("G-04") }
            jsonPath("$.data.rules[3].autoChecked") { value(true) }
            jsonPath("$.data.rules[0].source") { value(TestRuleFiles.git().first { it.path == "common/G-01.md" }.source) }
        }
        mockMvc.get("/api/v1/admin/rules/versions/policy-v9.9") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-RULE-02") }
        }
    }

    @Test
    fun `미리보기는 AI가 받을 모양과 바뀐 점을 주고 아무것도 저장하지 않는다`() {
        val before = store.objects.toMap()
        draft("/api/v1/admin/rules/preview", draftFiles(newRule = true, changeG01 = true, dropG10 = true)).andExpect {
            status { isOk() }
            jsonPath("$.data.policySetVersion") { value("policy-v1.1") }
            jsonPath("$.data.checkRef") { value("policy-v1.1") }
            jsonPath("$.data.getRules.frontend.policySetId") { value("gscode") }
            jsonPath("$.data.getRules.frontend.rules[?(@.ruleId == '$NEW_RULE_ID')].title") { value("새 규칙") }
            jsonPath("$.data.getRules.frontend.rules[?(@.ruleId == 'G-06')]") { isEmpty() }
            jsonPath("$.data.getRules.fullstack.rules[?(@.ruleId == 'G-10')]") { isEmpty() }
            jsonPath("$.data.rules[?(@.ruleId == '$NEW_RULE_ID')].remediation.message") { value("고치는 방법") }
            jsonPath("$.data.autoCheckedRuleIds[0]") { value("G-04") }
            jsonPath("$.data.autoCheckedRuleIds[1]") { value("G-05") }
            jsonPath("$.data.autoCheckedRuleIds[2]") { value("G-14") }
            jsonPath("$.data.autoCheckChanges[0].ruleId") { value("G-14") }
            jsonPath("$.data.autoCheckChanges[0].autoChecked") { value(true) }
            jsonPath("$.data.changes[?(@.ruleId == 'G-01')].type") { value("MODIFIED") }
            jsonPath("$.data.changes[?(@.ruleId == 'G-10')].type") { value("DELETED") }
            jsonPath("$.data.changes[?(@.ruleId == '$NEW_RULE_ID')].type") { value("ADDED") }
            jsonPath("$.data.warnings[0]") { value(org.hamcrest.Matchers.containsString("${NEW_RULE_ID}는 자동 검사가 없어 AI 안내만")) }
        }
        assertEquals(before, store.objects.toMap())
    }

    @Test
    fun `형식이 틀리거나 version을 올리지 않거나 바뀐 것이 없으면 400이다`() {
        val files = draftFiles().map { if (it["path"] == "common/G-01.md") it + ("source" to "---\nid: G-01\n---\n") else it }
        draft("/api/v1/admin/rules/versions", files).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
            jsonPath("$.error.fields[0].field") { value("common/G-01.md") }
        }
        val unbumped =
            draftFiles().map {
                if (it["path"] ==
                    "common/G-01.md"
                ) {
                    it + ("source" to it.getValue("source").replace("## 이유\n", "## 이유\n바꾼 문장\n"))
                } else {
                    it
                }
            }
        draft("/api/v1/admin/rules/versions", unbumped).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].reason") { value(org.hamcrest.Matchers.containsString("version")) }
        }
        val renamed = draftFiles().map { if (it["path"] == "common/G-01.md") it + ("path" to "common/$NEW_RULE_ID.md") else it }
        draft("/api/v1/admin/rules/preview", renamed).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].reason") { value(org.hamcrest.Matchers.containsString("파일 이름과 id")) }
        }
        val invalidAutoCheck = draftFiles(autoCheck = mapOf("G-01" to "yes"))
        draft("/api/v1/admin/rules/preview", invalidAutoCheck).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].reason") { value(org.hamcrest.Matchers.containsString("auto_check는 true 또는 false")) }
        }
        // 바탕이 이미 마지막 검사 버전과 같은 자동 검사 규칙이면 바뀐 것이 없습니다.
        useLatestCheckManifest()
        draft("/api/v1/admin/rules/versions", draftFiles()).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].reason") { value("바탕 묶음과 바뀐 내용이 없습니다.") }
        }
        assertEquals("policy-v1.0", currentPointer())
    }

    @Test
    fun `자동 검사만 바꿔도 발행하고 머리말에 남기며, 검사 구현이 없는 규칙의 true는 경고하고 AI 안내만 한다`() {
        useLatestCheckManifest()
        val files = draftFiles(autoCheck = mapOf("G-14" to "false", "G-01" to "true"))
        draft("/api/v1/admin/rules/preview", files).andExpect {
            status { isOk() }
            jsonPath("$.data.checkRef") { value("policy-v1.1") }
            jsonPath("$.data.changes.length()") { value(0) }
            jsonPath("$.data.autoCheckedRuleIds") { value(org.hamcrest.Matchers.contains("G-04", "G-05")) }
            jsonPath("$.data.autoCheckChanges.length()") { value(1) }
            jsonPath("$.data.autoCheckChanges[0].ruleId") { value("G-14") }
            jsonPath("$.data.autoCheckChanges[0].autoChecked") { value(false) }
            jsonPath("$.data.warnings[0]") { value(org.hamcrest.Matchers.containsString("G-01는 검사 버전 policy-v1.1 에 검사 구현이 없어")) }
            // AI가 받는 get_rule 응답에는 자동 검사 여부가 없습니다.
            jsonPath("$.data.rules[0].autoCheck") { doesNotExist() }
        }
        draft("/api/v1/admin/rules/versions", files).andExpect {
            status { isCreated() }
            jsonPath("$.data.policySetVersion") { value("policy-v1.1") }
        }
        val manifest = jsonMapper.readValue(store.objects.getValue(RuleBundles.manifestKey("policy-v1.1")), PolicyManifest::class.java)
        assertEquals(listOf("G-04", "G-05"), manifest.checkedRuleIds)
        assertTrue("auto_check: false\n" in storedSource("policies/policy-v1.1/backend/G-14.md"))
        assertTrue("auto_check: false\n" in storedSource("policies/policy-v1.1/common/G-01.md"), "구현이 없는 규칙의 true는 false로 올립니다.")
        assertTrue("auto_check: true\n" in storedSource("policies/policy-v1.1/common/G-04.md"))
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            jsonPath("$.data.versions[0].autoCheckedRuleIds") { value(org.hamcrest.Matchers.contains("G-04", "G-05")) }
        }
    }

    @Test
    fun `이전 묶음에서 시작해도 머리말이 없는 자동 검사 규칙은 끈 것으로 보고 발행한다`() {
        // 운영 관리 이전 묶음(파일에 auto_check 없음)의 원문 그대로 보내면 자동 검사가 모두 꺼집니다. 화면은 초안을 만들 때 머리말을 채웁니다.
        val files = TestRuleFiles.git().map { mapOf("path" to it.path, "source" to RuleFileParser.withoutAutoCheck(it.source)) }
        draft("/api/v1/admin/rules/preview", files).andExpect {
            status { isOk() }
            jsonPath("$.data.autoCheckedRuleIds.length()") { value(0) }
            jsonPath("$.data.autoCheckChanges.length()") { value(2) }
        }
    }

    @Test
    fun `발행하면 새 버전을 올리고 현재 버전을 바꾸며, 되돌리기는 포인터만 바꾼다`() {
        draft("/api/v1/admin/rules/versions", draftFiles(newRule = true, changeG01 = true)).andExpect {
            status { isCreated() }
            jsonPath("$.data.policySetVersion") { value("policy-v1.1") }
            jsonPath("$.data.checkRef") { value("policy-v1.1") }
        }
        assertEquals("policy-v1.1", currentPointer())
        val manifest = jsonMapper.readValue(store.objects.getValue(RuleBundles.manifestKey("policy-v1.1")), PolicyManifest::class.java)
        // 바탕 묶음(policy-v1.0)의 검사 버전을 이어받지 않고 마지막 검사 버전을 씁니다.
        assertEquals("policy-v1.1", manifest.checkRef)
        assertEquals(listOf("G-04", "G-05", "G-14"), manifest.checkedRuleIds)
        assertEquals("policy-v1.0", manifest.basedOn)
        assertEquals(adminId, manifest.publishedBy)
        assertTrue("frontend/$NEW_RULE_ID.md" in manifest.files)

        // 바탕 묶음이 지금 적용 중인 묶음이 아니면 다른 관리자의 발행을 덮어쓰지 않습니다.
        draft("/api/v1/admin/rules/versions", draftFiles(changeG01 = true)).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RULE-04") }
        }

        mockMvc
            .put("/api/v1/admin/rules/current") {
                header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"policySetVersion":"policy-v1.0"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.policySetVersion") { value("policy-v1.0") }
                // 되돌리기는 그 묶음의 검사 버전을 그대로 씁니다.
                jsonPath("$.data.checkRef") { value("policy-v1.0") }
            }
        assertEquals("policy-v1.0", currentPointer())
        assertEquals(listOf("policy-v1.0", "policy-v1.1"), store.versionNames())

        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            jsonPath("$.data.versions[0].policySetVersion") { value("policy-v1.1") }
            jsonPath("$.data.versions[0].publishedBy.name") { value("관리자") }
            jsonPath("$.data.versions[0].current") { value(false) }
        }
        // 되돌린 뒤 다시 발행해도 이미 있는 버전 이름은 쓰지 않습니다.
        draft("/api/v1/admin/rules/versions", draftFiles(changeG01 = true)).andExpect {
            jsonPath("$.data.policySetVersion") { value("policy-v1.2") }
        }
        mockMvc
            .put("/api/v1/admin/rules/current") {
                header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"policySetVersion":"policy-v9.9"}"""
            }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `지난 묶음은 지우고 현재 버전은 409로 거절하며 지운 버전 이름은 다시 쓰지 않는다`() {
        draft("/api/v1/admin/rules/versions", draftFiles(changeG01 = true)).andExpect { status { isCreated() } }

        mockMvc.delete("/api/v1/admin/rules/versions/policy-v1.1") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RULE-05") }
        }
        mockMvc.delete("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isNoContent() }
        }
        assertEquals(listOf(RuleBundles.tombstoneKey("policy-v1.0")), store.keys("policies/policy-v1.0/"))
        assertEquals("policy-v1.1", currentPointer())

        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            jsonPath("$.data.versions.length()") { value(1) }
            jsonPath("$.data.versions[0].policySetVersion") { value("policy-v1.1") }
        }
        mockMvc.get("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isNotFound() }
        }
        mockMvc
            .put("/api/v1/admin/rules/current") {
                header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                contentType = MediaType.APPLICATION_JSON
                content = """{"policySetVersion":"policy-v1.0"}"""
            }.andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-RULE-02") }
        }
    }

    @Test
    fun `빈 저장소는 묶음 0개로 보여 주고 바탕 없이 첫 묶음을 발행한다`() {
        store.objects.clear()
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.currentVersion") { value(null) }
            jsonPath("$.data.latestCheckRef") { value("policy-v1.1") }
            jsonPath("$.data.versions.length()") { value(0) }
        }
        // 바탕으로 고른 묶음이 없으면 404, 바탕 없이 보내면 모든 규칙이 새 규칙입니다.
        draft("/api/v1/admin/rules/preview", draftFiles()).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-RULE-02") }
        }
        draft("/api/v1/admin/rules/preview", draftFiles(), baseVersion = null).andExpect {
            status { isOk() }
            jsonPath("$.data.policySetVersion") { value("policy-v1.0") }
            jsonPath("$.data.checkRef") { value("policy-v1.1") }
            jsonPath("$.data.changes.length()") { value(TestRuleFiles.git().size) }
            jsonPath("$.data.changes[?(@.type != 'ADDED')]") { isEmpty() }
            jsonPath("$.data.autoCheckedRuleIds[0]") { value("G-04") }
            jsonPath("$.data.warnings[?(@ =~ /G-04.*/)]") { isEmpty() }
        }
        assertTrue(store.objects.isEmpty())

        draft("/api/v1/admin/rules/versions", draftFiles(), baseVersion = null).andExpect {
            status { isCreated() }
            jsonPath("$.data.policySetVersion") { value("policy-v1.0") }
            jsonPath("$.data.checkRef") { value("policy-v1.1") }
        }
        assertEquals("policy-v1.0", currentPointer())
        val manifest = jsonMapper.readValue(store.objects.getValue(RuleBundles.manifestKey("policy-v1.0")), PolicyManifest::class.java)
        assertEquals(null, manifest.basedOn)
        assertEquals(listOf("G-04", "G-05", "G-14"), manifest.checkedRuleIds)
        assertEquals(adminId, manifest.publishedBy)

        // 첫 묶음이 생긴 뒤에는 바탕 없는 초안을 발행하지 않습니다.
        draft("/api/v1/admin/rules/versions", draftFiles(changeG01 = true), baseVersion = null).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-RULE-04") }
        }
    }

    @Test
    fun `관리자가 아니면 모든 규칙 관리 API가 403이고 저장소 장애는 502다`() {
        val reviewer = bearer(reviewerId, PlatformRole.REVIEWER)
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, reviewer) }.andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-COMMON-03") }
        }
        mockMvc
            .get("/api/v1/admin/rules/versions/policy-v1.0") {
                header(HttpHeaders.AUTHORIZATION, reviewer)
            }.andExpect { status { isForbidden() } }
        draft("/api/v1/admin/rules/preview", draftFiles(changeG01 = true), authorization = reviewer).andExpect { status { isForbidden() } }
        draft("/api/v1/admin/rules/versions", draftFiles(changeG01 = true), authorization = reviewer).andExpect { status { isForbidden() } }
        mockMvc
            .put("/api/v1/admin/rules/current") {
                header(HttpHeaders.AUTHORIZATION, reviewer)
                contentType = MediaType.APPLICATION_JSON
                content = """{"policySetVersion":"policy-v1.0"}"""
            }.andExpect { status { isForbidden() } }
        mockMvc.delete("/api/v1/admin/rules/versions/policy-v1.0") { header(HttpHeaders.AUTHORIZATION, reviewer) }.andExpect {
            status { isForbidden() }
        }
        assertTrue(store.objects.containsKey(RuleBundles.manifestKey("policy-v1.0")))
        mockMvc.get("/api/v1/admin/rules").andExpect { status { isUnauthorized() } }
        assertEquals("policy-v1.0", currentPointer())

        store.unavailable = true
        mockMvc.get("/api/v1/admin/rules") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }.andExpect {
            status { isBadGateway() }
            jsonPath("$.error.code") { value("ERR-COMMON-07") }
        }
    }

    private fun currentPointer(): String =
        jsonMapper.readValue(store.objects.getValue(RuleBundles.CURRENT_KEY), PolicyPointer::class.java).policySetVersion

    /** 바탕 묶음 policy-v1.0을 마지막 검사 버전으로 발행한 묶음처럼 바꿉니다. 자동 검사 규칙은 Git 원본의 auto_check와 같습니다. */
    private fun useLatestCheckManifest() {
        val files = TestRuleFiles.git().map { it.path }
        store.objects[RuleBundles.manifestKey("policy-v1.0")] =
            jsonMapper.writeValueAsString(PolicyManifest("policy-v1.0", files, "policy-v1.1", listOf("G-04", "G-05", "G-14")))
    }

    private fun storedSource(path: String): String = store.objects.getValue(path)

    /** Git 규칙을 바탕으로 한 초안입니다. G-01을 고칠 때는 version을 올립니다. [autoCheck]는 규칙별 머리말 auto_check 값입니다. */
    private fun draftFiles(
        newRule: Boolean = false,
        changeG01: Boolean = false,
        dropG10: Boolean = false,
        autoCheck: Map<String, String> = emptyMap(),
    ): List<Map<String, String>> {
        val files =
            TestRuleFiles
                .git()
                .filterNot { dropG10 && it.path == "backend/G-10.md" }
                .map { file ->
                    var source =
                        if (changeG01 && file.path == "common/G-01.md") {
                            file.source
                                .replace(
                                    Regex("version: (\\d+)"),
                                ) { "version: ${it.groupValues[1].toInt() + 1}" }
                                .replace("## 이유\n", "## 이유\n바꾼 문장\n")
                        } else {
                            file.source
                        }
                    autoCheck[file.path.substringAfterLast('/').removeSuffix(".md")]?.let { value ->
                        source = RuleFileParser.withAutoCheck(source, true).replace("auto_check: true", "auto_check: $value")
                    }
                    mapOf("path" to file.path, "source" to source)
                }
        return if (newRule) files + mapOf("path" to "frontend/$NEW_RULE_ID.md", "source" to NEW_RULE) else files
    }

    private fun draft(
        path: String,
        files: List<Map<String, String>>,
        authorization: String = bearer(adminId),
        baseVersion: String? = "policy-v1.0",
    ): ResultActionsDsl =
        mockMvc.post(path) {
            header(HttpHeaders.AUTHORIZATION, authorization)
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("baseVersion" to baseVersion, "files" to files))
        }

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

    private fun insertMember(
        name: String,
        fixtureKey: String,
        role: String,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO member (name, sso_subject, email, role, status) " +
                    "VALUES (?, ?, ?, ?::member_role, 'ACTIVE'::member_status) RETURNING member_id",
                Long::class.java,
                name,
                "sso-$fixtureKey",
                "$fixtureKey@example.com",
                role,
            ),
        )

    private companion object {
        /** 운영 관리에서 더하는 새 규칙의 id입니다. Git 규칙이 늘어도 겹치지 않습니다. */
        val NEW_RULE_ID = TestRuleFiles.unusedRuleId()

        val NEW_RULE =
            """
            ---
            id: $NEW_RULE_ID
            title: 새 규칙
            version: 1
            severity: WARN
            app_types: [frontend, fullstack]
            summary: 운영 관리에서 추가한 규칙
            auto_fix_allowed: true
            ---

            ## 규칙
            규칙 문장

            ## 이유
            이유

            ## 지키는 예시
            지키는 예시

            ## 어기는 예시
            어기는 예시

            ## 고치는 방법
            고치는 방법
            """.trimIndent() + "\n"
    }
}
