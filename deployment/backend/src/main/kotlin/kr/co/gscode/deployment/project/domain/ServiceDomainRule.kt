package kr.co.gscode.deployment.project.domain

/**
 * 프로젝트 도메인(서비스 주소의 앞부분) 규칙입니다.
 * 공개 주소 `{domain}.{기본 도메인}`, 개발 주소 `{domain}-dev.{기본 도메인}`과 Kubernetes 리소스 이름(RFC 1123)에 쓰입니다.
 */
object ServiceDomainRule {
    /** 영문 소문자로 시작하고, 영문 소문자·숫자·하이픈 3~30자이며, 하이픈으로 끝나지 않습니다. */
    private val FORMAT = Regex("^[a-z][a-z0-9-]{1,28}[a-z0-9]$")

    /** 플랫폼이 쓰는 서브도메인입니다. */
    private val RESERVED = setOf("www", "api", "auth", "admin", "mcp")

    /** 개발 주소에 붙는 접미사입니다. 이 접미사로 끝나는 도메인을 허용하면 다른 앱의 개발 주소와 겹칩니다. */
    private const val DEV_SUFFIX = "-dev"

    fun check(domain: String): DomainProblem? =
        when {
            !FORMAT.matches(domain) -> DomainProblem.INVALID_FORMAT
            domain in RESERVED || domain.endsWith(DEV_SUFFIX) -> DomainProblem.RESERVED
            else -> null
        }
}

enum class DomainProblem(
    val message: String,
) {
    INVALID_FORMAT("영문 소문자·숫자·하이픈 3~30자로 쓰고, 영문 소문자로 시작해 영문 소문자나 숫자로 끝나야 합니다."),
    RESERVED("플랫폼이 쓰는 이름이거나 -dev로 끝나는 도메인은 쓸 수 없습니다."),
}
