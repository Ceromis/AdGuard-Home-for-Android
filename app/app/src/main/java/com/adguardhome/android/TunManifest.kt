package com.adguardhome.android

import android.util.Base64
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

class TunManifest private constructor(
    val raw: String,
    val version: String,
    val file: String,
    val size: Long,
    val hash: String,
    val core: String,
    val minModuleVersionCode: Int,
) {
    fun newerThan(other: String): Boolean {
        val a = version.split(".").map { it.toInt() }
        val b = other.split(".").map { it.toIntOrNull() ?: return false }
        if (b.size != 3) return false
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    fun verify(archive: File) {
        require(archive.length() == size) { "插件大小与清单不符" }
        val digest = MessageDigest.getInstance("SHA-256")
        archive.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == hash) { "插件 SHA-256 校验失败" }
    }

    companion object {
        const val ROOT = "https://raw.githubusercontent.com/Ceromis/AdGuard-Home-for-Android/main/tun/"
        private const val KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA20Dr1gPBN2XK24b5kwW+kyWi9xAJfmaR6cPBvOLOuTzvoEjxBd0Rqti3QFgpmLczIl5lAuWYdmU4HT6Hg1yPR7KF6AelxnKci3KeDbPcmk0oizPwAmooml84lQ7Fj9ebIQxGJi03aEyxfHW6WwGFZRBuT19d27vqDF6XTUTamb91VjlHgXK5X/Q413clBJ3o8/pir4GQCOn0PoqM0HZttYpaHYpAqYbTkBFbZ2cmguFdc2lwKGIKscxdFGrIDA4vvrbxwv9uRI21I5kmydwgKRXCfwYwf5lQor7U9c0ccL3re01K3a9UR5fFMdKl0zZm1KoDuRe4hwOoDYg/n9XTVFYUyxsURCcGurt46LmPFP3LmAXYM0qZw1cHcjf136V9PNZkGAcLUFE9wNY7hBcHfAGykUnm0e4tNEpadwON7IdbfD3ZrdLyCO3hcg1m8jaz6XbdeuQwVT/mG6AOXZ5XqCsn3zvaRcw8H67zjxMCJQ+pCRIdBeb52Iu9t4Vsnd4VAgMBAAE="
        private val fields = listOf("id", "name", "version", "api", "abi", "core", "file", "sha256", "size", "minModuleVersionCode")

        fun parse(raw: String, module: Int): TunManifest {
            require(raw.length in 1..8192)
            val json = JSONObject(raw)
            val payload = fields.joinToString("\n") {
                json.get(it).toString().also { value -> require(value.none { c -> c.isISOControl() }) }
            }
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(KEY, Base64.DEFAULT)))
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(key)
            verifier.update(payload.toByteArray())
            require(verifier.verify(Base64.decode(json.getString("signature"), Base64.DEFAULT))) { "插件清单签名无效" }
            require(json.getString("id") == "tun" && json.getInt("api") == 1 && json.getString("abi") == "arm64-v8a")
            val minModule = json.getInt("minModuleVersionCode")
            require(module >= minModule) { "需要主模块版本码 ≥ $minModule，请先更新主模块" }
            val version = json.getString("version")
            val file = json.getString("file")
            val size = json.getLong("size")
            require(version.matches(Regex("[0-9]{1,5}(\\.[0-9]{1,5}){2}")) && file == "AGH-Mihomo-$version-arm64.zip")
            require(size in 1L..48L * 1024 * 1024)
            return TunManifest(raw, version, file, size, json.getString("sha256"), json.optString("core", ""), minModule)
        }

        fun fetch(): TunManifest {
            val conn = URL(ROOT + "manifest.json").openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                if (conn.responseCode != 200) throw IOException("GitHub 清单 HTTP " + conn.responseCode)
                val data = ByteArray(8193)
                var used = 0
                conn.inputStream.use {
                    while (used < data.size) {
                        val n = it.read(data, used, data.size - used)
                        if (n < 0) break
                        used += n
                    }
                }
                require(used < data.size)
                return parse(String(data, 0, used, Charsets.UTF_8), Int.MAX_VALUE)
            } finally { conn.disconnect() }
        }

        // app_process runs this from the module's bundled APK, after staging
        // both inputs in root-only storage and before extracting executables.
        @JvmStatic fun main(args: Array<String>) {
            val manifest = parse(File(args[0]).readText(), args[2].toInt())
            manifest.verify(File(args[1]))
            if (args.size > 3) require(manifest.newerThan(args[3])) { "需要更高版本" }
            println(manifest.version)
        }
    }
}
