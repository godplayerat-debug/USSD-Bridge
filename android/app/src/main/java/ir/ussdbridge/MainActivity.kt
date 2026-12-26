package ir.ussdbridge

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.*
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

// One simple Persian screen: phone ID, pairing code, one start/stop button, log.
class MainActivity : Activity() {
    private lateinit var idView: TextView
    private lateinit var codeView: TextView
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var logView: TextView
    private lateinit var ctlTitle: TextView
    private lateinit var a11y: Button
    private lateinit var perm: Button
    private lateinit var menuBox: LinearLayout
    private lateinit var menuText: TextView
    private lateinit var ctlResults: TextView
    private lateinit var connectBox: LinearLayout
    private lateinit var controlBox: LinearLayout
    private var lastResults = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var shownReq = ""
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fun tv(size: Float, bold: Boolean = false) = TextView(this).apply {
            textSize = size; gravity = Gravity.CENTER; if (bold) setTypeface(typeface, Typeface.BOLD)
        }
        idView = tv(34f, true).apply { textDirection = View.TEXT_DIRECTION_LTR; setTextIsSelectable(true) }
        codeView = tv(16f).apply { setPadding(0, 8, 0, 24); setOnClickListener { newCode() } }
        status = tv(18f).apply { setPadding(0, 16, 0, 16) }
        toggle = Button(this).apply { textSize = 22f; minHeight = 180; setTextColor(Color.WHITE) }
        perm = Button(this).apply { textSize = 15f; setTextColor(Color.rgb(198, 40, 40)); setOnClickListener { askPerms(true) } }
        a11y = Button(this).apply { textSize = 14f; setOnClickListener {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast("USSD Bridge را پیدا و روشن کنید") } }
        val unpair = Button(this).apply {
            text = "قطع همه لپ‌تاپ‌ها"; textSize = 14f
            setOnClickListener { bg({ Api.call(this@MainActivity, "POST", "/unpair").getInt("removed") }) { n -> toast("$n دستگاه قطع شد") } }
        }
        logView = TextView(this).apply { textSize = 13f; setPadding(0, 24, 0, 0) }

        // ---- Control another phone ----
        ctlTitle = tv(18f, true).apply { setPadding(0, 48, 0, 8) }
        val target = EditText(this).apply { hint = "شناسه گوشی دیگر"; inputType = 2; gravity = Gravity.CENTER; textDirection = View.TEXT_DIRECTION_LTR }
        val connect = Button(this).apply { text = "اتصال"; textSize = 18f; setOnClickListener { connectTo(target.text.toString()) } }
        val codeIn = EditText(this).apply { hint = "*123#"; inputType = 3; gravity = Gravity.CENTER; textDirection = View.TEXT_DIRECTION_LTR }
        val send = Button(this).apply { text = "اجرا روی آن گوشی"; textSize = 18f; setOnClickListener { sendCode(codeIn.text.toString()) } }
        val quick = LinearLayout(this).apply {
            listOf("*123#", "*140#", "*555#").forEach { c -> addView(Button(this@MainActivity).apply {
                text = c; setOnClickListener { sendCode(c) } }, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
        val disconnect = Button(this).apply { text = "قطع کنترل"; textSize = 14f; setOnClickListener {
            bg({ Api.call(this@MainActivity, "POST", "/logout", null, "ckey") }) { }
            prefs.edit().remove("ckey").remove("ctarget").apply(); refresh() } }
        menuText = TextView(this).apply { textSize = 16f; setPadding(0, 16, 0, 8) }
        val replyIn = EditText(this).apply { hint = "شماره گزینه"; inputType = 3; gravity = Gravity.CENTER; textDirection = View.TEXT_DIRECTION_LTR }
        val replyBtn = Button(this).apply { text = "ارسال پاسخ"; setOnClickListener {
            val v = replyIn.text.toString().trim(); replyIn.setText("")
            bg({ Api.call(this@MainActivity, "POST", "/send", JSONObject().put("reply", v), "ckey") }) { menuBox.visibility = View.GONE; lastResults = 0 } } }
        val closeBtn = Button(this).apply { text = "بستن منو"; setOnClickListener {
            bg({ Api.call(this@MainActivity, "POST", "/send", JSONObject().put("cancel", true), "ckey") }) { menuBox.visibility = View.GONE } } }
        menuBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(menuText); addView(replyIn); addView(LinearLayout(this@MainActivity).apply {
                addView(replyBtn, LinearLayout.LayoutParams(0, -2, 1f)); addView(closeBtn, LinearLayout.LayoutParams(0, -2, 1f)) }) }
        ctlResults = TextView(this).apply { textSize = 14f; setPadding(0, 16, 0, 0) }
        connectBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(target); addView(connect) }
        controlBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            addView(codeIn); addView(send); addView(quick); addView(menuBox); addView(ctlResults); addView(disconnect) }

        toggle.setOnClickListener {
            if (prefs.getBoolean("running", false)) {
                stopService(Intent(this, PollService::class.java)); prefs.edit().putBoolean("running", false).apply()
            } else start()
            refresh()
        }

        setContentView(ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(48, 64, 48, 48)
                addView(tv(15f).apply { text = "شناسه این گوشی — در لپ‌تاپ وارد کنید" })
                addView(idView); addView(codeView); addView(status); addView(toggle)
                addView(perm); addView(a11y); addView(unpair); addView(logView)
                addView(ctlTitle); addView(connectBox); addView(controlBox)
            })
        })
        // First run: register and start right away, so the user only has to read the ID.
        if (!prefs.contains("running")) start()
        bg({ Api.ensureRegistered(this) }) { refresh() }
        refresh()
    }

    private fun start() {
        askPerms(false)
        startForegroundService(Intent(this, PollService::class.java))
        prefs.edit().putBoolean("running", true).apply()
    }

    // Android shows one permission dialog at a time; asking twice in a row silently drops the second,
    // which left CALL_PHONE ungranted. Ask for everything in one request.
    private fun askPerms(fromButton: Boolean) {
        val need = mutableListOf(Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return
        if (fromButton && !shouldShowRequestPermissionRationale(Manifest.permission.CALL_PHONE) && prefs.getBoolean("asked", false)) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            toast("«مجوزها» ← «تلفن» را روشن کنید"); return
        }
        prefs.edit().putBoolean("asked", true).apply()
        requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) { refresh() }

    private fun newCode() = bg({
        val r = Api.call(this, "POST", "/pair/code")
        prefs.edit().putString("code", r.getString("code"))
            .putLong("code_exp", System.currentTimeMillis() + r.getLong("expires_in") * 1000).apply()
    }) { refresh() }

    private fun connectTo(raw: String) {
        val id = raw.filter { it.isDigit() }
        if (id.length != 9) { toast("شناسه ۹ رقمی است"); return }
        if (id == (prefs.getString("id", "") ?: "").filter { it.isDigit() }) { toast("این شناسه خود همین گوشی است"); return }
        toast("روی آن گوشی «قبول» را بزنید")
        bg({
            val r = Api.call(this, "POST", "/pair/request", JSONObject().put("id", id).put("name", Build.MODEL), "none")
            var state = "wait"; var key = ""
            for (i in 0 until 60) {
                Thread.sleep(2000)
                val w = try { Api.call(this, "POST", "/pair/wait", JSONObject().put("req", r.getString("req")).put("secret", r.getString("secret")), "none") }
                        catch (e: ApiError) { JSONObject().put("state", "gone") }
                state = w.optString("state"); key = w.optString("key")
                if (state != "wait") break
            }
            if (state == "ok") prefs.edit().putString("ckey", key).putString("ctarget", id.chunked(3).joinToString(" ")).apply()
            state
        }) { st -> toast(when (st) { "ok" -> "وصل شد"; "no" -> "آن گوشی رد کرد"; else -> "جوابی نیامد" }); refresh() }
    }

    private fun sendCode(code: String) {
        val c = code.trim()
        if (!Regex("^[*#][*#0-9+]{1,30}#$").matches(c)) { toast("کد نامعتبر است"); return }
        bg({ Api.call(this, "POST", "/send", JSONObject().put("code", c), "ckey") }) { toast("فرستاده شد: $c"); lastResults = 0; refresh() }
    }

    private fun loadResults() = bg({
        val list = Api.call(this, "GET", "/results", null, "ckey").getJSONArray("results")
        val queued = Api.call(this, "GET", "/status", null, "ckey").getInt("queued")
        val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
        val top = if (list.length() > 0 && queued == 0 && list.getJSONObject(0).optInt("open") == 1) list.getJSONObject(0).getString("result") else null
        Pair(top, (0 until list.length()).joinToString("\n\n") { val o = list.getJSONObject(it)
            val c = o.getString("code").let { c -> if (c == "X") "بستن منو" else c.replace("R:", "پاسخ ") }
            f.format(java.util.Date(o.getLong("ts"))) + "  " + c + "\n" + o.getString("result") })
    }) { (menu, t) ->
        ctlResults.text = if (t.isEmpty()) "هنوز نتیجه‌ای نیامده" else t
        menuBox.visibility = if (menu != null) View.VISIBLE else View.GONE
        if (menu != null) menuText.text = menu
    }

    private fun <T> bg(work: () -> T, done: (T) -> Unit) = thread {
        try { val r = work(); runOnUiThread { done(r) } }
        catch (e: Exception) { runOnUiThread { toast("اینترنت را بررسی کنید") } }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private val tick = Runnable { if (!isFinishing) refresh() }
    private fun refresh() {
        handler.removeCallbacks(tick)
        val running = prefs.getBoolean("running", false)
        idView.text = prefs.getString("id", null) ?: "..."
        val code = prefs.getString("code", null)
        codeView.text = if (code != null && prefs.getLong("code_exp", 0) > System.currentTimeMillis())
            "یا کد جفت‌سازی: $code" else "برای گرفتن کد جفت‌سازی لمس کنید"
        status.text = if (running) "● فعال است" else "○ متوقف است"
        status.setTextColor(if (running) Color.rgb(46, 125, 50) else Color.GRAY)
        toggle.text = if (running) "توقف" else "شروع"
        toggle.setBackgroundColor(if (running) Color.rgb(97, 97, 97) else Color.rgb(46, 125, 50))
        logView.text = prefs.getString("log", "") ?: ""
        val callOk = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        perm.visibility = if (callOk) View.GONE else View.VISIBLE
        perm.text = "⚠ اجازه تماس داده نشده — بدون آن کدی اجرا نمی‌شود. لمس کنید"
        a11y.text = if (UssdAccessibility.on()) "منوی مرحله‌ای: روشن ✓" else "منوی مرحله‌ای: خاموش — برای روشن کردن لمس کنید"
        val controlling = prefs.contains("ckey")
        ctlTitle.text = if (controlling) "کنترل گوشی ${prefs.getString("ctarget", "")}" else "کنترل یک گوشی دیگر"
        connectBox.visibility = if (controlling) View.GONE else View.VISIBLE
        controlBox.visibility = if (controlling) View.VISIBLE else View.GONE
        if (controlling && System.currentTimeMillis() - lastResults > 4000) { lastResults = System.currentTimeMillis(); loadResults() }
        val req = prefs.getString("req_id", null)
        if (req != null && req != shownReq) {
            shownReq = req
            AlertDialog.Builder(this).setTitle("«${prefs.getString("req_name", "")}» می‌خواهد وصل شود")
                .setMessage("فقط اگر خودتان هستید قبول کنید.")
                .setPositiveButton("قبول") { _, _ -> bg({ Api.answer(this, req, true) }) { toast("وصل شد") } }
                .setNegativeButton("رد") { _, _ -> bg({ Api.answer(this, req, false) }) { } }
                .show()
        }
        handler.postDelayed(tick, 2000)
    }

    override fun onDestroy() { handler.removeCallbacks(tick); super.onDestroy() }
}
