package proov.global.config

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springdoc.core.customizers.PropertyCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import proov.global.common.validation.ValidEnum

@Configuration
@Profile("!prod")
class SwaggerConfig {

    @Bean
    fun enumPropertyCustomizer(): PropertyCustomizer {
        return PropertyCustomizer { property, annotatedType ->
            // @ValidEnum에 등록한 enum에서 문서의 허용값도 가져와 DTO에 같은 목록을 두 번 적지 않는다.
            val validEnum = annotatedType.ctxAnnotations.orEmpty().filterIsInstance<ValidEnum>().firstOrNull()
            if (validEnum != null) {
                property.enum = validEnum.enumClass.java.enumConstants.map { it.name }
            }
            property
        }
    }

    @Bean
    fun openApi(): OpenAPI {
        return OpenAPI()
            .info(
                Info()
                    .title("Proov API")
                    .description("Proov 서버 API 문서입니다.")
                    .version("v1"),
            )
            .components(
                Components().addSecuritySchemes(
                    BEARER_AUTH_SCHEME,
                    bearerScheme(),
                ),
            )
            .addSecurityItem(SecurityRequirement().addList(BEARER_AUTH_SCHEME))
    }

    private fun bearerScheme(): SecurityScheme {
        return SecurityScheme()
            .type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT")
    }

    companion object {
        private const val BEARER_AUTH_SCHEME = "bearer"
    }
}
