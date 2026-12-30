package com.aalice.draw

import android.Manifest
import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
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

    var server by remember { mutableStateOf(Store.server(ctx)) }
    var serverDraft by remember { mutableStateOf(server) }
    var showServer by remember { mutableStateOf(server.isBlank()) }
    var info by remember { mutableStateOf<Api.Info?>(null) }
    var connMsg by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }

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
                showServer = false
                connMsg = "已连接 · 显存 ${i.vram ?: "?"} GB · ${i.loras.size} 个 LoRA"
            } catch (e: Exception) {
                connMsg = "连接失败：${e.message?.take(120)}"
            } finally {
                checking = false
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
            showServer = true
            error = "请先设置服务器地址"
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
                val res = withContext(Dispatchers.IO) {
                    Api.draw(
                        Api.normalizeBase(server), prompt.trim(), negative.trim(),
                        preset, features.toList(), loras,
                        seedText.toLongOrNull(), width, height,
                    )
                }
                progress = "已提交 · seed ${res.seed}，等待出图…"
                DrawService.start(ctx, Api.normalizeBase(server), res.promptId)
                var ticks = 0
                while (isActive) {
                    delay(3000)
                    val st = withContext(Dispatchers.IO) {
                        if (ticks % 3 == 0) Api.pickerConfirm(Api.normalizeBase(server))
                        Api.status(Api.normalizeBase(server), res.promptId)
                    }
                    ticks++
                    when (st.state) {
                        "done" -> {
                            val path = st.images.firstOrNull()?.first
                            val name = st.images.firstOrNull()?.second ?: "aalice.png"
                            if (path != null) {
                                progress = "下载图片…"
                                val bytes = withContext(Dispatchers.IO) {
                                    Api.fetchImage(Api.normalizeBase(server), path)
                                }
                                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                result = bmp to name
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
                        Text("Aaalice 画图", fontWeight = FontWeight.Bold)
                        Text(
                            if (busy) progress else (connMsg.ifBlank { "v1.7 · 手机端" }),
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
                        serverDraft = server
                        showServer = !showServer
                    }) {
                        Icon(Icons.Filled.Settings, contentDescription = "服务器设置")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showServer) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("服务器地址", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            "在电脑上开机并分享 8199 端口后，把得到的链接粘贴到这里。只保存地址，不保存任何账号密码。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        )
                        OutlinedTextField(
                            value = serverDraft,
                            onValueChange = { serverDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text("https://xxxx.cloudstudio.run") },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { testConnection() }, enabled = !checking) {
                                Text(if (checking) "测试中…" else "测试并保存")
                            }
                            if (server.isNotBlank()) {
                                OutlinedButton(onClick = { showServer = false }) { Text("取消") }
                            }
                        }
                    }
                }
            }

            // 结果图优先展示
            val r = result
            if (r != null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("出图结果", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Image(
                            bitmap = r.first.asImageBitmap(),
                            contentDescription = "生成图片",
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 520.dp),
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
                            OutlinedButton(onClick = { result = null }) { Text("收起") }
                        }
                    }
                }
            }

            // 提示词
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                label = { Text("提示词（正向）") },
                placeholder = { Text("1girl, ...") },
                enabled = !busy,
            )

            // 预设
            SectionTitle("底模预设")
            val presetList = info?.presets ?: listOf(
                "anima-turbo" to "Anima Turbo (默认)",
                "anima" to "Anima 普通",
                "krea2" to "Krea2 Turbo",
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((id, label) in presetList) {
                    FilterChip(
                        selected = preset == id,
                        onClick = { preset = id },
                        label = { Text(label, fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                    )
                }
            }

            // LoRA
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
                                            loraStrength = loraStrength.toMutableMap().apply {
                                                if (selected) remove(name) else put(name, 0.85f)
                                            }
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
                                            loraStrength = loraStrength.toMutableMap().apply { put(name, it) }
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

            // 功能开关
            SectionTitle("增强功能（可多选）")
            val featureList = info?.features ?: listOf("双采样", "潜空间放大", "脸部细化", "SeedVR2", "图像反推")
            featureList.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (f in row) {
                        FilterChip(
                            selected = features.contains(f),
                            onClick = {
                                features = if (features.contains(f)) features - f else features + f
                            },
                            label = { Text(f, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            enabled = !busy,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            // 高级项
            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Icon(
                    if (showAdvanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                )
                Text("高级选项（负向提示词 / 种子 / 尺寸）")
            }
            if (showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = negative,
                        onValueChange = { negative = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("负向提示词（留空用默认）") },
                        enabled = !busy,
                    )
                    OutlinedTextField(
                        value = seedText,
                        onValueChange = { seedText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("种子（留空随机）") },
                        enabled = !busy,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = width.toString(),
                            onValueChange = { width = it.toIntOrNull() ?: 1024 },
                            modifier = Modifier.weight(1f),
                            label = { Text("宽") },
                            enabled = !busy,
                        )
                        OutlinedTextField(
                            value = height.toString(),
                            onValueChange = { height = it.toIntOrNull() ?: 1536 },
                            modifier = Modifier.weight(1f),
                            label = { Text("高") },
                            enabled = !busy,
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
                onClick = { startDraw() },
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
