package com.adguardhome.android.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal const val DEFAULT_API = "https://api.deepseek.com"
internal const val DEFAULT_MODEL = "deepseek-flash"

internal class ModelError(val code: Int) : Exception()

internal class AiChannel(val address: String, private val key: String, val model: String) {
    private val uri = URI(address)
    val host: String = requireNotNull(uri.host)
    private val endpoint = address.trimEnd('/')
    private val route = listOf("/chat/completions","/responses","/messages").firstOrNull {
        endpoint.endsWith(it)
    } ?: "/chat/completions"
    private val base = endpoint.removeSuffix(route)
    init {
        require(uri.scheme == "https" || (uri.scheme == "http" && host in setOf("127.0.0.1","[::1]","localhost")))
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.port == -1 || uri.port in 1..65535)
        require(key.isNotEmpty() && key.all { it.code in 33..126 })
        require(model.isNotBlank() && model.length <= 256 && model.none { it.isISOControl() })
    }

    fun withModel(id: String) = AiChannel(address,key,id)

    private fun request(path: String, body: JSONObject? = null): JSONObject {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 10000
            conn.readTimeout = if (body == null) 15000 else 60000
            conn.setRequestProperty("Accept","application/json")
            if (route == "/messages") {
                conn.setRequestProperty("x-api-key", key)
                conn.setRequestProperty("anthropic-version","2023-06-01")
            } else conn.setRequestProperty("Authorization","Bearer $key")
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type","application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            if (conn.responseCode !in 200..299) throw ModelError(conn.responseCode)
            val text = conn.inputStream.bufferedReader().use { input ->
                val buffer = CharArray(8192)
                buildString {
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(length + count <= 2_000_000)
                        append(buffer,0,count)
                    }
                }
            }
            return JSONObject(text)
        } finally { conn.disconnect() }
    }

    fun models(): List<String> {
        val items = request("/models").getJSONArray("data")
        return (0 until items.length()).mapNotNull { items.optJSONObject(it)?.optString("id") }
            .filter { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) }.distinct().sorted()
    }

    fun analyse(instructions: String, prompt: String): JSONObject {
        val body = JSONObject().put("model",model)
        fun message(role: String, value: String) = JSONObject().put("role",role).put("content",value)
        val user = message("user",prompt)
        when (route) {
            "/responses" -> body.put("instructions",instructions).put("input",prompt).put("store",false)
            "/messages" -> body.put("system",instructions).put("messages",JSONArray().put(user)).put("max_tokens",3000)
            else -> body.put("messages",JSONArray().put(message("system",instructions)).put(user))
        }
        val reply = request(route,body)
        fun texts(array: JSONArray) = (0 until array.length()).joinToString("") {
            array.optJSONObject(it)?.optString("text").orEmpty()
        }
        val content = when (route) {
            "/responses" -> {
                val output = reply.getJSONArray("output")
                (0 until output.length()).joinToString("") {
                    output.optJSONObject(it)?.optJSONArray("content")?.let(::texts).orEmpty()
                }
            }
            "/messages" -> texts(reply.getJSONArray("content"))
            else -> reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
        return JSONObject(content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
    }

    fun save(context: Context) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,storageKey())
        val data = JSONArray().put(address).put(key).put(model).toString().toByteArray()
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(data),Base64.NO_WRAP)
        check(prefs(context).edit().putString("channel",encrypted).commit())
    }

    companion object {
        private const val ALIAS = "agh.ai.channel.v1"
        private fun prefs(context: Context) = context.getSharedPreferences("ai_channel",Context.MODE_PRIVATE)
        private fun storageKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS,null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
        fun clear(context: Context) { check(prefs(context).edit().remove("channel").commit()) }
        fun load(context: Context): AiChannel? {
            val raw = prefs(context).getString("channel",null) ?: return null
            val bytes = Base64.decode(raw,Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,storageKey(),GCMParameterSpec(128,bytes,0,12))
            val data = JSONArray(String(cipher.doFinal(bytes,12,bytes.size-12),Charsets.UTF_8))
            return AiChannel(data.getString(0),data.getString(1),data.getString(2))
        }
    }
}
