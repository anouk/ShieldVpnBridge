package com.basecamp.shieldvpn

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.basecamp.shieldvpn.databinding.ActivityMainBinding
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Single-screen tunnel control.
 *
 * 1. Big toggle: bring tunnel up / down.
 * 2. Status panel: state, last handshake, RX/TX, included apps.
 * 3. Buttons to open [ConfigEditActivity] (paste the wg-quick .conf) and
 *    [AppPickerActivity] (choose which apps go through the tunnel).
 * 4. Auto-start switch (re-arms on boot via [BootReceiver]).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var ui: ActivityMainBinding

    // Latest persisted kill-switch flag, mirrored here so the toggle handler can
    // read it synchronously without suspending.
    private var killSwitchEnabled = Settings.DEFAULT_KILL_SWITCH

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // Consent granted — proceed with bringing the tunnel up.
            bringUpTunnel()
        } else {
            Toast.makeText(this, R.string.toast_vpn_consent_denied, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        ui.btnToggle.setOnClickListener {
            if (TunnelManager.mode.value == TunnelManager.Mode.NORMAL) {
                // Real tunnel is up; "disable" either fully stops it or, with the
                // kill switch on, drops into the blackhole so the apps stay blocked.
                lifecycleScope.launch {
                    if (killSwitchEnabled) {
                        TunnelManager.bringUpBlackhole(applicationContext)
                    } else {
                        TunnelManager.bringDown(applicationContext)
                    }
                }
            } else {
                // OFF or BLACKHOLE → bring the real tunnel up.
                requestConsentAndBringUp()
            }
        }

        ui.btnEditConfig.setOnClickListener {
            startActivity(Intent(this, ConfigEditActivity::class.java))
        }

        ui.btnChooseApps.setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
        }

        ui.switchAutoStart.setOnCheckedChangeListener { _, checked ->
            lifecycleScope.launch { Settings.saveAutoStart(applicationContext, checked) }
        }

        ui.switchKillSwitch.setOnCheckedChangeListener { _, checked ->
            // A change that matches the persisted value is the programmatic sync
            // below (or a cancelled dialog reverting the switch) — ignore it.
            // NOTE: do not gate on isPressed — D-pad clicks from the TV remote
            // arrive with isPressed already false, which silently ate toggles.
            if (checked == killSwitchEnabled) return@setOnCheckedChangeListener
            if (checked) {
                lifecycleScope.launch {
                    Settings.saveKillSwitch(applicationContext, true)
                    // Nothing up → start blocking immediately.
                    if (TunnelManager.mode.value == TunnelManager.Mode.OFF)
                        TunnelManager.bringUpBlackhole(applicationContext)
                }
            } else {
                confirmKillSwitchOff()
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    TunnelManager.state.combine(TunnelManager.mode) { state, mode -> state to mode }
                        .collect { (state, mode) -> renderState(state, mode) }
                }
                launch {
                    TunnelManager.stats.collect { renderStats(it) }
                }
                launch {
                    Settings.flow(applicationContext).collect { settings ->
                        killSwitchEnabled = settings.killSwitch
                        ui.switchAutoStart.isChecked = settings.autoStart
                        ui.switchKillSwitch.isChecked = settings.killSwitch
                        renderConfigSummary(settings.confText)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Re-arm the kill switch whenever the app comes to the foreground, in
        // case the process was killed while it was blocking and then relaunched.
        lifecycleScope.launch { TunnelManager.enforceKillSwitch(applicationContext) }
    }

    /**
     * Turning the kill switch off means the selected apps fall back to the
     * clear gateway whenever the tunnel is down — make the user confirm that.
     * On cancel the switch is flipped back on; the checked==persisted guard in
     * the listener keeps that revert from re-triggering anything.
     */
    private fun confirmKillSwitchOff() {
        AlertDialog.Builder(this)
            .setTitle(R.string.kill_switch_warn_title)
            .setMessage(R.string.kill_switch_warn_message)
            .setPositiveButton(R.string.kill_switch_warn_confirm) { _, _ ->
                lifecycleScope.launch {
                    Settings.saveKillSwitch(applicationContext, false)
                    // Only the blackhole is up → release the apps.
                    if (TunnelManager.mode.value == TunnelManager.Mode.BLACKHOLE)
                        TunnelManager.bringDown(applicationContext)
                }
            }
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                ui.switchKillSwitch.isChecked = true
            }
            .setOnCancelListener { ui.switchKillSwitch.isChecked = true }
            .show()
    }

    private fun requestConsentAndBringUp() {
        val intent = TunnelManager.prepareIntent(this)
        if (intent != null) {
            vpnConsentLauncher.launch(intent)
        } else {
            bringUpTunnel()
        }
    }

    private fun bringUpTunnel() {
        lifecycleScope.launch {
            val confText = TunnelConfigRepo.loadConfText(applicationContext)
            if (confText.isBlank()) {
                Toast.makeText(this@MainActivity, R.string.toast_no_config, Toast.LENGTH_LONG).show()
                return@launch
            }
            val config = runCatching { TunnelConfigRepo.parse(confText) }
                .onFailure {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.toast_bad_config, it.message ?: "?"),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                .getOrNull() ?: return@launch
            runCatching { TunnelManager.bringUp(applicationContext, config) }
                .onFailure {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.toast_bring_up_failed, it.message ?: "?"),
                        Toast.LENGTH_LONG,
                    ).show()
                }
        }
    }

    private fun renderState(state: Tunnel.State, mode: TunnelManager.Mode) {
        ui.statusState.text = when {
            mode == TunnelManager.Mode.BLACKHOLE -> getString(R.string.state_blocked)
            state == Tunnel.State.UP -> getString(R.string.state_up)
            state == Tunnel.State.DOWN -> getString(R.string.state_down)
            else -> getString(R.string.state_toggle)
        }
        // The button enables the real tunnel unless it's already the real tunnel
        // that's up (NORMAL) — in which case it disables.
        ui.btnToggle.text = getString(
            if (mode == TunnelManager.Mode.NORMAL) R.string.action_disable else R.string.action_enable
        )
    }

    private fun renderStats(stats: com.wireguard.android.backend.Statistics?) {
        if (stats == null) {
            ui.statusStats.text = ""
            ui.statusHandshake.text = ""
            return
        }
        ui.statusStats.text = getString(
            R.string.stats_format,
            humanBytes(stats.totalRx()),
            humanBytes(stats.totalTx()),
        )
        val peers = stats.peers()
        val youngest = peers
            .mapNotNull { stats.peer(it)?.latestHandshakeEpochMillis }
            .filter { it > 0 }
            .maxOrNull()
        ui.statusHandshake.text = if (youngest == null) {
            getString(R.string.handshake_none)
        } else {
            val ageSec = (System.currentTimeMillis() - youngest) / 1000
            getString(R.string.handshake_format, ageSec)
        }
    }

    private suspend fun renderConfigSummary(confText: String) {
        if (confText.isBlank()) {
            ui.statusConfig.text = getString(R.string.config_none)
            return
        }
        val config = runCatching { TunnelConfigRepo.parse(confText) }.getOrNull()
        if (config == null) {
            ui.statusConfig.text = getString(R.string.config_invalid)
            return
        }
        val peerEndpoints = config.peers.mapNotNull { peer ->
            peer.endpoint.map { it.toString() }.orElse(null)
        }
        val included = config.`interface`.includedApplications
        ui.statusConfig.text = buildString {
            append(getString(R.string.config_summary_peer, peerEndpoints.joinToString(", ")))
            append("\n")
            append(getString(R.string.config_summary_apps, included.size))
        }
    }

    private fun humanBytes(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b.toDouble() / 1024.0
        var i = 0
        while (v >= 1024.0 && i < units.size - 1) { v /= 1024.0; i++ }
        return String.format(Locale.US, "%.1f %s", v, units[i])
    }
}
