package io.github.baba983.nativedo.app

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.telegram.ui.ActionBar.ActionBarLayout
import org.telegram.ui.MainTabsLayout
import org.telegram.ui.ViewPagerActivity

internal abstract class ShellFixture {
    protected val site = FakeDiscourseSite()
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context = instrumentation.targetContext
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected val container get() = NativeDo.container(context)
    protected lateinit var scenario: ShellScenario

    // Telegram can draw continuously. ActivityScenario waits for an idle main queue before
    // each action, so wait for the actual lifecycle events and screen conditions instead.
    protected inner class ShellScenario {
        private val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        private lateinit var activity: NativeDoActivity

        private fun main(block: () -> Unit) {
            val task = FutureTask { block() }
            instrumentation.runOnMainSync(task)
            task.get()
        }

        fun onActivity(block: (NativeDoActivity) -> Unit) = main { block(activity) }

        fun recreate() = transition(Stage.RESUMED) { activity.recreate() }
        fun close() = transition(Stage.DESTROYED) { activity.finish() }

        fun transition(stage: Stage, action: () -> Unit) {
            val reached = CountDownLatch(1)
            val listener = androidx.test.runner.lifecycle.ActivityLifecycleCallback { next, event ->
                if (next is NativeDoActivity && event == stage) {
                    if (stage == Stage.RESUMED) activity = next
                    reached.countDown()
                }
            }
            lifecycle.addLifecycleCallback(listener)
            try {
                main(action)
                check(reached.await(15, TimeUnit.SECONDS)) { "Shell never reached $stage" }
            } finally {
                lifecycle.removeLifecycleCallback(listener)
            }
        }
    }

    @Before
    fun prepareShell() {
        check(context.packageName.endsWith(".fixture")) { "Use the isolated fake-site APK" }
        val cleared = CountDownLatch(1)
        instrumentation.runOnMainSync { CookieManager.getInstance().removeAllCookies { cleared.countDown() } }
        check(cleared.await(10, TimeUnit.SECONDS)) { "Old login cookies were not cleared" }
        site.start()
        site.serveBootstrap()
        site.serve(1, "topic-detail.json")
        site.serveFixture("t/1/posts.json", "topic-posts.json")
        site.serveFixture("t/1/3.json", "topic-detail.json")
        site.serveFixture("t/1/9.json", "topic-detail.json")
        site.serveFixture("categories.json", "categories.json")
        site.serveFixture("tags.json", "tags.json")
        site.serveFixture("notifications.json", "notifications.json")
        site.serveFixture("u/baba.json", "user-profile.json")
        NativeDo.setContainerFactory { site.authenticatedContainer(it, scope) }
    }

    @After
    fun closeShell() {
        if (!context.packageName.endsWith(".fixture")) return
        if (::scenario.isInitialized) scenario.close()
        scope.cancel()
        container.sessionStore.clear()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        NativeDo.setContainerFactory { AppContainer(it) }
        site.stop()
    }

    protected fun launch(intent: Intent = Intent(Intent.ACTION_MAIN)) {
        scenario = ShellScenario().apply {
            transition(Stage.RESUMED) {
                context.startActivity(intent.setClass(context, NativeDoActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
    }

    protected val NativeDoActivity.layout: ActionBarLayout
        get() = views(window.decorView).filterIsInstance<ActionBarLayout>().first()

    protected val NativeDoActivity.page get() = layout.lastFragment.let { top ->
        (top as? ViewPagerActivity)?.currentVisibleFragment ?: top
    }

    protected fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }

    protected fun tapTab(index: Int) = scenario.onActivity {
        check(views(it.window.decorView).filterIsInstance<MainTabsLayout>().single().getChildAt(index).performClick())
    }

    protected fun await(what: String, ready: NativeDoActivity.() -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            var done = false
            scenario.onActivity { done = !it.layout.isTransitionAnimationInProgress && it.ready() }
            if (done) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        var visible = ""
        scenario.onActivity { visible = it.page?.javaClass?.simpleName.orEmpty() }
        throw AssertionError("Timed out waiting for $what, visible: $visible")
    }
}
