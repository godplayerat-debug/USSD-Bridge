package ir.ussdbridge

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Reads USSD dialogs (menu text, whether it asks for input) and types replies. Touches nothing else. */
class UssdAccessibility : AccessibilityService() {
    data class Screen(val text: String, val open: Boolean)

    companion object {
        @Volatile var instance: UssdAccessibility? = null
        /** Only while a bridge job waits for a USSD answer; otherwise this helper ignores every screen. */
        @Volatile var expecting = false
        private val screens = LinkedBlockingQueue<Screen>()
        private var lastText = ""; private var lastAt = 0L
        fun on() = instance != null
        fun clear() = screens.clear()
        /** Text of the menu we last reported, so a reply never reports the same menu back. */
        @Volatile var lastShown = ""
        fun next(sec: Long): Screen? = screens.poll(sec, TimeUnit.SECONDS)?.also { lastShown = it.text }

        /** Waits for a screen whose text differs from [old]. Typing the answer fires events on the
         *  still-open old dialog; those must not count as the operator's next menu. */
        fun nextDifferent(old: String, sec: Long): Screen? {
            val end = System.currentTimeMillis() + sec * 1000
            var same: Screen? = null
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return same
                val s = screens.poll(left, TimeUnit.MILLISECONDS) ?: return same
                if (s.text.trim() != old.trim()) { lastShown = s.text; return s }
                same = s // operator may legitimately resend the same menu (e.g. wrong option)
            }
        }
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    // Only the system phone/telephony UI that shows USSD dialogs; never our own app
    // (its package name contains "ussd" and its screen has a text field, which looked like an open menu).
    private fun isPhoneUi(pkg: String) = pkg != packageName && (pkg.contains("phone") || pkg.contains("telephony") ||
        pkg.contains("telecom") || pkg.contains("stk") || pkg == "android")

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (!expecting) return
        val pkg = e.packageName?.toString() ?: return
        if (!isPhoneUi(pkg)) return
        val root = rootInActiveWindow ?: return
        val texts = ArrayList<String>(); var input = false; var progress = false; var buttons = 0
        walk(root) { n ->
            val cls = n.className?.toString() ?: ""
            when {
                cls.endsWith("EditText") -> input = true
                cls.endsWith("ProgressBar") -> progress = true
                cls.endsWith("Button") -> buttons++
                cls.endsWith("TextView") && !n.text.isNullOrBlank() -> texts.add(n.text.toString())
            }
        }
        if (progress || buttons == 0) return // "USSD code running..." spinner
        val msg = texts.maxByOrNull { it.length } ?: return
        val now = System.currentTimeMillis()
        if (msg == lastText && now - lastAt < 1500) return
        lastText = msg; lastAt = now
        screens.offer(Screen(msg, input))
        if (!input) click(root, listOf("android:id/button1"), listOf("OK", "باشه", "تأیید", "تایید", "Dismiss"))
    }

    /** Types the answer into the USSD dialog and presses Send, so it reaches the operator.
     *  Returns false when there is no open menu or the press did not go through. */
    fun reply(text: String): Boolean {
        for (attempt in 0 until 3) {
            val root = rootInActiveWindow ?: return false
            val f = findEdit(root) ?: return false
            var typed = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
            if (!typed || f.text?.toString() != text) { // some phones ignore SET_TEXT: paste instead
                val cb = getSystemService(android.content.ClipboardManager::class.java)
                cb.setPrimaryClip(android.content.ClipData.newPlainText("ussd", text))
                f.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                typed = f.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            if (!typed) continue
            Thread.sleep(150) // let the dialog enable its Send button
            val r2 = rootInActiveWindow ?: return false
            if (!click(r2, listOf("android:id/button1"), listOf("Send", "SEND", "ارسال", "پاسخ", "Reply", "OK"))) continue
            // Sent if the dialog went away or changed (spinner / next menu) within 2 s.
            for (i in 0 until 10) {
                Thread.sleep(200)
                val r3 = rootInActiveWindow ?: return true
                val e = findEdit(r3)
                if (e == null || e.text?.toString() != text) return true
            }
        }
        return false
    }

    private fun findEdit(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var field: AccessibilityNodeInfo? = null
        walk(root) { if (field == null && it.className?.toString()?.endsWith("EditText") == true) field = it }
        return field
    }

    fun cancel(): Boolean {
        val root = rootInActiveWindow
        if (root != null && click(root, listOf("android:id/button2"), listOf("Cancel", "CANCEL", "لغو", "انصراف"))) return true
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun click(root: AccessibilityNodeInfo, ids: List<String>, labels: List<String>): Boolean {
        for (id in ids) root.findAccessibilityNodeInfosByViewId(id).firstOrNull()?.let {
            if (it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true }
        for (l in labels) root.findAccessibilityNodeInfosByText(l).firstOrNull { it.isClickable }?.let {
            if (it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true }
        return false
    }

    private fun walk(n: AccessibilityNodeInfo, f: (AccessibilityNodeInfo) -> Unit) {
        f(n); for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, f) }
    }
}
