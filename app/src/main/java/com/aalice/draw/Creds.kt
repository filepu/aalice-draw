package com.aalice.draw

import android.content.Context
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 加密凭据存储：CloudStudio 的会话 Cookie 与开放 API 令牌只存手机，不进 APK、不进明文文件。
 *
 * 落盘密钥由 Android Keystore 生成并保管（支持硬件后端时进 TEE，不可导出），
 * SharedPreferences 里只存 AES-GCM 密文与 IV。
 * 首次通过电脑端导出的口令加密包导入，导入后销毁临时文件即可。
 */
object Creds {
    private const val ALIAS = "aalice_creds_v1"
    private const val PREFS = "aalice_creds_enc"
    private const val KEY_CT = "ct"
    private const val KEY_IV = "iv"
    private val AAD = "aalice-creds-v1".toByteArray(Charsets.UTF_8)
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ROUNDS = 150_000

    data class Login(val cookie: String, val skey: String, val token: String)
    data class Account(
        val id: String, val label: String, val login: String,
        val appId: String, val spaceKey: String, val region: String,
    )
    data class Bundle(val accounts: List<Account>, val logins: Map<String, Login>)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = ks.getEntry(ALIAS, null)
        if (entry is KeyStore.SecretKeyEntry) return entry.secretKey
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encrypt(key: SecretKey, plain: ByteArray): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        c.updateAAD(AAD)
        return c.doFinal(plain) to iv
    }

    private fun decrypt(key: SecretKey, ct: ByteArray, iv: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        c.updateAAD(AAD)
        return c.doFinal(ct)
    }

    fun hasAny(ctx: Context): Boolean =
        prefs(ctx).getString(KEY_CT, "").orEmpty().isNotBlank()

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY_CT).remove(KEY_IV).apply()
    }

    /** 保存整包凭据：明文仅在内存中序列化，立即用 Keystore 密钥加密落盘。 */
    fun save(ctx: Context, b: Bundle) {
        val lo = JSONObject()
        for ((k, v) in b.logins) {
            lo.put(k, JSONObject()
                .put("cookie", v.cookie)
                .put("skey", v.skey)
                .put("token", v.token))
        }
        val aa = JSONArray()
        for (a in b.accounts) {
            aa.put(JSONObject()
                .put("id", a.id)
                .put("label", a.label)
                .put("login", a.login)
                .put("appId", a.appId)
                .put("spaceKey", a.spaceKey)
                .put("region", a.region))
        }
        val plain = JSONObject().put("logins", lo).put("accounts", aa)
            .toString().toByteArray(Charsets.UTF_8)
        val (ct, iv) = encrypt(key(), plain)
        prefs(ctx).edit()
            .putString(KEY_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .apply()
    }

    /** 手动粘贴 cookie（token 选填）后先加密落盘，再由 Cloud.discover 补全 token 与容器列表。 */
    fun saveManual(ctx: Context, cookie: String, token: String) {
        val c = cookie.trim()
        require(c.isNotBlank()) { "请粘贴 cloudstudio-session cookie" }
        val login = Login(c, "", token.trim())
        save(ctx, Bundle(emptyList(), mapOf("manual" to login)))
    }

    /** 读取已解密的凭据；未导入时返回 null。 */
    fun load(ctx: Context): Bundle? {
        val ctB64 = prefs(ctx).getString(KEY_CT, "") ?: return null
        val ivB64 = prefs(ctx).getString(KEY_IV, "") ?: return null
        if (ctB64.isBlank() || ivB64.isBlank()) return null
        return try {
            val plain = decrypt(key(), Base64.decode(ctB64, Base64.DEFAULT), Base64.decode(ivB64, Base64.DEFAULT))
            parse(JSONObject(String(plain, Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
    }

    fun account(ctx: Context, id: String): Account? {
        val b = load(ctx) ?: return null
        return b.accounts.firstOrNull { it.id == id }
            ?: b.accounts.firstOrNull()
    }

    fun login(ctx: Context, id: String): Login? {
        val b = load(ctx) ?: return null
        val acc = account(ctx, id) ?: return null
        return b.logins[acc.login]
    }

    private fun parse(o: JSONObject): Bundle {
        val logins = mutableMapOf<String, Login>()
        val lo = o.optJSONObject("logins") ?: JSONObject()
        val lk = lo.keys()
        while (lk.hasNext()) {
            val k = lk.next()
            val v = lo.optJSONObject(k) ?: continue
            logins[k] = Login(
                v.optString("cookie", ""),
                v.optString("skey", ""),
                v.optString("token", ""),
            )
        }
        val accounts = mutableListOf<Account>()
        val aa = o.optJSONArray("accounts") ?: JSONArray()
        for (i in 0 until aa.length()) {
            val a = aa.optJSONObject(i) ?: continue
            accounts.add(
                Account(
                    a.optString("id", ""),
                    a.optString("label", ""),
                    a.optString("login", ""),
                    a.optString("appId", ""),
                    a.optString("spaceKey", ""),
                    a.optString("region", "ap-shanghai2"),
                ),
            )
        }
        return Bundle(accounts, logins)
    }

    /** 导入电脑端导出的口令加密包（JSON: v/salt/iv/ct，AES-256-GCM + PBKDF2）。 */
    fun importBundle(ctx: Context, raw: ByteArray, passphrase: String): Int {
        val file = JSONObject(String(raw, Charsets.UTF_8))
        require(file.optInt("v", 0) == 1) { "不支持的凭据包版本" }
        val salt = Base64.decode(file.optString("salt"), Base64.DEFAULT)
        val iv = Base64.decode(file.optString("iv"), Base64.DEFAULT)
        val ct = Base64.decode(file.optString("ct"), Base64.DEFAULT)
        require(salt.size >= 16 && iv.size == 12 && ct.size > 16) { "凭据包格式错误" }

        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ROUNDS, 256)
        val derived = factory.generateSecret(spec).encoded
        val passKey = SecretKeySpec(derived, "AES")
        val plain = decrypt(passKey, ct, iv)
        val o = JSONObject(String(plain, Charsets.UTF_8))
        val b = parse(o)
        require(b.accounts.isNotEmpty() && b.logins.isNotEmpty()) { "凭据包内容为空" }

        val (ct2, iv2) = encrypt(key(), plain)
        prefs(ctx).edit()
            .putString(KEY_CT, Base64.encodeToString(ct2, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(iv2, Base64.NO_WRAP))
            .apply()
        return b.accounts.size
    }
}
