package kr.co.gscode.deployment.datasource

import kr.co.gscode.deployment.datasource.domain.DataSchemaFormat
import kr.co.gscode.deployment.datasource.domain.DataSchemas
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 데이터 모양 원문의 형식 판별·문서 형식 검증과 오브젝트 스토리지 key 규칙(S15P31A406-426)입니다. */
class DataSchemaTest {
    @Test
    fun `원문을 보고 JSON Schema, XSD, Avro, 기타로 판별한다`() {
        assertEquals(DataSchemaFormat.JSON_SCHEMA, DataSchemas.detect(JSON_SCHEMA))
        assertEquals(DataSchemaFormat.XSD, DataSchemas.detect(XSD))
        assertEquals(DataSchemaFormat.XSD, DataSchemas.detect("""<schema xmlns="http://www.w3.org/2001/XMLSchema"/>"""))
        assertEquals(DataSchemaFormat.AVRO, DataSchemas.detect(AVRO))
        // $schema가 없는 JSON, 인스턴스 XML(XMLSchema-instance만 씀), 글은 기타입니다.
        assertEquals(DataSchemaFormat.OTHER, DataSchemas.detect("""{"type": "object", "properties": {}}"""))
        assertEquals(
            DataSchemaFormat.OTHER,
            DataSchemas.detect("""<report xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><day>1</day></report>"""),
        )
        assertEquals(DataSchemaFormat.OTHER, DataSchemas.detect("date,region,amount"))
        assertEquals(DataSchemaFormat.OTHER, DataSchemas.detect("""{"type": "record"}"""))
    }

    @Test
    fun `JSON Schema와 Avro는 올바른 JSON, XSD는 올바른 XML이어야 하고 기타는 확인하지 않는다`() {
        assertNull(DataSchemas.problem(JSON_SCHEMA, DataSchemaFormat.JSON_SCHEMA))
        assertNull(DataSchemas.problem(AVRO, DataSchemaFormat.AVRO))
        assertNull(DataSchemas.problem(XSD, DataSchemaFormat.XSD))
        assertNull(DataSchemas.problem("아무 글 {", DataSchemaFormat.OTHER))

        val brokenJson = DataSchemas.problem("""{"${'$'}schema": "x",""", DataSchemaFormat.JSON_SCHEMA)
        assertNotNull(brokenJson)
        assertTrue(brokenJson.startsWith("올바른 JSON이 아닙니다"), brokenJson)
        assertNotNull(DataSchemas.problem("""{"type": "record"} trailing""", DataSchemaFormat.AVRO))

        val brokenXml = DataSchemas.problem("""<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"><xs:element>""", DataSchemaFormat.XSD)
        assertNotNull(brokenXml)
        assertTrue(brokenXml.startsWith("올바른 XML이 아닙니다"), brokenXml)
    }

    @Test
    fun `XSD에 DTD나 외부 엔티티를 넣으면 읽지 않고 거절한다`() {
        val xxe =
            """
            <?xml version="1.0"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"><xs:annotation><xs:documentation>&xxe;</xs:documentation></xs:annotation></xs:schema>
            """.trimIndent()
        assertEquals("DTD(<!DOCTYPE>)는 넣을 수 없습니다. DOCTYPE 선언을 지워 주세요.", DataSchemas.problem(xxe, DataSchemaFormat.XSD))
        // DOCTYPE 없이 정의되지 않은 엔티티를 쓰면 파서가 펼치지 않고 오류로 거절합니다.
        val undefinedEntity = """<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">&xxe;</xs:schema>"""
        assertNotNull(DataSchemas.problem(undefinedEntity, DataSchemaFormat.XSD))
    }

    @Test
    fun `원문은 UTF-8 1MB까지 받는다`() {
        val limit = "a".repeat(DataSchemas.MAX_BYTES)
        assertNull(DataSchemas.problem(limit, DataSchemaFormat.OTHER))
        assertEquals("1MB 이하로 입력해야 합니다.", DataSchemas.problem(limit + "a", DataSchemaFormat.OTHER))
        // 한글은 3바이트입니다.
        assertNotNull(DataSchemas.problem("가".repeat(DataSchemas.MAX_BYTES / 3 + 1), DataSchemaFormat.OTHER))
    }

    @Test
    fun `오브젝트 스토리지 key는 버킷, 폴더, 파일을 받고 버킷과 경로로 나눈다`() {
        listOf("gscode-report-bucket", "gscode-report-bucket/news/", "gscode-report-bucket/news/2026/refining.xml", "a.b-c")
            .forEach { assertNull(ObjectStorageLocation.problem(it), it) }

        assertEquals(ObjectStorageLocation("gscode-report-bucket", null), ObjectStorageLocation.of("gscode-report-bucket"))
        assertEquals(ObjectStorageLocation("gscode-report-bucket", "news/"), ObjectStorageLocation.of("gscode-report-bucket/news/"))
        assertEquals(
            ObjectStorageLocation("gscode-report-bucket", "news/2026/refining.xml"),
            ObjectStorageLocation.of("gscode-report-bucket/news/2026/refining.xml"),
        )
    }

    @Test
    fun `S3 규칙에 맞지 않는 버킷 이름과 경로는 거절한다`() {
        val bucketReason = "버킷 이름은 소문자·숫자·하이픈(-)·마침표(.)로 3~63자이고, 처음과 끝은 소문자나 숫자여야 합니다."
        listOf("Report-Bucket", "ab", "a".repeat(64), "-bucket", "bucket-", "my_bucket", "my..bucket", "192.168.0.1", "버킷/news/")
            .forEach { assertEquals(bucketReason, ObjectStorageLocation.problem(it), it) }

        assertEquals("s3://를 빼고 버킷 이름부터 입력해야 합니다.", ObjectStorageLocation.problem("s3://gscode-report-bucket/news/"))
        assertNotNull(ObjectStorageLocation.problem("gscode-report-bucket/"))
        assertNotNull(ObjectStorageLocation.problem("gscode-report-bucket//news"))
        assertNotNull(ObjectStorageLocation.problem("gscode-report-bucket/news\u0000"))
        assertNotNull(ObjectStorageLocation.problem("gscode-report-bucket/" + "a".repeat(ObjectStorageLocation.MAX_PATH_BYTES + 1)))
        assertNull(ObjectStorageLocation.problem("gscode-report-bucket/" + "a".repeat(ObjectStorageLocation.MAX_PATH_BYTES)))
    }

    companion object {
        val JSON_SCHEMA =
            """
            {
              "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "required": ["date"],
              "properties": {
                "date": {"type": "string", "format": "date", "description": "기준일"},
                "amount": {"type": "number"}
              }
            }
            """.trimIndent()

        val XSD =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <xs:element name="report"><xs:complexType><xs:sequence>
                <xs:element name="title" type="xs:string"/>
              </xs:sequence></xs:complexType></xs:element>
            </xs:schema>
            """.trimIndent()

        val AVRO =
            """
            {"type": "record", "name": "DailySales", "fields": [{"name": "date", "type": "string"}, {"name": "amount", "type": "double"}]}
            """.trimIndent()
    }
}
