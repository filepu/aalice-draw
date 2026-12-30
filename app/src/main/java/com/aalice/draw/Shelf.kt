package com.aalice.draw

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object ImgCache {
    val map = ConcurrentHashMap<String, Bitmap>()
}

/**
 * 书架图片：内存 -> 磁盘 -> 直连 CDN -> 桥接代理，逐级回落。
 * 断网时仍能显示已缓存的图，不会变成空白。
 */
@Composable
fun CivImage(bridge: String, path: String, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = path, key2 = bridge) {
        value = ImgCache.map[path]
        if (value == null && path.isNotBlank()) {
            value = withContext(Dispatchers.IO) {
                try {
                    Civ.image(ctx, path, bridge)
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
    if (bmp != null) {
        Image(bmp!!.asImageBitmap(), contentDescription = null, modifier = modifier, contentScale = scale)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
}

fun modelJson(m: Api.CivModel): JSONObject {
    val o = JSONObject()
        .put("id", m.id).put("name", m.name).put("type", m.type)
        .put("creator", m.creator).put("downloads", m.downloads).put("likes", m.likes)
        .put("cover", m.cover)
    val arr = JSONArray()
    for (v in m.versions) {
        val ia = JSONArray()
        for (im in v.images) ia.put(im)
        arr.put(JSONObject()
            .put("id", v.id).put("name", v.name).put("baseModel", v.baseModel)
            .put("fileName", v.fileName).put("sizeKB", v.sizeMB * 1024.0).put("images", ia))
    }
    return o.put("versions", arr)
}

fun modelFrom(o: JSONObject): Api.CivModel {
    val vers = mutableListOf<Api.CivVersion>()
    val va = o.optJSONArray("versions") ?: JSONArray()
    for (i in 0 until va.length()) {
        val v = va.optJSONObject(i) ?: continue
        val ia = v.optJSONArray("images") ?: JSONArray()
        val imgs = (0 until ia.length()).map { ia.optString(it) }
        vers.add(Api.CivVersion(v.optLong("id"), v.optString("name"),
            v.optString("baseModel"), v.optString("fileName"),
            v.optDouble("sizeKB", 0.0) / 1024.0, imgs))
    }
    return Api.CivModel(o.optLong("id"), o.optString("name"), o.optString("type"),
        o.optString("creator"), o.optLong("downloads"), o.optLong("likes"),
        o.optString("cover"), vers)
}

fun imageJson(i: Api.CivImage): JSONObject = JSONObject()
    .put("id", i.id).put("url", i.url).put("prompt", i.prompt).put("modelId", i.modelId)
    .put("baseModel", i.baseModel).put("username", i.username)
    .put("width", i.width).put("height", i.height)

fun imageFrom(o: JSONObject): Api.CivImage = Api.CivImage(
    o.optLong("id"), o.optString("url"), o.optString("prompt"), o.optLong("modelId"),
    o.optString("baseModel"), o.optString("username"), o.optInt("width"), o.optInt("height"))

// 书架收藏的 LoRA：key=容器文件名（提交画图用），label=显示名，versionId=下载用
data class ShelfLora(val key: String, val label: String, val versionId: Long)

// ---------------- 书架（模型，默认自选） ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelShelf(
    bridge: String,
    searchActive: Boolean,
    onSearchActiveChange: (Boolean) -> Unit,
    onToast: (String) -> Unit,
    onOpenDraw: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var types by remember { mutableStateOf("") }
    var feed by remember { mutableStateOf<List<Api.CivModel>>(emptyList()) }
    var favs by remember { mutableStateOf<List<Api.CivModel>>(emptyList()) }
    var favIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var nextCursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var cachedAt by remember { mutableStateOf(0L) }
    var detail by remember { mutableStateOf<Api.CivModel?>(null) }
    // 网格状态提升到这里，进详情再返回时保留滚动位置
    val favState = rememberLazyGridState()
    val feedState = rememberLazyGridState()

    fun loadFavs() {
        scope.launch {
            val (ms, _) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            favs = ms.map { modelFrom(it) }
            favIds = favs.map { it.id }.toSet()
        }
    }

    // 缓存优先：先渲染本地缓存，再尝试网络刷新
    fun loadFromCache() {
        scope.launch {
            val (items, cursor, ts) = withContext(Dispatchers.IO) {
                Civ.loadCache(ctx, "models_${types}_${query.trim()}")
            }
            if (items.isNotEmpty()) {
                feed = items.map { modelFrom(it) }
                nextCursor = cursor
                hasMore = cursor.isNotBlank()
                cachedAt = ts
            }
        }
    }

    fun loadFeed(cur: String, append: Boolean) {
        if (loading) return
        loading = true
        error = ""
        scope.launch {
            try {
                val (items, next) = withContext(Dispatchers.IO) {
                    Civ.fetchModels(query, types, cur)
                }
                feed = if (append) {
                    feed + items.filter { n -> feed.none { it.id == n.id } }
                } else items
                nextCursor = next
                hasMore = next.isNotBlank()
                cachedAt = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    Civ.saveCache(ctx, "models_${types}_${query.trim()}",
                        feed.map { modelJson(it) }, nextCursor)
                }
            } catch (e: Exception) {
                // 网络失败：保留缓存内容，只提示
                if (feed.isEmpty()) {
                    error = e.message?.take(60) ?: "离线"
                } else {
                    error = "离线，显示缓存"
                }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { loadFavs() }

    LaunchedEffect(searchActive, query, types) {
        if (!searchActive) return@LaunchedEffect
        loadFromCache()
        loadFeed("", false)
    }

    val feedAtEnd by remember {
        derivedStateOf {
            val info = feedState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(feedAtEnd, hasMore, loading) {
        if (searchActive && feedAtEnd && hasMore && !loading) loadFeed(nextCursor, true)
    }

    fun addFav(m: Api.CivModel) {
        if (favIds.contains(m.id)) {
            onToast("已在自选")
            return
        }
        scope.launch {
            val (ms, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            if (!ms.any { it.optLong("id") == m.id }) ms.add(modelJson(m))
            withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, ms, imgs) }
            loadFavs()
            onToast("已加入自选")
        }
    }

    fun removeFav(m: Api.CivModel) {
        scope.launch {
            val (ms, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            val kept = ms.filterNot { it.optLong("id") == m.id }
            withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, kept, imgs) }
            loadFavs()
        }
    }

    androidx.activity.compose.BackHandler(enabled = detail != null) { detail = null }
    androidx.activity.compose.BackHandler(enabled = detail == null && searchActive) {
        onSearchActiveChange(false)
    }

    val dm = detail
    if (dm != null) {
        ModelDetail(
            bridge, dm, favIds.contains(dm.id),
            onBack = { detail = null },
            onFav = { if (favIds.contains(dm.id)) removeFav(dm) else addFav(dm) },
            onDone = { onToast("已下载"); detail = null; onOpenDraw() },
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (searchActive) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                singleLine = true,
                placeholder = { Text("搜索模型", fontSize = 13.sp) },
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                for ((id, label) in listOf("" to "全部", "LORA" to "LoRA", "Checkpoint" to "底模")) {
                    FilterChip(
                        selected = types == id,
                        onClick = { types = id },
                        label = { Text(label, fontSize = 11.sp) },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                }
            }
            if (error.isNotBlank()) {
                Text(error, Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            } else if (cachedAt > 0 && !loading) {
                Text("缓存 · " + timeAgo(cachedAt), Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
            }
            LazyVerticalGrid(
                state = feedState,
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(feed, key = { "m${it.id}" }) { m ->
                    ModelCard(bridge, m, favIds.contains(m.id),
                        onClick = { detail = m }, onLong = { addFav(m) })
                }
                if (loading || hasMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        } else {
            if (favs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("空", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            } else {
                LazyVerticalGrid(
                    state = favState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(favs, key = { "m${it.id}" }) { m ->
                        ModelCard(bridge, m, true,
                            onClick = { detail = m }, onLong = { removeFav(m) })
                    }
                }
            }
        }
    }
}

// ---------------- 图片流 ----------------

@Composable
fun ImageFeed(
    bridge: String,
    savedActive: Boolean,
    onToast: (String) -> Unit,
    onUsePrompt: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<List<Api.CivImage>>(emptyList()) }
    var favs by remember { mutableStateOf<List<Api.CivImage>>(emptyList()) }
    var favIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var nextCursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var cachedAt by remember { mutableStateOf(0L) }
    var bigImage by remember { mutableStateOf<Api.CivImage?>(null) }
    val feedState = rememberLazyGridState()
    val favState = rememberLazyGridState()

    fun loadFavs() {
        scope.launch {
            val (_, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            favs = imgs.map { imageFrom(it) }
            favIds = favs.map { it.id }.toSet()
        }
    }

    fun loadFromCache() {
        scope.launch {
            val (items, cursor, ts) = withContext(Dispatchers.IO) { Civ.loadCache(ctx, "images") }
            if (items.isNotEmpty()) {
                feed = items.map { imageFrom(it) }
                nextCursor = cursor
                hasMore = cursor.isNotBlank()
                cachedAt = ts
            }
        }
    }

    fun loadFeed(cur: String, append: Boolean) {
        if (loading) return
        loading = true
        error = ""
        scope.launch {
            try {
                val (items, next) = withContext(Dispatchers.IO) { Civ.fetchImages(cur) }
                feed = if (append) {
                    feed + items.filter { n -> feed.none { it.id == n.id } }
                } else items
                nextCursor = next
                hasMore = next.isNotBlank()
                cachedAt = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    Civ.saveCache(ctx, "images", feed.map { imageJson(it) }, nextCursor)
                }
            } catch (e: Exception) {
                if (feed.isEmpty()) {
                    error = e.message?.take(60) ?: "离线"
                } else {
                    error = "离线，显示缓存"
                }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        loadFavs()
        loadFromCache()
        loadFeed("", false)
    }

    val feedAtEnd by remember {
        derivedStateOf {
            val info = feedState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(feedAtEnd, hasMore, loading) {
        if (!savedActive && feedAtEnd && hasMore && !loading) loadFeed(nextCursor, true)
    }

    fun addFav(i: Api.CivImage) {
        if (favIds.contains(i.id)) {
            onToast("已在自选")
            return
        }
        scope.launch {
            val (ms, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            if (!imgs.any { it.optLong("id") == i.id }) imgs.add(imageJson(i))
            withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, ms, imgs) }
            loadFavs()
            onToast("已加入自选")
        }
    }

    fun removeFav(i: Api.CivImage) {
        scope.launch {
            val (ms, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            val kept = imgs.filterNot { it.optLong("id") == i.id }
            withContext(Dispatchers.IO) { Civ.saveFavorites(ctx, ms, kept) }
            loadFavs()
        }
    }

    androidx.activity.compose.BackHandler(enabled = bigImage != null) { bigImage = null }

    val bi = bigImage
    if (bi != null) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { bigImage = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
                IconButton(onClick = { if (favIds.contains(bi.id)) removeFav(bi) else addFav(bi) }) {
                    Icon(
                        if (favIds.contains(bi.id)) Icons.Filled.Star else Icons.Outlined.Star,
                        contentDescription = null,
                    )
                }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CivImage(bridge, bi.url, Modifier.fillMaxWidth().height(380.dp), ContentScale.Fit)
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (bi.prompt.isNotBlank()) {
                        Text(bi.prompt, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f))
                    } else {
                        Text("无提示词", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildString {
                                if (bi.baseModel.isNotBlank()) append(bi.baseModel)
                                if (bi.username.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(bi.username)
                                }
                                if (bi.width > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append("${bi.width}×${bi.height}")
                                }
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            modifier = Modifier.weight(1f),
                        )
                        if (bi.prompt.isNotBlank()) {
                            TextButton(onClick = { onUsePrompt(bi.prompt) }) {
                                Text("用此提示词画图", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (error.isNotBlank()) {
            Text(error, Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        } else if (cachedAt > 0 && !loading) {
            Text("缓存 · " + timeAgo(cachedAt), Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
        }
        if (savedActive) {
            if (favs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("空", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            } else {
                LazyVerticalGrid(
                    state = favState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(favs, key = { "i${it.id}" }) { i ->
                        ImageCard(bridge, i, true, onClick = { bigImage = i }, onLong = { removeFav(i) })
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                state = feedState,
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(feed, key = { "i${it.id}" }) { i ->
                    ImageCard(bridge, i, favIds.contains(i.id),
                        onClick = { bigImage = i }, onLong = { addFav(i) })
                }
                if (loading || hasMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ModelCard(
    bridge: String, m: Api.CivModel, fav: Boolean,
    onClick: () -> Unit, onLong: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        Column {
            if (m.cover.isNotBlank()) {
                CivImage(bridge, m.cover, Modifier.fillMaxWidth().aspectRatio(1f))
            } else {
                Box(Modifier.fillMaxWidth().aspectRatio(1f))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    m.name,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (fav) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageCard(
    bridge: String, i: Api.CivImage, fav: Boolean,
    onClick: () -> Unit, onLong: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        Box {
            CivImage(bridge, i.url, Modifier.fillMaxWidth().aspectRatio(0.8f))
            if (fav) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp),
                )
            }
        }
    }
}

@Composable
fun ModelDetail(
    bridge: String,
    m: Api.CivModel,
    fav: Boolean,
    onBack: () -> Unit,
    onFav: () -> Unit,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var ver by remember { mutableStateOf(m.versions.firstOrNull()) }
    var state by remember { mutableStateOf("") }
    val cover = ver?.images?.firstOrNull() ?: m.cover

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            }
            IconButton(onClick = onFav) {
                Icon(if (fav) Icons.Filled.Star else Icons.Outlined.Star, contentDescription = null)
            }
        }
        if (cover.isNotBlank()) {
            CivImage(bridge, cover, Modifier.fillMaxWidth().height(320.dp), ContentScale.Fit)
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.name, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("${m.type} · ${m.creator} · ${m.downloads / 1000}k", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            for (v in m.versions) {
                FilterChip(
                    selected = ver?.id == v.id,
                    onClick = { ver = v },
                    label = { Text("${v.name} · ${v.sizeMB.toInt()}MB", fontSize = 11.sp) },
                )
            }
            Button(
                onClick = {
                    val v = ver ?: return@Button
                    state = "下载中"
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                Api.civDownload(bridge, v.id, m.type, m.name)
                            }
                            var ticks = 0
                            while (isActive) {
                                delay(3000)
                                val s = withContext(Dispatchers.IO) { Api.civDownloadState(bridge, v.id) }
                                if (s == "done") { onDone(); break }
                                if (s == "error") { state = "失败"; break }
                                ticks++
                                if (ticks > 120) { state = "超时"; break }
                            }
                        } catch (e: Exception) {
                            state = e.message?.take(60) ?: "失败"
                        }
                    }
                },
                enabled = ver != null && state != "下载中",
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (state == "下载中") "下载中" else "下载到容器", fontWeight = FontWeight.Bold)
            }
            if (state.isNotBlank() && state != "下载中") {
                Text(state, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

// 反推用：取回 Civitai 原始图片地址
fun originalImageUrl(path: String): String = Civ.originalUrl(path)

// 缓存时间显示
private fun timeAgo(ts: Long): String {
    if (ts <= 0) return ""
    val diff = (System.currentTimeMillis() - ts) / 1000
    return when {
        diff < 60 -> "刚刚"
        diff < 3600 -> "${diff / 60} 分钟前"
        diff < 86400 -> "${diff / 3600} 小时前"
        else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ts))
    }
}

// App 图片库选图：自选图片 + Civitai 图片流，点选即返回
@Composable
fun AppImagePicker(
    bridge: String,
    onPick: (Api.CivImage) -> Unit,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Api.CivImage>>(emptyList()) }
    var nextCursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()

    fun load(cur: String, append: Boolean) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val (list, next) = withContext(Dispatchers.IO) { Civ.fetchImages(cur) }
                items = if (append) items + list.filter { n -> items.none { it.id == n.id } } else list
                nextCursor = next
                hasMore = next.isNotBlank()
                withContext(Dispatchers.IO) {
                    Civ.saveCache(ctx, "images", items.map { imageJson(it) }, nextCursor)
                }
            } catch (_: Exception) {
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        val (_, imgs) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
        if (imgs.isNotEmpty()) items = imgs.map { imageFrom(it) }
        load("", true)
    }

    val atEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(atEnd, hasMore, loading) {
        if (atEnd && hasMore && !loading) load(nextCursor, true)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            }
            Text("选择图片", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(3),
            contentPadding = PaddingValues(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items, key = { "pk${it.id}" }) { i ->
                ImageCard(bridge, i, false, onClick = { onPick(i) }, onLong = {})
            }
            if (loading || hasMore) {
                item {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}
