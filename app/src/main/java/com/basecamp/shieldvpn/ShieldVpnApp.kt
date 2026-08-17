package com.basecamp.shieldvpn

import android.app.Application

/**
 * Registers the WireGuard always-on hook as soon as our process starts.
 *
 * When Android's "always-on VPN" feature (re)starts GoBackend's VpnService —
 * e.g. after the OS kills our process, or on boot — it runs in a fresh process
 * whose Application.onCreate fires *before* the service's onStartCommand. By
 * registering the callback here we guarantee it's in place when the always-on
 * trigger arrives, so the tunnel (or the kill-switch blackhole) is brought back
 * up automatically instead of leaking.
 */
class ShieldVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        TunnelManager.registerAlwaysOn(this)
    }
}
