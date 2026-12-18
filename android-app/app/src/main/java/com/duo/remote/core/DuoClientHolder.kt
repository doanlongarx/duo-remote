package com.duo.remote.core

import android.content.Context

/**
 * Process-scoped DuoClient holder so WebSockets, KVM input, File Transfers,
 * and Music Streaming survive Activity minimization, Home press, and backgrounding.
 */
object DuoClientHolder {
    @Volatile
    private var instance: DuoClient? = null

    fun get(context: Context): DuoClient {
        return instance ?: synchronized(this) {
            instance ?: DuoClient(context.applicationContext).also { instance = it }
        }
    }
}
