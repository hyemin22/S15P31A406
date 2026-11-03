package kr.co.gscode.deployment.datasource

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals

/** DS-01~04 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
class DataSourceApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var adminId = 0L
    private var developerId = 0L

    @BeforeEach
    fun setUp() {
        adminId = insertMember("admin", "ADMIN")
        developerId = insertMember("developer", "DEVELOPER")
    }

    @Test
    fun `관리자가 등록하면 201과 등록한 값을 응답하고 목록에 바로 보인다`() {
        create(
            body(
                target = "OBJECT_STORAGE",
                key = "report-bucket/sales/",
                permissions = """["READ", "CREATE", "READ"]""",
                description = "  ",
            ),
        ).andExpect {
            status { isCreated() }
            jsonPath("$.data.dataSourceId") { isNumber() }
            jsonPath("$.data.target") { value("OBJECT_STORAGE") }
            jsonPath("$.data.key") { value("report-bucket/sales/") }
            jsonPath("$.data.permissions.length()") { value(2) }
            jsonPath("$.data.permissions[0]") { value("CREATE") }
            jsonPath("$.data.permissions[1]") { value("READ") }
            jsonPath("$.data.displayName") { value("일별 판매 실적") }
            jsonPath("$.data.description") { value(null) }
        }

        // 현업자도 프로젝트 등록 화면에서 같은 목록을 봅니다.
        list(developerId).andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].displayName") { value("일별 판매 실적") }
            jsonPath("$.data[0].permissions[1]") { value("READ") }
        }
    }

    @Test
    fun `Athena 테이블은 읽기 전용이라 다른 세부 권한이 있으면 400이다`() {
        create(body(permissions = """["CREATE", "READ"]""")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("permissions") }
        }
        assertEquals(0, count("data_source"))
    }

    @Test
    fun `목록은 종류, 표시명 순이다`() {
        create(body(target = "OBJECT_STORAGE", key = "report-bucket", displayName = "보고서"))
        create(body(key = "sales.b", displayName = "나 판매"))
        create(body(key = "sales.a", displayName = "가 판매"))

        list(developerId).andExpect {
            jsonPath("$.data[0].displayName") { value("가 판매") }
            jsonPath("$.data[1].displayName") { value("나 판매") }
            jsonPath("$.data[2].displayName") { value("보고서") }
        }
    }

    @Test
    fun `등록한 데이터 소스는 프로젝트 등록에서 고를 수 있다`() {
        val dataSourceId = createAndGetId(body())
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        gitLab.reset()
        gitLab.addProject("test/frontend")

        mockMvc
            .post("/api/v1/projects") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(developerId))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {"name": "판매 대시보드", "domain": "sales-board", "type": "STATIC_WEBSITE", "category": "DASHBOARD",
                     "templateId": $templateId, "dataSourceIds": [$dataSourceId]}
                    """.trimIndent()
            }.andExpect {
                status { isCreated() }
                jsonPath("$.data.dataSources[0].dataSourceId") { value(dataSourceId) }
            }
    }

    @Test
    fun `같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02로 거부한다`() {
        create(body()).andExpect { status { isCreated() } }

        create(body(key = " SALES.Daily_Sales ", displayName = "다른 이름")).andExpect { error(409, "ERR-DS-02") }
        // 종류가 다르면 같은 이름을 쓸 수 있습니다.
        create(body(target = "SHARED_RDBMS")).andExpect { status { isCreated() } }
    }

    @Test
    fun `공용 PostgreSQL에서 앱 전용 DB 권한만 주면 테이블명 없이 등록하고 null로 저장한다`() {
        create(body(target = "SHARED_RDBMS", key = "  ", permissions = PRIVATE_APP_TABLE, displayName = "앱 전용 DB")).andExpect {
            status { isCreated() }
            jsonPath("$.data.key") { value(null) }
            jsonPath("$.data.permissions.length()") { value(1) }
        }
        create(body(target = "SHARED_RDBMS", key = null, permissions = PRIVATE_APP_TABLE, displayName = "다른 이름")).andExpect {
            error(409, "ERR-DS-04")
            jsonPath("$.error.message") { value("앱 전용 DB 데이터 소스는 이미 있습니다. 기존 항목을 고쳐 쓰세요.") }
        }
        // 테이블명을 적은 행은 따로 둘 수 있습니다.
        create(body(target = "SHARED_RDBMS", key = "app_data.orders", permissions = PRIVATE_APP_TABLE)).andExpect {
            status { isCreated() }
        }

        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM data_source WHERE key IS NULL", Int::class.java))
        list(developerId).andExpect {
            jsonPath("$.data[?(@.displayName == '앱 전용 DB')].key") { value(null) }
        }
    }

    @Test
    fun `테이블명 없는 앱 전용 DB로 고칠 수 있고 이미 있으면 ERR-DS-04다`() {
        val sharedId = createAndGetId(body(target = "SHARED_RDBMS", key = "app_data.orders", permissions = PRIVATE_APP_TABLE))
        val otherId = createAndGetId(body(target = "SHARED_RDBMS", key = "app_data.items", permissions = PRIVATE_APP_TABLE))

        update(sharedId, body(target = "SHARED_RDBMS", key = null, permissions = PRIVATE_APP_TABLE)).andExpect {
            status { isOk() }
            jsonPath("$.data.key") { value(null) }
        }
        // 자기 자신과는 겹친다고 보지 않습니다.
        update(sharedId, body(target = "SHARED_RDBMS", key = "", permissions = PRIVATE_APP_TABLE, displayName = "바꾼 이름"))
            .andExpect { status { isOk() } }
        update(otherId, body(target = "SHARED_RDBMS", key = null, permissions = PRIVATE_APP_TABLE)).andExpect { error(409, "ERR-DS-04") }
    }

    @Test
    fun `기존 테이블을 다루는 권한이 있거나 다른 종류면 테이블명·버킷이 없을 때 400이다`() {
        listOf(
            body(target = "SHARED_RDBMS", key = null, permissions = """["READ"]"""),
            body(target = "SHARED_RDBMS", key = " ", permissions = """["READ", "PRIVATE_APP_TABLE"]"""),
            body(target = "ATHENA_TABLE", key = null, permissions = PRIVATE_APP_TABLE),
            body(target = "OBJECT_STORAGE", key = "", permissions = """["READ"]"""),
        ).forEach { content ->
            create(content).andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[0].field") { value("key") }
                jsonPath("$.error.fields[0].reason") { value("필수 값입니다.") }
            }
        }
        val dataSourceId = createAndGetId(body())
        update(dataSourceId, body(key = null)).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("key") }
        }
        assertEquals(1, count("data_source"))
    }

    @Test
    fun `세부 권한이 비었거나 필수 값이 없으면 400과 문제가 된 필드를 담는다`() {
        create(body(permissions = "[]")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("permissions") }
            jsonPath("$.error.fields[0].reason") { value("세부 권한을 하나 이상 골라야 합니다.") }
        }
        create(body(permissions = "[null]")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("permissions") }
        }
        create("""{"target": "ATHENA_TABLE", "key": " ", "permissions": ["READ"]}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[?(@.field == 'key')].reason") { value("필수 값입니다.") }
            jsonPath("$.error.fields[?(@.field == 'displayName')].reason") { value("필수 값입니다.") }
        }
        create(body(target = "UNKNOWN")).andExpect { error(400, "ERR-COMMON-01") }
        create(body(permissions = """["WRITE"]""")).andExpect { error(400, "ERR-COMMON-01") }
        assertEquals(0, count("data_source"))
    }

    @Test
    fun `관리자가 아니면 등록·수정·삭제는 403이고 목록은 볼 수 있다`() {
        val dataSourceId = createAndGetId(body())
        val reviewerId = insertMember("reviewer", "REVIEWER")

        listOf(developerId, reviewerId).forEach { memberId ->
            create(body(key = "sales.other"), memberId).andExpect { error(403, "ERR-COMMON-03") }
            update(dataSourceId, body(displayName = "바꾼 이름"), memberId).andExpect { error(403, "ERR-COMMON-03") }
            delete(dataSourceId, memberId).andExpect { error(403, "ERR-COMMON-03") }
        }
        // 본문이 틀려도 권한부터 막습니다.
        create("{}", developerId).andExpect { error(403, "ERR-COMMON-03") }
        list(reviewerId).andExpect { status { isOk() } }
        assertEquals(1, count("data_source"))
    }

    @Test
    fun `토큰의 역할이 관리자여도 DB의 현재 역할이 관리자가 아니면 403이다`() {
        mockMvc
            .post("/api/v1/admin/data-sources") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(developerId, setOf(PlatformRole.ADMIN)))
                contentType = MediaType.APPLICATION_JSON
                content = body()
            }.andExpect { error(403, "ERR-COMMON-03") }
    }

    @Test
    fun `로그인하지 않으면 목록도 401이다`() {
        mockMvc.get("/api/v1/data-sources").andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `관리자가 모든 값을 고칠 수 있고 자기 자신과는 중복으로 보지 않는다`() {
        val dataSourceId = createAndGetId(body())

        update(
            dataSourceId,
            body(target = "SHARED_RDBMS", key = "SALES.DAILY_SALES", permissions = """["PRIVATE_APP_TABLE"]""", description = "설명"),
        ).andExpect {
            status { isOk() }
            jsonPath("$.data.dataSourceId") { value(dataSourceId) }
            jsonPath("$.data.target") { value("SHARED_RDBMS") }
            jsonPath("$.data.key") { value("SALES.DAILY_SALES") }
            jsonPath("$.data.permissions[0]") { value("PRIVATE_APP_TABLE") }
            jsonPath("$.data.description") { value("설명") }
        }
        list(developerId).andExpect { jsonPath("$.data[0].target") { value("SHARED_RDBMS") } }
    }

    @Test
    fun `수정한 값이 다른 데이터 소스와 겹치면 ERR-DS-02, 없는 데이터 소스는 ERR-DS-01이다`() {
        createAndGetId(body())
        val otherId = createAndGetId(body(key = "sales.other", displayName = "다른 판매"))

        update(otherId, body()).andExpect { error(409, "ERR-DS-02") }
        update(999999, body(key = "sales.new")).andExpect { error(404, "ERR-DS-01") }
        delete(999999).andExpect { error(404, "ERR-DS-01") }
    }

    @Test
    fun `쓰지 않는 데이터 소스는 삭제하면 204이고 목록에서 빠진다`() {
        val dataSourceId = createAndGetId(body())

        delete(dataSourceId).andExpect {
            status { isNoContent() }
            content { string("") }
        }
        list(developerId).andExpect { jsonPath("$.data.length()") { value(0) } }
    }

    @Test
    fun `앱이나 공개 요청에서 쓰고 있는 데이터 소스는 ERR-DS-03으로 삭제하지 않는다`() {
        val appSourceId = createAndGetId(body())
        val requestSourceId = createAndGetId(body(key = "sales.requested", displayName = "요청 데이터"))
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        val appId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('판매 앱', 'FE_ONLY', 'DASHBOARD', $developerId, $templateId, 'sales-app') RETURNING app_id
                """.trimIndent(),
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, appSourceId)
        val publishRequestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status)
                VALUES ($appId, $developerId, 'gscode/sales-app:1.0.0', '첫 공개', 'CANCELED') RETURNING publish_request_id
                """.trimIndent(),
            )
        jdbcTemplate.update(
            "INSERT INTO publish_request_data_source (publish_request_id, data_source_id) VALUES (?, ?)",
            publishRequestId,
            requestSourceId,
        )

        delete(appSourceId).andExpect { error(409, "ERR-DS-03") }
        delete(requestSourceId).andExpect { error(409, "ERR-DS-03") }
        assertEquals(2, count("data_source"))
    }

    @Test
    fun `데이터 모양을 넣으면 형식을 판별해 저장하고, 목록은 형식만, 상세는 원문까지 돌려준다`() {
        create(body(dataSchema = DataSchemaTest.JSON_SCHEMA)).andExpect {
            status { isCreated() }
            jsonPath("$.data.dataSchemaFormat") { value("JSON_SCHEMA") }
            jsonPath("$.data.dataSchema") { value(DataSchemaTest.JSON_SCHEMA) }
        }
        val dataSourceId = queryForId("SELECT max(data_source_id) FROM data_source")

        list(developerId).andExpect {
            jsonPath("$.data[0].dataSchemaFormat") { value("JSON_SCHEMA") }
            jsonPath("$.data[0].dataSchema") { doesNotExist() }
        }
        // 현업자도 목록과 같이 상세를 봅니다.
        detail(dataSourceId, developerId).andExpect {
            status { isOk() }
            jsonPath("$.data.dataSourceId") { value(dataSourceId) }
            jsonPath("$.data.displayName") { value("일별 판매 실적") }
            jsonPath("$.data.dataSchemaFormat") { value("JSON_SCHEMA") }
            jsonPath("$.data.dataSchema") { value(DataSchemaTest.JSON_SCHEMA) }
            jsonPath("$.data.bucket") { value(null) }
        }
    }

    @Test
    fun `형식은 XSD·Avro·기타로 판별하고, 관리자가 고른 형식이 있으면 그것을 쓴다`() {
        val xsdId = createAndGetId(body(key = "sales.xsd", dataSchema = DataSchemaTest.XSD))
        val avroId = createAndGetId(body(key = "sales.avro", dataSchema = DataSchemaTest.AVRO))
        val otherId = createAndGetId(body(key = "sales.other", dataSchema = "date: 기준일, amount: 금액"))
        val chosenId = createAndGetId(body(key = "sales.chosen", dataSchema = DataSchemaTest.JSON_SCHEMA, dataSchemaFormat = "OTHER"))

        mapOf(xsdId to "XSD", avroId to "AVRO", otherId to "OTHER", chosenId to "OTHER").forEach { (id, format) ->
            detail(id, developerId).andExpect { jsonPath("$.data.dataSchemaFormat") { value(format) } }
        }

        // 원문을 지우면 형식도 지워집니다.
        update(xsdId, body(key = "sales.xsd", dataSchema = "  ")).andExpect {
            status { isOk() }
            jsonPath("$.data.dataSchema") { value(null) }
            jsonPath("$.data.dataSchemaFormat") { value(null) }
        }
    }

    @Test
    fun `원문이 고른 형식의 문서가 아니거나 DTD가 있거나 형식만 보내면 400이다`() {
        create(body(dataSchema = """{"type": "record",""", dataSchemaFormat = "AVRO")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("dataSchema") }
            jsonPath("$.error.fields[0].reason") { value(startsWith("올바른 JSON이 아닙니다")) }
        }
        create(body(dataSchema = """<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">""")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].reason") { value(startsWith("올바른 XML이 아닙니다")) }
        }
        val xxe =
            """<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">&e;</xs:schema>"""
        create(body(dataSchema = xxe, dataSchemaFormat = "XSD")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].reason") { value("DTD(<!DOCTYPE>)는 넣을 수 없습니다. DOCTYPE 선언을 지워 주세요.") }
        }
        create(body(dataSchemaFormat = "JSON_SCHEMA")).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("dataSchemaFormat") }
        }
        create(body(dataSchema = "{}", dataSchemaFormat = "YAML")).andExpect { error(400, "ERR-COMMON-01") }
        assertEquals(0, count("data_source"))
    }

    @Test
    fun `오브젝트 스토리지는 버킷·폴더·파일을 받고 버킷과 경로를 나눠 돌려준다`() {
        val bucketId = createAndGetId(body(target = "OBJECT_STORAGE", key = "gscode-report-bucket", displayName = "보고서 버킷"))
        val folderId = createAndGetId(body(target = "OBJECT_STORAGE", key = "gscode-report-bucket/news/", displayName = "뉴스 폴더"))
        val fileId =
            createAndGetId(body(target = "OBJECT_STORAGE", key = "gscode-report-bucket/news/2026/refining.xml", displayName = "정제 보고서"))

        list(developerId).andExpect {
            jsonPath("$.data[?(@.dataSourceId == $bucketId)].bucket") { value("gscode-report-bucket") }
            jsonPath("$.data[?(@.dataSourceId == $bucketId)].path") { value(null) }
            jsonPath("$.data[?(@.dataSourceId == $folderId)].path") { value("news/") }
            jsonPath("$.data[?(@.dataSourceId == $fileId)].path") { value("news/2026/refining.xml") }
        }
        detail(fileId, developerId).andExpect {
            jsonPath("$.data.key") { value("gscode-report-bucket/news/2026/refining.xml") }
            jsonPath("$.data.bucket") { value("gscode-report-bucket") }
            jsonPath("$.data.path") { value("news/2026/refining.xml") }
        }
    }

    @Test
    fun `S3 규칙에 맞지 않는 버킷·경로와 255자를 넘는 테이블명은 400이다`() {
        listOf("Report_Bucket/news/", "s3://gscode-report-bucket", "gscode-report-bucket//news", "ab").forEach { key ->
            create(body(target = "OBJECT_STORAGE", key = key)).andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[0].field") { value("key") }
            }
        }
        create(body(key = "a".repeat(256))).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].reason") { value("255자 이하로 입력해야 합니다.") }
        }
        // 오브젝트 스토리지는 경로를 포함해 255자보다 길게 쓸 수 있습니다.
        create(body(target = "OBJECT_STORAGE", key = "gscode-report-bucket/" + "a".repeat(300))).andExpect { status { isCreated() } }
    }

    @Test
    fun `상세는 로그인해야 보고 없는 데이터 소스는 ERR-DS-01이다`() {
        mockMvc.get("/api/v1/data-sources/1").andExpect { error(401, "ERR-COMMON-02") }
        detail(999999, developerId).andExpect { error(404, "ERR-DS-01") }
    }

    private fun detail(
        dataSourceId: Long,
        asMember: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/data-sources/$dataSourceId") { header(HttpHeaders.AUTHORIZATION, bearer(asMember)) }

    private fun create(
        content: String,
        asMember: Long = adminId,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/admin/data-sources") {
            header(HttpHeaders.AUTHORIZATION, bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun createAndGetId(content: String): Long {
        create(content).andExpect { status { isCreated() } }
        return queryForId("SELECT max(data_source_id) FROM data_source")
    }

    private fun update(
        dataSourceId: Long,
        content: String,
        asMember: Long = adminId,
    ): ResultActionsDsl =
        mockMvc.put("/api/v1/admin/data-sources/$dataSourceId") {
            header(HttpHeaders.AUTHORIZATION, bearer(asMember))
            contentType = MediaType.APPLICATION_JSON
            this.content = content
        }

    private fun delete(
        dataSourceId: Long,
        asMember: Long = adminId,
    ): ResultActionsDsl = mockMvc.delete("/api/v1/admin/data-sources/$dataSourceId") { header(HttpHeaders.AUTHORIZATION, bearer(asMember)) }

    private fun list(asMember: Long): ResultActionsDsl =
        mockMvc.get("/api/v1/data-sources") { header(HttpHeaders.AUTHORIZATION, bearer(asMember)) }

    /** 토큰에는 DB와 같은 역할을 담습니다. */
    private fun bearer(memberId: Long): String {
        val role = jdbcTemplate.queryForObject("SELECT role::text FROM member WHERE member_id = ?", String::class.java, memberId)
        return TestPlatformJwts.bearer(memberId, setOf(PlatformRole.valueOf(checkNotNull(role))))
    }

    private fun body(
        target: String = "ATHENA_TABLE",
        key: String? = "sales.daily_sales",
        permissions: String = """["READ"]""",
        displayName: String = "일별 판매 실적",
        description: String? = null,
        dataSchema: String? = null,
        dataSchemaFormat: String? = null,
    ) = """
        {
          "target": "$target",
          "key": ${key?.let { "\"$it\"" } ?: "null"},
          "permissions": $permissions,
          "displayName": "$displayName",
          "description": ${description?.let { "\"$it\"" } ?: "null"},
          "dataSchema": ${dataSchema?.let { jsonMapper.writeValueAsString(it) } ?: "null"},
          "dataSchemaFormat": ${dataSchemaFormat?.let { "\"$it\"" } ?: "null"}
        }
        """.trimIndent()

    private fun count(table: String): Int = checkNotNull(jdbcTemplate.queryForObject("SELECT count(*) FROM $table", Int::class.java))

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val PRIVATE_APP_TABLE = """["PRIVATE_APP_TABLE"]"""
        val jsonMapper: JsonMapper = JsonMapper.builder().build()
    }
}
