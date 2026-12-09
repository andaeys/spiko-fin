package com.spiko.fin.auth.domain

/**
 * Account lifecycle status governing authentication and session renewal eligibility.
 */
enum class UserStatus {
    ACTIVE,
    SUSPENDED,
    LOCKED,
}
