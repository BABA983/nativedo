package io.github.baba983.nativedo.topic

import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.FutureTask
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.RecyclerListView

class RowsAdapterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Rows : RowsAdapter() {
        var unread = true
        var avatar = 0
        override fun getItemCount() = 1
        override fun getItemId(position: Int) = 5101L
        override fun content(position: Int) = unread
        override fun isEnabled(holder: RecyclerView.ViewHolder) = true
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            RecyclerListView.Holder(DialogCell(null, parent.context, false, false))

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.tag = avatar
        }
    }

    private fun RecyclerListView.layoutRow(): RecyclerView.ViewHolder {
        val size = MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY)
        measure(size, size)
        layout(0, 0, 720, 720)
        return findViewHolderForAdapterPosition(0)!!
    }

    private fun withRow(check: (RecyclerListView, Rows, RecyclerView.ViewHolder) -> Unit) {
        val task = FutureTask({
            val list = object : RecyclerListView(instrumentation.targetContext) {
                override fun isShown() = true
            }
            list.layoutManager = LinearLayoutManager(list.context)
            val rows = Rows()
            list.adapter = rows
            rows.notifyDataSetChanged()
            check(list, rows, list.layoutRow())
        }, Unit)
        instrumentation.runOnMainSync(task)
        task.get()
    }

    @Test fun sameHolderChangeReleasesTheRowOnce() = withRow { list, rows, holder ->
        rows.rowsChanged(true)
        val info = RecyclerView.ItemAnimator.ItemHolderInfo().setFrom(holder)
        // RecyclerView takes just one lock when both sides are the same holder.
        holder.setIsRecyclable(false)
        assertFalse(list.itemAnimator!!.animateChange(holder, holder, info, info))
        assertTrue(holder.isRecyclable)
    }

    @Test fun avatarDuringUnreadChangeRebindsTheIncomingRowWithoutAnotherFade() = withRow { list, rows, original ->
        rows.unread = false
        rows.rowsChanged(true)
        val incoming = list.layoutRow()
        val animator = list.itemAnimator!!
        assertNotSame(original, incoming)
        animator.runPendingAnimations()
        assertTrue(animator.isRunning)

        rows.avatar = 1
        rows.redrawRow(5101L)
        assertSame(incoming, list.layoutRow())
        assertTrue(incoming.itemView.tag == 1)
        assertTrue(animator.isRunning)
    }
}
