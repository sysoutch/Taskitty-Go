package net.urage.taskitty.android

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TaskImage(val name: String, val mime: String, val dataBase64: String) {
    fun json() = JSONObject().put("name", name).put("mime", mime).put("data_base64", dataBase64)
    companion object { fun from(o: JSONObject) = TaskImage(o.optString("name", "Image"), o.optString("mime"), o.optString("data_base64")) }
}

data class TaskCard(
    val id: Long, val listId: Long, val name: String, val description: String = "",
    val done: Boolean = false, val doing: Boolean = false, val onHold: Boolean = false,
    val due: String = "", val tags: List<String> = emptyList(), val comments: Int = 0,
    val pending: Boolean = false, val images: List<TaskImage> = emptyList()
) {
    fun json() = JSONObject().put("id", id).put("list_id", listId).put("name", name)
        .put("description", description).put("done", done).put("doing", doing).put("on_hold", onHold)
        .put("due_datetime", due).put("tags", JSONArray(tags.map { JSONObject().put("name", it) }))
        .put("comment_count", comments).put("pending", pending).put("images", JSONArray(images.map { it.json() }))
    companion object {
        fun from(o: JSONObject) = TaskCard(o.getLong("id"), o.getLong("list_id"), o.optString("name"),
            o.string("description"), o.optBoolean("done"), o.optBoolean("doing"), o.optBoolean("on_hold"),
            if (o.has("due")) o.string("due") else o.string("due_datetime"), o.optJSONArray("tags").objects().map { it.optString("name") },
            o.optJSONArray("comments")?.length() ?: o.optInt("comment_count"), o.optBoolean("pending"),
            o.optJSONArray("images").objects().map(TaskImage::from))
    }
}
data class TaskList(val id: Long, val name: String, val tasks: List<TaskCard> = emptyList()) {
    fun json() = JSONObject().put("id", id).put("name", name).put("tasks", JSONArray(tasks.map { it.json() }))
}
data class Board(val id: Long, val name: String, val lists: List<TaskList> = emptyList()) {
    fun json() = JSONObject().put("id", id).put("name", name).put("lists", JSONArray(lists.map { it.json() }))
}
data class QueueItem(
    val id: String = UUID.randomUUID().toString(), val method: String, val path: String,
    val body: String, val createdAt: Long = System.currentTimeMillis(), val attempts: Int = 0,
    val lastError: String? = null, val state: String = "pending", val title: String = "Task change", val base: String = "", val conflict: String = ""
) {
    fun json() = JSONObject().put("id", id).put("method", method).put("path", path).put("body", body)
        .put("createdAt", createdAt).put("attempts", attempts).put("lastError", lastError)
        .put("state", state).put("title", title).put("base", base).put("conflict", conflict)
    companion object {
        fun from(o: JSONObject) = QueueItem(o.getString("id"), o.getString("method"), o.getString("path"),
            o.getString("body"), o.getLong("createdAt"), o.optInt("attempts"), o.string("lastError").ifBlank { null },
            o.optString("state", "pending"), o.optString("title", "Task change"), o.string("base"), o.string("conflict"))
    }
}
fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
fun JSONArray.toBoards(): List<Board> = objects().map { b -> Board(b.getLong("id"), b.optString("name"),
    b.optJSONArray("lists").objects().map { l -> TaskList(l.getLong("id"), l.optString("name"), l.optJSONArray("tasks").objects().map(TaskCard::from)) }) }
