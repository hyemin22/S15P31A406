package kr.co.gscode.deployment.mcp

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.MethodParameter
import org.springframework.http.HttpMethod
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ValueConstants
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.mvc.method.RequestMappingInfo
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.kotlinFunction

/**
 * [McpApi]을 단 컨트롤러 메서드에서 MCP 도구 목록을 만듭니다. 도구를 따로 정의하지 않으므로 API를 고치면 도구도 함께 바뀝니다.
 *
 * - 경로 변수와 요청 파라미터, 요청 본문의 필드를 모두 도구 입력의 최상위 속성으로 펼칩니다.
 * - 필수 여부는 경로 변수, `required` 요청 파라미터, 본문의 `@NotBlank`·`@NotNull`·`@NotEmpty`로 정합니다. 본문 안의 data class 필드도 같은 규칙으로 펼칩니다.
 * - 설명은 springdoc의 `@Schema(description)`이 있으면 씁니다.
 */
@Component
class McpToolRegistry(
    @Qualifier("requestMappingHandlerMapping") private val handlerMapping: RequestMappingHandlerMapping,
    private val jsonMapper: JsonMapper,
) {
    val tools: List<McpToolDefinition> by lazy {
        handlerMapping.handlerMethods
            .mapNotNull { (info, method) -> method.getMethodAnnotation(McpApi::class.java)?.let { define(it, info, method) } }
            .sortedBy { it.name }
            .also { tools ->
                val duplicated = tools.groupBy { it.name }.filterValues { it.size > 1 }.keys
                check(duplicated.isEmpty()) { "MCP 도구 이름이 겹칩니다: $duplicated" }
            }
    }

    fun find(name: String): McpToolDefinition? = tools.firstOrNull { it.name == name }

    private fun define(
        tool: McpApi,
        info: RequestMappingInfo,
        method: HandlerMethod,
    ): McpToolDefinition {
        val httpMethod =
            HttpMethod.valueOf(
                info.methodsCondition.methods
                    .single()
                    .name,
            )
        val path = checkNotNull(info.pathPatternsCondition).patternValues.single()
        val kotlinParameters =
            method.method.kotlinFunction
                ?.parameters
                ?.drop(1)
                .orEmpty()
        val inputs = mutableListOf<McpInput>()
        method.methodParameters.forEachIndexed { index, parameter ->
            val type = kotlinParameters.getOrNull(index)?.type ?: return@forEachIndexed
            parameter.getParameterAnnotation(PathVariable::class.java)?.let {
                inputs += McpInput(parameterName(it.name, it.value, parameter), McpInput.Location.PATH, type, true, describe(parameter))
            }
            parameter.getParameterAnnotation(RequestParam::class.java)?.let {
                val required = it.required && it.defaultValue == ValueConstants.DEFAULT_NONE && !type.isMarkedNullable
                inputs +=
                    McpInput(parameterName(it.name, it.value, parameter), McpInput.Location.QUERY, type, required, describe(parameter))
            }
            if (parameter.hasParameterAnnotation(RequestBody::class.java)) inputs += bodyInputs(type)
        }
        return McpToolDefinition(tool, httpMethod, path, inputs, inputSchema(inputs))
    }

    /** 본문 클래스의 생성자 인자를 입력으로 펼칩니다. 필수 여부는 필드의 검증 어노테이션을 봅니다. */
    private fun bodyInputs(type: KType): List<McpInput> {
        val bodyClass = type.classifier as KClass<*>
        return checkNotNull(bodyClass.primaryConstructor) { "본문 클래스에 기본 생성자가 없습니다: $bodyClass" }
            .parameters
            .map { parameter ->
                val name = checkNotNull(parameter.name)
                val field = runCatching { bodyClass.java.getDeclaredField(name) }.getOrNull()
                val required = REQUIRED_ANNOTATIONS.any { field?.isAnnotationPresent(it) == true }
                McpInput(name, McpInput.Location.BODY, parameter.type, required, field?.getAnnotation(Schema::class.java)?.description)
            }
    }

    private fun inputSchema(inputs: List<McpInput>): ObjectNode {
        val schema = jsonMapper.createObjectNode().put("type", "object")
        val properties = schema.putObject("properties")
        inputs.forEach { input ->
            val property = schemaOf(input.type)
            input.description?.takeIf { it.isNotBlank() }?.let { property.put("description", it) }
            properties.set(input.name, property)
        }
        val required = schema.putArray("required")
        inputs.filter { it.required }.forEach { required.add(it.name) }
        schema.put("additionalProperties", false)
        return schema
    }

    private fun schemaOf(type: KType): ObjectNode {
        val node = jsonMapper.createObjectNode()
        val classifier = type.classifier as? KClass<*> ?: return node.put("type", "string")
        when {
            classifier == String::class -> node.put("type", "string")
            classifier == Boolean::class -> node.put("type", "boolean")
            classifier in INTEGER_TYPES -> node.put("type", "integer")
            classifier.isSubclassOf(Number::class) -> node.put("type", "number")
            classifier.java.isEnum -> {
                node.put("type", "string")
                val values = node.putArray("enum")
                classifier.java.enumConstants.forEach { values.add((it as Enum<*>).name) }
            }
            classifier.isSubclassOf(Collection::class) -> {
                node.put("type", "array")
                type.arguments
                    .firstOrNull()
                    ?.type
                    ?.let { node.set("items", schemaOf(it)) }
            }
            // 본문 안의 객체(예: DEP-02 accessScope)도 필드와 필수 여부를 알려 줍니다.
            classifier.isData -> return inputSchema(bodyInputs(type))
            else -> node.put("type", "object")
        }
        return node
    }

    private fun parameterName(
        name: String,
        value: String,
        parameter: MethodParameter,
    ): String = name.ifBlank { value }.ifBlank { checkNotNull(parameter.parameterName) }

    private fun describe(parameter: MethodParameter): String? = parameter.getParameterAnnotation(Schema::class.java)?.description

    private companion object {
        val REQUIRED_ANNOTATIONS = listOf(NotBlank::class.java, NotNull::class.java, NotEmpty::class.java)
        val INTEGER_TYPES = setOf(Int::class, Long::class, Short::class)
    }
}

/** MCP 도구 하나입니다. [path]의 `{변수}`는 경로 입력으로 채웁니다. */
data class McpToolDefinition(
    val annotation: McpApi,
    val httpMethod: HttpMethod,
    val path: String,
    val inputs: List<McpInput>,
    val inputSchema: ObjectNode,
) {
    val name: String
        get() = annotation.name
}

/** 도구 입력 하나와 그 값을 API 요청의 어디(경로, 쿼리, 본문)에 넣을지입니다. */
data class McpInput(
    val name: String,
    val location: Location,
    val type: KType,
    val required: Boolean,
    val description: String?,
) {
    enum class Location { PATH, QUERY, BODY }
}
