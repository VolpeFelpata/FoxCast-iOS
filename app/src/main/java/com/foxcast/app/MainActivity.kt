package com.foxcast.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

data class BrowserTab(
    val session: GeckoSession,
    var title: String = "Nuova scheda",
    var url: String = "",
    var canGoBack: Boolean = false,
    var scrollY: Int = 0,
    var showHome: Boolean = true,
    val videos: MutableList<SniffedMedia> = mutableListOf(),
    val subs: MutableList<SniffedMedia> = mutableListOf()
)

data class HistoryEntry(
    val url: String,
    var title: String,
    var timestamp: Long
)

data class SuggestedExtension(
    val id: String,
    val name: String,
    val xpiUrl: String
)

class MainActivity : AppCompatActivity() {

    private val pairingPageUrl = "https://volpefelpata.github.io/FoxCast/"
    private val historyPrefsName = "foxcast_history_prefs"
    private val historyKey = "history_json"
    private val maxHistoryItems = 50
    private val crashPrefsName = "foxcast_crash_prefs"
    private val crashKey = "last_crash_log"

    private lateinit var geckoView: GeckoView
    private lateinit var runtime: GeckoRuntime
    private lateinit var server: LocalCastServer
    private lateinit var btnSniffed: Button
    private lateinit var btnTabs: Button
    private lateinit var btnMenu: Button
    private lateinit var urlInput: EditText
    private lateinit var refreshBadge: TextView

    private lateinit var homeHistoryContainer: LinearLayout
    private lateinit var homeHistoryList: LinearLayout
    private val historyItems = mutableListOf<HistoryEntry>()

    private lateinit var miniBarContainer: LinearLayout
    private lateinit var miniSeekBar: SeekBar
    private lateinit var miniTimeText: TextView
    private lateinit var miniPlayPauseBtn: Button

    private lateinit var remoteOverlay: LinearLayout
    private lateinit var remoteTvBadge: TextView
    private lateinit var remoteStatusText: TextView
    private lateinit var remoteSeekBar: SeekBar
    private lateinit var remoteCurTime: TextView
    private lateinit var remoteDurTime: TextView
    private lateinit var remotePlayPauseBtn: Button

    private var isRemoteOpen = false
    private var isUserSeeking = false
    private var currentActiveCode: String = ""

    private val uiHandler = Handler(Looper.getMainLooper())
    private val statusPollRunnable = object : Runnable {
        override fun run() {
            updateRemotePlaybackUi()
            uiHandler.postDelayed(this, 750)
        }
    }

    private var localServerUrl: String = ""
    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private val thumbCache = LruCache<String, Bitmap>(20)

    private val suggestedExtensions = listOf(
        SuggestedExtension(
            id = "uBlock0@raymondhill.net",
            name = "uBlock Origin",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
        ),
        SuggestedExtension(
            id = "addon@darkreader.org",
            name = "Dark Reader",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/latest.xpi"
        )
    )

    private var pullStartX = 0f
    private var pullStartY = 0f
    private var pullTracking = false
    private var refreshArmed = false
    private val geckoLocation = IntArray(2)

    private fun activeTab(): BrowserTab = tabs[activeTabIndex]

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (isRemoteOpen) {
                closeRemoteScreen()
            } else if (tabs.isNotEmpty() && !activeTab().showHome && activeTab().canGoBack) {
                activeTab().session.goBack()
            } else if (tabs.isNotEmpty() && !activeTab().showHome) {
                showHomeForActiveTab()
            }
        }
    }

    private val pickSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            Thread {
                val vtt = SubtitleHelper.loadAsVttFromUri(this, uri)
                runOnUiThread {
                    if (vtt != null) {
                        server.sendLocalVttSubtitle(vtt)
                        Toast.makeText(this, "Sottotitolo inviato alla TV!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Nessun file .srt/.vtt valido trovato.", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashCatcher()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        onBackPressedDispatcher.addCallback(this, backCallback)

        geckoView = findViewById(R.id.geckoView)
        urlInput = findViewById(R.id.urlInput)
        btnSniffed = findViewById(R.id.btnSniffed)
        val ipBanner = findViewById<TextView>(R.id.ipBanner)

        val receiverHtml = assets.open("receiver.html").bufferedReader().use { it.readText() }
        server = LocalCastServer(8080, receiverHtml)
        try {
            server.start()
            CastService.server = server
            androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, CastService::class.java))
            val ip = getLocalIpAddress() ?: "IP-non-trovato"
            localServerUrl = "http://$ip:8080"
            ipBanner.text = "Apri sulla TV: $pairingPageUrl"
        } catch (e: Exception) {
            ipBanner.text = "Errore server: ${e.message}"
        }

        val runtimeSettings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .build()
        runtime = GeckoRuntime.create(this, runtimeSettings)

        loadHistory()

        setupTopBarButtons()
        setupHomeHistoryView()
        setupMiniBarAndRemoteOverlay()
        setupRefreshBadge()
        installSnifferExtension()
        setupExtensionPromptDelegate()
        setupUiControls()
        playlistManager.refreshAll()
        requestBatteryExemption()
        val savedCode = getSharedPreferences("foxcast_pair", Context.MODE_PRIVATE).getString("code", "").orEmpty()
        if (savedCode.isNotBlank()) {
            currentActiveCode = savedCode
            server.selectActiveDevice(savedCode)
        }

        openNewTab(null)
        uiHandler.post(statusPollRunnable)
        showLastCrashIfPresent()
    }

    private fun installCrashCatcher() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val text = "Thread: ${thread.name}\n${sw.toString().take(3500)}"
                getSharedPreferences(crashPrefsName, Context.MODE_PRIVATE)
                    .edit()
                    .putString(crashKey, text)
                    .commit()
            } catch (_: Exception) {}
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun showLastCrashIfPresent() {
        val prefs = getSharedPreferences(crashPrefsName, Context.MODE_PRIVATE)
        val log = prefs.getString(crashKey, null) ?: return
        prefs.edit().remove(crashKey).apply()

        val tv = TextView(this).apply {
            text = log
            textSize = 11f
            setPadding(32, 24, 32, 24)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tv) }

        AlertDialog.Builder(this)
            .setTitle("Ultimo crash rilevato")
            .setView(scroll)
            .setPositiveButton("Copia") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("FoxCast Crash", log))
                Toast.makeText(this, "Errore copiato!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun loadHistory() {
        historyItems.clear()
        val prefs = getSharedPreferences(historyPrefsName, Context.MODE_PRIVATE)
        val raw = prefs.getString(historyKey, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val url = obj.optString("url", "")
                if (url.isNotBlank()) {
                    historyItems.add(
                        HistoryEntry(
                            url = url,
                            title = obj.optString("title", url),
                            timestamp = obj.optLong("timestamp", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveHistory() {
        val arr = JSONArray()
        historyItems.take(maxHistoryItems).forEach { entry ->
            arr.put(
                JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("timestamp", entry.timestamp)
            )
        }
        getSharedPreferences(historyPrefsName, Context.MODE_PRIVATE)
            .edit()
            .putString(historyKey, arr.toString())
            .apply()
    }

    private fun recordHistoryVisit(url: String, title: String? = null) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return
        }
        val existingIdx = historyItems.indexOfFirst { it.url == url }
        val resolvedTitle = when {
            !title.isNullOrBlank() -> title
            existingIdx != -1 -> historyItems[existingIdx].title
            else -> url.removePrefix("https://").removePrefix("http://").take(48)
        }
        if (existingIdx != -1) {
            historyItems.removeAt(existingIdx)
        }
        historyItems.add(0, HistoryEntry(url = url, title = resolvedTitle, timestamp = System.currentTimeMillis()))
        if (historyItems.size > maxHistoryItems) {
            historyItems.subList(maxHistoryItems, historyItems.size).clear()
        }
        saveHistory()
        if (tabs.isNotEmpty() && activeTab().showHome) {
            renderHomeHistory()
        }
    }

    private fun clearHistory() {
        historyItems.clear()
        saveHistory()
        renderHomeHistory()
        Toast.makeText(this, "Cronologia svuotata.", Toast.LENGTH_SHORT).show()
    }

    private fun setupHomeHistoryView() {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val roundBg = { colorHex: String, radiusDp: Int ->
            GradientDrawable().apply {
                setColor(Color.parseColor(colorHex))
                cornerRadius = dp(radiusDp).toFloat()
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val titleTv = TextView(this).apply {
            text = "Ultimi siti visitati"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F59E0B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnGoogle = Button(this).apply {
            text = "Google"
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.WHITE)
            background = roundBg("#1F2937", 8)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { navigateActiveTab("https://www.google.com") }
        }

        val btnClear = Button(this).apply {
            text = "Svuota"
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(Color.parseColor("#FCA5A5"))
            background = roundBg("#3B1C1C", 8)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                if (historyItems.isNotEmpty()) clearHistory()
            }
        }

        headerRow.addView(titleTv)
        headerRow.addView(btnGoogle)
        headerRow.addView(btnClear)

        homeHistoryList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(homeHistoryList)
        }

        homeHistoryContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F19"))
            setPadding(dp(16), dp(16), dp(16), dp(12))
            visibility = View.GONE
            addView(headerRow)
            addView(scrollView)
        }

        val geckoParent = geckoView.parent as? LinearLayout
        if (geckoParent != null) {
            val idx = geckoParent.indexOfChild(geckoView).coerceAtLeast(0)
            val lp = geckoView.layoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            geckoParent.addView(homeHistoryContainer, idx, lp)
        } else {
            addContentView(
                homeHistoryContainer,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

        renderHomeHistory()
    }

    private fun renderHomeHistory() {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        homeHistoryList.removeAllViews()

        if (historyItems.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Nessun sito visitato ancora.\nScrivi un indirizzo in alto oppure tocca \"Google\"."
                textSize = 14f
                setTextColor(Color.parseColor("#9CA3AF"))
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(48), dp(16), dp(48))
            }
            homeHistoryList.addView(emptyTv)
            return
        }

        historyItems.forEach { entry ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#141A26"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.parseColor("#243044"))
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener { navigateActiveTab(entry.url) }
            }

            val titleTv = TextView(this).apply {
                text = entry.title.ifBlank { entry.url }
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
            }

            val urlTv = TextView(this).apply {
                text = entry.url
                textSize = 12f
                setTextColor(Color.parseColor("#93C5FD"))
                maxLines = 1
                setPadding(0, dp(2), 0, 0)
            }

            card.addView(titleTv)
            card.addView(urlTv)
            homeHistoryList.addView(card)
        }
    }

    private fun showHomeForActiveTab() {
        setTopBarsVisible(true)
        if (tabs.isEmpty()) return
        val tab = activeTab()
        tab.showHome = true
        tab.title = "Cronologia"
        geckoView.visibility = View.GONE
        homeHistoryContainer.visibility = View.VISIBLE
        renderHomeHistory()
        if (!urlInput.hasFocus()) urlInput.setText("")
        updateBackEnabled()
    }

    private fun showBrowserForActiveTab() {
        if (tabs.isEmpty()) return
        activeTab().showHome = false
        homeHistoryContainer.visibility = View.GONE
        geckoView.visibility = View.VISIBLE
        updateBackEnabled()
    }

    private fun showHistoryDialog() {
        if (historyItems.isEmpty()) {
            Toast.makeText(this, "Cronologia vuota.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = historyItems.map { entry ->
            val t = if (entry.title.length > 36) entry.title.take(33) + "..." else entry.title
            val u = if (entry.url.length > 48) entry.url.take(45) + "..." else entry.url
            "$t\n$u"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Cronologia")
            .setItems(labels) { _, idx -> navigateActiveTab(historyItems[idx].url) }
            .setNeutralButton("Svuota") { _, _ -> clearHistory() }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun navigateActiveTab(rawUrl: String) {
        if (tabs.isEmpty()) return
        val target = resolveUrlOrSearch(rawUrl)
        val tab = activeTab()
        tab.videos.clear()
        tab.subs.clear()
        tab.url = target
        btnSniffed.text = "Video (0)"
        urlInput.clearFocus()
        urlInput.setText(target)
        showBrowserForActiveTab()
        tab.session.loadUri(target)
    }

    private fun updateBackEnabled() {
        backCallback.isEnabled = isRemoteOpen || (tabs.isNotEmpty() && !activeTab().showHome)
    }

    private fun openRemoteScreen() {
        isRemoteOpen = true
        remoteOverlay.visibility = View.VISIBLE
        remoteTvBadge.text = if (currentActiveCode.isNotBlank()) "TV #$currentActiveCode" else "FoxCast TV"
        updateRemotePlaybackUi()
        updateBackEnabled()
    }

    private fun closeRemoteScreen() {
        isRemoteOpen = false
        remoteOverlay.visibility = View.GONE
        updateRemotePlaybackUi()
        updateBackEnabled()
    }

    private fun setupTopBarButtons() {
        val extBtn = findViewById<Button>(R.id.btnExt)
        extBtn.visibility = View.GONE
        val parent = extBtn.parent as? ViewGroup
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        fun flat(label: String, size: Float, onClick: (View) -> Unit) = Button(this).apply {
            text = label
            textSize = size
            setTextColor(Color.parseColor("#FBFBFE"))
            background = null
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener(onClick)
        }
        val btnNewTab = flat("+", 26f) { openNewTab(null) }
        btnTabs = flat("1", 12f) { showTabsDialog() }.apply {
            setBackgroundResource(R.drawable.bg_tabcount)
            minHeight = 0
            minimumHeight = 0
        }
        btnMenu = flat("⋮", 22f) { showOverflowMenu(it) }

        if (parent != null) {
            parent.addView(btnNewTab, LinearLayout.LayoutParams(dp(42), dp(44)))
            parent.addView(btnTabs, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
            parent.addView(btnMenu, LinearLayout.LayoutParams(dp(36), dp(44)))
        }
    }

    // ---- Barra che segue il dito ----
    private var topBarsShown = true
    private var topBarsAnimator: android.animation.ValueAnimator? = null
    private var barTracking = false
    private var barDragging = false
    private var barStartX = 0f
    private var barStartY = 0f
    private var barLastY = 0f
    private var barHidden = 0f // pixel di barra usciti dallo schermo

    /** Posizione a riposo: la pagina viene ridimensionata solo qui. */
    private fun setTopBarsVisible(visible: Boolean) {
        val bars = findViewById<View>(R.id.topBars)
        if (bars.height == 0) return
        topBarsShown = visible
        val params = bars.layoutParams as ViewGroup.MarginLayoutParams
        params.topMargin = if (visible) 0 else -bars.height
        bars.layoutParams = params
        bars.translationY = 0f
        geckoView.translationY = 0f
    }

    /** Durante il gesto si usa la pagina a tutta altezza e si spostano insieme barra e pagina. */
    private fun moveBars(hidden: Float) {
        val bars = findViewById<View>(R.id.topBars)
        barHidden = hidden.coerceIn(0f, bars.height.toFloat())
        bars.translationY = bars.height - barHidden
        geckoView.translationY = bars.height - barHidden
    }

    private fun trackTopBars(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                topBarsAnimator?.end()
                geckoView.getLocationOnScreen(geckoLocation)
                barTracking = !isRemoteOpen && tabs.isNotEmpty() && !activeTab().showHome &&
                    ev.rawY >= geckoLocation[1] && ev.rawY <= geckoLocation[1] + geckoView.height
                barDragging = false
                barStartX = ev.rawX
                barStartY = ev.rawY
                barLastY = ev.rawY
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (barDragging) settleBars()
                barTracking = false
                barDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!barTracking) return
                val step = barLastY - ev.rawY // positivo = dito verso l'alto
                if (!barDragging) {
                    val dy = abs(ev.rawY - barStartY)
                    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                    // Il margine lascia al motore il tempo di riconoscere lo scorrimento (non un tocco)
                    val vertical = dy > slop * 2 && dy > abs(ev.rawX - barStartX) * 1.5f
                    val useful = if (topBarsShown) step > 0 else step < 0
                    barLastY = ev.rawY
                    if (!vertical || !useful) return
                    val height = findViewById<View>(R.id.topBars).height
                    val start = if (topBarsShown) 0f else height.toFloat()
                    setTopBarsVisible(false)
                    moveBars(start)
                    barDragging = true
                    return
                }
                barLastY = ev.rawY
                moveBars(barHidden + step)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (barDragging) settleBars()
                barTracking = false
                barDragging = false
            }
        }
    }

    /** Al rilascio la barra si aggancia alla posizione piu' vicina. */
    private fun settleBars() {
        val height = findViewById<View>(R.id.topBars).height.toFloat()
        val show = barHidden < height / 2
        topBarsAnimator = android.animation.ValueAnimator.ofFloat(barHidden, if (show) 0f else height).apply {
            duration = 150
            addUpdateListener { moveBars(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = setTopBarsVisible(show)
            })
            start()
        }
    }

    private fun setupMiniBarAndRemoteOverlay() {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val roundBg = { colorHex: String, radiusDp: Int ->
            GradientDrawable().apply {
                setColor(Color.parseColor(colorHex))
                cornerRadius = dp(radiusDp).toFloat()
            }
        }

        val oldPlayPause = findViewById<Button>(R.id.btnPlayPause)
        val oldBack10 = findViewById<Button>(R.id.btnBack10)
        val oldFwd10 = findViewById<Button>(R.id.btnFwd10)
        val oldAudio = findViewById<Button>(R.id.btnAudio)
        val oldSub = findViewById<Button>(R.id.btnSub)

        oldPlayPause.visibility = View.GONE
        oldBack10.visibility = View.GONE
        oldFwd10.visibility = View.GONE
        oldAudio.visibility = View.GONE
        oldSub.visibility = View.GONE

        val oldRow = oldPlayPause.parent as? ViewGroup
        if (oldRow != null) {
            var anyVisible = false
            for (i in 0 until oldRow.childCount) {
                if (oldRow.getChildAt(i).visibility == View.VISIBLE) {
                    anyVisible = true
                    break
                }
            }
            if (!anyVisible) oldRow.visibility = View.GONE
        }

        miniTimeText = TextView(this).apply {
            text = "00:00 / 00:00"
            textSize = 11f
            setTextColor(Color.parseColor("#E5E7EB"))
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { openRemoteScreen() }
        }

        miniSeekBar = SeekBar(this).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) { isUserSeeking = true }
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) miniTimeText.text = "${formatTime(progress.toDouble())} / ${formatTime(server.duration)}"
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    if (sb != null && server.duration > 0) server.sendSeekTo(sb.progress.toDouble())
                }
            })
        }

        val miniTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(miniSeekBar)
            addView(miniTimeText)
        }

        val makeMiniBtn = { label: String, colorHex: String, onClick: () -> Unit ->
            Button(this).apply {
                text = label
                textSize = 12f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setTextColor(Color.WHITE)
                background = roundBg(colorHex, 8)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener { onClick() }
            }
        }

        val miniRewBtn = makeMiniBtn("-10s", "#1F2937") { server.sendSeek(-10) }
        miniPlayPauseBtn = makeMiniBtn("▶ Play", "#D97706") {
            server.sendTogglePlayPause()
            updateRemotePlaybackUi()
        }
        val miniFwdBtn = makeMiniBtn("+10s", "#1F2937") { server.sendSeek(10) }
        val miniStopBtn = makeMiniBtn("■ Stop", "#7F1D1D") {
            server.sendStop()
            closeRemoteScreen()
            Toast.makeText(this, "Video fermato sulla TV.", Toast.LENGTH_SHORT).show()
        }
        val miniExpandBtn = makeMiniBtn("▲ Controlli", "#374151") { openRemoteScreen() }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }

        val miniBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            addView(miniRewBtn)
            addView(miniPlayPauseBtn)
            addView(miniFwdBtn)
            addView(miniStopBtn)
            addView(miniExpandBtn)
        }

        miniBarContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(8), dp(6), dp(8), dp(8))
            visibility = View.GONE
            addView(miniTopRow)
            addView(miniBtnRow)
        }

        val geckoParent = geckoView.parent as? LinearLayout
        if (geckoParent != null) {
            geckoParent.addView(
                miniBarContainer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        } else {
            addContentView(
                miniBarContainer,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            )
        }

        val topRemoteBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(24))
        }

        val btnBackToBrowser = Button(this).apply {
            text = "← Browser"
            setTextColor(Color.WHITE)
            background = roundBg("#1F2937", 10)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { closeRemoteScreen() }
        }

        remoteTvBadge = TextView(this).apply {
            text = "FoxCast TV"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F59E0B"))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        topRemoteBar.addView(btnBackToBrowser)
        topRemoteBar.addView(remoteTvBadge)

        remoteStatusText = TextView(this).apply {
            text = "In riproduzione sulla TV"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }

        val remoteHintText = TextView(this).apply {
            text = "Scorri indietro o tocca \"Browser\" per continuare a navigare"
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(32))
        }

        remoteSeekBar = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(sb: SeekBar?) { isUserSeeking = true }
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) remoteCurTime.text = formatTime(progress.toDouble())
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    if (sb != null && server.duration > 0) server.sendSeekTo(sb.progress.toDouble())
                }
            })
        }

        remoteCurTime = TextView(this).apply {
            text = "00:00"
            textSize = 13f
            setTextColor(Color.parseColor("#E5E7EB"))
        }
        remoteDurTime = TextView(this).apply {
            text = "00:00"
            textSize = 13f
            setTextColor(Color.parseColor("#E5E7EB"))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val remoteTimeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(28))
            addView(remoteCurTime)
            addView(remoteDurTime)
        }

        val makeBigBtn = { label: String, colorHex: String, weight: Float, onClick: () -> Unit ->
            Button(this).apply {
                text = label
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = roundBg(colorHex, 14)
                setPadding(dp(12), dp(16), dp(12), dp(16))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
                setOnClickListener { onClick() }
            }
        }

        val bigRew = makeBigBtn("↺ -10s", "#1F2937", 1f) { server.sendSeek(-10) }
        remotePlayPauseBtn = makeBigBtn("⏸ Pausa", "#F59E0B", 1.3f) {
            server.sendTogglePlayPause()
            updateRemotePlaybackUi()
        }.apply { setTextColor(Color.parseColor("#111827")) }
        val bigFwd = makeBigBtn("↻ +10s", "#1F2937", 1f) { server.sendSeek(10) }

        val mainTransportRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(22))
            addView(bigRew)
            addView(remotePlayPauseBtn)
            addView(bigFwd)
        }

        val btnRemoteAudio = makeBigBtn("🔊 Audio", "#1E293B", 1f) { showAudioDialog() }
        val btnRemoteSub = makeBigBtn("💬 Sottotitoli", "#1E293B", 1f) { showSubtitlesDialog() }

        val btnRemoteStyle = makeBigBtn("Aa Stile sub", "#1E293B", 1f) { showSubStyleDialog() }

        val tracksRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(16))
            addView(btnRemoteAudio)
            addView(btnRemoteSub)
            addView(btnRemoteStyle)
        }

        val btnRemoteStop = Button(this).apply {
            text = "■ Stop video"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FEE2E2"))
            background = roundBg("#991B1B", 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
                topMargin = dp(8)
            }
            setOnClickListener {
                server.sendStop()
                closeRemoteScreen()
                Toast.makeText(this@MainActivity, "Video fermato sulla TV.", Toast.LENGTH_SHORT).show()
            }
        }

        val centerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(remoteStatusText)
            addView(remoteHintText)
            addView(remoteSeekBar)
            addView(remoteTimeRow)
            addView(mainTransportRow)
            addView(tracksRow)
            addView(btnRemoteStop)
        }

        remoteOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F19"))
            setPadding(dp(20), dp(24), dp(20), dp(24))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            addView(topRemoteBar)
            addView(centerBox)
        }

        addContentView(
            remoteOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    private fun updateRemotePlaybackUi() {
        val paused = server.isPaused
        val stopped = server.isStopped
        val dur = server.duration
        val cur = server.currentTime

        miniBarContainer.visibility = if (stopped || isRemoteOpen) View.GONE else View.VISIBLE

        val playLabel = if (paused || stopped) "▶ Play" else "⏸ Pausa"
        miniPlayPauseBtn.text = playLabel
        remotePlayPauseBtn.text = playLabel
        remoteStatusText.text = when {
            stopped -> "Nessun video attivo"
            paused -> "Video in pausa"
            else -> "In riproduzione sulla TV"
        }

        if (!isUserSeeking) {
            if (stopped || dur <= 0.0) {
                miniSeekBar.isEnabled = false
                miniSeekBar.max = 100
                miniSeekBar.progress = 0
                miniTimeText.text = if (stopped) "00:00 / 00:00" else "${formatTime(cur)} / --:--"

                remoteSeekBar.isEnabled = false
                remoteSeekBar.max = 100
                remoteSeekBar.progress = 0
                remoteCurTime.text = formatTime(cur)
                remoteDurTime.text = if (stopped) "00:00" else "--:--"
            } else {
                val durSec = dur.toInt().coerceAtLeast(1)
                val curSec = cur.toInt().coerceIn(0, durSec)

                miniSeekBar.isEnabled = true
                miniSeekBar.max = durSec
                miniSeekBar.progress = curSec
                miniTimeText.text = "${formatTime(cur)} / ${formatTime(dur)}"

                remoteSeekBar.isEnabled = true
                remoteSeekBar.max = durSec
                remoteSeekBar.progress = curSec
                remoteCurTime.text = formatTime(cur)
                remoteDurTime.text = formatTime(dur)
            }
        }
    }

    private fun formatTime(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0) return "00:00"
        val total = seconds.toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Nuova scheda")
        popup.menu.add(0, 2, 1, "Cronologia")
        popup.menu.add(0, 3, 2, "Aggiorna pagina")
        popup.menu.add(0, 4, 3, "Estensioni")
        popup.menu.add(0, 5, 4, "Svuota video trovati")
        if (!server.isStopped) popup.menu.add(0, 6, 5, "Apri telecomando TV")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> openNewTab(null)
                2 -> showHistoryDialog()
                3 -> if (tabs.isNotEmpty() && !activeTab().showHome) activeTab().session.reload()
                4 -> showExtensionsManagerDialog()
                5 -> if (tabs.isNotEmpty()) {
                    val tab = activeTab()
                    tab.videos.clear()
                    tab.subs.clear()
                    btnSniffed.text = "Video (0)"
                    Toast.makeText(this, "Lista svuotata.", Toast.LENGTH_SHORT).show()
                }
                6 -> openRemoteScreen()
            }
            true
        }
        popup.show()
    }

    private fun setupRefreshBadge() {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        refreshBadge = TextView(this).apply {
            text = "↓ Rilascia per aggiornare"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(16), dp(8), dp(16), dp(8))
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111827"))
                cornerRadius = dp(20).toFloat()
            }
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(80) }
        addContentView(refreshBadge, lp)
    }

    private fun openNewTab(initialUrl: String?, openImmediately: Boolean = true): GeckoSession {
        val newSession = GeckoSession()
        val startHome = initialUrl.isNullOrBlank()
        val tab = BrowserTab(
            session = newSession,
            title = if (startHome) "Cronologia" else "Nuova scheda",
            url = initialUrl ?: "",
            showHome = startHome
        )

        newSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val childSession = openNewTab(uri, openImmediately = false)
                return GeckoResult.fromValue(childSession)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                runOnUiThread {
                    if (!url.isNullOrBlank() && url != "about:blank") {
                        tab.url = url
                        tab.showHome = false
                        recordHistoryVisit(url)
                    }
                    tab.videos.clear()
                    tab.subs.clear()
                    if (tabs.getOrNull(activeTabIndex) === tab) {
                        btnSniffed.text = "Video (0)"
                        if (!tab.showHome) {
                            showBrowserForActiveTab()
                            if (!urlInput.hasFocus()) urlInput.setText(tab.url)
                        }
                    }
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                runOnUiThread {
                    tab.canGoBack = canGoBack
                    if (tabs.getOrNull(activeTabIndex) === tab) updateBackEnabled()
                }
            }
        }

        newSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                runOnUiThread {
                    if (!title.isNullOrBlank() && !tab.showHome) {
                        tab.title = title
                        if (tab.url.isNotBlank()) recordHistoryVisit(tab.url, title)
                    }
                }
            }
        }

        newSession.promptDelegate = SelectPrompt(this)
        newSession.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                tab.scrollY = scrollY
            }
        }

        newSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                runOnUiThread {
                    if (tabs.getOrNull(activeTabIndex) === tab) refreshBadge.visibility = View.GONE
                }
            }
        }

        if (openImmediately) {
            newSession.open(runtime)
        }
        tabs.add(tab)
        switchToTab(tabs.lastIndex, attachSession = openImmediately)
        if (openImmediately && !startHome && initialUrl != null) {
            newSession.loadUri(initialUrl)
        }
        return newSession
    }

    private fun switchToTab(index: Int, attachSession: Boolean = true) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val tab = tabs[index]
        setTopBarsVisible(true)
        geckoView.releaseSession()
        if (attachSession) {
            geckoView.setSession(tab.session)
        }
        btnSniffed.text = "Video (${tab.videos.size})"
        btnTabs.text = "${tabs.size}"
        if (tab.showHome) {
            showHomeForActiveTab()
        } else {
            showBrowserForActiveTab()
            if (!urlInput.hasFocus()) urlInput.setText(tab.url)
        }
        updateBackEnabled()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        if (tabs.size == 1) {
            val only = tabs[0]
            only.videos.clear()
            only.subs.clear()
            only.url = ""
            btnSniffed.text = "Video (0)"
            showHomeForActiveTab()
            return
        }
        val removed = tabs.removeAt(index)
        if (activeTabIndex == index) {
            switchToTab((index - 1).coerceAtLeast(0))
        } else if (index < activeTabIndex) {
            activeTabIndex--
            btnTabs.text = "${tabs.size}"
        } else {
            btnTabs.text = "${tabs.size}"
        }
        removed.session.close()
    }

    private fun showTabsDialog() {
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val dialog = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1C1B22"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        root.addView(TextView(this).apply {
            text = "Schede aperte (${tabs.size})"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(dp(4), 0, 0, dp(12))
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabs.forEachIndexed { i, tab ->
            val card = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(6), dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor("#2F2E36"))
                    cornerRadius = dp(12).toFloat()
                    if (i == activeTabIndex) setStroke(dp(2), Color.parseColor("#F59E0B"))
                }
                setOnClickListener {
                    dialog.dismiss()
                    switchToTab(i)
                }
            }
            card.addView(TextView(this).apply {
                text = tab.title + "\n" + if (tab.showHome) "Pagina iniziale" else tab.url
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 3
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(Button(this).apply {
                text = "✕"
                background = null
                setTextColor(Color.WHITE)
                setOnClickListener {
                    dialog.dismiss()
                    closeTab(i)
                    showTabsDialog()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        root.addView(android.widget.ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "+ Nuova scheda"
            setOnClickListener {
                dialog.dismiss()
                openNewTab(null)
            }
        })
        dialog.setContentView(root)
        dialog.show()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        trackTopBars(ev)
        if (!isRemoteOpen && tabs.isNotEmpty() && !activeTab().showHome) {
            val dp = { v: Int -> v * resources.displayMetrics.density }
            val threshold = dp(105)

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    geckoView.getLocationOnScreen(geckoLocation)
                    val insideGecko = ev.rawY >= geckoLocation[1] &&
                        ev.rawY <= geckoLocation[1] + geckoView.height
                    if (insideGecko && activeTab().scrollY <= 5) {
                        pullStartX = ev.rawX
                        pullStartY = ev.rawY
                        pullTracking = true
                        refreshArmed = false
                    } else {
                        pullTracking = false
                        refreshArmed = false
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pullTracking && activeTab().scrollY <= 5) {
                        val deltaY = ev.rawY - pullStartY
                        val deltaX = abs(ev.rawX - pullStartX)
                        if (deltaY > threshold && deltaX < deltaY * 0.35f) {
                            if (!refreshArmed) {
                                refreshArmed = true
                                refreshBadge.text = "↓ Rilascia per aggiornare"
                                refreshBadge.visibility = View.VISIBLE
                            }
                        } else if ((deltaY < threshold * 0.5f || deltaX >= deltaY * 0.35f) && refreshArmed) {
                            refreshArmed = false
                            refreshBadge.visibility = View.GONE
                        }
                    } else if (activeTab().scrollY > 5) {
                        pullTracking = false
                        if (refreshArmed) {
                            refreshArmed = false
                            refreshBadge.visibility = View.GONE
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pullTracking && refreshArmed && ev.actionMasked == MotionEvent.ACTION_UP) {
                        refreshBadge.text = "↻ Aggiornamento..."
                        activeTab().session.reload()
                        refreshBadge.postDelayed({
                            if (refreshBadge.text == "↻ Aggiornamento...") refreshBadge.visibility = View.GONE
                        }, 1800)
                    } else if (refreshArmed) {
                        refreshBadge.visibility = View.GONE
                    }
                    pullTracking = false
                    refreshArmed = false
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun installSnifferExtension() {
        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/sniffer/", "sniffer@foxcast.app")
            .accept(
                { ext ->
                    ext?.setMessageDelegate(object : WebExtension.MessageDelegate {
                        override fun onMessage(
                            nativeApp: String,
                            message: Any,
                            sender: WebExtension.MessageSender
                        ): GeckoResult<Any>? {
                            val json = message as? JSONObject ?: return null
                            val media = SniffedMedia(
                                kind = json.optString("kind", "video"),
                                url = json.optString("url"),
                                referer = json.optString("referer"),
                                userAgent = json.optString("userAgent"),
                                cookie = json.optString("cookie"),
                                thumb = json.optString("thumb"),
                                format = json.optString("format")
                            )
                            if (media.url.isNotBlank()) {
                                runOnUiThread {
                                    if (tabs.isEmpty()) return@runOnUiThread
                                    val tab = activeTab()
                                    if (media.kind == "subtitle") {
                                        if (tab.subs.none { it.url == media.url }) tab.subs.add(0, media)
                                    } else {
                                        if (tab.videos.none { it.url == media.url }) {
                                            tab.videos.add(0, media)
                                            btnSniffed.text = "Video (${tab.videos.size})"
                                        }
                                    }
                                }
                            }
                            return null
                        }
                    }, "foxcast")
                },
                { e ->
                    runOnUiThread {
                        Toast.makeText(this, "Errore sniffer: ${e?.message}", Toast.LENGTH_LONG).show()
                    }
                }
            )
    }

    private fun setupExtensionPromptDelegate() {
        runtime.webExtensionController.setPromptDelegate(object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>,
                dataCollectionPermissions: Array<String>
            ): GeckoResult<WebExtension.PermissionPromptResponse>? {
                return GeckoResult.fromValue(
                    WebExtension.PermissionPromptResponse(true, false, false)
                )
            }
        })
    }

    private fun resolveUrlOrSearch(raw: String): String {
        val input = raw.trim()
        if (input.startsWith("http://", ignoreCase = true) || input.startsWith("https://", ignoreCase = true)) {
            return input
        }
        val isLocal = Regex("""^(localhost|\d{1,3}(\.\d{1,3}){3})(:\d+)?(/.*)?$""", RegexOption.IGNORE_CASE)
            .matches(input)
        if (isLocal) return "http://$input"
        val looksLikeDomain = !input.contains(" ") &&
            Regex("""^([a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}(:\d+)?(/.*)?$""").matches(input)
        if (looksLikeDomain) return "https://$input"
        return "https://www.google.com/search?q=${URLEncoder.encode(input, "UTF-8")}"
    }

    private val playlistManager by lazy {
        PlaylistManager(this) { media ->
            if (currentActiveCode.isBlank()) {
                Toast.makeText(this, "Prima tocca Connetti TV e inserisci il codice", Toast.LENGTH_LONG).show()
                return@PlaylistManager
            }
            server.castVideo(media)
            openRemoteScreen()
            Toast.makeText(this, "Canale inviato alla TV!", Toast.LENGTH_SHORT).show()
        }
    }

    /** Senza esenzione Android limita la rete a schermo spento e il flusso si blocca. */
    @android.annotation.SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun showSubStyleDialog() {
        fun opts(vararg p: Pair<String, String>) = p.toList()
        val menu = listOf(
            Triple("Carattere", "font", opts("Sans" to "sans", "Serif" to "serif", "Monospazio" to "mono", "Arrotondato" to "round", "Condensato" to "narrow")),
            Triple("Stile", "weight", opts("Normale" to "normal", "Grassetto" to "bold", "Corsivo" to "italic", "Grassetto corsivo" to "bolditalic")),
            Triple("Grandezza", "size", opts("70%" to "70", "85%" to "85", "100%" to "100", "125%" to "125", "150%" to "150", "200%" to "200")),
            Triple("Colore testo", "color", opts("Bianco" to "255,255,255", "Giallo" to "255,230,0", "Ciano" to "0,230,255", "Verde" to "90,255,120")),
            Triple("Opacità testo", "textAlpha", opts("100%" to "1", "75%" to "0.75", "50%" to "0.5")),
            Triple("Colore sfondo", "bg", opts("Nero" to "0,0,0", "Grigio" to "70,70,70", "Blu" to "10,30,90", "Bianco" to "255,255,255")),
            Triple("Opacità sfondo", "bgAlpha", opts("Nessuno" to "0", "25%" to "0.25", "50%" to "0.5", "75%" to "0.75", "100%" to "1")),
            Triple("Bordo testo", "edge", opts("Nessuno" to "none", "Contorno" to "outline", "Ombra" to "shadow")),
            Triple("Posizione", "pos", opts("Basso" to "8%", "Medio" to "22%", "Alto" to "75%"))
        )
        val labels = (menu.map { it.first } + "Ripristina predefiniti").toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Stile sottotitoli")
            .setItems(labels) { _, i ->
                if (i == menu.size) {
                    server.sendSubStyle("reset", "")
                } else {
                    val (title, key, values) = menu[i]
                    android.app.AlertDialog.Builder(this)
                        .setTitle(title)
                        .setItems(values.map { it.first }.toTypedArray()) { _, j ->
                            server.sendSubStyle(key, values[j].second)
                            showSubStyleDialog()
                        }
                        .show()
                }
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    /** Su YouTube si invia il link della pagina: lo riproduce il player ufficiale sul ricevitore. */
    private fun castYouTubeIfOpen(): Boolean {
        if (tabs.isEmpty() || activeTab().showHome) return false
        val url = activeTab().url
        val youTube = Regex("""^https?://((www|m|music)\.)?(youtube\.com/(watch\?(.*&)?v=|shorts/|live/|embed/)|youtu\.be/)[\w-]{11}""")
        if (!youTube.containsMatchIn(url)) return false
        if (currentActiveCode.isBlank()) {
            Toast.makeText(this, "Prima tocca Connetti TV e inserisci il codice", Toast.LENGTH_LONG).show()
            return true
        }
        server.castVideo(SniffedMedia(kind = "video", url = url, referer = "", userAgent = "", format = "youtube"))
        openRemoteScreen()
        Toast.makeText(this, "Video YouTube inviato!", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun setupUiControls() {
        findViewById<Button>(R.id.btnPlaylists).setOnClickListener { playlistManager.show() }

        val navigate = {
            val raw = urlInput.text.toString().trim()
            if (raw.isNotEmpty() && tabs.isNotEmpty()) navigateActiveTab(raw)
        }

        findViewById<Button>(R.id.btnGo).setOnClickListener { navigate() }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                navigate()
                true
            } else false
        }

        findViewById<Button>(R.id.btnBack).setOnClickListener {
            if (tabs.isNotEmpty()) {
                if (!activeTab().showHome && activeTab().canGoBack) activeTab().session.goBack()
                else showHomeForActiveTab()
            }
        }

        findViewById<Button>(R.id.btnSniffed).setOnClickListener {
            if (!castYouTubeIfOpen()) showSniffedVideosDialog()
        }
        findViewById<Button>(R.id.btnPairTv).setOnClickListener { showPairTvDialog() }
    }

    private fun showPairTvDialog() {
        if (localServerUrl.isBlank()) {
            Toast.makeText(this, "Server locale non attivo.", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Es. 4829"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("Connetti TV")
            .setMessage("Apri sulla TV:\n$pairingPageUrl\ne inserisci il codice a 4 cifre.")
            .setView(input)
            .setPositiveButton("Collega") { _, _ ->
                val code = input.text.toString().trim()
                if (code.length < 4) {
                    Toast.makeText(this, "Inserisci il codice a 4 cifre.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Thread {
                    try {
                        val conn = URL("https://ntfy.sh/foxcast-pair-$code").openConnection() as HttpURLConnection
                        conn.requestMethod = "POST"
                        conn.doOutput = true
                        val deviceUrl = "$localServerUrl/?id=$code"
                        conn.outputStream.use { it.write(deviceUrl.toByteArray(Charsets.UTF_8)) }
                        val ok = conn.responseCode in 200..299
                        runOnUiThread {
                            if (ok) {
                                currentActiveCode = code
                                getSharedPreferences("foxcast_pair", Context.MODE_PRIVATE).edit().putString("code", code).apply()
                                server.selectActiveDevice(code)
                                findViewById<TextView>(R.id.ipBanner).text = "TV attiva: #$code"
                                remoteTvBadge.text = "TV #$code"
                                updateRemotePlaybackUi()
                            }
                            Toast.makeText(
                                this,
                                if (ok) "TV collegata!" else "Errore invio codice (${conn.responseCode})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, "Errore: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun showSniffedVideosDialog() {
        if (tabs.isEmpty()) return
        val tab = activeTab()
        if (tab.videos.isEmpty()) {
            Toast.makeText(this, "Nessun video trovato su questa pagina.", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val adapter = object : ArrayAdapter<SniffedMedia>(this, 0, tab.videos) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))

                    val img = ImageView(context).apply {
                        id = View.generateViewId()
                        layoutParams = LinearLayout.LayoutParams(dp(88), dp(50)).apply { marginEnd = dp(12) }
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(Color.parseColor("#1E2430"))
                    }
                    val txt = TextView(context).apply {
                        id = View.generateViewId()
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        textSize = 13f
                        maxLines = 2
                    }
                    addView(img)
                    addView(txt)
                    tag = Pair(img, txt)
                }

                val pair = row.tag as Pair<*, *>
                val imgView = pair.first as ImageView
                val txtView = pair.second as TextView
                val item = getItem(position)!!
                txtView.text = if (item.url.length > 70) item.url.take(67) + "..." else item.url
                imgView.setImageDrawable(null)
                imgView.tag = item.thumb

                if (item.thumb.isNotBlank()) {
                    val cached = thumbCache.get(item.thumb)
                    if (cached != null) {
                        imgView.setImageBitmap(cached)
                    } else {
                        Thread {
                            try {
                                val conn = URL(item.thumb).openConnection() as HttpURLConnection
                                conn.connectTimeout = 5000
                                conn.readTimeout = 5000
                                if (item.referer.isNotBlank()) conn.setRequestProperty("Referer", item.referer)
                                if (item.userAgent.isNotBlank()) conn.setRequestProperty("User-Agent", item.userAgent)
                                val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                                if (bmp != null) {
                                    thumbCache.put(item.thumb, bmp)
                                    runOnUiThread {
                                        if (imgView.tag == item.thumb) imgView.setImageBitmap(bmp)
                                    }
                                }
                            } catch (_: Exception) {}
                        }.start()
                    }
                }
                return row
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Invia video alla TV")
            .setAdapter(adapter) { _, idx ->
                val video = tab.videos.getOrNull(idx) ?: return@setAdapter
                try {
                    server.castVideo(video)
                    openRemoteScreen()
                    Toast.makeText(this, "Video inviato alla TV!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Errore invio: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Svuota lista") { _, _ ->
                tab.videos.clear()
                tab.subs.clear()
                btnSniffed.text = "Video (0)"
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun showAudioDialog() {
        val tracks = server.audioTracks
        if (tracks.isEmpty()) {
            Toast.makeText(this, "Nessuna traccia audio multipla rilevata.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = tracks.map { if (it.active) "✓ ${it.name}" else it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Traccia Audio")
            .setItems(labels) { _, idx ->
                server.selectAudioTrack(tracks[idx].index)
                Toast.makeText(this, "Audio: ${tracks[idx].name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun showSubtitlesDialog() {
        if (tabs.isEmpty()) return
        val tab = activeTab()
        val items = mutableListOf(
            "Carica da telefono (.srt / .vtt / .zip)",
            "Ritarda -0.5s (attuale: ${server.subOffsetSeconds}s)",
            "Anticipa +0.5s (attuale: ${server.subOffsetSeconds}s)",
            "Disattiva sottotitoli"
        )
        val actions = mutableListOf<() -> Unit>(
            { pickSubtitleLauncher.launch(arrayOf("*/*")) },
            { server.adjustSubOffset(-0.5) },
            { server.adjustSubOffset(0.5) },
            { server.clearSubtitle() }
        )

        server.hlsSubTracks.forEach { t ->
            items.add("[HLS] ${if (t.active) "✓ " else ""}${t.name}")
            actions.add { server.selectHlsSubtitle(t.index) }
        }

        tab.subs.forEach { s ->
            val short = if (s.url.length > 48) s.url.take(45) + "..." else s.url
            items.add("[SUB] $short")
            actions.add { server.sendSniffedSubtitle(s) }
        }

        AlertDialog.Builder(this)
            .setTitle("Sottotitoli")
            .setItems(items.toTypedArray()) { _, idx -> actions[idx]() }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun showExtensionsManagerDialog() {
        runtime.webExtensionController.list().accept(
            { installedList ->
                runOnUiThread {
                    val installed = installedList ?: emptyList()
                    val installedById = installed.associateBy { it.id }

                    val labels = mutableListOf<String>()
                    val actions = mutableListOf<() -> Unit>()

                    suggestedExtensions.forEach { sug ->
                        val ext = installedById[sug.id]
                        if (ext != null) {
                            labels.add("✅ ${sug.name} (installata - tocca per rimuovere)")
                            actions.add { confirmUninstallExtension(ext, sug.name) }
                        } else {
                            labels.add("⬜ ${sug.name} (non installata - tocca per installare)")
                            actions.add { installExtensionFromUrl(sug.xpiUrl) }
                        }
                    }

                    val suggestedIds = suggestedExtensions.map { it.id }.toSet()
                    installed.filter { it.id !in suggestedIds }.forEach { ext ->
                        val displayName = ext.metaData?.name?.takeIf { it.isNotBlank() } ?: ext.id
                        if (ext.id == "sniffer@foxcast.app") {
                            labels.add("🔒 $displayName (di sistema)")
                            actions.add {
                                Toast.makeText(this, "Estensione interna di FoxCast.", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            labels.add("✅ $displayName (installata - tocca per rimuovere)")
                            actions.add { confirmUninstallExtension(ext, displayName) }
                        }
                    }

                    AlertDialog.Builder(this)
                        .setTitle("Estensioni")
                        .setItems(labels.toTypedArray()) { _, idx -> actions[idx]() }
                        .setNeutralButton("+ Link .xpi") { _, _ -> showInstallExtensionDialog() }
                        .setNegativeButton("Chiudi", null)
                        .show()
                }
            },
            { err ->
                runOnUiThread {
                    Toast.makeText(this, "Errore elenco estensioni: ${err?.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun confirmUninstallExtension(ext: WebExtension, name: String) {
        AlertDialog.Builder(this)
            .setTitle("Rimuovi estensione")
            .setMessage("Vuoi disinstallare \"$name\"?")
            .setPositiveButton("Disinstalla") { _, _ ->
                runtime.webExtensionController.uninstall(ext).accept(
                    { runOnUiThread { Toast.makeText(this, "$name rimossa.", Toast.LENGTH_SHORT).show() } },
                    { err -> runOnUiThread { Toast.makeText(this, "Errore rimozione: ${err?.message}", Toast.LENGTH_LONG).show() } }
                )
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun installExtensionFromUrl(rawUrl: String) {
        var xpiUrl = rawUrl.trim()
        val slugMatch = Regex("""addons\.mozilla\.org/.*/addon/([^/]+)""").find(xpiUrl)
        if (slugMatch != null) {
            val slug = slugMatch.groupValues[1]
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/$slug/latest.xpi"
        }
        if (xpiUrl.isEmpty()) return

        Toast.makeText(this, "Installazione in corso...", Toast.LENGTH_SHORT).show()
        runtime.webExtensionController.install(xpiUrl).accept(
            { ext ->
                runOnUiThread {
                    val name = ext?.metaData?.name?.takeIf { it.isNotBlank() } ?: "Estensione"
                    Toast.makeText(this, "$name installata!", Toast.LENGTH_SHORT).show()
                }
            },
            { err ->
                runOnUiThread { Toast.makeText(this, "Errore: ${err?.message}", Toast.LENGTH_LONG).show() }
            }
        )
    }

    private fun showInstallExtensionDialog() {
        val input = EditText(this).apply {
            hint = "https://addons.mozilla.org/.../latest.xpi"
            setText("https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi")
        }
        AlertDialog.Builder(this)
            .setTitle("Installa estensione Firefox (.xpi)")
            .setView(input)
            .setPositiveButton("Installa") { _, _ -> installExtensionFromUrl(input.text.toString()) }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun getLocalIpAddress(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            ::server.isInitialized && !server.isStopped
        ) {
            val delta = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 0.1 else -0.1
            server.sendVolumeDelta(delta)
            val pct = Math.round(server.currentVolume * 100).toInt()
            Toast.makeText(this, "Volume TV: $pct%", Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopService(android.content.Intent(this, CastService::class.java))
        uiHandler.removeCallbacks(statusPollRunnable)
        if (::server.isInitialized) server.stop()
        tabs.forEach { it.session.close() }
        tabs.clear()
    }
}
