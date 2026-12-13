package dev.agner.portfolio.usecase.commons

import java.security.MessageDigest

// The one SHA-256 hex digest the archive uses both for its stable chunk keys and for the manifest's
// checksum of each stored gzip file, so the two can never drift.
fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes)
    .joinToString(separator = "") { byte -> "%02x".format(byte) }
