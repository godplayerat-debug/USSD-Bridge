package ir.ussdbridge

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/** Accept / Reject buttons on the pairing notification. */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val req = i.getStringExtra("req") ?: return
        val accept = i.getBooleanExtra("accept", false)
        ctx.getSystemService(NotificationManager::class.java).cancel(3)
        val pending = goAsync()
        thread {
            try { Api.answer(ctx, req, accept); PollService.log(ctx, if (accept) "لپ‌تاپ وصل شد" else "درخواست رد شد") }
            catch (e: Exception) { PollService.log(ctx, "پاسخ جفت‌سازی نرسید") }
            finally { pending.finish() }
        }
    }
}

/** Restart the bridge after reboot if it was running. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED &&
            ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).getBoolean("running", false))
            ctx.startForegroundService(Intent(ctx, PollService::class.java))
    }
}
