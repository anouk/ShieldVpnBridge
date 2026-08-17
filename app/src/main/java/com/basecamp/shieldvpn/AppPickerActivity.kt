package com.basecamp.shieldvpn

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.basecamp.shieldvpn.databinding.ActivityAppPickerBinding
import com.basecamp.shieldvpn.databinding.ItemAppRowBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lists installed packages with a checkbox per row. The set of checked
 * packages becomes the `IncludedApplications` in the saved wg-quick conf.
 *
 * On API 30+ this needs QUERY_ALL_PACKAGES (declared in the manifest) to
 * actually return more than the caller's own package.
 */
class AppPickerActivity : AppCompatActivity() {

    private lateinit var ui: ActivityAppPickerBinding
    private lateinit var adapter: AppsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityAppPickerBinding.inflate(layoutInflater)
        setContentView(ui.root)

        adapter = AppsAdapter()
        ui.list.layoutManager = LinearLayoutManager(this)
        ui.list.adapter = adapter

        lifecycleScope.launch {
            val included = TunnelConfigRepo.includedPackages(applicationContext)
            val apps = withContext(Dispatchers.IO) { loadInstalledApps() }
            adapter.submit(apps, included)
        }

        ui.btnSave.setOnClickListener {
            lifecycleScope.launch {
                val selected = adapter.selectedPackages()
                runCatching {
                    TunnelConfigRepo.saveIncludedPackages(applicationContext, selected)
                }.onSuccess {
                    Toast.makeText(this@AppPickerActivity, R.string.toast_apps_saved, Toast.LENGTH_SHORT).show()
                    finish()
                }.onFailure {
                    Toast.makeText(
                        this@AppPickerActivity,
                        getString(R.string.toast_apps_save_failed, it.message ?: "?"),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }

        ui.btnCancel.setOnClickListener { finish() }
    }

    private fun loadInstalledApps(): List<AppRow> {
        val pm = packageManager
        val flags = PackageManager.GET_META_DATA
        return pm.getInstalledApplications(flags)
            .filter { it.packageName != packageName }
            .map { info ->
                AppRow(
                    packageName = info.packageName,
                    label = pm.getApplicationLabel(info).toString(),
                    icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                )
            }
            .sortedWith(compareBy({ it.isSystem }, { it.label.lowercase() }))
    }

    data class AppRow(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
        val isSystem: Boolean,
    )

    private class AppsAdapter : RecyclerView.Adapter<AppViewHolder>() {

        private val rows = mutableListOf<AppRow>()
        private val checked = mutableSetOf<String>()

        fun submit(apps: List<AppRow>, included: Set<String>) {
            rows.clear()
            rows.addAll(apps)
            checked.clear()
            checked.addAll(included)
            notifyDataSetChanged()
        }

        fun selectedPackages(): Set<String> = checked.toSet()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
            val binding = ItemAppRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return AppViewHolder(binding) { pkg, isChecked ->
                if (isChecked) checked.add(pkg) else checked.remove(pkg)
            }
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
            holder.bind(rows[position], checked.contains(rows[position].packageName))
        }
    }

    private class AppViewHolder(
        private val ui: ItemAppRowBinding,
        private val onToggle: (String, Boolean) -> Unit,
    ) : RecyclerView.ViewHolder(ui.root) {

        fun bind(row: AppRow, isChecked: Boolean) {
            ui.label.text = row.label
            ui.pkg.text = row.packageName
            ui.icon.setImageDrawable(row.icon)
            // setOnCheckedChangeListener before setChecked, but we set checked
            // first and clear the listener to avoid spurious callbacks on rebind.
            ui.check.setOnCheckedChangeListener(null)
            ui.check.isChecked = isChecked
            ui.check.setOnCheckedChangeListener { _, checked ->
                onToggle(row.packageName, checked)
            }
            ui.root.setOnClickListener { ui.check.toggle() }
        }
    }
}
