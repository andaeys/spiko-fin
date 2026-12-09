package com.spiko.fin.auth.application.port.out

import com.spiko.fin.shared.config.TokenDenylistLookup
import java.time.Duration

interface TokenDenylistPort : TokenDenylistLookup {
    fun denylist(
        tokenId: String,
        ttl: Duration,
    )
}
