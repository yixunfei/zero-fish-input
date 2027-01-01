package dev.zeroinput.ime.ai

import android.content.*
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import android.view.View
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AiFileToolsPlatformTest {
    @Test fun pendingApprovalCollapsesSetupAndKeepsItsDecisionSeparateFromLongArguments() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = androidx.appcompat.view.ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput)
            val view = AiToolTaskView(context)
            val tools = AiFileTools.definitions(listOf("file1", "file2"))
            val tool = tools.single { it.name == AiFileTools.READ }
            val labels = mapOf("file1" to "file1: First.txt", "file2" to "file2: Second.txt")
            val snapshot = AiTaskSnapshot(AiToolRequest("Public task", tools), labels, "Public model")
            view.configure(listOf(tool), setOf(tool.id), labels.values.toList(), AiWorkspaceContext(), true, true, "Public model")
            var approved: Pair<String, Boolean>? = null
            view.onApprove = { token, accepted -> approved = token to accepted }
            view.event(AiToolRunEvent(AiToolRunState.APPROVAL, approval = "public-approval", tool = tool,
                call = AiToolCall("call", tool.name, """{"file":"file2","offset":12,"length":50}""")), snapshot)
            val views = descendants(view)
            assertEquals(View.GONE, views.filterIsInstance<android.widget.Button>().single { it.text == context.getString(R.string.ai_tool_pick) }.parent.let { it as View }.visibility)
            fun hasPreview(expected: String) = views.filterIsInstance<android.widget.TextView>().any { it.text.toString() == expected }
            assertTrue(hasPreview(context.getString(R.string.ai_tool_read_approval, labels.getValue("file2"), 12, 50, snapshot.model)))
            val search = tools.single { it.name == AiFileTools.SEARCH }
            val next = AiToolRunEvent(AiToolRunState.APPROVAL, approval = "search", tool = search,
                call = AiToolCall("find", search.name, """{"file":"file1","query":"Public","ignore_case":true}"""))
            view.event(next, snapshot)
            assertTrue(hasPreview(context.getString(R.string.ai_tool_search_approval, labels.getValue("file1"),
                context.getString(R.string.ai_tool_ignore_case), snapshot.model, org.json.JSONObject.quote("Public"))))
            val allow = views.filterIsInstance<android.widget.Button>().single { it.text == context.getString(R.string.ai_tool_approve) }
            assertTrue(allow.isEnabled)
            assertNull(approved)
            allow.performClick()
            assertEquals("search" to true, approved)
            approved = null
            view.event(next, AiTaskSnapshot(snapshot.request, mapOf("file2" to labels.getValue("file2")), snapshot.model))
            assertTrue(hasPreview(context.getString(R.string.ai_tool_target_missing)))
            assertFalse(allow.isEnabled)
            allow.performClick()
            assertNull(approved)
            views.filterIsInstance<android.widget.Button>().single { it.text == context.getString(R.string.ai_tool_decline) }.performClick()
            assertEquals("search" to false, approved)
            view.event(AiToolRunEvent(AiToolRunState.STOPPED))
            assertEquals(View.GONE, views.filterIsInstance<android.widget.Button>().single { it.text == context.getString(R.string.ai_tool_decline) }.parent.let { it as View }.visibility)
        }
    }
    private fun descendants(root: android.view.View): List<android.view.View> = listOf(root) + if (root is android.view.ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
    @Test fun taskComposerRemainsVisibleWithLongDraftInBothThemesAndSmallLandscape() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val frames = mutableListOf<Pair<String, android.graphics.Bitmap>>()
        try {
            instrumentation.runOnMainSync {
                for (night in listOf(false, true)) for (landscape in listOf(false, true)) {
                    val config = android.content.res.Configuration(instrumentation.targetContext.resources.configuration).apply {
                        fontScale = 2f
                        uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
                    }
                    val context = androidx.appcompat.view.ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.Theme_ZeroInput)
                    val view = AiToolTaskView(context)
                    view.configure(AiFileTools.definitions(listOf("file1")), setOf("files/read"), listOf("file1: Public.txt"),
                        AiWorkspaceContext(), false, false, "Public fixture model")
                    view.findViewById<EditText>(R.id.ai_tool_prompt).setText("Public task draft\n".repeat(8))
                    val width = ((if (landscape) 600 else 360) * context.resources.displayMetrics.density).toInt()
                    val height = ((if (landscape) 320 else 720) * context.resources.displayMetrics.density).toInt()
                    view.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                    val start = view.findViewById<android.view.View>(R.id.ai_tool_start)
                    val rect = android.graphics.Rect(); assertTrue(start.getGlobalVisibleRect(rect)); assertTrue(rect.bottom <= height)
                    assertTrue(rect.height() == start.height)
                    if (InstrumentationRegistry.getArguments().getString("toolVisuals") == "true") {
                        val image = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
                        val color = android.util.TypedValue(); context.theme.resolveAttribute(android.R.attr.colorBackground, color, true)
                        val canvas = android.graphics.Canvas(image); canvas.drawColor(color.data); view.draw(canvas)
                        frames += "tool-$night-$landscape.png" to image
                    }
                }
            }
            if (frames.isNotEmpty()) {
                val directory = File(instrumentation.targetContext.cacheDir, "ai-tool-public-layout").apply { mkdirs() }
                frames.forEach { (name, bitmap) -> File(directory, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            }
        } finally { frames.forEach { it.second.recycle() } }
    }

    @Test fun invalidSearchArgumentsNeverOpenTheDocumentAndHaveADistinctFailure() = fixture { provider, resolver ->
        val query = "🙂".repeat(129)
        provider.file.writeText(query)
        val direct = Executor { it.run() }
        val executor = AiFileToolExecutor(resolver, mapOf("file1" to URI), direct, direct)
        val results = mutableListOf<AiToolResult>()
        fun search(text: String): AiToolResult {
            val args = """{"file":"file1","query":"$text","ignore_case":false}"""
            executor.execute(AiToolCall("call", AiFileTools.SEARCH, args), { true }, results::add)
            return results.last()
        }
        val invalid = search(" ")
        assertEquals(AiToolResultStatus.FAILED, invalid.status)
        assertEquals(0, provider.opens)
        val found = search(query)
        assertEquals(AiToolResultStatus.SUCCESS, found.status)
        assertTrue(found.content.contains(query))
        assertEquals(1, provider.opens)
        provider.failOpen = true
        val unreadable = search(query)
        assertEquals(AiToolResultStatus.FAILED, unreadable.status)
        assertNotEquals(invalid.content, unreadable.content)
        assertEquals(2, provider.opens)
    }

    @Test fun selectedFileReadSearchAndRevocationUseOnlyTheBoundedFixture() = fixture { provider, resolver ->
        provider.file.writeText("Public first line\nPublic second line")
        val work = ArrayDeque<Runnable>(); val results = mutableListOf<AiToolResult>()
        val executor = AiFileToolExecutor(resolver, mapOf("file1" to URI), Executor { work.add(it) }, Executor { it.run() })
        executor.execute(AiToolCall("read", AiFileTools.READ, """{"file":"file1","offset":0,"length":6}"""), { true }, results::add)
        assertEquals(0, provider.opens); work.removeFirst().run()
        assertTrue(results.single().content.endsWith("Public"))
        executor.execute(AiToolCall("search", AiFileTools.SEARCH, """{"file":"file1","query":"second","ignore_case":false}"""), { true }, results::add)
        work.removeFirst().run(); assertTrue(results.last().content.contains("second line"))
        val before = provider.opens
        executor.execute(AiToolCall("cancel", AiFileTools.READ, """{"file":"file1","offset":0,"length":6}"""), { true }, results::add).cancel()
        work.removeFirst().run(); assertEquals(before, provider.opens); assertEquals(2, results.size)
        provider.file.writeBytes(ByteArray(65_537) { 65 })
        executor.execute(AiToolCall("big", AiFileTools.READ, """{"file":"file1","offset":0,"length":6}"""), { true }, results::add)
        work.removeFirst().run(); assertEquals(AiToolResultStatus.FAILED, results.last().status)
    }
    @Test fun saveAsRequiresConfirmationAndRejectsNonemptyDestinationsWithoutTruncatingThem() = fixture { provider, resolver ->
        val work = ArrayDeque<Runnable>(); val results = mutableListOf<AiToolResult>()
        var selected: ((Uri?) -> Unit)? = null
        val executor = AiSaveAsToolExecutor(resolver, Executor { work.add(it) }, Executor { it.run() }, { output, completed ->
            assertEquals("Public.txt", output.name); selected = completed; AutoCloseable {}
        })
        val call = AiToolCall("save", AiFileTools.SAVE, """{"name":"Public.txt","content":"Public output"}""")
        executor.execute(call, { true }, results::add)
        assertEquals(0, provider.opens); assertTrue(work.isEmpty())
        selected!!(URI); selected!!(URI)
        assertEquals(1, work.size); work.removeFirst().run()
        assertEquals("Public output", provider.file.readText()); assertEquals(AiToolResultStatus.SUCCESS, results.single().status)
        val cancelled = executor.execute(call, { true }, results::add)
        cancelled.cancel(); selected!!(URI); assertTrue(work.isEmpty())
        executor.execute(call, { true }, results::add); selected!!(URI); work.removeFirst().run()
        assertEquals(AiToolResultStatus.FAILED, results.last().status); assertEquals(1, provider.opens)
        executor.execute(call, { true }, results::add); selected!!(OTHER_URI); work.removeFirst().run()
        assertEquals(AiToolResultStatus.FAILED, results.last().status); assertEquals(2, provider.opens)
        assertEquals("Public output", provider.file.readText())
        provider.failOpen = true
        val another = AiSaveAsToolExecutor(resolver, Executor { work.add(it) }, Executor { it.run() }, { _, completed ->
            selected = completed; AutoCloseable {}
        })
        another.execute(call, { true }, results::add); selected!!(OTHER_URI); work.removeFirst().run()
        assertEquals(AiToolResultStatus.FAILED, results.last().status); assertTrue(work.isEmpty()); assertEquals(3, provider.opens)
    }
    @Test fun boundedDestinationIsRejectedBeforeTheApprovedWriteIsDispatched() = fixture { provider, resolver ->
        var dispatches = 0
        for (bound in listOf(0L, 1L)) {
            provider.declaredLength = bound
            val result = AiNewDocumentWriter.write(resolver, URI, byteArrayOf(1, 2), android.os.CancellationSignal(), { true }) {
                dispatches++
                true
            }
            assertEquals(AiNewDocumentWriter.Result.FAILED, result)
            assertEquals(0L, provider.file.length())
        }
        assertEquals(0, dispatches)
    }

    @Test fun privateTaskEntryDropsIncomingDataAndClearsDraftOnFinish() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, AiToolTaskActivity::class.java)
            .putExtra(Intent.EXTRA_TEXT, "Untrusted public fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AiToolTaskActivity
        lateinit var prompt: EditText
        val destroyed = java.util.concurrent.CountDownLatch(1)
        val lifecycle = androidx.test.runner.lifecycle.ActivityLifecycleCallback { owner, stage ->
            if (owner === activity && stage == androidx.test.runner.lifecycle.Stage.DESTROYED) destroyed.countDown()
        }
        val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        try {
            instrumentation.runOnMainSync {
                monitor.addLifecycleCallback(lifecycle)
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertNull(activity.intent.getStringExtra(Intent.EXTRA_TEXT))
                assertFalse(activity.packageManager.getActivityInfo(activity.componentName, 0).exported)
                prompt = activity.findViewById(R.id.ai_tool_prompt); prompt.setText("Public task draft")
                activity.finish()
            }
            assertTrue("Task Activity must finish", destroyed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.runOnMainSync { assertEquals("", prompt.text.toString()) }
        } finally { instrumentation.runOnMainSync { monitor.removeLifecycleCallback(lifecycle); activity.finish() } }
    }
    private fun fixture(test: (Provider, ContentResolver) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("ai-tool-public-fixture", ".txt", context.cacheDir)
        try { val provider = Provider(file); test(provider, ContentResolver.wrap(provider)) } finally { file.delete() }
    }
    private class Provider(val file: File) : ContentProvider() {
        var opens = 0; var failOpen = false
        var declaredLength = AssetFileDescriptor.UNKNOWN_LENGTH
        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            opens++; check(uri == URI || uri == OTHER_URI); if (failOpen) throw SecurityException("Fixture denied")
            val flags = when (mode) {
                "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                "rw" -> ParcelFileDescriptor.MODE_READ_WRITE
                else -> error("Unexpected fixture access mode")
            }
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, flags), 0, declaredLength)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    private companion object {
        val URI = Uri.parse("content://tool-fixture/public")
        val OTHER_URI = Uri.parse("content://tool-fixture/other")
    }
}
