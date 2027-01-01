package com.spiko.fin.shared.config

import com.spiko.fin.shared.web.CorrelationIdFilter
import com.spiko.fin.shared.web.RateLimitingFilter
import com.spiko.fin.shared.web.RequestBodySizeLimitFilter
import com.spiko.fin.shared.web.RestAccessDeniedHandler
import com.spiko.fin.shared.web.RestAuthenticationEntryPoint
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Stateless RS256 OAuth2 Resource Server + RBAC security configuration.
 * All authentication and authorization failures emit the unified [com.spiko.fin.shared.web.ApiResponse] envelope.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfig(
    private val authenticationEntryPoint: RestAuthenticationEntryPoint,
    private val accessDeniedHandler: RestAccessDeniedHandler,
    private val jwtDecoder: JwtDecoder,
    private val rateLimitingFilter: RateLimitingFilter,
    private val requestBodySizeLimitFilter: RequestBodySizeLimitFilter,
) {
    /**
     * Prevents Servlet container double-registration so [RequestBodySizeLimitFilter] executes
     * strictly inside Spring Security's filter chain before authentication and rate limiting.
     */
    @Bean
    fun requestBodySizeLimitFilterRegistration(
        filter: RequestBodySizeLimitFilter,
    ): FilterRegistrationBean<RequestBodySizeLimitFilter> = FilterRegistrationBean(filter).apply { isEnabled = false }

    /**
     * Prevents Servlet container double-registration so [RateLimitingFilter] executes strictly
     * inside Spring Security's filter chain after Bearer JWT authentication.
     */
    @Bean
    fun rateLimitingFilterRegistration(filter: RateLimitingFilter): FilterRegistrationBean<RateLimitingFilter> =
        FilterRegistrationBean(filter).apply { isEnabled = false }

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain =
        http
            .csrf { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .exceptionHandling { exceptions ->
                exceptions.authenticationEntryPoint(authenticationEntryPoint)
                exceptions.accessDeniedHandler(accessDeniedHandler)
            }.headers { headers ->
                headers.frameOptions { it.deny() }
                headers.contentTypeOptions { }
                headers.referrerPolicy { it.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER) }
                headers.cacheControl { }
            }.oauth2ResourceServer { oauth2 ->
                oauth2.authenticationEntryPoint(authenticationEntryPoint)
                oauth2.accessDeniedHandler(accessDeniedHandler)
                oauth2.jwt { jwt ->
                    jwt.decoder(jwtDecoder)
                    jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())
                }
            }.addFilterBefore(requestBodySizeLimitFilter, BearerTokenAuthenticationFilter::class.java)
            .addFilterAfter(MdcUserContextFilter(), BearerTokenAuthenticationFilter::class.java)
            .addFilterBefore(rateLimitingFilter, AuthorizationFilter::class.java)
            .authorizeHttpRequests(::configureAuthorization)
            .build()

    private fun configureAuthorization(
        auth: org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer<
            HttpSecurity,
        >.AuthorizationManagerRequestMatcherRegistry,
    ) {
        auth
            .requestMatchers(
                "/actuator/health",
                "/actuator/health/**",
                "/v3/api-docs/**",
                "/swagger-ui/**",
                "/swagger-ui.html",
            ).permitAll()
            .requestMatchers(
                "/actuator/info",
                "/actuator/metrics",
                "/actuator/metrics/**",
            ).hasRole(ROLE_ADMIN)
            .requestMatchers(
                HttpMethod.POST,
                "/api/v1/auth/register",
                "/api/v1/auth/login",
                "/api/v1/auth/refresh",
            ).permitAll()
            .requestMatchers(HttpMethod.POST, "/api/v1/auth/logout")
            .authenticated()
            .requestMatchers(HttpMethod.GET, "/api/v1/auth/me")
            .authenticated()
            .requestMatchers("/api/v1/admin/ledger/**")
            .hasAnyRole(ROLE_ADMIN, ROLE_AUDITOR)
            .requestMatchers("/api/v1/admin/**")
            .hasRole(ROLE_ADMIN)
            .requestMatchers(
                "/api/v1/accounts/**",
                "/api/v1/orders/**",
                "/api/v1/portfolio/**",
                "/api/v1/ledger/**",
            ).hasRole(ROLE_INVESTOR)
            .anyRequest()
            .authenticated()
    }

    @Bean
    fun jwtAuthenticationConverter(): JwtAuthenticationConverter {
        val authoritiesConverter =
            JwtGrantedAuthoritiesConverter().apply {
                setAuthoritiesClaimName(ROLES_CLAIM)
                setAuthorityPrefix(ROLE_PREFIX)
            }
        return JwtAuthenticationConverter().apply {
            setJwtGrantedAuthoritiesConverter(authoritiesConverter)
        }
    }

    /**
     * Populates MDC `userId` after Bearer JWT authentication so structured logs and OTel spans
     * automatically carry the verified principal identifier.
     */
    class MdcUserContextFilter : OncePerRequestFilter() {
        override fun doFilterInternal(
            request: HttpServletRequest,
            response: HttpServletResponse,
            filterChain: FilterChain,
        ) {
            val authentication = SecurityContextHolder.getContext().authentication
            val principalName =
                authentication
                    ?.takeIf { it.isAuthenticated && it !is AnonymousAuthenticationToken }
                    ?.name
                    ?.takeIf { it.isNotBlank() }
            if (principalName != null) {
                MDC.put(CorrelationIdFilter.MDC_USER_ID, principalName)
            }
            try {
                filterChain.doFilter(request, response)
            } finally {
                MDC.remove(CorrelationIdFilter.MDC_USER_ID)
            }
        }
    }

    companion object {
        private const val ROLES_CLAIM = "roles"
        private const val ROLE_PREFIX = "ROLE_"
        private const val ROLE_INVESTOR = "INVESTOR"
        private const val ROLE_ADMIN = "ADMIN"
        private const val ROLE_AUDITOR = "AUDITOR"
    }
}
