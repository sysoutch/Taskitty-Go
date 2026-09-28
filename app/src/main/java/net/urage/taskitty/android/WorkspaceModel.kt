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
    private var nextId = -100L
    private var boardSource = "local"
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
            .put("nextId", nextId).put("selectedBoard", selectedBoard).put("lastSync", lastSync).put("boardSource", boardSource).toString())
    }
    fun select(id: Long) { selectedBoard = id; selectedList = 0; persist(); notifyChange() }
    fun visibleTasks(): List<TaskCard> = board?.lists.orEmpty().filter { selectedList == 0L || selectedList == it.id }.flatMap { it.tasks }.filter { t ->
        (search.isBlank() || "${t.name} ${t.description} ${t.tags.joinToString()}".contains(search, true)) && when(filter) {
            "Open" -> !t.done; "Done" -> t.done; "Due" -> t.due.isNotBlank() && !t.done; else -> true
        }
    }
    fun saveTask(existing: TaskCard?, name: String, description: String, listId: Long, done: Boolean, due: String) {
        require(!busy) { "Wait for sync to finish." }; check(!storageFailure)
        require(!onlineMode) { "Shared workspaces are read-only on Android for now. Edit this task from Taskitty desktop." }
        require(name.trim().isNotEmpty()) { "Give your task a title." }
        require(boards.any { b -> b.lists.any { it.id == listId } }) { "Choose a list first." }
        require(existing?.pending != true) { "Sync or resolve this task's pending change first." }
        val remote = listId > 0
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
    fun resolve(item: QueueItem, retry: Boolean) {
        require(!busy)
        if (retry) queue = queue.map { if (it.id == item.id) it.copy(state = "pending", lastError = null) else it }
        else { queue = queue.filterNot { it.id == item.id }; if (queue.isEmpty()) boards = boards.filter { it.id < 0 } }
        persist(); notifyChange()
    }
    fun configure(endpoint: String, token: String, workspace: String) {
        require(!busy) { "Wait for sync to finish." }
        require(queue.isEmpty() || (endpoint == store.endpoint() && workspace == store.workspace())) { "Resolve queued changes before switching desktops or workspaces." }
        if (onlineMode || endpoint != store.endpoint() || workspace != store.workspace()) { boards = boards.filter { it.id < 0 }; selectedBoard = -1; lastSync = 0 }
        store.setConnection(endpoint, token, workspace); onlineMode = false; boardSource = "desktop:$workspace"; persist(); status = "Connection saved. Tap Sync to connect."; notifyChange()
    }
    fun configureOnline(endpoint: String, token: String, workspace: String) {
        require(!busy) { "Wait for the current sync to finish." }
        require(queue.isEmpty()) { "Resolve queued desktop changes before switching to a shared workspace." }
        val source = "online:$workspace"
        val changedWorkspace = !onlineMode || source != boardSource || endpoint != store.onlineEndpoint()
        store.setOnlineConnection(endpoint, token, workspace)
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
    fun sync() {
        if (busy || storageFailure) return
        if (onlineMode) { loadOnline(); return }
        if (store.endpoint().isBlank()) { status = "Connect your desktop in Settings to sync."; notifyChange(); return }
        if (store.workspace().isBlank()) { status = "Choose a registered workspace in Connection settings before syncing."; notifyChange(); return }
        busy = true; error = null; status = "Connecting to your desktop…"; notifyChange()
        viewModelScope.launch {
            try {
                val api = TaskittyApi(store.endpoint(), store.token(), store.workspace())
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
                val fresh = withContext(Dispatchers.IO) {
                    TaskittyApi(store.onlineEndpoint(), store.onlineToken(), "").sharedBoards(store.onlineWorkspace())
                }
                boards = boards.filter { it.id < 0 } + fresh
                selectedBoard = fresh.firstOrNull()?.id ?: -1
                boardSource = "online:${store.onlineWorkspace()}"
                lastSync = System.currentTimeMillis(); persist()
                status = "Shared workspace loaded."
            } catch (e: Exception) {
                error = e.message ?: "Could not load the shared workspace."
                status = "Shared workspace could not be loaded."
            } finally {
                busy = false; notifyChange()
            }
        }
    }
}
