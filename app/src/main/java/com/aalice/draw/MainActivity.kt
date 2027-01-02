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
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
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

private const val TAB_SHELF = 0
private const val TAB_GALLERY = 1
private const val TAB_DRAW = 2
private const val TAB_CLOUD = 3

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

    Api.appCtx = ctx.applicationContext
    var bridge by remember { mutableStateOf(if (Creds.hasAny(ctx)) "local" else "") }
    var pasteDialog by remember { mutableStateOf(false) }
    var pasteCookie by remember { mutableStateOf("") }
    var pasteToken by remember { mutableStateOf("") }
    var pasteBusy by remember { mutableStateOf(false) }
    var importMsg by remember { mutableStateOf("") }
    var cloud by remember { mutableStateOf<Api.CloudStatus?>(null) }
    var cloudMsg by remember { mutableStateOf("") }
    var cloudBusy by remember { mutableStateOf(false) }
    var cloudPollJob by remember { mutableStateOf<Job?>(null) }
    var account by remember { mutableStateOf(Store.account(ctx)) }
    var accounts by remember { mutableStateOf<List<Api.CloudAccount>>(emptyList()) }
    var bridgeAutoTried by remember { mutableStateOf(false) }
    var targetSpec by remember { mutableStateOf("") }
    var specTouched by remember { mutableStateOf(false) }
    var showAddress by remember { mutableStateOf(false) }
    var shelfSearch by remember { mutableStateOf(false) }

    var prompt by remember { mutableStateOf(Store.prompt(ctx)) }
    var negative by remember { mutableStateOf(Store.negative(ctx)) }
    var preset by remember { mutableStateOf(Store.preset(ctx)) }
    var features by remember { mutableStateOf(Store.features(ctx)) }
    var loraStrength by remember { mutableStateOf(Store.loraStrength(ctx)) }
    var shelfLoras by remember { mutableStateOf<List<ShelfLora>>(emptyList()) }
    var seedText by remember { mutableStateOf(Store.seed(ctx)) }
    var width by remember { mutableStateOf(Store.width(ctx)) }
    var height by remember { mutableStateOf(Store.height(ctx)) }
    var showAdvanced by remember { mutableStateOf(Store.showAdvanced(ctx)) }
    var taggerImage by remember { mutableStateOf("") }

    var busy by remember { mutableStateOf(false) }
    var pollJob by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }

    val notifyPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun testConnection(url: String = serverDraft) {
        scope.launch {
            checking = true
            connMsg = "连接中"
            try {
                val i = withContext(Dispatchers.IO) { Api.info(url) }
                info = i
                server = Api.normalizeBase(url)
                Store.setServer(ctx, server)
                serverDraft = server
                connMsg = "已连接"
            } catch (e: Exception) {
                connMsg = "失败：${e.message?.take(60)}"
            } finally {
                checking = false
            }
        }
    }

    fun loadInfo() {
        if (server.isBlank()) return
        scope.launch {
            try {
                val i = withContext(Dispatchers.IO) { Api.info(server) }
                info = i
                connMsg = "已连接"
            } catch (_: Exception) {
            }
        }
    }

    fun applyCloud(st: Api.CloudStatus) {
        cloud = st
        if (!specTouched && st.currentSpec.isNotBlank() && st.specStock[st.currentSpec] != "OUT_OF_STOCK") {
            targetSpec = st.currentSpec
        }
        if (targetSpec.isBlank() || st.specStock[targetSpec] == "OUT_OF_STOCK") {
            targetSpec = st.specStock
                .filter { (k, v) -> v == "SUFFICIENT" && !k.contains("核") }
                .keys.firstOrNull() ?: st.currentSpec.ifBlank { "T4" }
        }
    }

    /** 刷新各账号的机时总览（供账号切换 chips 显示）。 */
    fun loadAccounts() {
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { Api.cloudAccounts("") }
                if (list.isNotEmpty()) accounts = list
            } catch (_: Exception) {
            }
        }
    }

    fun pollBridgeUntilIdle() {
        if (cloudPollJob?.isActive == true) return
        val acct = account
        cloudPollJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(3000)
                try {
                    val st = withContext(Dispatchers.IO) { Api.cloudStatus("", acct) }
                    applyCloud(st)
                    if (st.phase.isBlank()) {
                        cloudMsg = if (st.lastError.isNotBlank()) "失败：${st.lastError.take(80)}" else ""
                        if (st.lastAction == "on" && st.container.equals("Running", ignoreCase = true)) {
                            try {
                                val url = withContext(Dispatchers.IO) { Api.cloudLink("", 8199, acct) }
                                server = url
                                Store.setServer(ctx, url)
                                serverDraft = url
                            } catch (_: Exception) {
                            }
                        }
                        break
                    }
                    ticks++
                    if (ticks > 80) {
                        cloudMsg = "超时"
                        break
                    }
                } catch (e: Exception) {
                    cloudMsg = "失败：${e.message?.take(60)}"
                    break
                }
            }
            loadAccounts()
        }
    }

    fun bridgeAction(action: suspend () -> String) {
        if (cloudBusy) return
        if (bridge.isBlank()) {
            cloudMsg = "未保存凭据"
            return
        }
        cloudBusy = true
        cloudMsg = ""
        scope.launch {
                    try {
                withContext(Dispatchers.IO) { action() }
                val st = withContext(Dispatchers.IO) { Api.cloudStatus("", account) }
                applyCloud(st)
                pollBridgeUntilIdle()
            } catch (e: Exception) {
                cloudMsg = "失败：${e.message?.take(80)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    /** 关机状态下开机：先应用选中规格，再启动容器。 */
    fun bootWithSpec(spec: String) {
        if (cloudBusy || bridge.isBlank()) {
            if (bridge.isBlank()) cloudMsg = "未保存凭据"
            return
        }
            val cur = cloud?.currentSpec.orEmpty()
        val acct = account
        cloudBusy = true
        cloudMsg = ""
        scope.launch {
            try {
                if (cur.isNotBlank() && cur != spec) {
                    withContext(Dispatchers.IO) { Api.cloudGpu("", spec, acct) }
                    var ticks = 0
                    while (isActive) {
                        delay(3000)
                        val s = withContext(Dispatchers.IO) { Api.cloudStatus("", acct) }
                        applyCloud(s)
                        if (s.phase.isBlank()) break
                        ticks++
                        if (ticks > 60) throw RuntimeException("切换超时")
                    }
                }
                withContext(Dispatchers.IO) { Api.cloudPower("", true, acct) }
                val st = withContext(Dispatchers.IO) { Api.cloudStatus("", acct) }
                applyCloud(st)
                pollBridgeUntilIdle()
            } catch (e: Exception) {
                cloudMsg = "失败：${e.message?.take(80)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    fun refreshCloud(silent: Boolean = false, autoPick: Boolean = false) {
        if (bridge.isBlank()) {
            cloudMsg = "请先粘贴 Cookie"
            return
        }
        cloudBusy = true
        scope.launch {
            try {
                val st = withContext(Dispatchers.IO) { Api.cloudStatus("", account) }
                applyCloud(st)
                cloudMsg = ""
                if (autoPick) {
                    // 拉各账号机时总览；没选过账号、或当前账号已没机时 → 自动切到额度最多的账号
                    try {
                        val list = withContext(Dispatchers.IO) { Api.cloudAccounts("") }
                        if (list.isNotEmpty()) {
                            accounts = list
                            val cur = list.firstOrNull { it.id == account }
                            val best = list.filter { (it.hours ?: 0.0) > 0.0 }.maxByOrNull { it.hours ?: 0.0 }
                            val curEmpty = account.isBlank() || cur == null || (cur.hours ?: 0.0) <= 0.0
                            if (best != null && curEmpty && best.id != account) {
                                account = best.id
                                Store.setAccount(ctx, best.id)
                            }
                        }
                    } catch (_: Exception) {
                    }
                    if (account.isNotBlank() && st.account != account) {
                        // 自动切了账号：重新拉新账号的状态，运行中则顺手更新容器链接
                        val st2 = withContext(Dispatchers.IO) { Api.cloudStatus("", account) }
                        applyCloud(st2)
                        if (st2.container.equals("Running", ignoreCase = true)) {
                            try {
                                val u = withContext(Dispatchers.IO) { Api.cloudLink("", 8199, account) }
                                server = u
                                Store.setServer(ctx, u)
                                serverDraft = u
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                if (cloud?.phase.orEmpty().isNotBlank()) pollBridgeUntilIdle()
            } catch (e: Exception) {
                if (!silent) cloudMsg = "失败：${e.message?.take(60)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    /** 手动切换账号：更新选择并拉该账号的状态（运行中则自动取一次容器链接）。 */
    fun switchAccount(id: String) {
        if (id.isBlank() || id == account) return
        account = id
        Store.setAccount(ctx, id)
        cloud = null
        cloudMsg = ""
        cloudBusy = true
        scope.launch {
            try {
                            val st = withContext(Dispatchers.IO) { Api.cloudStatus("", id) }
                applyCloud(st)
                cloudMsg = ""
                if (st.container.equals("Running", ignoreCase = true)) {
                    try {
                        val u = withContext(Dispatchers.IO) { Api.cloudLink("", 8199, id) }
                        server = u
                        Store.setServer(ctx, u)
                        serverDraft = u
                    } catch (_: Exception) {
                    }
                }
                if (st.phase.isNotBlank()) pollBridgeUntilIdle()
            } catch (e: Exception) {
                cloudMsg = "失败：${e.message?.take(60)}"
            } finally {
                cloudBusy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!bridgeAutoTried) {
            bridgeAutoTried = true
            refreshCloud(silent = true, autoPick = true)
            val savedServer = Store.server(ctx)
            if (savedServer.isNotBlank()) {
                val i = try {
                    withContext(Dispatchers.IO) { Api.info(savedServer) }
                } catch (_: Exception) {
                    null
                }
                if (i != null) {
                    info = i
                    connMsg = "已连接"
                }
            }
        }
    }

    LaunchedEffect(tab) {
        if (tab == TAB_DRAW) {
            if (info == null && server.isNotBlank()) loadInfo()
            // LoRA 列表来自本地收藏（书架加进来的），不依赖桥接在线
            val (ms, _) = withContext(Dispatchers.IO) { Civ.loadFavorites(ctx) }
            val loaded = ms.map { modelFrom(it) }
                .filter { it.type.equals("LORA", true) }
                .mapNotNull { m ->
                    val v = m.versions.firstOrNull { it.fileName.isNotBlank() } ?: return@mapNotNull null
                    ShelfLora(v.fileName, m.name, v.id)
                }
            shelfLoras = loaded
            // 已取消收藏的 LoRA 从已选状态里剔除
            loraStrength = loraStrength.filterKeys { k -> loaded.any { it.key == k } }
            Store.setLoraStrength(ctx, loraStrength)
        }
    }

    fun startDraw() {
        if (busy) return
        val isTagger = features.contains("图像反推")
        val taggerUrl = if (isTagger) originalImageUrl(taggerImage) else ""
        if (isTagger && taggerUrl.isBlank()) {
            error = "请选择反推图片"
            return
        }
        if (prompt.isBlank() && !isTagger) {
            error = "请输入提示词"
            return
        }
        if (server.isBlank()) {
            tab = TAB_CLOUD
            showAddress = true
            return
        }
        error = ""
        result = null
        busy = true
        progress = "提交中"
        Store.setPrompt(ctx, prompt)
        Store.setPreset(ctx, preset)
        if (Build.VERSION.SDK_INT >= 33) {
            notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        pollJob = scope.launch {
            try {
                val loras = loraStrength.map { (name, s) -> name to s }
                val base = Api.normalizeBase(server)
                // 容器里没有的已选 LoRA 自动下载
                if (loras.isNotEmpty()) {
                    var have = info?.loras ?: emptyList()
                    try {
                        val i = withContext(Dispatchers.IO) { Api.info(base) }
                        info = i
                        have = i.loras
                    } catch (_: Exception) {
                    }
                    val opts = shelfLoras.associateBy { it.key }
                    for ((name, _) in loras) {
                        val present = have.any {
                            it == name || it.substringAfterLast('/') == name.substringAfterLast('/')
                        }
                        if (!present) {
                            val opt = opts[name] ?: throw Exception("缺少 $name")
                            if (bridge.isBlank()) throw Exception("未保存凭据")
                            progress = "下载 ${opt.label}"
                            withContext(Dispatchers.IO) { Api.civDownload(bridge, opt.versionId, "LORA", opt.label) }
                            var n = 0
                            while (isActive) {
                                delay(3000)
                                val s = withContext(Dispatchers.IO) { Api.civDownloadState(bridge, opt.versionId) }
                                if (s == "done") break
                                if (s == "error") throw Exception("下载失败：${opt.label}")
                                if (++n > 200) throw Exception("下载超时：${opt.label}")
                            }
                            progress = "提交中"
                        }
                    }
                }
                val res = withContext(Dispatchers.IO) {
                    Api.draw(
                        base, prompt.trim(), negative.trim(),
                        preset, features.toList(), loras,
                        seedText.toLongOrNull(), width, height,
                        imageUrl = taggerUrl,
                    )
                }
                progress = "画图中"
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
                                progress = "下载中"
                                val bytes = withContext(Dispatchers.IO) { Api.fetchImage(base, path) }
                                result = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) to name
                                progress = "完成"
                            } else if (st.texts.isNotEmpty() && isTagger) {
                                val tags = st.texts.joinToString(", ").trim()
                                prompt = tags
                                Store.setPrompt(ctx, tags)
                                progress = "完成"
                                Toast.makeText(ctx, "已填入提示词", Toast.LENGTH_SHORT).show()
                            } else {
                                error = "无图片"
                            }
                            break
                        }
                        "error" -> {
                            error = st.detail.take(120).ifBlank { "出错" }
                            break
                        }
                        else -> {
                            val secs = ticks * 3
                            progress = "画图中 ${secs / 60}:${"%02d".format(secs % 60)}"
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message?.take(120) ?: "出错"
            } finally {
                busy = false
            }
        }
    }

    fun openWeb() {
        if (server.isBlank()) {
            Toast.makeText(ctx, "未设置地址", Toast.LENGTH_SHORT).show()
            tab = TAB_CLOUD
            showAddress = true
        } else {
            ctx.startActivity(Intent(ctx, WebViewActivity::class.java).putExtra("url", server))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            busy -> progress
                            tab == TAB_DRAW -> connMsg.ifBlank { "星绘" }
                            else -> "星绘"
                        },
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                },
                actions = {
                    when (tab) {
                        TAB_SHELF -> {
                            IconButton(onClick = { shelfSearch = !shelfSearch }) {
                                Icon(Icons.Filled.Search, contentDescription = "搜索")
                            }
                        }
                        else -> {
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
                            IconButton(onClick = { openWeb() }) {
                                Icon(Icons.Filled.Public, contentDescription = "网页")
                            }
                            IconButton(onClick = {
                                tab = TAB_CLOUD
                                showAddress = true
                                if (cloud == null) refreshCloud(silent = true, autoPick = true)
                            }) {
                                Icon(Icons.Filled.Settings, contentDescription = "地址")
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == TAB_SHELF,
                    onClick = { tab = TAB_SHELF },
                    icon = { Icon(Icons.Filled.GridView, contentDescription = null) },
                    label = { Text("书架") },
                )
                NavigationBarItem(
                    selected = tab == TAB_GALLERY,
                    onClick = { tab = TAB_GALLERY },
                    icon = { Icon(Icons.Filled.Photo, contentDescription = null) },
                    label = { Text("画廊") },
                )
                NavigationBarItem(
                    selected = tab == TAB_DRAW,
                    onClick = { tab = TAB_DRAW },
                    icon = { Icon(Icons.Filled.Brush, contentDescription = null) },
                    label = { Text("画图") },
                )
                NavigationBarItem(
                    selected = tab == TAB_CLOUD,
                    onClick = {
                        tab = TAB_CLOUD
                        if (cloud == null) refreshCloud(silent = true, autoPick = true)
                    },
                    icon = { Icon(Icons.Filled.CloudQueue, contentDescription = null) },
                    label = { Text("云服务") },
                )
            }
        },
    ) { pad ->
        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                TAB_SHELF -> ModelShelf(
                    bridge = bridge,
                    searchActive = shelfSearch,
                    onSearchActiveChange = { shelfSearch = it },
                    onToast = { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() },
                    onOpenDraw = {
                        tab = TAB_DRAW
                        if (server.isNotBlank()) {
                            scope.launch {
                                try {
                                    info = withContext(Dispatchers.IO) { Api.info(server) }
                                } catch (_: Exception) {
                                }
                            }
                        }
                    },
                )
                TAB_GALLERY -> GalleryTab(
                    server = server,
                    bridge = bridge,
                    onUsePrompt = {
                        prompt = it
                        Store.setPrompt(ctx, it)
                        tab = TAB_DRAW
                        Toast.makeText(ctx, "已填入提示词", Toast.LENGTH_SHORT).show()
                    },
                    onToast = { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() },
                )
                TAB_DRAW -> DrawTab(
                    server = server,
                    bridge = bridge,
                    prompt = prompt, onPrompt = { prompt = it; Store.setPrompt(ctx, it) },
                    negative = negative, onNegative = { negative = it; Store.setNegative(ctx, it) },
                    preset = preset, onPreset = { preset = it; Store.setPreset(ctx, it) },
                    info = info,
                    features = features, onFeatures = { features = it; Store.setFeatures(ctx, it) },
                    loraStrength = loraStrength, onLoraStrength = { loraStrength = it; Store.setLoraStrength(ctx, it) },
                    loraOptions = shelfLoras,
                    taggerImage = taggerImage, onTaggerImage = { taggerImage = it },
                    seedText = seedText, onSeedText = { seedText = it; Store.setSeed(ctx, it) },
                    width = width, onWidth = { width = it; Store.setWidth(ctx, it) },
                    height = height, onHeight = { height = it; Store.setHeight(ctx, it) },
                    showAdvanced = showAdvanced, onShowAdvanced = { showAdvanced = it; Store.setShowAdvanced(ctx, it) },
                    busy = busy, progress = progress, error = error,
                    result = result, onResult = { result = it },
                    onDraw = { startDraw() },
                )
                else -> {
                CloudTab(
                    serverDraft = serverDraft, onServerDraft = { serverDraft = it },
                    connMsg = connMsg, checking = checking, onTestServer = { testConnection() },
                    hasCreds = bridge.isNotBlank(),
                    onImport = {
                        pasteCookie = ""
                        pasteToken = ""
                        importMsg = ""
                        pasteDialog = true
                    },
                    onClearCreds = {
                        Creds.clear(ctx)
                        bridge = ""
                        cloud = null
                        importMsg = "已清除手机上的云端凭据"
                    },
                    importMsg = importMsg,
                    cloud = cloud, cloudMsg = cloudMsg, cloudBusy = cloudBusy,
                    accounts = accounts, account = account, onSelectAccount = { switchAccount(it) },
                    targetSpec = targetSpec, onTargetSpec = {
                        specTouched = true
                        targetSpec = it
                    },
                    showAddress = showAddress, onShowAddress = { showAddress = !showAddress },
                    onRefresh = { refreshCloud(autoPick = true) },
                    onSignin = { bridgeAction { Api.cloudSignin("", account) } },
                    onPower = { on ->
                        if (on) bootWithSpec(targetSpec)
                        else bridgeAction { Api.cloudPower("", false, account) }
                    },
                    onSwitchSpec = {
                        bridgeAction { Api.cloudGpu("", targetSpec, account) }
                    },
                    onLink = {
                        bridgeAction {
                            val url = Api.cloudLink("", 8199, account)
                            server = url
                            Store.setServer(ctx, url)
                            serverDraft = url
                            ""
                        }
                    },
                    onOpenWeb = { openWeb() },
                )
                }
            }
        }
    }

    if (pasteDialog) {
        AlertDialog(
            onDismissRequest = { if (!pasteBusy) pasteDialog = false },
            title = { Text("手动粘贴凭据") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "粘贴 cloudstudio-session cookie；立即用 Keystore 加密保存，不写明文文件。",
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = pasteCookie, onValueChange = { pasteCookie = it },
                        label = { Text("Cookie（必填）") }, maxLines = 3,
                        enabled = !pasteBusy, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = pasteToken, onValueChange = { pasteToken = it },
                        label = { Text("开放 API Token（选填，留空自动创建）") }, maxLines = 3,
                        enabled = !pasteBusy, modifier = Modifier.fillMaxWidth(),
                    )
                    if (pasteBusy) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在保存并获取容器列表…", fontSize = 12.sp)
                        }
                    }
                    if (importMsg.isNotBlank()) {
                        Text(importMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !pasteBusy && pasteCookie.isNotBlank(), onClick = {
                    pasteBusy = true
                    importMsg = ""
                    scope.launch {
                        try {
                            Creds.saveManual(ctx, pasteCookie, pasteToken)
                            val (_, msg) = withContext(Dispatchers.IO) { Cloud.discover(ctx) }
                            bridge = "local"
                            pasteDialog = false
                            pasteCookie = ""
                            pasteToken = ""
                            importMsg = "$msg，凭据已加密保存"
                            refreshCloud(autoPick = true)
                        } catch (e: Exception) {
                            importMsg = "保存失败：${e.message?.take(100)}"
                        } finally {
                            pasteBusy = false
                        }
                    }
                }) { Text(if (pasteBusy) "处理中" else "保存") }
            },
            dismissButton = {
                TextButton(enabled = !pasteBusy, onClick = { pasteDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
fun DrawTab(
    server: String,
    bridge: String,
    prompt: String, onPrompt: (String) -> Unit,
    negative: String, onNegative: (String) -> Unit,
    preset: String, onPreset: (String) -> Unit,
    info: Api.Info?,
    features: Set<String>, onFeatures: (Set<String>) -> Unit,
    loraStrength: Map<String, Float>, onLoraStrength: (Map<String, Float>) -> Unit,
    loraOptions: List<ShelfLora>,
    taggerImage: String, onTaggerImage: (String) -> Unit,
    seedText: String, onSeedText: (String) -> Unit,
    width: Int, onWidth: (Int) -> Unit,
    height: Int, onHeight: (Int) -> Unit,
    showAdvanced: Boolean, onShowAdvanced: (Boolean) -> Unit,
    busy: Boolean, progress: String, error: String,
    result: Pair<Bitmap, String>?, onResult: (Pair<Bitmap, String>?) -> Unit,
    onDraw: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pickerOpen by remember { mutableStateOf(false) }
    var llmBusy by remember { mutableStateOf("") }
    var llmResult by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun runLlm(label: String, call: suspend () -> String) {
        if (server.isBlank()) {
            Toast.makeText(ctx, "未设置服务器", Toast.LENGTH_SHORT).show()
            return
        }
        if (llmBusy.isNotBlank()) return
        llmBusy = label
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) { call() }
                if (text.isBlank()) {
                    Toast.makeText(ctx, "$label 无结果", Toast.LENGTH_SHORT).show()
                } else {
                    llmResult = label to text
                }
            } catch (e: Exception) {
                Toast.makeText(ctx, "$label 失败：${e.message?.take(50)}", Toast.LENGTH_SHORT).show()
            } finally {
                llmBusy = ""
            }
        }
    }
    if (pickerOpen) {
        androidx.activity.compose.BackHandler { pickerOpen = false }
        AppImagePicker(
            bridge = bridge,
            onPick = { onTaggerImage(it.url); pickerOpen = false },
            onClose = { pickerOpen = false },
        )
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val r = result
        if (r != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        bitmap = r.first.asImageBitmap(),
                        contentDescription = null,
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
                                        Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "image/png"
                                            putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(uri))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        ctx.startActivity(Intent.createChooser(share, null))
                                    } catch (e: Exception) {
                                        Toast.makeText(ctx, "失败：${e.message?.take(40)}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("保存")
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
            label = { Text("提示词") },
            placeholder = { Text("1girl, ...") },
            enabled = !busy,
        )

        // 提示词助手：扩写 / 翻译 / VLM 图片分析（模型与密钥只在容器本地）
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(
                onClick = { runLlm("扩写") { Api.llmExpand(server, prompt.trim()) } },
                enabled = !busy && prompt.isNotBlank() && llmBusy.isBlank(),
            ) {
                Text(if (llmBusy == "扩写") "扩写中…" else "✦ 扩写", fontSize = 12.sp)
            }
            TextButton(
                onClick = { runLlm("翻译") { Api.llmTranslate(server, prompt.trim()) } },
                enabled = !busy && prompt.isNotBlank() && llmBusy.isBlank(),
            ) {
                Text(if (llmBusy == "翻译") "翻译中…" else "译中文", fontSize = 12.sp)
            }
            TextButton(
                onClick = { pickerOpen = true },
                enabled = !busy,
            ) {
                Text(if (taggerImage.isBlank()) "选图" else "已选图", fontSize = 12.sp)
            }
            TextButton(
                onClick = {
                    val img = originalImageUrl(taggerImage)
                    runLlm("图片分析") { Api.vlmAnalyze(server, img) }
                },
                enabled = !busy && taggerImage.isNotBlank() && llmBusy.isBlank(),
            ) {
                Text(if (llmBusy == "图片分析") "分析中…" else "看图分析", fontSize = 12.sp)
            }
        }
        val lr = llmResult
        if (lr != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${lr.first}结果", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(lr.second, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            onPrompt(lr.second)
                            llmResult = null
                        }) { Text("替换提示词", fontSize = 12.sp) }
                        TextButton(onClick = {
                            onPrompt((prompt.trim() + ", " + lr.second).trim(',', ' '))
                            llmResult = null
                        }) { Text("追加", fontSize = 12.sp) }
                        TextButton(onClick = { llmResult = null }) { Text("放弃", fontSize = 12.sp) }
                    }
                }
            }
        }

        val presetList = info?.presets ?: listOf(
            "anima-turbo" to "Anima Turbo",
            "anima" to "Anima",
            "krea2" to "Krea2",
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
        }

        if (features.contains("图像反推")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "反推图片",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                )
                Spacer(Modifier.width(8.dp))
                if (taggerImage.isNotBlank()) {
                    CivImage(bridge, taggerImage, Modifier.size(52.dp), ContentScale.Crop)
                    Spacer(Modifier.width(8.dp))
                }
                TextButton(onClick = { pickerOpen = true }, enabled = !busy) {
                    Text(if (taggerImage.isBlank()) "选择图片" else "换一张", fontSize = 12.sp)
                }
            }
        }

        TextButton(onClick = { onShowAdvanced(!showAdvanced) }) {
            Icon(
                if (showAdvanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
            Text("高级")
        }
        if (showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = negative, onValueChange = onNegative,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("负向") }, enabled = !busy,
                )
                OutlinedTextField(
                    value = seedText, onValueChange = onSeedText,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("种子") }, enabled = !busy,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((w, h, label) in listOf(
                        Triple(1024, 1024, "1:1"),
                        Triple(832, 1216, "竖"),
                        Triple(1216, 832, "横"),
                        Triple(768, 1344, "2:3"),
                    )) {
                        FilterChip(
                            selected = width == w && height == h,
                            onClick = { onWidth(w); onHeight(h) },
                            label = { Text(label, fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            enabled = !busy,
                        )
                    }
                }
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

                // LoRA 列表来自书架收藏（type=LORA），默认全部关闭（暗），点选后亮起并出现强度滑杆
                SectionTitle("LoRA")
                if (loraOptions.isEmpty()) {
                    Text(
                        "空",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    )
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (opt in loraOptions) {
                            val name = opt.key
                            val selected = loraStrength.containsKey(name)
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (selected) MaterialTheme.colorScheme.surfaceVariant
                                    else MaterialTheme.colorScheme.surface,
                                ),
                            ) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                onLoraStrength(loraStrength.toMutableMap().apply {
                                                    if (selected) remove(name) else put(name, 0.85f)
                                                })
                                            },
                                            label = { Text(opt.label, fontSize = 12.sp) },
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
                Text(progress)
            } else {
                Icon(Icons.Filled.CheckCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("画图", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudTab(
    serverDraft: String, onServerDraft: (String) -> Unit,
    connMsg: String, checking: Boolean, onTestServer: () -> Unit,
    hasCreds: Boolean, onImport: () -> Unit, onClearCreds: () -> Unit, importMsg: String,
    cloud: Api.CloudStatus?, cloudMsg: String, cloudBusy: Boolean,
    accounts: List<Api.CloudAccount>, account: String, onSelectAccount: (String) -> Unit,
    targetSpec: String, onTargetSpec: (String) -> Unit,
    showAddress: Boolean, onShowAddress: () -> Unit,
    onRefresh: () -> Unit,
    onSignin: () -> Unit,
    onPower: (Boolean) -> Unit,
    onSwitchSpec: () -> Unit,
    onLink: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val st = cloud?.container ?: "未知"
        val running = st.equals("Running", ignoreCase = true)
        val phase = cloud?.phase.orEmpty()
        val prices = cloud?.specPrices ?: emptyMap()
        val busyAction = phase.isNotBlank()
        val curSpec = cloud?.currentSpec.orEmpty()
        val stock = cloud?.specStock ?: emptyMap()
        val sameSpec = targetSpec == curSpec && curSpec.isNotBlank()
        val targetLabel = targetSpec + (prices[targetSpec]?.let { " %.2f/h".format(it) } ?: "")
        val signed = cloud?.signinText?.contains("已领取", ignoreCase = true) == true

        if (!hasCreds) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("尚未保存云端凭据", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(
                        "粘贴 cloudstudio-session cookie 后本地加密保存，token 与容器列表自动获取，无需电脑桥接。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    )
                    Button(onClick = onImport) { Text("粘贴 Cookie") }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("状态", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    IconButton(onClick = onRefresh, enabled = !cloudBusy, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新", modifier = Modifier.size(16.dp))
                    }
                }
                if (accounts.isNotEmpty()) {
                    // 多账号：每个账号有自己的机时余额，点一下切到那个账号的容器
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a ->
                            val sel = a.id == account
                            FilterChip(
                                selected = sel,
                                enabled = !busyAction && !cloudBusy,
                                onClick = { if (!sel) onSelectAccount(a.id) },
                                label = {
                                    val hh = a.hours?.let { "%.1f".format(it) } ?: "—"
                                    val dot = if (a.status.equals("Running", ignoreCase = true)) "● " else ""
                                    Text(
                                        dot + a.label.replace("账号", "") + " " + hh + "h",
                                        fontSize = 11.sp, maxLines = 1,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                StatusLine(
                    "容器",
                    when {
                        phase.isNotBlank() -> "◌ $phase"
                        running -> "● 运行"
                        st.equals("Stopped", ignoreCase = true) -> "○ 关机"
                        else -> "◌ $st"
                    },
                )
                val curPrice = cloud?.currentPrice
                StatusLine(
                    "规格",
                    when {
                        curSpec.isBlank() -> "—"
                        curPrice != null -> "$curSpec · %.2f/h".format(curPrice)
                        else -> curSpec
                    },
                )
                StatusLine("机时", if (cloud?.remainingHours != null) "%.4f".format(cloud.remainingHours) else "—")
                StatusLine(
                    "桥接",
                    if (cloud != null) "● 已连" else if (cloudBusy) "◌ 连接中" else "○ 未连",
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("签到", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                    TextButton(
                        onClick = onSignin,
                        enabled = !signed && cloud != null && !cloudBusy && !busyAction,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    ) {
                        Text(
                            if (signed) "已领取" else "签到",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (busyAction) {
                    Text("$phase · ${cloud?.elapsed ?: 0}s", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }

        Button(
            onClick = { onPower(!running) },
            enabled = cloud != null && !cloudBusy && !busyAction,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = if (running) ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) {
            Icon(Icons.Filled.PowerSettingsNew, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (running) "关机" else if (sameSpec) "开机" else "开机 · $targetLabel",
                fontWeight = FontWeight.Bold,
            )
        }
        if (running && !sameSpec) {
            OutlinedButton(
                onClick = onSwitchSpec,
                enabled = !cloudBusy && !busyAction && stock[targetSpec] != "OUT_OF_STOCK",
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("切换到 $targetLabel", fontWeight = FontWeight.Bold)
            }
        }

        SectionTitle("规格")
        val allSpecs = cloud?.specs?.ifEmpty { listOf("T4", "2核4G") } ?: listOf("T4", "2核4G")
        val specs = allSpecs.filter { it.contains("核") }.take(3) +
            allSpecs.filter { !it.contains("核") }
        specs.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in row) {
                    val available = stock[s] != "OUT_OF_STOCK"
                    FilterChip(
                        selected = targetSpec == s,
                        enabled = available && !busyAction,
                        onClick = { onTargetSpec(s) },
                        label = {
                            Text(
                                (if (curSpec == s) "● " else "") + s + (if (available) "" else " ×"),
                                fontSize = 11.sp,
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onShowAddress)
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("地址与凭据", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Icon(
                if (showAddress) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
        if (showAddress) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onImport) { Text(if (hasCreds) "重新粘贴 Cookie" else "粘贴 Cookie") }
                if (hasCreds) OutlinedButton(onClick = onClearCreds) { Text("清除") }
            }
            Text(
                "Cookie 立即加密保存在手机；token 与容器列表自动获取，无需电脑桥接。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
            if (importMsg.isNotBlank()) {
                Text(importMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
            OutlinedTextField(
                value = serverDraft, onValueChange = onServerDraft,
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("https://xxxx.cloudstudio.run") },
                label = { Text("服务器") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onTestServer, enabled = !checking, modifier = Modifier.weight(1f)) {
                    Text(if (checking) "…" else "测试")
                }
                OutlinedButton(onClick = onLink, enabled = !cloudBusy) { Text("获取") }
                OutlinedButton(onClick = onOpenWeb, enabled = serverDraft.isNotBlank()) { Text("网页") }
            }
            if (connMsg.isNotBlank()) {
                Text(connMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
        }
        if (cloudMsg.isNotBlank()) {
            Text(cloudMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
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
