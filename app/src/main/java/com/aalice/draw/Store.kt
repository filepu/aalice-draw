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
    private const val KEY_PROMPT = "prompt"
    private const val KEY_PRESET = "preset"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun server(ctx: Context): String = prefs(ctx).getString(KEY_SERVER, "") ?: ""
    fun setServer(ctx: Context, url: String) {
        prefs(ctx).edit().putString(KEY_SERVER, url.trim()).apply()
    }

    fun bridge(ctx: Context): String = prefs(ctx).getString(KEY_BRIDGE, "") ?: ""
    fun setBridge(ctx: Context, url: String) {
        prefs(ctx).edit().putString(KEY_BRIDGE, url.trim()).apply()
    }

    fun prompt(ctx: Context): String = prefs(ctx).getString(KEY_PROMPT, "") ?: ""
    fun setPrompt(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_PROMPT, v).apply()
    }

    fun preset(ctx: Context): String = prefs(ctx).getString(KEY_PRESET, "anima-turbo") ?: "anima-turbo"
    fun setPreset(ctx: Context, v: String) {
        prefs(ctx).edit().putString(KEY_PRESET, v).apply()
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
