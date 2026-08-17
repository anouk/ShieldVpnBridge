package com.basecamp.shieldvpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * On BOOT_COMPLETED, re-establishes the desired state: the real tunnel if
 * auto-start is on, otherwise the kill-switch blackhole if that's enabled.
 * No-ops if consent hasn't been granted or the conf is empty.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Retry variant: swallows failures instead of letting them
                // escape the coroutine and crash the process (try/finally alone
                // does NOT catch — the crash killed the boot bring-up).
                TunnelManager.enforceStartupStateWithRetry(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
