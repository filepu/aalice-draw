package com.aalice.draw

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import java.util.concurrent.ConcurrentHashMap

object ImgCache {
    val map = ConcurrentHashMap<String, Bitmap>()
}

@Composable
fun CivImage(bridge: String, path: String, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = bridge, key2 = path) {
        value = ImgCache.map[path]
        if (value == null && path.isNotBlank()) {
            value = withContext(Dispatchers.IO) {
                try {
                    val bytes = Api.civFetchBytes(bridge, path)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { ImgCache.map[path] = it }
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

fun imageFrom(o: JSONObject): Api.CivImage = Api.CivImage(
    o.optLong("id"), o.optString("url"), o.optString("prompt"), o.optLong("modelId"))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShelfScreen(
    bridge: String,
    onToast: (String) -> Unit,
    onOpenDraw: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var section by remember { mutableStateOf(0) } // 0 模型 1 图片 2 收藏
    var query by remember { mutableStateOf("") }
    var types by remember { mutableStateOf("") }
    var models by remember { mutableStateOf<List<Api.CivModel>>(emptyList()) }
    var images by remember { mutableStateOf<List<Api.CivImage>>(emptyList()) }
    var favModels by remember { mutableStateOf<List<Api.CivModel>>(emptyList()) }
    var favImages by remember { mutableStateOf<List<Api.CivImage>>(emptyList()) }
    var favKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var nextCursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<Api.CivModel?>(null) }
    var bigImage by remember { mutableStateOf<Api.CivImage?>(null) }

    // 返回键：详情/大图优先退出内层页面，不退出 App
    androidx.activity.compose.BackHandler(
        enabled = detail != null || bigImage != null ||
            section != 0 || query.isNotBlank() || types.isNotBlank()
    ) {
        if (detail != null || bigImage != null) {
            detail = null
            bigImage = null
        } else {
            section = 0
            query = ""
            types = ""
        }
    }

    fun loadFavs() {
        scope.launch {
            try {
                val f = withContext(Dispatchers.IO) { Api.civFavorites(bridge) }
                favModels = f.models
                favImages = f.images
                favKeys = f.models.map { "m:${it.id}" }.toSet() + f.images.map { "i:${it.id}" }.toSet()
            } catch (e: Exception) {
                error = e.message?.take(80) ?: ""
            }
        }
    }

    fun loadModels(cur: String, append: Boolean) {
        if (loading) return
        loading = true
        error = ""
        scope.launch {
            try {
                val (items, next) = withContext(Dispatchers.IO) {
                    Api.civModels(bridge, query, types, cur)
                }
                models = if (append) models + items else items
                nextCursor = next
                hasMore = next.isNotBlank()
            } catch (e: Exception) {
                error = e.message?.take(80) ?: "失败"
            } finally {
                loading = false
            }
        }
    }

    fun loadImages(cur: String, append: Boolean) {
        if (loading) return
        loading = true
        error = ""
        scope.launch {
            try {
                val (items, next) = withContext(Dispatchers.IO) { Api.civImages(bridge, cur) }
                images = if (append) images + items else items
                nextCursor = next
                hasMore = next.isNotBlank()
            } catch (e: Exception) {
                error = e.message?.take(80) ?: "失败"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(section, query, types, bridge) {
        if (bridge.isBlank()) return@LaunchedEffect
        loadFavs()
        nextCursor = ""
        when (section) {
            0 -> loadModels("", false)
            1 -> loadImages("", false)
        }
    }

    fun toggleFav(m: Api.CivModel) {
        val key = "m:${m.id}"
        val on = !favKeys.contains(key)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (on) Api.civSaveFavorite(bridge, "model", modelJson(m))
                    else Api.civRemoveFavorite(bridge, "model", m.id)
                }
                favKeys = if (on) favKeys + key else favKeys - key
                loadFavs()
            } catch (e: Exception) {
                onToast(e.message?.take(60) ?: "失败")
            }
        }
    }

    fun toggleFav(i: Api.CivImage) {
        val key = "i:${i.id}"
        val on = !favKeys.contains(key)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (on) Api.civSaveFavorite(bridge, "image", imageJson(i))
                    else Api.civRemoveFavorite(bridge, "image", i.id)
                }
                favKeys = if (on) favKeys + key else favKeys - key
                loadFavs()
            } catch (e: Exception) {
                onToast(e.message?.take(60) ?: "失败")
            }
        }
    }

    val dm = detail
    if (dm != null) {
        ModelDetail(bridge, dm, favKeys.contains("m:${dm.id}"),
            onBack = { detail = null },
            onFav = { toggleFav(dm) },
            onDone = { onToast("已下载"); detail = null; onOpenDraw() })
        return
    }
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
                IconButton(onClick = { toggleFav(bi) }) {
                    Icon(
                        if (favKeys.contains("i:${bi.id}")) Icons.Filled.Star else Icons.Outlined.Star,
                        contentDescription = null,
                    )
                }
            }
            CivImage(bridge, bi.url, Modifier.fillMaxWidth().weight(1f), ContentScale.Fit)
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            for ((idx, label) in listOf("模型", "图片", "收藏").withIndex()) {
                FilterChip(
                    selected = section == idx,
                    onClick = { section = idx },
                    label = { Text(label, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
                if (idx < 2) Spacer(Modifier.width(6.dp))
            }
        }
        if (section == 0) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                singleLine = true,
                placeholder = { Text("搜索", fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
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
        }
        if (error.isNotBlank()) {
            Text(error, Modifier.padding(horizontal = 12.dp), fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error)
        }
        when (section) {
            0 -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().weight(1f),
            ) {
                items(models, key = { "m${it.id}" }) { m ->
                    ModelCard(bridge, m, favKeys.contains("m:${m.id}"),
                        onClick = { detail = m }, onFav = { toggleFav(m) })
                }
                if (hasMore && !loading) {
                    item {
                        Button(onClick = { loadModels(nextCursor, true) }) { Text("更多") }
                    }
                }
            }
            1 -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().weight(1f),
            ) {
                items(images, key = { "i${it.id}" }) { i ->
                    ImageCard(bridge, i, favKeys.contains("i:${i.id}"),
                        onClick = { bigImage = i }, onFav = { toggleFav(i) })
                }
                if (hasMore && !loading) {
                    item {
                        Button(onClick = { loadImages(nextCursor, true) }) { Text("更多") }
                    }
                }
            }
            else -> Column(
                Modifier.fillMaxSize().weight(1f).verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (favModels.isEmpty() && favImages.isEmpty()) {
                    Text("空", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
                favModels.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in row) {
                            Box(Modifier.weight(1f)) {
                                ModelCard(bridge, m, true,
                                    onClick = { detail = m }, onFav = { toggleFav(m) })
                            }
                        }
                    }
                }
                favImages.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (i in row) {
                            Box(Modifier.weight(1f)) {
                                ImageCard(bridge, i, true,
                                    onClick = { bigImage = i }, onFav = { toggleFav(i) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModelCard(
    bridge: String, m: Api.CivModel, fav: Boolean,
    onClick: () -> Unit, onFav: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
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
                IconButton(onClick = onFav, modifier = Modifier.size(26.dp)) {
                    Icon(
                        if (fav) Icons.Filled.Star else Icons.Outlined.Star,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ImageCard(
    bridge: String, i: Api.CivImage, fav: Boolean,
    onClick: () -> Unit, onFav: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Box {
            CivImage(bridge, i.url, Modifier.fillMaxWidth().aspectRatio(0.8f))
            IconButton(onClick = onFav, modifier = Modifier.align(Alignment.TopEnd).size(28.dp)) {
                Icon(
                    if (fav) Icons.Filled.Star else Icons.Outlined.Star,
                    contentDescription = null,
                    tint = if (fav) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp),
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
