package com.spiko.fin.auth.domain

/**
 * Platform RBAC roles enforced across URL security rules and method-level authorization.
 */
enum class Role {
    INVESTOR,
    ADMIN,
    AUDITOR,
}
