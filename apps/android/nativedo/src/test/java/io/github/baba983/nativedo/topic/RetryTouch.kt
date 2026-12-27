package io.github.baba983.nativedo.topic

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertTrue

/** performClick bypasses EmptyTextProgressView's default touch consumer. */
internal fun View.tapRetry(cancel: Boolean = false) {
    val down = SystemClock.uptimeMillis()
    val end = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
    for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, width / 2f, height / 2f, 0)
        try {
            assertTrue(dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }
}
