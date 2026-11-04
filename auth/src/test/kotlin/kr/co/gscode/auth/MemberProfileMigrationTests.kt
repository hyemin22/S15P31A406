package kr.co.gscode.auth

import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.DriverManager
import kotlin.test.assertEquals

@Testcontainers
class MemberProfileMigrationTests {
    companion object {
        @Container
        @JvmStatic
        val postgres =
            PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.1-pg16").asCompatibleSubstituteFor("postgres"))
                // glibc의 en_US 정렬은 한글을 가나다순으로 놓지 않아, compose와 같이 코드 순서(C.UTF-8)로 초기화합니다.
                .withEnv("POSTGRES_INITDB_ARGS", "--locale=C.UTF-8")
    }

    @Test
    fun upMatchesNewSchemaAndDownKeepsExistingMemberIdentityAndEmployeeNumber() {
        val schema = requireNotNull(javaClass.getResource("/db/schema.sql")).readText().replace("\r\n", "\n")
        val migration =
            requireNotNull(
                javaClass.getResource("/db/0013-2026-10-29-member-profile-from-display-name.md"),
            ).readText().replace("\r\n", "\n")

        fun sql(section: String) = migration.substringAfter("## $section\n").substringAfter("```sql\n").substringBefore("```")
        // 0013 뒤의 프로젝트 상한(0022)은 member 끝에 컬럼을 더하므로, 0013 전 스키마에서 빼고 0013 up 뒤에 0022 up으로 더합니다.
        val projectLimitUp =
            requireNotNull(javaClass.getResource("/db/0022-2026-11-03-member-project-limit.md"))
                .readText()
                .replace("\r\n", "\n")
                .substringAfter("## up\n")
                .substringAfter("```sql\n")
                .substringBefore("```")
        // 0013 뒤의 공개 범위 판정 함수(0018)는 member.department를 읽으므로 0013 전 스키마에서 빼고, 0013 up 뒤에 더합니다.
        val accessFunctions =
            schema.substring(
                schema.indexOf("-- 앱의 유효 공개 범위를 정하는 공개 요청"),
                schema.indexOf("$$;", schema.indexOf("CREATE OR REPLACE FUNCTION \"app_access_allowed\"")) + 3,
            )
        val legacy =
            schema
                .replace(accessFunctions, "")
                .replace("  \"project_limit\" integer NOT NULL DEFAULT 5,\n", "")
                .replace(",\n  CONSTRAINT \"ck_member_project_limit\" CHECK (\"project_limit\" BETWEEN 0 AND 100)", "")
                .replace(Regex("COMMENT ON COLUMN \"member\"\\.\"project_limit\" IS '[^']*';\n"), "")
                .replace(
                    "  \"employee_no\" varchar(50),",
                    "  \"employee_no\" varchar(50) NOT NULL,",
                ).replace("  \"department\" varchar(100),\n", "")
                .replace("COMMENT ON COLUMN \"member\".\"department\" IS '표시 이름에서 파싱한 부서';\n", "")
                .replace(
                    "COMMENT ON COLUMN \"member\".\"employee_no\" IS '표시 이름에서 파싱한 사번(개발용 계정은 SSAFY 학번)';",
                    "COMMENT ON COLUMN \"member\".\"employee_no\" IS '사번';",
                ).replace(
                    "COMMENT ON TABLE \"member\" IS '회원';",
                    "COMMENT ON TABLE \"member\" IS '회원';\nCREATE UNIQUE INDEX uk_member_employee_no ON member(employee_no);",
                )
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(legacy)
                statement.execute(
                    "INSERT INTO member(name,sso_subject,email,employee_no,role) VALUES ('Synthetic','tenant:oid','synthetic@example.invalid','synthetic-number','ADMIN')",
                )
                val before = dump()
                statement.execute(sql("up"))
                statement.executeQuery("SELECT member_id,sso_subject,role::text FROM member").use { row ->
                    row.next()
                    assertEquals(1L, row.getLong(1))
                    assertEquals("tenant:oid", row.getString(2))
                    assertEquals("ADMIN", row.getString(3))
                }
                statement
                    .executeQuery(
                        "SELECT department FROM member WHERE employee_no='synthetic-number'",
                    ).use {
                        kotlin.test.assertTrue(it.next())
                        kotlin.test.assertNull(it.getString(1))
                    }
                statement.execute(sql("down"))
                assertEquals(before, dump())
                statement.executeQuery("SELECT employee_no FROM member").use {
                    it.next()
                    assertEquals("synthetic-number", it.getString(1))
                }
                statement.execute(sql("up"))
                statement.execute(accessFunctions)
                statement.execute(projectLimitUp)
                val upgraded = dump()
                statement.execute(
                    "DROP SCHEMA public CASCADE; CREATE SCHEMA public AUTHORIZATION pg_database_owner; COMMENT ON SCHEMA public IS 'standard public schema'",
                )
                statement.execute(schema)
                assertEquals(upgraded, dump())
                statement.execute(sql("up"))
            }
        }
    }

    private fun dump(): String {
        val result =
            postgres.execInContainer(
                "pg_dump",
                "-U",
                postgres.username,
                "-d",
                postgres.databaseName,
                "--schema-only",
                "--no-owner",
                "--no-privileges",
            )
        assertEquals(0, result.exitCode)
        return result.stdout
            .lineSequence()
            .filterNot { it.startsWith("\\restrict ") || it.startsWith("\\unrestrict ") }
            .joinToString("\n")
    }
}
