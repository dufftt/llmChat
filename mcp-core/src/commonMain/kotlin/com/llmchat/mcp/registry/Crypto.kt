package com.llmchat.mcp.registry

/**
 * Returns the lowercase hex-encoded SHA-256 digest of [bytes].
 */
expect fun sha256Hex(bytes: ByteArray): String
