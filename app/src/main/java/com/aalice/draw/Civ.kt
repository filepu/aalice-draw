package com.aalice.draw

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Civitai 直连客户端 + 本地缓存。
 *
 * 设计参照 Mihon：
 *  - 浏览（Browse）走网络，失败时回落到本地缓存；
 *  - 缓存是磁盘上的事实来源，App 打开立刻有内容，不依赖任何服务在线；
 *  - 图片按 URL 哈希落盘，二次打开秒开。
 *
 * 域名策略（国内可用性实测）：
 *  - civitai.com 在国内不可达（且已被 Clash fake-ip 接管，测不出真实结果）；
 *  - civitai.red 是官方 2026-04 起提供的第二入口，API 完全兼容，**手机直连可用**；
 *  - 图片 CDN 为 image.civitai.com，手机开节点可直连；若仍填了本机桥接地址则优先走其缓存。
 *
 * API 直连 civitai.red，不依赖本机桥接。模型下载由 Cloud.exec 在容器内执行。
 */
object Civ {
    /** API 域名：red 在国内直连可用。 */
    const val BASE = "https://civitai.red"
    private const val CDN = "https://image.civitai.com"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // 图片专用：短超时，避免一张图卡住整个列表的加载
    private val imgClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    // URL -> 已解码图片，避免同一张图重复解码
    val mem = ConcurrentHashMap<String, Bitmap>()

    private fun cacheDir(ctx: Context): File =
        File(ctx.cacheDir, "civitai").apply { mkdirs() }

    private fun imgCacheDir(ctx: Context): File =
        File(ctx.cacheDir, "civimg").apply { mkdirs() }

    private fun key(url: String) = url.hashCode().toUInt().toString(16)

    // ---------------- 网络 ----------------

    private fun getJson(url: String): JSONObject {
        val req = Request.Builder().url(url).header("User-Agent", "StarDraw/1.0").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return JSONObject(resp.body?.string().orEmpty())
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    /** 拉取模型列表；失败抛异常，由调用方回落缓存。 */
    fun fetchModels(query: String, types: String, cursor: String): Pair<List<Api.CivModel>, String> {
        val p = mutableListOf("limit=20", "sort=" + enc("Most Downloaded"), "nsfw=false")
        if (query.isNotBlank()) p.add("query=" + enc(query.trim()))
        if (types.isNotBlank()) p.add("types=" + enc(types))
        if (cursor.isNotBlank()) p.add("cursor=" + enc(cursor))
        val o = getJson("$BASE/api/v1/models?" + p.joinToString("&"))
        val items = mutableListOf<Api.CivModel>()
        val arr = o.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val vers = mutableListOf<Api.CivVersion>()
            val va = m.optJSONArray("modelVersions") ?: JSONArray()
            for (j in 0 until va.length()) {
                val v = va.optJSONObject(j) ?: continue
                val files = v.optJSONArray("files") ?: JSONArray()
                var fileName = ""
                var sizeKb = 0.0
                for (k in 0 until files.length()) {
                    val f = files.optJSONObject(k) ?: continue
                    if (f.optString("type") == "Model" && fileName.isBlank()) {
                        fileName = f.optString("name")
                        sizeKb = f.optDouble("sizeKB", 0.0)
                    }
                }
                if (fileName.isBlank() && files.length() > 0) {
                    val f = files.optJSONObject(0)
                    fileName = f?.optString("name").orEmpty()
                    sizeKb = f?.optDouble("sizeKB", 0.0) ?: 0.0
                }
                val imgs = mutableListOf<String>()
                val ia = v.optJSONArray("images") ?: JSONArray()
                for (k in 0 until ia.length()) {
                    val im = ia.optJSONObject(k) ?: continue
                    val u = im.optString("url")
                    if (u.isNotBlank()) imgs.add(thumbUrl(u, 450))
                }
                vers.add(Api.CivVersion(
                    v.optLong("id"), v.optString("name"), v.optString("baseModel"),
                    fileName, sizeKb / 1024.0, imgs,
                ))
            }
            items.add(Api.CivModel(
                m.optLong("id"), m.optString("name"), m.optString("type"),
                m.optJSONObject("creator")?.optString("username").orEmpty(),
                m.optJSONObject("stats")?.optLong("downloadCount") ?: 0,
                m.optJSONObject("stats")?.optLong("thumbsUpCount") ?: 0,
                vers.firstOrNull()?.images?.firstOrNull().orEmpty(),
                vers,
            ))
        }
        val meta = o.optJSONObject("metadata")
        return items to (meta?.optString("nextCursor").orEmpty())
    }

    /** 拉取图片流；withMeta=true 才会返回生成参数。 */
    fun fetchImages(cursor: String): Pair<List<Api.CivImage>, String> {
        val p = mutableListOf("limit=20", "sort=" + enc("Most Reactions"), "nsfw=false", "withMeta=true")
        if (cursor.isNotBlank()) p.add("cursor=" + enc(cursor))
        val o = getJson("$BASE/api/v1/images?" + p.joinToString("&"))
        val items = mutableListOf<Api.CivImage>()
        val arr = o.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            val u = x.optString("url")
            if (u.isBlank()) continue
            val mv = x.optJSONArray("modelVersionIds")
            items.add(Api.CivImage(
                x.optLong("id"), thumbUrl(u, 600),
                x.optJSONObject("meta")?.optString("prompt").orEmpty(),
                mv?.optLong(0) ?: 0,
                x.optString("baseModel"), x.optString("username"),
                x.optInt("width"), x.optInt("height"),
            ))
        }
        val meta = o.optJSONObject("metadata")
        return items to (meta?.optString("nextCursor").orEmpty())
    }

    /** Civitai 图片 URL 里替换宽度参数。 */
    fun thumbUrl(url: String, width: Int): String =
        if (url.contains("/original=true"))
            url.replace("/original=true", "/width=$width")
        else url

    /** 取回原始大图地址（反推用）。兼容旧的桥接代理路径。 */
    fun originalUrl(url: String): String {
        if (!url.contains("/civitai/img?")) return url
        val q = url.substringAfter("?u=", "")
        return try {
            java.net.URLDecoder.decode(q, "UTF-8")
        } catch (_: Exception) {
            url
        }
    }

    // ---------------- 图片磁盘缓存 ----------------

    /**
     * 取图片：内存 -> 磁盘 -> 桥接代理 -> 直连 CDN。
     *
     * 顺序很关键：image.civitai.com 在国内不通，直连会白等满连接超时
     * （每张图 15 秒，转圈感极强）。所以桥接可用时直接走桥接，
     * 只有桥接没配/挂掉才退而尝试直连。
     */
    fun image(ctx: Context, url: String, bridge: String = ""): Bitmap? {
        if (url.isBlank()) return null
        mem[url]?.let { return it }
        val f = File(imgCacheDir(ctx), key(url) + ".jpg")
        if (f.exists() && f.length() > 0) {
            try {
                val bmp = BitmapFactory.decodeFile(f.absolutePath)
                if (bmp != null) {
                    mem[url] = bmp
                    return bmp
                }
            } catch (_: Exception) {
            }
        }
        // 1) 若仍填写了本机桥接地址（http/https），优先走它的磁盘缓存
        if (bridge.startsWith("http://") || bridge.startsWith("https://")) {
            val proxied = "/civitai/img?u=" + java.net.URLEncoder.encode(url, "UTF-8")
            val b1 = fetchBytes(normalizeBridge(bridge) + proxied)
            if (b1 != null) {
                return decodeAndCache(b1, f, url)
            }
        }
        // 2) 直连 CDN（手机节点可达）
        val bytes = fetchBytes(url)
        if (bytes != null) {
            return decodeAndCache(bytes, f, url)
        }
        return null
    }

    private fun decodeAndCache(bytes: ByteArray, f: File, url: String): Bitmap? {
        // 先解码，解不出来（HTML 挑战页/截断数据）绝不写盘，避免坏缓存永久卡住
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        } ?: return null
        try {
            f.writeBytes(bytes)
        } catch (_: Exception) {
        }
        mem[url] = bmp
        return bmp
    }

    private fun normalizeBridge(b: String): String {
        var s = b.trim().trimEnd('/')
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        return s
    }

    // AI TAG 图床（ai-img.10118899.xyz）防盗链：必须浏览器 UA + Referer=https://aitag.win/，缺 Referer 仍 403
    private const val UA_BROWSER = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val AITAG_REFERER = "https://aitag.win/"

    private fun fetchBytes(url: String): ByteArray? {
        return try {
            val aiImg = url.contains("ai-img.10118899.xyz")
            val b = Request.Builder().url(url)
            if (aiImg) {
                b.header("User-Agent", UA_BROWSER)
                    .header("Referer", AITAG_REFERER)
                    .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            } else {
                b.header("User-Agent", "StarDraw/1.0")
            }
            imgClient.newCall(b.get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                // 403 图表页有时也回 200 text/html，别当图片吃掉
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.startsWith("text/")) return null
                resp.body?.bytes()
            }
        } catch (_: Exception) {
            null
        }
    }

    // ---------------- 内容缓存（JSON） ----------------

    private fun cacheFile(ctx: Context, name: String) = File(cacheDir(ctx), name + ".json")

    fun saveCache(ctx: Context, name: String, items: List<JSONObject>, cursor: String) {
        try {
            val arr = JSONArray()
            for (i in items) arr.put(i)
            cacheFile(ctx, name).writeText(
                JSONObject().put("items", arr).put("cursor", cursor).toString(),
                Charsets.UTF_8,
            )
        } catch (_: Exception) {
        }
    }

    /** 读缓存，返回 (items, cursor, 时间戳)。 */
    fun loadCache(ctx: Context, name: String): Triple<List<JSONObject>, String, Long> {
        return try {
            val f = cacheFile(ctx, name)
            if (!f.exists()) return Triple(emptyList(), "", 0L)
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = mutableListOf<JSONObject>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
            Triple(items, o.optString("cursor"), f.lastModified())
        } catch (_: Exception) {
            Triple(emptyList(), "", 0L)
        }
    }

    // ---------------- 收藏（本地） ----------------

    private fun favFile(ctx: Context) = File(ctx.filesDir, "civ_favorites.json")

    fun loadFavorites(ctx: Context): Pair<MutableList<JSONObject>, MutableList<JSONObject>> {
        return try {
            val f = favFile(ctx)
            if (!f.exists()) return Pair(mutableListOf(), mutableListOf())
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val ma = o.optJSONArray("models") ?: JSONArray()
            val ia = o.optJSONArray("images") ?: JSONArray()
            val ms = mutableListOf<JSONObject>()
            val imgs = mutableListOf<JSONObject>()
            for (i in 0 until ma.length()) ma.optJSONObject(i)?.let { ms.add(it) }
            for (i in 0 until ia.length()) ia.optJSONObject(i)?.let { imgs.add(it) }
            Pair(ms, imgs)
        } catch (_: Exception) {
            Pair(mutableListOf(), mutableListOf())
        }
    }

    fun saveFavorites(ctx: Context, models: List<JSONObject>, images: List<JSONObject>) {        try {
            val ma = JSONArray()
            for (m in models) ma.put(m)
            val ia = JSONArray()
            for (i in images) ia.put(i)
            favFile(ctx).writeText(
                JSONObject().put("models", ma).put("images", ia).toString(),
                Charsets.UTF_8,
            )
        } catch (_: Exception) {
        }
    }
}
