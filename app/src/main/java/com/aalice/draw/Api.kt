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
        val texts: List<String> = emptyList(),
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
        imageUrl: String = "",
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
            if (imageUrl.isNotBlank()) put("image_url", imageUrl)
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
        val texts = mutableListOf<String>()
        val ta = o.optJSONArray("texts") ?: JSONArray()
        for (i in 0 until ta.length()) texts.add(ta.optString(i))
        return Status(state, imgs, o.optString("detail", ""), texts)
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

    // ---------- 云服务与模型下载：手机直连 CloudStudio（凭据由 Creds 加密保管） ----------

    /** 由 MainScreen 注入应用上下文，供直连客户端读取加密凭据。 */
    @Volatile var appCtx: android.content.Context? = null
    private fun ctx(): android.content.Context =
        appCtx ?: throw IOException("应用上下文未初始化")

    fun hasCreds(): Boolean = appCtx?.let { Creds.hasAny(it) } ?: false

    data class CloudAccount(
        val id: String = "",
        val label: String = "",
        val hours: Double? = null,
        val status: String = "",
        val signinText: String = "",
        val rewardHours: Double? = null,
    )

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
        val account: String = "",
        val accounts: List<CloudAccount> = emptyList(),
    )

    // 所有云服务调用均改为手机直连 CloudStudio；base 参数保留以兼容现有调用点。
    fun cloudStatus(base: String, account: String = ""): CloudStatus =
        Cloud.status(ctx(), account)

    fun cloudAccounts(base: String): List<CloudAccount> =
        Cloud.accounts(ctx())

    fun cloudSignin(base: String, account: String = ""): String =
        Cloud.signin(ctx(), account)

    fun cloudPower(base: String, on: Boolean, account: String = ""): String =
        Cloud.power(ctx(), on, account)

    fun cloudGpu(base: String, spec: String, account: String = ""): String =
        Cloud.gpu(ctx(), spec, account)

    fun cloudLink(base: String, port: Int = 8199, account: String = ""): String =
        Cloud.link(ctx(), port, account)

    data class CivVersion(
        val id: Long,
        val name: String,
        val baseModel: String,
        val fileName: String,
        val sizeMB: Double,
        val images: List<String>,
    )

    data class CivModel(
        val id: Long,
        val name: String,
        val type: String,
        val creator: String,
        val downloads: Long,
        val likes: Long,
        val cover: String,
        val versions: List<CivVersion>,
    )

    data class CivImage(
        val id: Long,
        val url: String,
        val prompt: String,
        val modelId: Long,
        val baseModel: String = "",
        val username: String = "",
        val width: Int = 0,
        val height: Int = 0,
    )

    data class CivFavorites(val models: List<CivModel>, val images: List<CivImage>)

    fun civDownload(bridge: String, versionId: Long, type: String, name: String) {
        val c = ctx()
        Cloud.civDownload(c, versionId, type, name, Store.account(c))
    }

    fun civDownloadState(bridge: String, versionId: Long): String =
        Cloud.civDownloadState(ctx(), versionId, Store.account(ctx()))

    // ---------- 容器内 Booru 画廊 / 提示词助手（经 Flask 后端转发，凭据只留容器） ----------

    data class PluginFlags(
        val gallery: Boolean = false,
        val llm: Boolean = false,
        val translation: Boolean = false,
    )

    data class BooruSource(
        val id: String,
        val name: String,
        val ratings: List<String> = emptyList(),
        val sorts: List<String> = emptyList(),
        val periods: List<String> = emptyList(),
    )

    data class BooruPost(
        val id: String = "",
        val source: String = "",
        val preview: String = "",
        val sample: String = "",
        val media: String = "",
        val postUrl: String = "",
        val width: Int = 0,
        val height: Int = 0,
        val rating: String = "",
        val score: Int = 0,
        val favCount: Int = 0,
        val tags: Map<String, List<String>> = emptyMap(),
    )

    data class BooruPage(
        val posts: List<BooruPost> = emptyList(),
        val nextCursor: String = "",
        val ended: Boolean = true,
        val warnings: List<String> = emptyList(),
    )

    private fun pluginError(o: JSONObject, fallback: String): IOException =
        IOException(o.optString("message", o.optString("error", fallback)).take(160))

    private fun booruPost(o: JSONObject): BooruPost {
        val tags = mutableMapOf<String, List<String>>()
        val t = o.optJSONObject("tags")
        if (t != null) {
            val ks = t.keys()
            while (ks.hasNext()) {
                val k = ks.next()
                val arr = t.optJSONArray(k) ?: continue
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) list.add(arr.optString(i))
                tags[k] = list
            }
        }
        return BooruPost(
            id = o.optString("postId"),
            source = o.optString("source"),
            preview = o.optString("previewUrl"),
            sample = o.optString("sampleUrl"),
            media = o.optString("mediaUrl"),
            postUrl = o.optString("postUrl"),
            width = o.optInt("width"),
            height = o.optInt("height"),
            rating = o.optString("rating"),
            score = o.optInt("score"),
            favCount = o.optInt("favCount"),
            tags = tags,
        )
    }

    private fun booruPage(o: JSONObject): BooruPage {
        val posts = mutableListOf<BooruPost>()
        val arr = o.optJSONArray("posts") ?: JSONArray()
        for (i in 0 until arr.length()) posts.add(booruPost(arr.optJSONObject(i) ?: JSONObject()))
        val warns = mutableListOf<String>()
        val wa = o.optJSONArray("warnings") ?: JSONArray()
        for (i in 0 until wa.length()) warns.add(wa.optString(i))
        return BooruPage(posts, o.optString("nextCursor"), o.optBoolean("ended", true), warns)
    }

    fun plugins(base: String): PluginFlags {
        val o = JSONObject(get(base, "/api/plugins"))
        return PluginFlags(
            o.optBoolean("gallery"), o.optBoolean("llm"), o.optBoolean("translation"),
        )
    }

    fun gallerySources(base: String): List<BooruSource> {
        val o = JSONObject(get(base, "/api/gallery/sources"))
        val out = mutableListOf<BooruSource>()
        val arr = o.optJSONArray("sources") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            fun strList(key: String): List<String> {
                val a = s.optJSONArray(key) ?: JSONArray()
                return (0 until a.length()).map { a.optString(it) }
            }
            out.add(
                BooruSource(
                    s.optString("source"),
                    s.optString("displayName", s.optString("source")),
                    strList("ratings"), strList("sortValues"), strList("rankingPeriods"),
                )
            )
        }
        return out
    }

    private fun galleryQuery(source: String, parts: List<String>): String {
        val p = mutableListOf("source=" + java.net.URLEncoder.encode(source, "UTF-8"))
        p.addAll(parts)
        return p.joinToString("&")
    }

    fun gallerySearch(
        base: String, source: String, query: String, rating: String,
        sort: String, cursor: String = "", limit: Int = 30, random: Boolean = false,
    ): BooruPage {
        val p = mutableListOf("limit=$limit")
        if (query.isNotBlank()) p.add("query=$query")
        if (rating.isNotBlank()) p.add("rating=$rating")
        if (sort.isNotBlank()) p.add("sort=$sort")
        if (cursor.isNotBlank()) p.add("cursor=$cursor")
        if (random) p.add("random=1")
        val o = JSONObject(get(base, "/api/gallery/search?" + galleryQuery(source, p)))
        if (o.has("error")) throw pluginError(o, "画廊搜索失败")
        return booruPage(o)
    }

    fun galleryRanking(
        base: String, source: String, period: String, rating: String,
        cursor: String = "", limit: Int = 30,
    ): BooruPage {
        val p = mutableListOf("limit=$limit")
        if (period.isNotBlank()) p.add("period=$period")
        if (rating.isNotBlank()) p.add("rating=$rating")
        if (cursor.isNotBlank()) p.add("cursor=$cursor")
        val o = JSONObject(get(base, "/api/gallery/ranking?" + galleryQuery(source, p)))
        if (o.has("error")) throw pluginError(o, "排行榜获取失败")
        return booruPage(o)
    }

    fun galleryDetail(base: String, source: String, postId: String): BooruPost {
        val o = JSONObject(
            get(base, "/api/gallery/detail?" + galleryQuery(source, listOf("postId=" + java.net.URLEncoder.encode(postId, "UTF-8"))))
        )
        if (o.has("error")) throw pluginError(o, "详情获取失败")
        return booruPost(o)
    }

    fun galleryMediaUrl(base: String, source: String, url: String): String {
        if (url.isBlank()) return ""
        return normalizeBase(base) + "/api/gallery/media?source=" +
            java.net.URLEncoder.encode(source, "UTF-8") + "&url=" +
            java.net.URLEncoder.encode(url, "UTF-8")
    }

    fun galleryTranslate(base: String, tags: List<String>): Map<String, String> {
        if (tags.isEmpty()) return emptyMap()
        val body = JSONObject().put("tags", JSONArray(tags)).toString()
        val o = JSONObject(post(base, "/api/gallery/translate", body))
        if (o.has("error")) throw pluginError(o, "标签汉化失败")
        val tr = o.optJSONObject("translations") ?: JSONObject()
        val out = mutableMapOf<String, String>()
        val ks = tr.keys()
        while (ks.hasNext()) {
            val k = ks.next()
            out[k] = tr.optString(k)
        }
        return out
    }

    fun llmExpand(base: String, prompt: String): String {
        val o = JSONObject(post(base, "/api/llm/expand", JSONObject().put("prompt", prompt).toString()))
        if (o.has("error")) throw pluginError(o, "扩写失败")
        return o.optString("text")
    }

    fun llmTranslate(base: String, text: String, from: String = "en", to: String = "zh"): String {
        val body = JSONObject().put("text", text).put("from", from).put("to", to).toString()
        val o = JSONObject(post(base, "/api/llm/translate", body))
        if (o.has("error")) throw pluginError(o, "翻译失败")
        return o.optString("text")
    }

    fun vlmAnalyze(base: String, imageUrl: String): String {
        val o = JSONObject(post(base, "/api/vlm/analyze", JSONObject().put("image_url", imageUrl).toString()))
        if (o.has("error")) throw pluginError(o, "图片分析失败")
        return o.optString("text")
    }
}
