package net.urage.taskitty.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class WorkspaceModel(app: Application) : AndroidViewModel(app) {
    val store = QueueStore(app)
    val changed = MutableLiveData(0)
    var boards: List<Board> = emptyList(); private set
    var queue: List<QueueItem> = emptyList(); private set
    var selectedBoard = -1L
    var page = "Boards"
    var selectedList = 0L
    var filter = "All"
    var search = ""
    var busy = false; private set
    var status = "Your workspace, wherever you are."; private set
    var lastSync = 0L; private set
    var error: String? = null; private set
    var storageFailure = false; private set
    var onlineMode = false; private set
    val onlineWorkspaceName get() = store.onlineWorkspaceName()
    private var nextId = -100L
    private var boardSource = "local"
    /** Last shared-service revision rendered into [boards]. Zero forces one initial pull. */
    private var onlineRevision = 0L
    init {
        onlineMode = store.connectionMode() == "online" && store.onlineWorkspace().isNotBlank()
        try {
            val data = store.data()?.let(::JSONObject)
            boards = data?.optJSONArray("boards")?.toBoards() ?: emptyList()
            queue = data?.optJSONArray("queue")?.objects()?.map(QueueItem::from) ?: store.legacyQueue()
            queue = queue.map { if (it.state == "sending") it.copy(state = "review", lastError = "The app stopped while sending. Check the desktop before retrying.") else it }
            nextId = data?.optLong("nextId", -100) ?: -100
            selectedBoard = data?.optLong("selectedBoard", -1) ?: -1
            lastSync = data?.optLong("lastSync") ?: 0
            boardSource = data?.optString("boardSource", "local") ?: "local"
            onlineRevision = data?.optLong("onlineRevision", 0) ?: 0
            val expectedSource = if (onlineMode) "online:${store.onlineWorkspace()}" else "desktop:${store.workspace()}"
            if (boardSource != expectedSource) {
                boards = boards.filter { it.id < 0 }
                selectedBoard = -1
                lastSync = 0
                boardSource = expectedSource
            }
            if (boards.none { it.id == -1L }) boards = listOf(Board(-1, "Personal", listOf(TaskList(-2, "To do"), TaskList(-3, "In progress"), TaskList(-4, "Done")))) + boards
            persist()
        } catch (e: Exception) { storageFailure = true; error = "Local data could not be opened. Your saved data has not been replaced."; status = error!! }
        runCatching { store.migrateLegacyToken() }.onFailure { error = "Re-enter your desktop token in Connection settings." }
    }
    val board get() = boards.find { it.id == selectedBoard } ?: boards.firstOrNull()
    fun notifyChange() { changed.value = (changed.value ?: 0) + 1 }
    private fun persist() {
        check(!storageFailure) { "Local storage needs attention. Saved data has not been replaced." }
        store.save(JSONObject().put("boards", JSONArray(boards.map { it.json() })).put("queue", JSONArray(queue.map { it.json() }))
            .put("nextId", nextId).put("selectedBoard", selectedBoard).put("lastSync", lastSync).put("boardSource", boardSource).put("onlineRevision", onlineRevision).toString())
    }
    fun select(id: Long) { selectedBoard = id; selectedList = 0; persist(); notifyChange() }
    fun visibleTasks(): List<TaskCard> = board?.lists.orEmpty().filter { selectedList == 0L || selectedList == it.id }.flatMap { it.tasks }.filter { t ->
        (search.isBlank() || "${t.name} ${t.description} ${t.tags.joinToString()}".contains(search, true)) && when(filter) {
            "Open" -> !t.done; "Done" -> t.done; "Due" -> t.due.isNotBlank() && !t.done; else -> true
        }
    }
    fun saveTask(existing: TaskCard?, name: String, description: String, listId: Long, done: Boolean, due: String) {
        require(!busy) { "Wait for sync to finish." }; check(!storageFailure)
        require(name.trim().isNotEmpty()) { "Give your task a title." }
        require(boards.any { b -> b.lists.any { it.id == listId } }) { "Choose a list first." }
        require(existing?.pending != true) { "Sync or resolve this task's pending change first." }
        val remote = listId > 0
        if (onlineMode) {
            require(onlineRevision > 0) { "Refresh the shared workspace before editing." }
            if (existing == null) {
                require(description.isBlank() && !done && due.isBlank()) { "Create the shared task first, then add details after sync." }
                val task = TaskCard(nextId, listId, name.trim(), pending = true)
                val oldBoards = boards; val oldQueue = queue
                boards = boards.map { b -> b.copy(lists = b.lists.map { l -> l.copy(tasks = l.tasks + if (l.id == listId) listOf(task) else emptyList()) }) }
                queue = queue + QueueItem(method = "POST", path = "/v1/shared-workspaces/${store.onlineWorkspace()}/tasks", body = JSONObject().put("expected_revision", onlineRevision).put("list_id", listId).put("name", task.name).toString(), title = task.name)
                nextId--
                try { persist() } catch (e: Exception) { boards = oldBoards; queue = oldQueue; nextId++; throw e }
                status = "Saved on this device. Ready to sync."; notifyChange(); return
            }
            require(existing.listId == listId) { "Moving shared tasks from Android is not supported yet." }
            val patch = JSONObject().put("expected_revision", onlineRevision)
            val base = JSONObject().put("name", existing.name).put("description", existing.description).put("done", existing.done).put("due", existing.due)
            if (name.trim() != existing.name) patch.put("name", name.trim())
            if (description != existing.description) patch.put("description", description)
            if (done != existing.done) patch.put("done", done)
            if (due != existing.due) patch.put("due", due)
            if (patch.length() == 1) { status = "No task changes to save."; notifyChange(); return }
            val task = existing.copy(name = name.trim(), description = description, done = done, due = due, pending = true)
            val oldBoards = boards; val oldQueue = queue
            boards = boards.map { b -> b.copy(lists = b.lists.map { l -> l.copy(tasks = l.tasks.map { if (it.id == task.id) task else it }) }) }
            queue = queue + QueueItem(method = "PATCH", path = "/v1/shared-workspaces/${store.onlineWorkspace()}/tasks/${task.id}", body = patch.toString(), base = base.toString(), title = task.name)
            try { persist() } catch (e: Exception) { boards = oldBoards; queue = oldQueue; throw e }
            status = "Saved on this device. Ready to sync."; notifyChange(); return
        }
        val task = (existing ?: TaskCard(nextId, listId, name)).copy(name = name.trim(), description = description,
            listId = listId, done = done, due = due, pending = remote)
        var nextQueue = queue
        if (remote) {
            require(store.workspace().isNotBlank()) { "Set an explicit desktop workspace in Connection before making changes." }
            if (existing == null) {
                require(description.isBlank() && !done && due.isBlank()) { "Create the desktop task first, then add details after sync." }
                nextQueue = queue + QueueItem(method = "POST", path = "/v1/tasks", body = JSONObject().put("list_id", listId).put("name", task.name).toString(), title = task.name)
            } else {
                val body = JSONObject().put("name", task.name).put("description", task.description).put("done", task.done).put("due_datetime", task.due)
                val base = JSONObject().put("name", existing.name).put("description", existing.description).put("done", existing.done).put("due_datetime", existing.due)
                nextQueue = queue + QueueItem(method = "PATCH", path = "/v1/tasks/${task.id}", body = body.toString(), base = base.toString(), title = task.name)
            }
        }
        val oldBoards = boards; val oldQueue = queue
        boards = boards.map { b -> b.copy(lists = b.lists.map { l -> l.copy(tasks = l.tasks.filterNot { it.id == task.id } + if (l.id == listId) listOf(task) else emptyList()) }) }
        queue = nextQueue
        if (existing == null) nextId--
        try { persist() } catch (e: Exception) { boards = oldBoards; queue = oldQueue; throw e }
        status = if (remote) "Saved on this device. Ready to sync." else "Saved on this device."; notifyChange()
    }
    fun deleteLocal(task: TaskCard) {
        require(!busy && !task.pending && task.listId < 0) { "Only local tasks can be deleted here." }
        boards = boards.map { b -> b.copy(lists = b.lists.map { l -> l.copy(tasks = l.tasks.filterNot { it.id == task.id }) }) }; persist(); notifyChange()
    }
    /** Deletes a desktop task optimistically, then replays the authenticated
     * delete in queue order. Shared workspaces deliberately stay excluded:
     * their API does not expose the same delete/revision contract yet. */
    fun deleteDesktopTask(task: TaskCard) {
        require(!busy && !task.pending && !onlineMode && task.id > 0 && task.listId > 0) {
            "Only synced desktop tasks can be deleted here."
        }
        require(store.workspace().isNotBlank()) { "Set an explicit desktop workspace before deleting a synced task." }
        val oldBoards = boards
        val oldQueue = queue
        boards = boards.map { board ->
            board.copy(lists = board.lists.map { list ->
                list.copy(tasks = list.tasks.filterNot { it.id == task.id })
            })
        }
        queue = queue + QueueItem(
            method = "DELETE",
            path = "/v1/tasks/${task.id}",
            body = "{}",
            title = "Delete ${task.name}"
        )
        try { persist() } catch (e: Exception) { boards = oldBoards; queue = oldQueue; throw e }
        status = "Deleted on this device. Ready to sync."
        notifyChange()
    }
    fun resolve(item: QueueItem, retry: Boolean) {
        require(!busy)
        if (retry) queue = queue.map {
            if (it.id != item.id) it
            else if (onlineMode) it.copy(state = "pending", lastError = null, body = JSONObject(it.body).put("expected_revision", onlineRevision).toString())
            else it.copy(state = "pending", lastError = null)
        }
        else {
            queue = queue.filterNot { it.id == item.id }
            if (onlineMode) onlineRevision = 0 // discard must pull the remote value, not retain the optimistic cache
            else if (queue.isEmpty()) boards = boards.filter { it.id < 0 }
        }
        persist(); notifyChange()
    }
    /** Applies explicit per-field choices for an overlapping shared edit. */
    fun resolveSharedConflict(item: QueueItem, keepLocal: Set<String>) {
        require(onlineMode && item.state == "review" && item.conflict.isNotBlank()) { "This is not a shared field conflict." }
        val conflict = JSONObject(item.conflict)
        val remote = conflict.getJSONObject("remote")
        val body = JSONObject(item.body).put("expected_revision", conflict.getLong("revision"))
        conflict.getJSONArray("fields").objects().map { it.getString("key") }.forEach { key ->
            if (key !in keepLocal) body.put(key, remote.get(key))
        }
        queue = queue.map { if (it.id == item.id) it.copy(body = body.toString(), state = "pending", lastError = null, conflict = "") else it }
        persist(); notifyChange()
    }
    fun configure(endpoint: String, token: String, workspace: String, certificateFingerprint: String = "") {
        require(!busy) { "Wait for sync to finish." }
        require(queue.isEmpty() || (endpoint == store.endpoint() && workspace == store.workspace())) { "Resolve queued changes before switching desktops or workspaces." }
        if (onlineMode || endpoint != store.endpoint() || workspace != store.workspace()) { boards = boards.filter { it.id < 0 }; selectedBoard = -1; lastSync = 0 }
        store.setConnection(endpoint, token, workspace, certificateFingerprint); onlineMode = false; boardSource = "desktop:$workspace"; persist(); status = "Connection saved. Tap Sync to connect."; notifyChange()
    }
    fun configureOnline(endpoint: String, token: String, workspace: String, workspaceName: String) {
        require(!busy) { "Wait for the current sync to finish." }
        require(queue.isEmpty()) { "Resolve queued desktop changes before switching to a shared workspace." }
        val source = "online:$workspace"
        val changedWorkspace = !onlineMode || source != boardSource || endpoint != store.onlineEndpoint()
        store.setOnlineConnection(endpoint, token, workspace, workspaceName)
        onlineMode = true
        if (changedWorkspace) {
            boards = boards.filter { it.id < 0 }
            selectedBoard = -1
            selectedList = 0
            lastSync = 0
            boardSource = source
            persist()
        }
        loadOnline()
    }
    fun forgetOnlineWorkspace(id: String) {
        require(queue.isEmpty()) { "Resolve pending shared changes before deleting a workspace." }
        if (id == store.onlineWorkspace()) {
            store.clearOnlineWorkspaceSelection(); onlineMode = false; onlineRevision = 0; boards = boards.filter { it.id < 0 }
            selectedBoard = -1; selectedList = 0; boardSource = "local"; lastSync = 0; persist(); status = "Shared workspace deleted. Local tasks remain on this phone."; notifyChange()
        }
    }
    fun signOutOnlineService() {
        require(!busy) { "Wait for the current sync to finish." }
        require(queue.isEmpty()) { "Resolve pending changes before signing out." }
        val wasOnline = onlineMode
        store.clearOnlineConnection()
        if (wasOnline) {
            onlineMode = false; onlineRevision = 0; boards = boards.filter { it.id < 0 }
            selectedBoard = -1; selectedList = 0; lastSync = 0
            boardSource = store.workspace().takeIf { it.isNotBlank() }?.let { "desktop:$it" } ?: "local"; persist()
        }
        status = "Signed out of the shared service."; notifyChange()
    }
    fun sync() {
        if (busy || storageFailure) return
        if (onlineMode) { if (queue.isEmpty()) loadOnline() else syncOnline(); return }
        if (store.endpoint().isBlank()) { status = "Connect your desktop in Settings to sync."; notifyChange(); return }
        if (store.workspace().isBlank()) { status = "Choose a registered workspace in Connection settings before syncing."; notifyChange(); return }
        busy = true; error = null; status = "Connecting to your desktop…"; notifyChange()
        viewModelScope.launch {
            try {
                val api = TaskittyApi(store.endpoint(), store.token(), store.workspace(), store.tlsFingerprint())
                withContext(Dispatchers.IO) { api.health() }
                for (initial in queue.toList()) {
                    if (initial.state != "pending") break
                    if (initial.method == "PATCH" && initial.base.isNotBlank()) {
                        val remote = withContext(Dispatchers.IO) { api.task(initial.path.substringAfterLast('/').toLong()) }
                        val base = JSONObject(initial.base); val desired = JSONObject(initial.body)
                        val conflict = base.keys().asSequence().any { k ->
                            val actual = if (k == "done") remote.optBoolean(k).toString() else remote.string(k)
                            actual != base.get(k).toString() && actual != desired.get(k).toString()
                        }
                        if (conflict) { queue = queue.map { if (it.id == initial.id) it.copy(state = "review", lastError = "This task also changed on your desktop. Keep the desktop version or reconcile it there before retrying.") else it }; persist(); break }
                    }
                    val sending = initial.copy(state = "sending", attempts = initial.attempts + 1)
                    queue = queue.map { if (it.id == sending.id) sending else it }; persist()
                    try {
                        withContext(Dispatchers.IO) { api.replay(sending) }
                        queue = queue.filterNot { it.id == sending.id }; persist()
                    } catch (e: Exception) {
                        queue = queue.map { if (it.id == sending.id) sending.copy(state = "review", lastError =
                            if (e is ApiFailure && e.status < 500) e.message else "Delivery could not be confirmed. Check your desktop before retrying to avoid a duplicate.") else it }
                        persist(); break
                    }
                }
                val fresh = withContext(Dispatchers.IO) { api.boards().map { api.board(it.id) } }
                if (queue.isEmpty()) boards = boards.filter { it.id < 0 } + fresh
                else boards = boards + fresh.filter { f -> boards.none { it.id == f.id } }
                lastSync = System.currentTimeMillis(); persist()
                status = if (queue.isEmpty()) "Everything is up to date." else "${queue.size} change(s) waiting. Open Sync to review."
            } catch (e: Exception) { error = e.message ?: "Could not reach your desktop."; status = "Offline · your saved tasks are available." }
            finally { busy = false; notifyChange() }
        }
    }
    fun loadOnline() {
        if (busy || storageFailure) return
        if (store.onlineEndpoint().isBlank() || store.onlineToken().isBlank() || store.onlineWorkspace().isBlank()) {
            status = "Choose a shared workspace in Settings first."; notifyChange(); return
        }
        if (queue.isNotEmpty()) {
            status = "Resolve queued desktop changes before switching to a shared workspace."; notifyChange(); return
        }
        onlineMode = true; busy = true; error = null; status = "Loading shared workspace…"; notifyChange()
        viewModelScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val api = TaskittyApi(store.onlineEndpoint(), store.onlineToken(), "")
                    val shared = api.sharedWorkspaces().firstOrNull { it.id == store.onlineWorkspace() }
                        ?: throw IOException("This shared workspace is no longer available.")
                    Pair(shared, if (onlineRevision == shared.revision && boards.any { it.id > 0 }) null else api.sharedBoards(store.onlineWorkspace()))
                }
                store.setOnlineWorkspaceName(loaded.first.name)
                val fresh = loaded.second
                if (fresh != null) {
                    boards = boards.filter { it.id < 0 } + fresh
                    selectedBoard = fresh.firstOrNull()?.id ?: -1
                }
                onlineRevision = loaded.first.revision
                boardSource = "online:${store.onlineWorkspace()}"
                lastSync = System.currentTimeMillis(); persist()
                status = if (fresh == null) "Shared workspace is already up to date." else "Shared workspace updated."
            } catch (e: Exception) {
                error = e.message ?: "Could not load the shared workspace."
                status = "Shared workspace could not be loaded."
            } finally {
                busy = false; notifyChange()
            }
        }
    }

    /** Replays shared task edits with a field-level three-way merge. A clash on
     * the same field is retained for the person to decide in Sync; disjoint
     * remote fields are merged by retrying against the newest revision. */
    private fun syncOnline() {
        if (busy || storageFailure) return
        busy = true; error = null; status = "Syncing shared changes…"; notifyChange()
        viewModelScope.launch {
            try {
                val api = TaskittyApi(store.onlineEndpoint(), store.onlineToken(), "")
                for (initial in queue.toList()) {
                    if (initial.state != "pending") break
                    var sending = initial.copy(state = "sending", attempts = initial.attempts + 1)
                    queue = queue.map { if (it.id == sending.id) sending else it }; persist()
                    try {
                        val reply = if (sending.method == "POST") withContext(Dispatchers.IO) { api.createSharedTask(store.onlineWorkspace(), JSONObject(sending.body)) }
                        else withContext(Dispatchers.IO) { api.updateSharedTask(store.onlineWorkspace(), sending.path.substringAfterLast('/').toLong(), JSONObject(sending.body)) }
                        onlineRevision = reply.getLong("revision")
                        if (sending.method == "POST") replaceSharedTask(sending.title, reply.getJSONObject("task"))
                        else clearSharedPending(sending.path.substringAfterLast('/').toLong())
                        queue = queue.filterNot { it.id == sending.id }; persist()
                    } catch (failure: ApiFailure) {
                        if (sending.method == "POST") {
                            queue = queue.map { if (it.id == sending.id) it.copy(state = "review", lastError = "Shared task creation could not be confirmed. Check the shared board before retrying to avoid a duplicate.") else it }; persist(); break
                        }
                        if (failure.status != 409) throw failure
                        val taskId = sending.path.substringAfterLast('/').toLong()
                        val latest = withContext(Dispatchers.IO) { api.sharedTask(store.onlineWorkspace(), taskId) }
                        onlineRevision = latest.getLong("revision")
                        val remote = latest.getJSONObject("task"); val base = JSONObject(sending.base); val desired = JSONObject(sending.body)
                        val changedKeys = desired.keys().asSequence().filter { it != "expected_revision" }.toList()
                        fun jsonValue(value: JSONObject, key: String) = value.opt(key)?.toString() ?: "null"
                        val conflict = changedKeys.any { key -> jsonValue(remote, key) != jsonValue(base, key) && jsonValue(remote, key) != jsonValue(desired, key) }
                        if (conflict) {
                            val fields = changedKeys.filter { key -> jsonValue(remote, key) != jsonValue(base, key) && jsonValue(remote, key) != jsonValue(desired, key) }
                            val snapshot = JSONObject().put("revision", latest.getLong("revision")).put("remote", remote)
                                .put("fields", JSONArray(fields.map { key -> JSONObject().put("key", key).put("base", jsonValue(base, key)).put("local", jsonValue(desired, key)).put("remote", jsonValue(remote, key)) }))
                            queue = queue.map { if (it.id == sending.id) it.copy(state = "review", lastError = "This task changed in the same field on another device. Choose a value for each field before retrying.", conflict = snapshot.toString()) else it }; persist(); break
                        }
                        val retry = JSONObject(sending.body).put("expected_revision", latest.getLong("revision"))
                        sending = sending.copy(body = retry.toString())
                        val reply = withContext(Dispatchers.IO) { api.updateSharedTask(store.onlineWorkspace(), taskId, retry) }
                        onlineRevision = reply.getLong("revision")
                        clearSharedPending(taskId)
                        queue = queue.filterNot { it.id == sending.id }; persist()
                    }
                }
                lastSync = System.currentTimeMillis(); persist()
                status = if (queue.isEmpty()) "Shared changes synced." else "A shared change needs your review."
            } catch (e: Exception) { error = e.message ?: "Could not sync shared changes."; status = "Shared changes remain safely on this device." }
            finally { busy = false; notifyChange() }
        }
    }

    private fun clearSharedPending(taskId: Long) {
        boards = boards.map { board -> board.copy(lists = board.lists.map { list ->
            list.copy(tasks = list.tasks.map { task -> if (task.id == taskId) task.copy(pending = false) else task })
        }) }
    }

    private fun replaceSharedTask(title: String, remote: JSONObject) {
        val created = TaskCard.from(remote).copy(pending = false)
        // The temporary id is intentionally not sent to the server. Match the
        // first pending creation by title/list and replace only that local row.
        boards = boards.map { board -> board.copy(lists = board.lists.map { list ->
            list.copy(tasks = list.tasks.map { task -> if (task.pending && task.id < 0 && task.listId == created.listId && task.name == title) created else task })
        }) }
    }
}
