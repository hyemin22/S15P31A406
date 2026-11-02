package kr.co.gscode.deployment.datasource.domain

import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 데이터 모양 원문(`data_source.data_schema`)의 형식입니다. DB 타입 `data_schema_format`과 값이 같아야 합니다.
 * 원문은 자유 형식이라 형식 표시로 AI 에이전트가 어떤 파서로 읽을지 정합니다.
 */
enum class DataSchemaFormat { JSON_SCHEMA, XSD, AVRO, OTHER }

/**
 * 관리자가 넣은 데이터 모양 원문의 형식을 판별하고, 그 형식의 문서로 읽히는지만 확인합니다(S15P31A406-426).
 * 메타스키마(JSON Schema·XSD·Avro 규칙)는 검사하지 않습니다. 새 라이브러리 없이 Jackson과 JDK XML 파서만 씁니다.
 */
object DataSchemas {
    /** 원문 상한(UTF-8 1MB)입니다. */
    const val MAX_BYTES = 1_048_576

    private val jsonMapper: JsonMapper =
        JsonMapper
            .builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()

    /** `xs:schema`·`xsd:schema` 시작 태그 */
    private val XSD_ROOT = Regex("""<\s*(xs|xsd):schema\b""")

    /** XML Schema 네임스페이스 선언. 인스턴스 문서가 쓰는 `XMLSchema-instance`는 빼려고 따옴표까지 맞춥니다. */
    private val XSD_NAMESPACE = Regex("""xmlns(:[\w.-]+)?\s*=\s*["']http://www\.w3\.org/2001/XMLSchema["']""")

    private val DOCTYPE = Regex("""<!DOCTYPE""", RegexOption.IGNORE_CASE)

    /**
     * 원문으로 형식을 정합니다. 관리자가 형식을 고르지 않았을 때 씁니다.
     * JSON이고 `$schema`가 있으면 JSON Schema, XML Schema면 XSD, `type: record`와 `fields`가 있으면 Avro, 그 밖은 OTHER입니다.
     */
    fun detect(text: String): DataSchemaFormat {
        val trimmed = text.trim()
        if (trimmed.startsWith("<")) {
            return if (XSD_ROOT.containsMatchIn(trimmed) ||
                XSD_NAMESPACE.containsMatchIn(trimmed)
            ) {
                DataSchemaFormat.XSD
            } else {
                DataSchemaFormat.OTHER
            }
        }
        val json = readJson(trimmed) ?: return DataSchemaFormat.OTHER
        return when {
            !json.isObject -> DataSchemaFormat.OTHER
            json.has("\$schema") -> DataSchemaFormat.JSON_SCHEMA
            json.path("type").isString && json.path("type").asString() == "record" && json.path("fields").isArray -> DataSchemaFormat.AVRO
            else -> DataSchemaFormat.OTHER
        }
    }

    /** 원문이 [format]의 문서로 읽히지 않으면 이유를, 읽히면 null을 돌려줍니다. 크기 상한도 여기서 봅니다. */
    fun problem(
        text: String,
        format: DataSchemaFormat,
    ): String? {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return "1MB 이하로 입력해야 합니다."
        return when (format) {
            DataSchemaFormat.JSON_SCHEMA, DataSchemaFormat.AVRO -> jsonProblem(text)
            DataSchemaFormat.XSD -> xmlProblem(text)
            DataSchemaFormat.OTHER -> null
        }
    }

    private fun readJson(text: String): JsonNode? =
        try {
            jsonMapper.readTree(text)
        } catch (e: JacksonException) {
            null
        }

    private fun jsonProblem(text: String): String? =
        try {
            jsonMapper.readTree(text)
            null
        } catch (e: JacksonException) {
            val location =
                e.location
                    ?.takeIf { it.lineNr > 0 }
                    ?.let { " (${it.lineNr}행 ${it.columnNr}열)" }
                    .orEmpty()
            "올바른 JSON이 아닙니다$location. 형식을 다시 확인하거나 형식을 「기타」로 고르세요."
        }

    /** DTD와 외부 엔티티를 막은 JDK 파서로 읽어 봅니다(XXE 방지). DOCTYPE이 있으면 읽기 전에 거절합니다. */
    private fun xmlProblem(text: String): String? {
        if (DOCTYPE.containsMatchIn(text)) return "DTD(<!DOCTYPE>)는 넣을 수 없습니다. DOCTYPE 선언을 지워 주세요."
        return try {
            val builder = secureFactory().newDocumentBuilder()
            builder.setErrorHandler(ThrowingErrorHandler)
            builder.parse(InputSource(StringReader(text)))
            null
        } catch (e: SAXParseException) {
            "올바른 XML이 아닙니다 (${e.lineNumber}행 ${e.columnNumber}열). 형식을 다시 확인하거나 형식을 「기타」로 고르세요."
        } catch (e: SAXException) {
            "올바른 XML이 아닙니다. 형식을 다시 확인하거나 형식을 「기타」로 고르세요."
        }
    }

    private fun secureFactory(): DocumentBuilderFactory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }

    /** 기본 오류 처리기는 표준 오류에 찍기만 하므로, 경고가 아닌 오류는 예외로 바꿉니다. */
    private object ThrowingErrorHandler : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit

        override fun error(exception: SAXParseException): Unit = throw exception

        override fun fatalError(exception: SAXParseException): Unit = throw exception
    }
}

/**
 * 오브젝트 스토리지 데이터 소스의 `key`를 버킷과 버킷 안 경로로 나눈 값입니다.
 * `key`는 버킷(`gscode-report-bucket`), 폴더(`gscode-report-bucket/news/`, 끝 `/`는 그 아래 전체), 파일(`gscode-report-bucket/news/2026/a.xml`) 중 하나입니다.
 */
data class ObjectStorageLocation(
    val bucket: String,
    /** 버킷 안 경로입니다. 버킷 전체면 null이고, `/`로 끝나면 폴더입니다. */
    val path: String?,
) {
    companion object {
        /** S3 버킷 이름 규칙: 소문자·숫자·`-`·`.`, 3~63자, 처음과 끝은 소문자나 숫자 */
        private val BUCKET = Regex("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$")
        private val IP_ADDRESS = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /** S3 객체 키 상한(UTF-8 1024바이트)입니다. */
        const val MAX_PATH_BYTES = 1024

        /** 저장된 `key`를 나눕니다. 형식 검사는 [problem]이 등록·수정 때 하므로 여기서는 첫 `/`에서 자르기만 합니다. */
        fun of(key: String): ObjectStorageLocation {
            val slash = key.indexOf('/')
            if (slash < 0) return ObjectStorageLocation(key, null)
            return ObjectStorageLocation(key.substring(0, slash), key.substring(slash + 1).ifEmpty { null })
        }

        /** 오브젝트 스토리지 `key`가 규칙에 맞지 않으면 이유를, 맞으면 null을 돌려줍니다. */
        fun problem(key: String): String? {
            if (key.startsWith("s3://", ignoreCase = true)) return "s3://를 빼고 버킷 이름부터 입력해야 합니다."
            val slash = key.indexOf('/')
            val bucket = if (slash < 0) key else key.substring(0, slash)
            if (!BUCKET.matches(bucket) || ".." in bucket || IP_ADDRESS.matches(bucket)) {
                return "버킷 이름은 소문자·숫자·하이픈(-)·마침표(.)로 3~63자이고, 처음과 끝은 소문자나 숫자여야 합니다."
            }
            if (slash < 0) return null
            val path = key.substring(slash + 1)
            return when {
                path.isEmpty() -> "버킷 전체면 끝의 /를 빼고, 폴더나 파일이면 버킷 뒤에 경로를 입력해야 합니다."
                path.startsWith("/") || "//" in path -> "경로에 빈 폴더 이름(//)을 넣을 수 없습니다."
                path.any { it.isISOControl() } -> "경로에 제어 문자를 넣을 수 없습니다."
                path.toByteArray(Charsets.UTF_8).size > MAX_PATH_BYTES -> "경로는 UTF-8 1024바이트 이하로 입력해야 합니다."
                else -> null
            }
        }
    }
}
