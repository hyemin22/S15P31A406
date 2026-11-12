package kr.co.gscode.deployment.global.web

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RequestTextTest {
    @Test
    fun `쿼리는 NUL·잘못된 UTF-8·깨진 퍼센트 인코딩이 든 첫 파라미터 이름을 돌려준다`() {
        assertNull(RequestText.invalidQueryParameter(null))
        assertNull(RequestText.invalidQueryParameter(""))
        assertNull(RequestText.invalidQueryParameter("keyword=%EC%9C%A0%EB%A5%98+a&page=1&flag&empty="))

        assertEquals("keyword", RequestText.invalidQueryParameter("page=1&keyword=a%00b"))
        assertEquals("keyword", RequestText.invalidQueryParameter("keyword=a%C3%28b"))
        assertEquals("keyword", RequestText.invalidQueryParameter("keyword=%FF"))
        assertEquals("keyword", RequestText.invalidQueryParameter("keyword=%E"))
        assertEquals("keyword", RequestText.invalidQueryParameter("keyword=%ZZ"))
        assertEquals("query", RequestText.invalidQueryParameter("a%00=1"))
    }

    @Test
    fun `경로는 퍼센트 인코딩을 풀어 NUL과 잘못된 UTF-8을 찾는다`() {
        assertNull(RequestText.invalidPercentEncoded("/api/v1/rules/a%20b+c", plusIsSpace = false))
        assertEquals("/a%00", RequestText.invalidPercentEncoded("/a%00", plusIsSpace = false))
        assertEquals("/a%C3", RequestText.invalidPercentEncoded("/a%C3", plusIsSpace = false))
    }

    @Test
    fun `JSON은 NUL 바이트와 이스케이프만 찾고 역슬래시를 이스케이프한 글자는 넘긴다`() {
        assertTrue(RequestText.containsJsonNul(json("""{"a":"x\u0000y"}""")))
        assertTrue(RequestText.containsJsonNul(json("""{"a":"x\\\u0000y"}""")))
        assertTrue(RequestText.containsJsonNul(byteArrayOf('{'.code.toByte(), 0, '}'.code.toByte())))

        assertFalse(RequestText.containsJsonNul(json("""{"a":"x\\u0000y"}""")))
        assertFalse(RequestText.containsJsonNul(json("""{"a":"x\u0001y"}""")))
        assertFalse(RequestText.containsJsonNul(json("""{"a":"x\u00""")))
        assertFalse(RequestText.containsJsonNul(json("""{"a":"A \n 유류"}""")))
        assertFalse(RequestText.containsJsonNul(json("""{"a":"끝\\"}""")))
    }

    private fun json(text: String) = text.toByteArray()
}
