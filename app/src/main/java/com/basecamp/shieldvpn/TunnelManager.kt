package com.basecamp.shieldvpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Statistics
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Process-wide WireGuard tunnel singleton. Wraps [GoBackend] (which in turn
 * drives the wireguard-go binary bundled in the tunnel library) and exposes
 * the tunnel's state + live statistics as [StateFlow]s for the UI.
 *
 * There is exactly one tunnel, named "shield" — the Android VPN slot only
 * allows one active tunnel at a time anyway.
 */
object TunnelManager {

    private const val TAG = "TunnelManager"
    private const val TUNNEL_NAME = "shield"

    /**
     * What the (single) VpnService slot is currently doing:
     * - [OFF]       nothing is up; selected apps use the normal gateway.
     * - [NORMAL]    the real tunnel is up; selected apps route through WireGuard.
     * - [BLACKHOLE] the kill switch is holding a deliberately-dead tunnel up so
     *               the selected apps are captured and dropped — they can't
     *               reach the internet, but every other app is untouched.
     *
     * BLACKHOLE reuses the same GoBackend/VpnService as NORMAL (Android only
     * allows one active VPN). It is NOT a second service.
     */
    enum class Mode { OFF, NORMAL, BLACKHOLE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Serialises all GoBackend.setState transitions. Boot, always-on, and UI
    // paths can fire concurrently (seen in the wild: two enforceStartupState
    // racing after a package replace) and GoBackend is not re-entrant.
    private val stateMutex = Mutex()

    private var backend: GoBackend? = null

    private val _mode = MutableStateFlow(Mode.OFF)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    private val _state = MutableStateFlow(Tunnel.State.DOWN)
    val state: StateFlow<Tunnel.State> = _state.asStateFlow()

    private val _stats = MutableStateFlow<Statistics?>(null)
    val stats: StateFlow<Statistics?> = _stats.asStateFlow()

    private var statsJob: Job? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME
        override fun onStateChange(newState: Tunnel.State) {
            Log.i(TAG, "tunnel state -> $newState")
            _state.value = newState
            if (newState == Tunnel.State.UP) startStatsPolling()
            else stopStatsPolling()
        }
    }

    private fun getBackend(ctx: Context): GoBackend {
        return backend ?: synchronized(this) {
            backend ?: GoBackend(ctx.applicationContext).also { backend = it }
        }
    }

    /**
     * @return non-null Intent the caller must launch via startActivityForResult
     *   if the user has not yet granted VPN consent, or null if consent already
     *   granted (and we can [bringUp] straight away).
     */
    fun prepareIntent(ctx: Context): Intent? = VpnService.prepare(ctx.applicationContext)

    suspend fun bringUp(ctx: Context, config: Config) {
        withContext(Dispatchers.IO) {
            stateMutex.withLock {
                val b = getBackend(ctx)
                b.setState(tunnel, Tunnel.State.UP, config)
                _mode.value = Mode.NORMAL
            }
        }
    }

    suspend fun bringDown(ctx: Context) {
        withContext(Dispatchers.IO) {
            stateMutex.withLock {
                val b = getBackend(ctx)
                b.setState(tunnel, Tunnel.State.DOWN, null)
                _mode.value = Mode.OFF
            }
        }
    }

    /**
     * Kill switch. Holds the VPN slot with a dead tunnel that captures exactly
     * the apps the real config routes ([Config.interface].includedApplications)
     * and drops their traffic — they can't reach the internet. Other apps are
     * not captured and keep using the normal gateway.
     *
     * Reuses the real config's interface (address + key + app filter) but swaps
     * in a single unreachable peer, so wireguard-go brings the interface up,
     * captures the apps, and silently fails to deliver anything.
     *
     * @return true if the blackhole is now up; false if there's no usable
     *   config to derive the app list from, or VPN consent isn't granted yet.
     */
    suspend fun bringUpBlackhole(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        if (prepareIntent(ctx) != null) {
            Log.w(TAG, "kill switch skipped: VPN consent not yet granted")
            return@withContext false
        }
        val real = TunnelConfigRepo.loadConfig(ctx)
        if (real == null) {
            Log.w(TAG, "kill switch skipped: no valid config to derive app list")
            return@withContext false
        }
        val blackhole = buildBlackholeConfig(real)
        stateMutex.withLock {
            val b = getBackend(ctx)
            b.setState(tunnel, Tunnel.State.UP, blackhole)
            _mode.value = Mode.BLACKHOLE
        }
        true
    }

    /**
     * A config that captures the same apps as [real] but routes everything into
     * a peer that can never be reached, so the traffic is dropped. The endpoint
     * is RFC-5737 TEST-NET-1 (192.0.2.0/24), guaranteed unroutable on the real
     * network, so the handshake never completes. The peer key is a throwaway —
     * we never intend to connect.
     */
    private fun buildBlackholeConfig(real: Config): Config {
        val iface = Interface.Builder().apply {
            addAddresses(real.`interface`.addresses)
            setKeyPair(real.`interface`.keyPair)
            // Same app filter as the real tunnel so we block exactly those apps.
            includeApplications(real.`interface`.includedApplications)
            excludeApplications(real.`interface`.excludedApplications)
            // No DNS on purpose — a DNS server here would just route into the
            // dead tunnel anyway, but omitting it avoids any resolver wiring.
        }.build()
        val deadPeer = Peer.Builder().apply {
            setPublicKey(KeyPair().publicKey)        // throwaway; never handshakes
            parseAllowedIPs("0.0.0.0/0, ::/0")       // capture all of the apps' traffic
            parseEndpoint("192.0.2.1:51820")         // RFC 5737 test net — unroutable
        }.build()
        return Config.Builder()
            .setInterface(iface)
            .addPeer(deadPeer)
            .build()
    }

    /**
     * Registers the always-on hook with [GoBackend] (static, process-wide).
     * When Android (re)starts the VpnService via the always-on VPN feature,
     * GoBackend invokes this and we re-establish the desired state — the real
     * tunnel if auto-start is on, else the kill-switch blackhole. Called from
     * [ShieldVpnApp.onCreate] so it's in place before the trigger can arrive.
     */
    fun registerAlwaysOn(ctx: Context) {
        val app = ctx.applicationContext
        GoBackend.setAlwaysOnCallback {
            Log.i(TAG, "always-on triggered — re-establishing tunnel state")
            scope.launch { enforceStartupStateWithRetry(app) }
        }
    }

    /**
     * [enforceStartupState], but never lets an exception escape and retries a
     * few times. The always-on trigger races the system's own start of the
     * VpnService: GoBackend sees the service future unresolved, calls
     * startService() itself, and Android throws IllegalStateException because
     * the app counts as background ("Not allowed to start service"). An
     * uncaught throw here crashed the whole process — taking down whatever
     * tunnel/blackhole was up and leaving the selected apps unprotected. A
     * short delay lets the system-started service finish onCreate, after which
     * setState succeeds without needing startService at all.
     */
    suspend fun enforceStartupStateWithRetry(ctx: Context, attempts: Int = 3) {
        repeat(attempts) { attempt ->
            try {
                enforceStartupState(ctx)
                return
            } catch (t: Throwable) {
                Log.e(TAG, "enforceStartupState failed (attempt ${attempt + 1}/$attempts)", t)
                delay(2_000)
            }
        }
    }

    /**
     * Re-arms the kill switch when the app is opened. If the kill switch is on
     * and nothing is currently up (e.g. the process was killed while blocking,
     * then relaunched), bring the blackhole back so the selected apps stay
     * blocked. No-ops if a tunnel is already up, the kill switch is off, there's
     * no config, or consent hasn't been granted.
     */
    suspend fun enforceKillSwitch(ctx: Context) {
        if (_mode.value != Mode.OFF) return
        val settings = Settings.flow(ctx).first()
        if (!settings.killSwitch || settings.confText.isBlank()) return
        if (prepareIntent(ctx) != null) return
        bringUpBlackhole(ctx)
    }

    /**
     * Called from [BootReceiver] (and at app launch) to re-establish the
     * desired state after a reboot:
     *
     * - auto-start on  → bring the real tunnel up (the selected apps are
     *   blackholed by the tunnel itself until the handshake lands, so they're
     *   never exposed in the meantime).
     * - auto-start off but kill switch on → bring up the blackhole so the
     *   selected apps stay blocked until the user manually enables the tunnel.
     *
     * Both paths require VPN consent from a prior session; without it we can't
     * establish anything and log a warning.
     */
    suspend fun enforceStartupState(ctx: Context) {
        val settings = Settings.flow(ctx).first()
        if (settings.confText.isBlank()) return
        if (prepareIntent(ctx) != null) {
            Log.w(TAG, "startup skipped: VPN consent not yet granted")
            return
        }
        if (settings.autoStart) {
            val config = runCatching { TunnelConfigRepo.parse(settings.confText) }
                .onFailure { Log.e(TAG, "auto-start skipped: invalid conf", it) }
                .getOrNull() ?: return
            bringUp(ctx, config)
        } else if (settings.killSwitch) {
            bringUpBlackhole(ctx)
        }
    }

    private fun startStatsPolling() {
        if (statsJob?.isActive == true) return
        statsJob = scope.launch {
            while (true) {
                val b = backend ?: break
                runCatching { b.getStatistics(tunnel) }
                    .onSuccess { _stats.value = it }
                delay(2_000)
            }
        }
    }

    private fun stopStatsPolling() {
        statsJob?.cancel()
        statsJob = null
        _stats.value = null
    }
}

