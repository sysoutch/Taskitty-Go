package net.urage.taskitty.android

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

class ApiFailure(val status: Int, message: String) : IOException(message)
data class DesktopWorkspace(val name: String, val path: String, val groupId: Long? = null, val favorite: Boolean = false)
data class DesktopWorkspaceGroup(val id: Long, val name: String, val icon: String?, val color: String?, val parentId: Long?)
data class SharedWorkspace(val id: String, val name: String, val role: String, val revision: Long)
class TaskittyApi(private val endpoint: String, private val token: String, private val workspace: String, private val certificateFingerprint: String = "") {
    init {
        // Pairing and workspace discovery intentionally have no selected
        // workspace yet, so the transport policy cannot infer its mode here.
        // The online-connection store separately enforces HTTPS.
        EndpointPolicy.desktop(endpoint)
    }
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false).apply {
        if (endpoint.startsWith("https://") && certificateFingerprint.isNotBlank()) {
            val trust = PinnedCompanionTls(certificateFingerprint)
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
            sslSocketFactory(context.socketFactory, trust)
        }
    }
        .connectTimeout(8, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private fun execute(method: String, path: String, raw: String = "{}", authenticated: Boolean = true): String {
        val body = JSONObject(raw).apply { if (workspace.isNotBlank()) put("workspace", workspace) }
        val request = Request.Builder().url("$endpoint$path").apply { if (authenticated) header("Authorization", "Bearer $token") }
            .method(method, if (method == "GET") null else body.toString().toRequestBody("application/json".toMediaType())).build()
        return try {
            client.newCall(request).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val serverError = runCatching { JSONObject(text).optString("error") }
                        .getOrDefault("").replace(Regex("\\s+"), " ").trim().take(180)
                    val retryAfter = r.header("Retry-After")?.toLongOrNull()?.takeIf { it > 0 }
                    throw ApiFailure(r.code, when (r.code) {
                    401, 403 -> if (r.code == 403 && serverError.isNotBlank()) serverError else if (authenticated) "Connection not authorized. Pair this phone from the desktop, then use its device token." else "That pairing code is invalid, expired, or was already used."
                    429 -> "The service is busy and rejected this request. Wait ${retryAfter ?: 60} seconds before retrying; queued changes remain on this phone."
                    404 -> if (path.startsWith("/v1/shared-workspaces/"))
                        "Shared service $endpoint returned 404 for $path" +
                            serverError.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty() +
                            ". Check that this exact service URL contains the selected workspace."
                    else "This item no longer exists on the desktop."
                    else -> "Service $endpoint returned ${r.code} for $path." +
                        serverError.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                })
                }
                text
            }
        } catch (e: SSLException) {
            throw IOException("The desktop's TLS certificate was rejected. For a self-signed companion, enter the SHA-256 fingerprint displayed in Taskitty Rust while pairing; do not install it as a device-wide CA.", e)
        }
    }
    fun health() { check(JSONObject(execute("GET", "/v1/health")).optString("service") == "taskitty-api") { "This address is not a Taskitty server." } }
    fun workspaces(): List<DesktopWorkspace> {
        val values = JSONArray(execute("POST", "/v1/workspaces"))
        return List(values.length()) { index -> values.getJSONObject(index) }.map { value ->
            DesktopWorkspace(value.optString("name", "Workspace"), value.getString("path"),
                if (value.isNull("group_id") || !value.has("group_id")) null else value.getLong("group_id"), value.optBoolean("favorite"))
        }
    }
    fun workspaceGroups(): List<DesktopWorkspaceGroup> {
        val values = JSONArray(execute("POST", "/v1/workspace-groups"))
        return List(values.length()) { index -> values.getJSONObject(index) }.map { value ->
            DesktopWorkspaceGroup(value.getLong("id"), value.getString("name"),
                if (value.isNull("icon") || !value.has("icon")) null else value.optString("icon").takeIf { it.isNotBlank() },
                if (value.isNull("color") || !value.has("color")) null else value.optString("color").takeIf { it.isNotBlank() },
                if (value.isNull("parent_id") || !value.has("parent_id")) null else value.getLong("parent_id"))
        }
    }
    fun sharedWorkspaces(): List<SharedWorkspace> {
        val values = JSONArray(execute("GET", "/v1/workspaces"))
        return List(values.length()) { values.getJSONObject(it) }.map { value ->
            SharedWorkspace(value.getString("id"), value.optString("name", "Shared workspace"), value.optString("role", "member"), value.optLong("revision", 0))
        }
    }
    /** Password is exchanged over HTTPS for a bearer token and is never persisted. */
    fun loginSharedService(email: String, password: String): String {
        require(email.isNotBlank() && password.isNotEmpty()) { "Enter your account email and password." }
        return JSONObject(execute("POST", "/v1/auth/login", JSONObject().put("email", email.trim()).put("password", password).toString(), authenticated = false))
            .getString("token")
            .also { require(it.isNotBlank()) { "Shared service returned an empty sign-in token." } }
    }
    fun sharedBoards(sharedWorkspace: String): List<Board> {
        val boardIndex = JSONArray(execute("GET", "/v1/shared-workspaces/$sharedWorkspace/boards"))
        return List(boardIndex.length()) { boardIndex.getJSONObject(it).getLong("id") }.map { boardId ->
            val value = JSONObject(execute("GET", "/v1/shared-workspaces/$sharedWorkspace/boards/$boardId"))
            Board(value.getLong("id"), value.optString("name"), value.optJSONArray("lists").objects().map { list ->
                TaskList(list.getLong("id"), list.optString("name"), list.optJSONArray("tasks").objects().map { task ->
                    TaskCard(
                        id = task.getLong("id"), listId = list.getLong("id"), name = task.optString("name"),
                        description = task.optString("description"), done = task.optBoolean("done"), doing = task.optBoolean("doing"), onHold = task.optBoolean("on_hold"),
                        due = task.optString("due"), tags = task.optJSONArray("tags").objects().map { it.optString("name") },
                        comments = task.optInt("comment_count"), images = task.optJSONArray("images").objects().map(TaskImage::from),
                        attachments = task.optJSONArray("attachments").objects().map(TaskAttachment::from)
                    )
                })
            })
        }
    }
    fun sharedTask(sharedWorkspace: String, taskId: Long): JSONObject =
        JSONObject(execute("GET", "/v1/shared-workspaces/$sharedWorkspace/tasks/$taskId"))
    fun createSharedTask(sharedWorkspace: String, body: JSONObject): JSONObject =
        JSONObject(execute("POST", "/v1/shared-workspaces/$sharedWorkspace/tasks", body.toString()))
    fun updateSharedTask(sharedWorkspace: String, taskId: Long, body: JSONObject): JSONObject =
        JSONObject(execute("PATCH", "/v1/shared-workspaces/$sharedWorkspace/tasks/$taskId", body.toString()))
    /** Downloads one task attachment the user confirmed, bounded to the
     * service's 50 MiB object limit. Bytes stay in memory; callers decide
     * whether to preview them or hand them to a user-chosen document. */
    fun downloadSharedAttachment(sharedWorkspace: String, taskId: Long, attachmentId: Long): ByteArray {
        require(taskId > 0 && attachmentId > 0) { "This attachment is not available on the shared service." }
        val limit = 50L * 1024 * 1024
        val request = Request.Builder().url("$endpoint/v1/shared-workspaces/$sharedWorkspace/tasks/$taskId/attachments/$attachmentId")
            .header("Authorization", "Bearer $token").get().build()
        return client.newBuilder().callTimeout(3, TimeUnit.MINUTES).readTimeout(60, TimeUnit.SECONDS).build()
            .newCall(request).execute().use { r ->
                if (!r.isSuccessful) throw ApiFailure(r.code, when (r.code) {
                    401, 403 -> "Sign in to the shared service again to download attachments."
                    404 -> "This attachment is no longer on the shared service. Sync and try again."
                    413 -> "This attachment is too large to download on the phone."
                    else -> "Service $endpoint returned ${r.code} while downloading the attachment."
                })
                val body = r.body ?: throw IOException("The shared service sent an empty attachment.")
                require(body.contentLength() <= limit) { "This attachment is larger than 50 MiB." }
                body.byteStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= limit) { "This attachment is larger than 50 MiB." }
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray().also { require(it.isNotEmpty()) { "The shared service sent an empty attachment." } }
                }
            }
    }
    fun deleteSharedWorkspace(sharedWorkspace: String) {
        execute("DELETE", "/v1/workspaces/$sharedWorkspace")
    }
    /** Sends at most the desktop API's 20 MiB decoded-byte attachment limit. */
    fun attachTaskFile(taskId: Long, name: String, bytes: ByteArray): JSONObject {
        require(taskId > 0 && name.isNotBlank()) { "Choose an existing task and a file name." }
        require(bytes.isNotEmpty() && bytes.size <= 20 * 1024 * 1024) { "Attachments must be between 1 byte and 20 MiB." }
        val body = JSONObject().put("name", name.trim()).put("data_base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        return JSONObject(execute("POST", "/v1/tasks/$taskId/attachments", body.toString()))
    }
    fun pair(code: String, deviceName: String): String = JSONObject(execute("POST", "/v1/pair", JSONObject().put("code", code.replace("-", "")).put("deviceName", deviceName).toString(), false)).getString("token")
    fun boards() = JSONArray(execute("POST", "/v1/boards")).toBoards()
    fun board(id: Long) = JSONArray().put(JSONObject(execute("POST", "/v1/boards/$id"))).toBoards().first()
    fun task(id: Long) = JSONObject(execute("POST", "/v1/tasks/$id")).getJSONObject("task")
    fun automationWorker(): JSONObject = JSONObject(execute("GET", "/v1/automation/worker"))
    fun saveAutomationWorker(config: JSONObject): JSONObject = JSONObject(execute("POST", "/v1/automation/worker", config.toString()))
    fun runAutomationWorker(taskId: Long?, prompt: String? = null): JSONObject = JSONObject(execute("POST", "/v1/automation/worker/run",
        JSONObject().put("task_id", taskId ?: JSONObject.NULL).put("prompt", prompt ?: JSONObject.NULL).toString()))
    fun replay(item: QueueItem) = JSONObject(execute(item.method, item.path, item.body)).getLong("id")
}
