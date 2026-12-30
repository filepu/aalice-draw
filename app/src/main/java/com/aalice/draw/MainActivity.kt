package com.aalice.draw

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AaaliceTheme { MainScreen() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(0) }
    var server by remember { mutableStateOf(Store.server(ctx)) }
    var serverDraft by remember { mutableStateOf(server) }
    var info by remember { mutableStateOf<Api.Info?>(null) }
    var connMsg by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }

    var bridge by remember { mutableStateOf(Store.bridge(ctx)) }
    var bridgeDraft by remember { mutableStateOf(bridge) }
    var cloud by remember { mutableStateOf<Api.CloudStatus?>(null) }
    var cloudMsg by remember { mutableStateOf("") }
    var cloudBusy by remember { mutableStateOf(false) }
    var cloudPollJob by remember { mutableStateOf<Job?>(null) }
    var bridgeAutoTried by remember { mutableStateOf(false) }
    var gpuSpec by remember { mutableStateOf("T4") }

    var prompt by remember { mutableStateOf(Store.prompt(ctx)) }
    var negative by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf(Store.preset(ctx)) }
    var features by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loraStrength by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var seedText by remember { mutableStateOf("") }
    var width by remember { mutableStateOf(1024) }
    var height by remember { mutableStateOf(1536) }
    var showAdvanced by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var pollJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }

    val notifyPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 通知被拒绝时仍可在 App 内轮询 */ }

    fun testConnection(url: String = serverDraft) {
        scope.launch {
            checking = true
            connMsg = "连接中…"
            try {
                val i = withContext(Dispatchers.IO) { Api.info(url) }
                info = i
                server = Api.normalizeBase(url)
                Store.setServer(ctx, server)
                serverDraft = server
                connMsg = "已连接 · 显存 ${i.vram ?: "?"} GB · ${i.loras.size} 个 LoRA"
            } catch (e: Exception) {
                connMsg = "连接失败：${e.message?.take(120)}"
            } finally {
                checking = false
            }
        }
    }

    fun applyCloud(st: Api.CloudStatus) {
        cloud = st
        if (st.specStock[gpuSpec] == "OUT_OF_STOCK") {
            st.specStock
                .filter { (k, v) -> v == "SUFFICIENT" && !k.contains("核") }
                .keys.firstOrNull()?.let { gpuSpec = it }
        }
    }

    /** 桥接端异步执行开关机/切规格，App 每 3 秒轮询一次实时进度直到完成。 */
    fun pollBridgeUntilIdle(base: String) {
        if (cloudPollJob?.isActive == true) return
        cloudPollJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(3000)
                try {
                    val st = withContext(Dispatchers.IO) { Api.cloudStatus(base) }
                    applyCloud(st)
                    if (st.phase.isBlank()) {
                        if (st.lastError.isNotBlank()) {
                            cloudMsg = "失败：${st.lastError.take(180)}"
                        } else if (st.lastAction == "on" &&
                            st.container.equals("Running", ignoreCase = true)
                        ) {
                            try {
                                val url = withContext(Dispatchers.IO) { Api.cloudLink(base, 8199) }
                                server = url
                                Store.setServer(ctx, url)
                                serverDraft = url
                                cloudMsg = "已开机，画图地址已自动更新"
                            } catch (_: Exception) {
                                cloudMsg = "已开机，请点「自动获取」更新画图地址"
                            }
                        } else {
                            cloudMsg = "已刷新"
                        }
                        break
                    }
                    ticks++
                    if (ticks > 80) {
                        cloudMsg = "仍在处理中，可稍后点「刷新状态」"
                        break
                    }
                } catch (e: Exception) {
                    cloudMsg = "连接失败：${e.message?.take(180)}"
                    break
                }
            }
        }
    }

    fun bridgeAction(action: suspend () -> String) {
        if (cloudBusy) return
        if (bridge.isBlank()) {
            cloudMsg = "请先在电脑上启动桥接服务，并填写桥接地址"
            return
        }
        cloudBusy = true
        cloudMsg = "执行中…"
        scope.launch {
            val base = Api.normalizeBase(bridge)
            try {
                cloudMsg = withContext(Dispatchers.IO) { action() }
                val st = withContext(Dispatchers.IO) { Api.cloudStatus(base) }
                applyCloud(st)
                pollBridgeUntilIdle(base)
            } catch (e: Exception) {
                cloudMsg = "失败：${e.message?.take(220)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    fun refreshCloud(url: String = bridgeDraft, silent: Boolean = false) {
        if (url.isBlank()) {
            cloudMsg = "请填写电脑桥接地址（如 http://192.168.1.6:8899）"
            return
        }
        cloudBusy = true
        if (!silent) cloudMsg = "查询中…"
        scope.launch {
            try {
                val normalized = Api.normalizeBase(url)
                val st = withContext(Dispatchers.IO) { Api.cloudStatus(normalized) }
                applyCloud(st)
                bridge = normalized
                Store.setBridge(ctx, normalized)
                bridgeDraft = normalized
                cloudMsg = when {
                    st.phase.isNotBlank() -> "${st.phase} · 已等待 ${st.elapsed} 秒"
                    silent -> ""
                    else -> "已刷新"
                }
                if (st.phase.isNotBlank()) pollBridgeUntilIdle(normalized)
            } catch (e: Exception) {
                cloudMsg = "连接失败：${e.message?.take(180)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    // 打开 App 时自动连本机桥接服务；若已保存画图地址也顺带自动加载 LoRA 列表
    LaunchedEffect(Unit) {
        if (!bridgeAutoTried) {
            bridgeAutoTried = true
            val savedBridge = Store.bridge(ctx).ifBlank { "http://192.168.1.6:8899" }
            refreshCloud(savedBridge, silent = true)
            val savedServer = Store.server(ctx)
            if (savedServer.isNotBlank()) {
                val i = try {
                    withContext(Dispatchers.IO) { Api.info(savedServer) }
                } catch (_: Exception) {
                    null
                }
                if (i != null) {
                    info = i
                    connMsg = "已连接 · 显存 ${i.vram ?: "?"} GB · ${i.loras.size} 个 LoRA"
                }
            }
        }
    }

    fun startDraw() {
        if (busy) return
        if (prompt.isBlank()) {
            error = "提示词不能为空"
            return
        }
        if (server.isBlank()) {
            error = "请到「云服务」页填写服务器地址"
            tab = 1
            return
        }
        error = ""
        result = null
        busy = true
        progress = "提交任务…"
        Store.setPrompt(ctx, prompt)
        Store.setPreset(ctx, preset)
        if (Build.VERSION.SDK_INT >= 33) {
            notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        pollJob = scope.launch {
            try {
                val loras = loraStrength.map { (name, s) -> name to s }
                val base = Api.normalizeBase(server)
                val res = withContext(Dispatchers.IO) {
                    Api.draw(
                        base, prompt.trim(), negative.trim(),
                        preset, features.toList(), loras,
                        seedText.toLongOrNull(), width, height,
                    )
                }
                progress = "已提交 · seed ${res.seed}，等待出图…"
                DrawService.start(ctx, base, res.promptId)
                var ticks = 0
                while (isActive) {
                    delay(3000)
                    val st = withContext(Dispatchers.IO) {
                        if (ticks % 3 == 0) Api.pickerConfirm(base)
                        Api.status(base, res.promptId)
                    }
                    ticks++
                    when (st.state) {
                        "done" -> {
                            val path = st.images.firstOrNull()?.first
                            val name = st.images.firstOrNull()?.second ?: "aalice.png"
                            if (path != null) {
                                progress = "下载图片…"
                                val bytes = withContext(Dispatchers.IO) { Api.fetchImage(base, path) }
                                result = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) to name
                                progress = "完成 · seed ${res.seed}"
                            } else {
                                error = "任务完成但没有输出图片"
                            }
                            break
                        }
                        "error" -> {
                            error = st.detail.ifBlank { "执行出错" }
                            break
                        }
                        else -> {
                            val secs = ticks * 3
                            progress = "正在画图… ${secs / 60}分${secs % 60}秒"
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message?.take(300) ?: "未知错误"
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("星绘", fontWeight = FontWeight.Bold)
                        Text(
                            if (tab == 0) (if (busy) progress else (connMsg.ifBlank { "v1.7 · 手机端" }))
                            else "云算力与连接设置",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            maxLines = 1,
                        )
                    }
                },
                actions = {
                    if (busy) {
                        IconButton(onClick = {
                            pollJob?.cancel()
                            ctx.stopService(Intent(ctx, DrawService::class.java))
                            busy = false
                            progress = ""
                        }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "停止")
                        }
                    }
                    IconButton(onClick = {
                        if (server.isBlank()) {
                            Toast.makeText(ctx, "请先设置画图服务器地址", Toast.LENGTH_SHORT).show()
                            tab = 1
                        } else {
                            ctx.startActivity(
                                Intent(ctx, WebViewActivity::class.java).putExtra("url", server),
                            )
                        }
                    }) {
                        Icon(Icons.Filled.Public, contentDescription = "打开网页版")
                    }
                    IconButton(onClick = { tab = 1 }) {
                        Icon(Icons.Filled.Settings, contentDescription = "云服务")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Brush, contentDescription = null) },
                    label = { Text("画图") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = {
                        tab = 1
                        if (cloud == null) refreshCloud(bridgeDraft, silent = true)
                    },
                    icon = { Icon(Icons.Filled.CloudQueue, contentDescription = null) },
                    label = { Text("云服务") },
                )
            }
        },
    ) { pad ->
        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            if (tab == 0) {
                DrawTab(
                    server = server,
                    prompt = prompt, onPrompt = { prompt = it },
                    negative = negative, onNegative = { negative = it },
                    preset = preset, onPreset = { preset = it },
                    info = info,
                    features = features, onFeatures = { features = it },
                    loraStrength = loraStrength, onLoraStrength = { loraStrength = it },
                    seedText = seedText, onSeedText = { seedText = it },
                    width = width, onWidth = { width = it },
                    height = height, onHeight = { height = it },
                    showAdvanced = showAdvanced, onShowAdvanced = { showAdvanced = it },
                    busy = busy, progress = progress, error = error,
                    result = result, onResult = { result = it },
                    onGoCloud = { tab = 1 },
                    onDraw = { startDraw() },
                )
            } else {
                CloudTab(
                    server = server, serverDraft = serverDraft, onServerDraft = { serverDraft = it },
                    connMsg = connMsg, checking = checking, onTestServer = { testConnection() },
                    bridge = bridge, bridgeDraft = bridgeDraft, onBridgeDraft = { bridgeDraft = it },
                    cloud = cloud, cloudMsg = cloudMsg, cloudBusy = cloudBusy,
                    gpuSpec = gpuSpec, onGpuSpec = { gpuSpec = it },
                    onRefresh = { refreshCloud() },
                    onSignin = { bridgeAction { Api.cloudSignin(Api.normalizeBase(bridge)) } },
                    onPower = { on ->
                        bridgeAction { Api.cloudPower(Api.normalizeBase(bridge), on) }
                    },
                    onQuickSpec = { spec ->
                        gpuSpec = spec
                        bridgeAction { Api.cloudGpu(Api.normalizeBase(bridge), spec) }
                    },
                    onGpu = { bridgeAction { Api.cloudGpu(Api.normalizeBase(bridge), gpuSpec) } },
                    onLink = {
                        bridgeAction {
                            val url = Api.cloudLink(Api.normalizeBase(bridge), 8199)
                            server = url
                            Store.setServer(ctx, url)
                            serverDraft = url
                            "已获取端口链接并填入服务器地址"
                        }
                    },
                    onOpenWeb = {
                        if (server.isBlank()) {
                            Toast.makeText(ctx, "请先设置画图服务器地址", Toast.LENGTH_SHORT).show()
                        } else {
                            ctx.startActivity(
                                Intent(ctx, WebViewActivity::class.java).putExtra("url", server),
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun DrawTab(
    server: String,
    prompt: String, onPrompt: (String) -> Unit,
    negative: String, onNegative: (String) -> Unit,
    preset: String, onPreset: (String) -> Unit,
    info: Api.Info?,
    features: Set<String>, onFeatures: (Set<String>) -> Unit,
    loraStrength: Map<String, Float>, onLoraStrength: (Map<String, Float>) -> Unit,
    seedText: String, onSeedText: (String) -> Unit,
    width: Int, onWidth: (Int) -> Unit,
    height: Int, onHeight: (Int) -> Unit,
    showAdvanced: Boolean, onShowAdvanced: (Boolean) -> Unit,
    busy: Boolean, progress: String, error: String,
    result: Pair<Bitmap, String>?, onResult: (Pair<Bitmap, String>?) -> Unit,
    onGoCloud: () -> Unit,
    onDraw: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (server.isBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                TextButton(onClick = onGoCloud, modifier = Modifier.fillMaxWidth()) {
                    Text("尚未设置服务器地址，点此前往「云服务」页")
                }
            }
        }

        val r = result
        if (r != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("出图结果", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Image(
                        bitmap = r.first.asImageBitmap(),
                        contentDescription = "生成图片",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 520.dp),
                        contentScale = ContentScale.Fit,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    try {
                                        val uri = withContext(Dispatchers.IO) {
                                            Store.saveToGallery(ctx, r.first, r.second)
                                        }
                                        Toast.makeText(ctx, "已保存到相册", Toast.LENGTH_SHORT).show()
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "image/png"
                                            putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(uri))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        ctx.startActivity(Intent.createChooser(share, "分享图片"))
                                    } catch (e: Exception) {
                                        Toast.makeText(ctx, "保存失败：${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("保存 / 分享")
                        }
                        OutlinedButton(onClick = { onResult(null) }) { Text("收起") }
                    }
                }
            }
        }

        OutlinedTextField(
            value = prompt,
            onValueChange = onPrompt,
            modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
            label = { Text("提示词（正向）") },
            placeholder = { Text("1girl, ...") },
            enabled = !busy,
        )

        SectionTitle("底模预设")
        val presetList = info?.presets ?: listOf(
            "anima-turbo" to "Anima Turbo (默认)",
            "anima" to "Anima 普通",
            "krea2" to "Krea2 Turbo",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((id, label) in presetList) {
                FilterChip(
                    selected = preset == id,
                    onClick = { onPreset(id) },
                    label = { Text(label, fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                )
            }
        }

        val loras = info?.loras ?: emptyList()
        SectionTitle("LoRA${if (loras.isEmpty()) "（连接后加载）" else " · 已选 ${loraStrength.size}"}")
        if (loras.isEmpty()) {
            Text(
                "连接服务器后这里会列出全部可用 LoRA",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
            )
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (name in loras) {
                    val selected = loraStrength.containsKey(name)
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onLoraStrength(loraStrength.toMutableMap().apply {
                                            if (selected) remove(name) else put(name, 0.85f)
                                        })
                                    },
                                    label = { Text(name.substringAfterLast('/'), fontSize = 12.sp) },
                                    enabled = !busy,
                                )
                                if (selected) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "%.2f".format(loraStrength[name] ?: 0.85f),
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            if (selected) {
                                Slider(
                                    value = loraStrength[name] ?: 0.85f,
                                    onValueChange = {
                                        onLoraStrength(loraStrength.toMutableMap().apply { put(name, it) })
                                    },
                                    valueRange = 0f..1.5f,
                                    enabled = !busy,
                                )
                            }
                        }
                    }
                }
            }
        }

        SectionTitle("增强功能（可多选）")
        val featureList = info?.features ?: listOf("双采样", "潜空间放大", "脸部细化", "SeedVR2", "图像反推")
        featureList.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (f in row) {
                    FilterChip(
                        selected = features.contains(f),
                        onClick = {
                            onFeatures(if (features.contains(f)) features - f else features + f)
                        },
                        label = { Text(f, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        TextButton(onClick = { onShowAdvanced(!showAdvanced) }) {
            Icon(
                if (showAdvanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
            Text("高级选项（负向提示词 / 种子 / 尺寸）")
        }
        if (showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = negative, onValueChange = onNegative,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("负向提示词（留空用默认）") }, enabled = !busy,
                )
                OutlinedTextField(
                    value = seedText, onValueChange = onSeedText,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("种子（留空随机）") }, enabled = !busy,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = width.toString(),
                        onValueChange = { onWidth(it.toIntOrNull() ?: 1024) },
                        modifier = Modifier.weight(1f), label = { Text("宽") }, enabled = !busy,
                    )
                    OutlinedTextField(
                        value = height.toString(),
                        onValueChange = { onHeight(it.toIntOrNull() ?: 1536) },
                        modifier = Modifier.weight(1f), label = { Text("高") }, enabled = !busy,
                    )
                }
            }
        }

        if (error.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(error, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 12.sp)
            }
        }

        Button(
            onClick = onDraw,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("画图进行中…")
            } else {
                Icon(Icons.Filled.CheckCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("开始画图", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudTab(
    server: String, serverDraft: String, onServerDraft: (String) -> Unit,
    connMsg: String, checking: Boolean, onTestServer: () -> Unit,
    bridge: String, bridgeDraft: String, onBridgeDraft: (String) -> Unit,
    cloud: Api.CloudStatus?, cloudMsg: String, cloudBusy: Boolean,
    gpuSpec: String, onGpuSpec: (String) -> Unit,
    onRefresh: () -> Unit,
    onSignin: () -> Unit,
    onPower: (Boolean) -> Unit,
    onQuickSpec: (String) -> Unit,
    onGpu: () -> Unit,
    onLink: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("凭据只留在电脑上", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "签到、查机时、切 GPU 需要 Cloud Studio 登录 Cookie。App 不保存 Cookie 或账号密码；请在电脑上运行 mobile_bridge.py，此处只填它的局域网地址。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                )
            }
        }

        // ---------- 状态（只读） ----------
        SectionTitle("云算力状态")
        val st = cloud?.container ?: "未知"
        val running = st.equals("Running", ignoreCase = true)
        val phase = cloud?.phase.orEmpty()
        val prices = cloud?.specPrices ?: emptyMap()
        val busyAction = phase.isNotBlank()
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("容器状态", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                    Text(
                        when {
                            phase.isNotBlank() -> "◌ $phase"
                            running -> "● 运行中"
                            st.equals("Stopped", ignoreCase = true) -> "○ 已关机"
                            else -> "◌ $st"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (running) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
                val curSpec = cloud?.currentSpec.orEmpty()
                val curPrice = cloud?.currentPrice
                StatusLine(
                    "当前规格",
                    when {
                        curSpec.isBlank() -> "—"
                        curPrice != null -> "$curSpec · %.2f 机时/小时".format(curPrice)
                        else -> curSpec
                    },
                )
                StatusLine("剩余机时", if (cloud?.remainingHours != null) "%.4f 小时".format(cloud.remainingHours) else "—")
                StatusLine("签到状态", cloud?.signinText?.ifBlank { "—" } ?: "—")
                val availableGpu = cloud?.specStock
                    ?.filter { (name, inv) -> inv == "SUFFICIENT" && !name.contains("核") }
                    ?.keys?.sorted()?.joinToString("、")
                StatusLine("可用 GPU", if (availableGpu.isNullOrBlank()) "—" else availableGpu)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            cloud != null -> "● 桥接已自动连接"
                            cloudBusy -> "◌ 正在连接桥接服务…"
                            else -> "○ 桥接未连接"
                        },
                        fontSize = 11.sp,
                        color = if (cloud != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    )
                    TextButton(onClick = onRefresh, enabled = !cloudBusy) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("刷新状态", fontSize = 12.sp)
                    }
                }
                if (busyAction) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Row(
                            Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Column {
                                Text("$phase · 已等待 ${cloud?.elapsed ?: 0} 秒", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text("容器启动通常需 30~180 秒，请留在本页等待", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }

        OutlinedButton(onClick = onSignin, enabled = !cloudBusy, modifier = Modifier.fillMaxWidth()) {
            Text("签到领机时")
        }

        // ---------- 启动 / 关机（与设置分开） ----------
        SectionTitle("启动 / 关机")
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busyAction) {
                    Row(
                        Modifier.fillMaxWidth().height(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("$phase · 已等待 ${cloud?.elapsed ?: 0} 秒", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = { onPower(!running) },
                        enabled = cloud != null && !cloudBusy,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = if (running) ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ) else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    ) {
                        Icon(Icons.Filled.PowerSettingsNew, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (running) "关机（当前：运行中）" else "开机（当前：已关机）",
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "开机按当前规格「${curSpec.ifBlank { "未知" }}」启动，约 30~180 秒；运行中按秒扣机时，空闲约 60 秒自动回收。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                    )
                }
            }
        }

        // ---------- 设置 · 算力规格 ----------
        SectionTitle("设置 · 算力规格")
        val allSpecs = cloud?.specs?.ifEmpty { listOf("T4", "2核4G") } ?: listOf("T4", "2核4G")
        // CPU 规格只显示最小的前三个，GPU 规格全部保留
        val specs = allSpecs.filter { it.contains("核") }.take(3) +
            allSpecs.filter { !it.contains("核") }
        val stock = cloud?.specStock ?: emptyMap()
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("一键切换", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onQuickSpec("1核2G") },
                        enabled = !busyAction && !cloudBusy && stock["1核2G"] != "OUT_OF_STOCK",
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "CPU 1核2G" + (prices["1核2G"]?.let { " · %.2f/h".format(it) } ?: ""),
                            fontSize = 11.sp,
                        )
                    }
                    OutlinedButton(
                        onClick = { onQuickSpec("T4") },
                        enabled = !busyAction && !cloudBusy && stock["T4"] != "OUT_OF_STOCK",
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            "GPU T4" + (prices["T4"]?.let { " · %.2f/h".format(it) } ?: ""),
                            fontSize = 11.sp,
                        )
                    }
                }
                Text(
                    "切换规格会重启容器（约 10~30 秒）；CPU 模式只适合轻量任务，Aaalice 出图需 GPU。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Text("更多规格（✓ 有货   × 缺货）", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                specs.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (s in row) {
                            val inv = stock[s]
                            val available = inv != "OUT_OF_STOCK"
                            FilterChip(
                                selected = gpuSpec == s,
                                enabled = available && !busyAction,
                                onClick = { onGpuSpec(s) },
                                label = {
                                    Text(
                                        if (inv == null) s else "$s ${if (available) "✓" else "×"}",
                                        fontSize = 11.sp,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = onGpu,
                    enabled = !cloudBusy && !busyAction && stock[gpuSpec] != "OUT_OF_STOCK",
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "应用 $gpuSpec" +
                            (prices[gpuSpec]?.let { "（%.2f 机时/小时）".format(it) } ?: "") +
                            "，会重启容器",
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // ---------- 设置 · 连接地址 ----------
        SectionTitle("设置 · 连接地址")
        OutlinedTextField(
            value = bridgeDraft, onValueChange = onBridgeDraft,
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("http://192.168.1.6:8899") },
            label = { Text("本机桥接服务地址") },
        )
        OutlinedTextField(
            value = serverDraft, onValueChange = onServerDraft,
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("https://xxxx.cloudstudio.run") },
            label = { Text("容器 8199 端口分享链接") },
        )
        Text(
            connMsg.ifBlank { "点「测试并保存」验证连通；也可点「自动获取」" },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = onTestServer, enabled = !checking, modifier = Modifier.weight(1f)) {
                Text(if (checking) "测试中…" else "测试并保存")
            }
            OutlinedButton(onClick = onLink, enabled = !cloudBusy) { Text("自动获取") }
            OutlinedButton(onClick = onOpenWeb, enabled = server.isNotBlank()) { Text("WebView") }
        }

        if (cloudMsg.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(cloudMsg, Modifier.padding(12.dp), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
fun StatusLine(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun SectionTitle(text: String) {
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    Text(
        text,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
    )
}
