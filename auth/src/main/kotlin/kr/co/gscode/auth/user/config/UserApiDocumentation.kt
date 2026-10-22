package kr.co.gscode.auth.user.config

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType
import io.swagger.v3.oas.annotations.security.SecurityScheme
import org.springframework.context.annotation.Configuration

@Configuration
@SecurityScheme(name = "platformBearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class UserApiDocumentation
