package lagbao.csbackup

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Sao lưu các file .cs3 đã cài lên GitHub qua REST API.
 * Chỉ dùng thư viện có sẵn của Android/Java (HttpURLConnection, org.json), chạy ở luồng nền.
 *
 * Kết quả trong repo:
 *   plugins/<Tên>.cs3   các plugin
 *   plugins.json        danh sách theo định dạng CloudStream (url trỏ về raw của repo này)
 *   repo.json           để thêm vào CloudStream khi repo được chuyển công khai
 */
object GitHubBackup {
    private const val TAG = "CsBackup"
    private const val API = "https://api.github.com"
    private const val FOLDER = "plugins"

    // CloudStream lưu plugin tải từ repo tại: <filesDir>/Extensions/<thư mục repo>/<tên>.<hash>.cs3
    private const val EXT_FOLDER = "Extensions"

    class Item(val file: File, val name: String, val version: Int, val source: String) {
        var path: String = ""
    }

    // ---------- Quét plugin trên máy ----------
    fun scan(ctx: Context): List<Item> {
        val root = File(ctx.filesDir, EXT_FOLDER)
        val files = root.listFiles()?.filter { it.isDirectory }?.flatMap { dir ->
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".cs3") } ?: emptyList()
        } ?: emptyList()
        return files.map { f ->
            val m = readManifest(f)
            Item(
                file = f,
                name = m?.optString("name")?.takeIf { it.isNotBlank() } ?: f.name.substringBefore('.'),
                version = m?.optInt("version", 1) ?: 1,
                source = f.parentFile?.name ?: "",
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun readManifest(f: File): JSONObject? = runCatching {
        ZipFile(f).use { z ->
            val e = z.getEntry("manifest.json") ?: return@use null
            JSONObject(z.getInputStream(e).bufferedReader().readText())
        }
    }.getOrNull()

    // ---------- HTTP ----------
    private class Resp(val code: Int, val body: String)

    private fun call(method: String, url: String, token: String, body: String? = null): Resp {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "CsBackup-CloudStream")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return Resp(code, text)
        } finally {
            c.disconnect()
        }
    }

    // SHA của git blob = sha1("blob <độ dài>\0" + nội dung): so với GitHub để bỏ qua file không đổi.
    private fun gitBlobSha(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8))
        md.update(bytes)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Tải 1 file lên; trả về "new", "updated" hoặc "same". Ném lỗi nếu thất bại. */
    private fun putFile(token: String, repo: String, path: String, bytes: ByteArray, message: String): String {
        val url = "$API/repos/$repo/contents/$path"
        val existing = call("GET", url, token)
        val oldSha = if (existing.code == 200) JSONObject(existing.body).optString("sha") else null
        if (oldSha != null && oldSha == gitBlobSha(bytes)) return "same"

        val payload = JSONObject()
            .put("message", message)
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        if (oldSha != null) payload.put("sha", oldSha)
        val r = call("PUT", url, token, payload.toString())
        if (r.code != 200 && r.code != 201) {
            val msg = runCatching { JSONObject(r.body).optString("message") }.getOrNull().orEmpty()
            throw IllegalStateException("HTTP ${r.code} $msg")
        }
        return if (oldSha == null) "new" else "updated"
    }

    // ---------- Sao lưu ----------
    fun run(ctx: Context, token: String, repoInput: String, progress: (String) -> Unit): String {
        val repo = repoInput.trim().removePrefix("https://github.com/").trim('/')
        if (!Regex("""^[\w.-]+/[\w.-]+$""").matches(repo)) return "❌ Tên repo phải có dạng tài-khoản/tên-repo"
        if (token.isBlank()) return "❌ Chưa nhập token GitHub"

        progress("Đang kiểm tra repo $repo...")
        val info = call("GET", "$API/repos/$repo", token)
        when (info.code) {
            200 -> {}
            401 -> return "❌ Token sai hoặc đã hết hạn."
            403 -> return "❌ Token không có quyền truy cập repo này."
            404 -> return "❌ Không thấy repo $repo, hoặc token không được cấp quyền vào repo này."
            else -> return "❌ Lỗi khi kiểm tra repo: HTTP ${info.code}"
        }
        val repoJson = JSONObject(info.body)
        val branch = repoJson.optString("default_branch", "main").ifBlank { "main" }
        val isPrivate = repoJson.optBoolean("private", false)

        val items = scan(ctx)
        if (items.isEmpty()) return "❌ Không tìm thấy plugin nào trên máy."

        // Đặt tên file trong repo, tránh trùng khi 2 repo có plugin cùng tên
        val used = HashSet<String>()
        for (it in items) {
            val safe = it.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            var p = "$FOLDER/$safe.cs3"
            if (!used.add(p)) {
                p = "$FOLDER/$safe-${it.source.hashCode().toUInt().toString(16)}.cs3"
                used.add(p)
            }
            it.path = p
        }

        var added = 0
        var updated = 0
        var same = 0
        val failed = ArrayList<String>()
        val pluginList = JSONArray()
        val raw = "https://raw.githubusercontent.com/$repo/$branch"

        items.forEachIndexed { i, it ->
            progress("(${i + 1}/${items.size}) ${it.name}...")
            try {
                val bytes = it.file.readBytes()
                when (putFile(token, repo, it.path, bytes, "Backup ${it.name} v${it.version}")) {
                    "new" -> added++
                    "updated" -> updated++
                    else -> same++
                }
                pluginList.put(
                    JSONObject()
                        .put("url", "$raw/${it.path}")
                        .put("status", 1)
                        .put("version", it.version)
                        .put("apiVersion", 1)
                        .put("name", it.name)
                        .put("internalName", it.name)
                        .put("authors", JSONArray())
                        .put("description", "Bản sao lưu (nguồn gốc: ${it.source})")
                        .put("fileSize", bytes.size.toLong())
                )
            } catch (e: Exception) {
                Log.d(TAG, "fail ${it.name}: ${e.message}")
                failed.add("${it.name} (${e.message})")
            }
        }

        progress("Đang cập nhật plugins.json và repo.json...")
        try {
            putFile(token, repo, "plugins.json", pluginList.toString(2).toByteArray(), "Cập nhật plugins.json")
            val repoFile = JSONObject()
                .put("name", "Bản sao lưu plugin của ${repo.substringBefore('/')}")
                .put("description", "Sao lưu bằng CsBackup")
                .put("manifestVersion", 1)
                .put("pluginLists", JSONArray().put("$raw/plugins.json"))
            putFile(token, repo, "repo.json", repoFile.toString(2).toByteArray(), "Cập nhật repo.json")
        } catch (e: Exception) {
            failed.add("plugins.json/repo.json (${e.message})")
        }

        return buildString {
            append(if (failed.isEmpty()) "✅ Sao lưu xong ${items.size} plugin" else "⚠️ Sao lưu xong, có lỗi")
            append("\nMới: $added · Cập nhật: $updated · Không đổi: $same")
            if (failed.isNotEmpty()) append("\nLỗi: " + failed.joinToString("; "))
            append("\nRepo: github.com/$repo (${if (isPrivate) "riêng tư" else "CÔNG KHAI"})")
            if (!isPrivate) append("\nLink thêm vào CloudStream: $raw/repo.json")
        }
    }
}
