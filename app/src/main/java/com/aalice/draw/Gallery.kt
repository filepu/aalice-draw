package com.aalice.draw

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Booru 画廊（danbooru / gelbooru / safebooru / aitag）。
 *
 * 走容器内 ComfyUI 插件的 /aaalice/booru-gallery/*，由 Flask 后端转发：
 *  - 容器出站必须带 mihomo 代理，否则画廊全挂；
 *  - 缩略图走 /api/gallery/media 的磁盘缓存代理，手机只连容器链接；
 *  - 标签汉化走 autocomplete-plus，密钥只在容器本地。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryTab(
    server: String,
    onUsePrompt: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sources by remember { mutableStateOf<List<Api.BooruSource>>(emptyList()) }
    var source by remember { mutableStateOf("danbooru") }
    var mode by remember { mutableStateOf(0) } // 0=搜索 1=排行
    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }
    var rating by remember { mutableStateOf("g") }
    var sort by remember { mutableStateOf("latest") }
    var period by remember { mutableStateOf("day") }
    var random by remember { mutableStateOf(false) }
    var translateTags by remember { mutableStateOf(true) }
    var posts by remember { mutableStateOf<List<Api.BooruPost>>(emptyList()) }
    var cursor by remember { mutableStateOf("") }
    var ended by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<Api.BooruPost?>(null) }
    var detailZh by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var vlmText by remember { mutableStateOf("") }
    var busyLlm by remember { mutableStateOf(false) }

    val cur = sources.firstOrNull { it.id == source }

    fun load(reset: Boolean = true) {
        if (server.isBlank()) {
            msg = "未设置服务器，请先在「云服务」获取链接"
            return
        }
        if (loading) return
        val useCursor = if (reset) "" else cursor
        loading = true
        msg = ""
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    if (mode == 0) {
                        Api.gallerySearch(
                            server, source, submittedQuery, rating, sort,
                            useCursor, random = random && reset,
                        )
                    } else {
                        Api.galleryRanking(server, source, period, rating, useCursor)
                    }
                }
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
                    val d = withContext(Dispatchers.IO) { Api.galleryDetail(server, post.source, post.id) }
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
        scope.launch {
            try {
                detailZh = withContext(Dispatchers.IO) { Api.galleryTranslate(server, all.take(80)) }
            } catch (e: Exception) {
                onToast("汉化失败：${e.message?.take(50)}")
            }
        }
    }

    fun analyze(post: Api.BooruPost) {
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

    LaunchedEffect(server) {
        sources = emptyList()
        posts = emptyList()
        msg = ""
        if (server.isBlank()) return@LaunchedEffect
        try {
            val list = withContext(Dispatchers.IO) { Api.gallerySources(server) }
            sources = list
            if (list.isNotEmpty() && list.none { it.id == source }) {
                source = list.first().id
            }
            cur?.ratings?.let { rs -> if (rs.isNotEmpty() && !rs.contains(rating)) rating = rs.first() }
            cur?.sorts?.let { ss -> if (ss.isNotEmpty() && !ss.contains(sort)) sort = ss.first() }
            cur?.periods?.let { ps -> if (ps.isNotEmpty() && !ps.contains(period)) period = ps.first() }
            load(true)
        } catch (e: Exception) {
            msg = "画廊不可用：${e.message?.take(80)}"
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 图源
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val list = sources.ifEmpty { listOf(Api.BooruSource("danbooru", "danbooru")) }
                for (s in list) {
                    FilterChip(
                        selected = source == s.id,
                        onClick = {
                            source = s.id
                            rating = if (s.ratings.contains("g")) "g" else s.ratings.firstOrNull().orEmpty()
                            sort = s.sorts.firstOrNull().orEmpty()
                            period = s.periods.firstOrNull().orEmpty()
                            posts = emptyList()
                            load(true)
                        },
                        label = { Text(s.name, fontSize = 11.sp, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            // 搜索 / 排行
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = mode == 0, onClick = { mode = 0; if (posts.isEmpty()) load(true) },
                    label = { Text("搜索", fontSize = 12.sp) }, modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = mode == 1, onClick = { mode = 1; posts = emptyList(); load(true) },
                    label = { Text("排行", fontSize = 12.sp) }, modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = translateTags, onClick = { translateTags = !translateTags },
                    label = { Text("汉化", fontSize = 12.sp) }, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { posts = emptyList(); load(true) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp))
                }
            }
            if (mode == 0) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text("标签 / 关键词") },
                        placeholder = { Text("neuro-sama") },
                    )
                    Spacer(Modifier.width(6.dp))
                    Button(onClick = {
                        submittedQuery = query.trim()
                        posts = emptyList()
                        load(true)
                    }) {
                        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("搜", fontSize = 12.sp)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (cur?.ratings ?: listOf("g", "s")).take(4).forEach { r ->
                        FilterChip(
                            selected = rating == r, onClick = { rating = r; posts = emptyList(); load(true) },
                            label = { Text(r.uppercase(), fontSize = 11.sp) }, modifier = Modifier.weight(1f),
                        )
                    }
                    FilterChip(
                        selected = random, onClick = { random = !random; posts = emptyList(); load(true) },
                        label = { Text("随机", fontSize = 11.sp) }, modifier = Modifier.weight(1f),
                    )
                }
                val sorts = cur?.sorts?.take(3) ?: listOf("latest", "score")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sorts.forEach { s ->
                        FilterChip(
                            selected = sort == s,
                            onClick = { sort = s; posts = emptyList(); load(true) },
                            label = { Text(s, fontSize = 11.sp, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                val periods = cur?.periods?.ifEmpty { listOf("day", "week", "month") } ?: listOf("day", "week", "month")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    periods.forEach { p ->
                        FilterChip(
                            selected = period == p,
                            onClick = { period = p; posts = emptyList(); load(true) },
                            label = { Text(p, fontSize = 11.sp) }, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (msg.isNotBlank()) {
                Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, maxLines = 2)
            }
        }

        Box(Modifier.fillMaxSize()) {
            if (posts.isEmpty() && loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                }
            } else if (posts.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("暂无内容", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                        if (server.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { load(true) }) { Text("加载") }
                        }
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
                        val thumb = Api.galleryMediaUrl(server, p.source, p.preview)
                        Card(
                            modifier = Modifier.clickable { loadDetail(p) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        ) {
                            Column {
                                CivImage(
                                    bridge = "", path = thumb,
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

    val d = detail
    if (d != null) {
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text("${d.source.uppercase()} #${d.id}", fontSize = 14.sp) },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val img = Api.galleryMediaUrl(server, d.source, d.preview.ifBlank { d.sample }.ifBlank { d.media })
                    CivImage(
                        bridge = "", path = img,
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

private fun promptTags(p: Api.BooruPost): String {
    val order = listOf("character", "copyright", "general", "meta")
    val out = mutableListOf<String>()
    for (k in order) p.tags[k]?.let { out.addAll(it) }
    (p.tags.keys - order.toSet()).forEach { k -> p.tags[k]?.let { out.addAll(it) } }
    return out.distinct().joinToString(", ")
}
