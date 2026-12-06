package com.basecamp.shieldvpn

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.basecamp.shieldvpn.databinding.ActivityConfigEditBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plain `.conf` editor. The user pastes (or types via on-screen / hardware
 * keyboard, or browses to a file on internal storage / SD card / USB stick via
 * the system Storage Access Framework picker) the standard wg-quick format:
 *
 *     [Interface]
 *     PrivateKey = ...
 *     Address = 10.0.0.2/32
 *     DNS = 1.1.1.1
 *     IncludedApplications = com.app.one, com.app.two
 *
 *     [Peer]
 *     PublicKey = ...
 *     Endpoint = wg.example.com:51820
 *     AllowedIPs = 0.0.0.0/0
 *     PersistentKeepalive = 25
 *
 * On save we round-trip through [TunnelConfigRepo.parse] so syntax errors are
 * caught immediately instead of at tunnel-up time.
 */
class ConfigEditActivity : AppCompatActivity() {

    private lateinit var ui: ActivityConfigEditBinding

    // SAF document picker. ACTION_OPEN_DOCUMENT returns a content:// URI we can
    // read regardless of which volume (internal, SD card, USB) it lives on —
    // no READ_EXTERNAL_STORAGE needed. Only the system DocumentsUI handles it,
    // which Android TV doesn't ship.
    private val openDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? -> loadFromUri(uri) }

    // ACTION_GET_CONTENT is the one third-party file managers (X-plore, FX, …)
    // respond to, so on TV an installed picker app gets used through this.
    private val getContent = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? -> loadFromUri(uri) }

    private fun loadFromUri(uri: Uri?) {
        if (uri == null) return
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use { it.reader().readText() }
                        ?: error("could not open ${uri}")
                }
            }
            loaded.onSuccess { text ->
                ui.editConf.setText(text)
                Toast.makeText(
                    this@ConfigEditActivity,
                    getString(R.string.toast_loaded_from, displayPathOf(uri)),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            loaded.onFailure {
                Toast.makeText(
                    this@ConfigEditActivity,
                    getString(R.string.toast_load_failed, displayPathOf(uri), it.message ?: "?"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityConfigEditBinding.inflate(layoutInflater)
        setContentView(ui.root)

        lifecycleScope.launch {
            ui.editConf.setText(TunnelConfigRepo.loadConfText(applicationContext))
        }

        ui.btnSave.setOnClickListener {
            val text = ui.editConf.text.toString().trim()
            if (text.isBlank()) {
                Toast.makeText(this, R.string.toast_no_config, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val parsed = runCatching { TunnelConfigRepo.parse(text) }
            parsed.onFailure {
                Toast.makeText(
                    this,
                    getString(R.string.toast_bad_config, it.message ?: "?"),
                    Toast.LENGTH_LONG,
                ).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                TunnelConfigRepo.saveConfText(applicationContext, text)
                Toast.makeText(this@ConfigEditActivity, R.string.toast_config_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }

        ui.btnBrowse.setOnClickListener {
            // WireGuard .conf has no registered MIME type; ask the picker to
            // show every file so users can pick whatever the file is actually
            // tagged as (text/plain, application/octet-stream, etc.).
            // Fallback chain: system DocumentsUI (phones) → installed file
            // manager via GET_CONTENT (TV with a picker app) → our own
            // D-pad friendly browser (bare TV).
            try {
                openDocument.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                try {
                    getContent.launch("*/*")
                } catch (_: ActivityNotFoundException) {
                    openInAppPicker()
                }
            }
        }

        ui.btnReceive.setOnClickListener { startReceiver() }

        ui.btnCancel.setOnClickListener { finish() }
    }

    // ---- On-demand LAN receiver -------------------------------------------

    private var receiver: ConfigReceiverServer? = null
    private var receiverDialog: androidx.appcompat.app.AlertDialog? = null
    private val receiverTimeout = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Spin up [ConfigReceiverServer], show its one-time URL, and keep it
     * alive only while the dialog is up (hard cap 10 min). A valid conf
     * posted from the browser lands in the editor — NOT saved; the user still
     * reviews and presses Save.
     */
    private fun startReceiver() {
        stopReceiver()
        val server = ConfigReceiverServer(
            validate = { text ->
                runCatching { TunnelConfigRepo.parse(text) }.exceptionOrNull()?.let {
                    it.message ?: "unparseable config"
                }
            },
            onReceived = { text, remoteHost ->
                runOnUiThread {
                    ui.editConf.setText(text)
                    Toast.makeText(
                        this,
                        getString(R.string.toast_received_from, remoteHost),
                        Toast.LENGTH_LONG,
                    ).show()
                    stopReceiver() // also dismisses the dialog
                }
            },
        )
        val started = runCatching { server.start() }
        started.onFailure {
            Toast.makeText(
                this,
                getString(R.string.receive_start_failed, it.message ?: "?"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val url = server.url()
        if (url == null) {
            server.stop()
            Toast.makeText(this, R.string.receive_no_network, Toast.LENGTH_LONG).show()
            return
        }
        receiver = server
        receiverDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.receive_title)
            .setMessage(getString(R.string.receive_message, url))
            .setNegativeButton(R.string.action_cancel, null)
            .setOnDismissListener { stopReceiver() }
            .show()
        receiverTimeout.postDelayed({ stopReceiver() }, 10 * 60 * 1000L)
    }

    private fun stopReceiver() {
        receiverTimeout.removeCallbacksAndMessages(null)
        receiver?.stop()
        receiver = null
        receiverDialog?.let { d ->
            receiverDialog = null // null first: dismiss triggers the listener
            if (d.isShowing) d.dismiss()
        }
    }

    override fun onDestroy() {
        stopReceiver()
        super.onDestroy()
    }

    // ---- In-app file browser (Android TV has no SAF DocumentsUI) ----------

    // Reading non-media files from shared storage on API 30+ needs the
    // "All files access" special grant. Without it /sdcard listings come back
    // empty or unreadable, so send the user to the grant screen first.
    private fun openInAppPicker() {
        if (Environment.isExternalStorageManager()) {
            showFilePicker(Environment.getExternalStorageDirectory(), java.io.File("/storage"))
            return
        }
        // No all-files access (and TV builds often have no settings screen to
        // grant it). The app's own folder on each mounted volume — internal
        // storage AND USB sticks — is always readable, so offer those, plus a
        // grant attempt for devices that do have the screen.
        showRootPicker()
    }

    private fun showRootPicker() {
        val roots = getExternalFilesDirs(null).filterNotNull().filter { it.exists() }
        val labels = roots.map { it.path } + getString(R.string.picker_grant_option)
        Toast.makeText(this, R.string.picker_appdir_hint, Toast.LENGTH_LONG).show()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.picker_choose_location)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < roots.size) {
                    showFilePicker(roots[which], roots[which])
                } else {
                    requestAllFilesAccess()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun requestAllFilesAccess() {
        Toast.makeText(this, R.string.toast_grant_all_files, Toast.LENGTH_LONG).show()
        val perPackage = Intent(
            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(perPackage)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.toast_grant_via_adb, Toast.LENGTH_LONG).show()
            }
        }
    }

    // One dialog per directory level. AlertDialog lists are focusable with the
    // d-pad, which is all the Shield remote needs. ".." walks up, capped at
    // [cap] — /storage when fully privileged (so USB volumes stay reachable),
    // or the app dir itself in the permissionless fallback.
    private fun showFilePicker(dir: java.io.File, cap: java.io.File) {
        lifecycleScope.launch {
            val children = withContext(Dispatchers.IO) {
                (dir.listFiles() ?: emptyArray())
                    .filter { !it.name.startsWith(".") }
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            }
            val parent = when (dir.canonicalPath) {
                cap.canonicalPath -> null
                // /storage/emulated itself isn't listable; hop straight to /storage.
                Environment.getExternalStorageDirectory().canonicalPath -> cap
                else -> dir.parentFile
            }
            val labels = buildList {
                if (parent != null) add(getString(R.string.picker_up))
                addAll(children.map { if (it.isDirectory) "${it.name}/" else it.name })
            }
            if (labels.isEmpty()) {
                Toast.makeText(this@ConfigEditActivity, R.string.picker_empty_dir, Toast.LENGTH_SHORT).show()
                return@launch
            }
            androidx.appcompat.app.AlertDialog.Builder(this@ConfigEditActivity)
                .setTitle(dir.path)
                .setItems(labels.toTypedArray()) { _, which ->
                    val upOffset = if (parent != null) 1 else 0
                    if (parent != null && which == 0) {
                        showFilePicker(parent, cap)
                    } else {
                        val picked = children[which - upOffset]
                        if (picked.isDirectory) showFilePicker(picked, cap) else loadFromFile(picked)
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun loadFromFile(file: java.io.File) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { runCatching { file.readText() } }
            loaded.onSuccess { text ->
                ui.editConf.setText(text)
                Toast.makeText(
                    this@ConfigEditActivity,
                    getString(R.string.toast_loaded_from, file.path),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            loaded.onFailure {
                Toast.makeText(
                    this@ConfigEditActivity,
                    getString(R.string.toast_load_failed, file.path, it.message ?: "?"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    // Best-effort human-readable name from a content:// URI. Falls back to the
    // URI itself if the provider doesn't expose a display name.
    private fun displayPathOf(uri: Uri): String {
        val cursor = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        }.getOrNull() ?: return uri.toString()
        cursor.use {
            if (it.moveToFirst() && it.columnCount > 0) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.toString()
    }
}
