package com.newoether.agora.viewmodel

/** Preserve-Context Compact refuses tool rounds without persisting them; bound the retries. */
internal const val MAX_REFUSED_TOOL_ROUNDS = 4

internal suspend fun acquireGenerationForegroundLease(
    managedExternally: Boolean,
    acquire: suspend () -> Boolean,
): Boolean {
    if (managedExternally) return false
    return acquire()
}

