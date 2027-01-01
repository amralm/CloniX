package dev.cloneforge.app

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import dev.cloneforge.app.security.CloneIsolationGuard
import dev.cloneforge.app.security.CloudAccountsStore
import dev.cloneforge.app.security.LicenseManager
import dev.cloneforge.patcher.installer.ClonePackageInstaller
import dev.cloneforge.patcher.installer.RootHelper
import dev.cloneforge.patcher.installer.ShizukuInstaller
import rikka.shizuku.Shizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modern Material 3 Main Activity featuring:
 *  - Bottom Navigation Bar with 3 tabs: Apps, Clones, Settings
 *  - Multi-selection, Select All / Deselect All, and automated batch actions on both lists
 *  - Unlimited cloning with quick chips and number steppers
 *  - Per-instance launcher icon hue shifting and badge overlay
 *  - Silent root installation option using Magisk su
 *  - Silent Shizuku / ADB shell installation option (no root required)
 *  - Comprehensive app preferences and cache cleaning
 */
class MainActivity : AppCompatActivity() {

    private data class PendingCloneRequest(
        val app: AppItem?,
        val targetPackages: List<String>,
        val labelPrefix: String?,
        val cloneCount: Int,
        val addNumberName: Boolean,
        val addNumberIcon: Boolean,
        val hueEnabled: Boolean,
        val rootInstall: Boolean,
        val shizukuInstall: Boolean,
        val silent: Boolean,
        val boundEmails: List<String> = emptyList(),
        val boundBatches: List<Int> = emptyList()
    )

    private val history by lazy { CloneHistoryStore(this) }
    private val prefs by lazy { PreferencesManager(this) }

    private lateinit var tvHeaderTitle: TextView
    private lateinit var tvHeaderSubtitle: TextView
    private lateinit var tvHeaderPlanPill: TextView
    private lateinit var btnHeaderThemeToggle: MaterialButton
    private lateinit var bottomNav: BottomNavigationView

    // Live In-App Clone Progress Card Views
    private lateinit var cardLiveCloneProgress: MaterialCardView
    private lateinit var progCloneSpinner: CircularProgressIndicator
    private lateinit var tvCloneProgTitle: TextView
    private lateinit var tvCloneProgPct: TextView
    private lateinit var btnCloneProgDismiss: View
    private lateinit var barCloneProgress: LinearProgressIndicator
    private lateinit var tvCloneProgStage: TextView
    private lateinit var btnCloneProgOpenTab: MaterialButton

    // Tab Views
    private lateinit var tabAppsView: View
    private lateinit var tabClonesView: View
    private lateinit var tabSettingsView: View

    // Tab 1: Apps views
    private lateinit var appAdapter: AppAdapter
    private lateinit var searchInput: TextInputEditText
    private lateinit var chipGroupAppCategory: ChipGroup
    private lateinit var includeSystemSwitch: MaterialSwitch
    private lateinit var appRecycler: RecyclerView
    private lateinit var appEmptyView: TextView
    private lateinit var appLoadingView: ProgressBar
    private lateinit var appCountBadge: TextView
    private lateinit var btnAppsSelectMode: MaterialButton
    private lateinit var cardAppsSelectionBar: View
    private lateinit var btnAppsSelectionClose: View
    private lateinit var tvAppsSelectionCount: TextView
    private lateinit var btnAppsSelectAll: MaterialButton
    private lateinit var btnAppsBatchClone: MaterialButton

    // Tab 2: Clones views
    private lateinit var cloneAdapter: CloneAdapter
    private lateinit var cloneRecycler: RecyclerView
    private lateinit var cloneEmptyView: View
    private lateinit var tvClonesHeroCount: TextView
    private lateinit var tvClonesHeroEngine: TextView
    private lateinit var tvClonesHeroBound: TextView
    private lateinit var btnClonesHeroNew: MaterialButton
    private lateinit var cloneCountBadge: TextView
    private lateinit var btnEmptyBrowseApps: MaterialButton
    private lateinit var btnClonesSyncAccounts: MaterialButton
    private lateinit var btnClonesQuarantineAll: MaterialButton
    private lateinit var btnClonesSelectMode: MaterialButton
    private lateinit var cardClonesSelectionBar: View
    private lateinit var btnClonesSelectionClose: View
    private lateinit var tvClonesSelectionCount: TextView
    private lateinit var btnClonesSelectAll: MaterialButton
    private lateinit var btnClonesBatchInstall: MaterialButton
    private lateinit var btnClonesBatchUninstall: MaterialButton
    private lateinit var btnClonesBatchRemove: MaterialButton

    // Tab 3: Settings views
    private lateinit var tvLicenseMaskedKey: TextView
    private lateinit var tvLicensePlanBadge: TextView
    private lateinit var tvLicenseExpiryInfo: TextView
    private lateinit var btnLicenseRefresh: MaterialButton
    private lateinit var btnLicenseLogout: MaterialButton
    private lateinit var rowTheme: View
    private lateinit var tvThemeSummary: TextView
    private lateinit var switchPrefHue: MaterialSwitch
    private lateinit var switchPrefBadge: MaterialSwitch
    private lateinit var switchPrefShizuku: MaterialSwitch
    private lateinit var rowShizukuStatus: View
    private lateinit var ivShizukuStatusIcon: ImageView
    private lateinit var tvShizukuStatus: TextView
    private lateinit var switchPrefRoot: MaterialSwitch
    private lateinit var ivRootStatusIcon: ImageView
    private lateinit var tvRootStatus: TextView
    private lateinit var rowClearCache: View
    private lateinit var tvCacheSummary: TextView
    private lateinit var barCacheUsage: LinearProgressIndicator
    private lateinit var tvAboutVersion: TextView
    private lateinit var tvAboutDeviceInfo: TextView
    private lateinit var tvUpdateStatus: TextView
    private lateinit var btnCheckUpdates: MaterialButton

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 1001) {
            runOnUiThread {
                updateSettingsUi()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "Shizuku authorization granted", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Shizuku authorization denied", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private var allApps: List<AppItem> = emptyList()
    private var selectedAppCategory: String = "all"
    private var pendingRequest: PendingCloneRequest? = null
    private var pendingDirectInstallEntries: List<CloneHistoryStore.CloneEntry> = emptyList()
    private var awaitingUnknownSourcesReturn: Boolean = false
    private var isUpdatingSettingsUi: Boolean = false
    private var lastHandledBusEvent: CloneBus.CloneProgressEvent? = null
    private var lastConfirmSessionIdLaunched: Int = -1

    // Live Clone Progress State
    private var cloneProgressTickerJob: Job? = null
    private var cloneAutoHideJob: Job? = null
    private var cloneJobStartedAtMs: Long = 0L
    private var cloneDisplayedPct: Int = 0
    private var cloneStageCeilingPct: Int = 9
    private var cloneActiveIndexTracked: Int = -1
    private var cloneProgressRunning: Boolean = false

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            pendingRequest?.let { request ->
                pendingRequest = null
                startCloneService(request)
            }
        }

    private val unknownAppSourcesLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            handleReturnFromUnknownSources()
        }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { updateSettingsUi() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { updateSettingsUi() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!LicenseManager.hasActiveInMemoryLease()) {
            startActivity(Intent(this, ActivationActivity::class.java))
            finish()
            return
        }
        prefs.applyTheme()
        setContentView(R.layout.activity_main)
        dev.cloneforge.app.security.ClonerUpdater.checkForUpdate(this)

        initViews()
        setupBottomNav()
        setupAppsTab()
        setupClonesTab()
        setupSettingsTab()
        setupBackPressHandler()
        bottomNav.selectedItemId = R.id.nav_clones

        loadInstalledApps()
        collectCloneBus()
        startLicenseHeartbeat()
        lifecycleScope.launch(Dispatchers.IO) {
            CloudAccountsStore.discoverInstalledClonesOffline(applicationContext)
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) {
                    renderClones()
                }
            }
        }
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (appAdapter.isSelectionMode) {
                    exitAppsSelectionMode()
                    return
                }
                if (cloneAdapter.isSelectionMode) {
                    exitClonesSelectionMode()
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    private fun initViews() {
        tvHeaderTitle = findViewById(R.id.tv_header_title)
        tvHeaderSubtitle = findViewById(R.id.tv_header_subtitle)
        tvHeaderPlanPill = findViewById(R.id.tv_header_plan_pill)
        btnHeaderThemeToggle = findViewById(R.id.btn_header_theme_toggle)
        bottomNav = findViewById(R.id.bottom_navigation)

        btnHeaderThemeToggle.setOnClickListener {
            val isDarkNow = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            prefs.themeMode = if (isDarkNow) {
                AppCompatDelegate.MODE_NIGHT_NO
            } else {
                AppCompatDelegate.MODE_NIGHT_YES
            }
        }

        cardLiveCloneProgress = findViewById(R.id.card_live_clone_progress)
        progCloneSpinner = findViewById(R.id.prog_clone_spinner)
        tvCloneProgTitle = findViewById(R.id.tv_clone_prog_title)
        tvCloneProgPct = findViewById(R.id.tv_clone_prog_pct)
        btnCloneProgDismiss = findViewById(R.id.btn_clone_prog_dismiss)
        barCloneProgress = findViewById(R.id.bar_clone_progress)
        tvCloneProgStage = findViewById(R.id.tv_clone_prog_stage)
        btnCloneProgOpenTab = findViewById(R.id.btn_clone_prog_open_tab)

        btnCloneProgDismiss.setOnClickListener {
            cloneProgressTickerJob?.cancel()
            cloneAutoHideJob?.cancel()
            cardLiveCloneProgress.isVisible = false
        }
        btnCloneProgOpenTab.setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_clones
        }

        tabAppsView = findViewById(R.id.tab_apps_view)
        tabClonesView = findViewById(R.id.tab_clones_view)
        tabSettingsView = findViewById(R.id.tab_settings_view)

        // Apps tab views
        searchInput = tabAppsView.findViewById(R.id.input_search)
        chipGroupAppCategory = tabAppsView.findViewById(R.id.chip_group_app_category)
        includeSystemSwitch = tabAppsView.findViewById(R.id.switch_include_system)
        appRecycler = tabAppsView.findViewById(R.id.recycler_apps)
        appEmptyView = tabAppsView.findViewById(R.id.tv_empty_list)
        appLoadingView = tabAppsView.findViewById(R.id.progress_loading)
        appCountBadge = tabAppsView.findViewById(R.id.tv_app_count_badge)
        btnAppsSelectMode = tabAppsView.findViewById(R.id.btn_apps_select_mode)
        cardAppsSelectionBar = tabAppsView.findViewById(R.id.card_apps_selection_bar)
        btnAppsSelectionClose = tabAppsView.findViewById(R.id.btn_apps_selection_close)
        tvAppsSelectionCount = tabAppsView.findViewById(R.id.tv_apps_selection_count)
        btnAppsSelectAll = tabAppsView.findViewById(R.id.btn_apps_select_all)
        btnAppsBatchClone = tabAppsView.findViewById(R.id.btn_apps_batch_clone)

        // Clones tab views
        cloneRecycler = tabClonesView.findViewById(R.id.recycler_clones)
        cloneEmptyView = tabClonesView.findViewById(R.id.ll_clones_empty)
        tvClonesHeroCount = tabClonesView.findViewById(R.id.tv_clones_hero_count)
        tvClonesHeroEngine = tabClonesView.findViewById(R.id.tv_clones_hero_engine)
        tvClonesHeroBound = tabClonesView.findViewById(R.id.tv_clones_hero_bound)
        btnClonesHeroNew = tabClonesView.findViewById(R.id.btn_clones_hero_new)
        cloneCountBadge = tabClonesView.findViewById(R.id.tv_clones_count_badge)
        btnEmptyBrowseApps = tabClonesView.findViewById(R.id.btn_empty_browse_apps)
        btnClonesSyncAccounts = tabClonesView.findViewById(R.id.btn_clones_sync_accounts)
        btnClonesQuarantineAll = tabClonesView.findViewById(R.id.btn_clones_quarantine_all)
        btnClonesSelectMode = tabClonesView.findViewById(R.id.btn_clones_select_mode)
        cardClonesSelectionBar = tabClonesView.findViewById(R.id.card_clones_selection_bar)
        btnClonesSelectionClose = tabClonesView.findViewById(R.id.btn_clones_selection_close)
        tvClonesSelectionCount = tabClonesView.findViewById(R.id.tv_clones_selection_count)
        btnClonesSelectAll = tabClonesView.findViewById(R.id.btn_clones_select_all)
        btnClonesBatchInstall = tabClonesView.findViewById(R.id.btn_clones_batch_install)
        btnClonesBatchUninstall = tabClonesView.findViewById(R.id.btn_clones_batch_uninstall)
        btnClonesBatchRemove = tabClonesView.findViewById(R.id.btn_clones_batch_remove)

        // Settings tab views
        tvLicenseMaskedKey = tabSettingsView.findViewById(R.id.tv_license_masked_key)
        tvLicensePlanBadge = tabSettingsView.findViewById(R.id.tv_license_plan_badge)
        tvLicenseExpiryInfo = tabSettingsView.findViewById(R.id.tv_license_expiry_info)
        btnLicenseRefresh = tabSettingsView.findViewById(R.id.btn_license_refresh)
        btnLicenseLogout = tabSettingsView.findViewById(R.id.btn_license_logout)
        rowTheme = tabSettingsView.findViewById(R.id.row_setting_theme)
        tvThemeSummary = tabSettingsView.findViewById(R.id.tv_theme_summary)
        switchPrefHue = tabSettingsView.findViewById(R.id.switch_pref_hue)
        switchPrefBadge = tabSettingsView.findViewById(R.id.switch_pref_badge)
        switchPrefShizuku = tabSettingsView.findViewById(R.id.switch_pref_shizuku)
        rowShizukuStatus = tabSettingsView.findViewById(R.id.row_shizuku_status)
        ivShizukuStatusIcon = tabSettingsView.findViewById(R.id.iv_shizuku_status_icon)
        tvShizukuStatus = tabSettingsView.findViewById(R.id.tv_shizuku_status)
        switchPrefRoot = tabSettingsView.findViewById(R.id.switch_pref_root)
        ivRootStatusIcon = tabSettingsView.findViewById(R.id.iv_root_status_icon)
        tvRootStatus = tabSettingsView.findViewById(R.id.tv_root_status)
        rowClearCache = tabSettingsView.findViewById(R.id.row_clear_cache)
        tvCacheSummary = tabSettingsView.findViewById(R.id.tv_cache_summary)
        barCacheUsage = tabSettingsView.findViewById(R.id.bar_cache_usage)
        tvAboutVersion = tabSettingsView.findViewById(R.id.tv_about_version)
        tvAboutDeviceInfo = tabSettingsView.findViewById(R.id.tv_about_device_info)
        tvUpdateStatus = tabSettingsView.findViewById(R.id.tv_update_status)
        btnCheckUpdates = tabSettingsView.findViewById(R.id.btn_check_updates)
    }

    private fun setupBottomNav() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_apps -> {
                    switchTab(0)
                    true
                }
                R.id.nav_clones -> {
                    switchTab(1)
                    true
                }
                R.id.nav_settings -> {
                    switchTab(2)
                    true
                }
                else -> false
            }
        }
    }

    private fun switchTab(tabIndex: Int) {
        if (tabIndex != 0 && appAdapter.isSelectionMode) exitAppsSelectionMode()
        if (tabIndex != 1 && cloneAdapter.isSelectionMode) exitClonesSelectionMode()

        tabAppsView.isVisible = tabIndex == 0
        tabClonesView.isVisible = tabIndex == 1
        tabSettingsView.isVisible = tabIndex == 2

        when (tabIndex) {
            0 -> tvHeaderTitle.text = getString(R.string.title_installed_apps)
            1 -> {
                tvHeaderTitle.text = getString(R.string.app_title)
                renderClones()
            }
            2 -> {
                tvHeaderTitle.text = getString(R.string.title_settings)
                updateSettingsUi()
            }
        }
    }

    private fun setupAppsTab() {
        appAdapter = AppAdapter(
            onClick = ::showCloneSheet,
            onSelectionChanged = ::onAppsSelectionChanged
        )
        appRecycler.layoutManager = LinearLayoutManager(this)
        appRecycler.adapter = appAdapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = applyFilter()
        })
        includeSystemSwitch.setOnCheckedChangeListener { _, _ -> applyFilter() }
        chipGroupAppCategory.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedAppCategory = when (checkedIds.firstOrNull()) {
                R.id.chip_cat_rewards -> "rewards"
                R.id.chip_cat_browsers -> "browsers"
                R.id.chip_cat_social -> "social"
                else -> "all"
            }
            applyFilter()
        }

        btnAppsSelectMode.setOnClickListener {
            appAdapter.setSelectionMode(true)
        }

        btnAppsSelectionClose.setOnClickListener {
            exitAppsSelectionMode()
        }

        btnAppsSelectAll.setOnClickListener {
            if (appAdapter.selectedPackages.size == appAdapter.itemCount && appAdapter.itemCount > 0) {
                appAdapter.deselectAll()
            } else {
                appAdapter.selectAll()
            }
        }

        btnAppsBatchClone.setOnClickListener {
            val selected = appAdapter.getSelectedItems()
            if (selected.isNotEmpty()) {
                showBatchCloneSheet(selected)
            }
        }
    }

    private fun onAppsSelectionChanged(count: Int) {
        if (appAdapter.isSelectionMode) {
            cardAppsSelectionBar.isVisible = true
            btnAppsSelectMode.isVisible = false
            tvAppsSelectionCount.text = getString(R.string.selected_count_format, count)
            btnAppsBatchClone.isEnabled = count > 0
            btnAppsBatchClone.text = if (count > 0) "استنساخ ($count)" else "استنساخ"
            val total = appAdapter.itemCount
            btnAppsSelectAll.text = if (count == total && total > 0) {
                getString(R.string.action_deselect_all)
            } else {
                getString(R.string.action_select_all)
            }
        } else {
            cardAppsSelectionBar.isVisible = false
            btnAppsSelectMode.isVisible = true
        }
    }

    private fun exitAppsSelectionMode() {
        appAdapter.setSelectionMode(false)
        cardAppsSelectionBar.isVisible = false
        btnAppsSelectMode.isVisible = true
    }

    private fun setupClonesTab() {
        cloneAdapter = CloneAdapter(
            onOpenClick = ::openClone,
            onInstallClick = ::installCloneApk,
            onUninstallClick = ::confirmUninstall,
            onRemoveClick = ::confirmRemoveClone,
            onSelectionChanged = ::onClonesSelectionChanged,
            onCardClick = ::showCloneControlCenter,
            onBindAccountClick = ::showBindAccountDialog
        )
        cloneRecycler.layoutManager = GridLayoutManager(this, 2)
        cloneRecycler.adapter = cloneAdapter

        btnClonesHeroNew.setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_apps
        }

        btnEmptyBrowseApps.setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_apps
        }

        btnClonesSyncAccounts.setOnClickListener {
            btnClonesSyncAccounts.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val outcome = CloudAccountsStore.syncFromCloudAndDevice(applicationContext)
                withContext(Dispatchers.Main) {
                    btnClonesSyncAccounts.isEnabled = true
                    renderClones()
                    Toast.makeText(this@MainActivity, outcome.sourceSummary, Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnClonesQuarantineAll.setOnClickListener {
            btnClonesQuarantineAll.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val q = CloneIsolationGuard.quarantineAll(applicationContext, freezeOnRoot = false)
                withContext(Dispatchers.Main) {
                    btnClonesQuarantineAll.isEnabled = true
                    renderClones()
                    val msg = if (q.privilegedEngineUsed) {
                        "تم إيقاف وعزل جميع النسخ بالخلفية (${q.quarantinedCount})"
                    } else {
                        "يتطلب العزل الكامل صلاحية الروت أو شيزوكو"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnClonesSelectMode.setOnClickListener {
            cloneAdapter.setSelectionMode(true)
        }

        btnClonesSelectionClose.setOnClickListener {
            exitClonesSelectionMode()
        }

        btnClonesSelectAll.setOnClickListener {
            if (cloneAdapter.selectedClonePackages.size == cloneAdapter.itemCount && cloneAdapter.itemCount > 0) {
                cloneAdapter.deselectAll()
            } else {
                cloneAdapter.selectAll()
            }
        }

        btnClonesBatchInstall.setOnClickListener {
            batchInstallSelectedClones()
        }

        btnClonesBatchUninstall.setOnClickListener {
            batchUninstallSelectedClones()
        }

        btnClonesBatchRemove.setOnClickListener {
            batchRemoveSelectedClones()
        }
    }

    private fun onClonesSelectionChanged(count: Int) {
        if (cloneAdapter.isSelectionMode) {
            cardClonesSelectionBar.isVisible = true
            btnClonesSelectMode.isVisible = false
            btnClonesSyncAccounts.isVisible = false
            btnClonesQuarantineAll.isVisible = false
            tvClonesSelectionCount.text = getString(R.string.selected_count_format, count)
            val total = cloneAdapter.itemCount
            btnClonesSelectAll.text = if (count == total && total > 0) {
                getString(R.string.action_deselect_all)
            } else {
                getString(R.string.action_select_all)
            }

            val selected = cloneAdapter.getSelectedItems()
            val countInstallable = selected.count { !it.isInstalled && it.entry.apkPath.isNotBlank() && File(it.entry.apkPath).exists() }
            val countInstalled = selected.count { it.isInstalled }

            btnClonesBatchInstall.isEnabled = countInstallable > 0
            btnClonesBatchInstall.text = if (countInstallable > 0) "تثبيت ($countInstallable)" else "تثبيت"

            btnClonesBatchUninstall.isEnabled = countInstalled > 0
            btnClonesBatchUninstall.text = if (countInstalled > 0) "إزالة ($countInstalled)" else "إزالة"

            btnClonesBatchRemove.isEnabled = count > 0
            btnClonesBatchRemove.text = if (count > 0) "حذف ($count)" else "حذف"
        } else {
            cardClonesSelectionBar.isVisible = false
            btnClonesSelectMode.isVisible = true
            btnClonesSyncAccounts.isVisible = true
            btnClonesQuarantineAll.isVisible = true
        }
    }

    private fun exitClonesSelectionMode() {
        cloneAdapter.setSelectionMode(false)
        cardClonesSelectionBar.isVisible = false
        btnClonesSelectMode.isVisible = true
        btnClonesSyncAccounts.isVisible = true
        btnClonesQuarantineAll.isVisible = true
    }

    private fun findSavedSplitApks(baseApk: File): List<File> {
        val dir = baseApk.parentFile ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f ->
            f.isFile && f.name.endsWith(".apk") && f.name != baseApk.name
        }?.sortedBy { it.name }.orEmpty()
    }

    private fun deleteCloneStoredDir(apkPath: String) {
        if (apkPath.isBlank()) return
        runCatching {
            val clonesRoot = File(filesDir, "clones").canonicalPath + File.separator
            val parent = File(apkPath).parentFile ?: return
            if (parent.canonicalPath.startsWith(clonesRoot)) {
                parent.deleteRecursively()
            }
        }
    }

    private fun batchInstallSelectedClones() {
        val selected = cloneAdapter.getSelectedItems()
        val installable = selected.filter { !it.isInstalled && it.hasApk }
        if (installable.isEmpty()) {
            Toast.makeText(this, "None of the selected clones have an installable APK", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val hasRoot = RootHelper.isRootAvailable()
            val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()

            if (prefs.isRootInstallEnabled && hasRoot) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@MainActivity, "Silently installing ${installable.size} clones via root…", Toast.LENGTH_SHORT).show()
                    }
                }
                var successCount = 0
                for (item in installable) {
                    val baseApk = File(item.entry.apkPath)
                    val ok = RootHelper.installApk(baseApk, findSavedSplitApks(baseApk))
                    if (ok) successCount++
                }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    exitClonesSelectionMode()
                    renderClones()
                    Toast.makeText(this@MainActivity, "Installed $successCount of ${installable.size} clones", Toast.LENGTH_SHORT).show()
                }
            } else if (prefs.isShizukuInstallEnabled && hasShizuku) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@MainActivity, "Silently installing ${installable.size} clones via Shizuku…", Toast.LENGTH_SHORT).show()
                    }
                }
                var successCount = 0
                for (item in installable) {
                    val baseApk = File(item.entry.apkPath)
                    val ok = ShizukuInstaller.installApk(baseApk, findSavedSplitApks(baseApk))
                    if (ok) successCount++
                }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    exitClonesSelectionMode()
                    renderClones()
                    Toast.makeText(this@MainActivity, "Installed $successCount of ${installable.size} clones via Shizuku", Toast.LENGTH_SHORT).show()
                }
            } else {
                val canInstallNow = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
                if (canInstallNow) {
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        exitClonesSelectionMode()
                        for (item in installable) {
                            launchCloneEntryInstall(item.entry)
                        }
                    }
                } else {
                    val entriesToInstall = installable.map { it.entry }
                    val grantedSilently = when {
                        hasRoot -> RootHelper.grantInstallUnknownAppsPermission(packageName)
                        hasShizuku -> ShizukuInstaller.grantInstallUnknownAppsPermission(packageName)
                        else -> false
                    }
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        exitClonesSelectionMode()
                        if (grantedSilently && packageManager.canRequestPackageInstalls()) {
                            for (entry in entriesToInstall) {
                                launchCloneEntryInstall(entry)
                            }
                        } else {
                            pendingDirectInstallEntries = entriesToInstall
                            openUnknownAppSourcesScreen()
                        }
                    }
                }
            }
        }
    }

    private fun batchUninstallSelectedClones() {
        val selected = cloneAdapter.getSelectedItems()
        val installed = selected.filter { it.isInstalled }
        if (installed.isEmpty()) {
            Toast.makeText(this, "None of the selected clones are currently installed", Toast.LENGTH_SHORT).show()
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.confirm_batch_uninstall_title)
            .setMessage(getString(R.string.confirm_batch_uninstall_msg, installed.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.button_uninstall) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val hasRoot = RootHelper.isRootAvailable()
                    val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
                    if (prefs.isRootInstallEnabled && hasRoot) {
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this@MainActivity, "Silently uninstalling ${installed.size} clones via root…", Toast.LENGTH_SHORT).show()
                            }
                        }
                        var successCount = 0
                        for (item in installed) {
                            val ok = RootHelper.uninstallPackage(item.entry.clonePackage)
                            if (ok) {
                                history.removeClone(item.entry.clonePackage)
                                deleteCloneStoredDir(item.entry.apkPath)
                                successCount++
                            }
                        }
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            exitClonesSelectionMode()
                            renderClones()
                            Toast.makeText(this@MainActivity, "Uninstalled $successCount of ${installed.size} clones", Toast.LENGTH_SHORT).show()
                        }
                    } else if (prefs.isShizukuInstallEnabled && hasShizuku) {
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this@MainActivity, "Silently uninstalling ${installed.size} clones via Shizuku…", Toast.LENGTH_SHORT).show()
                            }
                        }
                        var successCount = 0
                        for (item in installed) {
                            val ok = ShizukuInstaller.uninstallPackage(item.entry.clonePackage)
                            if (ok) {
                                history.removeClone(item.entry.clonePackage)
                                deleteCloneStoredDir(item.entry.apkPath)
                                successCount++
                            }
                        }
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            exitClonesSelectionMode()
                            renderClones()
                            Toast.makeText(this@MainActivity, "Uninstalled $successCount of ${installed.size} clones via Shizuku", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            exitClonesSelectionMode()
                            for (item in installed) {
                                startSystemUninstaller(item.entry.clonePackage)
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun batchRemoveSelectedClones() {
        val selected = cloneAdapter.getSelectedItems()
        if (selected.isEmpty()) return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.confirm_batch_remove_title)
            .setMessage(getString(R.string.confirm_batch_remove_msg, selected.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.button_uninstall) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    for (item in selected) {
                        history.removeClone(item.entry.clonePackage)
                        deleteCloneStoredDir(item.entry.apkPath)
                    }
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        exitClonesSelectionMode()
                        renderClones()
                        Toast.makeText(this@MainActivity, "Removed ${selected.size} clones from list", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun setupSettingsTab() {
        updateSettingsUi()

        rowTheme.setOnClickListener { showThemeDialog() }

        switchPrefHue.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSettingsUi) prefs.isAutoHueEnabled = isChecked
        }
        switchPrefBadge.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSettingsUi) prefs.isBadgeIconsEnabled = isChecked
        }
        switchPrefShizuku.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSettingsUi) prefs.isShizukuInstallEnabled = isChecked
        }
        rowShizukuStatus.setOnClickListener {
            if (ShizukuInstaller.isShizukuAvailable() && !ShizukuInstaller.isShizukuPermissionGranted()) {
                ShizukuInstaller.requestPermission(1001)
            } else if (!ShizukuInstaller.isShizukuAvailable()) {
                Toast.makeText(this, R.string.shizuku_status_not_running, Toast.LENGTH_SHORT).show()
            }
        }
        switchPrefRoot.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingSettingsUi) prefs.isRootInstallEnabled = isChecked
        }

        rowClearCache.setOnClickListener { clearStagingCache() }

        btnLicenseRefresh.setOnClickListener {
            btnLicenseRefresh.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val res = LicenseManager.revalidateLive(applicationContext)
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    btnLicenseRefresh.isEnabled = true
                    when (res.status) {
                        LicenseManager.RevalidateStatus.VALID -> {
                            updateLicenseCardUi()
                            Toast.makeText(this@MainActivity, "تم التحقق — الاشتراك نشط ومربوط بالسيرفر", Toast.LENGTH_SHORT).show()
                        }
                        LicenseManager.RevalidateStatus.DENIED -> {
                            kickToActivation(res.message)
                        }
                        LicenseManager.RevalidateStatus.NETWORK_ERROR -> {
                            Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        btnLicenseLogout.setOnClickListener {
            LicenseManager.logout(this)
            val intent = Intent(this, ActivationActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        }

        populateAboutCardUi()

        tvAboutDeviceInfo.setOnClickListener {
            val devId = LicenseManager.getDeviceId(this)
            runCatching {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("E-Plus Device ID", devId))
                Toast.makeText(this, "تم نسخ معرف الجهاز: $devId", Toast.LENGTH_SHORT).show()
            }
        }

        btnCheckUpdates.setOnClickListener {
            btnCheckUpdates.isEnabled = false
            btnCheckUpdates.text = "جاري التحقق من التحديثات…"
            tvUpdateStatus.text = "جاري الاتصال بسيرفر التحديثات…"
            dev.cloneforge.app.security.ClonerUpdater.checkForUpdate(this, manual = true) { result ->
                btnCheckUpdates.isEnabled = true
                btnCheckUpdates.text = "التحقق من آخر التحديثات"
                when (result.status) {
                    dev.cloneforge.app.security.ClonerUpdater.UpdateCheckStatus.UPDATE_AVAILABLE -> {
                        tvUpdateStatus.text = "يتوفر تحديث جديد: v${result.latestVersion}"
                        tvUpdateStatus.setTextColor(Color.parseColor("#34D399"))
                    }
                    dev.cloneforge.app.security.ClonerUpdater.UpdateCheckStatus.UP_TO_DATE -> {
                        tvUpdateStatus.text = "✓ ${result.message}"
                        tvUpdateStatus.setTextColor(Color.parseColor("#34D399"))
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    }
                    dev.cloneforge.app.security.ClonerUpdater.UpdateCheckStatus.ERROR -> {
                        tvUpdateStatus.text = result.message
                        tvUpdateStatus.setTextColor(Color.parseColor("#F59E0B"))
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun populateAboutCardUi() {
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val verName = pi?.versionName.orEmpty().ifBlank { "2.4.0" }
        val verCode = if (pi != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
        } else 6L
        val devId = LicenseManager.getDeviceId(this)
        val abi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }

        tvAboutVersion.text = "الإصدار v$verName (Build $verCode) · E-Plus Bot"
        tvAboutDeviceInfo.text = buildString {
            appendLine("الحزمة: $packageName")
            appendLine("النظام: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $abi")
            append("معرف الجهاز: $devId (اضغط للنسخ)")
        }
    }

    private fun updateSettingsUi() {
        isUpdatingSettingsUi = true
        try {
            tvThemeSummary.text = when (prefs.themeMode) {
                AppCompatDelegate.MODE_NIGHT_NO -> getString(R.string.theme_light)
                AppCompatDelegate.MODE_NIGHT_YES -> getString(R.string.theme_dark)
                else -> getString(R.string.theme_system)
            }
            switchPrefHue.isChecked = prefs.isAutoHueEnabled
            switchPrefBadge.isChecked = prefs.isBadgeIconsEnabled
        } finally {
            isUpdatingSettingsUi = false
        }

        updateLicenseCardUi()
        updateCacheSummary()

        lifecycleScope.launch(Dispatchers.IO) {
            val hasShizukuRunning = ShizukuInstaller.isShizukuAvailable()
            val hasShizukuGranted = ShizukuInstaller.isShizukuPermissionGranted()
            val hasRoot = RootHelper.isRootAvailable()
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                isUpdatingSettingsUi = true
                try {
                    when {
                        hasShizukuGranted -> {
                            tvShizukuStatus.text = getString(R.string.shizuku_status_authorized)
                            tvShizukuStatus.setTextColor(Color.parseColor("#34D399"))
                            ivShizukuStatusIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#34D399"))
                            switchPrefShizuku.isEnabled = true
                            switchPrefShizuku.isChecked = prefs.isShizukuInstallEnabled
                        }
                        hasShizukuRunning -> {
                            tvShizukuStatus.text = getString(R.string.shizuku_status_permission_needed)
                            tvShizukuStatus.setTextColor(Color.parseColor("#FF9800"))
                            ivShizukuStatusIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#FF9800"))
                            switchPrefShizuku.isEnabled = false
                            switchPrefShizuku.isChecked = false
                        }
                        else -> {
                            tvShizukuStatus.text = getString(R.string.shizuku_status_not_running)
                            tvShizukuStatus.setTextColor(Color.GRAY)
                            ivShizukuStatusIcon.imageTintList = ColorStateList.valueOf(Color.GRAY)
                            switchPrefShizuku.isEnabled = false
                            switchPrefShizuku.isChecked = false
                        }
                    }

                    if (hasRoot) {
                        tvRootStatus.text = getString(R.string.root_status_granted)
                        tvRootStatus.setTextColor(Color.parseColor("#34D399"))
                        ivRootStatusIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#34D399"))
                        switchPrefRoot.isEnabled = true
                        switchPrefRoot.isChecked = prefs.isRootInstallEnabled
                    } else {
                        tvRootStatus.text = getString(R.string.root_status_not_granted)
                        tvRootStatus.setTextColor(Color.GRAY)
                        ivRootStatusIcon.imageTintList = ColorStateList.valueOf(Color.GRAY)
                        switchPrefRoot.isEnabled = false
                        switchPrefRoot.isChecked = false
                    }

                    when {
                        hasShizukuGranted -> {
                            tvClonesHeroEngine.text = "محرك العزل · Shizuku UID 2000"
                            tvHeaderSubtitle.text = "مساحة معزولة · Shizuku"
                        }
                        hasRoot -> {
                            tvClonesHeroEngine.text = "محرك العزل · Root (su=0)"
                            tvHeaderSubtitle.text = "مساحة معزولة · Root"
                        }
                        else -> {
                            tvClonesHeroEngine.text = "محرك العزل · مثبّت النظام"
                            tvHeaderSubtitle.text = getString(R.string.app_subtitle)
                        }
                    }
                } finally {
                    isUpdatingSettingsUi = false
                }
            }
        }
    }

    private fun updateLicenseCardUi() {
        val summary = LicenseManager.getSessionSummary(this)
        tvLicenseMaskedKey.text = summary.maskedKey
        tvLicensePlanBadge.text = "${summary.planDisplay} · متصل ومربوط بالبوت"
        tvLicenseExpiryInfo.text = summary.expiryDisplay
        tvHeaderPlanPill.text = summary.planDisplay.trim().uppercase().take(12).ifBlank { "PRO" }
    }

    private fun kickToActivation(reason: String) {
        if (isFinishing || isDestroyed) return
        LicenseManager.invalidateActiveLease()
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
        val intent = Intent(this, ActivationActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(ActivationActivity.EXTRA_KICKOUT_REASON, reason)
        }
        startActivity(intent)
        finish()
    }

    private fun startLicenseHeartbeat() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    delay(180_000L)
                    val res = withContext(Dispatchers.IO) {
                        LicenseManager.revalidateLive(applicationContext)
                    }
                    when (res.status) {
                        LicenseManager.RevalidateStatus.VALID -> updateLicenseCardUi()
                        LicenseManager.RevalidateStatus.DENIED -> {
                            kickToActivation(res.message)
                            break
                        }
                        LicenseManager.RevalidateStatus.NETWORK_ERROR -> {
                            if (!LicenseManager.hasActiveInMemoryLease()) {
                                kickToActivation("انتهت جلسة التحقق — تأكد من الإنترنت لإعادة التحقق من المفتاح")
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showThemeDialog() {
        val themes = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val currentIdx = when (prefs.themeMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> 1
            AppCompatDelegate.MODE_NIGHT_YES -> 2
            else -> 0
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_theme)
            .setSingleChoiceItems(themes, currentIdx) { dialog, which ->
                prefs.themeMode = when (which) {
                    1 -> AppCompatDelegate.MODE_NIGHT_NO
                    2 -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
                tvThemeSummary.text = themes[which]
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateCacheSummary() {
        lifecycleScope.launch(Dispatchers.IO) {
            val dirs = listOfNotNull(
                File(filesDir, "cloneforge/staging"),
                File(cacheDir, "staging"),
                externalCacheDir?.let { File(it, "adb_stage") }
            )
            val sizeBytes = dirs.sumOf { dir ->
                if (dir.exists()) dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
            }
            val mb = sizeBytes / (1024.0 * 1024.0)
            val text = String.format(java.util.Locale.US, "%.2f MB ملفات مؤقتة", mb)
            val pct = if (mb > 0.05) ((mb / 200.0) * 100.0).toInt().coerceIn(5, 100) else 0
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) {
                    tvCacheSummary.text = text
                    barCacheUsage.setProgressCompat(pct, true)
                }
            }
        }
    }

    private fun clearStagingCache() {
        if (CloneBus.activeJobRunning) {
            Toast.makeText(this, "لا يمكن مسح الملفات المؤقتة أثناء وجود عملية استنساخ قيد التشغيل", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val dirs = listOfNotNull(
                File(filesDir, "cloneforge/staging"),
                File(cacheDir, "staging"),
                externalCacheDir?.let { File(it, "adb_stage") }
            )
            val beforeBytes = dirs.sumOf { dir ->
                if (dir.exists()) dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
            }
            for (dir in dirs) {
                if (dir.exists()) dir.deleteRecursively()
            }

            val mbFreed = beforeBytes / (1024.0 * 1024.0)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                updateCacheSummary()
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.toast_cache_cleared, String.format(java.util.Locale.US, "%.2f MB", mbFreed)),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun computeStageCeiling(pct: Int): Int = when {
        pct < 10 -> 9
        pct < 26 -> 24
        pct < 40 -> 38
        pct < 54 -> 52
        pct < 66 -> 64
        pct < 82 -> 80
        pct < 94 -> 92
        pct < 97 -> 96
        else -> 99
    }

    private fun startCloneProgressTicker() {
        cloneProgressTickerJob?.cancel()
        cloneProgressTickerJob = lifecycleScope.launch {
            var tickCount = 0
            while (isActive && cloneProgressRunning) {
                delay(1000L)
                if (!cloneProgressRunning) break
                tickCount++
                if (tickCount % 2 == 1 && cloneDisplayedPct < cloneStageCeilingPct) {
                    cloneDisplayedPct = (cloneDisplayedPct + 1).coerceAtMost(cloneStageCeilingPct)
                    barCloneProgress.setProgressCompat(cloneDisplayedPct, true)
                }
                val elapsedSec = ((System.currentTimeMillis() - cloneJobStartedAtMs) / 1000L).coerceAtLeast(0L)
                tvCloneProgPct.text = "${cloneDisplayedPct}% · ${elapsedSec}ث"
            }
        }
    }

    private fun beginImmediateCloneProgressUi(label: String, totalClones: Int) {
        cloneAutoHideJob?.cancel()
        cloneProgressRunning = true
        cloneJobStartedAtMs = System.currentTimeMillis()
        cloneDisplayedPct = 2
        cloneStageCeilingPct = 9
        cloneActiveIndexTracked = -1

        cardLiveCloneProgress.isVisible = true
        progCloneSpinner.isVisible = true
        btnCloneProgDismiss.isVisible = false
        btnCloneProgOpenTab.isVisible = true
        tvCloneProgTitle.text = if (totalClones > 1) {
            "جاري استنساخ $label ($totalClones نسخ)…"
        } else {
            "جاري استنساخ $label…"
        }
        tvCloneProgStage.text = "جاري بدء محرك الاستنساخ وتجهيز العزل…"
        barCloneProgress.isIndeterminate = false
        barCloneProgress.setProgressCompat(2, false)
        tvCloneProgPct.text = "2% · 0ث"
        startCloneProgressTicker()
    }

    private fun onCloneBusEventUi(event: CloneBus.CloneProgressEvent) {
        if (event === lastHandledBusEvent) return
        lastHandledBusEvent = event
        val confirmIntent = event.confirmIntent
        if (confirmIntent != null && event.sessionId > 0 && event.sessionId != lastConfirmSessionIdLaunched) {
            lastConfirmSessionIdLaunched = event.sessionId
            runCatching {
                startActivity(confirmIntent)
            }.onFailure { t ->
                Log.w(TAG, "Unable to open PackageInstaller confirm dialog from MainActivity", t)
            }
        }
        cloneAutoHideJob?.cancel()
        val labelBase = event.labelPrefix.ifBlank { event.targetPackage.ifBlank { "النسخة" } }
        val stepPos = if (event.stepIndex > 0) event.stepIndex else event.cloneIndex
        val cloneTitle = when {
            event.totalClones > 1 && event.cloneIndex > 0 ->
                "$labelBase (#${event.cloneIndex} — $stepPos من ${event.totalClones})"
            event.cloneIndex > 0 -> "$labelBase #${event.cloneIndex}"
            else -> labelBase
        }

        if (!event.finished) {
            if (!cloneProgressRunning || cloneJobStartedAtMs == 0L) {
                cloneJobStartedAtMs = System.currentTimeMillis()
                cloneProgressRunning = true
                startCloneProgressTicker()
            }
            if (event.cloneIndex > 0 && event.cloneIndex != cloneActiveIndexTracked && event.percent <= 12) {
                cloneActiveIndexTracked = event.cloneIndex
                cloneDisplayedPct = event.percent.coerceAtLeast(2)
            } else if (event.percent > cloneDisplayedPct) {
                cloneDisplayedPct = event.percent.coerceIn(2, 99)
            }
            cloneStageCeilingPct = computeStageCeiling(cloneDisplayedPct)

            cardLiveCloneProgress.isVisible = true
            progCloneSpinner.isVisible = true
            btnCloneProgDismiss.isVisible = false
            btnCloneProgOpenTab.isVisible = bottomNav.selectedItemId != R.id.nav_clones
            tvCloneProgTitle.text = "جاري إنشاء: $cloneTitle"
            tvCloneProgStage.text = event.message.ifBlank { "جاري معالجة وتجهيز حزمة النسخة…" }
            barCloneProgress.isIndeterminate = false
            barCloneProgress.setProgressCompat(cloneDisplayedPct, true)
            val elapsedSec = ((System.currentTimeMillis() - cloneJobStartedAtMs) / 1000L).coerceAtLeast(0L)
            tvCloneProgPct.text = "${cloneDisplayedPct}% · ${elapsedSec}ث"
            return
        }

        renderClones()
        val moreClonesStillRunning = CloneBus.activeJobRunning && event.totalClones > 1 && stepPos in 1 until event.totalClones
        if (moreClonesStillRunning && event.success) {
            tvCloneProgTitle.text = "اكتمل $cloneTitle — جاري تجهيز النسخة التالية…"
            tvCloneProgStage.text = event.message
            barCloneProgress.setProgressCompat(100, true)
            tvCloneProgPct.text = "100%"
            return
        }

        cloneProgressRunning = false
        cloneProgressTickerJob?.cancel()
        cardLiveCloneProgress.isVisible = true
        progCloneSpinner.isVisible = false
        btnCloneProgDismiss.isVisible = true
        btnCloneProgOpenTab.isVisible = bottomNav.selectedItemId != R.id.nav_clones

        if (event.success) {
            cloneDisplayedPct = 100
            barCloneProgress.isIndeterminate = false
            barCloneProgress.setProgressCompat(100, true)
            val elapsedSec = if (cloneJobStartedAtMs > 0L) {
                ((System.currentTimeMillis() - cloneJobStartedAtMs) / 1000L).coerceAtLeast(1L)
            } else 1L
            tvCloneProgTitle.text = "اكتمل إنشاء وتثبيت: $cloneTitle"
            tvCloneProgPct.text = "100% · ${elapsedSec}ث"
            tvCloneProgStage.text = event.message.ifBlank { "النسخة جاهزة الآن داخل قائمة النسخ" }
            cloneAutoHideJob = lifecycleScope.launch {
                delay(9000L)
                if (!cloneProgressRunning) {
                    cardLiveCloneProgress.isVisible = false
                }
            }
        } else {
            tvCloneProgTitle.text = "تعذر إكمال استنساخ: $cloneTitle"
            tvCloneProgPct.text = "تنبيه"
            tvCloneProgStage.text = event.message.ifBlank { getString(R.string.notif_install_failed_generic) }
        }
    }

    private fun collectCloneBus() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                CloneBus.latest.value?.let { latest ->
                    if (CloneBus.activeJobRunning || !latest.finished) {
                        onCloneBusEventUi(latest)
                    }
                }
                CloneBus.events.collect { event ->
                    onCloneBusEventUi(event)
                }
            }
        }
    }

    private fun openUnknownAppSourcesScreen() {
        awaitingUnknownSourcesReturn = true
        Toast.makeText(
            this,
            "فعّل السماح بتثبيت التطبيقات لـ E-Plus Cloner وسيستكمل التثبيت تلقائياً فور رجوعك",
            Toast.LENGTH_LONG
        ).show()
        val pkgIntent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:$packageName")
        )
        val launched = runCatching {
            unknownAppSourcesLauncher.launch(pkgIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            val fallbackLaunched = runCatching {
                unknownAppSourcesLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
                true
            }.getOrDefault(false)
            if (!fallbackLaunched) {
                awaitingUnknownSourcesReturn = false
                Toast.makeText(this, R.string.toast_open_settings_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun handleReturnFromUnknownSources() {
        if (!awaitingUnknownSourcesReturn && pendingRequest == null && pendingDirectInstallEntries.isEmpty()) {
            return
        }
        awaitingUnknownSourcesReturn = false
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
        if (canInstall) {
            val req = pendingRequest
            if (req != null) {
                pendingRequest = null
                requestNotificationThenStart(req)
                return
            }
            val directList = pendingDirectInstallEntries
            if (directList.isNotEmpty()) {
                pendingDirectInstallEntries = emptyList()
                for (entry in directList) {
                    launchCloneEntryInstall(entry)
                }
                return
            }
        } else if (pendingRequest != null || pendingDirectInstallEntries.isNotEmpty()) {
            Snackbar.make(findViewById(R.id.ll_main_root), R.string.install_permission_rationale, Snackbar.LENGTH_INDEFINITE)
                .setAction("تفعيل الصلاحية") {
                    openUnknownAppSourcesScreen()
                }
                .show()
        }
    }

    override fun onPause() {
        CloneBus.mainActivityInForeground = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        CloneBus.mainActivityInForeground = true
        if (!LicenseManager.hasActiveInMemoryLease()) {
            kickToActivation("انتهت الجلسة — جاري إعادة التحقق من المفتاح")
            return
        }
        if (LicenseManager.needsBackgroundRevalidation(60_000L)) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = LicenseManager.revalidateLive(applicationContext)
                withContext(Dispatchers.Main) {
                    if (res.status == LicenseManager.RevalidateStatus.DENIED) {
                        kickToActivation(res.message)
                    } else if (res.status == LicenseManager.RevalidateStatus.VALID) {
                        updateLicenseCardUi()
                    }
                }
            }
        }
        renderClones()
        updateSettingsUi()
        dev.cloneforge.app.security.ClonerUpdater.resumePendingUpdateIfPermitted(this)
        handleReturnFromUnknownSources()
    }

    private fun loadInstalledApps() {
        appLoadingView.isVisible = true
        appEmptyView.isVisible = false
        lifecycleScope.launch {
            allApps = fetchInstalledApps()
            appLoadingView.isVisible = false
            applyFilter()
        }
    }

    private suspend fun fetchInstalledApps(): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = packageManager
        try {
            pm.getInstalledPackages(PackageManager.GET_META_DATA)
                .asSequence()
                .mapNotNull { info ->
                    val ai = info.applicationInfo ?: return@mapNotNull null
                    val launch = pm.getLaunchIntentForPackage(info.packageName)
                    if (launch == null) return@mapNotNull null
                    AppItem(
                        label = ai.loadLabel(pm).toString(),
                        packageName = info.packageName,
                        icon = ai.loadIcon(pm),
                        isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    )
                }
                .filter { !isSelf(it.packageName) && !CLONE_PKG_REGEX.matches(it.packageName) }
                .sortedBy { it.label.lowercase() }
                .toList()
        } catch (t: Throwable) {
            Log.w(TAG, "package scan failed", t)
            emptyList()
        }
    }

    private fun isSelf(packageName: String): Boolean = packageName == this.packageName

    private fun matchesAppCategory(app: AppItem, category: String): Boolean {
        if (category == "all") return true
        val pkg = app.packageName.lowercase()
        val lbl = app.label.lowercase()
        return when (category) {
            "rewards" -> pkg.startsWith("com.microsoft.") ||
                lbl.contains("bing") || lbl.contains("rewards") || lbl.contains("start") || lbl.contains("edge")
            "browsers" -> pkg.contains("browser") || pkg.contains("chrome") || pkg.contains("firefox") ||
                pkg.contains("brave") || pkg.contains("opera") || pkg.contains("emmx") ||
                pkg.contains("sbrowser") || pkg.contains("kiwi") || pkg.contains("duckduckgo") ||
                lbl.contains("browser") || lbl.contains("edge") || lbl.contains("chrome")
            "social" -> pkg.contains("whatsapp") || pkg.contains("telegram") || pkg.contains("facebook") ||
                pkg.contains("instagram") || pkg.contains("twitter") || pkg.contains("discord") ||
                pkg.contains("tiktok") || pkg.contains("musically") || pkg.contains("snapchat") ||
                pkg.contains("messenger") || pkg.contains("viber")
            else -> true
        }
    }

    private fun appSortPriority(app: AppItem): Int = when {
        app.packageName == "com.microsoft.bing" -> 0
        app.packageName == "com.microsoft.emmx" -> 1
        app.packageName.startsWith("com.microsoft.") -> 2
        else -> 3
    }

    private fun applyFilter() {
        if (!this::appAdapter.isInitialized) return
        val query = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val includeSystem = includeSystemSwitch.isChecked
        val filtered = allApps
            .filter { app ->
                (!app.isSystem || includeSystem) &&
                    matchesAppCategory(app, selectedAppCategory) &&
                    (query.isEmpty() ||
                        app.label.lowercase().contains(query) ||
                        app.packageName.lowercase().contains(query))
            }
            .sortedWith(compareBy<AppItem>({ appSortPriority(it) }, { it.label.lowercase() }))
        appAdapter.submitList(filtered)
        appEmptyView.isVisible = filtered.isEmpty()
        appRecycler.isVisible = filtered.isNotEmpty()
        appCountBadge.text = "${filtered.size} تطبيق"
    }

    private fun renderClones() {
        lifecycleScope.launch(Dispatchers.IO) {
            val pm = packageManager
            val items = history.clones().map { entry ->
                val installed = try {
                    pm.getPackageInfo(entry.clonePackage, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
                val hasApk = entry.apkPath.isNotBlank() && File(entry.apkPath).isFile
                CloneItem(entry, installed, hasApk)
            }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || !this@MainActivity::cloneAdapter.isInitialized) {
                    return@withContext
                }
                cloneAdapter.submitList(items)
                cloneEmptyView.isVisible = items.isEmpty()
                cloneRecycler.isVisible = items.isNotEmpty()
                val installedCount = items.count { it.isInstalled }
                val boundCount = items.count { it.entry.boundEmail.isNotBlank() }
                tvClonesHeroCount.text = installedCount.toString()
                cloneCountBadge.text = if (boundCount > 0) {
                    "$installedCount مثبتة · $boundCount مربوطة بحساب"
                } else {
                    "$installedCount مثبتة"
                }
                tvClonesHeroBound.text = if (boundCount > 0) {
                    "$boundCount حساب مربوط"
                } else {
                    "متزامن مع البوت"
                }
            }
        }
    }

    private fun launchCloneDirectly(clonePackage: String) {
        val launch = packageManager.getLaunchIntentForPackage(clonePackage)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }.onFailure {
                Toast.makeText(this, R.string.toast_clone_not_installed, Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, R.string.toast_clone_not_installed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openClone(entry: CloneHistoryStore.CloneEntry) {
        if (!LicenseManager.hasActiveInMemoryLease()) {
            kickToActivation("يرجى تأكيد صلاحية المفتاح أولاً")
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            CloneIsolationGuard.activateExclusive(
                context = applicationContext,
                targetClonePackage = entry.clonePackage,
                freezeSiblingsOnRoot = false
            )
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                renderClones()
                launchCloneDirectly(entry.clonePackage)
            }
        }
    }

    private fun openBingQrMode(entry: CloneHistoryStore.CloneEntry) {
        if (!LicenseManager.hasActiveInMemoryLease()) {
            kickToActivation("يرجى تأكيد صلاحية المفتاح أولاً")
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            CloneIsolationGuard.activateExclusive(
                context = applicationContext,
                targetClonePackage = entry.clonePackage,
                freezeSiblingsOnRoot = false
            )
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                renderClones()
                val qrIntent = Intent(Intent.ACTION_VIEW, Uri.parse("bing://qrcode")).apply {
                    setPackage(entry.clonePackage)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val launched = runCatching {
                    startActivity(qrIntent)
                    true
                }.getOrDefault(false)
                if (!launched) {
                    launchCloneDirectly(entry.clonePackage)
                }
            }
        }
    }

    private fun quarantineSingleCloneUi(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = when {
                RootHelper.isRootAvailable() -> RootHelper.quarantineCloneBackground(entry.clonePackage, false)
                ShizukuInstaller.isShizukuPermissionGranted() -> ShizukuInstaller.quarantineCloneBackground(entry.clonePackage)
                else -> false
            }
            if (ok) {
                history.updateCloneMetadata(clonePackage = entry.clonePackage, isQuarantined = true)
            }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                renderClones()
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "تم إيقاف وعزل ${entry.cloneLabel} بالخلفية" else "تعذر العزل (يتطلب روت أو شيزوكو)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun showBindAccountDialog(entry: CloneHistoryStore.CloneEntry) {
        val accounts = CloudAccountsStore.getOrderedAccounts(this)
        val labels = ArrayList<String>(accounts.size + 2)
        labels.add("بدون ربط حساب (إلغاء الربط)")
        labels.add("إدخال بريد إلكتروني يدوياً...")

        var preselectedIdx = if (entry.boundEmail.isBlank()) 0 else -1
        for ((idx, acct) in accounts.withIndex()) {
            val batchTag = if (acct.batchNumber > 0) " [باتش ${acct.batchNumber}]" else ""
            val existingOwner = history.findByEmail(acct.email, entry.originalPackage)
            val label = when {
                acct.email.equals(entry.boundEmail, ignoreCase = true) -> {
                    preselectedIdx = idx + 2
                    "✓ ${acct.email}$batchTag"
                }
                existingOwner != null -> "${acct.email}$batchTag (مرتبط بـ ${existingOwner.cloneLabel})"
                else -> "${acct.email}$batchTag"
            }
            labels.add(label)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("ربط حساب البوت — ${entry.cloneLabel}")
            .setSingleChoiceItems(labels.toTypedArray(), preselectedIdx) { dlg, which ->
                dlg.dismiss()
                when (which) {
                    0 -> {
                        history.updateCloneMetadata(entry.clonePackage, boundEmail = "", batchNumber = 0)
                        pushBindingsInBackground()
                        renderClones()
                        Toast.makeText(this, "تم إلغاء ربط الحساب من ${entry.cloneLabel}", Toast.LENGTH_SHORT).show()
                    }
                    1 -> promptManualEmailForClone(entry)
                    else -> {
                        val picked = accounts.getOrNull(which - 2) ?: return@setSingleChoiceItems
                        history.updateCloneMetadata(
                            clonePackage = entry.clonePackage,
                            boundEmail = picked.email,
                            batchNumber = picked.batchNumber
                        )
                        pushBindingsInBackground()
                        renderClones()
                        Toast.makeText(this, "تم ربط ${entry.cloneLabel} بحساب ${picked.email}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNeutralButton("مزامنة الحسابات") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val outcome = CloudAccountsStore.syncFromCloudAndDevice(applicationContext)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        renderClones()
                        Toast.makeText(this@MainActivity, outcome.sourceSummary, Toast.LENGTH_SHORT).show()
                        showBindAccountDialog(history.findByClonePackage(entry.clonePackage) ?: entry)
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun promptManualEmailForClone(entry: CloneHistoryStore.CloneEntry) {
        val input = TextInputEditText(this).apply {
            hint = "example@outlook.com"
            setText(entry.boundEmail)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("البريد الإلكتروني لـ ${entry.cloneLabel}")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val email = input.text?.toString()?.trim()?.lowercase().orEmpty()
                if (email.isNotEmpty() && !email.contains("@")) {
                    Toast.makeText(this, "يرجى إدخال بريد إلكتروني صحيح", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val matchAcct = CloudAccountsStore.getOrderedAccounts(this)
                    .firstOrNull { it.email.equals(email, ignoreCase = true) }
                history.updateCloneMetadata(
                    clonePackage = entry.clonePackage,
                    boundEmail = email,
                    batchNumber = matchAcct?.batchNumber ?: 0
                )
                pushBindingsInBackground()
                renderClones()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pushBindingsInBackground() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val arr = CloudAccountsStore.buildBindingsJsonArray(applicationContext, history)
                LicenseManager.pushCloudBindings(applicationContext, arr)
            }
        }
    }

    private fun showCloneControlCenter(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val frozen = RootHelper.isCloneFrozen(entry.clonePackage)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                val options = arrayOf(
                    "تشغيل النسخة (مع عزل باقي النسخ)",
                    "ربط أو تغيير حساب البوت",
                    "فتح التحقق السريع (Bing QR)",
                    "إيقاف وعزل النسخة بالخلفية",
                    if (frozen) "فك التجميد الكامل للنسخة" else "تجميد النسخة بالكامل",
                    "عرض مواصفات الهاتف المعزولة",
                    "توليد هاتف جديد للنسخة",
                    "تعيين بروكسي خاص للنسخة",
                    "نسخ احتياطي لبيانات النسخة",
                    "استعادة بيانات النسخة"
                )
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(entry.cloneLabel)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> openClone(entry)
                            1 -> showBindAccountDialog(entry)
                            2 -> openBingQrMode(entry)
                            3 -> quarantineSingleCloneUi(entry)
                            4 -> toggleFreezeCloneUi(entry, !frozen)
                            5 -> inspectCloneIdentity(entry)
                            6 -> rotateCloneIdentityUi(entry)
                            7 -> promptCloneProxyUi(entry)
                            8 -> backupCloneUi(entry)
                            9 -> restoreCloneUi(entry)
                        }
                    }
                    .show()
            }
        }
    }

    private fun inspectCloneIdentity(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val raw = RootHelper.readCloneIdentity(entry.clonePackage)
            val msg = if (raw == null) {
                "No identity profile generated yet. Launch the clone once first."
            } else {
                runCatching {
                    val j = org.json.JSONObject(raw)
                    val proxyHost = j.optString("proxy_host")
                    val proxyPort = j.optString("proxy_port")
                    val proxyStr = if (proxyHost.isNotEmpty() && proxyPort.isNotEmpty()) "$proxyHost:$proxyPort" else "Direct (None)"
                    buildString {
                        appendLine("Device: ${j.optString("brand")} ${j.optString("model")} (${j.optString("device")})")
                        appendLine("Android: ${j.optString("release")} | Patch: ${j.optString("security_patch")}")
                        appendLine("SoC: ${j.optString("soc_model")} | Cores: ${j.optString("cpu_cores")} | RAM: ${j.optString("ram_gb")} GB")
                        appendLine("GPU: ${j.optString("gl_renderer")}")
                        appendLine("Android ID: ${j.optString("android_id")}")
                        appendLine("Ad ID: ${j.optString("advertising_id")}")
                        appendLine("IMEI: ${j.optString("imei")}")
                        appendLine("MAC: ${j.optString("mac_address")}")
                        appendLine("Serial: ${j.optString("serial_number")}")
                        append("Proxy: $proxyStr")
                    }
                }.getOrElse { raw }
            }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("${entry.cloneLabel} Identity")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun rotateCloneIdentityUi(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = RootHelper.rotateCloneIdentity(entry.clonePackage)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "New identity ready! Launching..." else "Root rotation failed",
                    Toast.LENGTH_SHORT
                ).show()
                if (ok) openClone(entry)
            }
        }
    }

    private fun toggleFreezeCloneUi(entry: CloneHistoryStore.CloneEntry, freeze: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = RootHelper.setCloneFrozen(entry.clonePackage, freeze)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                Toast.makeText(
                    this@MainActivity,
                    if (ok) (if (freeze) "Clone frozen" else "Clone unfrozen") else "Root action failed",
                    Toast.LENGTH_SHORT
                ).show()
                renderClones()
            }
        }
    }

    private fun promptCloneProxyUi(entry: CloneHistoryStore.CloneEntry) {
        val input = TextInputEditText(this).apply {
            hint = "host:port (leave empty to clear)"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Per-Clone Proxy (${entry.cloneLabel})")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val text = input.text?.toString()?.trim().orEmpty()
                val host: String
                val port: String
                if (text.isEmpty()) {
                    host = ""
                    port = ""
                } else {
                    val parts = text.split(":", limit = 2)
                    host = parts.getOrNull(0)?.trim().orEmpty()
                    port = parts.getOrNull(1)?.trim().orEmpty()
                    val portNum = port.toIntOrNull()
                    if (host.isEmpty() || portNum == null || portNum !in 1..65535) {
                        Toast.makeText(this, "صيغة البروكسي غير صحيحة — استخدم host:port (مثال 127.0.0.1:8080)", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = RootHelper.setCloneProxy(entry.clonePackage, host, port)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        Toast.makeText(
                            this@MainActivity,
                            if (ok) "Proxy updated & clone stopped" else "Failed to update proxy (launch clone once first)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun backupCloneUi(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val out = RootHelper.backupCloneData(entry.clonePackage)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                Toast.makeText(
                    this@MainActivity,
                    if (out != null) "Backed up to $out" else "Backup failed (root required)",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun restoreCloneUi(entry: CloneHistoryStore.CloneEntry) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = RootHelper.restoreCloneData(entry.clonePackage)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "Session restored!" else "Restore failed (no backup found)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun installCloneApk(entry: CloneHistoryStore.CloneEntry) {
        val apkFile = File(entry.apkPath)
        if (!apkFile.isFile) {
            Toast.makeText(this, "Clone APK not found in storage", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val hasRoot = RootHelper.isRootAvailable()
            val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
            val splits = findSavedSplitApks(apkFile)

            if (prefs.isRootInstallEnabled && hasRoot) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@MainActivity, "Installing ${entry.cloneLabel} silently via root…", Toast.LENGTH_SHORT).show()
                    }
                }
                val ok = RootHelper.installApk(apkFile, splits)
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    if (ok) {
                        Toast.makeText(this@MainActivity, "Installed ${entry.cloneLabel} successfully!", Toast.LENGTH_SHORT).show()
                        renderClones()
                    } else {
                        Toast.makeText(this@MainActivity, "Root installation failed", Toast.LENGTH_LONG).show()
                    }
                }
            } else if (prefs.isShizukuInstallEnabled && hasShizuku) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@MainActivity, "Installing ${entry.cloneLabel} silently via Shizuku…", Toast.LENGTH_SHORT).show()
                    }
                }
                val ok = ShizukuInstaller.installApk(apkFile, splits)
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    if (ok) {
                        Toast.makeText(this@MainActivity, "Installed ${entry.cloneLabel} successfully via Shizuku!", Toast.LENGTH_SHORT).show()
                        renderClones()
                    } else {
                        Toast.makeText(this@MainActivity, "Shizuku installation failed", Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
                if (canInstall) {
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            launchCloneEntryInstall(entry)
                        }
                    }
                } else {
                    val grantedSilently = when {
                        hasRoot -> RootHelper.grantInstallUnknownAppsPermission(packageName)
                        hasShizuku -> ShizukuInstaller.grantInstallUnknownAppsPermission(packageName)
                        else -> false
                    }
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        if (grantedSilently && packageManager.canRequestPackageInstalls()) {
                            launchCloneEntryInstall(entry)
                        } else {
                            pendingDirectInstallEntries = listOf(entry)
                            openUnknownAppSourcesScreen()
                        }
                    }
                }
            }
        }
    }

    /**
     * Installs a saved clone APK bundle. For Split-APK apps (e.g., Microsoft Bing with
     * ABI + density splits), ALWAYS uses an atomic multi-APK PackageInstaller session so
     * Google Play Protect receives every required split instead of rejecting with -22.
     */
    private fun launchCloneEntryInstall(entry: CloneHistoryStore.CloneEntry) {
        val baseApk = File(entry.apkPath)
        if (!baseApk.isFile) return
        val splits = findSavedSplitApks(baseApk)
        if (splits.isNotEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    ClonePackageInstaller(applicationContext).installCloneBundle(
                        mutatedPackageName = entry.clonePackage,
                        signedBaseApk = baseApk,
                        signedSplitApks = splits,
                        silent = false,
                        appLabel = entry.cloneLabel,
                        origPackageName = entry.originalPackage
                    )
                }.onFailure { t ->
                    Log.w(TAG, "Multi-APK PackageInstaller session failed for ${entry.clonePackage}", t)
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this@MainActivity,
                                "تعذر بدء تثبيت حزمة النسخة (${t.message ?: "خطأ"})",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            return
        }
        launchDirectApkViewIntent(baseApk)
    }

    private fun launchDirectApkViewIntent(apkFile: File) {
        if (!apkFile.isFile) return
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        }.onFailure { t ->
            Log.w(TAG, "Unable to launch APK installer for $apkFile", t)
            Toast.makeText(this, "تعذر فتح مثبّت الحزم لهذا الملف", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmRemoveClone(entry: CloneHistoryStore.CloneEntry) {
        val isInstalled = try {
            packageManager.getPackageInfo(entry.clonePackage, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

        val message = if (isInstalled) {
            "سيتم إزالة ${entry.cloneLabel} من القائمة وحذف ملف الـ APK المحفوظ وإلغاء تثبيت التطبيق من الهاتف. هل تريد المتابعة؟"
        } else {
            "سيتم إزالة ${entry.cloneLabel} من قائمة النسخ وحذف ملف الـ APK المحفوظ نهائياً. هل تريد المتابعة؟"
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("مسح النسخة نهائياً")
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.button_remove) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    var needsSystemUninstall = false
                    if (isInstalled) {
                        val hasRoot = RootHelper.isRootAvailable()
                        val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
                        val silentUninstalled = when {
                            prefs.isRootInstallEnabled && hasRoot -> RootHelper.uninstallPackage(entry.clonePackage)
                            prefs.isShizukuInstallEnabled && hasShizuku -> ShizukuInstaller.uninstallPackage(entry.clonePackage)
                            else -> false
                        }
                        if (!silentUninstalled) {
                            needsSystemUninstall = true
                        }
                    }
                    history.removeClone(entry.clonePackage)
                    deleteCloneStoredDir(entry.apkPath)
                    pushBindingsInBackground()
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        renderClones()
                        if (needsSystemUninstall) {
                            startSystemUninstaller(entry.clonePackage)
                            Toast.makeText(this@MainActivity, "تم مسح السجل — وافِق على إزالة التطبيق من أندرويد", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@MainActivity, "تم مسح ${entry.cloneLabel} نهائياً", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .show()
    }

    private fun confirmUninstall(entry: CloneHistoryStore.CloneEntry) {
        val isInstalled = try {
            packageManager.getPackageInfo(entry.clonePackage, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

        if (!isInstalled) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Remove Clone Record")
                .setMessage("Remove ${entry.cloneLabel} from your clones list and delete its stored APK?")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Remove") { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        history.removeClone(entry.clonePackage)
                        deleteCloneStoredDir(entry.apkPath)
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) renderClones()
                        }
                    }
                }
                .show()
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.uninstall_title)
            .setMessage(getString(R.string.uninstall_message_arg, entry.cloneLabel))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.uninstall) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val hasRoot = RootHelper.isRootAvailable()
                    val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
                    if (prefs.isRootInstallEnabled && hasRoot) {
                        val uninstalled = RootHelper.uninstallPackage(entry.clonePackage)
                        if (uninstalled) {
                            history.removeClone(entry.clonePackage)
                            deleteCloneStoredDir(entry.apkPath)
                        }
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            if (uninstalled) {
                                renderClones()
                                Toast.makeText(this@MainActivity, "Uninstalled ${entry.cloneLabel}", Toast.LENGTH_SHORT).show()
                            } else {
                                startSystemUninstaller(entry.clonePackage)
                            }
                        }
                    } else if (prefs.isShizukuInstallEnabled && hasShizuku) {
                        val uninstalled = ShizukuInstaller.uninstallPackage(entry.clonePackage)
                        if (uninstalled) {
                            history.removeClone(entry.clonePackage)
                            deleteCloneStoredDir(entry.apkPath)
                        }
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            if (uninstalled) {
                                renderClones()
                                Toast.makeText(this@MainActivity, "Uninstalled ${entry.cloneLabel} via Shizuku", Toast.LENGTH_SHORT).show()
                            } else {
                                startSystemUninstaller(entry.clonePackage)
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                startSystemUninstaller(entry.clonePackage)
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun startSystemUninstaller(packageName: String) {
        try {
            startActivity(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
            )
        } catch (t: Throwable) {
            Log.w(TAG, "unable to start uninstaller", t)
        }
    }

    private fun showCloneSheet(app: AppItem) {
        val dialog = BottomSheetDialog(this, R.style.Theme_CloneForge_BottomSheetDialog)
        val sheet = layoutInflater.inflate(R.layout.sheet_clone, null)
        dialog.setContentView(sheet)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val sheetIcon = sheet.findViewById<ImageView>(R.id.iv_sheet_app_icon)
        val sheetBadgePreview = sheet.findViewById<TextView>(R.id.tv_sheet_badge_preview)
        val sheetCloseBtn = sheet.findViewById<View>(R.id.btn_sheet_close)
        if (app.icon != null) sheetIcon?.setImageDrawable(app.icon) else sheetIcon?.setImageResource(R.mipmap.ic_launcher)
        sheetCloseBtn?.setOnClickListener { dialog.dismiss() }

        val title = sheet.findViewById<TextView>(R.id.tv_sheet_app)
        val prefixInput = sheet.findViewById<TextInputEditText>(R.id.edit_prefix)
        val chipGroup = sheet.findViewById<ChipGroup>(R.id.chip_group_count)
        val editCount = sheet.findViewById<TextInputEditText>(R.id.edit_count)
        val btnMinus = sheet.findViewById<MaterialButton>(R.id.btn_count_minus)
        val btnPlus = sheet.findViewById<MaterialButton>(R.id.btn_count_plus)
        val switchNameNumber = sheet.findViewById<MaterialSwitch>(R.id.switch_number_in_name)
        val switchIconNumber = sheet.findViewById<MaterialSwitch>(R.id.switch_number_in_icon)
        val hueSwitch = sheet.findViewById<MaterialSwitch>(R.id.switch_hue)
        val rootSwitch = sheet.findViewById<MaterialSwitch>(R.id.switch_root)
        val startBtn = sheet.findViewById<MaterialButton>(R.id.btn_start_clone)

        val btnSheetSync = sheet.findViewById<MaterialButton>(R.id.btn_sheet_sync_accounts)
        val tvAccountSyncHint = sheet.findViewById<TextView>(R.id.tv_account_sync_hint)
        val tilAccountPicker = sheet.findViewById<View>(R.id.til_account_picker)
        val actvAccountPicker = sheet.findViewById<MaterialAutoCompleteTextView>(R.id.actv_account_picker)
        val tilManualEmail = sheet.findViewById<View>(R.id.til_manual_email)
        val editManualEmail = sheet.findViewById<TextInputEditText>(R.id.edit_manual_email)
        val llMultiAccountBox = sheet.findViewById<View>(R.id.ll_multi_account_box)
        val switchAutoBindMulti = sheet.findViewById<MaterialSwitch>(R.id.switch_auto_bind_multi)
        val tvMultiAccountPreview = sheet.findViewById<TextView>(R.id.tv_multi_account_preview)

        title.text = getString(R.string.sheet_title_arg, app.label)
        prefixInput.setText(app.label)

        data class PickerChoice(
            val display: String,
            val email: String?,
            val batchNumber: Int,
            val isManual: Boolean = false
        )

        var pickerChoices: List<PickerChoice> = emptyList()
        var selectedChoiceIndex = 0
        val isMicrosoftTarget = app.packageName.startsWith("com.microsoft.")

        fun getCount(): Int = editCount.text?.toString()?.toIntOrNull()?.coerceIn(1, MAX_CLONE_COUNT) ?: 1

        fun refreshMultiAccountPreview(cloneCount: Int) {
            val unbound = CloudAccountsStore.getAvailableUnboundAccounts(this, app.packageName, history)
            if (!switchAutoBindMulti.isChecked) {
                tvMultiAccountPreview.text = "سيتم إنشاء $cloneCount نسخ بدون ربط حسابات تلقائياً (يمكنك ربطها لاحقاً من قائمة النسخ)."
                return
            }
            if (unbound.isEmpty()) {
                tvMultiAccountPreview.text = "لا توجد حسابات غير مربوطة حالياً — اضغط مزامنة أو اربطها لاحقاً."
                return
            }
            val previewLimit = cloneCount.coerceAtMost(5)
            val sb = StringBuilder()
            for (i in 0 until previewLimit) {
                val acct = unbound.getOrNull(i)
                if (acct != null) {
                    val bTag = if (acct.batchNumber > 0) " (باتش ${acct.batchNumber})" else ""
                    sb.append("#${i + 1} ← ${acct.email}$bTag")
                } else {
                    sb.append("#${i + 1} ← بدون ربط (حسابات غير كافية)")
                }
                if (i < previewLimit - 1) sb.append('\n')
            }
            if (cloneCount > previewLimit) {
                val remainingAssigned = (unbound.size - previewLimit).coerceAtLeast(0).coerceAtMost(cloneCount - previewLimit)
                sb.append("\n… وباقي ${cloneCount - previewLimit} نسخ ($remainingAssigned بحسابات متاحة)")
            }
            tvMultiAccountPreview.text = sb.toString()
        }

        fun updateAccountUiForCount(count: Int) {
            if (count <= 1) {
                tilAccountPicker.isVisible = true
                llMultiAccountBox.isVisible = false
                val currentChoice = pickerChoices.getOrNull(selectedChoiceIndex)
                tilManualEmail.isVisible = currentChoice?.isManual == true
            } else {
                tilAccountPicker.isVisible = false
                tilManualEmail.isVisible = false
                llMultiAccountBox.isVisible = true
                refreshMultiAccountPreview(count)
            }
        }

        fun rebuildAccountDropdown(preserveSelection: Boolean) {
            val previousEmail = if (preserveSelection) pickerChoices.getOrNull(selectedChoiceIndex)?.email else null
            val previousManual = if (preserveSelection) (pickerChoices.getOrNull(selectedChoiceIndex)?.isManual == true) else false

            val ordered = CloudAccountsStore.getOrderedAccounts(this)
            val unboundEmails = CloudAccountsStore.getAvailableUnboundAccounts(this, app.packageName, history)
                .map { it.email.lowercase() }
                .toHashSet()

            val list = ArrayList<PickerChoice>(ordered.size + 2)
            list.add(PickerChoice("بدون ربط حساب (اختياري)", null, 0, false))
            var firstUnboundIdx = -1
            for (acct in ordered) {
                val bTag = if (acct.batchNumber > 0) "[باتش ${acct.batchNumber}] " else ""
                val owner = history.findByEmail(acct.email, app.packageName)
                val suffix = if (owner != null) " (مربوط بـ ${owner.cloneLabel})" else ""
                val idx = list.size
                if (firstUnboundIdx == -1 && unboundEmails.contains(acct.email.lowercase())) {
                    firstUnboundIdx = idx
                }
                list.add(PickerChoice("$bTag${acct.email}$suffix", acct.email, acct.batchNumber, false))
            }
            val manualIdx = list.size
            list.add(PickerChoice("إدخال بريد إلكتروني يدوياً...", null, 0, true))
            pickerChoices = list

            val adapter = ArrayAdapter(
                this,
                android.R.layout.simple_dropdown_item_1line,
                list.map { it.display }
            )
            actvAccountPicker.setAdapter(adapter)

            selectedChoiceIndex = when {
                previousManual -> manualIdx
                !previousEmail.isNullOrBlank() -> list.indexOfFirst { it.email == previousEmail }.takeIf { it >= 0 } ?: 0
                isMicrosoftTarget && firstUnboundIdx >= 0 -> firstUnboundIdx
                else -> 0
            }
            actvAccountPicker.setText(list[selectedChoiceIndex].display, false)
            tvAccountSyncHint.text = if (ordered.isNotEmpty()) {
                "متزامن (${ordered.size} حساب — ${unboundEmails.size} متاح للربط المباشر)"
            } else {
                "اضغط مزامنة لجلب حساباتك من البوت أو السحابة"
            }
            updateAccountUiForCount(getCount())
        }

        actvAccountPicker.setOnItemClickListener { _, _, position, _ ->
            selectedChoiceIndex = position
            tilManualEmail.isVisible = pickerChoices.getOrNull(position)?.isManual == true
        }

        switchAutoBindMulti.setOnCheckedChangeListener { _, _ ->
            refreshMultiAccountPreview(getCount())
        }

        btnSheetSync.setOnClickListener {
            btnSheetSync.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val outcome = CloudAccountsStore.syncFromCloudAndDevice(applicationContext)
                withContext(Dispatchers.Main) {
                    if (!dialog.isShowing) return@withContext
                    btnSheetSync.isEnabled = true
                    rebuildAccountDropdown(preserveSelection = false)
                    Toast.makeText(this@MainActivity, outcome.sourceSummary, Toast.LENGTH_SHORT).show()
                }
            }
        }

        rebuildAccountDropdown(preserveSelection = false)
        if (CloudAccountsStore.getOrderedAccounts(this).isEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val outcome = CloudAccountsStore.syncFromCloudAndDevice(applicationContext)
                if (outcome.totalAccounts > 0) {
                    withContext(Dispatchers.Main) {
                        if (dialog.isShowing) {
                            rebuildAccountDropdown(preserveSelection = false)
                        }
                    }
                }
            }
        }

        switchNameNumber.isChecked = true
        switchIconNumber.isChecked = prefs.isBadgeIconsEnabled
        hueSwitch.isChecked = prefs.isAutoHueEnabled

        var hasRoot = false
        var hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()

        val tvRootLabel = sheet.findViewById<TextView>(R.id.tv_root_label)
        val tvRootHelper = sheet.findViewById<TextView>(R.id.tv_root_helper)

        fun applySilentSwitchState(rootOk: Boolean, shizukuOk: Boolean) {
            hasRoot = rootOk
            hasShizuku = shizukuOk
            val hasSilent = (hasRoot && prefs.isRootInstallEnabled) || (hasShizuku && prefs.isShizukuInstallEnabled)
            val canSilent = hasRoot || hasShizuku
            if (hasShizuku && !hasRoot) {
                tvRootLabel?.text = getString(R.string.pref_shizuku_install_setting)
                tvRootHelper?.text = getString(R.string.pref_shizuku_install_desc)
            } else if (hasRoot && hasShizuku) {
                tvRootLabel?.text = "Silent Install (Root / Shizuku)"
                tvRootHelper?.text = "Direct silent background installation without popups"
            } else if (hasRoot) {
                tvRootLabel?.text = getString(R.string.label_root_install)
                tvRootHelper?.text = getString(R.string.label_root_install_hint)
            } else {
                tvRootLabel?.text = "Silent Install (Unavailable)"
                tvRootHelper?.text = "Requires Root access or authorized Shizuku service"
            }
            rootSwitch.isEnabled = canSilent
            rootSwitch.isChecked = hasSilent
        }

        applySilentSwitchState(false, hasShizuku)
        lifecycleScope.launch(Dispatchers.IO) {
            val rootOk = RootHelper.isRootAvailable()
            val shizukuOk = ShizukuInstaller.isShizukuPermissionGranted()
            withContext(Dispatchers.Main) {
                if (dialog.isShowing && !isFinishing && !isDestroyed) {
                    applySilentSwitchState(rootOk, shizukuOk)
                }
            }
        }

        var isProgrammaticCountUpdate = false
        fun setCount(num: Int) {
            val v = num.coerceIn(1, MAX_CLONE_COUNT)
            isProgrammaticCountUpdate = true
            try {
                editCount.setText(v.toString())
                editCount.setSelection(editCount.text?.length ?: 0)
                sheetBadgePreview?.text = if (v > 1) "×$v" else "1"
                startBtn.text = if (v == 1) getString(R.string.button_start_clones) else "إنشاء $v نسخ الآن"
                updateAccountUiForCount(v)
                when (v) {
                    1 -> chipGroup.check(R.id.chip_count_1)
                    2 -> chipGroup.check(R.id.chip_count_2)
                    3 -> chipGroup.check(R.id.chip_count_3)
                    5 -> chipGroup.check(R.id.chip_count_5)
                    10 -> chipGroup.check(R.id.chip_count_10)
                    else -> chipGroup.clearCheck()
                }
            } finally {
                isProgrammaticCountUpdate = false
            }
        }

        chipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isProgrammaticCountUpdate) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chip_count_1 -> setCount(1)
                R.id.chip_count_2 -> setCount(2)
                R.id.chip_count_3 -> setCount(3)
                R.id.chip_count_5 -> setCount(5)
                R.id.chip_count_10 -> setCount(10)
            }
        }

        btnMinus.setOnClickListener {
            val current = getCount()
            if (current > 1) setCount(current - 1)
        }

        btnPlus.setOnClickListener {
            val current = getCount()
            if (current < MAX_CLONE_COUNT) setCount(current + 1)
        }

        editCount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isProgrammaticCountUpdate) return
                val rawNum = s?.toString()?.toIntOrNull() ?: 1
                val num = rawNum.coerceIn(1, MAX_CLONE_COUNT)
                if (rawNum > MAX_CLONE_COUNT) {
                    setCount(MAX_CLONE_COUNT)
                    return
                }
                sheetBadgePreview?.text = if (num > 1) "×$num" else "1"
                startBtn.text = if (num == 1) getString(R.string.button_start_clones) else "إنشاء $num نسخ الآن"
                updateAccountUiForCount(num)
            }
        })

        startBtn.setOnClickListener {
            val prefix = prefixInput.text?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() } ?: app.label
            val cloneCount = getCount()

            val chosenEmails = ArrayList<String>()
            val chosenBatches = ArrayList<Int>()
            if (cloneCount == 1) {
                val choice = pickerChoices.getOrNull(selectedChoiceIndex)
                if (choice?.isManual == true) {
                    val manual = editManualEmail.text?.toString()?.trim()?.lowercase().orEmpty()
                    if (manual.isNotEmpty() && !manual.contains("@")) {
                        Toast.makeText(this, "يرجى إدخال بريد إلكتروني صحيح للنسخة", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (manual.isNotEmpty()) {
                        val matched = CloudAccountsStore.getOrderedAccounts(this)
                            .firstOrNull { it.email.equals(manual, ignoreCase = true) }
                        chosenEmails.add(manual)
                        chosenBatches.add(matched?.batchNumber ?: 0)
                    }
                } else if (!choice?.email.isNullOrBlank()) {
                    chosenEmails.add(choice!!.email!!)
                    chosenBatches.add(choice.batchNumber)
                }
            } else if (switchAutoBindMulti.isChecked) {
                val unbound = CloudAccountsStore.getAvailableUnboundAccounts(this, app.packageName, history)
                for (i in 0 until cloneCount) {
                    val acct = unbound.getOrNull(i)
                    chosenEmails.add(acct?.email.orEmpty())
                    chosenBatches.add(acct?.batchNumber ?: 0)
                }
            }

            dialog.dismiss()

            val useRoot = rootSwitch.isChecked && hasRoot && (prefs.isRootInstallEnabled || !hasShizuku || !prefs.isShizukuInstallEnabled)
            val useShizuku = rootSwitch.isChecked && !useRoot && hasShizuku
            val isSilent = useRoot || useShizuku

            val request = PendingCloneRequest(
                app = app,
                targetPackages = listOf(app.packageName),
                labelPrefix = prefix,
                cloneCount = cloneCount,
                addNumberName = switchNameNumber.isChecked,
                addNumberIcon = switchIconNumber.isChecked,
                hueEnabled = hueSwitch.isChecked,
                rootInstall = useRoot,
                shizukuInstall = useShizuku,
                silent = isSilent,
                boundEmails = chosenEmails,
                boundBatches = chosenBatches
            )
            ensureInstallPermissionThenStart(request)
        }

        dialog.show()
    }

    private fun showBatchCloneSheet(selectedApps: List<AppItem>) {
        if (selectedApps.isEmpty()) return
        val dialog = BottomSheetDialog(this, R.style.Theme_CloneForge_BottomSheetDialog)
        val sheet = layoutInflater.inflate(R.layout.sheet_clone, null)
        dialog.setContentView(sheet)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val sheetIcon = sheet.findViewById<ImageView>(R.id.iv_sheet_app_icon)
        val sheetBadgePreview = sheet.findViewById<TextView>(R.id.tv_sheet_badge_preview)
        val sheetCloseBtn = sheet.findViewById<View>(R.id.btn_sheet_close)
        sheetIcon?.setImageResource(R.drawable.ic_clones)
        sheetBadgePreview?.text = selectedApps.size.toString()
        sheetCloseBtn?.setOnClickListener { dialog.dismiss() }

        val title = sheet.findViewById<TextView>(R.id.tv_sheet_app)
        val hint = sheet.findViewById<TextView>(R.id.tv_sheet_hint)
        val prefixLayout = sheet.findViewById<View>(R.id.til_prefix)
        val chipGroup = sheet.findViewById<ChipGroup>(R.id.chip_group_count)
        val editCount = sheet.findViewById<TextInputEditText>(R.id.edit_count)
        val btnMinus = sheet.findViewById<MaterialButton>(R.id.btn_count_minus)
        val btnPlus = sheet.findViewById<MaterialButton>(R.id.btn_count_plus)
        val switchNameNumber = sheet.findViewById<MaterialSwitch>(R.id.switch_number_in_name)
        val switchIconNumber = sheet.findViewById<MaterialSwitch>(R.id.switch_number_in_icon)
        val hueSwitch = sheet.findViewById<MaterialSwitch>(R.id.switch_hue)
        val rootSwitch = sheet.findViewById<MaterialSwitch>(R.id.switch_root)
        val startBtn = sheet.findViewById<MaterialButton>(R.id.btn_start_clone)

        title.text = getString(R.string.sheet_batch_clone_title, selectedApps.size)
        hint.text = selectedApps.take(3).joinToString { it.label } +
                (if (selectedApps.size > 3) " and ${selectedApps.size - 3} more apps" else "")
        prefixLayout?.isVisible = false
        sheet.findViewById<View>(R.id.card_sheet_account_section)?.isVisible = false

        switchNameNumber.isChecked = true
        switchIconNumber.isChecked = prefs.isBadgeIconsEnabled
        hueSwitch.isChecked = prefs.isAutoHueEnabled

        var hasRoot = false
        var hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()

        val tvRootLabel = sheet.findViewById<TextView>(R.id.tv_root_label)
        val tvRootHelper = sheet.findViewById<TextView>(R.id.tv_root_helper)

        fun applyBatchSilentSwitchState(rootOk: Boolean, shizukuOk: Boolean) {
            hasRoot = rootOk
            hasShizuku = shizukuOk
            val hasSilent = (hasRoot && prefs.isRootInstallEnabled) || (hasShizuku && prefs.isShizukuInstallEnabled)
            val canSilent = hasRoot || hasShizuku
            if (hasShizuku && !hasRoot) {
                tvRootLabel?.text = getString(R.string.pref_shizuku_install_setting)
                tvRootHelper?.text = getString(R.string.pref_shizuku_install_desc)
            } else if (hasRoot && hasShizuku) {
                tvRootLabel?.text = "Silent Install (Root / Shizuku)"
                tvRootHelper?.text = "Direct silent background installation without popups"
            } else if (hasRoot) {
                tvRootLabel?.text = getString(R.string.label_root_install)
                tvRootHelper?.text = getString(R.string.label_root_install_hint)
            } else {
                tvRootLabel?.text = "Silent Install (Unavailable)"
                tvRootHelper?.text = "Requires Root access or authorized Shizuku service"
            }
            rootSwitch.isEnabled = canSilent
            rootSwitch.isChecked = hasSilent
        }

        applyBatchSilentSwitchState(false, hasShizuku)
        lifecycleScope.launch(Dispatchers.IO) {
            val rootOk = RootHelper.isRootAvailable()
            val shizukuOk = ShizukuInstaller.isShizukuPermissionGranted()
            withContext(Dispatchers.Main) {
                if (dialog.isShowing && !isFinishing && !isDestroyed) {
                    applyBatchSilentSwitchState(rootOk, shizukuOk)
                }
            }
        }

        fun getCount(): Int = editCount.text?.toString()?.toIntOrNull()?.coerceIn(1, MAX_CLONE_COUNT) ?: 1

        fun updateButtonText() {
            val countPerApp = getCount()
            val totalClones = countPerApp * selectedApps.size
            startBtn.text = "إنشاء $totalClones نسخ ($countPerApp لكل تطبيق)"
        }

        var isProgrammaticCountUpdate = false
        fun setCount(num: Int) {
            val v = num.coerceIn(1, MAX_CLONE_COUNT)
            isProgrammaticCountUpdate = true
            try {
                editCount.setText(v.toString())
                editCount.setSelection(editCount.text?.length ?: 0)
                updateButtonText()
                when (v) {
                    1 -> chipGroup.check(R.id.chip_count_1)
                    2 -> chipGroup.check(R.id.chip_count_2)
                    3 -> chipGroup.check(R.id.chip_count_3)
                    5 -> chipGroup.check(R.id.chip_count_5)
                    10 -> chipGroup.check(R.id.chip_count_10)
                    else -> chipGroup.clearCheck()
                }
            } finally {
                isProgrammaticCountUpdate = false
            }
        }

        setCount(1)

        chipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isProgrammaticCountUpdate) return@setOnCheckedStateChangeListener
            when (checkedIds.firstOrNull()) {
                R.id.chip_count_1 -> setCount(1)
                R.id.chip_count_2 -> setCount(2)
                R.id.chip_count_3 -> setCount(3)
                R.id.chip_count_5 -> setCount(5)
                R.id.chip_count_10 -> setCount(10)
            }
        }

        btnMinus.setOnClickListener {
            val current = getCount()
            if (current > 1) setCount(current - 1)
        }

        btnPlus.setOnClickListener {
            val current = getCount()
            if (current < MAX_CLONE_COUNT) setCount(current + 1)
        }

        editCount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isProgrammaticCountUpdate) return
                val rawNum = s?.toString()?.toIntOrNull() ?: 1
                if (rawNum > MAX_CLONE_COUNT) {
                    setCount(MAX_CLONE_COUNT)
                    return
                }
                updateButtonText()
            }
        })

        startBtn.setOnClickListener {
            val cloneCountPerApp = getCount()
            dialog.dismiss()

            val useRoot = rootSwitch.isChecked && hasRoot && (prefs.isRootInstallEnabled || !hasShizuku || !prefs.isShizukuInstallEnabled)
            val useShizuku = rootSwitch.isChecked && !useRoot && hasShizuku
            val isSilent = useRoot || useShizuku

            val request = PendingCloneRequest(
                app = null,
                targetPackages = selectedApps.map { it.packageName },
                labelPrefix = null,
                cloneCount = cloneCountPerApp,
                addNumberName = switchNameNumber.isChecked,
                addNumberIcon = switchIconNumber.isChecked,
                hueEnabled = hueSwitch.isChecked,
                rootInstall = useRoot,
                shizukuInstall = useShizuku,
                silent = isSilent
            )
            exitAppsSelectionMode()
            bottomNav.selectedItemId = R.id.nav_clones
            ensureInstallPermissionThenStart(request)
        }

        dialog.show()
    }

    private fun ensureInstallPermissionThenStart(request: PendingCloneRequest) {
        lifecycleScope.launch(Dispatchers.IO) {
            val hasRoot = RootHelper.isRootAvailable()
            val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
            if ((request.rootInstall && hasRoot) || (request.shizukuInstall && hasShizuku)) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) requestNotificationThenStart(request)
                }
                return@launch
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                val grantedSilently = when {
                    hasRoot -> RootHelper.grantInstallUnknownAppsPermission(packageName)
                    hasShizuku -> ShizukuInstaller.grantInstallUnknownAppsPermission(packageName)
                    else -> false
                }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    if (grantedSilently && packageManager.canRequestPackageInstalls()) {
                        requestNotificationThenStart(request)
                    } else {
                        pendingRequest = request
                        openUnknownAppSourcesScreen()
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) requestNotificationThenStart(request)
            }
        }
    }

    private fun requestNotificationThenStart(request: PendingCloneRequest) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingRequest = request
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        pendingRequest = null
        startCloneService(request)
    }

    private fun startCloneService(request: PendingCloneRequest) {
        if (!LicenseManager.hasActiveInMemoryLease()) {
            kickToActivation("يرجى تأكيد صلاحية المفتاح أولاً")
            return
        }
        val progressLabel = when {
            request.targetPackages.size == 1 && request.app != null ->
                request.labelPrefix?.takeIf { it.isNotBlank() } ?: request.app.label
            !request.labelPrefix.isNullOrBlank() -> request.labelPrefix
            else -> "${request.targetPackages.size} تطبيقات"
        }
        beginImmediateCloneProgressUi(progressLabel, request.cloneCount * request.targetPackages.size)
        val intent = Intent(this, CloneService::class.java).apply {
            if (request.targetPackages.size == 1 && request.app != null) {
                putExtra(CloneService.EXTRA_TARGET_PACKAGE, request.targetPackages[0])
                putExtra(CloneService.EXTRA_APP_LABEL, request.labelPrefix ?: request.app.label)
            } else {
                putStringArrayListExtra(CloneService.EXTRA_TARGET_PACKAGES, ArrayList(request.targetPackages))
                if (!request.labelPrefix.isNullOrBlank()) {
                    putExtra(CloneService.EXTRA_APP_LABEL, request.labelPrefix)
                }
            }
            putExtra(CloneService.EXTRA_CLONE_COUNT, request.cloneCount)
            putExtra(CloneService.EXTRA_ADD_NUMBER_NAME, request.addNumberName)
            putExtra(CloneService.EXTRA_ADD_NUMBER_ICON, request.addNumberIcon)
            putExtra(CloneService.EXTRA_HUE_ENABLED, request.hueEnabled)
            putExtra(CloneService.EXTRA_ROOT_INSTALL, request.rootInstall)
            putExtra(CloneService.EXTRA_SHIZUKU_INSTALL, request.shizukuInstall)
            putExtra(CloneService.EXTRA_SILENT, request.silent)
            if (request.boundEmails.isNotEmpty()) {
                putStringArrayListExtra(CloneService.EXTRA_BOUND_EMAILS, ArrayList(request.boundEmails))
                putIntegerArrayListExtra(CloneService.EXTRA_BOUND_BATCHES, ArrayList(request.boundBatches))
            }
        }
        val started = runCatching {
            ContextCompat.startForegroundService(this, intent)
            true
        }.getOrElse { t ->
            Log.e(TAG, "Failed to start CloneService", t)
            cloneProgressRunning = false
            cloneProgressTickerJob?.cancel()
            cardLiveCloneProgress.isVisible = false
            Toast.makeText(this, "تعذر تشغيل خدمة الاستنساخ: ${t.message ?: "حاول مجدداً"}", Toast.LENGTH_LONG).show()
            false
        }
        if (!started) return

        if (request.targetPackages.size == 1 && request.app != null) {
            Toast.makeText(
                this,
                resources.getQuantityString(
                    R.plurals.toast_clones_started,
                    request.cloneCount, request.cloneCount, request.app.label
                ),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                this,
                "Forging clones for ${request.targetPackages.size} apps…",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val MAX_CLONE_COUNT = 200
        private val CLONE_PKG_REGEX = Regex("^.+\\.cf\\d{3,}$")
    }
}
