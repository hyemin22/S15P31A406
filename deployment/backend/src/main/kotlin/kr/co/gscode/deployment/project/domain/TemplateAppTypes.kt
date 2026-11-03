package kr.co.gscode.deployment.project.domain

/**
 * 템플릿마다 정해진 앱 타입입니다(S15P31A406-340). template 테이블에는 타입 칸이 없어 템플릿 이름으로 맞춥니다.
 * 포털(`deployment/frontend/src/api/template.ts`)과 Jenkins 검사(G-04, `infra/jenkins/ci/checks/structure.sh`)도 같은 짝을 씁니다.
 * `FE_ONLY`(SSR 템플릿 없음)와 `FE_BE_DB`(pod 안 DB)는 지난 기록용이라 새 프로젝트에 쓰지 않습니다.
 */
object TemplateAppTypes {
    private val BY_TEMPLATE_NAME = mapOf("frontend" to AppType.STATIC_WEBSITE, "fullstack" to AppType.FE_BE)

    /** 템플릿 이름에 맞는 앱 타입입니다. 대응이 없는 템플릿이면 null입니다. */
    fun of(templateName: String): AppType? = BY_TEMPLATE_NAME[templateName]
}
