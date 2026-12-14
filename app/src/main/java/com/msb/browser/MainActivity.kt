package com.msb.browser

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.msb.browser.data.LicenseManager
import com.msb.browser.data.StateRepository
import com.msb.browser.databinding.ActivityMainBinding
import com.msb.browser.model.BrowserState
import com.msb.browser.model.FingerprintProfile
import com.msb.browser.model.MacroScript
import com.msb.browser.model.MacroStep
import com.msb.browser.model.SessionColors
import com.msb.browser.model.TabSession
import com.msb.browser.model.Workspace
import com.msb.browser.ui.SidebarTreeAdapter
import com.msb.browser.ui.TopTabAdapter
import com.msb.browser.web.MacroScripts
import com.msb.browser.web.WebViewSessionManager
import com.msb.browser.ai.AiAgentManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: StateRepository
    private lateinit var state: BrowserState
    private lateinit var webManager: WebViewSessionManager
    private lateinit var aiAgent: AiAgentManager
    private lateinit var topTabAdapter: TopTabAdapter
    private lateinit var sidebarTreeAdapter: SidebarTreeAdapter
    private var dotPulseAnim: ObjectAnimator? = null

    private var macros: MutableList<MacroScript> = mutableListOf()
    private val currentRecordedSteps = mutableListOf<MacroStep>()
    private var macroPlayJob: Job? = null
    private var licenseWatchdogJob: Job? = null
    private var licenseDialogOpen = false
    private var isRecording = false
    private var aiPromoShownThisSession = false

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(repo.exportStateJson(state).toByteArray(Charsets.UTF_8))
                }
                toast("Backup berhasil disimpan!")
            } catch (e: Exception) {
                toast("Gagal export: ${e.message}")
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                val imported = repo.importStateJson(json)
                if (imported != null) {
                    webManager.destroyAll()
                    state = imported
                    refreshAllLists()
                    openActiveTab()
                    toast("Import berhasil (${state.tabs.size} tab)")
                } else {
                    toast("Format JSON tidak valid")
                }
            } catch (e: Exception) {
                toast("Gagal import: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = StateRepository(this)
        state = repo.loadState()
        macros = repo.loadMacros()

        aiAgent = AiAgentManager(this)
        webManager = WebViewSessionManager(
            context = this,
            maxCachedWebViews = 3,
            onPageUpdated = { tabId, url, title ->
                runOnUiThread {
                    val tab = state.tabs.find { it.tabId == tabId } ?: return@runOnUiThread
                    tab.url = url
                    if (title.isNotBlank()) tab.title = title
                    if (tabId == state.activeTabId) {
                        binding.etUrl.setText(url)
                    }
                    repo.saveState(state)
                    refreshAllLists()
                }
            },
            onRecordedStep = { step ->
                runOnUiThread {
                    currentRecordedSteps.add(step)
                    binding.tvMacroStatus.text = "Rec: ${currentRecordedSteps.size} step"
                }
            }
        )

        applyCatppuccinPillStyles()
        setupSidebar()
        setupTopBar()
        setupMacroToolbar()
        setupBackNavigation()

        refreshMacroSpinner()
        refreshAllLists()
        openActiveTab()
        updateMacroUiState(recording = false, playing = false)
        showIntroSplash()
    }

    private fun checkLicenseOnStartup() {
        if (!LicenseManager.isLicensingEnabled()) return
        val savedKey = LicenseManager.getSavedKey(this)
        lifecycleScope.launch {
            val plansRes = LicenseManager.fetchPlans()
            val curVer = LicenseManager.getAppVersionCode(this@MainActivity)
            if (plansRes.minVersionCode > curVer) {
                showForceUpdateDialog(plansRes.updateMessage, plansRes.updateUrl)
                return@launch
            }
            if (savedKey.isBlank()) {
                showLicenseDialog("Masukkan kode lisensi untuk mengaktifkan Cappibara Browser.")
                return@launch
            }
            val res = LicenseManager.verify(this@MainActivity, savedKey)
            if (res.forceUpdate) {
                showForceUpdateDialog(res.message, res.updateUrl)
            } else if (!res.valid) {
                lockAppAndShowLicense(res.message)
            } else {
                toast("Lisensi aktif: ${res.remainingText}")
                startLicenseWatchdog(savedKey, res.remainingMs)
                showAiPromoPopup()
            }
        }
    }

    private fun showAiPromoPopup() {
        if (aiPromoShownThisSession) return
        aiPromoShownThisSession = true

        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
        }

        val kickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * dp).toInt() }
        }
        val ivSpark = ImageView(this).apply {
            setImageResource(R.drawable.ic_spark)
            setColorFilter(0xFFE5954A.toInt())
            val sz = (14 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        val tvKicker = TextView(this).apply {
            text = "COULOSIAL AI · WEB & API"
            setTextColor(0xFFE5954A.toInt())
            textSize = 10.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            letterSpacing = 0.08f
        }
        kickerRow.addView(ivSpark)
        kickerRow.addView(tvKicker)

        val tvTitle = TextView(this).apply {
            text = "Coba Coulosial AI di Web"
            setTextColor(0xFFF3F4F6.toInt())
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val tvDesc = TextView(this).apply {
            text = "Akses AI chat & API key premium dengan sistem kredit fleksibel tanpa langganan bulanan. Top-up QRIS otomatis mulai Rp 10.000."
            setTextColor(0xFF9CA3AF.toInt())
            textSize = 12.5f
            setPadding(0, (6 * dp).toInt(), 0, (12 * dp).toInt())
        }

        val urlBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = tactileBtn(0xFF171B24.toInt(), 0xFF11141B.toInt(), 0xFF2B3242.toInt(), 16f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
        }
        val tvUrl = TextView(this).apply {
            text = "ai.coulosial.xyz"
            setTextColor(0xFFE5954A.toInt())
            textSize = 13.5f
            setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        }
        val tvSubUrl = TextView(this).apply {
            text = "Web Chat AI · API Key · Top-up QRIS Instan"
            setTextColor(0xFF9CA3AF.toInt())
            textSize = 11f
            setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        urlBox.addView(tvUrl)
        urlBox.addView(tvSubUrl)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val btnLater = TextView(this).apply {
            text = "Nanti Saja"
            setTextColor(0xFF9CA3AF.toInt())
            textSize = 12f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            background = tactileBtn(0xFF191C22.toInt(), 0xFF13161B.toInt(), 0xFF262B35.toInt(), 16f)
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * dp).toInt() }
        }
        val btnOpen = TextView(this).apply {
            text = "Buka ai.coulosial.xyz"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            background = tactileBtn(0xFF10B981.toInt(), 0xFF059669.toInt(), 0x44FFFFFF.toInt(), 16f)
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnLater)
        btnRow.addView(btnOpen)

        container.addView(kickerRow)
        container.addView(tvTitle)
        container.addView(tvDesc)
        container.addView(urlBox)
        container.addView(btnRow)

        val dlg = AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(true)
            .create()
        dlg.window?.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = 26f
            setColor(0xFF0E1014.toInt())
            setStroke(2, 0xFF252A34.toInt())
        })

        btnLater.setOnClickListener {
            animateTap(it)
            dlg.dismiss()
        }
        btnOpen.setOnClickListener {
            animateTap(it)
            dlg.dismiss()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ai.coulosial.xyz")))
            } catch (_: Exception) {
                toast("Gagal membuka ai.coulosial.xyz")
            }
        }
        dlg.show()
    }

    private fun showForceUpdateDialog(message: String, updateUrl: String) {
        macroPlayJob?.cancel()
        webManager.destroyAll()
        binding.webViewContainer.removeAllViews()

        val targetUrl = updateUrl.ifBlank { "https://cappibara-browser.pages.dev/CappibaraBrowser.apk" }
        val dp = resources.displayMetrics.density

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
        }
        val tvTitle = TextView(this).apply {
            text = "Update Wajib Tersedia"
            setTextColor(0xFFF8FAFC.toInt())
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val tvBody = TextView(this).apply {
            text = message.ifBlank { "Versi terbaru Cappibara Browser sudah tersedia. Unduh dan pasang langsung dari aplikasi untuk melanjutkan." }
            setTextColor(0xFF94A3B8.toInt())
            textSize = 12.5f
            setPadding(0, (8 * dp).toInt(), 0, (14 * dp).toInt())
        }
        val progressBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (10 * dp).toInt()).apply {
                bottomMargin = (6 * dp).toInt()
            }
        }
        val tvStatus = TextView(this).apply {
            text = ""
            setTextColor(0xFF34D399.toInt())
            textSize = 11.5f
            visibility = View.GONE
            setPadding(0, 0, 0, (10 * dp).toInt())
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val btnExit = TextView(this).apply {
            text = "Keluar"
            setTextColor(0xFFFCA5A5.toInt())
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            background = pillBg(0xFF191C22.toInt(), 16f)
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8 * dp).toInt()
            }
        }
        val btnDownload = TextView(this).apply {
            text = "Unduh & Pasang Sekarang"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            background = pillBg(0xFF16A34A.toInt(), 16f)
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnRow.addView(btnExit)
        btnRow.addView(btnDownload)

        container.addView(tvTitle)
        container.addView(tvBody)
        container.addView(progressBar)
        container.addView(tvStatus)
        container.addView(btnRow)

        val dlg = AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(false)
            .create()
        dlg.window?.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = 24f
            setColor(0xFF0E1014.toInt())
            setStroke(2, 0xFF252A34.toInt())
        })

        btnExit.setOnClickListener { finish() }

        btnDownload.setOnClickListener {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                toast("Aktifkan izin 'Pasang aplikasi dari sumber ini' lalu kembali dan klik Unduh lagi.")
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(permIntent)
                return@setOnClickListener
            }

            btnDownload.isEnabled = false
            btnDownload.text = "Mengunduh..."
            progressBar.visibility = View.VISIBLE
            progressBar.isIndeterminate = false
            progressBar.progress = 0
            tvStatus.visibility = View.VISIBLE
            tvStatus.setTextColor(0xFF34D399.toInt())
            tvStatus.text = "Menghubungkan ke server update..."

            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val updDir = java.io.File(cacheDir, "updates").apply { mkdirs() }
                    val apkFile = java.io.File(updDir, "CappibaraUpdate.apk")
                    val conn = (java.net.URL(targetUrl).openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 30000
                        instanceFollowRedirects = true
                    }
                    val totalBytes = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        java.io.FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(8192)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0) {
                                    val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                            progressBar.progress = pct
                                            tvStatus.text = "Mengunduh update... $pct%"
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val apkUri = androidx.core.content.FileProvider.getUriForFile(
                        this@MainActivity,
                        "$packageName.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        progressBar.progress = 100
                        tvStatus.text = "Unduhan selesai. Membuka pemasang aplikasi..."
                        btnDownload.isEnabled = true
                        btnDownload.text = "Pasang Ulang APK"
                        startActivity(installIntent)
                    }
                } catch (e: Exception) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        tvStatus.setTextColor(0xFFFDA4AF.toInt())
                        tvStatus.text = "Gagal mengunduh: ${e.message}"
                        btnDownload.isEnabled = true
                        btnDownload.text = "Coba Unduh Lagi"
                    }
                }
            }
        }

        dlg.show()
    }

    private fun startLicenseWatchdog(key: String, serverRemainingMs: Long) {
        licenseWatchdogJob?.cancel()
        if (serverRemainingMs <= 0L || serverRemainingMs == Long.MAX_VALUE) return
        val deadlineElapsed = android.os.SystemClock.elapsedRealtime() + serverRemainingMs
        licenseWatchdogJob = lifecycleScope.launch {
            var secs = 0
            while (true) {
                val remSec = ((deadlineElapsed - android.os.SystemClock.elapsedRealtime()) / 1000L).coerceAtLeast(0L)
                binding.tvLicenseTimer.text = "${remSec}s"
                binding.tvLicenseTimer.setTextColor(
                    when {
                        remSec <= 60L -> 0xFFEF4444.toInt()
                        remSec <= 300L -> 0xFFE5954A.toInt()
                        else -> 0xFF4ADE80.toInt()
                    }
                )
                if (remSec <= 0L) {
                    lockAppAndShowLicense("Masa sewa telah habis! Silakan perpanjang via Telegram.")
                    break
                }
                delay(1_000L)
                secs++
                if (secs % 120 == 0 && !key.startsWith("DAILY-")) { // Cek ulang ke server tiap 2 menit (anti-hack jam HP)
                    val res = LicenseManager.verify(this@MainActivity, key)
                    if (res.forceUpdate) {
                        showForceUpdateDialog(res.message, res.updateUrl)
                        break
                    }
                    if (!res.valid) {
                        lockAppAndShowLicense(res.message)
                        break
                    }
                }
            }
        }
    }

    private fun lockAppAndShowLicense(reason: String) {
        macroPlayJob?.cancel()
        macroPlayJob = null
        isRecording = false
        webManager.setRecording(false)
        webManager.destroyAll()
        binding.webViewContainer.removeAllViews()
        binding.tvLicenseTimer.text = "0s"
        updateMacroUiState(recording = false, playing = false)
        showLicenseDialog(reason)
    }

    private fun showLicenseDialog(reason: String) {
        if (licenseDialogOpen) return
        licenseDialogOpen = true

        val view = layoutInflater.inflate(R.layout.dialog_license, null)
        val tvMsg = view.findViewById<TextView>(R.id.tvLicMessage)
        val deviceIdContainer = view.findViewById<LinearLayout>(R.id.deviceIdContainer)
        val tvDeviceId = view.findViewById<TextView>(R.id.tvDeviceIdBadge)
        val tabBtnPlans = view.findViewById<LinearLayout>(R.id.tabBtnPlans)
        val tabBtnDaily = view.findViewById<LinearLayout>(R.id.tabBtnDaily)
        val tvTabPlans = view.findViewById<TextView>(R.id.tvTabPlans)
        val tvTabDaily = view.findViewById<TextView>(R.id.tvTabDaily)
        val panelPlans = view.findViewById<LinearLayout>(R.id.panelPlans)
        val panelDaily = view.findViewById<LinearLayout>(R.id.panelDaily)
        val plansContainer = view.findViewById<LinearLayout>(R.id.plansCardsContainer)
        val dailyGridContainer = view.findViewById<LinearLayout>(R.id.dailyGridContainer)
        val dailyHeroCard = view.findViewById<LinearLayout>(R.id.dailyHeroCard)
        val tvDailyCycleLabel = view.findViewById<TextView>(R.id.tvDailyCycleLabel)
        val tvDailySubtitle = view.findViewById<TextView>(R.id.tvDailySubtitle)
        val tvDailyProgressText = view.findViewById<TextView>(R.id.tvDailyProgressText)
        val dailyTodayBadge = view.findViewById<LinearLayout>(R.id.dailyTodayBadge)
        val tvDailyTodayReward = view.findViewById<TextView>(R.id.tvDailyTodayReward)
        val pbDailyStreak = view.findViewById<android.widget.ProgressBar>(R.id.pbDailyStreak)
        val btnClaimDaily = view.findViewById<LinearLayout>(R.id.btnClaimDaily)
        val tvClaimDailyText = view.findViewById<TextView>(R.id.tvClaimDailyText)
        val etKey = view.findViewById<EditText>(R.id.etLicenseKey)
        val btnExit = view.findViewById<TextView>(R.id.btnLicExit)
        val btnOrderQris = view.findViewById<LinearLayout>(R.id.btnLicOrderQris)
        val btnOrderTg = view.findViewById<LinearLayout>(R.id.btnLicOrderTg)
        val btnActivate = view.findViewById<LinearLayout>(R.id.btnLicActivate)
        val tvActivateText = view.findViewById<TextView>(R.id.tvLicActivateText)

        val devId = LicenseManager.getDeviceId(this)
        tvMsg.text = reason
        tvDeviceId.text = "Device ID: $devId (salin)"
        deviceIdContainer.setOnClickListener {
            copyToClipboard(devId)
            toast("Device ID disalin")
        }
        etKey.setText(LicenseManager.getSavedKey(this))

        btnOrderQris.background = tactileBtn(0xFF222731.toInt(), 0xFF171B23.toInt(), 0xFF323948.toInt(), 18f)
        btnOrderTg.background = tactileBtn(0xFF222731.toInt(), 0xFF171B23.toInt(), 0xFF323948.toInt(), 18f)
        btnExit.background = tactileBtn(0xFF191C22.toInt(), 0xFF13161B.toInt(), 0xFF262B35.toInt(), 18f)
        btnActivate.background = tactileBtn(0xFF10B981.toInt(), 0xFF059669.toInt(), 0x44FFFFFF.toInt(), 18f)
        btnClaimDaily.background = tactileBtn(0xFF10B981.toInt(), 0xFF059669.toInt(), 0x44FFFFFF.toInt(), 18f)
        dailyHeroCard.background = tactileBtn(0xFF171B24.toInt(), 0xFF11141B.toInt(), 0xFF2B3242.toInt(), 20f)
        dailyTodayBadge.background = tactileBtn(0xFF2A1F12.toInt(), 0xFF1D150C.toInt(), 0x77E5954A.toInt(), 16f)

        fun selectTab(showDaily: Boolean) {
            panelPlans.visibility = if (showDaily) View.GONE else View.VISIBLE
            panelDaily.visibility = if (showDaily) View.VISIBLE else View.GONE
            val activeTabBg = GradientDrawable().apply {
                cornerRadius = 14f
                setColor(0xFF252A34.toInt())
                setStroke(2, 0xFFE5954A.toInt())
            }
            tabBtnPlans.background = if (!showDaily) activeTabBg else null
            tabBtnDaily.background = if (showDaily) activeTabBg else null
            tvTabPlans.setTextColor(if (!showDaily) 0xFFF3F4F6.toInt() else 0xFF9CA3AF.toInt())
            tvTabDaily.setTextColor(if (showDaily) 0xFFF3F4F6.toInt() else 0xFF9CA3AF.toInt())
        }
        selectTab(false)
        tabBtnPlans.setOnClickListener { selectTab(false) }
        tabBtnDaily.setOnClickListener { selectTab(true) }

        var tgUsername = "coulosial"
        var selectedPlanLabel = ""
        val cardViews = mutableListOf<LinearLayout>()

        fun cardDrawable(selected: Boolean): GradientDrawable {
            return GradientDrawable().apply {
                cornerRadius = 18f
                setColor(if (selected) 0xFF191C22.toInt() else 0xFF121418.toInt())
                setStroke(
                    if (selected) 3 else 2,
                    if (selected) 0xFFE5954A.toInt() else 0xFF252A34.toInt()
                )
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = 26f
            setColor(0xFF0E1014.toInt())
            setStroke(2, 0xFF252A34.toInt())
        })

        lifecycleScope.launch {
            val plansRes = LicenseManager.fetchPlans()
            if (plansRes.telegram.isNotBlank()) tgUsername = plansRes.telegram
            plansContainer.removeAllViews()
            cardViews.clear()

            plansRes.plans.forEachIndexed { idx, p ->
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(26, 18, 26, 18)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.bottomMargin = 12
                    layoutParams = lp
                    background = cardDrawable(idx == 0)
                }

                val leftCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val durRow = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val ivClock = ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_clock)
                    val sz = (14 * resources.displayMetrics.density).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                        marginEnd = (6 * resources.displayMetrics.density).toInt()
                    }
                }
                val tvDur = TextView(this@MainActivity).apply {
                    text = p.label
                    setTextColor(0xFFF8FAFC.toInt())
                    textSize = 13.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                durRow.addView(ivClock)
                durRow.addView(tvDur)
                leftCol.addView(durRow)

                if (p.discountBadge.isNotBlank()) {
                    val tvBadge = TextView(this@MainActivity).apply {
                        text = "DISKON ${p.discountBadge}"
                        setTextColor(0xFFFDA4AF.toInt())
                        textSize = 9.5f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setPadding(12, 3, 12, 3)
                        background = GradientDrawable().apply {
                            cornerRadius = 99f
                            setColor(0x28F43F5E)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 6 }
                    }
                    leftCol.addView(tvBadge)
                }

                val rightCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = android.view.Gravity.END
                }
                if (p.originalPrice.isNotBlank()) {
                    val tvOrig = TextView(this@MainActivity).apply {
                        text = p.originalPrice
                        setTextColor(0xFF64748B.toInt())
                        textSize = 11f
                        paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                    }
                    rightCol.addView(tvOrig)
                }
                val tvPrice = TextView(this@MainActivity).apply {
                    text = p.price
                    setTextColor(0xFF34D399.toInt())
                    textSize = 14f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                rightCol.addView(tvPrice)

                card.addView(leftCol)
                card.addView(rightCol)
                if (idx == 0) selectedPlanLabel = "${p.label} (${p.price})"

                card.setOnClickListener {
                    animateTap(card)
                    selectedPlanLabel = "${p.label} (${p.price})"
                    cardViews.forEachIndexed { cIdx, c -> c.background = cardDrawable(cIdx == idx) }
                }
                cardViews.add(card)
                plansContainer.addView(card)
            }

            // Muat status Daily Login (7 / 14 / 30 Hari)
            val dl = LicenseManager.fetchDailyStatus(this@MainActivity)
            if (!dl.enabled || dl.rewards.isEmpty()) {
                tabBtnDaily.visibility = View.GONE
            } else {
                tabBtnDaily.visibility = View.VISIBLE
                tvDailyCycleLabel.text = "STREAK AKTIF · SIKLUS ${dl.totalDays} HARI"
                tvDailySubtitle.text = if (dl.claimedToday) "Hadiah Hari Ini Sudah Diklaim" else "Hari ke-${dl.nextDay} Siap Diklaim"
                tvDailyProgressText.text = "${dl.completedDays} dari ${dl.totalDays} hari selesai"
                tvDailyTodayReward.text = "+${dl.todayMinutes}m"
                pbDailyStreak.progress = ((dl.completedDays * 100) / dl.totalDays.coerceAtLeast(1)).coerceIn(0, 100)

                dailyGridContainer.removeAllViews()
                val dp = resources.displayMetrics.density
                val isSevenDay = dl.totalDays == 7 && dl.rewards.size == 7
                val gridRewards = if (isSevenDay) dl.rewards.dropLast(1) else dl.rewards
                val peakReward = if (isSevenDay) dl.rewards.last() else null
                val cols = if (dl.totalDays > 10) 5 else 3

                gridRewards.chunked(cols).forEach { rowItems ->
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (7 * dp).toInt() }
                    }
                    rowItems.forEachIndexed { colIdx, item ->
                        val isDone = item.day <= dl.completedDays
                        val isToday = !dl.claimedToday && item.day == dl.nextDay
                        val cell = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = android.view.Gravity.CENTER
                            setPadding((6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (colIdx < cols - 1) marginEnd = (6 * dp).toInt()
                            }
                            background = when {
                                isDone -> tactileBtn(0xFF0E261B.toInt(), 0xFF0A1B13.toInt(), 0xFF22C55E.toInt(), 16f)
                                isToday -> tactileBtn(0xFF2B2012.toInt(), 0xFF1C150C.toInt(), 0xFFE5954A.toInt(), 16f)
                                else -> tactileBtn(0xFF161A22.toInt(), 0xFF11141A.toInt(), 0xFF252A34.toInt(), 16f)
                            }
                        }

                        if (isToday) {
                            val tvTodayTag = TextView(this@MainActivity).apply {
                                text = "HARI INI"
                                setTextColor(0xFF0A0B0D.toInt())
                                textSize = 8f
                                setTypeface(null, android.graphics.Typeface.BOLD)
                                setPadding((6 * dp).toInt(), (1 * dp).toInt(), (6 * dp).toInt(), (1 * dp).toInt())
                                background = pillBg(0xFFE5954A.toInt(), 10f)
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = (3 * dp).toInt() }
                            }
                            cell.addView(tvTodayTag)
                        }

                        val headRow = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = android.view.Gravity.CENTER
                        }
                        if (isDone) {
                            val ivCheck = ImageView(this@MainActivity).apply {
                                setImageResource(R.drawable.ic_check)
                                setColorFilter(0xFF4ADE80.toInt())
                                val sz = (11 * dp).toInt()
                                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                                    marginEnd = (3 * dp).toInt()
                                }
                            }
                            headRow.addView(ivCheck)
                        }
                        val tvD = TextView(this@MainActivity).apply {
                            text = "H${item.day}"
                            setTextColor(if (isDone) 0xFF4ADE80.toInt() else if (isToday) 0xFFE5954A.toInt() else 0xFF6B7280.toInt())
                            textSize = 10.5f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                        }
                        headRow.addView(tvD)
                        cell.addView(headRow)

                        val tvM = TextView(this@MainActivity).apply {
                            text = if (isDone) "OK" else "+${item.minutes}m"
                            setTextColor(if (isDone) 0xFF4ADE80.toInt() else if (isToday) 0xFFFFFFFF.toInt() else 0xFFE5E7EB.toInt())
                            textSize = 13f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setPadding(0, (2 * dp).toInt(), 0, 0)
                        }
                        cell.addView(tvM)
                        row.addView(cell)
                    }
                    repeat(cols - rowItems.size) {
                        row.addView(View(this@MainActivity).apply {
                            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                        })
                    }
                    dailyGridContainer.addView(row)
                }

                if (peakReward != null) {
                    val isDone = peakReward.day <= dl.completedDays
                    val isToday = !dl.claimedToday && peakReward.day == dl.nextDay
                    val peakCard = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding((12 * dp).toInt(), (11 * dp).toInt(), (12 * dp).toInt(), (11 * dp).toInt())
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = (2 * dp).toInt() }
                        background = when {
                            isDone -> tactileBtn(0xFF0E261B.toInt(), 0xFF0A1B13.toInt(), 0xFF22C55E.toInt(), 18f)
                            isToday -> tactileBtn(0xFF2B2012.toInt(), 0xFF1C150C.toInt(), 0xFFE5954A.toInt(), 18f)
                            else -> tactileBtn(0xFF1E1A14.toInt(), 0xFF14120F.toInt(), 0x55E5954A.toInt(), 18f)
                        }
                    }
                    val ivSpark = ImageView(this@MainActivity).apply {
                        setImageResource(R.drawable.ic_spark)
                        setColorFilter(if (isDone) 0xFF4ADE80.toInt() else 0xFFE5954A.toInt())
                        val sz = (18 * dp).toInt()
                        layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                            marginEnd = (10 * dp).toInt()
                        }
                    }
                    val peakTextCol = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val tvPeakTop = TextView(this@MainActivity).apply {
                        text = "HARI KE-${peakReward.day} · HADIAH PUNCAK"
                        setTextColor(if (isDone) 0xFF4ADE80.toInt() else 0xFFE5954A.toInt())
                        textSize = 10f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        letterSpacing = 0.06f
                    }
                    val tvPeakSub = TextView(this@MainActivity).apply {
                        text = if (isDone) "Bonus puncak telah diklaim" else "Klaim beruntun sampai hari ke-${peakReward.day}"
                        setTextColor(0xFF9CA3AF.toInt())
                        textSize = 11f
                    }
                    peakTextCol.addView(tvPeakTop)
                    peakTextCol.addView(tvPeakSub)

                    val tvPeakReward = TextView(this@MainActivity).apply {
                        text = if (isDone) "OK" else "+${peakReward.minutes} Menit"
                        setTextColor(if (isDone) 0xFF4ADE80.toInt() else 0xFFF3F4F6.toInt())
                        textSize = 12.5f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                        background = tactileBtn(
                            if (isDone) 0xFF102C1E.toInt() else 0xFF2A1F12.toInt(),
                            if (isDone) 0xFF0A1D14.toInt() else 0xFF1D150C.toInt(),
                            if (isDone) 0xFF22C55E.toInt() else 0x77E5954A.toInt(),
                            12f
                        )
                    }
                    peakCard.addView(ivSpark)
                    peakCard.addView(peakTextCol)
                    peakCard.addView(tvPeakReward)
                    dailyGridContainer.addView(peakCard)
                }

                if (dl.claimedToday) {
                    btnClaimDaily.isEnabled = false
                    btnClaimDaily.background = tactileBtn(0xFF191C22.toInt(), 0xFF13161B.toInt(), 0xFF262B35.toInt(), 18f)
                    tvClaimDailyText.text = "Sudah Diklaim Hari Ini (Kembali Besok)"
                    tvClaimDailyText.setTextColor(0xFF9CA3AF.toInt())
                } else {
                    btnClaimDaily.isEnabled = true
                    btnClaimDaily.background = tactileBtn(0xFF10B981.toInt(), 0xFF059669.toInt(), 0x44FFFFFF.toInt(), 18f)
                    tvClaimDailyText.text = "Klaim Hari #${dl.nextDay} (+${dl.todayMinutes} Menit)"
                    tvClaimDailyText.setTextColor(0xFFFFFFFF.toInt())
                }
            }
        }

        btnClaimDaily.setOnClickListener {
            animateTap(it)
            btnClaimDaily.isEnabled = false
            tvClaimDailyText.text = "Mengklaim Hadiah..."
            lifecycleScope.launch {
                val res = LicenseManager.claimDailyLogin(this@MainActivity)
                if (res.valid) {
                    toast(res.message)
                    licenseDialogOpen = false
                    dialog.dismiss()
                    openActiveTab()
                    startLicenseWatchdog(res.licenseKey, res.remainingMs)
                    showAiPromoPopup()
                } else {
                    btnClaimDaily.isEnabled = true
                    tvClaimDailyText.text = "Klaim Hadiah Hari Ini"
                    tvMsg.text = res.message
                    tvMsg.setTextColor(0xFFFDA4AF.toInt())
                }
            }
        }

        btnExit.setOnClickListener {
            animateTap(it)
            licenseDialogOpen = false
            dialog.dismiss()
            finish()
        }

        btnOrderQris.setOnClickListener {
            animateTap(it)
            val webUri = Uri.parse("https://cappibara-browser.pages.dev")
            try {
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                toast("Gagal membuka halaman QRIS")
            }
        }

        btnOrderTg.setOnClickListener {
            animateTap(it)
            val pktInfo = if (selectedPlanLabel.isNotBlank()) "\nPaket: $selectedPlanLabel" else ""
            val msg = "Halo Admin, saya mau sewa/perpanjang Cappibara Browser.$pktInfo\nDevice ID: $devId"
            val tgUri = Uri.parse("tg://resolve?domain=$tgUsername&text=${Uri.encode(msg)}")
            try {
                startActivity(Intent(Intent.ACTION_VIEW, tgUri))
            } catch (_: Exception) {
                val webUri = Uri.parse("https://t.me/$tgUsername?text=${Uri.encode(msg)}")
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            }
        }

        btnActivate.setOnClickListener {
            animateTap(it)
            val key = etKey.text.toString().trim()
            tvActivateText.text = "Mengecek..."
            lifecycleScope.launch {
                val res = LicenseManager.verify(this@MainActivity, key)
                tvActivateText.text = "Aktifkan Lisensi"
                if (res.forceUpdate) {
                    licenseDialogOpen = false
                    dialog.dismiss()
                    showForceUpdateDialog(res.message, res.updateUrl)
                } else if (res.valid) {
                    toast("Aktivasi berhasil! (${res.remainingText})")
                    licenseDialogOpen = false
                    dialog.dismiss()
                    openActiveTab()
                    startLicenseWatchdog(key, res.remainingMs)
                    showAiPromoPopup()
                } else {
                    tvMsg.text = res.message
                    tvMsg.setTextColor(0xFFFDA4AF.toInt())
                }
            }
        }

        dialog.show()
    }

    private fun animateTap(v: View) {
        v.animate().cancel()
        v.scaleX = 0.90f
        v.scaleY = 0.90f
        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
    }

    private fun updateMacroUiState(recording: Boolean, playing: Boolean) {
        val dotColor = when {
            recording -> 0xFFEF4444.toInt()
            playing -> 0xFF22C55E.toInt()
            else -> 0xFF6B7280.toInt()
        }
        binding.viewMacroDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        dotPulseAnim?.cancel()
        if (recording || playing) {
            dotPulseAnim = ObjectAnimator.ofFloat(binding.viewMacroDot, "alpha", 1f, 0.2f).apply {
                duration = 450L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        } else {
            binding.viewMacroDot.alpha = 1f
        }

        binding.btnRec.text = if (recording) "REC..." else "Rec"
        binding.btnRec.alpha = if (playing) 0.45f else 1f
        binding.btnPlay.text = if (playing) "Running..." else "Play"
        binding.btnPlay.alpha = if (recording) 0.45f else 1f

        val active = recording || playing
        binding.btnStop.background = pillBg(if (active) 0xFFE5954A.toInt() else 0xFF191C22.toInt(), 14f)
        binding.btnStop.setTextColor(if (active) 0xFF0A0B0D.toInt() else 0xFFF3F4F6.toInt())
        binding.btnStop.alpha = if (active) 1f else 0.65f
    }

    private fun pillBg(colorInt: Int, radiusPx: Float = 16f): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(colorInt)
        }
    }

    private fun outlinePillBg(fillColor: Int, strokeColor: Int, radiusPx: Float = 14f): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(fillColor)
            setStroke(2, strokeColor)
        }
    }

    private fun tactileBtn(
        topColor: Int,
        bottomColor: Int,
        strokeColor: Int,
        radiusPx: Float = 18f
    ): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topColor, bottomColor)
        ).apply {
            cornerRadius = radiusPx
            setStroke(2, strokeColor)
        }
    }

    private fun applyCatppuccinPillStyles() {
        binding.btnRec.background = tactileBtn(0xFF251A1D.toInt(), 0xFF1B1416.toInt(), 0x55EF4444.toInt(), 14f)
        binding.btnStop.background = tactileBtn(0xFF222630.toInt(), 0xFF181B23.toInt(), 0xFF303644.toInt(), 14f)
        binding.btnSaveMacro.background = tactileBtn(0xFF1C232E.toInt(), 0xFF141A22.toInt(), 0x4438BDF8.toInt(), 14f)
        binding.btnPlay.background = tactileBtn(0xFF10B981.toInt(), 0xFF059669.toInt(), 0x44FFFFFF.toInt(), 14f)
        binding.btnDelMacro.background = tactileBtn(0xFF251A1D.toInt(), 0xFF1B1416.toInt(), 0x55EF4444.toInt(), 14f)
    }

    private fun showIntroSplash() {
        binding.splashOverlay.visibility = View.VISIBLE
        binding.splashOverlay.alpha = 1f
        binding.splashOverlay.postDelayed({
            binding.splashOverlay.animate()
                .alpha(0f)
                .setDuration(450L)
                .withEndAction {
                    binding.splashOverlay.visibility = View.GONE
                    checkLicenseOnStartup()
                }
                .start()
        }, 5000L)
    }

    private fun setupSidebar() {
        topTabAdapter = TopTabAdapter(
            onSelect = { tab ->
                state.activeTabId = tab.tabId
                repo.saveState(state)
                refreshAllLists()
                openActiveTab()
            },
            onClose = { tab -> closeTab(tab) }
        )
        binding.rvTopTabs.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvTopTabs.adapter = topTabAdapter

        sidebarTreeAdapter = SidebarTreeAdapter(
            onToggleWorkspace = { ws ->
                if (state.activeWorkspaceId == ws.id) {
                    sidebarTreeAdapter.toggleCollapse(ws.id)
                } else {
                    state.activeWorkspaceId = ws.id
                    ws.tabOrder.firstOrNull()?.let { state.activeTabId = it }
                    repo.saveState(state)
                    openActiveTab()
                }
                refreshAllLists()
            },
            onDeleteWorkspace = { ws ->
                if (state.workspaces.size <= 1) return@SidebarTreeAdapter
                ws.tabOrder.forEach { tid ->
                    webManager.destroyTab(tid)
                    state.tabs.removeAll { it.tabId == tid }
                }
                state.workspaces.removeAll { it.id == ws.id }
                if (state.activeWorkspaceId == ws.id) {
                    state.activeWorkspaceId = state.workspaces.first().id
                    state.activeTabId = state.workspaces.first().tabOrder.firstOrNull()
                }
                repo.saveState(state)
                refreshAllLists()
                openActiveTab()
            },
            onSelectTab = { tab ->
                state.activeWorkspaceId = tab.workspaceId
                state.activeTabId = tab.tabId
                repo.saveState(state)
                refreshAllLists()
                openActiveTab()
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            },
            onCloseTab = { tab -> closeTab(tab) }
        )

        binding.rvSidebarTree.layoutManager = LinearLayoutManager(this)
        binding.rvSidebarTree.adapter = sidebarTreeAdapter

        binding.btnAddWorkspace.setOnClickListener { showAddWorkspaceDialog() }
        binding.btnProfiles.setOnClickListener { showProfilesDialog() }
        binding.btnBackupMenu.setOnClickListener { showBackupDialog() }
    }

    private fun setupTopBar() {
        binding.btnSidebar.setOnClickListener {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START)
            }
        }
        binding.btnBack.setOnClickListener {
            activeWebView()?.let { if (it.canGoBack()) it.goBack() }
        }
        binding.btnForward.setOnClickListener {
            activeWebView()?.let { if (it.canGoForward()) it.goForward() }
        }
        binding.btnReload.setOnClickListener {
            activeWebView()?.reload()
        }
        binding.btnHome.setOnClickListener {
            navigateActiveTab("https://www.google.com")
        }
        binding.btnNewTab.setOnClickListener {
            createNewTab()
        }
        binding.btnAiAgent.setOnClickListener {
            showAiAgentDialog()
        }
        binding.btnToggleMacroBar.setOnClickListener {
            binding.macroToolbar.visibility =
                if (binding.macroToolbar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        binding.tvSessionPill.setOnClickListener {
            showTabInfoDialog()
        }

        binding.etUrl.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                navigateActiveTab(binding.etUrl.text.toString())
                true
            } else {
                false
            }
        }
    }

    private fun setupMacroToolbar() {
        binding.btnRec.setOnClickListener {
            animateTap(it)
            if (macroPlayJob != null) {
                toast("Hentikan Play dulu sebelum merekam")
                return@setOnClickListener
            }
            isRecording = true
            currentRecordedSteps.clear()
            webManager.setRecording(true)
            updateMacroUiState(recording = true, playing = false)
            binding.tvMacroStatus.text = "🔴 Merekam... Tap/ketik di halaman"
            toast("Rekam dimulai: tap/ketik di halaman")
        }

        binding.btnStop.setOnClickListener {
            animateTap(it)
            if (isRecording) {
                isRecording = false
                webManager.setRecording(false)
                binding.tvMacroStatus.text = "⏹ Rekaman berhenti (${currentRecordedSteps.size} step)"
            }
            if (macroPlayJob != null) {
                macroPlayJob?.cancel()
                macroPlayJob = null
                binding.tvMacroStatus.text = "⏹ Auto Clicker dihentikan."
            }
            updateMacroUiState(recording = false, playing = false)
        }

        binding.btnSaveMacro.setOnClickListener {
            animateTap(it)
            if (currentRecordedSteps.isEmpty()) {
                toast("Belum ada rekaman langkah untuk disimpan")
            } else {
                showSaveMacroDialog()
            }
        }

        binding.btnPlay.setOnClickListener {
            animateTap(it)
            startMacroPlayback()
        }

        binding.btnDelMacro.setOnClickListener {
            animateTap(it)
            val pos = binding.spMacroSelect.selectedItemPosition
            if (pos > 0 && pos - 1 < macros.size) {
                val removed = macros.removeAt(pos - 1)
                repo.saveMacros(macros)
                refreshMacroSpinner()
                toast("Makro '${removed.name}' dihapus")
            } else {
                toast("Pilih makro yang ingin dihapus")
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("email", text))
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    return
                }
                val wv = activeWebView()
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun currentWorkspaceTabs(): List<TabSession> {
        val ws = state.workspaces.find { it.id == state.activeWorkspaceId }
        return if (ws != null) {
            ws.tabOrder.mapNotNull { tid -> state.tabs.find { it.tabId == tid } }
        } else {
            state.tabs
        }
    }

    private fun activeTab(): TabSession? {
        return state.tabs.find { it.tabId == state.activeTabId } ?: state.tabs.firstOrNull()
    }

    private fun activeWebView() = state.activeTabId?.let { webManager.getLiveWebView(it) }

    private fun openActiveTab() {
        val tab = activeTab()
        if (tab == null) {
            createNewTab()
            return
        }
        state.activeTabId = tab.tabId
        val profileId = state.tabProfiles[tab.tabId]
        val profile = state.profiles.find { it.id == profileId } ?: state.profiles.firstOrNull()

        binding.etUrl.setText(tab.url)
        binding.tvSessionPill.text = SessionColors.label(tab.colorIndex, tab.sessionNum)
        binding.tvSessionPill.background = pillBg(SessionColors.colorInt(tab.colorIndex), 32f)

        webManager.getOrCreateWebView(tab, profile) { wv ->
            binding.webViewContainer.removeAllViews()
            (wv.parent as? ViewGroup)?.removeView(wv)
            binding.webViewContainer.addView(wv)
        }
    }

    private fun navigateActiveTab(rawInput: String) {
        val input = rawInput.trim()
        if (input.isBlank()) return
        val url = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            input.contains(".") && !input.contains(" ") -> "https://$input"
            else -> "https://www.google.com/search?q=${java.net.URLEncoder.encode(input, "UTF-8")}"
        }
        val tab = activeTab() ?: return
        tab.url = url
        repo.saveState(state)
        activeWebView()?.loadUrl(url)
    }

    private fun createNewTab(incognito: Boolean = false) {
        state.tabCounter += 1
        val num = state.tabCounter
        val tabId = "tab-$num"
        val ws = state.workspaces.find { it.id == state.activeWorkspaceId } ?: state.workspaces.first()
        val tab = TabSession(
            tabId = tabId,
            workspaceId = ws.id,
            sessionNum = num,
            url = "https://www.google.com",
            title = if (incognito) "Incognito #$num" else "New Tab",
            colorIndex = (num - 1).coerceAtLeast(0),
            incognito = incognito
        )
        state.tabs.add(tab)
        ws.tabOrder.add(tabId)
        state.activeTabId = tabId
        repo.saveState(state)
        refreshAllLists()
        openActiveTab()
    }

    private fun closeTab(tab: TabSession) {
        webManager.destroyTab(tab.tabId)
        state.tabs.removeAll { it.tabId == tab.tabId }
        state.workspaces.forEach { it.tabOrder.remove(tab.tabId) }
        if (state.activeTabId == tab.tabId) {
            val ws = state.workspaces.find { it.id == state.activeWorkspaceId }
            state.activeTabId = ws?.tabOrder?.firstOrNull() ?: state.tabs.firstOrNull()?.tabId
        }
        repo.saveState(state)
        refreshAllLists()
        openActiveTab()
    }

    private fun refreshAllLists() {
        val wsTabs = currentWorkspaceTabs()
        topTabAdapter.submit(wsTabs, state.activeTabId)
        sidebarTreeAdapter.submit(state.workspaces.toList(), state.tabs.toList(), state.activeWorkspaceId, state.activeTabId)
    }

    private fun refreshMacroSpinner() {
        val items = mutableListOf("(Pilih Makro)")
        items.addAll(macros.map { "${it.name} (${it.steps.size})" })
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spMacroSelect.adapter = adapter
    }

    private fun startMacroPlayback() {
        val selectedPos = binding.spMacroSelect.selectedItemPosition
        val macro: MacroScript? = when {
            selectedPos > 0 && selectedPos - 1 < macros.size -> macros[selectedPos - 1]
            currentRecordedSteps.isNotEmpty() -> MacroScript("Rekaman", currentRecordedSteps.toMutableList())
            macros.isNotEmpty() -> macros.first()
            else -> null
        }

        if (macro == null || macro.steps.isEmpty()) {
            toast("Belum ada makro. Tekan ⏺ Rec dulu.")
            return
        }

        val loops = binding.etLoop.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val startStep = (binding.etStartStep.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1) - 1
        val multiTab = binding.cbMultiTab.isChecked
        runMacro(macro, loops, startStep, multiTab)
    }

    private fun runMacro(macro: MacroScript, loops: Int, startStepIdx: Int, multiTab: Boolean) {
        macroPlayJob?.cancel()
        val targetTabs = if (multiTab) {
            currentWorkspaceTabs().ifEmpty { listOfNotNull(activeTab()) }
        } else {
            listOfNotNull(activeTab())
        }

        macroPlayJob = lifecycleScope.launch {
            updateMacroUiState(recording = false, playing = true)
            for (tab in targetTabs) {
                if (state.activeTabId != tab.tabId) {
                    state.activeTabId = tab.tabId
                    openActiveTab()
                    delay(600)
                }
                val wv = webManager.getLiveWebView(tab.tabId) ?: continue
                for (loopIdx in 1..loops) {
                    val startAt = if (loopIdx == 1) startStepIdx.coerceAtMost(macro.steps.lastIndex) else 0
                    for (stepIdx in startAt until macro.steps.size) {
                        val step = macro.steps[stepIdx]
                        val waitMs = step.delayMs.coerceIn(200L, 3000L)
                        binding.tvMacroStatus.text = "▶ #${tab.sessionNum} • Loop $loopIdx/$loops • Step ${stepIdx + 1}/${macro.steps.size}"
                        delay(waitMs)
                        val js = MacroScripts.buildExecuteStepScript(step)
                        wv.evaluateJavascript(js) { res ->
                            if (res?.contains("not_found") == true) {
                                binding.tvMacroStatus.text = "⚠ #${tab.sessionNum} • Loop $loopIdx/$loops • Step ${stepIdx + 1} (elemen belum muncul)"
                            }
                        }
                    }
                }
            }
            macroPlayJob = null
            updateMacroUiState(recording = false, playing = false)
            binding.tvMacroStatus.text = "✅ Selesai ($loops loop, ${targetTabs.size} tab)"
        }
    }

    private fun showSaveMacroDialog() {
        val input = EditText(this).apply { hint = "Nama makro (misal: Tutorial)" }
        AlertDialog.Builder(this)
            .setTitle("Simpan Makro (${currentRecordedSteps.size} step)")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val name = input.text.toString().ifBlank { "Makro ${macros.size + 1}" }
                macros.removeAll { it.name == name }
                macros.add(MacroScript(name, currentRecordedSteps.toMutableList()))
                repo.saveMacros(macros)
                refreshMacroSpinner()
                binding.spMacroSelect.setSelection(macros.size)
                binding.tvMacroStatus.text = "Tersimpan: $name"
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showAddWorkspaceDialog() {
        val input = EditText(this).apply { hint = "Nama workspace (misal: C)" }
        AlertDialog.Builder(this)
            .setTitle("Tambah Workspace")
            .setView(input)
            .setPositiveButton("Tambah") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "Workspace ${state.workspaces.size + 1}" }
                val ws = Workspace(id = "ws-${System.currentTimeMillis()}", name = name)
                state.workspaces.add(ws)
                state.activeWorkspaceId = ws.id
                repo.saveState(state)
                createNewTab()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showTabInfoDialog() {
        val tab = activeTab() ?: return
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etEmail = EditText(this).apply {
            hint = "Email akun tab ini"
            setText(tab.email)
        }
        val spProfile = Spinner(this)
        val profNames = state.profiles.map { it.name }
        spProfile.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, profNames)
        val curProfIdx = state.profiles.indexOfFirst { it.id == state.tabProfiles[tab.tabId] }.coerceAtLeast(0)
        if (profNames.isNotEmpty()) spProfile.setSelection(curProfIdx)

        container.addView(TextView(this).apply { text = "Email Tab:" })
        container.addView(etEmail)
        container.addView(TextView(this).apply {
            text = "Fingerprint Profile:"
            setPadding(0, 24, 0, 8)
        })
        container.addView(spProfile)

        AlertDialog.Builder(this)
            .setTitle(SessionColors.label(tab.colorIndex, tab.sessionNum))
            .setView(container)
            .setPositiveButton("Simpan") { _, _ ->
                tab.email = etEmail.text.toString().trim()
                if (tab.email.isNotBlank()) repo.recordUsedEmail(tab.email)
                if (state.profiles.isNotEmpty()) {
                    state.tabProfiles[tab.tabId] = state.profiles[spProfile.selectedItemPosition].id
                }
                repo.saveState(state)
                refreshAllLists()
                openActiveTab()
            }
            .setNeutralButton("Tab Incognito") { _, _ ->
                createNewTab(incognito = true)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showProfilesDialog() {
        val names = state.profiles.map { "${it.name} (${it.webrtc})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("AdsPower / Fingerprint Profiles")
            .setItems(names) { _, idx ->
                val prof = state.profiles[idx]
                activeTab()?.let {
                    state.tabProfiles[it.tabId] = prof.id
                    repo.saveState(state)
                    openActiveTab()
                    toast("Profil '${prof.name}' dipasang ke Tab #${it.sessionNum}")
                }
            }
            .setPositiveButton("+ Buat Profil") { _, _ -> showCreateProfileDialog() }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showCreateProfileDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply { hint = "Nama Profil" }
        val etUA = EditText(this).apply { hint = "Custom User-Agent (opsional)" }
        val cbCanvas = CheckBox(this).apply { text = "Canvas Noise"; isChecked = true }
        val cbWebGL = CheckBox(this).apply { text = "WebGL Spoof"; isChecked = true }
        val cbWebRTC = CheckBox(this).apply { text = "Matikan WebRTC"; isChecked = true }
        layout.addView(etName)
        layout.addView(etUA)
        layout.addView(cbCanvas)
        layout.addView(cbWebGL)
        layout.addView(cbWebRTC)

        AlertDialog.Builder(this)
            .setTitle("Buat Fingerprint Profile")
            .setView(layout)
            .setPositiveButton("Simpan") { _, _ ->
                val prof = FingerprintProfile(
                    id = "prof-${System.currentTimeMillis()}",
                    name = etName.text.toString().ifBlank { "Profile ${state.profiles.size + 1}" },
                    userAgent = etUA.text.toString().trim(),
                    canvasNoise = cbCanvas.isChecked,
                    webglNoise = cbWebGL.isChecked,
                    webrtc = if (cbWebRTC.isChecked) "disable" else "default"
                )
                state.profiles.add(prof)
                repo.saveState(state)
                toast("Profil '${prof.name}' disimpan")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showBackupDialog() {
        val options = arrayOf("Export Backup (JSON)", "Import Backup / Dari PC (.json)")
        AlertDialog.Builder(this)
            .setTitle("Backup & Restore")
            .setItems(options) { _, which ->
                if (which == 0) {
                    exportBackupLauncher.launch("cappibara-backup-${System.currentTimeMillis()}.json")
                } else {
                    importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                }
            }
            .show()
    }

    private fun formatAiMarkdown(raw: String): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        val lines = raw.replace("\r\n", "\n").split("\n")
        val boldItalicRegex = Regex("\\*\\*\\*(.+?)\\*\\*\\*")
        val boldRegex = Regex("\\*\\*(.+?)\\*\\*")
        val codeRegex = Regex("`([^`]+)`")
        val italicRegex = Regex("(?<!\\*)\\*(?!\\s)(.+?)(?<!\\s)\\*(?!\\*)")

        lines.forEachIndexed { idx, origLine ->
            var line = origLine
            var isHeading = false
            val leadingSpaces = line.takeWhile { it == ' ' }
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("#### ") -> { line = trimmed.removePrefix("#### "); isHeading = true }
                trimmed.startsWith("### ") -> { line = trimmed.removePrefix("### "); isHeading = true }
                trimmed.startsWith("## ") -> { line = trimmed.removePrefix("## "); isHeading = true }
                trimmed.startsWith("# ") -> { line = trimmed.removePrefix("# "); isHeading = true }
                trimmed.startsWith("- ") -> { line = leadingSpaces + "• " + trimmed.removePrefix("- ") }
                trimmed.startsWith("* ") -> { line = leadingSpaces + "• " + trimmed.removePrefix("* ") }
                trimmed.startsWith("+ ") -> { line = leadingSpaces + "• " + trimmed.removePrefix("+ ") }
            }

            val lineStart = sb.length
            val parsed = android.text.SpannableStringBuilder(line)

            // Apply ***bold italic***
            while (true) {
                val m = boldItalicRegex.find(parsed) ?: break
                val inner = m.groupValues[1]
                parsed.replace(m.range.first, m.range.last + 1, inner)
                parsed.setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.BOLD_ITALIC),
                    m.range.first,
                    m.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            // Apply **bold**
            while (true) {
                val m = boldRegex.find(parsed) ?: break
                val inner = m.groupValues[1]
                parsed.replace(m.range.first, m.range.last + 1, inner)
                parsed.setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    m.range.first,
                    m.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            // Apply `inline code`
            while (true) {
                val m = codeRegex.find(parsed) ?: break
                val inner = m.groupValues[1]
                parsed.replace(m.range.first, m.range.last + 1, inner)
                parsed.setSpan(
                    android.text.style.TypefaceSpan("monospace"),
                    m.range.first,
                    m.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                parsed.setSpan(
                    android.text.style.BackgroundColorSpan(android.graphics.Color.parseColor("#1E293B")),
                    m.range.first,
                    m.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            // Apply *italic*
            while (true) {
                val m = italicRegex.find(parsed) ?: break
                val inner = m.groupValues[1]
                parsed.replace(m.range.first, m.range.last + 1, inner)
                parsed.setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.ITALIC),
                    m.range.first,
                    m.range.first + inner.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            // Clean any stray unmatched ** markers
            while (true) {
                val pos = parsed.indexOf("**")
                if (pos < 0) break
                parsed.delete(pos, pos + 2)
            }

            sb.append(parsed)
            if (isHeading && sb.length > lineStart) {
                sb.setSpan(
                    android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    lineStart,
                    sb.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                sb.setSpan(
                    android.text.style.RelativeSizeSpan(1.08f),
                    lineStart,
                    sb.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (idx < lines.lastIndex) sb.append("\n")
        }
        return sb
    }

    private fun showAiAgentDialog() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun roundedBg(fillHex: String, radiusDp: Int, strokeHex: String? = null): android.graphics.drawable.GradientDrawable {
            return android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor(fillHex))
                cornerRadius = dp(radiusDp).toFloat()
                if (strokeHex != null) setStroke(dp(1), android.graphics.Color.parseColor(strokeHex))
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#0D1117", 18, "#262C36")
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        // Header (Nanobrowser-style)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val tvTitle = TextView(this).apply {
            text = "Coulosial AI Agent"
            setTextColor(android.graphics.Color.parseColor("#F8FAFC"))
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvStatus = TextView(this).apply {
            text = "Siap"
            setTextColor(android.graphics.Color.parseColor("#10B981"))
            textSize = 11f
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = roundedBg("#102A22", 99)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        val btnSetupToggle = TextView(this).apply {
            text = "Setup"
            setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = roundedBg("#1B2230", 8, "#30363D")
            setPadding(dp(9), dp(5), dp(9), dp(5))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
        }
        val btnReset = TextView(this).apply {
            text = "Baru"
            setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = roundedBg("#1B2230", 8, "#30363D")
            setPadding(dp(9), dp(5), dp(9), dp(5))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
        }
        header.addView(tvTitle)
        header.addView(tvStatus)
        header.addView(btnSetupToggle)
        header.addView(btnReset)
        root.addView(header)

        // Collapsible Setup Panel (API Key empty by default)
        val setupBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#161B22", 12, "#30363D")
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = if (aiAgent.getApiKey().isBlank()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val etApiKey = EditText(this).apply {
            hint = "API Key Coulosial (sk-coulosial-...)"
            setTextColor(android.graphics.Color.parseColor("#F8FAFC"))
            setHintTextColor(android.graphics.Color.parseColor("#64748B"))
            textSize = 12.5f
            background = roundedBg("#0D1117", 8, "#30363D")
            setPadding(dp(10), dp(8), dp(10), dp(8))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(aiAgent.getApiKey())
        }
        val etModel = EditText(this).apply {
            hint = "Model AI (default: coulosial-fusion)"
            setTextColor(android.graphics.Color.parseColor("#F8FAFC"))
            setHintTextColor(android.graphics.Color.parseColor("#64748B"))
            textSize = 12.5f
            background = roundedBg("#0D1117", 8, "#30363D")
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setText(aiAgent.getModel())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val btnSaveKey = TextView(this).apply {
            text = "Simpan Pengaturan"
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12f
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = roundedBg("#E11D48", 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        setupBox.addView(etApiKey)
        setupBox.addView(etModel)
        setupBox.addView(btnSaveKey)
        root.addView(setupBox)

        // Chat Stream
        val chatList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val scroll = android.widget.ScrollView(this).apply {
            addView(chatList)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240))
        }
        fun addBubble(isUser: Boolean, textStr: String): TextView {
            val tv = TextView(this).apply {
                text = textStr
                textSize = 13f
                setTextColor(android.graphics.Color.parseColor(if (isUser) "#FFFFFF" else "#E2E8F0"))
                background = roundedBg(if (isUser) "#E11D48" else "#161B22", 12, if (isUser) null else "#30363D")
                setPadding(dp(11), dp(8), dp(11), dp(8))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    gravity = if (isUser) android.view.Gravity.END else android.view.Gravity.START
                    bottomMargin = dp(8)
                    if (isUser) marginStart = dp(40) else marginEnd = dp(24)
                }
            }
            chatList.addView(tv)
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            return tv
        }
        addBubble(false, "Halo! Saya bisa membaca halaman, klik tombol, isi form, atau scroll di tab aktif. Masukkan API Key di Setup lalu ketik perintah Anda.")
        root.addView(scroll)

        // Quick Action Chips
        val chipsScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(8)
            }
        }
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val etPrompt = EditText(this).apply {
            hint = "Ketik perintah untuk AI Agent..."
            setTextColor(android.graphics.Color.parseColor("#F8FAFC"))
            setHintTextColor(android.graphics.Color.parseColor("#64748B"))
            textSize = 13f
            background = roundedBg("#161B22", 12, "#30363D")
            setPadding(dp(12), dp(9), dp(12), dp(9))
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = TextView(this).apply {
            text = "Kirim"
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            textSize = 12.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = roundedBg("#E11D48", 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        }

        fun sendAgent(promptText: String) {
            val clean = promptText.trim()
            if (clean.isEmpty()) return
            aiAgent.setApiKey(etApiKey.text.toString())
            aiAgent.setModel(etModel.text.toString())
            addBubble(true, clean)
            etPrompt.setText("")
            val aiBubble = addBubble(false, "Menghubungi Coulosial AI...")
            tvStatus.text = "Bekerja..."
            tvStatus.setTextColor(android.graphics.Color.parseColor("#F59E0B"))
            btnSend.isEnabled = false
            aiAgent.runAgentPrompt(
                userPrompt = clean,
                webViewProvider = { activeWebView() },
                onStatus = { st ->
                    aiBubble.text = st
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                },
                onComplete = { ans ->
                    aiBubble.text = formatAiMarkdown(ans)
                    tvStatus.text = "Siap"
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#10B981"))
                    btnSend.isEnabled = true
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                },
                onError = { err ->
                    aiBubble.text = err
                    tvStatus.text = "Error"
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#EF4444"))
                    btnSend.isEnabled = true
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            )
        }

        val quickChips = listOf(
            "Ringkas Halaman" to "Baca halaman ini dengan read_page lalu ringkas isinya secara singkat.",
            "Cek Tombol" to "Baca halaman ini dan sebutkan tombol atau form penting yang tersedia.",
            "Scroll Bawah" to "Scroll halaman ini ke bawah."
        )
        for ((lbl, prm) in quickChips) {
            val chip = TextView(this).apply {
                text = lbl
                setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
                textSize = 11.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                background = roundedBg("#161B22", 99, "#30363D")
                setPadding(dp(11), dp(6), dp(11), dp(6))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener { sendAgent(prm) }
            }
            chipsRow.addView(chip)
        }
        chipsScroll.addView(chipsRow)
        root.addView(chipsScroll)

        // Composer Row
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        composer.addView(etPrompt)
        composer.addView(btnSend)
        root.addView(composer)

        btnSetupToggle.setOnClickListener {
            setupBox.visibility = if (setupBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btnSaveKey.setOnClickListener {
            aiAgent.setApiKey(etApiKey.text.toString())
            aiAgent.setModel(etModel.text.toString())
            setupBox.visibility = View.GONE
            toast("Pengaturan AI Agent disimpan!")
        }
        btnReset.setOnClickListener {
            aiAgent.clearHistory()
            chatList.removeAllViews()
            addBubble(false, "Percakapan baru dimulai. Silakan ketik perintah Anda.")
        }
        btnSend.setOnClickListener { sendAgent(etPrompt.text.toString()) }

        val dlg = AlertDialog.Builder(this)
            .setView(root)
            .create()
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setGravity(android.view.Gravity.BOTTOM)
        }
        dlg.show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            webManager.trimBackgroundMemory(state.activeTabId)
        }
    }

    override fun onDestroy() {
        repo.saveState(state)
        webManager.destroyAll()
        super.onDestroy()
    }
}
