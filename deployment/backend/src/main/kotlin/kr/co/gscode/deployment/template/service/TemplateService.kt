package kr.co.gscode.deployment.template.service

import kr.co.gscode.deployment.template.domain.TemplateStatus
import kr.co.gscode.deployment.template.dto.TemplateResponse
import kr.co.gscode.deployment.template.repository.TemplateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class TemplateService(
    private val templateRepository: TemplateRepository,
) {
    /** TMPL-01 템플릿 목록. 지원이 끝난(DEPRECATED) 템플릿은 새 프로젝트에 쓸 수 없으므로 빼고, 등록한 순서로 보여 줍니다. */
    fun listActive(): List<TemplateResponse> =
        templateRepository.findAllByStatusOrderByIdAsc(TemplateStatus.ACTIVE).map(TemplateResponse::of)
}
