package io.github.baba983.nativedo.topic

import org.jsoup.Jsoup
import org.telegram.messenger.MessagesController
import org.telegram.tgnet.TLObject
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_iv
import java.util.IdentityHashMap

/**
 * A post's checklist boxes as upstream's rich layout draws them, tied back to what the site's
 * `PUT /checklist/toggle` names them by.
 *
 * Upstream's layout flips the drawn list item itself and only tells its delegate the cell and the
 * new state. Each checkbox item is therefore paired, when the bubble is built, with the box the
 * cooked body recorded for it (DiscoursePostBody's checklist normalization), in document order.
 * A bubble whose drawn boxes do not line up with its markup pairs nothing, so a box is never
 * written under another box's index.
 */
object DiscourseChecklist {

    /** One toggleable box: the site's rendered index, its total, its source, and its state as last confirmed. */
    class Target internal constructor(
        @JvmField val index: Int,
        @JvmField val count: Int,
        @JvmField val source: String?,
        @JvmField val confirmed: Boolean,
    )

    /**
     * Pairs the checkbox items of [message] with the boxes [html] recorded. Locked boxes (permanent,
     * quoted from elsewhere) take part in the pairing but are left out of the map.
     */
    @JvmStatic
    fun bind(message: TL_iv.RichMessage, html: String, into: IdentityHashMap<TLObject, Target>) {
        val marked = Jsoup.parseBodyFragment(html).select("li[data-checkbox]")
        val items = ArrayList<TLObject>()
        collect(message.blocks, items)
        if (marked.size != items.size) return
        for ((item, li) in items.zip(marked)) {
            val index = li.attr(DiscoursePostBody.CHECKBOX_INDEX).toIntOrNull() ?: continue
            val count = li.attr(DiscoursePostBody.CHECKBOX_COUNT).toIntOrNull() ?: continue
            into[item] = Target(
                index = index,
                count = count,
                source = li.attr(DiscoursePostBody.CHECKBOX_SOURCE).takeIf { it.isNotBlank() },
                confirmed = checked(item),
            )
        }
    }

    /**
     * The box the reader just flipped in [message]: the one paired item whose drawn state no
     * longer matches its confirmed one. Null when there is none, or more than one, to name.
     */
    @JvmStatic
    fun flipped(message: TL_iv.RichMessage, targets: IdentityHashMap<TLObject, Target>): Target? {
        val items = ArrayList<TLObject>()
        collect(message.blocks, items)
        return items.mapNotNull { item -> targets[item]?.takeIf { it.confirmed != checked(item) } }.singleOrNull()
    }

    /** Whether [message] carries any box the reader could flip. */
    @JvmStatic
    fun hasTargets(message: TL_iv.RichMessage, targets: IdentityHashMap<TLObject, Target>): Boolean {
        val items = ArrayList<TLObject>()
        collect(message.blocks, items)
        return items.any { targets.containsKey(it) }
    }

    /**
     * Upstream gates a checkbox tap on its own rich-posting app config, which only Telegram's
     * server would set. This client draws and writes Discourse posts, so the gate is opened in
     * memory (not saved) for the account the topic draws with. Its other readers - the composer's
     * premium locks - are already bypassed by this client's own composer pane.
     */
    @JvmStatic
    fun allowToggles(account: Int) {
        val controller = MessagesController.getInstance(account)
        if (controller.richEditorAllowed()) return
        val config = TLRPC.TL_jsonObject()
        config.value.add(TLRPC.TL_jsonObjectValue().apply {
            key = "rich_message_posting"
            value = TLRPC.TL_jsonString().apply { value = "enabled" }
        })
        // The editor is never applied: the value lives for this process only, set again on the next tap.
        controller.config.apply(MessagesController.getMainSettings(account).edit(), config)
        controller.config.dispatchChanges()
    }

    private fun checked(item: TLObject): Boolean = when (item) {
        is TL_iv.PageListItem -> item.checked
        is TL_iv.PageListOrderedItem -> item.checked
        else -> false
    }

    /** Checkbox items in document order: an item comes before the items nested in it. */
    private fun collect(blocks: List<TL_iv.PageBlock>?, out: MutableList<TLObject>) {
        for (block in blocks.orEmpty()) {
            when (block) {
                is TL_iv.pageBlockList -> for (item in block.items) {
                    if (item.checkbox) out += item
                    if (item is TL_iv.TL_pageListItemBlocks) collect(item.blocks, out)
                }
                is TL_iv.pageBlockOrderedList -> for (item in block.items) {
                    if (item.checkbox) out += item
                    if (item is TL_iv.TL_pageListOrderedItemBlocks) collect(item.blocks, out)
                }
                is TL_iv.pageBlockDetails -> collect(block.blocks, out)
                is TL_iv.pageBlockBlockquoteBlocks -> collect(block.blocks, out)
                is TL_iv.pageBlockGroup -> collect(block.blocks, out)
            }
        }
    }
}
