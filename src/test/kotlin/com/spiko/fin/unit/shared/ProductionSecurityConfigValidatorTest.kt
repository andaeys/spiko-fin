package com.spiko.fin.unit.shared

import com.spiko.fin.shared.config.ProductionSecurityConfigValidator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.mock.env.MockEnvironment

@DisplayName("ProductionSecurityConfigValidator Unit Tests")
class ProductionSecurityConfigValidatorTest {
    private val contextRunner =
        ApplicationContextRunner()
            .withUserConfiguration(ProductionSecurityConfigValidator::class.java)

    @Test
    fun `accepts prod environment when all required secrets are configured`() {
        val env = completeProdEnvironment()
        val validator = ProductionSecurityConfigValidator(env)

        assertThatCode { validator.afterSingletonsInstantiated() }
            .doesNotThrowAnyException()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "spring.datasource.password",
            "spring.data.redis.password",
            "spiko.security.jwt.public-key-pem",
            "spiko.security.jwt.private-key-pem",
        ],
    )
    fun `rejects missing or blank required secret without leaking configured secret values`(missingProperty: String) {
        val env = completeProdEnvironment().withProperty(missingProperty, "   ")
        val validator = ProductionSecurityConfigValidator(env)

        assertThatThrownBy { validator.afterSingletonsInstantiated() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(missingProperty)
            .hasMessageNotContaining(DB_PASSWORD_VALUE)
            .hasMessageNotContaining(REDIS_PASSWORD_VALUE)
            .hasMessageNotContaining(PUBLIC_KEY_VALUE)
            .hasMessageNotContaining(PRIVATE_KEY_VALUE)
    }

    @Test
    fun `rejects when all required secrets are absent`() {
        val validator = ProductionSecurityConfigValidator(MockEnvironment())

        assertThatThrownBy { validator.afterSingletonsInstantiated() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("spring.datasource.password")
            .hasMessageContaining("spring.data.redis.password")
            .hasMessageContaining("spiko.security.jwt.public-key-pem")
            .hasMessageContaining("spiko.security.jwt.private-key-pem")
    }

    @Test
    fun `validator bean is only registered under prod profile`() {
        contextRunner
            .withPropertyValues("spring.profiles.active=local")
            .run { context ->
                assertThat(context).doesNotHaveBean(ProductionSecurityConfigValidator::class.java)
            }

        contextRunner
            .withPropertyValues(
                "spring.profiles.active=prod",
                "spring.datasource.password=$DB_PASSWORD_VALUE",
                "spring.data.redis.password=$REDIS_PASSWORD_VALUE",
                "spiko.security.jwt.public-key-pem=$PUBLIC_KEY_VALUE",
                "spiko.security.jwt.private-key-pem=$PRIVATE_KEY_VALUE",
            ).run { context ->
                assertThat(context).hasSingleBean(ProductionSecurityConfigValidator::class.java)
            }

        contextRunner
            .withPropertyValues("spring.profiles.active=prod")
            .run { context ->
                assertThat(context.startupFailure)
                    .isInstanceOf(IllegalStateException::class.java)
                    .hasMessageContaining("spring.datasource.password")
            }
    }

    private fun completeProdEnvironment(): MockEnvironment =
        MockEnvironment()
            .withProperty("spring.datasource.password", DB_PASSWORD_VALUE)
            .withProperty("spring.data.redis.password", REDIS_PASSWORD_VALUE)
            .withProperty("spiko.security.jwt.public-key-pem", PUBLIC_KEY_VALUE)
            .withProperty("spiko.security.jwt.private-key-pem", PRIVATE_KEY_VALUE)

    companion object {
        private const val DB_PASSWORD_VALUE = "super-secret-db-pass"
        private const val REDIS_PASSWORD_VALUE = "super-secret-redis-pass"
        private const val PUBLIC_KEY_VALUE = "dummy-public-key-pem-sentinel"
        private const val PRIVATE_KEY_VALUE = "dummy-private-key-pem-sentinel"
    }
}
