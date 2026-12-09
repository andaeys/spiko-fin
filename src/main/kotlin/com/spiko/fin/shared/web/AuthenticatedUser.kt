package com.spiko.fin.shared.web

import com.spiko.fin.shared.domain.UnauthorizedException
import com.spiko.fin.shared.domain.UserId
import org.springframework.core.MethodParameter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import java.time.Instant
import java.util.UUID

/**
 * Verified authenticated user context extracted strictly from the RS256 JWT `sub` claim.
 * Downstream controllers use this via [@CurrentUser] to prevent BOLA/IDOR attacks.
 */
data class AuthenticatedUser(
    val userId: UserId,
    val roles: Set<String>,
    val tokenId: String?,
    val tokenExpiresAt: Instant?,
) {
    companion object {
        private const val CLAIM_ROLES = "roles"

        fun fromJwt(jwt: Jwt): AuthenticatedUser {
            val subject =
                jwt.subject?.takeIf { it.isNotBlank() } ?: throw UnauthorizedException("Invalid token subject.")
            val parsedUserId =
                try {
                    UserId(UUID.fromString(subject))
                } catch (ex: IllegalArgumentException) {
                    throw UnauthorizedException("Invalid token subject.", cause = ex)
                }
            val roles =
                jwt
                    .getClaimAsStringList(CLAIM_ROLES)
                    ?.filter { it.isNotBlank() }
                    ?.toSet()
                    ?: emptySet()
            return AuthenticatedUser(
                userId = parsedUserId,
                roles = roles,
                tokenId = jwt.id,
                tokenExpiresAt = jwt.expiresAt,
            )
        }
    }
}

/**
 * Binds the verified [AuthenticatedUser] extracted from the SecurityContext JWT principal.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class CurrentUser

/**
 * MVC argument resolver supplying [@CurrentUser] parameters strictly from a verified JWT principal.
 */
class CurrentUserArgumentResolver : HandlerMethodArgumentResolver {
    override fun supportsParameter(parameter: MethodParameter): Boolean =
        parameter.hasParameterAnnotation(CurrentUser::class.java) &&
            AuthenticatedUser::class.java.isAssignableFrom(parameter.parameterType)

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): Any {
        val authentication = SecurityContextHolder.getContext().authentication
        val jwtAuth = authentication as? JwtAuthenticationToken ?: throw UnauthorizedException()
        return AuthenticatedUser.fromJwt(jwtAuth.token)
    }
}
