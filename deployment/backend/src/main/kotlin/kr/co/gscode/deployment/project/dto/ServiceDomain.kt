package kr.co.gscode.deployment.project.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kr.co.gscode.deployment.project.domain.ServiceDomainRule
import kotlin.reflect.KClass

/** [ServiceDomainRule]을 어기면 검증에 실패합니다. 빈 값은 `@NotBlank`가 따로 확인합니다. */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [ServiceDomainValidator::class])
annotation class ServiceDomain(
    val message: String = "",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class ServiceDomainValidator : ConstraintValidator<ServiceDomain, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        if (value.isNullOrBlank()) return true
        val problem = ServiceDomainRule.check(value) ?: return true
        context.disableDefaultConstraintViolation()
        context.buildConstraintViolationWithTemplate(problem.message).addConstraintViolation()
        return false
    }
}
