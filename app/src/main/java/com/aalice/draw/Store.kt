package com.aalice.draw

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.OutputStream

/** Local preferences: server address and drawing options only. No credentials stored. */
object Store {
    private const val NAME = "aalice_draw_prefs"
    private const val KEY_SERVER = "server_url"
    private const val KEY_BRIDGE = "bridge_url"
    private const val KEY_ACCOUNT = "cloud_account"
    private const val KEY_PROMPT = "prompt"
    private const val KEY_PRESET = "preset"
    private const val KEY_NEGATIVE = "negative"
    private const val KEY_FEATURES = "features"
    private const val KEY_LORAS = "lora_strength"
    private const val KEY_SEED = "seed"
    private const val KEY_WIDTH = "width"
    private const val KEY_HEIGHT = "height"
    private const val KEY_ADV = "show_advanced"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun server(ctx: Context): String = prefs(ctx).getString(KEY_SERVER, "") ?: ""
    fun setServer(ctx: Context, url: String) {
        prefs(ctx).edit().putString(KEY_SERVER, url.trim()).apply()
    }

    fun bridge(ctx: Context): String = prefs(ctx).getString(KEY_BRIDGE, "") ?: ""
    fun setBridge(ctx: Context, url: String) {
        prefs(ctx).edit().putString(KEY_BRIDGE, url.trim()).apply()
    }

    /** 当前选用的云端账号（桥接侧容器条目名，如 aaalice_b_app）；空 = 默认账号。 */
    fun account(ctx: Context): String = prefs(ctx).getString(KEY_ACCOUNT, "") ?: ""
    fun setAccount(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_ACCOUNT, id.trim()).apply()
    }

    fun prompt(ctx: Context): String = prefs(ctx).getString(KEY_PROMPT, "") ?: ""
    fun setPrompt(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_PROMPT, v).apply()
    }

    fun preset(ctx: Context): String = prefs(ctx).getString(KEY_PRESET, "anima-turbo") ?: "anima-turbo"
    fun setPreset(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_PRESET, v).apply()
    }

    fun negative(ctx: Context): String = prefs(ctx).getString(KEY_NEGATIVE, "") ?: ""
    fun setNegative(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_NEGATIVE, v).apply()
    }

    fun features(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_FEATURES, emptySet())?.toSet() ?: emptySet()
    fun setFeatures(ctx: Context, v: Set<String>) {
        prefs(ctx).edit().putStringSet(KEY_FEATURES, v).apply()
    }

    fun loraStrength(ctx: Context): Map<String, Float> {
        val raw = prefs(ctx).getString(KEY_LORAS, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        return try {
            val o = org.json.JSONObject(raw)
            val m = mutableMapOf<String, Float>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                m[k] = o.optDouble(k, 0.85).toFloat()
            }
            m
        } catch (_: Exception) {
            emptyMap()
        }
    }
    fun setLoraStrength(ctx: Context, v: Map<String, Float>) {
        val o = org.json.JSONObject()
        for ((k, s) in v) o.put(k, s.toDouble())
        prefs(ctx).edit().putString(KEY_LORAS, o.toString()).apply()
    }

    fun seed(ctx: Context): String = prefs(ctx).getString(KEY_SEED, "") ?: ""
    fun setSeed(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_SEED, v).apply()
    }

    fun width(ctx: Context): Int = prefs(ctx).getInt(KEY_WIDTH, 1024)
    fun setWidth(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(KEY_WIDTH, v).apply()
    }

    fun height(ctx: Context): Int = prefs(ctx).getInt(KEY_HEIGHT, 1536)
    fun setHeight(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt(KEY_HEIGHT, v).apply()
    }

    fun showAdvanced(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ADV, false)
    fun setShowAdvanced(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ADV, v).apply()
    }

    fun saveToGallery(ctx: Context, bitmap: Bitmap, filename: String): String {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename.ifBlank { "aalice_${System.currentTimeMillis()}.png" })
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AaaliceDraw")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("无法创建相册条目")
        val out: OutputStream = resolver.openOutputStream(uri) ?: throw IllegalStateException("无法写入相册")
        out.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri.toString()
    }
}
