package com.aalice.draw

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * CloudStudio 手机直连客户端：不再经过本机 8899 桥接。
 *
 * 凭据从 Creds（Android Keystore 加密）读取，按登录身份分两类：
 *  - 控制台 API https://cloudstudio.net/api：Cookie=cloudstudio-session + X-XSRF-TOKEN=djb2(skey ?: session)
 *    用于签到、余额、规格清单、切规格、关机。
 *  - 开放 API https://api.cloudstudio.net 与 https://bpi.cloudstudio.net：Authorization=Bearer token
 *    用于工作空间状态、开机、生成端口链接、容器 exec。
 */
object Cloud {
    private const val CONSOLE = "https://cloudstudio.net/api"
    private const val OPEN = "https://api.cloudstudio.net"
    private const val BPI = "https://bpi.cloudstudio.net"
    private const val TASK_SIGN_IN = "SIGN_IN_2025Q3"

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 本地异步动作状态，供 App 轮询显示进度。 */
    @Volatile private var pending: String = ""
    @Volatile private var pendingSpec: String = ""
    @Volatile private var pendingAccount: String = ""
    @Volatile private var lastAction: String = ""
    @Volatile private var lastError: String = ""
    @Volatile private var actionStart: Long = 0L

    private val dlState = ConcurrentHashMap<String, String>()

    private fun djb2(s: String): Int {
        var t = 5381
        for (c in s) t = t + (t shl 5) + c.code
        return t and 0x7fffffff
    }

    private fun req(
        method: String, url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): Pair<Int, String> {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) if (v.isNotBlank()) b.header(k, v)
        val payload = body?.toRequestBody("application/json; charset=utf-8".toMediaType())
        b.method(method, payload)
        client.newCall(b.build()).execute().use { resp ->
            return resp.code to (resp.body?.string().orEmpty())
        }
    }

    private fun call(
        method: String, url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): JSONObject {
        val (code, text) = req(method, url, headers, body)
        val o = try {
            JSONObject(text)
        } catch (_: Exception) {
            throw IOException("HTTP $code: ${text.take(120)}")
        }
        if (code !in 200..299) {
            throw IOException(o.optString("msg") ?: o.optString("message") ?: "HTTP $code")
        }
        val c = o.optInt("code", 0)
        if (c != 0 && c != 200) {
            throw IOException("${o.optString("msg", "请求失败")} (code=$c)")
        }
        return o
    }

    private fun consoleHeaders(c: Creds.Login): Map<String, String> {
        val session = c.cookie
        if (session.isBlank()) throw IOException("缺少 cloudstudio-session cookie，请重新导入凭据")
        return mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json, text/plain, */*",
            "Cookie" to "cloudstudio-session=$session",
            "X-XSRF-TOKEN" to djb2(c.skey.ifBlank { session }).toString(),
        )
    }

    private fun openHeaders(c: Creds.Login): Map<String, String> {
        if (c.token.isBlank()) throw IOException("缺少开放 API token，请重新导入凭据")
        return mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "Authorization" to "Bearer ${c.token}",
        )
    }

    private fun consoleHeadersFull(acc: Creds.Account, c: Creds.Login): Map<String, String> {
        // 规格清单与切换接口需要完整的浏览器同源头 + workspace token
        val ws = workspaceToken(acc, c)
        return consoleHeaders(c) + mapOf(
            "X-Requested-With" to "XMLHttpRequest",
            "Origin" to "https://cloudstudio.net",
            "Referer" to "https://cloudstudio.net/a/${acc.appId}/edit",
            "Authorization" to "Bearer $ws",
        )
    }

    private fun workspaceToken(acc: Creds.Account, c: Creds.Login): String {
        val o = call("GET", "$CONSOLE/workspace/${acc.spaceKey}/sessions", consoleHeaders(c))
        return o.optJSONObject("data")?.optString("token").orEmpty()
    }

    private fun toHours(raw: Any?): Double? {
        if (raw == null || raw == JSONObject.NULL) return null
        return try {
            raw.toString().toDouble() / 1e8
        } catch (_: Exception) {
            null
        }
    }

    // ---------------- 控制台只读 ----------------

    private fun signinStatus(c: Creds.Login): JSONObject {
        val o = call(
            "GET", "$CONSOLE/billing/activityTask/$TASK_SIGN_IN?lastRecord=true",
            consoleHeaders(c),
        )
        val recs = o.optJSONObject("data")?.optJSONArray("records") ?: JSONArray()
        return recs.optJSONObject(0) ?: JSONObject()
    }

    private fun signinText(status: String): String = when (status) {
        "REWARDED" -> "今日已领取"
        "NOT_STARTED" -> "今日未签到"
        "REWARD_FAILED" -> "发放失败"
        "OVERDUE" -> "已过期"
        else -> status.ifBlank { "未知" }
    }

    private fun resourceSummary(c: Creds.Login): JSONObject {
        val o = call("GET", "$CONSOLE/billing/resource/_summary", consoleHeaders(c))
        return o.optJSONObject("data") ?: JSONObject()
    }

    private fun specs(acc: Creds.Account, c: Creds.Login): JSONArray {
        val h = consoleHeadersFull(acc, c)
        val o = call("GET", "$CONSOLE/space-specs", h)
        val data = o.opt("data")
        return when (data) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("records") ?: JSONArray()
            else -> JSONArray()
        }
    }

    private fun matchSpec(
        arr: JSONArray, rs: JSONObject,
    ): Pair<String, Double?> {
        val cpu = rs.optString("cpu")
        val mem = rs.optString("memory")
        val gpu = rs.optJSONObject("gpu")?.optString("type").orEmpty()
        var best = ""
        var price: Double? = null
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val srs = s.optJSONObject("runtimeSpec") ?: continue
            val sg = srs.optJSONObject("gpu")?.optString("type").orEmpty()
            if (srs.optString("cpu") == cpu && srs.optString("memory") == mem && sg == gpu) {
                best = s.optString("name")
                val p = s.opt("price")
                price = if (p == null || p == JSONObject.NULL) null else toHours(p)
                break
            }
        }
        return best to price
    }

    /** 当前账号完整状态（合并开放 API、控制台、规格清单）。 */
    fun status(ctx: Context, accountId: String): Api.CloudStatus {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据，请先在云服务页导入")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("凭据中没有该账号")
        val lg = b.logins[acc.login] ?: throw IOException("凭据中缺少登录身份 ${acc.login}")

        val open = call("GET", "$OPEN/workspaces/${acc.spaceKey}", openHeaders(lg))
        val data = open.optJSONObject("data") ?: open
        val container = data.optJSONObject("status")?.optString("status")
            ?: data.optString("status", "未知")
        val rs = data.optJSONObject("runtimeSpec") ?: JSONObject()

        val si = try { signinStatus(lg) } catch (_: Exception) { JSONObject() }
        val res = try { resourceSummary(lg) } catch (_: Exception) { JSONObject() }
        val hours = toHours(res.optJSONObject("package")?.opt("remaining"))
        val reward = toHours(si.opt("rewardNum"))

        val names = mutableListOf<String>()
        val stock = mutableMapOf<String, String>()
        val prices = mutableMapOf<String, Double>()
        var curName = ""
        var curPrice: Double? = null
        try {
            val arr = specs(acc, lg)
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val n = s.optString("name")
                if (n.isBlank()) continue
                names.add(n)
                stock[n] = s.optString("inventoryLevel", "UNKNOWN")
                val p = s.opt("price")
                if (p != null && p != JSONObject.NULL) toHours(p)?.let { prices[n] = it }
            }
            val m = matchSpec(arr, rs)
            curName = m.first
            curPrice = m.second
        } catch (_: Exception) {
        }

        // 异步动作收敛：开机/切规格直到状态到位，关机直到不再 Running
        var phase = ""
        if (pending.isNotBlank() && pendingAccount == acc.id) {
            val done = when (pending) {
                "on" -> container.equals("Running", ignoreCase = true)
                "off" -> !container.equals("Running", ignoreCase = true)
                "gpu" -> pendingSpec.isBlank() || curName == pendingSpec
                else -> true
            }
            if (done) {
                pending = ""
                pendingSpec = ""
            } else {
                phase = when (pending) {
                    "on" -> "开机中"
                    "off" -> "关机中"
                    "gpu" -> "切换到 $pendingSpec 中"
                    else -> ""
                }
            }
        }
        val elapsed = if (phase.isNotBlank() && actionStart > 0)
            ((System.currentTimeMillis() - actionStart) / 1000).toInt() else 0
        if (phase.isBlank()) lastAction = ""

        return Api.CloudStatus(
            container = container,
            remainingHours = hours,
            signinText = signinText(si.optString("status")),
            rewardHours = reward,
            specs = names,
            specStock = stock,
            specPrices = prices,
            currentSpec = curName,
            currentPrice = curPrice,
            phase = phase,
            elapsed = elapsed,
            lastAction = lastAction,
            lastError = lastError,
            account = acc.id,
        )
    }

    /** 各账号机时与状态总览，供账号切换 chips 显示；并发查询避免逐个等待。 */
    fun accounts(ctx: Context): List<Api.CloudAccount> {
        val b = Creds.load(ctx) ?: return emptyList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(4, b.accounts.size.coerceAtLeast(1)))
        try {
            val futures = b.accounts.map { acc ->
                pool.submit<Api.CloudAccount> {
                    val lg = b.logins[acc.login]
                    var hours: Double? = null
                    var sign = ""
                    var reward: Double? = null
                    var st = ""
                    if (lg != null) {
                        try {
                            val res = resourceSummary(lg)
                            hours = toHours(res.optJSONObject("package")?.opt("remaining"))
                        } catch (_: Exception) {
                        }
                        try {
                            val si = signinStatus(lg)
                            sign = signinText(si.optString("status"))
                            reward = toHours(si.opt("rewardNum"))
                        } catch (_: Exception) {
                        }
                        try {
                            val o = call("GET", "$OPEN/workspaces/${acc.spaceKey}", openHeaders(lg))
                            val d = o.optJSONObject("data") ?: o
                            st = d.optJSONObject("status")?.optString("status") ?: d.optString("status")
                        } catch (_: Exception) {
                        }
                    }
                    Api.CloudAccount(acc.id, acc.label.ifBlank { acc.id }, hours, st, sign, reward)
                }
            }
            return futures.map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------------- 写操作 ----------------

    fun signin(ctx: Context, accountId: String): String {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("账号不存在")
        val lg = b.logins[acc.login] ?: throw IOException("缺少登录凭据")
        val before = signinStatus(lg)
        val text = signinText(before.optString("status"))
        if (before.optString("status") == "REWARDED") return "今日已签到，无需重复领取"
        call("POST", "$CONSOLE/billing/activityTask/$TASK_SIGN_IN/_reward", consoleHeaders(lg))
        val after = signinStatus(lg)
        return if (after.optString("status") == "REWARDED") "签到成功，已领取机时"
        else "已提交签到（${signinText(after.optString("status"))}）"
    }

    fun power(ctx: Context, on: Boolean, accountId: String): String {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("账号不存在")
        val lg = b.logins[acc.login] ?: throw IOException("缺少登录凭据")
        lastError = ""
        if (on) {
            val o = call("GET", "$OPEN/workspaces/${acc.spaceKey}", openHeaders(lg))
            val d = o.optJSONObject("data") ?: o
            val st = d.optJSONObject("status")?.optString("status") ?: d.optString("status")
            if (st.equals("Running", ignoreCase = true)) {
                pending = ""
                lastAction = "on"
                return "容器已在运行"
            }
            call("GET", "$BPI/workspaces/${acc.spaceKey}/restart", openHeaders(lg))
            pending = "on"
            pendingAccount = acc.id
            lastAction = "on"
            actionStart = System.currentTimeMillis()
            return "开机中"
        } else {
            val ws = workspaceToken(acc, lg)
            val h = consoleHeaders(lg) + mapOf("token" to "Bearer $ws")
            call("POST", "$CONSOLE/liteapps/${acc.appId}/stopAndDisableAutoStart", h, "{}")
            pending = "off"
            pendingAccount = acc.id
            lastAction = "off"
            actionStart = System.currentTimeMillis()
            return "关机中"
        }
    }

    fun gpu(ctx: Context, spec: String, accountId: String): String {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("账号不存在")
        val lg = b.logins[acc.login] ?: throw IOException("缺少登录凭据")
        val h = consoleHeadersFull(acc, lg)
        val arr = specs(acc, lg)
        var target: JSONObject? = null
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            if (s.optString("name") == spec) {
                target = s
                break
            }
        }
        val want = target ?: throw IOException("没有名为 $spec 的规格")
        if (want.optString("inventoryLevel") == "OUT_OF_STOCK" ||
            want.optJSONObject("runtimeSpec")?.optJSONObject("gpu")?.optString("inventoryLevel") == "OUT_OF_STOCK"
        ) {
            throw IOException("规格 $spec 当前无库存")
        }
        val body = JSONObject().put("workspace", JSONObject().put("runtimeSpec", want.optJSONObject("runtimeSpec")))
        call("POST", "$CONSOLE/liteapps/${acc.appId}/switch-resource-spec", h, body.toString())
        pending = "gpu"
        pendingSpec = spec
        pendingAccount = acc.id
        lastAction = "gpu"
        actionStart = System.currentTimeMillis()
        return "切换到 $spec 中"
    }

    fun link(ctx: Context, port: Int, accountId: String): String {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("账号不存在")
        val lg = b.logins[acc.login] ?: throw IOException("缺少登录凭据")
        val o = call("POST", "$BPI/workspaces/${acc.spaceKey}/links", openHeaders(lg), "{\"port\":$port}")
        val data = o.opt("data") ?: o
        val d = data as? JSONObject ?: throw IOException("未获取到端口链接")
        val url = d.optString("url", "")
        if (url.isNotBlank()) return url
        val host = d.optString("host", "")
        if (host.isNotBlank()) return "${d.optString("scheme", "https")}://$host"
        throw IOException("未获取到端口链接")
    }

    /** 在容器内执行一条命令（凭据用开放 API token，不落手机）。 */
    fun exec(ctx: Context, accountId: String, command: String, timeoutMs: Int = 20000): String {
        val b = Creds.load(ctx) ?: throw IOException("未导入凭据")
        val acc = Creds.account(ctx, accountId) ?: throw IOException("账号不存在")
        val lg = b.logins[acc.login] ?: throw IOException("缺少登录凭据")
        val body = JSONObject().put("command", command).put("timeoutMs", timeoutMs).toString()
        val o = call("POST", "https://${acc.spaceKey}--api.${acc.region}.cloudstudio.club/console",
            openHeaders(lg), body)
        return o.optString("stdout").orEmpty()
    }

    /** 通过容器 exec 调用 civitai CLI 下载模型到 ComfyUI 模型目录。 */
    fun civDownload(ctx: Context, versionId: Long, type: String, name: String, accountId: String): String {
        val status = status(ctx, accountId)
        if (!status.container.equals("Running", ignoreCase = true)) throw IOException("容器未开机")
        val folder = if (type.uppercase() in setOf("LORA", "LOC", "LOCON", "LYCORIS")) "loras" else "diffusion_models"
        val vid = versionId.toString()
        val cmd = (
            "mkdir -p /workspace/tmp_civ /workspace/ComfyUI/models/$folder ; " +
            "rm -f /workspace/tmp_civ/* ; " +
            "nohup bash -c 'civitai download $vid --out-dir /workspace/tmp_civ && " +
            "find /workspace/tmp_civ -maxdepth 3 -name \"*.safetensors\" " +
            "-exec mv -f {} /workspace/ComfyUI/models/$folder/ \\;' > /workspace/logs/civ_dl.log 2>&1 & echo started"
        )
        exec(ctx, accountId, cmd)
        dlState[vid] = "running"
        return "running"
    }

    fun civDownloadState(ctx: Context, versionId: Long, accountId: String): String {
        val vid = versionId.toString()
        if (dlState[vid] == null) return "unknown"
        if (dlState[vid] != "running") return dlState[vid] ?: "unknown"
        return try {
            val out = exec(ctx, accountId, "tail -n 6 /workspace/logs/civ_dl.log ; pgrep -f 'civitai download $vid' | head -1")
            val last = out.trim().split("\n").lastOrNull().orEmpty()
            val running = Regex("\\b\\d+\\b").containsMatchIn(last)
            if (!running) {
                val low = out.lowercase()
                dlState[vid] = if ("error" in low || "traceback" in low) "error" else "done"
            }
            dlState[vid] ?: "unknown"
        } catch (_: Exception) {
            "error"
        }
    }

    // ---------------- 手动粘贴凭据后的自动补全 ----------------

    private val SCOPES = listOf(
        "r:user", "r:user:id",
        "r:lite_app", "c:lite_app", "u:lite_app", "d:lite_app",
        "c:code_segment",
        "r:billing:limit_package", "c:billing:limit_package",
        "u:billing:limit_package", "d:billing:limit_package",
        "c:billing:limit_package:bind", "d:billing:limit_package:bind",
        "c:credential:bind", "d:credential:bind",
        "c:billing:resource", "r:billing:usage",
    )

    /** 仅凭 Cookie + djb2 XSRF 创建 90 天开放 API token，明文只出现在这一次响应里。 */
    private fun mintToken(c: Creds.Login): String {
        val arr = JSONArray()
        for (s in SCOPES) arr.put(s)
        val body = JSONObject()
            .put("description", "aalice-draw")
            .put("scopes", arr)
            .put("expiresIn", 90)
            .toString()
        val o = call("POST", "$CONSOLE/openToken", consoleHeaders(c), body)
        return o.optJSONObject("data")?.optString("token").orEmpty()
            .ifBlank { throw IOException("创建开放 API 令牌失败：响应无 token") }
    }

    private fun userIdOf(token: String): String {
        return try {
            val part = token.split('.')[1]
            val padded = part + "=".repeat((4 - part.length % 4) % 4)
            val raw = android.util.Base64.decode(padded, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING)
            JSONObject(String(raw, Charsets.UTF_8)).optString("userId")
        } catch (_: Exception) {
            ""
        }
    }

    private fun regionOf(webide: String): String {
        if (!webide.contains(".cloudstudio.")) return "ap-shanghai2"
        return try {
            val afterScheme = webide.substringAfter("://")
            val afterFirst = afterScheme.substringAfter(".")
            val region = afterFirst.substringBefore(".cloudstudio")
            region.ifBlank { "ap-shanghai2" }
        } catch (_: Exception) {
            "ap-shanghai2"
        }
    }

    /** 用已保存的 cookie（和可选 token）自动换取 token 并拉取全部容器列表，落盘加密保存。 */
    fun discover(ctx: Context): Pair<Int, String> {
        val b = Creds.load(ctx) ?: throw IOException("请先粘贴 cookie")
        val loginKey = "manual"
        val c = b.logins[loginKey] ?: b.logins.values.firstOrNull()
            ?: throw IOException("请先粘贴 cookie")
        var created = false
        var token = c.token
        if (token.isBlank()) {
            token = mintToken(c)
            created = true
        }
        val uid = userIdOf(token)
        val url = "$OPEN/liteapps?pageNumber=0&pageSize=50" +
            (if (uid.isNotBlank()) "&userId=$uid" else "")
        val o = call("GET", url, openHeaders(Creds.Login(c.cookie, c.skey, token)))
        val content = o.optJSONObject("data")?.optJSONArray("content")
            ?: o.optJSONArray("content")
            ?: JSONArray()
        val accounts = mutableListOf<Creds.Account>()
        for (i in 0 until content.length()) {
            val item = content.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val ws = item.optJSONObject("workspace") ?: JSONObject()
            val sk = ws.optString("spaceKey").ifBlank { item.optString("space_key") }
            if (id.isBlank() || sk.isBlank()) continue
            val webide = ws.optJSONObject("connections")?.optString("webIDE").orEmpty()
            val title = item.optString("title").ifBlank { item.optString("liteAppName").ifBlank { id } }
            accounts.add(Creds.Account(
                id = id,
                label = title,
                login = loginKey,
                appId = id,
                spaceKey = sk,
                region = regionOf(webide),
            ))
        }
        val logins = b.logins.toMutableMap()
        logins[loginKey] = Creds.Login(c.cookie, c.skey, token)
        Creds.save(ctx, Creds.Bundle(accounts, logins))
        val prefix = if (created) "已自动创建 90 天令牌，" else ""
        return accounts.size to "${prefix}发现 ${accounts.size} 个容器"
    }
}
