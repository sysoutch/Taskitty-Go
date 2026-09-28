package net.urage.taskitty.android

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class ApiFailure(val status: Int, message: String) : IOException(message)
data class DesktopWorkspace(val name: String, val path: String, val groupId: Long? = null)
data class DesktopWorkspaceGroup(val id: Long, val name: String, val icon: String?, val color: String?, val parentId: Long?)
data class SharedWorkspace(val id: String, val name: String, val role: String, val revision: Long)
class TaskittyApi(private val endpoint: String, private val token: String, private val workspace: String) {
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private fun execute(method: String, path: String, raw: String = "{}", authenticated: Boolean = true): String {
        val body = JSONObject(raw).apply { if (workspace.isNotBlank()) put("workspace", workspace) }
        val request = Request.Builder().url("$endpoint$path").apply { if (authenticated) header("Authorization", "Bearer $token") }
            .method(method, if (method == "GET") null else body.toString().toRequestBody("application/json".toMediaType())).build()
        return try {
            client.newCall(request).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiFailure(r.code, when (r.code) {
                    401, 403 -> if (authenticated) "Connection not authorized. Pair this phone from the desktop, then use its device token." else "That pairing code is invalid, expired, or was already used."
                    404 -> if (path.startsWith("/v1/shared-workspaces/"))
                        "The server does not provide the shared-board API yet. Deploy the current global-data-service build."
                    else "This item no longer exists on the desktop."
                    else -> "Desktop returned ${r.code}. " + runCatching { JSONObject(text).optString("error") }.getOrDefault("").take(180)
                })
                text
            }
        } catch (e: SSLException) {
            throw IOException("The desktop's TLS certificate was rejected by this phone. For Encrypted TLS pairing, install the desktop's self-signed certificate once under Settings → Security → Install certificates → CA, and make sure the server address matches one of its names or IPs.", e)
        }
    }
    fun health() { check(JSONObject(execute("GET", "/v1/health")).optString("service") == "taskitty-api") { "This address is not a Taskitty server." } }
    fun workspaces(): List<DesktopWorkspace> {
        val values = JSONArray(execute("POST", "/v1/workspaces"))
        return List(values.length()) { index -> values.getJSONObject(index) }.map { value ->
            DesktopWorkspace(value.optString("name", "Workspace"), value.getString("path"),
                if (value.isNull("group_id") || !value.has("group_id")) null else value.getLong("group_id"))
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
    fun sharedBoards(sharedWorkspace: String): List<Board> {
        val boardIndex = JSONArray(execute("GET", "/v1/shared-workspaces/$sharedWorkspace/boards"))
        return List(boardIndex.length()) { boardIndex.getJSONObject(it).getLong("id") }.map { boardId ->
            val value = JSONObject(execute("GET", "/v1/shared-workspaces/$sharedWorkspace/boards/$boardId"))
            Board(value.getLong("id"), value.optString("name"), value.optJSONArray("lists").objects().map { list ->
                TaskList(list.getLong("id"), list.optString("name"), list.optJSONArray("tasks").objects().map { task ->
                    TaskCard(
                        id = task.getLong("id"), listId = list.getLong("id"), name = task.optString("name"),
                        description = task.optString("description"), done = task.optBoolean("done"), due = task.optString("due")
                    )
                })
            })
        }
    }
    fun pair(code: String, deviceName: String): String = JSONObject(execute("POST", "/v1/pair", JSONObject().put("code", code.replace("-", "")).put("deviceName", deviceName).toString(), false)).getString("token")
    fun boards() = JSONArray(execute("POST", "/v1/boards")).toBoards()
    fun board(id: Long) = JSONArray().put(JSONObject(execute("POST", "/v1/boards/$id"))).toBoards().first()
    fun task(id: Long) = JSONObject(execute("POST", "/v1/tasks/$id")).getJSONObject("task")
    fun replay(item: QueueItem) = JSONObject(execute(item.method, item.path, item.body)).getLong("id")
}
