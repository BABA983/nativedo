package io.github.baba983.nativedo.harness

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPausedLooper
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLoader
import org.telegram.messenger.ImageLoader
import org.telegram.messenger.ILocationServiceProvider
import org.telegram.messenger.LocaleController
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.PhotoViewer
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.app.NativeDoApplication
import io.github.baba983.nativedo.harness.shadows.ShadowConnectionsManager
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteDatabase
import java.io.File
import java.io.FileOutputStream

/**
 * Runs the stock upstream UI on the JVM: Robolectric supplies the Android runtime (real
 * resources, real Canvas/Skia through `@GraphicsMode(NATIVE)`), the generated shadows in
 * `shadows/` supply the natives that live in `libtmessages.49.so`.
 *
 * Two entry points, because there are two levels worth rendering:
 *  * [bootApp] builds the real [NativeDoActivity], so a screenshot shows the screen the app
 *    ships (ActionBar, drawer host, the fragment the shell presents);
 *  * [bootViews] skips the shell and hands a bare view tree to [attach]/[render], for the
 *    cell-level tests that do not need a fragment.
 *
 * Nothing here touches an upstream file: the environment is built from public statics, the way
 * `ThemePreviewActivity` builds a local message for its preview list.
 *
 * Simulated time moves only where a test can see it: [idleClock] by what it is given, [await] by
 * one frame per look, [idle] not at all. Robolectric's default, a clock that jumps 15 ms with
 * every posted frame, let one drain run a glass screen's permanent frame clock for seconds: notes
 * had come and gone and two overlapping animations had both ended before a test could look.
 *
 * It is a JUnit rule so that a failing test is cleaned up after like a passing one.
 */
internal class UpstreamUiHarness : org.junit.rules.ExternalResource() {

    lateinit var activity: Activity
    /** The activity's content view: gives the cells a window and a real width. */
    lateinit var root: FrameLayout
    /** The wrap-content wrapper that is measured and drawn. */
    lateinit var content: FrameLayout

    /** Pixel 6 sized, at the density Robolectric reports for that device. */
    val width: Int get() = context.resources.displayMetrics.widthPixels
    val height: Int get() = context.resources.displayMetrics.heightPixels

    val context: Context get() = RuntimeEnvironment.getApplication()

    /** The shell the app ships, driven through Robolectric's activity lifecycle. */
    fun bootApp(): NativeDoActivity = bootApp(null)

    /**
     * The shell booted with [intent] as its launch intent, for a cold-start deep-link test; a null
     * [intent] is the plain launch [bootApp] does.
     */
    fun bootApp(intent: android.content.Intent?): NativeDoActivity {
        prepareUpstream()
        resetImageLoader()
        resetPhotoViewer()
        resetReadMarks()
        val controller = if (intent == null) {
            Robolectric.buildActivity(NativeDoActivity::class.java)
        } else {
            Robolectric.buildActivity(NativeDoActivity::class.java, intent)
        }
        controller.setup()
        // 13.2.1's page host creates the tab shell's views after Robolectric's visible() pass,
        // so the views added later never receive the simulated attach. Ask again now that the
        // tree is complete: an unattached tree loses View clicks (they are posted until attach)
        // and reports window coordinates relative to the wrong root.
        controller.visible()
        val app = controller.get()
        activity = app
        idle()
        // 13.2.1's shell finishes its first layout on delayed passes: the tab strip and the page
        // host are added after the window's first frame, and until that lands the strip is not
        // attached (its clicks queue until attach) and reports window coordinates from the wrong
        // root. Let the simulated clock reach those passes before a test drives the shell.
        idleClock(300)
        reportBootRequests()
        resetSideEffectCounters()
        return app
    }

    /** A bare activity with an empty wrapper, for tests that build the view themselves. */
    fun bootViews() {
        prepareUpstream()
        resetImageLoader()
        resetPhotoViewer()
        resetReadMarks()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        root = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
        content = FrameLayout(activity).apply { setBackgroundColor(Color.WHITE) }
        root.addView(content)
        activity.setContentView(root)
        idle()
        reportBootRequests()
        resetSideEffectCounters()

        LocaleController.getInstance()
        Theme.createCommonResources(context)
        Theme.createDialogsResources(context)
        Theme.createChatResources(context, false)
        Theme.createCommonMessageResources()
        idle()
    }

    /**
     * This module's own per-process state, dropped the way upstream's is: a mark is a topic a
     * previous test read, and it would clear the badge of a topic this test has not opened.
     */
    private fun resetReadMarks() {
        io.github.baba983.nativedo.feature.topic.data.TopicReadMarks.clear()
    }

    private fun prepareUpstream() {
        booted = true
        catchUncaught()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        resetTheme()
        // Robolectric instantiates upstream's ApplicationLoader (the manifest's application),
        // so applicationContext / applicationLoaderInstance are already the real ones. Only the
        // GMS-backed location provider is replaced: there is no Play Services on a bare JVM.
        ApplicationLoader.applicationLoaderInstance = object : NativeDoApplication() {
            override fun onCreateLocationServiceProvider(): ILocationServiceProvider = NoopLocationProvider
        }
        val metrics = context.resources.displayMetrics
        AndroidUtilities.density = metrics.density
        AndroidUtilities.displayMetrics = metrics
        AndroidUtilities.displaySize.set(metrics.widthPixels, metrics.heightPixels)
        warmUpNativeGraphics()
        if (System.getenv("CI") == "true") startThreadDumper()
    }

    /**
     * A native abort leaves no Java stack in Gradle's output, and the JVM's crash handler can sit
     * for minutes before the process dies. Keep a recent dump of every thread beside the test
     * results so the thread that reached native code is still named when the worker disappears.
     *
     * <p>One second between dumps: the file is overwritten in place, so this is about how much CPU
     * the dump costs, not log size. At 50 ms it rewrote every thread's stack twenty times a second
     * for no extra evidence - the thread that aborts is long-lived (a decoder, a worker), so a
     * snapshot at most a second old still names it.</p>
     */
    private fun startThreadDumper() {
        if (!threadDumperStarted.compareAndSet(false, true)) return
        val file = repoFile(
            "apps/android/nativedo/build/test-results/thread-dump-${android.os.Process.myPid()}.txt",
        )
        val dump = {
            runCatching {
                val text = Thread.getAllStackTraces().entries.joinToString("\n\n") { (thread, stack) ->
                    "\"${thread.name}\" id=${thread.id} state=${thread.state}\n" +
                        stack.joinToString("\n") { "    at $it" }
                }
                file.parentFile?.mkdirs()
                file.writeText(text)
            }
        }
        Runtime.getRuntime().addShutdownHook(Thread({ dump() }, "nativedo-thread-dump-final"))
        Thread {
            while (true) {
                dump()
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000_000L)
            }
        }.apply {
            isDaemon = true
            name = "nativedo-thread-dump"
            start()
        }
    }

    /**
     * Upstream answers an exception no thread caught by ending the process, which took the rest of
     * the suite with it and named nothing. The test that caused it fails with it instead.
     */
    private fun catchUncaught() {
        org.telegram.messenger.BuildVars.LOGS_ENABLED // its class installs upstream's handler
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            println("harness: uncaught on ${thread.name}")
            error.printStackTrace()
            uncaught.compareAndSet(null, error)
        }
    }

    private fun failOnUncaught() {
        uncaught.getAndSet(null)?.let { throw AssertionError("nothing caught: $it", it) }
    }

    /**
     * The theme is a static of the sandbox, which the tests of a class share: one that failed half
     * way through a switch left the next test in the other theme, mid-switch.
     */
    private fun resetTheme() {
        org.telegram.ui.DialogsActivity.switchingTheme = false
        val light = Theme.getTheme("Blue") ?: return
        if (Theme.getCurrentTheme() !== light) Theme.applyTheme(light, false, false)
    }

    /**
     * Robolectric's native graphics runtime resolves the `java.nio.*Buffer` classes it needs
     * lazily, on whichever thread first reaches native code. An animation's decoder thread can be
     * that thread, and a frame that runs after its test's sandbox is gone cannot resolve them:
     * the runtime logs "Class not found: java/nio/DoubleBuffer" and aborts the JVM (SIGABRT, exit
     * 134). Touch native graphics here, on the test thread and inside a live sandbox, so the
     * runtime's class cache is resolved before any background thread can be first.
     */
    private fun warmUpNativeGraphics() {
        runCatching {
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.BLACK)
            // `Bitmap.createBitmap` and `Canvas` never resolve the NIO buffer classes. The first
            // `copyPixelsFromBuffer` does, inside `GetBufferElementSizeShift`, and that is the
            // lookup that fails after a sandbox is gone (`Class not found: java/nio/DoubleBuffer`,
            // then abort). Resolve all four buffer classes here, on the test thread, while the
            // sandbox is alive.
            bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.allocateDirect(4))
            bitmap.recycle()
        }
    }

    /**
     * What upstream's singletons ask for while the environment boots (no account exists yet).
     * Recorded before the counters are reset, so it is reported without failing the test: a
     * request here cannot leave the app, because tgnet is never initialised.
     */
    private fun reportBootRequests() {
        println(
            "harness: requests during boot = ${ShadowConnectionsManager.REQUEST_ATTEMPTS} " +
                "last=${ShadowConnectionsManager.LAST_REQUEST_CLASS}",
        )
    }

    private fun resetSideEffectCounters() {
        ShadowConnectionsManager.resetCounters()
        ShadowSQLiteDatabase.resetCounters()
    }

    /**
     * Upstream's image singletons live in the sandbox, which Robolectric shares between test classes
     * that use the same configuration. The singleton holds both the decoded images and the
     * directories it reads files from — and those directories belong to the app data dir of the test
     * that created it, so a later test would look for its files in an earlier test's directory.
     * Dropping the instance at boot rebuilds both from the app this test runs in.
     */
    private fun resetImageLoader() {
        runCatching {
            val field = ImageLoader::class.java.getDeclaredField("Instance").apply { isAccessible = true }
            field.set(null, null)
        }
        runCatching { ImageLoader.getInstance().clearMemory() }
    }

    /**
     * Upstream's full screen viewer is a singleton too, and one test's open viewer is the next
     * test's refusal: `PhotoViewer.openPhoto` answers false while a viewer is already visible.
     * Dropping the instance gives every test the viewer it would have on a first open.
     */
    private fun resetPhotoViewer() {
        for (name in listOf("Instance", "PipInstance", "Instance2")) {
            runCatching {
                val field = PhotoViewer::class.java.getDeclaredField(name).apply { isAccessible = true }
                field.set(null, null)
            }
        }
    }

    /** Presents [fragment] and lets it arrive, the state in which a reader first acts on it. */
    fun present(fragment: BaseFragment) {
        (activity as NativeDoActivity).present(fragment)
        idle()
        settleTransition()
    }

    /**
     * Runs the frames of a screen that is still sliding in or out. Upstream ignores Back and a
     * second push until it has landed, and a reader's tap comes after it, so [present] and [await]
     * end here. A test about the transition itself presents through the activity.
     */
    private fun settleTransition() {
        val layout = shellLayout() ?: return
        var frames = 0
        while (layout.isTransitionAnimationInProgress && frames++ < 120) frame()
    }

    /**
     * Runs the frames in which a list takes its new rows and moves them into place. Until they are
     * over a changed row is there twice, or answers to no position at all, and whether a test saw
     * that depended on which of two answers the site gave last.
     */
    private fun settleLists() {
        frame() // a list with a fixed size takes its new rows on the next frame
        var frames = 0
        while (lists().any { it.hasPendingAdapterUpdates() || it.isAnimating } && frames++ < 60) frame()
    }

    /** The lists on screen; a hidden one is never laid out, so its updates stay pending for good. */
    private fun lists(): List<androidx.recyclerview.widget.RecyclerView> {
        if (!::activity.isInitialized) return emptyList()
        fun under(view: View?): List<androidx.recyclerview.widget.RecyclerView> = when {
            view == null || view.visibility != View.VISIBLE -> emptyList()
            view is androidx.recyclerview.widget.RecyclerView -> listOf(view)
            view is ViewGroup -> (0 until view.childCount).flatMap { under(view.getChildAt(it)) }
            else -> emptyList()
        }
        return under(activity.findViewById(android.R.id.content))
    }

    private fun shellLayout(): org.telegram.ui.ActionBar.ActionBarLayout? {
        val shell = (if (::activity.isInitialized) activity else null) as? NativeDoActivity ?: return null
        val field = NativeDoActivity::class.java.getDeclaredField("actionBarLayout").apply { isAccessible = true }
        return field.get(shell) as? org.telegram.ui.ActionBar.ActionBarLayout
    }

    /**
     * The fragment the shell is presenting on top. The tab host counts through to the page it is
     * showing: that is the screen the reader is actually looking at when no fragment is pushed.
     */
    fun visibleFragment(): BaseFragment? {
        val top = topFragment()
        return (top as? org.telegram.ui.ViewPagerActivity)?.currentVisibleFragment ?: top
    }

    fun visibleFragmentName(): String? = visibleFragment()?.javaClass?.simpleName

    /** The fragment on top of the shell's stack, tab host included. */
    fun topFragment(): BaseFragment? = fragmentStack().lastOrNull()

    fun fragmentStack(): List<BaseFragment> = shellLayout()!!.fragmentStack.toList()

    /**
     * Runs what is due on the main looper now, without moving the clock: the next frame of an
     * animation is not due until [idleClock] or [await] reaches it, and as on a device a view that
     * asked for a layout holds ordinary messages back until that frame. [maxTasks] ends the drain when
     * a runnable keeps posting itself with no delay.
     */
    fun idle(maxTasks: Int = 1_000) {
        val shadow = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
        var ran = 0
        while (ran < maxTasks && !shadow.isIdle()) {
            shadow.runOneTask()
            ran++
        }
        if (ran >= maxTasks && !budgetReported) {
            budgetReported = true
            println("harness: idle stopped at the $maxTasks task budget")
        }
    }

    /**
     * Runs the main looper with the clock moving, in slices, so a delayed callback (upstream moves
     * its composer to the send state 200 ms after a send) and every frame on the way are reached.
     */
    fun idleClock(millis: Long, slice: Long = 20) {
        var elapsed = 0L
        while (elapsed < millis) {
            idle()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(slice))
            elapsed += slice
        }
        idle()
    }

    /** Steps [count] frames, for looking at an animation on its way. */
    fun frame(count: Int = 1) = repeat(count) { idleClock(FRAME_MS, slice = FRAME_MS) }

    /** Waits until the workers upstream owns (`ImageLoader`, `FileLoader`) have run what is due. */
    fun idleUpstreamQueues() {
        for (queue in upstreamQueues()) {
            idleQueue(queue)
        }
    }

    private fun idleQueue(queue: Any) {
        // Not every worker is looper-backed: a DispatchQueuePriority runs on a plain thread
        // pool, which Robolectric does not pause and which therefore needs no draining here.
        // 13.2.1 moved ImageLoader's queues to DispatchQueue2, which exposes the handler as
        // getHandlerSync() and only once its thread is up; the older DispatchQueue answered
        // getHandler() directly.
        val direct = runCatching {
            queue.javaClass.getMethod("getHandler").invoke(queue) as? Handler
        }.getOrNull()
        val handler = direct ?: runCatching {
            val ready = queue.javaClass.getMethod("isReady").invoke(queue) as? Boolean ?: false
            if (ready) queue.javaClass.getMethod("getHandlerSync").invoke(queue) as? Handler else null
        }.getOrNull() ?: return
        val looper = handler.looper ?: return
        // Only what is due. The worker's own thread runs its queue too, so stepping it with
        // runOneTask raced it: when the thread took the due task first, runOneTask took the next
        // delayed one instead and set the clock everyone shares to that task's time, up to
        // minutes ahead.
        (shadowOf(looper) as ShadowPausedLooper).idle()
    }

    /**
     * Gives every upstream worker its turn while this test's sandbox is still alive.
     *
     * <p>Robolectric pauses loopers, so a task left in one of them is harmless until the runner
     * resets the sandbox; then it can run with a closed class loader. The plain pools are worse:
     * `ImageLoader.cacheOutQueue` (a `DispatchQueuePriority`) and `AnimatedFileDrawable.executor`
     * are ordinary threads that keep running while the test finishes. A native class lookup from
     * either after teardown aborts the JVM (`Class not found: java/nio/ShortBuffer`, exit 134).
     * Run the queued work and wait out the active work before the test returns.</p>
     */
    fun quiesceUpstreamThreads() {
        idleUpstreamQueues()
        awaitPoolIdle(ImageLoader.getInstance(), "cacheOutQueue")
        awaitAnimationExecutorIdle()
    }

    private fun awaitPoolIdle(owner: Any, field: String) {
        val queue = runCatching {
            owner.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(owner)
        }.getOrNull() ?: return
        val pool = runCatching {
            queue.javaClass.getDeclaredField("threadPoolExecutor").apply { isAccessible = true }
                .get(queue) as? java.util.concurrent.ThreadPoolExecutor
        }.getOrNull() ?: return
        val deadline = System.nanoTime() + 2_000_000_000L
        while ((pool.activeCount > 0 || !pool.queue.isEmpty()) && System.nanoTime() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
        }
    }

    private fun awaitAnimationExecutorIdle() {
        val executor = runCatching {
            org.telegram.ui.Components.AnimatedFileDrawable::class.java
                .getDeclaredField("executor").apply { isAccessible = true }
                .get(null) as? java.util.concurrent.ScheduledThreadPoolExecutor
        }.getOrNull() ?: return
        executor.queue.clear()
        val deadline = System.nanoTime() + 2_000_000_000L
        while (executor.activeCount > 0 && System.nanoTime() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
        }
    }

    /**
     * Upstream's workers, by the name of the field that holds them. They are private, so the
     * harness reaches them the way it reaches the shell's own internals: by reflection, in test
     * code only.
     */
    private fun upstreamQueues(): List<Any> {
        val queues = mutableListOf<Any>()
        val imageLoader = ImageLoader.getInstance()
        for (name in listOf("cacheOutQueue", "cacheThumbOutQueue", "thumbGeneratingQueue", "imageLoadQueue")) {
            val field = imageLoader.javaClass.getDeclaredField(name).apply { isAccessible = true }
            queues += field.get(imageLoader)!!
        }
        queues += FileLoader.getInstance(0).fileLoaderQueue
        return queues
    }

    private var budgetReported = false
    private var booted = false
    private val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable>()

    /** After the test's own @After, and whether or not the test passed. */
    override fun after() {
        if (!booted) return
        quiesceUpstreamThreads()
        resetNotificationCenters()
        resetAnimationHandlers()
        // A note still up would be the first thing the next test's awaitNote() finds.
        org.telegram.ui.Components.Bulletin::class.java.getDeclaredField("visibleBulletin")
            .apply { isAccessible = true }.set(null, null)
        failOnUncaught()
    }

    /**
     * An animation handler asks for a frame only when its first animation joins, and one per thread
     * outlives the test: an animation the last test left running kept every later one from starting,
     * so a panel that rides a spring never appeared.
     */
    private fun resetAnimationHandlers() {
        for (name in listOf("android.animation", "androidx.dynamicanimation.animation")) {
            val handlers = Class.forName("$name.AnimationHandler").getDeclaredField("sAnimatorHandler")
            (handlers.apply { isAccessible = true }.get(null) as ThreadLocal<*>).remove()
        }
    }

    /**
     * Upstream's notification centres hold posts back while a screen is sliding, and they outlive
     * the test: one that ended mid-slide left the next with a centre that delivers nothing. The
     * slides are ended rather than the centres replaced, because upstream's other singletons
     * (`DownloadController`) registered with these instances once and would hear nothing from new
     * ones.
     */
    private fun resetNotificationCenters() {
        val type = org.telegram.messenger.NotificationCenter::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        val accounts = field("Instance").get(null) as Array<*>
        for (center in listOf(field("globalInstance").get(null), *accounts).filterNotNull()) {
            (field("delayedPosts").get(center) as MutableList<*>).clear()
            (field("delayedRunnables").get(center) as MutableList<*>).clear()
            val sliding = field("allowedNotifications").get(center) as android.util.SparseArray<*>
            while (sliding.size() > 0) {
                (center as org.telegram.messenger.NotificationCenter).onAnimationFinish(sliding.keyAt(0))
            }
        }
    }

    /**
     * Waits for work that finishes off the main thread (the API client runs on OkHttp's pool)
     * while draining the main looper, which is where the callbacks land.
     *
     * <p>Each look is one frame of simulated time, so a wait ages the screen by about what the
     * reader would have waited, and an answer that is already there costs none. It ends on a
     * screen that has arrived and is laid out, which is what a reader acts on; a running animation
     * other than the screen's own arrival is not waited for.</p>
     */
    fun await(what: String, iterations: Int = 4_000, condition: () -> Boolean) {
        repeat(iterations) { iteration ->
            idle()
            idleUpstreamQueues()
            failOnUncaught()
            if (condition()) {
                idle()
                settleTransition()
                settleLists()
                layoutApp()
                return
            }
            // A device lays the screen out while it waits. 13.2.1 adds the page host and a
            // presented screen's list on those passes, so without one a screen that was just
            // presented never binds a row, however long the wait.
            if (iteration % 4 == 3) layoutApp()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(FRAME_MS))
            // Real time, not simulated: the fetch finishes on OkHttp's own thread, and the
            // sandbox shadows Thread.sleep onto Robolectric's paused clock, which would never
            // elapse here. LockSupport lives in java.base and is not instrumented.
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
        }
        throw AssertionError("timed out waiting for $what")
    }

    fun attach(view: View, params: ViewGroup.LayoutParams) {
        content.addView(view, params)
        idle()
        // Lay out once so the parent has a real width: upstream cells size their text against
        // getParentWidth(), and binding a cell before that wraps the text at width 0.
        layoutRoot()
    }

    /** Lays the wrapper out at its full width; called again before drawing. */
    fun layoutRoot() {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        content.measure(widthSpec, heightSpec)
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        idle()
    }

    /** Lays the harness root out at [width] and writes what it drew to a PNG. */
    fun render(name: String): File = renderView(content, name)

    /** Lays the activity's content out and writes what it drew to a PNG. */
    fun renderApp(name: String): File {
        val contentView = activity.findViewById<ViewGroup>(android.R.id.content)
        return renderView(contentView, name)
    }

    /**
     * The same draw, running at most [maxTasks] tasks first: with 0, the tree exactly as it stands.
     */
    fun renderAppFrame(name: String, maxTasks: Int = 6): File {
        val contentView = activity.findViewById<ViewGroup>(android.R.id.content)
        return renderView(contentView, name, maxTasks)
    }

    /**
     * Lays the activity's content out without drawing it. A list that was handed a new adapter only
     * binds its rows during a layout pass, so waiting for a row to change means laying it out.
     */
    fun layoutApp() {
        if (!::activity.isInitialized) return
        val contentView = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        fun pass() {
            contentView.measure(widthSpec, heightSpec)
            contentView.layout(0, 0, contentView.measuredWidth, contentView.measuredHeight)
        }
        pass()
        idle()
        // What ran may have handed a list new rows, which it answers no question about until it is
        // laid out again. A list of a fixed size waits for a frame instead of asking for a layout.
        lists().filter { it.hasPendingAdapterUpdates() }.forEach { it.requestLayout() }
        if (contentView.isLayoutRequested) pass()
    }

    /**
     * Lays the activity's content out and draws it into a throwaway bitmap: a row's own draw pass is
     * where this client hands its avatar over, so waiting for one means drawing.
     */
    fun drawApp() {
        val contentView = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        layoutApp()
        val bitmap = Bitmap.createBitmap(
            contentView.measuredWidth.coerceAtLeast(1),
            contentView.measuredHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        try {
            contentView.draw(Canvas(bitmap))
        } finally {
            bitmap.recycle()
        }
        // The draw itself, or an answer that came meanwhile, may have changed rows: see layoutApp.
        layoutApp()
    }

    /**
     * Draws the whole page the way the window manager composites it: the activity's own decor, then
     * every popup window at the offset the window manager placed it at.
     *
     * <p>A menu is its own window: a capture of the content view alone misses the menu, and a
     * capture of the popup alone misses the page it dims and the post it leaves lit. Only the two
     * composited show whether the menu is aligned, dimmed and anchored the way it is on a device.</p>
     */
    fun renderComposite(relativePath: String): File {
        val decor = activity.window.decorView
        val w = width
        val h = height
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            measureAndLayout(decor, w, h)
            decor.draw(canvas)
            val windowManager = org.robolectric.shadow.api.Shadow.extract(activity.windowManager)
                as org.robolectric.shadows.ShadowWindowManagerImpl
            for (view in windowManager.views) {
                if (view === decor) continue
                if (view.visibility != View.VISIBLE) continue
                val params = view.layoutParams as? android.view.WindowManager.LayoutParams
                // A window's size is what its params ask for: a fixed width (a dialog's own
                // getDialogWidth), the display (MATCH_PARENT), or its content (WRAP_CONTENT, a
                // popup - never stretched to the display, or its rail drifts off its list).
                fun spec(size: Int?, display: Int) = when {
                    size == null || size == android.view.ViewGroup.LayoutParams.WRAP_CONTENT ->
                        View.MeasureSpec.makeMeasureSpec(display, View.MeasureSpec.AT_MOST)
                    size == android.view.ViewGroup.LayoutParams.MATCH_PARENT ->
                        View.MeasureSpec.makeMeasureSpec(display, View.MeasureSpec.EXACTLY)
                    else -> View.MeasureSpec.makeMeasureSpec(minOf(size, display), View.MeasureSpec.EXACTLY)
                }
                repeat(2) {
                    view.measure(spec(params?.width, w), spec(params?.height, h))
                    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                    idle()
                }
                // The window manager's own placement: the params' gravity applied in the display,
                // with x/y as offsets from that edge (or from the centre). A window that names no
                // gravity - every dialog - is centred, which is where a device shows it.
                val gravity = params?.gravity?.takeIf { it != 0 } ?: android.view.Gravity.CENTER
                val frame = android.graphics.Rect()
                android.view.Gravity.apply(gravity, view.measuredWidth, view.measuredHeight,
                    android.graphics.Rect(0, 0, w, h), params?.x ?: 0, params?.y ?: 0, frame,
                    view.layoutDirection)
                if (params != null && params.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                    canvas.drawColor(android.graphics.Color.argb((params.dimAmount * 255).toInt(), 0, 0, 0))
                }
                val dx = frame.left
                val dy = frame.top
                canvas.save()
                canvas.translate(dx.toFloat(), dy.toFloat())
                view.draw(canvas)
                canvas.restore()
            }
            val out = repoFile(relativePath)
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("harness: wrote $out (${out.length()} bytes)")
            return out
        } finally {
            bitmap.recycle()
        }
    }

    private fun measureAndLayout(view: View, w: Int, h: Int) {
        repeat(2) {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            idle()
        }
    }

    private fun renderView(view: View, name: String, maxTasks: Int = 1_000): File {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        // Two passes: binding a cell attaches its rich layout, which asks for another measure, and
        // a single pass would draw a bubble measured before the layout existed (clipped bottom).
        repeat(2) {
            view.measure(widthSpec, heightSpec)
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            idle(maxTasks)
        }

        val bitmap = Bitmap.createBitmap(
            view.measuredWidth.coerceAtLeast(1),
            view.measuredHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        try {
            view.draw(Canvas(bitmap))

            val out = File(artifactsDir(), "$name.png")
            out.parentFile?.mkdirs()
            cropToContent(bitmap).let { cropped ->
                try {
                    FileOutputStream(out).use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    if (cropped !== bitmap) cropped.recycle()
                }
            }
            println("harness: wrote $out (${out.length()} bytes)")
            return out
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The stock cell measures to the whole chat viewport (that is what `setFullyDraw` does), so
     * the drawn content sits at the top of a mostly empty bitmap. Trim the empty rows.
     */
    private fun cropToContent(bitmap: Bitmap): Bitmap {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var lastContentRow = -1
        for (row in bitmap.height - 1 downTo 0) {
            val start = row * bitmap.width
            for (column in 0 until bitmap.width) {
                if (pixels[start + column] != Color.WHITE) {
                    lastContentRow = row
                    break
                }
            }
            if (lastContentRow >= 0) break
        }
        if (lastContentRow <= 0) return bitmap
        val croppedHeight = (lastContentRow + 8).coerceAtMost(bitmap.height)
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, croppedHeight)
    }

    fun fixture(name: String): String = repoFile("fixtures/discourse/$name").readText()

    /**
     * What the stock code touched outside the cells. tgnet must never initialise, no Telegram
     * database may be opened, and nothing may reach the tgnet native layer: this client speaks to
     * linux.do over HTTPS, and every one of those three would be a Telegram-only path.
     *
     * <p>These are read without waiting on purpose. Robolectric simulates both clocks, so a wait
     * for the storage queue would either spin or block forever; what makes the database check
     * meaningful is [NativeDoHooksTest], which calls the same open with the hook off and shows it
     * reaching SQLite.</p>
     */
    fun assertNoTelegramSideEffects() {
        quiesceUpstreamThreads()
        println(
            "harness: request_attempts=${ShadowConnectionsManager.REQUEST_ATTEMPTS} " +
                "native_sendRequest=${ShadowConnectionsManager.SEND_REQUEST_CALLS} " +
                "native_init=${ShadowConnectionsManager.NATIVE_INIT_CALLS} " +
                "sqlite_opendb=${ShadowSQLiteDatabase.OPEN_DB_CALLS}",
        )
        ShadowConnectionsManager.LAST_REQUEST_CLASS?.let {
            println("harness: last request = $it")
        }
        expectZero("tgnet initialisations", ShadowConnectionsManager.NATIVE_INIT_CALLS)
        expectZero("Telegram database opens", ShadowSQLiteDatabase.OPEN_DB_CALLS)
        expectZero("calls reaching the tgnet native layer", ShadowConnectionsManager.SEND_REQUEST_CALLS)
    }

    private fun expectZero(what: String, value: Int) {
        if (value != 0) throw AssertionError("$what: expected 0 but was $value")
    }

    private fun artifactsDir(): File = repoFile(".amp/in/artifacts/nativedo")

    private fun repoFile(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir").orEmpty()).absoluteFile
        while (dir != null) {
            if (File(dir, "fixtures/discourse").isDirectory) {
                return File(dir, relative)
            }
            dir = dir.parentFile
        }
        error("cannot locate the repo root from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val FRAME_MS = 16L
        private val threadDumperStarted = java.util.concurrent.atomic.AtomicBoolean()
    }
}

/** No Google Play Services on a bare JVM: upstream asks for a provider, we hand it a no-op. */
internal object NoopLocationProvider : ILocationServiceProvider {
    override fun init(context: Context) = Unit
    override fun onCreateLocationRequest(): ILocationServiceProvider.ILocationRequest =
        object : ILocationServiceProvider.ILocationRequest {
            override fun setPriority(priority: Int) = Unit
            override fun setInterval(interval: Long) = Unit
            override fun setFastestInterval(interval: Long) = Unit
        }

    override fun onCreateLocationServicesAPI(
        context: Context,
        connectionCallbacks: ILocationServiceProvider.IAPIConnectionCallbacks,
        failedListener: ILocationServiceProvider.IAPIOnConnectionFailedListener,
    ): ILocationServiceProvider.IMapApiClient = object : ILocationServiceProvider.IMapApiClient {
        override fun connect() = Unit
        override fun disconnect() = Unit
    }

    override fun checkServices(): Boolean = false
    override fun getLastLocation(callback: androidx.core.util.Consumer<Location>) = Unit
    override fun requestLocationUpdates(
        request: ILocationServiceProvider.ILocationRequest,
        locationListener: ILocationServiceProvider.ILocationListener,
    ) = Unit

    override fun removeLocationUpdates(locationListener: ILocationServiceProvider.ILocationListener) = Unit
    override fun checkLocationSettings(
        request: ILocationServiceProvider.ILocationRequest,
        callback: androidx.core.util.Consumer<Int>,
    ) = Unit
}
