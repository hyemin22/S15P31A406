package kr.co.gscode.deployment.mcp

import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/** text와 structuredContent가 중복되는 전송 결과 전체를 바이트로 제한해 1만 토큰 상한보다 보수적으로 자릅니다. */
@Component
class McpResponsePolicy(
    private val mapper: JsonMapper,
) {
    fun error(
        code: String,
        message: String,
        hint: String,
        retryable: Boolean,
        portalUrl: String? = null,
        retryAfterSeconds: Int? = null,
        fields: JsonNode? = null,
    ): McpToolResult {
        val root = mapper.createObjectNode()
        val error =
            root
                .putObject(
                    "error",
                ).put("code", code)
                .put("message", message.take(500))
                .put("hint", hint)
                .put("retryable", retryable)
        portalUrl?.let { error.put("portalUrl", it) }
        retryAfterSeconds?.let { error.put("retryAfterSeconds", it) }
        fields?.takeIf { it.isArray }?.let { error.set("fields", it) }
        return bounded(root, true, "$code ${message.take(500)}")
    }

    /** [truncatedHint]는 응답을 잘랐을 때만 `truncatedHint`로 덧붙이는 도구별 안내입니다([McpApi.truncatedHint]). */
    fun success(
        json: JsonNode,
        truncatedHint: String? = null,
    ): McpToolResult = bounded(json, false, truncatedHint = truncatedHint)

    private fun bounded(
        json: JsonNode,
        isError: Boolean,
        prefix: String? = null,
        truncatedHint: String? = null,
    ): McpToolResult {
        val root = mapper.readTree(mapper.writeValueAsString(json))
        val objectRoot = root as? ObjectNode ?: mapper.createObjectNode().set("data", root)

        fun result() = McpToolResult(isError, listOfNotNull(prefix, mapper.writeValueAsString(objectRoot)).joinToString("\n"), objectRoot)
        while (wireSize(result()) > MAX_WIRE_BYTES) {
            objectRoot.put("truncated", true)
            truncatedHint?.let { objectRoot.put("truncatedHint", it) }
            if (!shrink(objectRoot)) {
                return error("ERR-MCP-03", "도구 응답이 너무 큽니다.", "검색 범위나 목록 개수를 줄여 조회하거나 포털에서 확인하세요.", false)
            }
        }
        return result()
    }

    private fun wireSize(result: McpToolResult): Int =
        mapper
            .writeValueAsBytes(
                mapOf(
                    "content" to listOf(mapOf("type" to "text", "text" to result.text)),
                    "structuredContent" to result.structured,
                    "isError" to result.isError,
                ),
            ).size

    private fun shrink(root: ObjectNode): Boolean {
        val strings = mutableListOf<Pair<ObjectNode, String>>()
        val arrays = mutableListOf<ArrayNode>()

        fun visit(node: JsonNode) {
            when (node) {
                is ObjectNode ->
                    node.properties().forEach { (name, child) ->
                        if (child is ArrayNode &&
                            name in setOf("data", "rules", "projects", "failures", "warnings", "items", "fields", "entries")
                        ) {
                            arrays += child
                        }
                        if (child.isString && child.asString().length > 256) strings += node to name else visit(child)
                    }
                is ArrayNode -> {
                    node.values().forEach(::visit)
                }
            }
        }
        visit(root)
        strings.maxByOrNull { (parent, key) -> parent.path(key).asString().length }?.let { (parent, key) ->
            val text = parent.path(key).asString()
            // 빌드 로그(DEP-10)는 실패 원인이 끝에 있으므로 뒷부분을 남깁니다.
            parent.put(key, if (key in TAIL_KEYS) "…" + text.takeLast(text.length / 2) else text.take(text.length / 2) + "…")
            return true
        }
        arrays.filter { it.size() > 1 }.maxByOrNull { it.size() }?.let {
            it.remove(it.size() - 1)
            return true
        }
        return false
    }

    companion object {
        const val MAX_WIRE_BYTES = 9_000

        /** 줄일 때 앞부분을 버리고 뒷부분을 남길 문자열 필드입니다. */
        private val TAIL_KEYS = setOf("log")
    }
}
