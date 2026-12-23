package io.github.baba983.nativedo.harness

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.telegram.ui.ActionBar.SimpleTextView
import org.telegram.ui.Components.Bulletin

/** Every text under [view], in tree order. */
internal fun textsOf(view: View?): List<String> = when (view) {
    is TextView -> listOf(view.text.toString())
    is SimpleTextView -> listOf(view.text.toString())
    is ViewGroup -> (0 until view.childCount).flatMap { textsOf(view.getChildAt(it)) }
    else -> emptyList()
}

/** Waits for the note the screen says in passing whose text contains [part]; any note without it. */
internal fun UpstreamUiHarness.awaitNote(part: String = ""): Bulletin {
    await("a note saying \"$part\"") {
        textsOf(Bulletin.getVisibleBulletin()?.layout).any { part in it }
    }
    return Bulletin.getVisibleBulletin()
}
