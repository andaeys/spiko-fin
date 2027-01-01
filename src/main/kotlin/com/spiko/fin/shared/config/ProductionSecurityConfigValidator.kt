package com.spiko.fin.shared.config

import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Fail-fast production configuration guard verifying that mandatory database, Redis,
 * and RS256 JWT secrets are explicitly configured before serving traffic.
 *
 * Secret values are never logged or included in exception messages.
 */
@Component
@Profile("prod")
class ProductionSecurityConfigValidator(
    private val environment: Environment,
) : SmartInitializingSingleton {
    override fun afterSingletonsInstantiated() {
        val missingProperties =
            REQUIRED_SECRET_PROPERTIES.filter { propertyName ->
                environment.getProperty(propertyName).isNullOrBlank()
            }
        check(missingProperties.isEmpty()) {
            "Missing required production security configuration properties: ${missingProperties.joinToString(", ")}"
        }
    }

    companion object {
        val REQUIRED_SECRET_PROPERTIES =
            listOf(
                "spring.datasource.password",
                "spring.data.redis.password",
                "spiko.security.jwt.public-key-pem",
                "spiko.security.jwt.private-key-pem",
            )
    }
}
