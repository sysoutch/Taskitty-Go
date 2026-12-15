package net.urage.taskitty.android

import android.app.DatePickerDialog
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import android.util.Base64
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var model: WorkspaceModel
    private lateinit var ui: Design
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private var taskAdapter: TasksAdapter? = null
    private var editor: BottomSheetDialog? = null
    private var draft: Bundle? = null
    private val p get() = ui.p
    private fun dp(v: Int) = ui.dp(v)
    private fun lp(w: Int = -1, h: Int = -2) = LinearLayout.LayoutParams(w, h)
    /** Downloaded attachment previews for this session only (never written to disk). */
    private val attachmentPreviews = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Bytes waiting for the user to pick a save location in the system picker. */
    private var pendingSave: ByteArray? = null
    private val saveDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = pendingSave; pendingSave = null
        if (uri == null) return@registerForActivityResult
        if (bytes == null) { message("The download expired. Download the attachment again to save it."); return@registerForActivityResult }
        runCatching { contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream") }
            .onSuccess { message("Attachment saved.") }
            .onFailure { message("Android could not save the attachment there.") }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[WorkspaceModel::class.java]
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = true }
        savedInstanceState?.let {
            model.page = it.getString("page", model.page)
            model.search = it.getString("search", model.search)
            model.filter = it.getString("filter", model.filter)
            model.selectedList = it.getLong("list", model.selectedList)
            draft = it.getBundle("draft")
        }
        model.changed.observe(this) { render() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (model.page != "Boards") navigate("Boards")
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        draft?.let { saved -> window.decorView.post { openEditor(findTask(saved.getLong("id")), saved) } }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", model.page); outState.putString("search", model.search)
        outState.putString("filter", model.filter); outState.putLong("list", model.selectedList)
        draft?.let { outState.putBundle("draft", it) }; super.onSaveInstanceState(outState)
    }
    private fun findTask(id: Long) = model.boards.flatMap { it.lists }.flatMap { it.tasks }.find { it.id == id }
    private fun navigate(page: String) { model.page = page; render() }
    private fun message(text: String) = Snackbar.make(root, text, Snackbar.LENGTH_LONG).show()
    private fun action(block: () -> Unit) { try { block() } catch (e: Exception) { message(e.message ?: "Something went wrong. Please try again.") } }
    /** Reads one content URI held by the foreground clipboard. Bytes are not
     * persisted or added to the offline queue: an attachment needs a live,
     * paired desktop confirmation. */
    private fun clipboardFile(): Pair<String, ByteArray> {
        val clipboard = getSystemService(ClipboardManager::class.java)
        require(clipboard.hasPrimaryClip()) { "Copy an image or file first." }
        val uri: Uri = clipboard.primaryClip?.getItemAt(0)?.uri
            ?: throw IllegalArgumentException("The clipboard item is not a file Android can upload.")
        val mime = contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        val extension = when (mime) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/pdf" -> "pdf"
            "text/plain" -> "txt"
            "application/zip" -> "zip"
            else -> "bin"
        }
        val limit = 20 * 1024 * 1024
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= limit) { "Clipboard images must be 20 MiB or smaller." }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: throw IllegalArgumentException("Android could not read that clipboard file.")
        require(bytes.isNotEmpty()) { "The clipboard file is empty." }
        return "clipboard-file-${System.currentTimeMillis()}.$extension" to bytes
    }

    private fun render() {
        ui = Design(this, Palette.get(model.store.theme()))
        root = ui.column().apply { setBackgroundColor(p.shell) }
        root.isFocusableInTouchMode = true
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom)); insets
        }
        setContentView(root)
        root.addView(header(), lp())
        if (model.busy) root.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; indeterminateTintList = ColorStateList.valueOf(p.strong)
        }, lp(-1, dp(3)))
        content = ui.column().apply {
            setBackgroundColor(p.rail)
            val side = if (resources.configuration.screenWidthDp >= 700) 40 else 20
            setPadding(dp(side), dp(20), dp(side), 0)
        }
        root.addView(content, lp(-1, 0).apply { weight = 1f })
        when (model.page) {
            "Today" -> today()
            "Sync" -> syncScreen()
            "Settings" -> settings()
            else -> boardScreen()
        }
        root.addView(navigation(), lp())
        ViewCompat.requestApplyInsets(root)
    }
    private fun header() = ui.row().apply {
        // Keep the header visually distinct from the themed shell. It is
        // recreated on theme selection, so this uses the selected palette's
        // panel token rather than retaining the previous colour.
        background = ui.shape(p.panel, 0)
        setPadding(dp(18), dp(8), dp(18), dp(10))
        addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.taskitty_cat); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, lp(dp(42), dp(42)))
        addView(ui.column().apply {
            addView(ui.text("TASKITTY", 20, true).apply { letterSpacing = .07f })
            addView(ui.text("A little focus. A lot done.", 11, color = p.soft))
        }, lp(0).apply { weight = 1f; marginStart = dp(8) })
        addView(ui.iconButton("sync", "Sync with desktop") { model.sync() }.apply { isEnabled = !model.busy; alpha = if (model.busy) .45f else 1f }, lp(dp(48), dp(48)))
    }
    private fun navigation() = ui.row().apply {
        background = ui.shape(p.panel, 0); setPadding(dp(8), dp(6), dp(8), dp(6))
        listOf("Boards" to "boards", "Today" to "today", "Sync" to "sync", "Settings" to "settings").forEach { (title, icon) ->
            addView(ui.column().apply {
                gravity = Gravity.CENTER; minimumHeight = dp(58)
                if (model.page == title) background = ui.shape(p.shell, 16)
                addView(IconView(this@MainActivity, icon, p.text), lp(dp(22), dp(22)))
                addView(ui.text(if (title == "Sync" && model.queue.isNotEmpty()) "Sync (${model.queue.size})" else title, 11, model.page == title).apply { gravity = Gravity.CENTER })
                isClickable = true; isFocusable = true; isSelected = model.page == title
                contentDescription = "$title${if (isSelected) ", selected" else ""}"
                setOnClickListener { navigate(title) }
            }, lp(0).apply { weight = 1f; marginStart = dp(3); marginEnd = dp(3) })
        }
    }
    private fun badge(text: String, background: Int = p.list, color: Int = p.soft) = ui.text(text, 11, true, color).apply {
        this.background = ui.shape(background, 7); setPadding(dp(8), dp(4), dp(8), dp(4))
    }
    private fun scrollChips(items: List<Pair<String, Boolean>>, select: (Int) -> Unit): HorizontalScrollView = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(ui.row().apply {
            items.forEachIndexed { index, (label, selected) ->
                addView(ui.button(label, selected) { select(index) }.apply { isSelected = selected }, lp().apply { marginEnd = dp(8) })
            }
        })
    }
    private fun boardScreen() {
        taskAdapter = null
        val controls = ui.column()
        val b = model.board
        val tasks = b?.lists.orEmpty().flatMap { it.tasks }
        if (model.onlineMode) {
            controls.addView(ui.card().apply {
                addView(ui.text("SHARED ONLINE WORKSPACE", 10, true, p.strong).apply { letterSpacing = .12f })
                addView(ui.gap(6))
                addView(ui.text(model.onlineWorkspaceName, 19, true, p.text))
                addView(ui.gap(4))
                addView(ui.text(model.status, 13, color = p.soft))
                model.error?.let { addView(ui.gap(6)); addView(ui.text(it, 13, color = p.danger)) }
            })
            controls.addView(ui.gap(12))
        }
        controls.addView(ui.row().apply {
            addView(ui.text(if (b?.id == -1L) "ON THIS DEVICE" else if (model.onlineMode) "SHARED WORKSPACE" else "DESKTOP WORKSPACE", 10, true, p.soft).apply { letterSpacing = .12f }, lp(0).apply { weight = 1f })
            addView(badge(if (b?.id == -1L) "Offline ready" else if (model.queue.isNotEmpty()) "Changes saved locally" else "Cached on device"))
        })
        controls.addView(ui.row().apply {
            addView(ui.row().apply {
                addView(ui.text(b?.name ?: "Your boards", 28, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, lp(0).apply { weight = 1f })
                addView(IconView(this@MainActivity, "down", p.text), lp(dp(20), dp(20)))
                minimumHeight = dp(56); isClickable = true; isFocusable = true
                contentDescription = "Choose board, ${b?.name ?: "none"}"; setOnClickListener { boardPicker() }
            }, lp(0).apply { weight = 1f; marginEnd = dp(14) })
            addView(ui.button("New task", true, "plus") {
                openEditor()
            }.apply { isEnabled = !model.busy && b?.lists?.isNotEmpty() == true }, lp(-2))
        })
        val finished = tasks.count { it.done }
        controls.addView(ui.text("${tasks.size - finished} open  ·  $finished completed", 13, color = p.soft))
        controls.addView(ui.gap(14))
        val searchRow = ui.row().apply { background = ui.shape(p.white, 14, p.line); setPadding(dp(12), 0, dp(8), 0) }
        searchRow.addView(IconView(this, "search", p.soft), lp(dp(20), dp(20)))
        val search = ui.input("Search tasks…", model.search).apply { background = null; contentDescription = "Search tasks" }
        searchRow.addView(search, lp(0).apply { weight = 1f })
        val clear = ui.iconButton("close", "Clear search") { search.setText("") }.apply { visibility = if(model.search.isBlank()) View.GONE else View.VISIBLE }
        searchRow.addView(clear, lp(dp(48), dp(48)))
        controls.addView(searchRow)
        controls.addView(ui.gap(12))
        val lists = listOf(0L to "All lists") + b?.lists.orEmpty().map { it.id to "${it.name}  ${it.tasks.size}" }
        controls.addView(scrollChips(lists.map { it.second to (model.selectedList == it.first) }) { i -> model.selectedList = lists[i].first; render() })
        controls.addView(ui.gap(10))
        controls.addView(scrollChips(listOf("All", "Open", "Due", "Done").map { it to (model.filter == it) }) { i -> model.filter = listOf("All", "Open", "Due", "Done")[i]; render() })
        controls.addView(ui.gap(10))
        val list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@MainActivity); clipToPadding = false; setPadding(0, dp(2), 0, dp(20)) }
        taskAdapter = TasksAdapter()
        content.addView(list, lp(-1, -1))
        val empty = ui.column().apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(20))
            addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.taskitty_cat) }, lp(dp(78), dp(78)))
            addView(ui.gap(8))
        }
        val emptyTitle = ui.text("", 21, true).apply { gravity = Gravity.CENTER }
        val emptyBody = ui.text("", 14, color = p.soft).apply { gravity = Gravity.CENTER }
        empty.addView(emptyTitle); empty.addView(ui.gap(8)); empty.addView(emptyBody)
        empty.addView(ui.gap(18)); empty.addView(ui.button("Create a task", true, "plus") { openEditor() })
        val emptyAdapter = SingleViewAdapter(empty)
        list.adapter = ConcatAdapter(SingleViewAdapter(controls), taskAdapter!!, emptyAdapter)
        fun update() {
            val visible = model.visibleTasks(); taskAdapter?.submit(visible)
            emptyAdapter.show(visible.isEmpty())
            emptyTitle.text = if (tasks.isEmpty()) "Room for your next idea." else "Nothing here just yet."
            emptyBody.text = if (tasks.isEmpty()) "Capture something to do.\nIt stays with you, even offline." else "Try a different list, filter, or search."
            clear.visibility = if(model.search.isBlank()) View.GONE else View.VISIBLE
        }
        search.addTextChangedListener(object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { model.search = s.toString(); update() }
            override fun afterTextChanged(s: Editable?) {}
        })
        update()
    }

    private class SingleViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var visible = true
        fun show(value: Boolean) { if (visible != value) { visible = value; if (value) notifyItemInserted(0) else notifyItemRemoved(0) } }
        override fun getItemCount() = if(visible) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            (view.parent as? ViewGroup)?.removeView(view)
            view.layoutParams = RecyclerView.LayoutParams(-1, -2)
            return object : RecyclerView.ViewHolder(view) {}
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    private inner class TasksAdapter : RecyclerView.Adapter<TasksAdapter.Holder>() {
        private var tasks = emptyList<TaskCard>()
        inner class Holder(val box: LinearLayout) : RecyclerView.ViewHolder(box)
        fun submit(value: List<TaskCard>) {
            val old = tasks
            val diff = DiffUtil.calculateDiff(object: DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = value.size
                override fun areItemsTheSame(a: Int, b: Int) = old[a].id == value[b].id
                override fun areContentsTheSame(a: Int, b: Int) = old[a] == value[b]
            })
            tasks = value; diff.dispatchUpdatesTo(this)
        }
        override fun getItemCount() = tasks.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(ui.column().apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        })
        override fun onBindViewHolder(holder: Holder, pos: Int) { holder.box.removeAllViews(); holder.box.addView(taskCard(tasks[pos])) }
    }
    private fun taskCard(task: TaskCard): View = ui.card().apply {
        val listName = model.boards.flatMap { it.lists }.find { it.id == task.listId }?.name ?: "Task"
        val top = ui.row()
        top.addView(ui.text(listName.uppercase(Locale.getDefault()), 10, true, p.strong).apply { letterSpacing = .1f }, lp(0).apply { weight = 1f })
        if (task.pending) top.addView(badge("Pending sync"))
        else if (task.done) top.addView(badge("Completed", p.successWash, p.success))
        else if (task.onHold) top.addView(badge("On hold"))
        else if (task.doing) top.addView(badge("In progress"))
        addView(top); addView(ui.gap(10))
        val main = ui.row()
        val title = ui.text(task.name, 17, true).apply { if (task.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG }
        main.addView(title, lp(0).apply { weight = 1f })
        main.addView(ui.iconButton("sparkles", "Tell the LLM to work on ${task.name}") { clineTaskDialog(task) }, lp(dp(48), dp(48)).apply { marginStart = dp(8) })
        main.addView(ui.iconButton(if (task.done) "check" else "arrow", "Open ${task.name}") { openEditor(task) }, lp(dp(48), dp(48)).apply { marginStart = dp(8) })
        addView(main)
        if (task.description.isNotBlank()) addView(ui.text(task.description, 13, color = p.soft).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        val legacyImage = task.images.firstOrNull()?.let { image -> taskImageView(image, dp(144)) }
        if (legacyImage != null) { addView(ui.gap(10)); addView(legacyImage) }
        else task.attachments.firstOrNull { it.cover && it.image }?.let { cover -> addView(ui.gap(10)); addView(coverView(task, cover, dp(144))) }
        val attachmentCount = task.attachments.size
        if (task.due.isNotBlank() || task.tags.isNotEmpty() || task.comments > 0 || attachmentCount > 0) {
            addView(ui.gap(12)); addView(ui.text(listOfNotNull(task.due.takeIf { it.isNotBlank() }?.let { "Due ${it.take(10)}" },
                task.tags.take(3).joinToString(" · ").ifBlank { null }, if (task.comments > 0) "${task.comments} comments" else null,
                when (attachmentCount) { 0 -> null; 1 -> "1 attachment"; else -> "$attachmentCount attachments" }).joinToString("  ·  "), 12, color = p.soft))
        }
        isClickable = true; isFocusable = true; setOnClickListener { openEditor(task) }
    }
    private fun taskImageView(image: TaskImage, height: Int): ImageView? = runCatching {
        val bytes = Base64.decode(image.dataBase64, Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        ImageView(this).apply { setImageBitmap(bitmap); scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = image.name; background = ui.shape(p.white, 12, p.line) }
    }.getOrNull()?.also { it.layoutParams = lp(-1, height) }

    private fun attachmentKey(task: TaskCard, attachment: TaskAttachment) = "${model.store.onlineWorkspace()}:${task.id}:${attachment.id}"
    private fun formatBytes(bytes: Long) = when {
        bytes >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1048576.0)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
    /** Decodes a downloaded image scaled to at most ~2048 px so a large photo cannot exhaust memory. */
    private fun decodePreview(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    private fun previewImage(bitmap: Bitmap, name: String, height: Int) = ImageView(this).apply {
        setImageBitmap(bitmap); scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = name
        background = ui.shape(p.white, 12, p.line); clipToOutline = true; layoutParams = lp(-1, height)
    }
    /** Asks before transferring anything; board syncs only list attachment metadata. */
    private fun confirmDownload(task: TaskCard, attachment: TaskAttachment, status: (String) -> Unit, onReady: (ByteArray) -> Unit) {
        if (!model.onlineMode || task.id <= 0) { status("Attachments download from the shared service. Sync the shared workspace first."); return }
        val size = attachment.byteLen?.let { " (${formatBytes(it)})" }.orEmpty()
        MaterialAlertDialogBuilder(this).setTitle("Download attachment?")
            .setMessage("Download “${attachment.name}”$size from ${model.onlineWorkspaceName.ifBlank { "the shared workspace" }}? " +
                if (attachment.image) "The image is shown here and is not stored on this phone unless you save it." else "You can then choose where to save it.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ ->
                status("Downloading ${attachment.name}…")
                lifecycleScope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            TaskittyApi(model.store.onlineEndpoint(), model.store.onlineToken(), "")
                                .downloadSharedAttachment(model.store.onlineWorkspace(), task.id, attachment.id)
                        }
                    }.onSuccess(onReady).onFailure { e -> status(e.message ?: "Could not download the attachment.") }
                }
            }.show()
    }
    private fun saveAttachment(name: String, bytes: ByteArray) {
        val safe = name.substringAfterLast('/').substringAfterLast('\\').filter { !it.isISOControl() }.take(120).ifBlank { "attachment" }
        pendingSave = bytes; saveDocument.launch(safe)
    }
    /** Caches a downloaded image preview; undecodable images go straight to the save picker. */
    private fun showDownloadedImage(task: TaskCard, attachment: TaskAttachment, bytes: ByteArray, status: (String) -> Unit): Bitmap? {
        val bitmap = runCatching { decodePreview(bytes) }.getOrNull()
        if (bitmap == null) { status("This image format cannot be previewed. Choose where to save it."); saveAttachment(attachment.name, bytes); return null }
        attachmentPreviews.put(attachmentKey(task, attachment), bitmap)
        return bitmap
    }
    /** Cover image placeholder on a task card; replaced in place after a confirmed download. */
    private fun coverView(task: TaskCard, cover: TaskAttachment, height: Int): View {
        attachmentPreviews.get(attachmentKey(task, cover))?.let { return previewImage(it, cover.name, height) }
        val frame = FrameLayout(this).apply { layoutParams = lp(-1, height); background = ui.shape(p.rail, 12, p.line) }
        val inner = ui.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        inner.addView(IconView(this, "image", p.soft), lp(dp(30), dp(30)))
        inner.addView(ui.gap(6))
        inner.addView(ui.text("Cover image", 13, true, p.text).apply { gravity = Gravity.CENTER }, lp(-1))
        val hint = ui.text("Tap to download" + (cover.byteLen?.let { " · ${formatBytes(it)}" }.orEmpty()), 12, color = p.soft).apply { gravity = Gravity.CENTER }
        inner.addView(hint, lp(-1))
        frame.addView(inner, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        frame.isClickable = true; frame.isFocusable = true; frame.contentDescription = "Cover image ${cover.name}. Tap to download."
        frame.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(Tokens.PRESSED_OVERLAY), null, ui.shape(p.white, 12))
        frame.setOnClickListener {
            confirmDownload(task, cover, { hint.text = it }) { bytes ->
                showDownloadedImage(task, cover, bytes) { hint.text = it }?.let { bitmap ->
                    frame.removeAllViews(); frame.background = null; frame.isClickable = false
                    frame.addView(previewImage(bitmap, cover.name, height), FrameLayout.LayoutParams(-1, -1))
                }
            }
        }
        return frame
    }
    /** One attachment placeholder row in the task sheet. */
    private fun attachmentRow(task: TaskCard, attachment: TaskAttachment): View {
        val box = ui.column()
        val row = ui.row().apply {
            minimumHeight = dp(56); setPadding(dp(14), dp(10), dp(14), dp(10))
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(Tokens.PRESSED_OVERLAY), ui.shape(p.white, 14, p.line), null)
            isClickable = true; isFocusable = true
        }
        row.addView(IconView(this, if (attachment.image) "image" else "file", p.strong), lp(dp(22), dp(22)).apply { marginEnd = dp(12) })
        val texts = ui.column()
        texts.addView(ui.text(attachment.name, 14, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        val kind = listOfNotNull(if (attachment.cover) "Cover" else null, if (attachment.image) "Image" else "File", attachment.byteLen?.let(::formatBytes)).joinToString(" · ")
        val detail = ui.text("$kind · Tap to download", 12, color = p.soft)
        texts.addView(detail)
        row.addView(texts, lp(0).apply { weight = 1f })
        row.addView(IconView(this, "download", p.soft), lp(dp(20), dp(20)).apply { marginStart = dp(8) })
        row.contentDescription = "${attachment.name}, $kind. Tap to download."
        box.addView(row)
        val preview = ui.column()
        box.addView(preview)
        var lastBytes: ByteArray? = null
        fun showPreview(bitmap: Bitmap) {
            preview.removeAllViews(); preview.addView(ui.gap(8)); preview.addView(previewImage(bitmap, attachment.name, dp(200)))
            detail.text = if (lastBytes != null) "$kind · Downloaded · Tap to save" else "$kind · Downloaded"
        }
        attachmentPreviews.get(attachmentKey(task, attachment))?.let(::showPreview)
        row.setOnClickListener {
            val held = lastBytes
            if (held != null) { saveAttachment(attachment.name, held); return@setOnClickListener }
            confirmDownload(task, attachment, { detail.text = it }) { bytes ->
                if (attachment.image) {
                    showDownloadedImage(task, attachment, bytes) { detail.text = it }?.let { lastBytes = bytes; showPreview(it) }
                } else {
                    detail.text = "$kind · Downloaded · Tap to save again"; lastBytes = bytes
                    saveAttachment(attachment.name, bytes)
                }
            }
        }
        return box
    }

    private fun defaultClinePrompt(task: TaskCard) =
        "Work only on Taskitty task #${task.id}: ${task.name}\n\n${task.description}\n\n" +
            "Use the Taskitty skill and the explicit project workspace from taskitty.json. Inspect this task, implement it, leave factual progress comments, and commit changes without pushing. " +
            "If a human decision is required, move the task to Under Review with a comment and tag. Do not pick another task in this run."

    private fun clineTaskDialog(task: TaskCard) {
        val sheet = sheet("Tell the LLM to work on this", "Task #${task.id} · ${task.name}")
        val endpoint = model.store.endpoint()
        val token = model.store.token()
        val workspace = model.store.workspace()
        if (task.id <= 0 || model.onlineMode) {
            sheet.body.addView(ui.text("Cline can run tasks from a paired desktop workspace. This task is not a desktop-workspace task.", 14, color = p.soft))
            sheet.dialog.show()
            return
        }
        if (endpoint.isBlank() || token.isBlank() || workspace.isBlank()) {
            sheet.body.addView(ui.text("Connect and pair this phone with the desktop workspace first.", 14, color = p.soft))
            sheet.body.addView(ui.gap(16))
            sheet.body.addView(ui.button("Connection settings", false, "desktop") { sheet.dialog.dismiss(); connectionDialog() })
            sheet.dialog.show()
            return
        }
        sheet.body.addView(ui.label("Prompt")); sheet.body.addView(ui.gap(6))
        val prompt = ui.input("Instructions for Cline", defaultClinePrompt(task), true).apply {
            minLines = 10
            maxLines = 18
            gravity = Gravity.TOP or Gravity.START
        }
        sheet.body.addView(prompt)
        sheet.body.addView(ui.gap(10))
        val feedback = ui.text("The selected task and workspace stay fixed for this run.", 12, color = p.soft)
        sheet.body.addView(feedback)
        sheet.body.addView(ui.gap(14))
        sheet.body.addView(ui.button("Reset prompt", false, "sync") {
            prompt.setText(defaultClinePrompt(task)); feedback.text = "Default prompt restored."
        })
        sheet.body.addView(ui.gap(8))
        val send = ui.button("Send to Cline", true, "sparkles") {
            val instructions = prompt.text.toString().trim()
            if (instructions.isBlank()) { feedback.text = "Enter instructions for Cline."; return@button }
            if (instructions.length > 20_000) { feedback.text = "Keep the prompt below 20,000 characters."; return@button }
            feedback.text = "Starting Cline…"
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) { TaskittyApi(endpoint, token, workspace).runAutomationWorker(task.id, instructions) } }
                    .onSuccess { sheet.dialog.dismiss(); message("Cline started for task #${task.id}") }
                    .onFailure { feedback.text = it.message ?: "Could not start Cline." }
            }
        }
        sheet.pin(send)
        sheet.dialog.show()
    }
    private fun boardPicker() {
        val sheet = sheet("Your boards", "Choose where you want to focus.")
        model.boards.forEach { b ->
            sheet.body.addView(ui.button("${b.name}  ·  ${if (b.id < 0) "On this device" else if (model.onlineMode) "Shared" else "Desktop"}", b.id == model.board?.id, "boards") {
                action { model.select(b.id); sheet.dialog.dismiss() }
            }, lp().apply { bottomMargin = dp(10) })
        }
        sheet.pin(ui.button("Connect another workspace", false, "desktop") { sheet.dialog.dismiss(); navigate("Settings"); connectionDialog() })
        sheet.dialog.show()
    }
    private fun scrollContent(): LinearLayout {
        val body = ui.column().apply { setPadding(0, 0, 0, dp(24)) }
        content.addView(ScrollView(this).apply { isFillViewport = false; clipToPadding = false; addView(body) }, lp(-1,-1))
        return body
    }
    private fun heading(parent: LinearLayout, eyebrow: String, title: String, subtitle: String) {
        parent.addView(ui.text(eyebrow, 10, true, p.strong).apply { letterSpacing = .12f }); parent.addView(ui.gap(7))
        parent.addView(ui.text(title, 29, true)); parent.addView(ui.gap(7)); parent.addView(ui.text(subtitle, 14, color = p.soft)); parent.addView(ui.gap(22))
    }
    private fun today() {
        val body = scrollContent()
        heading(body, LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault())).uppercase(), "Make space for focus.", "Due and overdue tasks across your saved boards.")
        val all = model.boards.flatMap { it.lists }.flatMap { it.tasks }
        val due = all.filter { !it.done && it.due.isNotBlank() && it.due.take(10) <= LocalDate.now().toString() }.sortedBy { it.due }
        body.addView(ui.card().apply {
            addView(ui.text("${due.size}", 40, true, p.strong)); addView(ui.text("tasks need your attention", 15, true))
            addView(ui.gap(8)); addView(ui.text("${all.count { it.done }} completed  ·  ${all.count { !it.done }} open", 13, color = p.soft))
        }); body.addView(ui.gap(20))
        if (due.isEmpty()) {
            body.addView(ui.text("A little breathing room.", 20, true)); body.addView(ui.gap(8))
            body.addView(ui.text("No tasks are due today. Add a due date from a task to see it here.", 14, color = p.soft))
        } else due.forEach { body.addView(taskCard(it)); body.addView(ui.gap()) }
        body.addView(ui.gap(20)); body.addView(ui.button("Back to your board", false, "boards") { navigate("Boards") })
    }
    private fun syncScreen() {
        val body = scrollContent()
        heading(body, "DESKTOP CONNECTION", "Everything, together.", "Your tasks stay on this device while your desktop is away.")
        body.addView(ui.card().apply {
            addView(ui.text(if (model.busy) "Syncing…" else if(model.queue.any { it.state == "review" }) "A change needs your review" else if(model.store.endpoint().isBlank()) "Ready when you are" else if(model.error != null) "Desktop is unavailable" else "${model.queue.size} changes waiting", 20, true))
            addView(ui.gap(10)); addView(ui.text(model.status, 14, color = p.soft))
            model.error?.let { addView(ui.gap(8)); addView(ui.text(it, 13, color = p.danger)) }
            addView(ui.gap(16))
            addView(ui.button(if(model.store.endpoint().isBlank()) "Connect desktop" else "Sync now", true, "sync") {
                if(model.store.endpoint().isBlank()) connectionDialog() else model.sync()
            }.apply { isEnabled = !model.busy; alpha = if(model.busy) .5f else 1f })
            if(model.lastSync > 0) { addView(ui.gap(12)); addView(ui.text("Last refreshed " + android.text.format.DateUtils.getRelativeTimeSpanString(model.lastSync), 12, color = p.soft)) }
        })
        body.addView(ui.gap(24)); body.addView(ui.label("Outbox")); body.addView(ui.gap(12))
        if (model.queue.isEmpty()) body.addView(ui.text("Nothing waiting to be sent.\nChanges to desktop boards will appear here.", 14, color = p.soft))
        model.queue.forEach { item ->
            body.addView(ui.card().apply {
                addView(badge(if(item.state == "review") "Needs review" else "Waiting to sync"))
                addView(ui.gap(10)); addView(ui.text(item.title, 17, true))
                addView(ui.gap(6)); addView(ui.text(if(item.method == "POST") "Create task" else "Update task", 12, color = p.soft))
                item.lastError?.let { addView(ui.gap(10)); addView(ui.text(it, 13, color = p.soft)) }
                val conflict = item.conflict.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                val fields = conflict?.optJSONArray("fields")?.objects().orEmpty()
                if (fields.isNotEmpty()) {
                    addView(ui.gap(12)); addView(ui.label("Field-by-field comparison"))
                    fields.forEach { field ->
                        val key = field.optString("key").replace('_', ' ').replaceFirstChar { it.uppercase() }
                        addView(ui.gap(8)); addView(ui.text(key, 14, true))
                        addView(ui.text("Original: ${field.optString("base")}\nYours: ${field.optString("local")}\nShared: ${field.optString("remote")}", 12, color = p.soft))
                    }
                }
                addView(ui.gap(12))
                if (item.state == "review" && fields.isNotEmpty()) addView(ui.button("Choose values and retry", true, "check") {
                    val labels = fields.map { it.optString("key").replace('_', ' ').replaceFirstChar { c -> c.uppercase() } }.toTypedArray()
                    val choices = BooleanArray(labels.size) { true }
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("Choose values to keep")
                        .setMessage("Checked keeps your local value; unchecked uses the shared value. The update will retry against the latest shared revision.")
                        .setMultiChoiceItems(labels, choices) { _, which, checked -> choices[which] = checked }
                        .setNegativeButton("Cancel", null).setPositiveButton("Apply choices") { _, _ ->
                            action { model.resolveSharedConflict(item, labels.indices.filter { choices[it] }.map { fields[it].optString("key") }.toSet()); model.sync() }
                        }.show()
                }.apply { isEnabled = !model.busy })
                else if (item.state == "review") addView(ui.button("I checked the desktop · retry") {
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("Retry this change?")
                        .setMessage("Check that the desktop has not already applied this change. Retrying a creation can add a duplicate.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Retry") { _, _ -> action { model.resolve(item, true); model.sync() } }.show()
                }.apply { isEnabled = !model.busy })
                addView(ui.gap(8)); addView(ui.button("Discard queued change") {
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("Discard this queued change?")
                        .setMessage("The desktop will not be changed. Its latest version will return after the next refresh.")
                        .setNegativeButton("Keep", null).setPositiveButton("Discard") { _, _ -> action { model.resolve(item, false); model.sync() } }.show()
                }.apply { isEnabled = !model.busy })
            }); body.addView(ui.gap())
        }
    }
    private fun settings() {
        val body = scrollContent()
        heading(body, "MAKE IT YOURS", "A familiar kind of focus.", "The Taskitty colors you know, wherever you work.")
        body.addView(ui.text("Appearance", 20, true)); body.addView(ui.gap(6))
        body.addView(ui.text("Choose your Taskitty theme", 13, color = p.soft)); body.addView(ui.gap(14))
        val options = ui.row()
        Palette.all.forEach { palette ->
            val preview = ui.column().apply {
                setPadding(dp(8), dp(8), dp(8), dp(10)); background = ui.shape(p.white, 16, if(p.id == palette.id) p.strong else p.line)
                val miniature = ui.column().apply { background = ui.shape(palette.shell, 10); setPadding(dp(7),dp(7),dp(7),dp(7)) }
                repeat(3) { miniature.addView(View(this@MainActivity).apply { background = ui.shape(if(it == 0) palette.rail else Color.WHITE, 3) }, lp(-1,dp(if(it == 0) 8 else 15)).apply { bottomMargin = dp(5) }) }
                addView(miniature, lp(-1, dp(76))); addView(ui.gap(10))
                addView(ui.text(palette.label, 13, true).apply { gravity = Gravity.CENTER })
                addView(ui.text(if(p.id == palette.id) "Selected" else "Use theme", 10, color = p.soft).apply { gravity = Gravity.CENTER })
                minimumHeight = dp(130); contentDescription = "${palette.label} theme${if(p.id == palette.id) ", selected" else ""}"
                isSelected = p.id == palette.id; isClickable = true; isFocusable = true
                setOnClickListener { model.store.theme(palette.id); render() }
            }
            options.addView(preview, lp(0).apply { weight = 1f; marginEnd = dp(6) })
        }
        body.addView(options); body.addView(ui.gap(26))
        body.addView(ui.text("Your desktop", 20, true)); body.addView(ui.gap(12))
        body.addView(ui.card().apply {
            addView(ui.text(if(model.store.endpoint().isBlank()) "Connect to Taskitty Rust" else "Desktop connection", 17, true))
            addView(ui.gap(8)); addView(ui.text(if(model.store.endpoint().isBlank()) "Bring your desktop boards with you. Your Personal board is always available offline." else model.store.endpoint(), 13, color = p.soft))
            if(model.store.workspace().isNotBlank()) { addView(ui.gap(6)); addView(ui.text(model.store.workspace().substringAfterLast('\\'), 12, color = p.soft)) }
            addView(ui.gap(16)); addView(ui.button("Connection settings", false, "desktop") { connectionDialog() })
        }); body.addView(ui.gap(22))
        body.addView(ui.text("Automation", 20, true)); body.addView(ui.gap(12))
        body.addView(ui.card().apply {
            addView(ui.text("Cline task worker", 17, true)); addView(ui.gap(8))
            addView(ui.text("Set the desktop provider and model, schedule a task interval, or start a specific task from this phone.", 13, color = p.soft))
            addView(ui.gap(16)); addView(ui.button("Worker settings", false, "settings") { automationDialog() })
        }); body.addView(ui.gap(22))
        body.addView(ui.text("Shared online workspace", 20, true)); body.addView(ui.gap(12))
        body.addView(ui.card().apply {
            addView(ui.text("Online shared service", 17, true)); addView(ui.gap(8))
            addView(ui.text(if(model.store.onlineWorkspace().isBlank()) "Connect directly to your shared Taskitty service." else model.store.onlineEndpoint(), 13, color = p.soft))
            if(model.store.onlineWorkspace().isNotBlank()) { addView(ui.gap(6)); addView(ui.text(model.onlineWorkspaceName, 12, color = p.soft)) }
            addView(ui.gap(16)); addView(ui.button("Online workspace settings", false, "cloud") { onlineConnectionDialog() })
        }); body.addView(ui.gap(22))
        body.addView(ui.text("Made for getting things done.", 17, true)); body.addView(ui.gap(8))
        body.addView(ui.text("Personal tasks stay on this phone. Desktop boards are cached here; tap Sync to send pending changes and refresh them. Background sync is not enabled.", 13, color = p.soft))
        body.addView(ui.gap(18)); body.addView(ui.text("Taskitty Android  ·  0.2.0", 12, color = p.soft))
    }
    private data class Sheet(val dialog: BottomSheetDialog, val body: LinearLayout, val foot: LinearLayout, val footActions: LinearLayout) {
        /** Puts an action in the foot, where it stays in view; later ones stack under it. */
        fun pin(action: View) {
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            if (footActions.childCount > 0) params.topMargin = (8 * footActions.resources.displayMetrics.density).toInt()
            footActions.addView(action, params)
            foot.visibility = View.VISIBLE
        }
    }
    private fun automationDialog() {
        val sheet = sheet("Cline task worker", "Your paired desktop runs Cline in the project linked to its Taskitty workspace.")
        val endpoint = model.store.endpoint()
        if (endpoint.isBlank() || model.store.token().isBlank() || model.store.workspace().isBlank()) {
            sheet.body.addView(ui.text("Connect and pair your desktop first.", 14, color = p.soft))
            sheet.body.addView(ui.gap(16)); sheet.body.addView(ui.button("Connection settings", false, "desktop") { sheet.dialog.dismiss(); connectionDialog() })
            sheet.dialog.show(); return
        }
        // A saved address the endpoint policy rejects used to crash the app here.
        // The policy stays as strict as it is; the sheet says why and offers the way to fix it.
        val api = runCatching { TaskittyApi(endpoint, model.store.token(), model.store.workspace()) }.getOrElse { rejected ->
            sheet.body.addView(ui.text(rejected.message ?: "This desktop address cannot be used.", 14, color = p.danger))
            sheet.body.addView(ui.gap(16)); sheet.body.addView(ui.button("Connection settings", false, "desktop") { sheet.dialog.dismiss(); connectionDialog() })
            sheet.dialog.show(); return
        }
        val feedback = ui.text("Loading desktop worker settings…", 13, color = p.soft)
        fun field(label: String, hint: String): EditText {
            sheet.body.addView(ui.label(label)); sheet.body.addView(ui.gap(6))
            return ui.input(hint, "").also { sheet.body.addView(it); sheet.body.addView(ui.gap(14)) }
        }
        val project = field("Project directory", "C:\\Files\\github\\my-project")
        val workspace = field("Taskitty workspace", model.store.workspace()).apply { setText(model.store.workspace()); isEnabled = false }
        val provider = field("Cline provider", "lmstudio")
        val modelField = field("Model", "ngquocvinh/Qwen3.8-35B-A3B-Distill-GGUF")
        val interval = field("Run every", "60").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val intervalUnit = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Minutes", "Hours", "Days"))
            minimumHeight = dp(52); background = ui.shape(p.white, 14, p.line)
            contentDescription = "Schedule interval unit"
        }
        sheet.body.addView(intervalUnit); sheet.body.addView(ui.gap(14))
        val schedule = CheckBox(this).apply { text = "Enable interval schedule"; setTextColor(p.text); buttonTintList = ColorStateList.valueOf(p.strong) }
        val autoApprove = CheckBox(this).apply { text = "Auto approve Cline actions"; setTextColor(p.text); buttonTintList = ColorStateList.valueOf(p.strong) }
        sheet.body.addView(schedule); sheet.body.addView(autoApprove)
        sheet.body.addView(ui.gap(8)); sheet.body.addView(ui.text("The desktop API server must stay running. Cline credentials stay on the desktop. The project must contain taskitty.json for this workspace.", 12, color = p.soft))
        sheet.body.addView(ui.gap(16)); sheet.body.addView(feedback); sheet.body.addView(ui.gap(12))
        fun refresh() {
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) { api.automationWorker() } }.onSuccess { data ->
                    val config = data.getJSONObject("config"); val status = data.getJSONObject("status")
                    project.setText(config.optString("project_dir")); provider.setText(config.optString("provider")); modelField.setText(config.optString("model"))
                    val minutes = config.optLong("interval_minutes", 60)
                    val unit = if (minutes % 1440L == 0L) 2 else if (minutes % 60L == 0L) 1 else 0
                    intervalUnit.setSelection(unit); interval.setText((minutes / listOf(1L, 60L, 1440L)[unit]).toString())
                    schedule.isChecked = config.optBoolean("schedule_enabled"); autoApprove.isChecked = config.optBoolean("auto_approve")
                    feedback.text = if (status.optBoolean("running")) "Working on task #${status.optLong("active_task_id")}" else status.optString("last_error").ifBlank { "Worker idle" }
                }.onFailure { feedback.text = it.message ?: "Could not load worker settings." }
            }
        }
        sheet.pin(ui.button("Save worker settings", true, "check") {
            val minutes = interval.text.toString().toLongOrNull()?.let { amount ->
                val factor = listOf(1L, 60L, 1440L)[intervalUnit.selectedItemPosition.coerceIn(0, 2)]
                if (amount > Long.MAX_VALUE / factor) null else amount * factor
            }
            if (minutes == null || minutes < 5 || minutes > 525600) { feedback.text = "Enter an interval from 5 minutes to one year."; return@button }
            val config = JSONObject().put("project_dir", project.text.toString().trim()).put("workspace", workspace.text.toString())
                .put("provider", provider.text.toString().trim()).put("model", modelField.text.toString().trim())
                .put("interval_minutes", minutes).put("schedule_enabled", schedule.isChecked).put("auto_approve", autoApprove.isChecked)
            lifecycleScope.launch {
                feedback.text = "Saving…"
                runCatching { withContext(Dispatchers.IO) { api.saveAutomationWorker(config) } }
                    .onSuccess { feedback.text = "Worker settings saved on the desktop." }
                    .onFailure { feedback.text = it.message ?: "Could not save worker settings." }
            }
        })
        sheet.body.addView(ui.gap(10))
        val taskId = ui.input("Task ID", "").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val cachedTasks = if (model.onlineMode) emptyList() else model.boards.flatMap { it.lists }.flatMap { it.tasks }.filter { it.id > 0 && !it.done }
        if (cachedTasks.isNotEmpty()) {
            sheet.body.addView(ui.label("Choose a cached task")); sheet.body.addView(ui.gap(6))
            val taskPicker = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                    listOf("Choose a task…") + cachedTasks.map { "#${it.id}  ${it.name.take(55)}" })
                minimumHeight = dp(52); background = ui.shape(p.white, 14, p.line)
                contentDescription = "Cached Taskitty task"
            }
            sheet.body.addView(taskPicker); sheet.body.addView(ui.gap(14))
            taskPicker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position > 0) taskId.setText(cachedTasks[position - 1].id.toString())
                }
            }
        }
        sheet.body.addView(ui.label("Specific task ID")); sheet.body.addView(ui.gap(6))
        sheet.body.addView(taskId); sheet.body.addView(ui.gap(14))
        fun runTask(id: Long?) {
            lifecycleScope.launch {
                feedback.text = "Starting Cline…"
                runCatching { withContext(Dispatchers.IO) { api.runAutomationWorker(id) } }
                    .onSuccess { feedback.text = if (id == null) "Cline started for the next eligible task." else "Cline started for task #$id." }
                    .onFailure { feedback.text = it.message ?: "Could not start Cline." }
            }
        }
        sheet.body.addView(ui.button("Run this task", false, "arrow") {
            val id = taskId.text.toString().toLongOrNull()
            if (id == null || id <= 0) feedback.text = "Enter a valid task ID." else runTask(id)
        })
        sheet.body.addView(ui.gap(8)); sheet.body.addView(ui.button("Run next eligible task", false, "arrow") { runTask(null) })
        sheet.body.addView(ui.gap(8)); sheet.body.addView(ui.button("Refresh worker status", false, "sync") { refresh() })
        sheet.dialog.show(); refresh()
    }
    /**
     * Every bottom sheet reads head, body, foot, like the desktop app's dialogs:
     * the head names the sheet and holds the way out, the body scrolls, and the
     * foot keeps the sheet's main action in view however long the body is.
     */
    private fun sheet(title: String, subtitle: String): Sheet {
        val dialog = BottomSheetDialog(this)
        val head = ui.column().apply { setPadding(dp(24), dp(12), dp(12), dp(14)); setBackgroundColor(p.list) }
        val heading = ui.row()
        heading.addView(ui.text(title, 22, true), lp(0).apply { weight = 1f })
        heading.addView(ui.iconButton("close", "Close") { dialog.cancel() }, lp(dp(48), dp(48)))
        head.addView(heading)
        if (subtitle.isNotBlank()) head.addView(ui.text(subtitle, 13, color = p.soft), lp().apply { marginEnd = dp(12) })
        val body = ui.column().apply { setPadding(dp(24), dp(20), dp(24), dp(28)) }
        // Hidden until a sheet pins an action; sheets that only inform have no foot.
        val footActions = ui.column().apply { setPadding(dp(24), dp(12), dp(24), dp(16)) }
        val foot = ui.column().apply { visibility = View.GONE; addView(ui.divider()); addView(footActions) }
        val root = ui.column().apply { setBackgroundColor(p.rail) }
        root.addView(head); root.addView(ui.divider())
        // Weighted so the body gives way (and scrolls) when the sheet is taller than the screen.
        root.addView(ScrollView(this).apply { addView(body); isFillViewport = true }, lp(-1, -2).apply { weight = 1f })
        root.addView(foot)
        dialog.setContentView(root)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnShowListener {
            dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            dialog.behavior.skipCollapsed = true
            // The sheet's own container shows under the foot, behind the system navigation bar; give it the sheet's colour.
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(p.rail)
        }
        return Sheet(dialog, body, foot, footActions)
    }
    private fun onlineConnectionDialog() {
        val sheet = sheet("Online shared workspace", "Sign in to your Taskitty shared workspace service.")
        fun field(label: String, value: String, hint: String): EditText {
            sheet.body.addView(ui.label(label))
            sheet.body.addView(ui.gap(6))
            return ui.input(hint, value).also { sheet.body.addView(it); sheet.body.addView(ui.gap(16)) }
        }
        val url = field("Service URL", model.store.onlineEndpoint(), "https://taskitty.urage.net").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val feedback = ui.text("", 13, color = p.soft)
        var authenticatedToken = ""
        var selectedWorkspace = model.store.onlineWorkspace().takeIf { it.isNotBlank() }
        var selectedWorkspaceName = model.store.onlineWorkspaceName()
        var selectedWorkspaceOwner = false
        val signedOut = ui.column()
        signedOut.addView(ui.label("Account email"))
        signedOut.addView(ui.gap(6))
        val email = ui.input("you@example.com", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        signedOut.addView(email)
        signedOut.addView(ui.gap(16))
        signedOut.addView(ui.label("Account password"))
        signedOut.addView(ui.gap(6))
        val password = ui.input("Password", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
        }
        signedOut.addView(password)
        signedOut.addView(ui.gap(14))
        signedOut.addView(ui.label("Remember on this device"))
        val remember = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.VERTICAL }
        val rememberIds = mapOf("none" to View.generateViewId(), "email" to View.generateViewId(), "email_password" to View.generateViewId())
        listOf("none" to "Do not save email or password", "email" to "Save email", "email_password" to "Save email and password").forEach { (mode, label) ->
            remember.addView(android.widget.RadioButton(this).apply {
                id = rememberIds.getValue(mode)
                text = label
                textSize = 14f
                setTextColor(p.text)
            })
        }
        remember.check(rememberIds.getValue("none"))
        signedOut.addView(remember)
        signedOut.addView(ui.gap(12))
        sheet.body.addView(signedOut)
        val signedIn = ui.column()
        val signedInLabel = ui.text("Signed in", 14, true, p.strong)
        signedIn.addView(signedInLabel)
        signedIn.addView(ui.gap(10))
        sheet.body.addView(signedIn)
        signedIn.visibility = View.GONE
        sheet.body.addView(ui.label("Shared workspace"))
        sheet.body.addView(ui.gap(6))
        val choices = ui.column().apply {
            background = ui.shape(p.white, 14, p.line)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun renderChoices(items: List<SharedWorkspace>) {
            choices.removeAllViews()
            selectedWorkspaceOwner = items.firstOrNull { it.id == selectedWorkspace }?.role == "owner"
            if (items.isEmpty()) {
                choices.addView(ui.text("No shared workspace loaded.", 13, color = p.soft).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) })
                return
            }
            items.forEach { item ->
                val selected = item.id == selectedWorkspace
                choices.addView(ui.row().apply {
                    setPadding(dp(10), dp(9), dp(10), dp(9))
                    addView(ui.text(item.name, 14, selected, if (selected) p.strong else p.text), lp(0).apply { weight = 1f })
                    addView(ui.text(item.role + " · r" + item.revision, 11, color = p.soft))
                    isClickable = true
                    setOnClickListener {
                        selectedWorkspace = item.id
                        selectedWorkspaceName = item.name
                        selectedWorkspaceOwner = item.role == "owner"
                        renderChoices(items)
                    }
                })
            }
        }
        renderChoices(emptyList())
        sheet.body.addView(choices)
        sheet.body.addView(ui.gap(12))
        sheet.body.addView(feedback)
        sheet.body.addView(ui.gap(10))
        fun serviceUrl(): String = url.text.toString().trim().trimEnd('/')
        fun loadWorkspaces() {
            val endpoint = serviceUrl()
            if (!endpoint.startsWith("https://") || authenticatedToken.isBlank()) {
                feedback.text = "Sign in to an HTTPS service first."
                return
            }
            feedback.text = "Loading shared workspaces…"
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) { TaskittyApi(endpoint, authenticatedToken, "").sharedWorkspaces() } }
                    .onSuccess { renderChoices(it); feedback.text = "Choose the shared workspace to use." }
                    .onFailure { feedback.text = it.message ?: "Could not load shared workspaces." }
            }
        }
        fun showSignedIn(account: String) {
            signedOut.visibility = View.GONE
            signedIn.visibility = View.VISIBLE
            url.isEnabled = false
            signedInLabel.text = if (account.isBlank()) "Signed in" else "Signed in as " + account
            password.setText("")
            loadWorkspaces()
        }
        fun showSignedOut() {
            authenticatedToken = ""
            signedOut.visibility = View.VISIBLE
            signedIn.visibility = View.GONE
            url.isEnabled = true
            renderChoices(emptyList())
            feedback.text = "Sign in to load shared workspaces."
        }
        signedOut.addView(ui.button("Sign in with email", true, "lock") {
            val endpoint = serviceUrl()
            val account = email.text.toString().trim()
            val secret = password.text.toString()
            val mode = rememberIds.entries.firstOrNull { it.value == remember.checkedRadioButtonId }?.key ?: "none"
            if (!endpoint.startsWith("https://") || account.isBlank() || secret.isBlank()) {
                feedback.text = "Enter an HTTPS service URL, account email, and password."
                return@button
            }
            feedback.text = "Signing in…"
            lifecycleScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val token = TaskittyApi(endpoint, "", "").loginSharedService(account, secret)
                        model.store.saveOnlineLogin(endpoint, account, secret, mode)
                        model.store.saveOnlineToken(endpoint, token)
                        token
                    }
                }.onSuccess { authenticatedToken = it; showSignedIn(account) }
                    .onFailure { feedback.text = it.message ?: "Could not sign in." }
                password.setText("")
            }
        })
        signedIn.addView(ui.button("Sign out", false, "logout") {
            runCatching { model.signOutOnlineService() }
                .onSuccess { authenticatedToken = ""; showSignedOut(); render() }
                .onFailure { feedback.text = it.message ?: "Could not sign out." }
        })
        signedIn.addView(ui.gap(10))
        signedIn.addView(ui.button("Refresh workspaces", false, "refresh") { loadWorkspaces() })
        sheet.body.addView(ui.button("Delete selected online workspace", false, "trash") {
            val id = selectedWorkspace
            if (!selectedWorkspaceOwner || id.isNullOrBlank() || authenticatedToken.isBlank()) {
                feedback.text = "Choose an owner-owned shared workspace to delete."
                return@button
            }
            val endpoint = serviceUrl()
            val secret = authenticatedToken
            MaterialAlertDialogBuilder(this).setTitle("Delete shared workspace?")
                .setMessage("This permanently removes '" + selectedWorkspaceName + "' from the service for every member. Local SQLite files are not deleted.")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ ->
                    lifecycleScope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) { TaskittyApi(endpoint, secret, "").deleteSharedWorkspace(id) }
                            model.forgetOnlineWorkspace(id)
                        }.onSuccess { sheet.dialog.dismiss(); render() }
                            .onFailure { feedback.text = it.message ?: "Could not delete shared workspace." }
                    }
                }.show()
        })
        sheet.body.addView(ui.gap(10))
        sheet.pin(ui.button("Use shared workspace", true, "check") {
            try {
                val endpoint = serviceUrl()
                require(endpoint.startsWith("https://")) { "Shared services must use HTTPS." }
                require(authenticatedToken.isNotBlank()) { "Sign in first." }
                require(!selectedWorkspace.isNullOrBlank()) { "Load and choose a shared workspace." }
                model.configureOnline(endpoint, authenticatedToken, selectedWorkspace!!, selectedWorkspaceName)
                sheet.dialog.dismiss()
                navigate("Boards")
            } catch (e: Exception) {
                feedback.text = e.message ?: "Could not save online connection."
            }
        })
        showSignedOut()
        sheet.dialog.show()
        lifecycleScope.launch {
            val endpoint = serviceUrl()
            runCatching { withContext(Dispatchers.IO) { Pair(model.store.onlineToken(), model.store.rememberedOnlineLogin()) } }
                .onSuccess { (token, login) ->
                    if (!sheet.dialog.isShowing || serviceUrl() != endpoint) return@onSuccess
                    login?.takeIf { it.endpoint == endpoint }?.let {
                        email.setText(it.email)
                        password.setText(it.password.orEmpty())
                        remember.check(rememberIds[it.mode] ?: rememberIds.getValue("none"))
                    }
                    if (token.isNotBlank()) {
                        authenticatedToken = token
                        showSignedIn(login?.takeIf { it.endpoint == endpoint }?.email.orEmpty())
                    }
                }.onFailure { feedback.text = it.message ?: "Could not read saved connection." }
        }
    }
    private fun connectionDialog() {
        val sheet = sheet("Connect your desktop", "Use the connection details from Taskitty Rust.")
        fun field(label: String, value: String, hint: String): EditText {
            sheet.body.addView(ui.label(label)); sheet.body.addView(ui.gap(6))
            return ui.input(hint, value).also { sheet.body.addView(it); sheet.body.addView(ui.gap(16)) }
        }
        val url = field("Server address", model.store.endpoint(), "https://your-desktop.example").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val token = field("Pairing code or device token", "", if(model.store.endpoint().isBlank()) "Enter the one-time code from Taskitty Rust" else "Leave blank to keep saved token").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; isSaveEnabled = false
        }
        val fingerprint = field("TLS fingerprint (HTTPS companion only)", model.store.tlsFingerprint(), "SHA-256 fingerprint shown in Taskitty Rust").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; isSaveEnabled = false
        }
        var selectedWorkspacePath = model.store.workspace().takeIf { it.isNotBlank() }
        sheet.body.addView(ui.label("Workspace")); sheet.body.addView(ui.gap(6))
        val workspaceTree = ui.column().apply { background = ui.shape(p.white, 14, p.line); setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val collapsedFolders = mutableSetOf<Long>()
        fun renderWorkspaceTree(groups: List<DesktopWorkspaceGroup>, workspaces: List<DesktopWorkspace>) {
            workspaceTree.removeAllViews()
            if (workspaces.isEmpty()) {
                workspaceTree.addView(ui.text("No registered workspaces on this desktop.", 13, color = p.soft).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) }); return
            }
            val byId = groups.associateBy { it.id }
            val nameCounts = workspaces.groupingBy { it.name }.eachCount()
            fun label(ws: DesktopWorkspace) = (if (ws.favorite) "★ " else "") + if ((nameCounts[ws.name] ?: 0) > 1) "${ws.name} — ${ws.path}" else ws.name
            fun select(path: String) { selectedWorkspacePath = path; renderWorkspaceTree(groups, workspaces) }
            fun workspaceRow(ws: DesktopWorkspace, depth: Int): View {
                val selected = selectedWorkspacePath == ws.path
                val selectionNote = if (selected) ", selected" else ""
                return ui.row().apply {
                    setPadding(dp(10 + depth * 16), dp(8), dp(12), dp(8)); minimumHeight = dp(44)
                    addView(ui.text(label(ws), 14, bold = selected, color = if (selected) p.strong else p.text), lp(0).apply { weight = 1f })
                    val mark = View(this@MainActivity).apply { layoutParams = lp(dp(20), dp(20)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                    if (selected) mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.accent) }
                    addView(mark)
                    isClickable = true; isFocusable = true; contentDescription = "Select workspace ${ws.name}$selectionNote"
                    setOnClickListener { select(ws.path) }
                }
            }
            fun folderRow(group: DesktopWorkspaceGroup, depth: Int): View {
                val expanded = !collapsedFolders.contains(group.id)
                return ui.row().apply {
                    setPadding(dp(10 + depth * 16), dp(8), dp(12), dp(8)); minimumHeight = dp(44)
                    val markColor = group.color?.let { runCatching { Color.parseColor(it) }.getOrNull() } ?: p.soft
                    if (group.icon.isNullOrBlank()) addView(IconView(this@MainActivity, "folder", markColor), lp(dp(20), dp(20)).apply { marginEnd = dp(8) })
                    else addView(ui.text(group.icon, 15).apply { gravity = Gravity.CENTER }, lp(dp(20), dp(20)).apply { marginEnd = dp(8) })
                    addView(ui.text(group.name, 14, true, p.soft), lp(0).apply { weight = 1f })
                    addView(IconView(this@MainActivity, "down", p.soft).apply { rotation = if (expanded) 0f else -90f }, lp(dp(20), dp(20)))
                    isClickable = true; isFocusable = true; contentDescription = "${group.name} folder, ${if (expanded) "tap to collapse" else "tap to expand"}"
                    setOnClickListener { if (expanded) collapsedFolders.add(group.id) else collapsedFolders.remove(group.id); renderWorkspaceTree(groups, workspaces) }
                }
            }
            fun addFolder(group: DesktopWorkspaceGroup, depth: Int, visited: MutableSet<Long>) {
                if (!visited.add(group.id)) return // a corrupt registry with a cycle must not hang the sheet
                workspaceTree.addView(folderRow(group, depth))
                if (collapsedFolders.contains(group.id)) return
                byId.values.filter { it.parentId == group.id }.forEach { addFolder(it, depth + 1, visited) }
                workspaces.filter { it.groupId == group.id }.sortedBy { !it.favorite }.forEach { workspaceTree.addView(workspaceRow(it, depth + 1)) }
            }
            groups.filter { it.parentId == null || byId[it.parentId] == null }.forEach { addFolder(it, 0, mutableSetOf()) }
            val known = groups.map { it.id }.toSet()
            workspaces.filter { it.groupId == null || !known.contains(it.groupId) }.sortedBy { !it.favorite }.forEach { workspaceTree.addView(workspaceRow(it, 0)) }
        }
        val savedWorkspace = model.store.workspace().takeIf { it.isNotBlank() }?.let { DesktopWorkspace(it.substringAfterLast('\\').substringBeforeLast('.'), it) }
        if (savedWorkspace != null) renderWorkspaceTree(emptyList(), listOf(savedWorkspace))
        else workspaceTree.addView(ui.text("Load workspaces to choose where your changes go.", 13, color = p.soft).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) })
        sheet.body.addView(workspaceTree); sheet.body.addView(ui.gap(12))
        val feedback = ui.text("", 13, color = p.danger); sheet.body.addView(feedback)
        sheet.body.addView(ui.button("Scan this Wi-Fi", false, "search") {
            feedback.setTextColor(p.soft); feedback.text = "Scanning this Wi-Fi network for Taskitty desktops…"
            lifecycleScope.launch {
                val found = withContext(Dispatchers.IO) { DesktopDiscovery.scan(this@MainActivity) }
                if (found.isEmpty()) { feedback.setTextColor(p.danger); feedback.text = "No companion endpoint found. Enable it in Taskitty Rust Settings, then try again." }
                else { url.setText(found.first()); feedback.setTextColor(p.soft); feedback.text = "Found ${found.size} companion endpoint${if(found.size == 1) "" else "s"}. Select the address, enter its pairing token, then load workspaces." }
            }
        }); sheet.body.addView(ui.gap(10))
        sheet.body.addView(ui.button("Pair this phone", false, "check") {
            val endpoint = url.text.toString().trim().trimEnd('/')
            val code = token.text.toString().trim()
            if (endpoint.isBlank() || code.isBlank()) { feedback.text = "Choose a desktop and enter the one-time pairing code shown in Taskitty Rust."; return@button }
            feedback.setTextColor(p.soft); feedback.text = "Pairing this phone…"
            lifecycleScope.launch {
                val pin = fingerprint.text.toString().trim()
                runCatching { withContext(Dispatchers.IO) { TaskittyApi(endpoint, "", "", pin).pair(code, "Android companion") } }.onSuccess { deviceToken ->
                    token.setText(deviceToken); feedback.text = "Paired. Your device token is ready; now load workspaces."
                }.onFailure { e -> feedback.setTextColor(p.danger); feedback.text = e.message ?: "Could not pair this phone." }
            }
        }); sheet.body.addView(ui.gap(10))
        sheet.body.addView(ui.button("Load workspaces", false, "desktop") {
            val endpoint = url.text.toString().trim().trimEnd('/')
            val secret = token.text.toString().trim().ifBlank { model.store.token() }
            if (endpoint.isBlank() || secret.isBlank()) { feedback.text = "Choose a desktop and enter its pairing token first."; return@button }
            feedback.setTextColor(p.soft); feedback.text = "Loading registered workspaces…"
            lifecycleScope.launch {
                val pin = fingerprint.text.toString().trim()
                runCatching { withContext(Dispatchers.IO) { val api = TaskittyApi(endpoint, secret, "", pin); api.workspaces() to api.workspaceGroups() } }.onSuccess { (choices, folders) ->
                    renderWorkspaceTree(folders, choices); feedback.text = "Choose the workspace you want to sync."
                }.onFailure { e -> feedback.setTextColor(p.danger); feedback.text = e.message ?: "Could not load desktop workspaces." }
            }
        }); sheet.body.addView(ui.gap(14))
        sheet.pin(ui.button("Save connection", true, "check") {
            try {
                val parsed = url.text.toString().trim().trimEnd('/').toHttpUrlOrNull()
                require(parsed != null && parsed.username.isBlank() && parsed.password.isBlank() && parsed.query == null && parsed.fragment == null) { "Enter a valid server address without credentials or a query." }
                require(parsed.encodedPath == "/") { "Use the server address without /v1 or another path." }
                val pin = fingerprint.text.toString().trim()
                if (parsed.isHttps && pin.isNotBlank()) PinnedCompanionTls(pin)
                val local = parsed.host in listOf("127.0.0.1", "localhost", "10.0.2.2")
                val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
                require(parsed.isHttps || parsed.port == DesktopDiscovery.COMPANION_PORT || (local && debuggable)) { "Use HTTPS, or the explicit Taskitty companion port discovered on this Wi-Fi." }
                val selectedWorkspace = selectedWorkspacePath.orEmpty()
                require(selectedWorkspace.isNotBlank()) { "Load and choose an explicit desktop workspace so changes reach the correct board." }
                val secret = token.text.toString().trim().ifBlank { model.store.token() }
                require(secret.isNotBlank()) { "Paste the API token from desktop settings." }
                model.configure(parsed.toString().trimEnd('/'), secret, selectedWorkspace, pin)
                sheet.dialog.dismiss(); model.sync()
            } catch(e: Exception) { feedback.text = e.message }
        }); sheet.body.addView(ui.gap(18))
        sheet.body.addView(ui.text("For an encrypted self-signed desktop, copy its TLS fingerprint from Taskitty Rust before pairing. It is pinned only for this connection; do not install a desktop certificate as a device-wide CA. Scan finds only this Wi-Fi's local /24 on port 38474; it never scans the internet.", 12, color = p.soft))
        sheet.dialog.show()
    }
    private fun openEditor(task: TaskCard? = null, restored: Bundle? = null) {
        if(model.busy) { message("Wait for sync to finish before editing."); return }
        if(task?.pending == true) { message("This task has a pending change. Open Sync to send or review it."); return }
        val containing = if(task != null) model.boards.find { b -> b.lists.any { it.id == task.listId } } else model.board
        val lists = containing?.lists.orEmpty()
        if(lists.isEmpty()) { message("This board has no lists. Add a list on your desktop and refresh."); return }
        val remoteNew = task == null && containing!!.id > 0
        val readOnly = false
        val sheet = sheet(if(task == null) "A new little to-do." else "Task details", if(model.onlineMode && task != null) "Shared edits are saved locally, then revision-checked and merged when fields do not overlap." else if(remoteNew) "Create a title now. Add details after the first sync." else "Give your next step a little clarity.")
        editor = sheet.dialog
        val name = ui.input("What needs doing?", restored?.getString("name") ?: task?.name.orEmpty())
        val description = ui.input("Notes, links, or a little context…", restored?.getString("description") ?: task?.description.orEmpty(), true)
        fun label(text: String) { sheet.body.addView(ui.label(text)); sheet.body.addView(ui.gap(7)) }
        label("Task title"); sheet.body.addView(name); name.isEnabled = !readOnly; sheet.body.addView(ui.gap(18))
        label("List")
        val list = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, lists.map { it.name })
            minimumHeight = dp(52); background = ui.shape(p.white,14,p.line)
            setSelection(lists.indexOfFirst { it.id == (restored?.getLong("list") ?: task?.listId ?: model.selectedList) }.coerceAtLeast(0))
            isEnabled = !readOnly && (task == null || task.listId < 0)
            contentDescription = "Task list"
        }
        sheet.body.addView(list); sheet.body.addView(ui.gap(18))
        label("Description"); sheet.body.addView(description); description.isEnabled = !remoteNew && !readOnly
        if (task?.tags?.isNotEmpty() == true) { sheet.body.addView(ui.gap(18)); label("Tags"); sheet.body.addView(ui.text(task.tags.joinToString("  ·  "), 14, color = p.soft)) }
        if (task?.images?.isNotEmpty() == true) { sheet.body.addView(ui.gap(18)); label("Images"); task.images.forEach { image -> taskImageView(image, dp(200))?.let { sheet.body.addView(it); sheet.body.addView(ui.gap(10)) } } }
        if (task?.attachments?.isNotEmpty() == true) {
            sheet.body.addView(ui.gap(18)); label("Attachments")
            task.attachments.forEach { attachment -> sheet.body.addView(attachmentRow(task, attachment)); sheet.body.addView(ui.gap(8)) }
        }
        sheet.body.addView(ui.gap(18))
        var due = restored?.getString("due") ?: task?.due.orEmpty()
        var draftDone = restored?.getBoolean("done") ?: task?.done ?: false
        val date = ui.button(if(due.isBlank()) "Add due date" else "Due ${due.take(10)}", false, "today") {}
        val dateText = date.getChildAt(date.childCount-1) as TextView
        fun remember() {
            draft = Bundle().apply { putLong("id", task?.id ?: 0); putString("name", name.text.toString()); putString("description", description.text.toString()); putLong("list", lists[list.selectedItemPosition].id); putString("due", due); putBoolean("done", draftDone) }
        }
        date.setOnClickListener {
            val d = runCatching { LocalDate.parse(due.take(10)) }.getOrDefault(LocalDate.now())
            DatePickerDialog(this, { _, y, m, day -> due = LocalDate.of(y,m+1,day).atStartOfDay().toInstant(ZoneOffset.UTC).toString(); dateText.text = "Due ${due.take(10)}"; remember() }, d.year,d.monthValue-1,d.dayOfMonth).show()
        }
        date.isEnabled = !remoteNew && !readOnly
        label("Due date")
        val dueRow = ui.row(); dueRow.addView(date, lp(0).apply { weight = 1f })
        if(!remoteNew && !readOnly) dueRow.addView(ui.iconButton("close", "Clear due date") { due = ""; dateText.text = "Add due date"; remember() }, lp(dp(48), dp(48)).apply { marginStart = dp(8) })
        sheet.body.addView(dueRow)
        val done = CheckBox(this).apply { text = "Mark as completed"; isChecked = restored?.getBoolean("done") ?: task?.done ?: false; minHeight = dp(48); setTextColor(p.text); buttonTintList = ColorStateList.valueOf(p.strong); isEnabled = !remoteNew && !readOnly }
        sheet.body.addView(done); sheet.body.addView(ui.gap(12))
        if (task != null) {
            sheet.body.addView(ui.button("Tell the LLM to work on this", false, "sparkles") {
                clineTaskDialog(task.copy(name = name.text.toString(), description = description.text.toString()))
            })
            sheet.body.addView(ui.gap(12))
        }
        val error = ui.text("", 13, color = p.danger); sheet.body.addView(error)
        if (task != null && task.id > 0 && task.listId > 0 && !model.onlineMode) {
            val attach = ui.button("Attach clipboard file", false, "image") {}
            attach.setOnClickListener {
                runCatching { clipboardFile() }.onSuccess { (name, bytes) ->
                    attach.isEnabled = false
                    error.setTextColor(p.soft); error.text = "Uploading clipboard file to your paired desktop…"
                    lifecycleScope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                TaskittyApi(model.store.endpoint(), model.store.token(), model.store.workspace(), model.store.tlsFingerprint())
                                    .attachTaskFile(task.id, name, bytes)
                            }
                        }.onSuccess {
                            error.setTextColor(p.soft); error.text = "Image attached. Refreshing the desktop board…"
                            attach.isEnabled = true
                            model.sync()
                        }.onFailure { e ->
                            attach.isEnabled = true
                            error.setTextColor(p.danger); error.text = e.message ?: "Could not upload the clipboard file."
                        }
                    }
                }.onFailure { e -> error.text = e.message ?: "Could not read the clipboard file." }
            }
            sheet.body.addView(attach); sheet.body.addView(ui.gap(12))
        }
        if (!readOnly) sheet.pin(ui.button(if(task == null) "Create task" else "Save changes", true, "check") {
            try {
                model.saveTask(task, name.text.toString(), description.text.toString(), lists[list.selectedItemPosition].id, done.isChecked, due)
                draft = null; sheet.dialog.dismiss(); message("Saved on this device")
            } catch(e: Exception) { error.text = e.message; if(name.text.isBlank()) { name.error = "A title is required"; name.requestFocus() } }
        })
        if(task != null && task.listId < 0) {
            sheet.body.addView(ui.gap(12)); sheet.body.addView(ui.button("Delete task", icon = "trash", danger = true) {
                MaterialAlertDialogBuilder(this).setTitle("Delete this task?").setMessage("This removes “${task.name}” from this device.")
                    .setNegativeButton("Keep task", null).setPositiveButton("Delete") { _, _ -> action { model.deleteLocal(task); draft = null; sheet.dialog.dismiss() } }.show()
            })
        }
        if(task != null && task.listId > 0 && !model.onlineMode) {
            sheet.body.addView(ui.gap(12)); sheet.body.addView(ui.button("Delete from desktop", false, "trash") {
                MaterialAlertDialogBuilder(this).setTitle("Delete this synced task?")
                    .setMessage("This removes the task from this phone now and queues its deletion on your paired desktop. Open Sync to review any delivery problem.")
                    .setNegativeButton("Keep task", null)
                    .setPositiveButton("Delete") { _, _ -> action { model.deleteDesktopTask(task); draft = null; sheet.dialog.dismiss() } }
                    .show()
            })
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { remember(); draft?.putBoolean("done", done.isChecked) }
            override fun afterTextChanged(s: Editable?) {}
        }
        name.addTextChangedListener(watcher); description.addTextChangedListener(watcher)
        done.setOnCheckedChangeListener { _, checked -> draftDone = checked; remember() }
        list.onItemSelectedListener = object: AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { remember(); draft?.putBoolean("done", done.isChecked) }
        }
        sheet.dialog.setOnCancelListener {
            val modified = name.text.toString() != task?.name.orEmpty() || description.text.toString() != task?.description.orEmpty() || due != task?.due.orEmpty() || done.isChecked != (task?.done ?: false) || (task != null && task.listId != lists[list.selectedItemPosition].id)
            if(modified) MaterialAlertDialogBuilder(this).setTitle("Keep editing?").setMessage("Your changes have not been saved yet.")
                .setPositiveButton("Keep editing") { _, _ -> openEditor(task, draft) }.setNegativeButton("Discard") { _, _ -> draft = null }.setCancelable(false).show()
            else draft = null
        }
        sheet.dialog.show()
    }
}
