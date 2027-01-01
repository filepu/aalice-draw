package com.aalice.draw

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * 手机端直连 Booru 画廊（不依赖容器/桥接）。
 *
 * 接口形状对齐容器内 ComfyUI-Aaalice-Nodes 的 booru-gallery 适配器：
 *  - danbooru:  /posts.json、/posts/{id}.json、/explore/posts/popular.json（可匿名）
 *  - safebooru: /index.php?page=dapi&s=post&q=index&json=1（可匿名）
 *  - aitag:     /api/ai_works_search、/api/rank/monthly/real、/api/work/{id}（可匿名）
 *  - gelbooru:  dapi 自 2025-06 起强制 api_key + user_id，App 不存凭据 → 只能走容器代理
 *
 * 直连失败时由调用方回落到容器 /api/gallery 代理。
 */
object Booru {
    val SOURCES = listOf(
        Api.BooruSource(
            "danbooru", "Danbooru",
            listOf("general", "sensitive", "questionable", "explicit"),
            listOf("latest", "score", "favcount"),
            listOf("day", "week", "month"),
        ),
        Api.BooruSource(
            "safebooru", "Safebooru",
            listOf("safe"),
            listOf("latest", "score"),
            emptyList(),
        ),
        Api.BooruSource(
            "aitag", "AI TAG",
            emptyList(),
            listOf("new"),
            listOf("month"),
        ),
        Api.BooruSource(
            "gelbooru", "Gelbooru",
            listOf("general", "sensitive", "questionable", "explicit"),
            listOf("latest", "score"),
            emptyList(),
        ),
    )

    // UA 按站点区分：danbooru 在 Cloudflare 后面，浏览器 UA 会触发人机验证（403 Just a moment），
    // 必须用非浏览器 UA；aitag 反之，需要浏览器 UA + Referer。
    private const val UA_APP = "StarDraw/1.20 (Android)"
    private const val UA_BROWSER = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String {
        val aiTag = url.contains("aitag.win")
        val b = Request.Builder().url(url)
            .header("User-Agent", if (aiTag) UA_BROWSER else UA_APP)
            .header("Accept", "application/json, */*")
        if (aiTag) b.header("Referer", "https://aitag.win/")
        val req = b.get().build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return body
        }
    }

    private fun normalizeQuery(q: String): String =
        q.trim().replace(Regex("[\\s,]+"), " ").trim()

    private fun splitTags(s: String): List<String> =
        s.split(Regex("[\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun pageNumber(cursor: String): Int = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1

    // ---------------- danbooru ----------------

    private fun danPost(o: JSONObject): Api.BooruPost {
        val id = o.optString("id")
        val preview = o.optString("preview_file_url").ifBlank { o.optString("large_file_url") }
        val sample = o.optString("large_file_url")
        val tags = linkedMapOf(
            "general" to splitTags(o.optString("tag_string_general")),
            "character" to splitTags(o.optString("tag_string_character")),
            "copyright" to splitTags(o.optString("tag_string_copyright")),
            "artist" to splitTags(o.optString("tag_string_artist")),
            "meta" to splitTags(o.optString("tag_string_meta")),
        ).filterValues { it.isNotEmpty() }
        return Api.BooruPost(
            id = id,
            source = "danbooru",
            preview = preview,
            sample = sample,
            media = o.optString("file_url"),
            postUrl = "https://danbooru.donmai.us/posts/$id",
            width = o.optInt("image_width"),
            height = o.optInt("image_height"),
            rating = o.optString("rating"),
            score = o.optInt("score"),
            favCount = o.optInt("fav_count"),
            tags = tags,
        )
    }

    private fun danbooruSearch(
        query: String, rating: String, sort: String, cursor: String, limit: Int, random: Boolean,
    ): Api.BooruPage {
        val page = pageNumber(cursor)
        val size = limit.coerceIn(1, 100)
        val parts = mutableListOf<String>()
        val nq = normalizeQuery(query)
        if (nq.isNotEmpty()) parts.add(nq)
        if (rating.isNotBlank()) parts.add("rating:$rating")
        if (random) {
            parts.add("random:$size")
        } else if (sort.isNotBlank() && sort != "latest") {
            parts.add("order:$sort")
        }
        val tags = parts.joinToString(" ")
        val url = "https://danbooru.donmai.us/posts.json?limit=$size&page=$page" +
            (if (tags.isNotBlank()) "&tags=" + enc(tags) else "")
        val body = get(url)
        if (body.isBlank()) return Api.BooruPage(emptyList(), "", true)
        val arr = JSONArray(body)
        val posts = mutableListOf<Api.BooruPost>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = danPost(o)
            if (p.id.isNotBlank() && p.preview.isNotBlank()) posts.add(p)
        }
        val ended = arr.length() < size || random
        return Api.BooruPage(posts, if (ended) "" else (page + 1).toString(), ended)
    }

    private fun danbooruRanking(period: String, cursor: String, limit: Int): Api.BooruPage {
        val page = pageNumber(cursor)
        val size = limit.coerceIn(1, 100)
        val scale = period.ifBlank { "day" }
        var url = "https://danbooru.donmai.us/explore/posts/popular.json?scale=$scale&page=$page&limit=$size"
        if (scale == "day") {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.add(Calendar.DAY_OF_YEAR, -1)
            val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(cal.time)
            url += "&date=$d"
        }
        val body = get(url)
        if (body.isBlank()) return Api.BooruPage(emptyList(), "", true)
        val arr = JSONArray(body)
        val posts = mutableListOf<Api.BooruPost>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = danPost(o)
            if (p.id.isNotBlank() && p.preview.isNotBlank()) posts.add(p)
        }
        val ended = arr.length() < size
        return Api.BooruPage(posts, if (ended) "" else (page + 1).toString(), ended)
    }

    private fun danbooruDetail(postId: String): Api.BooruPost {
        val o = JSONObject(get("https://danbooru.donmai.us/posts/$postId.json"))
        return danPost(o)
    }

    // ---------------- safebooru ----------------

    private fun safebooruPost(o: JSONObject): Api.BooruPost {
        val id = o.optString("id")
        val tags = splitTags(o.optString("tags"))
        return Api.BooruPost(
            id = id,
            source = "safebooru",
            preview = o.optString("preview_url").ifBlank { o.optString("sample_url") },
            sample = o.optString("sample_url"),
            media = o.optString("file_url"),
            postUrl = "https://safebooru.org/index.php?page=post&s=view&id=$id",
            width = o.optInt("width"),
            height = o.optInt("height"),
            rating = o.optString("rating", "safe"),
            score = o.optInt("score"),
            favCount = o.optInt("fav_count"),
            tags = if (tags.isEmpty()) emptyMap() else mapOf("general" to tags),
        )
    }

    private fun safebooruArray(body: String): JSONArray {
        val t = body.trim()
        if (t.isEmpty()) return JSONArray()
        if (t.startsWith("[")) return JSONArray(t)
        val o = JSONObject(t)
        return o.optJSONArray("post") ?: JSONArray()
    }

    private fun safebooruSearch(
        query: String, rating: String, sort: String, cursor: String, limit: Int, random: Boolean,
    ): Api.BooruPage {
        val page = pageNumber(cursor)
        val size = limit.coerceIn(1, 100)
        val parts = mutableListOf<String>()
        val nq = normalizeQuery(query)
        if (nq.isNotEmpty()) parts.add(nq)
        if (rating.isNotBlank()) parts.add("rating:$rating")
        if (random) parts.add("sort:random")
        else if (sort == "score") parts.add("sort:score")
        val tags = parts.joinToString(" ")
        val url = "https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1&limit=$size&pid=${page - 1}" +
            (if (tags.isNotBlank()) "&tags=" + enc(tags) else "")
        val arr = safebooruArray(get(url))
        val posts = mutableListOf<Api.BooruPost>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = safebooruPost(o)
            if (p.id.isNotBlank() && p.preview.isNotBlank()) posts.add(p)
        }
        val ended = arr.length() < size || random
        return Api.BooruPage(posts, if (ended) "" else (page + 1).toString(), ended)
    }

    private fun safebooruDetail(postId: String): Api.BooruPost {
        val url = "https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1&limit=1&id=$postId"
        val arr = safebooruArray(get(url))
        if (arr.length() == 0) throw IOException("未找到帖子 #$postId")
        return safebooruPost(arr.getJSONObject(0))
    }

    // ---------------- aitag ----------------

    private fun aitagPreview(o: JSONObject): String {
        val type = o.optString("AI_type").ifBlank { o.optString("ai_type") }.trim()
        val uid = o.optString("userId").ifBlank { o.optString("userid") }
        val id = o.optString("id")
        if (type.isEmpty() || uid.isEmpty() || id.isEmpty()) return ""
        return "https://ai-img.10118899.xyz/$type/$uid/${id}_p0.webp"
    }

    private fun aitagPost(o: JSONObject): Api.BooruPost {
        val id = o.optString("id")
        val pv = aitagPreview(o)
        return Api.BooruPost(
            id = id,
            source = "aitag",
            preview = pv,
            sample = pv,
            media = pv,
            postUrl = "https://aitag.win/i/$id",
            width = 1,
            height = 1,
            rating = "",
            score = 0,
            favCount = 0,
        )
    }

    private fun aitagPage(body: String, page: Int): Api.BooruPage {
        val o = JSONObject(body)
        val arr = o.optJSONArray("items") ?: JSONArray()
        val size = 60
        val posts = mutableListOf<Api.BooruPost>()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val p = aitagPost(it)
            if (p.id.isNotBlank() && p.preview.isNotBlank()) posts.add(p)
        }
        val total = o.optInt("total", 0)
        val ended = arr.length() < size || (total > 0 && page * size >= total)
        return Api.BooruPage(
            posts,
            if (ended) "" else (page + 1).toString(),
            ended,
            listOf("AI TAG 不提供分级与分类标签"),
        )
    }

    private fun aitagSearch(query: String, cursor: String): Api.BooruPage {
        val page = pageNumber(cursor)
        var url = "https://aitag.win/api/ai_works_search?page=$page&page_size=60"
        val q = query.trim()
        if (q.isNotEmpty()) url += "&q=" + enc(q)
        return aitagPage(get(url), page)
    }

    private fun aitagRanking(period: String, cursor: String): Api.BooruPage {
        if (period.isNotBlank() && period != "month") throw IOException("AI TAG 仅支持月榜")
        val page = pageNumber(cursor)
        return aitagPage(get("https://aitag.win/api/rank/monthly/real?page=$page&page_size=60"), page)
    }

    private fun aitagDetail(postId: String): Api.BooruPost {
        val o = JSONObject(get("https://aitag.win/api/work/$postId"))
        val work = o.optJSONObject("work") ?: throw IOException("未找到作品 #$postId")
        val base = aitagPost(work)
        val images = o.optJSONArray("images") ?: JSONArray()
        var imagePath = ""
        var prompt = ""
        for (i in 0 until images.length()) {
            val im = images.optJSONObject(i) ?: continue
            if (imagePath.isBlank()) imagePath = im.optString("image_path")
            if (prompt.isBlank()) prompt = im.optString("prompt_text")
            if (imagePath.isNotBlank() && prompt.isNotBlank()) break
        }
        val mediaUrl = if (imagePath.isNotBlank()) "https://ai-img.10118899.xyz/" + imagePath.trimStart('/') else base.preview
        val cleanPrompt = prompt.split(Regex("\\nSteps\\s*:", RegexOption.IGNORE_CASE)).firstOrNull().orEmpty()
        val tags = cleanPrompt.split(Regex("[,\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
        val pw = work.optString("width").toIntOrNull() ?: 0
        val ph = work.optString("height").toIntOrNull() ?: 0
        return base.copy(
            media = mediaUrl,
            preview = mediaUrl,
            sample = mediaUrl,
            width = if (pw > 0) pw else base.width,
            height = if (ph > 0) ph else base.height,
            tags = if (tags.isEmpty()) emptyMap() else mapOf("general" to tags),
        )
    }

    // ---------------- 统一入口 ----------------

    fun search(
        source: String, query: String, rating: String, sort: String,
        cursor: String = "", limit: Int = 30, random: Boolean = false,
    ): Api.BooruPage = when (source) {
        "danbooru" -> danbooruSearch(query, rating, sort, cursor, limit, random)
        "safebooru" -> safebooruSearch(query, rating, sort, cursor, limit, random)
        "aitag" -> aitagSearch(query, cursor)
        "gelbooru" -> throw IOException("Gelbooru 需要账号凭据，仅容器代理可用")
        else -> throw IOException("不支持的图源：$source")
    }

    fun ranking(source: String, period: String, cursor: String = "", limit: Int = 30): Api.BooruPage =
        when (source) {
            "danbooru" -> danbooruRanking(period, cursor, limit)
            "aitag" -> aitagRanking(period, cursor)
            "safebooru", "gelbooru" -> throw IOException("$source 暂不支持排行榜")
            else -> throw IOException("不支持的图源：$source")
        }

    fun detail(source: String, postId: String): Api.BooruPost = when (source) {
        "danbooru" -> danbooruDetail(postId)
        "safebooru" -> safebooruDetail(postId)
        "aitag" -> aitagDetail(postId)
        else -> throw IOException("$source 直连不支持详情")
    }
}
