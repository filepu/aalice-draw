package com.aalice.draw

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Booru 画廊（danbooru / safebooru / aitag；gelbooru 强制 API 凭据，App 不存凭据故不提供）。
 *
 * 浏览不依赖容器/桥接：手机先直连 Booru 站点（Booru.kt），失败才回落到容器
 * 的 /api/gallery 代理；缩略图同样先直连 CDN，失败再走容器媒体代理。
 * 只有「标签汉化」「AI 图片分析」这类需要 LLM 的能力才依赖容器在线。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryTab(
    server: String,
    bridge: String,
    onUsePrompt: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources = Booru.SOURCES
    var source by remember { mutableStateOf("danbooru") }
    var mode by remember { mutableStateOf(0) } // 0=搜索 1=排行
    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var rating by remember { mutableStateOf("general") }
    var sort by remember { mutableStateOf("latest") }
    var period by remember { mutableStateOf("day") }
    var random by remember { mutableStateOf(false) }
    var translateTags by remember { mutableStateOf(true) }
    var posts by remember { mutableStateOf<List<Api.BooruPost>>(emptyList()) }
    var cursor by remember { mutableStateOf("") }
    var ended by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var route by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<Api.BooruPost?>(null) }
    var detailZh by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var vlmText by remember { mutableStateOf("") }
    var busyLlm by remember { mutableStateOf(false) }
    var favIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var favVersion by remember { mutableStateOf(0) }

    val cur = sources.firstOrNull { it.id == source }

    fun load(reset: Boolean = true) {
        if (source == "favorites") {
            loading = false
            msg = ""
            return
        }
        if (loading) return
        val useCursor = if (reset) "" else cursor
        val useRandom = random && reset
        loading = true
        msg = ""
        scope.launch {
            try {
                var usedContainer = false
                var directErr: Exception? = null
                val page = withContext(Dispatchers.IO) {
                    val direct = try {
                        if (mode == 0) {
                            Booru.search(source, submittedQuery, rating, sort, useCursor, 30, useRandom)
                        } else {
                            Booru.ranking(source, period, useCursor, 30)
                        }
                    } catch (e: Exception) {
                        directErr = e
                        null
                    }
                    if (direct != null) {
                        direct
                    } else if (server.isNotBlank()) {
                        usedContainer = true
                        try {
                            if (mode == 0) {
                                Api.gallerySearch(server, source, submittedQuery, rating, sort, useCursor, 30, useRandom)
                            } else {
                                Api.galleryRanking(server, source, period, rating, useCursor, 30)
                            }
                        } catch (e: Exception) {
                            val d = directErr?.message?.take(40) ?: "?"
                            throw java.io.IOException("直连失败($d)；容器代理也失败(${e.message?.take(40)})")
                        }
                    } else {
                        throw directErr ?: java.io.IOException("加载失败")
                    }
                }
                route = if (usedContainer) "容器代理" else "直连"
                posts = if (reset) page.posts else posts + page.posts
                cursor = page.nextCursor
                ended = page.ended || page.nextCursor.isBlank() || (mode == 0 && random)
                msg = page.warnings.firstOrNull().orEmpty()
            } catch (e: Exception) {
                msg = if (reset) "加载失败：${e.message?.take(90)}" else "加载更多失败：${e.message?.take(60)}"
            } finally {
                loading = false
            }
        }
    }

    fun loadDetail(post: Api.BooruPost) {
        detail = post
        detailZh = emptyMap()
        vlmText = ""
        if (post.tags.isEmpty() && post.id.isNotBlank()) {
            scope.launch {
                try {
                    val d = withContext(Dispatchers.IO) {
                        try {
                            Booru.detail(post.source, post.id)
                        } catch (e: Exception) {
                            if (server.isBlank()) throw e
                            Api.galleryDetail(server, post.source, post.id)
                        }
                    }
                    detail = d
                } catch (e: Exception) {
                    onToast("详情失败：${e.message?.take(50)}")
                }
            }
        }
    }

    fun translateDetail(post: Api.BooruPost) {
        val all = post.tags.values.flatten().distinct()
        if (all.isEmpty()) {
            onToast("无标签")
            return
        }
        if (server.isBlank()) {
            onToast("标签汉化需要容器在线")
            return
        }
        scope.launch {
            try {
                detailZh = withContext(Dispatchers.IO) { Api.galleryTranslate(server, all.take(80)) }
            } catch (e: Exception) {
                onToast("汉化失败：${e.message?.take(50)}")
            }
        }
    }

    fun analyze(post: Api.BooruPost) {
        if (server.isBlank()) {
            onToast("AI 分析需要容器在线")
            return
        }
        val img = post.preview.ifBlank { post.sample }.ifBlank { post.media }
        if (img.isBlank()) {
            onToast("无图片地址")
            return
        }
        busyLlm = true
        scope.launch {
            try {
                vlmText = withContext(Dispatchers.IO) { Api.vlmAnalyze(server, img) }
            } catch (e: Exception) {
                onToast("分析失败：${e.message?.take(60)}")
            } finally {
                busyLlm = false
            }
        }
    }

    fun toggleFavorite(p: Api.BooruPost) {
        scope.launch {
            val key = favKey(p)
            val (ms, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            if (imgs.any { it.optLong("id") == key }) {
                val kept = imgs.filterNot { it.optLong("id") == key }
                withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, ms, kept) }
                favIds = kept.map { it.optLong("id") }.toSet()
                onToast("已移出自选")
            } else {
                val img = Api.CivImage(
                    id = key,
                    url = detailUrl(p),
                    prompt = promptTags(p),
                    modelId = 0,
                    baseModel = "画廊 · ${p.source.uppercase()}",
                    username = "",
                    width = p.width,
                    height = p.height,
                )
                imgs.add(imageJson(img).put("fromGallery", true))
                withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, ms, imgs) }
                favIds = imgs.map { it.optLong("id") }.toSet()
                onToast("已加入自选")
            }
            favVersion++
        }
    }

    LaunchedEffect(Unit) {
        favIds = withContext(Dispatchers.IO) {
            Civ.loadFavorites(ctx).second.map { it.optLong("id") }.toSet()
        }
        posts = emptyList()
        msg = ""
        route = ""
        rating = cur?.ratings?.firstOrNull().orEmpty()
        sort = cur?.sorts?.firstOrNull().orEmpty()
        period = cur?.periods?.firstOrNull().orEmpty()
        load(true)
    }

    var filtersOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // 图源：单行横向滚动
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (s in sources) {
                    CompactChip(s.name, source == s.id) {
                        source = s.id
                        rating = s.ratings.firstOrNull().orEmpty()
                        sort = s.sorts.firstOrNull().orEmpty()
                        period = s.periods.firstOrNull().orEmpty()
                        random = false
                        posts = emptyList()
                        load(true)
                    }
                }
            }
            if (source != "favorites") {
                // 搜索框 / 排行周期 + 切换 + 筛选 + 刷新
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (mode == 0) {
                        Row(
                            Modifier.weight(1f).height(34.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(17.dp))
                                .padding(start = 12.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.weight(1f),
                                decorationBox = { inner ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (query.isEmpty()) {
                                            Text(
                                                "标签 / 关键词",
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                            )
                                        }
                                        inner()
                                    }
                                },
                            )
                            IconButton(
                                onClick = {
                                    submittedQuery = query.trim()
                                    posts = emptyList()
                                    load(true)
                                },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(Icons.Filled.Search, contentDescription = "搜索", modifier = Modifier.size(17.dp))
                            }
                        }
                    } else {
                        Row(
                            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val periods = cur?.periods?.ifEmpty { listOf("day", "week", "month") }
                                ?: listOf("day", "week", "month")
                            periods.forEach { p ->
                                CompactChip(p, period == p) {
                                    period = p
                                    posts = emptyList()
                                    load(true)
                                }
                            }
                        }
                    }
                    CompactChip(if (mode == 0) "排行" else "搜索", mode == 1) {
                        mode = if (mode == 0) 1 else 0
                        posts = emptyList()
                        load(true)
                    }
                    if (mode == 0) {
                        CompactChip("筛选", filtersOpen) { filtersOpen = !filtersOpen }
                    }
                    IconButton(
                        onClick = { posts = emptyList(); load(true) },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新", modifier = Modifier.size(17.dp))
                    }
                }
                // 高级筛选：默认折叠，点「筛选」才展开
                if (filtersOpen && mode == 0) {
                    val ratings = cur?.ratings.orEmpty()
                    if (ratings.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ratings.take(4).forEach { r ->
                                CompactChip(r.take(1).uppercase(), rating == r) {
                                    rating = r
                                    posts = emptyList()
                                    load(true)
                                }
                            }
                            if (source == "danbooru") {
                                CompactChip("随机", random) {
                                    random = !random
                                    posts = emptyList()
                                    load(true)
                                }
                            }
                        }
                    }
                    val sorts = cur?.sorts?.take(3) ?: listOf("latest", "score")
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        sorts.forEach { s ->
                            CompactChip(s, sort == s) {
                                sort = s
                                posts = emptyList()
                                load(true)
                            }
                        }
                        CompactChip("详情汉化", translateTags) { translateTags = !translateTags }
                    }
                }
            }
            if (msg.isNotBlank() || route.isNotBlank()) {
                Text(
                    listOf(
                        if (route.isNotBlank()) "线路：$route" else "",
                        msg,
                    ).filter { it.isNotBlank() }.joinToString(" · "),
                    fontSize = 10.sp,
                    color = if (msg.isNotBlank()) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    maxLines = 2,
                )
            }
        }

        if (source == "favorites") {
            FavoritesFeed(bridge, server, favVersion, onToast, onUsePrompt)
        } else {
            Box(Modifier.fillMaxSize()) {
                if (posts.isEmpty() && loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                }
            } else if (posts.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("暂无内容", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { load(true) }) { Text("加载") }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(posts.size) { idx ->
                        val p = posts[idx]
                        Card(
                            modifier = Modifier.clickable { loadDetail(p) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column {
                                GalleryImage(
                                    server = server, source = p.source, url = gridUrl(p),
                                    modifier = Modifier.fillMaxWidth().height(170.dp),
                                    scale = ContentScale.Crop,
                                )
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        p.rating.uppercase(), fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                    )
                                    Text(
                                        "♥ ${p.favCount}", fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                    )
                                }
                            }
                        }
                        LaunchedEffect(idx, ended, loading) {
                            if (idx == posts.size - 1 && !ended && !loading) load(false)
                        }
                    }
                }
            }
            }
        }
    }

    val d = detail
    if (d != null) {
        AlertDialog(
            onDismissRequest = { detail = null },
            title = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${d.source.uppercase()} #${d.id}", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { toggleFavorite(d) }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (favIds.contains(favKey(d))) Icons.Filled.Star else Icons.Outlined.Star,
                            contentDescription = "自选",
                            tint = if (favIds.contains(favKey(d))) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GalleryImage(
                        server = server, source = d.source,
                        url = detailUrl(d),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 360.dp),
                        scale = ContentScale.Fit,
                    )
                    Text("${d.width}×${d.height} · ${d.rating.uppercase()} · ♥ ${d.favCount}", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    val groups = d.tags.filter { (k, v) -> k != "artist" && v.isNotEmpty() }
                    if (groups.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("标签", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            TextButton(onClick = { translateDetail(d) }, contentPadding = PaddingValues(2.dp)) {
                                Text(if (detailZh.isEmpty()) "汉化" else "重新汉化", fontSize = 11.sp)
                            }
                        }
                        for ((cat, tags) in groups) {
                            Text(cat, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary)
                            Text(
                                tags.joinToString(", ") { t ->
                                    val zh = detailZh[t].orEmpty()
                                    if (translateTags && zh.isNotBlank() && zh != t) "$zh ($t)" else t
                                },
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (vlmText.isNotBlank()) {
                        Text("AI 图片分析", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(vlmText, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = {
                                onUsePrompt((vlmText + ", " + promptTags(d)).trim(',', ' '))
                                detail = null
                            }) { Text("分析+标签画图", fontSize = 11.sp) }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { analyze(d) }, enabled = !busyLlm) {
                        Text(if (busyLlm) "分析中…" else "AI 分析", fontSize = 11.sp)
                    }
                    TextButton(onClick = {
                        onUsePrompt(promptTags(d))
                        detail = null
                    }) { Text("标签画图") }
                    TextButton(onClick = { detail = null }) { Text("关闭") }
                }
            },
        )
    }
}

/** 紧凑型筛选胶囊：比 Material FilterChip 矮很多，省出画廊浏览空间。 */
@Composable
private fun CompactChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(50),
        color = bg,
        contentColor = fg,
        modifier = Modifier.height(30.dp).clickable(onClick = onClick),
    ) {
        Box(Modifier.padding(horizontal = 11.dp), contentAlignment = Alignment.Center) {
            Text(text, fontSize = 12.sp, maxLines = 1)
        }
    }
}

/** 画廊图片：先直连 CDN（有本地磁盘缓存），失败且容器可用时再走容器媒体代理。 */
@Composable
fun GalleryImage(
    server: String,
    source: String,
    url: String,
    modifier: Modifier,
    scale: ContentScale = ContentScale.Crop,
) {
    val ctx = LocalContext.current
    var retry by remember(url, server) { mutableStateOf(0) }
    var failed by remember(url, server) { mutableStateOf(false) }
    val bmp by produceState<Bitmap?>(initialValue = null, url, server, retry) {
        failed = false
        if (url.isBlank()) {
            failed = true
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                Civ.image(ctx, url, "") ?: run {
                    if (server.isNotBlank()) {
                        Civ.image(ctx, Api.galleryMediaUrl(server, source, url), "")
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
        if (value == null) failed = true
    }
    when {
        bmp != null -> Image(bmp!!.asImageBitmap(), contentDescription = null, modifier = modifier, contentScale = scale)
        failed -> Box(modifier.clickable { retry += 1 }, contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.BrokenImage,
                contentDescription = "加载失败，点按重试",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        else -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
}

/** 网格用 sample（约 512~1024px），没有才退回 180px 预览。 */
private fun gridUrl(p: Api.BooruPost): String = p.sample.ifBlank { p.preview }

/** 详情用原图（media），失败自动回退 sample / preview。 */
private fun detailUrl(p: Api.BooruPost): String =
    p.media.ifBlank { p.sample }.ifBlank { p.preview }

/** 画廊帖子在自选收藏里的稳定 ID（与 Civitai 图片 ID 区分开）。 */
private fun favKey(p: Api.BooruPost): Long = ("${p.source}:${p.id}").hashCode().toLong()

private fun promptTags(p: Api.BooruPost): String {
    val order = listOf("character", "copyright", "general", "meta")
    val out = mutableListOf<String>()
    for (k in order) p.tags[k]?.let { out.addAll(it) }
    (p.tags.keys - order.toSet()).forEach { k -> p.tags[k]?.let { out.addAll(it) } }
    return out.distinct().joinToString(", ")
}
