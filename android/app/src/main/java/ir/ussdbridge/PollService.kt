package ir.ussdbridge

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.telephony.TelephonyManager
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PollService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastReq = ""
    override fun onBind(intent: Intent?) = null

    companion object {
        fun log(ctx: Context, line: String) {
            val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
            val old = prefs.getString("log", "") ?: ""
            prefs.edit().putString("log", ("$time  $line\n" + old).lines().take(20).joinToString("\n")).apply()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("poll", "USSD Bridge", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("job", "درخواست‌ها", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "poll").setContentTitle("USSD Bridge فعال است")
            .setSmallIcon(android.R.drawable.stat_sys_phone_call).setContentIntent(open).build())
        if (worker?.isAlive != true) { running = true; worker = thread { loop() } }
        return START_STICKY
    }

    override fun onDestroy() { running = false; worker?.interrupt(); super.onDestroy() }

    private fun loop() {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        while (running) {
            try {
                Api.ensureRegistered(this)
                val obj = Api.call(this, "GET", "/poll")
                if (obj.has("pair_req")) askPair(obj.getJSONObject("pair_req"))
                if (obj.has("code")) {
                    val id = obj.getString("id"); val code = obj.getString("code")
                    UssdAccessibility.expecting = true
                    val (result, open) = try { when {
                        code == "X" -> Pair(if (UssdAccessibility.instance?.cancel() == true) "منو بسته شد" else "منوی بازی نبود", false)
                        code.startsWith("R:") -> replyMenu(code.substring(2))
                        else -> run(code)
                    } } finally { UssdAccessibility.expecting = false }
                    log(this, "$code → ${result.take(60)}")
                    Api.call(this, "POST", "/ack", JSONObject().put("id", id).put("result", result).put("open", open))
                    continue // more jobs may be waiting
                }
            } catch (e: InterruptedException) { return
            } catch (e: Exception) { /* offline; retry */ }
            try { Thread.sleep(4000) } catch (e: InterruptedException) { return }
        }
    }

    private fun askPair(r: JSONObject) {
        val req = r.getString("id"); val name = r.optString("name", "لپ‌تاپ")
        if (req == lastReq) return
        lastReq = req
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("req_id", req).putString("req_name", name).apply()
        fun act(accept: Boolean, rc: Int) = PendingIntent.getBroadcast(this, rc,
            Intent(this, PairReceiver::class.java).putExtra("req", req).putExtra("accept", accept),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(3, Notification.Builder(this, "job")
            .setContentTitle("«$name» می‌خواهد وصل شود").setContentText("فقط اگر خودتان هستید قبول کنید")
            .setSmallIcon(android.R.drawable.stat_sys_phone_call).setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "قبول", act(true, 6)).build())
            .addAction(Notification.Action.Builder(null, "رد", act(false, 7)).build()).build())
    }

    // Direct: sendUssdRequest runs without UI and returns the operator reply.
    // Otherwise Android 10+ blocks opening screens from background, so a notification opens the dialer.
    // Multi-step menus: with the accessibility helper on, dial for real and read the USSD dialog.
    private fun replyMenu(answer: String): Pair<String, Boolean> {
        val a = UssdAccessibility.instance ?: return Pair("برای منوی مرحله‌ای، «دسترسی‌پذیری» برنامه را روشن کنید", false)
        val prev = UssdAccessibility.lastShown
        UssdAccessibility.clear()
        if (!a.reply(answer)) return Pair("پاسخ ارسال نشد: منوی بازی روی گوشی نیست", false)
        val s = UssdAccessibility.nextDifferent(prev, 30) ?: return Pair("جوابی از اپراتور نیامد", false)
        return Pair(s.text, s.open)
    }

    private fun run(code: String): Pair<String, Boolean> {
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            warn("برای اجرای کد، اجازه «تماس تلفنی» را به برنامه بدهید")
            return Pair("اجرا نشد: اجازه تماس به برنامه داده نشده", false)
        }
        // Accessibility on: dial for real (ACTION_CALL sends straight to the operator) and read the dialog,
        // so multi-step menus stay open for replies.
        if (UssdAccessibility.on()) {
            UssdAccessibility.clear()
            val call = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(code))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { (UssdAccessibility.instance ?: this).startActivity(call) }
            catch (e: Exception) { return Pair("اجرا نشد: ${e.javaClass.simpleName}", false) }
            val s = UssdAccessibility.next(35) ?: return Pair("جوابی از اپراتور نیامد", false)
            return Pair(s.text, s.open)
        }
        // Otherwise: sendUssdRequest sends to the operator without any screen and returns the reply.
        val latch = CountDownLatch(1); var out = "بدون پاسخ (۳۰ ثانیه)"
        val tm = getSystemService(TelephonyManager::class.java)
        main.post {
            try {
                tm.sendUssdRequest(code, object : TelephonyManager.UssdResponseCallback() {
                    override fun onReceiveUssdResponse(t: TelephonyManager, req: String, resp: CharSequence) {
                        out = resp.toString(); latch.countDown()
                    }
                    override fun onReceiveUssdResponseFailed(t: TelephonyManager, req: String, failureCode: Int) {
                        out = "خطای اپراتور/گوشی ($failureCode)"; latch.countDown()
                    }
                }, main)
            } catch (e: Exception) { out = "اجرا نشد: ${e.javaClass.simpleName}"; latch.countDown() }
        }
        latch.await(30, TimeUnit.SECONDS)
        return Pair(out, false)
    }

    private fun warn(text: String) {
        val open = PendingIntent.getActivity(this, 9, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(4, Notification.Builder(this, "job")
            .setContentTitle("USSD Bridge").setContentText(text).setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
