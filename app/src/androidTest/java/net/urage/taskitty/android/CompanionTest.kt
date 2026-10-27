package net.urage.taskitty.android

import android.app.Application
import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CompanionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val device get() = UiDevice.getInstance(instrumentation)
    @Before fun cleanTestData() {
        // Instrumentation runs on the dedicated emulator installation, never desktop data.
        app.getSharedPreferences("taskitty_queue", Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun click(text: String) {
        var obj = device.wait(Until.findObject(By.text(text)), 2000)
        if (obj == null) {
            val vertical = if (device.hasObject(By.clazz("android.widget.ScrollView"))) "android.widget.ScrollView" else "androidx.recyclerview.widget.RecyclerView"
            UiScrollable(UiSelector().className(vertical)).scrollIntoView(UiSelector().text(text))
            obj = device.wait(Until.findObject(By.text(text)), 2000)
        }
        assertNotNull("Missing UI text: $text", obj); obj!!.click(); device.waitForIdle()
    }
    private fun snap(name: String) {
        device.waitForIdle()
        val dir = File(app.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        assertTrue(device.takeScreenshot(File(dir, "$name.png")))
    }
    private fun hideKeyboard() {
        if (device.hasObject(By.pkg("com.google.android.inputmethod.latin"))) { device.pressBack(); device.waitForIdle() }
    }
    @Test fun localWorkflowThemesAndRecreation() {
        main {
            val model = WorkspaceModel(app)
            model.saveTask(null, "Plan the next release", "A clear plan makes room for the work that matters.", -2, false, LocalDate.now().toString()+"T00:00:00Z")
            model.saveTask(null, "Review the Android experience", "Walk through the board, task editor, and offline flow.", -3, false, "")
            model.saveTask(null, "Collect ideas for the weekend", "A trail, a good book, and a little time outside.", -2, false, "")
            model.saveTask(null, "Make a little room for focus", "", -4, true, "")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertNotNull(device.wait(Until.findObject(By.text("Plan the next release")), 6000))
            snap("yellow-board")
            click("New task")
            assertNotNull(device.wait(Until.findObject(By.text("A new little to-do.")), 3000))
            device.findObject(UiSelector().className("android.widget.EditText").instance(0)).setText("Saved while offline")
            hideKeyboard()
            // A rotation / activity replacement retains the unfinished draft.
            scenario.recreate(); device.waitForIdle()
            assertNotNull(device.wait(Until.findObject(By.text("Saved while offline")), 3000))
            snap("task-editor")
            click("Create task")
            scenario.recreate(); device.waitForIdle()
            val search = device.wait(Until.findObject(By.desc("Search tasks")), 3000)!!
            search.text = "Saved while offline"
            assertNotNull(device.wait(Until.findObject(By.text("Saved while offline").clazz("android.widget.TextView")), 3000))
            hideKeyboard()
            device.findObject(By.text("Saved while offline").clazz("android.widget.TextView")).click(); device.waitForIdle()
            val edits = device.findObjects(By.clazz("android.widget.EditText"))
            edits.first().text = "Saved and edited offline"
            hideKeyboard()
            click("Save changes")
            snap("after-edit")
            UiScrollable(UiSelector().className("androidx.recyclerview.widget.RecyclerView")).scrollToBeginning(10)
            device.wait(Until.findObject(By.desc("Clear search")), 3000)!!.click(); device.waitForIdle()
            click("Settings"); snap("yellow-settings")
            device.findObject(By.desc("Orange theme")).click(); device.waitForIdle()
            assertEquals("orange", QueueStore(app).theme()); snap("orange-settings")
            click("Boards"); snap("orange-board")
            click("Settings"); device.findObject(By.desc("Blue theme")).click(); device.waitForIdle()
            snap("blue-settings"); click("Boards"); snap("blue-board")
            scenario.recreate(); assertEquals("blue", QueueStore(app).theme())
            click("Today"); assertNotNull(device.wait(Until.findObject(By.text("Plan the next release")),3000)); snap("today")
            click("Sync"); snap("sync-empty")
            click("Settings"); click("Connection settings"); snap("connection")
            device.pressBack(); device.waitForIdle()
        }
        main { assertTrue(WorkspaceModel(app).boards.flatMap { it.lists }.flatMap { it.tasks }.any { it.name == "Saved and edited offline" }) }
    }
    private fun syncAndWait(model: WorkspaceModel) {
        main { model.sync() }
        val until = System.currentTimeMillis()+15000
        var busy = true
        while(busy && System.currentTimeMillis() < until) { Thread.sleep(50); main { busy = model.busy } }
        assertFalse("Sync never completed", busy)
    }
    @Test fun selectedSharedWorkspaceReplacesDesktopBoards() {
        val server = MockWebServer()
        server.dispatcher = object: Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("Bearer shared-token", request.getHeader("Authorization"))
                return when(request.path) {
                    "/v1/shared-workspaces/shared-id/boards" -> MockResponse().setBody("[{\"id\":71,\"name\":\"Online board\"}]")
                    "/v1/shared-workspaces/shared-id/boards/71" -> MockResponse().setBody("{\"id\":71,\"name\":\"Online board\",\"lists\":[{\"id\":72,\"name\":\"Shared list\",\"tasks\":[{\"id\":73,\"name\":\"Shared task\",\"description\":\"From PostgreSQL snapshot\",\"done\":false,\"due\":\"\"}]}]}")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        lateinit var model: WorkspaceModel
        main {
            model = WorkspaceModel(app)
            model.configureOnline(server.url("/").toString().trimEnd('/'), "shared-token", "shared-id", "Shared workspace")
        }
        val until = System.currentTimeMillis() + 15_000
        var busy = true
        while (busy && System.currentTimeMillis() < until) { Thread.sleep(50); main { busy = model.busy } }
        assertFalse("Shared workspace load never completed", busy)
        assertTrue(model.onlineMode)
        assertEquals("Online board", model.board?.name)
        assertEquals("Shared task", model.board?.lists?.single()?.tasks?.single()?.name)
        assertFalse(model.boards.any { it.id > 0 && it.id != 71L })
        server.shutdown()
    }
    @Test fun desktopCacheQueueAndUncertainDelivery() {
        val creates = AtomicInteger()
        val reads = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object: Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                assertEquals("Bearer test-token", r.getHeader("Authorization"))
                if(r.path != "/v1/health") assertTrue(r.body.clone().readUtf8().contains("test-workspace"))
                return when(r.path) {
                    "/v1/health" -> MockResponse().setBody("{\"service\":\"taskitty-api\",\"ok\":true}")
                    "/v1/boards" -> MockResponse().setBody("[{\"id\":3,\"name\":\"Studio\"}]")
                    "/v1/boards/3" -> {
                        reads.incrementAndGet()
                        MockResponse().setBody("{\"id\":3,\"name\":\"Studio\",\"lists\":[{\"id\":8,\"name\":\"To do\",\"tasks\":[{\"id\":42,\"list_id\":8,\"name\":\"Desktop task\"}]}]}")
                    }
                    "/v1/tasks" -> if(creates.incrementAndGet() == 1) MockResponse().setBody("{\"id\":43}") else MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val address = server.url("/").toString().trimEnd('/')
        lateinit var model: WorkspaceModel
        main { model = WorkspaceModel(app); model.configure(address, "test-token", "test-workspace") }
        syncAndWait(model)
        assertEquals(1, reads.get()); assertTrue(model.boards.any { it.id == 3L && it.lists.first().tasks.first().name == "Desktop task" })
        main { model.saveTask(null,"Queued creation","",8,false,"") }
        assertEquals(1,model.queue.size)
        syncAndWait(model); assertTrue(model.queue.isEmpty()); assertEquals(1,creates.get())
        main { model.saveTask(null,"Ambiguous creation","",8,false,"") }
        syncAndWait(model); assertEquals("review",model.queue.single().state)
        syncAndWait(model); assertEquals("Must not resend ambiguous creation",2,creates.get())
        main {
            val restored = WorkspaceModel(app)
            assertEquals("review",restored.queue.single().state)
            assertTrue(restored.boards.any { it.id == 3L })
            assertFalse(app.getSharedPreferences("taskitty_queue",Context.MODE_PRIVATE).contains("token"))
            assertEquals("test-token",restored.store.token())
        }
        server.shutdown()
        syncAndWait(model); assertNotNull(model.error); assertTrue(model.boards.any { it.id == 3L })
        ActivityScenario.launch(MainActivity::class.java).use {
            click("Sync (1)"); assertNotNull(device.wait(Until.findObject(By.text("Needs review")),3000)); snap("sync-review")
        }
    }
    @Test fun desktopConflictDoesNotOverwriteNewerValues() {
        val patches = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object: Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if(request.method == "PATCH") { patches.incrementAndGet(); return MockResponse().setBody("{\"id\":42}") }
                return when(request.path) {
                    "/v1/health" -> MockResponse().setBody("{\"service\":\"taskitty-api\"}")
                    "/v1/boards" -> MockResponse().setBody("[{\"id\":3,\"name\":\"Studio\"}]")
                    "/v1/boards/3" -> MockResponse().setBody("{\"id\":3,\"name\":\"Studio\",\"lists\":[{\"id\":8,\"name\":\"To do\",\"tasks\":[{\"id\":42,\"list_id\":8,\"name\":\"Original title\"}]}]}")
                    "/v1/tasks/42" -> MockResponse().setBody("{\"task\":{\"id\":42,\"list_id\":8,\"name\":\"Edited on desktop\"}}")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start(); val address = server.url("/").toString().trimEnd('/')
        lateinit var model: WorkspaceModel
        main { model = WorkspaceModel(app); model.configure(address,"test-token","workspace") }
        syncAndWait(model)
        main { model.saveTask(model.boards.last().lists.first().tasks.first(),"Edited on phone","",8,false,"") }
        syncAndWait(model)
        assertEquals(0,patches.get()); assertEquals("review",model.queue.single().state)
        assertTrue(model.queue.single().lastError!!.contains("also changed"))
        server.shutdown()
    }
    @Test fun emptyStateLargeTextAndLandscape() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertNotNull(device.wait(Until.findObject(By.text("Room for your next idea.")),5000)); snap("empty-board")
            try {
                device.executeShellCommand("wm size 720x1280")
                device.executeShellCommand("wm density 320")
                device.executeShellCommand("settings put system font_scale 1.5")
                device.waitForIdle(); Thread.sleep(1000)
                click("Settings"); assertNotNull(device.wait(Until.findObject(By.text("Appearance")),3000)); snap("large-text-settings")
                click("Boards"); click("New task")
                device.findObject(UiSelector().className("android.widget.EditText").instance(0)).setText("A task on a small screen")
                hideKeyboard(); click("Create task"); snap("large-text-board")
                device.setOrientationLeft(); device.waitForIdle(); Thread.sleep(750)
                click("A task on a small screen"); snap("landscape-editor")
                click("Save changes")
            } finally {
                device.setOrientationNatural(); device.unfreezeRotation()
                device.executeShellCommand("settings put system font_scale 1.0")
                device.executeShellCommand("wm size reset"); device.executeShellCommand("wm density reset")
            }
        }
    }
}
