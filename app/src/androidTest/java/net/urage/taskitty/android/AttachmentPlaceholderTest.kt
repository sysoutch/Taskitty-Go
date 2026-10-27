package net.urage.taskitty.android

import android.app.Application
import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Attachments arrive as metadata only: the board shows placeholders and nothing downloads without a shared connection and confirmation. */
@RunWith(AndroidJUnit4::class)
class AttachmentPlaceholderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val device get() = UiDevice.getInstance(instrumentation)

    @Before fun seedBoardWithAttachments() {
        val task = TaskCard(-5, -2, "Design review", "Check the new cover.", attachments = listOf(
            TaskAttachment(6, "cover.png", null, image = true, cover = true),
            TaskAttachment(5, "notes.pdf", 48211, image = false, cover = false),
        ))
        val board = Board(-1, "Personal", listOf(TaskList(-2, "To do", listOf(task)), TaskList(-3, "In progress"), TaskList(-4, "Done")))
        val document = JSONObject().put("boards", JSONArray().put(board.json())).put("queue", JSONArray())
            .put("nextId", -100).put("selectedBoard", -1).put("lastSync", 0).put("boardSource", "desktop:").put("onlineRevision", 0)
        app.getSharedPreferences("taskitty_queue", Context.MODE_PRIVATE).edit().clear().putString("document", document.toString()).commit()
    }

    private fun snap(name: String) {
        device.waitForIdle()
        val dir = File(app.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(dir, "$name.png")))
    }

    @Test fun placeholdersShowAndDownloadNeedsSharedConnection() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertNotNull(device.wait(Until.findObject(By.text("Cover image")), 6000))
            assertNotNull(device.findObject(By.textContains("2 attachments")))
            snap("attachment-cover-placeholder")
            device.findObject(By.text("Design review")).click(); device.waitForIdle()
            assertNotNull(device.wait(Until.findObject(By.text("ATTACHMENTS")), 3000))
            device.wait(Until.findObject(By.text("notes.pdf")), 3000)!!.click(); device.waitForIdle()
            // A local (unsynced) task cannot reach the shared service, so no dialog or transfer starts.
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("Attachments download from the shared service")), 3000))
            snap("attachment-sheet-rows")
        }
    }
}
