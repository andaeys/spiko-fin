package com.spiko.fin.shared.config

/**
 * Decoupled revocation lookup contract consumed by [JwtDenylistValidator] without coupling
 * `shared.config` to the `auth` module.
 */
fun interface TokenDenylistLookup {
    fun isDenylisted(tokenId: String): Boolean
}
