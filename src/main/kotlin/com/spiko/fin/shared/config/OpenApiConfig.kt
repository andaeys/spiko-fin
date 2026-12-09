package com.spiko.fin.shared.config

import com.spiko.fin.shared.web.CurrentUser
import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.parameters.Parameter
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Springdoc OpenAPI 3.1 configuration documenting RS256 Bearer JWT authentication
 * and the reusable Idempotency-Key header for mutating financial endpoints.
 */
@Configuration
class OpenApiConfig {
    init {
        SpringDocUtils.getConfig().addAnnotationsToIgnore(CurrentUser::class.java)
    }

    @Bean
    fun spikoOpenApi(): OpenAPI {
        val bearerScheme =
            SecurityScheme()
                .name(SECURITY_SCHEME_BEARER)
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("RS256 signed JWT access token issued by /api/v1/auth/login")

        val idempotencyHeader =
            Parameter()
                .`in`("header")
                .name(HEADER_IDEMPOTENCY_KEY)
                .required(true)
                .description(
                    "Unique client-generated UUID/ULID (max 64 chars) preventing duplicate financial execution",
                ).schema(StringSchema().maxLength(MAX_IDEMPOTENCY_KEY_LENGTH))

        return OpenAPI()
            .info(
                Info()
                    .title("spiko-fin Investment Platform API")
                    .version("v1")
                    .description(
                        "Multi-product investment fintech backend with ACID double-entry accounting, " +
                            "transactional idempotency, and OpenTelemetry observability.",
                    ),
            ).components(
                Components()
                    .addSecuritySchemes(SECURITY_SCHEME_BEARER, bearerScheme)
                    .addParameters(HEADER_IDEMPOTENCY_KEY, idempotencyHeader),
            ).addSecurityItem(SecurityRequirement().addList(SECURITY_SCHEME_BEARER))
    }

    companion object {
        const val SECURITY_SCHEME_BEARER = "bearerAuth"
        const val HEADER_IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val MAX_IDEMPOTENCY_KEY_LENGTH = 64
    }
}
