package com.example.colabmulti

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import kotlin.math.max

class Win(var collapsed: Boolean = false, var fullH: Int = 0,
          val session: GeckoSession, val view: GeckoView)

class MainActivity : AppCompatActivity() {

    companion object {
        const val COUNT = 8                       // windows at start (use "+" for more)
        const val HOME = "https://colab.research.google.com"
        val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private var sRuntime: GeckoRuntime? = null   // only one runtime per process
    }

    private lateinit var runtime: GeckoRuntime
    private lateinit var desk: FrameLayout
    private lateinit var toolbarRow: LinearLayout
    private val wins = mutableListOf<FrameLayout>()
    private val popups = mutableMapOf<GeckoSession, FrameLayout>()
    private val canBack = mutableMapOf<GeckoSession, Boolean>()
    private var active: GeckoSession? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private var pendingFile: ((List<Uri>) -> Unit)? = null
    private val filePicker = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        pendingFile?.invoke(uris)
        pendingFile = null
    }

    private val notifPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { startKeepAlive() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        runtime = sRuntime ?: GeckoRuntime.create(applicationContext).also { sRuntime = it }

        val rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF202124.toInt())
        }
        desk = FrameLayout(this)
        rootCol.addView(desk, LinearLayout.LayoutParams(MATCH, 0, 1f))
        rootCol.addView(buildToolbar(), LinearLayout.LayoutParams(MATCH, dp(44)))
        setContentView(rootCol)

        // load one by one so the phone is not hit by many pages at once
        for (i in 1..COUNT) addWindow((i - 1) * 2000L)
        desk.post { tile() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val popup = popups.keys.lastOrNull()
                val a = active
                when {
                    popup != null -> closePopup(popup)
                    a != null && canBack[a] == true -> a.goBack(true)
                    // otherwise do nothing, so the app is not closed by accident
                }
            }
        })

        askBatteryExemption()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else startKeepAlive()
    }

    private fun startKeepAlive() {
        ContextCompat.startForegroundService(this, Intent(this, KeepAliveService::class.java))
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) { }
        }
    }

    // ---------- add a new account window (also used by the "+" button) ----------
    private fun addWindow(loadDelay: Long): FrameLayout {
        val i = wins.size + 1
        // contextId = separate cookie/storage jar, so each window is its own Google account
        val session = newSession("acc$i")
        session.open(runtime)
        val gv = GeckoView(this)
        gv.setSession(session)
        val box = buildWindow("Account $i", session, gv, false)
        desk.addView(box, FrameLayout.LayoutParams(dp(300), dp(300)))
        wins.add(box)
        // number button goes just before the "+" button
        toolbarRow.addView(toolbarButton("$i") { maximize(box) }, toolbarRow.childCount - 1)
        desk.postDelayed({ session.loadUri(HOME) }, loadDelay)
        return box
    }

    // ---------- Gecko session (Firefox engine, one isolated context per account) ----------
    private fun newSession(ctxId: String): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .contextId(ctxId)
            .usePrivateMode(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build()
        val s = GeckoSession(settings)

        s.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, can: Boolean) {
                canBack[session] = can
            }

            // Drive "connect" / Google sign-in open a new window: show it as a floating window
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val popup = newSession(ctxId)          // same context = same account
                openPopup(popup)
                return GeckoResult.fromValue(popup)
            }
        }

        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) {
                desk.post { closePopup(session) }
            }
        }

        s.promptDelegate = object : GeckoSession.PromptDelegate {
            // file upload (Colab files.upload(), Drive uploads etc.)
            override fun onFilePrompt(
                session: GeckoSession, prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFile = { uris ->
                    when {
                        uris.isEmpty() -> result.complete(prompt.dismiss())
                        uris.size == 1 -> result.complete(prompt.confirm(this@MainActivity, uris[0]))
                        else -> result.complete(prompt.confirm(this@MainActivity, uris.toTypedArray()))
                    }
                }
                filePicker.launch("*/*")
                return result
            }
        }
        return s
    }

    // ---------- floating window ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun buildWindow(name: String, session: GeckoSession, gv: GeckoView, popup: Boolean): FrameLayout {
        val box = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            elevation = dp(4).toFloat()
        }
        box.tag = Win(session = session, view = gv)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF3C4043.toInt())
        }
        bar.addView(
            TextView(this).apply {
                text = name
                setTextColor(Color.WHITE)
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, MATCH, 1f)
        )
        fun btn(label: String, f: () -> Unit) {
            bar.addView(
                TextView(this).apply {
                    text = label
                    textSize = 18f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setOnClickListener { f() }
                },
                LinearLayout.LayoutParams(dp(44), MATCH)
            )
        }
        btn("⟳") { session.reload(GeckoSession.LOAD_FLAGS_NONE) }
        if (popup) btn("×") { closePopup(session) } else btn("–") { toggleCollapse(box) }
        bar.setOnTouchListener(dragListener(box))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar, LinearLayout.LayoutParams(MATCH, dp(40)))
        col.addView(gv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        box.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        val handle = TextView(this).apply {
            text = "◢"
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setBackgroundColor(0x66000000)
        }
        handle.setOnTouchListener(resizeListener(box))
        box.addView(handle, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END))

        gv.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                active = session
                if (desk.getChildAt(desk.childCount - 1) !== box) box.post { box.bringToFront() }
            }
            false
        }
        return box
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragListener(box: View) = object : View.OnTouchListener {
        var dx = 0f
        var dy = 0f
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    box.bringToFront()
                    dx = box.x - e.rawX
                    dy = box.y - e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    box.x = e.rawX + dx
                    box.y = e.rawY + dy
                }
            }
            return true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun resizeListener(box: View) = object : View.OnTouchListener {
        var w0 = 0
        var h0 = 0
        var x0 = 0f
        var y0 = 0f
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    box.bringToFront()
                    w0 = box.width; h0 = box.height
                    x0 = e.rawX; y0 = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    val lp = box.layoutParams
                    lp.width = max(dp(160), (w0 + e.rawX - x0).toInt())
                    lp.height = max(dp(120), (h0 + e.rawY - y0).toInt())
                    (box.tag as Win).apply { fullH = lp.height; collapsed = false }
                    box.layoutParams = lp
                }
            }
            return true
        }
    }

    private fun toggleCollapse(box: View) {
        val w = box.tag as Win
        val lp = box.layoutParams
        if (!w.collapsed) { w.fullH = lp.height; lp.height = dp(40) } else lp.height = w.fullH
        w.collapsed = !w.collapsed
        box.layoutParams = lp
    }

    // ---------- popups (Google sign-in, Drive connect) ----------
    private fun openPopup(session: GeckoSession) {
        val gv = GeckoView(this)
        val box = buildWindow("Google – sign in / connect", session, gv, true)
        val w = (desk.width * 0.94f).toInt()
        val h = (desk.height * 0.8f).toInt()
        desk.addView(box, FrameLayout.LayoutParams(w, h))
        box.x = (desk.width - w) / 2f
        box.y = desk.height * 0.05f
        (box.tag as Win).fullH = h
        popups[session] = box
        active = session
        // Gecko opens the returned session itself; attach the view once it is open
        desk.postDelayed({
            if (!session.isOpen) session.open(runtime)
            gv.setSession(session)
        }, 300)
    }

    private fun closePopup(session: GeckoSession) {
        val box = popups.remove(session) ?: return
        val w = box.tag as Win
        try { w.view.releaseSession() } catch (_: Exception) { }
        desk.removeView(box)
        session.close()
        canBack.remove(session)
        if (active === session) active = null
    }

    // ---------- layout helpers ----------
    private fun toolbarButton(label: String, f: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { f() }
            layoutParams = LinearLayout.LayoutParams(dp(52), MATCH)
        }

    private fun buildToolbar(): HorizontalScrollView {
        toolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF303134.toInt())
        }
        toolbarRow.addView(toolbarButton("Tile") { tile() })
        // "+" stays last; number buttons are inserted before it in addWindow()
        toolbarRow.addView(toolbarButton("+") {
            val box = addWindow(0L)
            desk.post { maximize(box) }
        })
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF303134.toInt())
            addView(toolbarRow, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, MATCH))
        }
    }

    private fun tile() {
        val n = wins.size
        if (n == 0) return
        val cols = if (desk.width > desk.height) 4 else 2
        val rows = (n + cols - 1) / cols
        val w = desk.width / cols
        val h = desk.height / rows
        wins.forEachIndexed { i, box ->
            val lp = box.layoutParams
            lp.width = w; lp.height = h
            box.layoutParams = lp
            box.x = (i % cols) * w.toFloat()
            box.y = (i / cols) * h.toFloat()
            (box.tag as Win).apply { collapsed = false; fullH = h }
        }
    }

    private fun maximize(box: FrameLayout) {
        val lp = box.layoutParams
        lp.width = desk.width; lp.height = desk.height
        box.layoutParams = lp
        box.x = 0f; box.y = 0f
        (box.tag as Win).apply { collapsed = false; fullH = desk.height }
        box.bringToFront()
    }

    override fun onDestroy() {
        pendingFile = null
        stopService(Intent(this, KeepAliveService::class.java))
        super.onDestroy()
    }
}
