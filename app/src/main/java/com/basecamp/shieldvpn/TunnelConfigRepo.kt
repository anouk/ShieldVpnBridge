package com.basecamp.shieldvpn

import android.content.Context
import com.wireguard.config.Config
import com.wireguard.config.Interface
import kotlinx.coroutines.flow.first
import java.io.BufferedReader
import java.io.StringReader

/**
 * Thin wrapper around [Settings] that parses the persisted `.conf` text into a
 * WireGuard [Config] and lets the app picker rewrite the `IncludedApplications`
 * line without touching the rest of the conf.
 */
object TunnelConfigRepo {

    /** Parsed config, or null if the stored text is empty / unparseable. */
    suspend fun loadConfig(ctx: Context): Config? {
        val text = Settings.flow(ctx).first().confText
        if (text.isBlank()) return null
        return runCatching { parse(text) }.getOrNull()
    }

    suspend fun loadConfText(ctx: Context): String =
        Settings.flow(ctx).first().confText

    suspend fun saveConfText(ctx: Context, text: String) {
        Settings.saveConfText(ctx, text)
    }

    /** Validate by parsing. Throws on bad input. */
    fun parse(text: String): Config =
        Config.parse(BufferedReader(StringReader(text)))

    /** Return the set of package names currently routed through the tunnel. */
    suspend fun includedPackages(ctx: Context): Set<String> =
        loadConfig(ctx)?.`interface`?.includedApplications.orEmpty()

    /**
     * Rewrite the conf so the `[Interface]` block has exactly [packages] as its
     * `IncludedApplications`. The rest of the conf (peers, keys, addresses,
     * DNS) is preserved by round-tripping through [Config.toWgQuickString].
     */
    suspend fun saveIncludedPackages(ctx: Context, packages: Set<String>) {
        val current = loadConfig(ctx) ?: return
        val newInterface = Interface.Builder()
            .apply {
                // Copy every field over so nothing gets dropped.
                addAddresses(current.`interface`.addresses)
                addDnsServers(current.`interface`.dnsServers)
                addDnsSearchDomains(current.`interface`.dnsSearchDomains)
                current.`interface`.listenPort.ifPresent { setListenPort(it) }
                current.`interface`.mtu.ifPresent { setMtu(it) }
                setKeyPair(current.`interface`.keyPair)
                excludeApplications(current.`interface`.excludedApplications)
            }
            .includeApplications(packages)
            .build()
        val newConfig = Config.Builder()
            .setInterface(newInterface)
            .addPeers(current.peers)
            .build()
        Settings.saveConfText(ctx, newConfig.toWgQuickString())
    }
}
