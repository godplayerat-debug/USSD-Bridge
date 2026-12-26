package ir.ussdbridge

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Api {
    const val BASE = "https://ussd-bridge.artin-clash-player-pro.workers.dev"

    /** slot "key" = this phone as bridge; slot "ckey" = this phone controlling another phone. */
    fun call(ctx: Context, method: String, path: String, body: JSONObject? = null, slot: String = "key"): JSONObject {
        val key = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).getString(slot, "") ?: ""
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("x-key", key)
        if (body != null) {
            c.doOutput = true; c.setRequestProperty("content-type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
        if (code == 401 && key.isNotEmpty()) ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().remove(slot).apply()
        if (code >= 400) throw ApiError(code)
        return JSONObject(text)
    }

    /** Registers this phone once: gets its own secret key, 9-digit ID and a pairing code. */
    fun ensureRegistered(ctx: Context) {
        val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!prefs.getString("key", "").isNullOrEmpty()) return
        val r = call(ctx, "POST", "/pair/new")
        prefs.edit().putString("key", r.getString("key")).putString("id", r.getString("id"))
            .putString("code", r.getString("code"))
            .putLong("code_exp", System.currentTimeMillis() + r.getLong("expires_in") * 1000).apply()
    }

    fun answer(ctx: Context, req: String, accept: Boolean) {
        call(ctx, "POST", "/pair/answer", JSONObject().put("req", req).put("accept", accept))
        ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().remove("req_id").remove("req_name").apply()
    }
}

class ApiError(val code: Int) : Exception("HTTP $code")
