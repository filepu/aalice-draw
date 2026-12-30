package com.aalice.draw

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** HTTP client for the Flask bridge running inside the Cloud Studio container. */
object Api {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()
    private val JSON = "application/json; charset=utf-8".toMediaType()

    data class Info(
        val vram: Double?,
        val loras: List<String>,
        val presets: List<Pair<String, String>>,
        val features: List<String>,
    )

    data class DrawResult(val promptId: String, val seed: Long)

    data class Status(
        val state: String,
        val images: List<Pair<String, String>> = emptyList(),
        val detail: String = "",
    )

    fun normalizeBase(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) throw IOException("请先填写服务器地址")
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return s
    }

    private fun friendlyHttpError(code: Int, body: String): IOException {
        val lower = body.lowercase()
        if (lower.contains("<!doctype") || lower.contains("<html")) {
            return IOException("HTTP $code：容器未开机或端口链接已过期，请先开机再点「自动获取」")
        }
        return IOException("HTTP $code: ${body.take(160)}")
    }

    private fun get(base: String, path: String): String {
        val req = Request.Builder().url(normalizeBase(base) + path).get().build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw friendlyHttpError(resp.code, body)
            return body
        }
    }

    private fun post(base: String, path: String, json: String): String {
        val req = Request.Builder()
            .url(normalizeBase(base) + path)
            .post(json.toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${body.take(300)}")
            return body
        }
    }

    fun info(base: String): Info {
        val o = JSONObject(get(base, "/api/info"))
        val loras = mutableListOf<String>()
        val la = o.optJSONArray("loras") ?: JSONArray()
        for (i in 0 until la.length()) loras.add(la.getString(i))
        val presets = mutableListOf<Pair<String, String>>()
        val pa = o.optJSONArray("presets") ?: JSONArray()
        for (i in 0 until pa.length()) {
            val p = pa.getJSONObject(i)
            presets.add(p.getString("id") to p.getString("label"))
        }
        val features = mutableListOf<String>()
        val fa = o.optJSONArray("features") ?: JSONArray()
        for (i in 0 until fa.length()) features.add(fa.getString(i))
        val vram = if (o.isNull("vram")) null else o.getDouble("vram")
        return Info(vram, loras, presets, features)
    }

    fun draw(
        base: String,
        prompt: String,
        negative: String,
        preset: String,
        features: List<String>,
        loras: List<Pair<String, Float>>,
        seed: Long?,
        width: Int,
        height: Int,
    ): DrawResult {
        val body = JSONObject().apply {
            put("prompt", prompt)
            put("negative", negative)
            put("preset", preset)
            put("features", JSONArray(features))
            put("loras", JSONArray().apply {
                for ((name, strength) in loras) {
                    put(JSONObject().put("name", name).put("strength", strength.toDouble()))
                }
            })
            if (seed != null) put("seed", seed) else put("seed", "random")
            put("width", width)
            put("height", height)
        }
        val o = JSONObject(post(base, "/api/draw", body.toString()))
        if (o.has("error")) throw IOException(o.getString("error"))
        return DrawResult(o.getString("prompt_id"), o.getLong("seed"))
    }

    fun status(base: String, pid: String): Status {
        val o = JSONObject(get(base, "/api/status/$pid"))
        val state = o.optString("state", "running")
        val imgs = mutableListOf<Pair<String, String>>()
        val arr = o.optJSONArray("images") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val im = arr.getJSONObject(i)
            imgs.add(im.getString("url") to im.optString("name", "image.png"))
        }
        return Status(state, imgs, o.optString("detail", ""))
    }

    fun pickerConfirm(base: String): Int {
        return try {
            val o = JSONObject(post(base, "/api/picker/confirm", "{}"))
            o.optInt("confirmed", 0)
        } catch (_: Exception) {
            0
        }
    }

    fun fetchImage(base: String, path: String): ByteArray {
        val url = if (path.startsWith("http")) path else normalizeBase(base) + path
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("图片下载失败 HTTP ${resp.code}")
            return resp.body?.bytes() ?: throw IOException("图片内容为空")
        }
    }

    // ---------- 本机桥接服务（Cookie / token 只留在本机，不进 App） ----------

    data class CloudStatus(
        val container: String = "未知",
        val remainingHours: Double? = null,
        val signinText: String = "",
        val rewardHours: Double? = null,
        val specs: List<String> = emptyList(),
        val specStock: Map<String, String> = emptyMap(),
        val specPrices: Map<String, Double> = emptyMap(),
        val currentSpec: String = "",
        val currentPrice: Double? = null,
        val phase: String = "",
        val elapsed: Int = 0,
        val lastAction: String = "",
        val lastNote: String = "",
        val lastError: String = "",
    )

    private fun bridgeCall(base: String, path: String, body: String? = null): JSONObject {
        val o = JSONObject(if (body == null) get(base, path) else post(base, path, body))
        if (!o.optBoolean("ok", true)) {
            throw IOException(o.optString("error", "桥接调用失败"))
        }
        return o
    }

    fun cloudStatus(base: String): CloudStatus {
        val o = bridgeCall(base, "/status")
        val specs = mutableListOf<String>()
        val arr = o.optJSONArray("specs") ?: JSONArray()
        for (i in 0 until arr.length()) specs.add(arr.getString(i))
        val stock = mutableMapOf<String, String>()
        val stockObj = o.optJSONObject("spec_stock")
        if (stockObj != null) {
            val keys = stockObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                stock[k] = stockObj.optString(k, "UNKNOWN")
            }
        }
        val prices = mutableMapOf<String, Double>()
        val priceObj = o.optJSONObject("spec_prices")
        if (priceObj != null) {
            val keys = priceObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                prices[k] = priceObj.optDouble(k, 0.0)
            }
        }
        val hours = if (o.isNull("remaining_hours")) null else o.getDouble("remaining_hours")
        val reward = if (o.isNull("reward_hours")) null else o.getDouble("reward_hours")
        val curPrice = if (o.isNull("current_price")) null else o.getDouble("current_price")
        return CloudStatus(
            o.optString("container", "未知"), hours,
            o.optString("signin_text", ""), reward, specs, stock,
            prices, o.optString("current_spec", ""), curPrice,
            o.optString("phase", ""), o.optInt("elapsed", 0),
            o.optString("last_action", ""), o.optString("last_note", ""),
            o.optString("last_error", ""),
        )
    }

    fun cloudSignin(base: String): String {
        val o = bridgeCall(base, "/signin", "{}")
        return o.optString("status_text", "签到已执行")
    }

    fun cloudPower(base: String, on: Boolean): String {
        val o = bridgeCall(base, if (on) "/on" else "/off", "{}")
        return o.optString("status", if (on) "已开机" else "已关机")
    }

    fun cloudGpu(base: String, spec: String): String {
        val o = bridgeCall(base, "/gpu", JSONObject().put("spec", spec).toString())
        return o.optString("note", "已切换至 $spec")
    }

    fun cloudLink(base: String, port: Int = 8199): String {
        val o = bridgeCall(base, "/link", JSONObject().put("port", port).toString())
        val link = o.opt("link")
        return when (link) {
            is String -> link
            is JSONObject -> {
                val url = link.optString("url", "")
                val host = link.optString("host", "")
                val scheme = link.optString("scheme", "https")
                when {
                    url.isNotBlank() -> url
                    host.isNotBlank() -> "$scheme://$host"
                    else -> throw IOException("未获取到端口链接")
                }
            }
            else -> throw IOException("未获取到端口链接")
        }
    }
}
