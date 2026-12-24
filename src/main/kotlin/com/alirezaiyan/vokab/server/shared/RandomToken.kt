package com.alirezaiyan.vokab.server.shared

import java.security.SecureRandom
import java.util.Base64

private val secureRandom = SecureRandom()

/** An unguessable, URL-safe token of [bytes] random bytes. */
fun randomToken(bytes: Int): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also(secureRandom::nextBytes))
