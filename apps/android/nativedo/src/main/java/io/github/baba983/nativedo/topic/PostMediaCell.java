package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import org.telegram.messenger.ChatMessageSharedResources;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.RichMessageLayout;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import java.util.LinkedHashMap;
import static org.telegram.messenger.AndroidUtilities.dp;

/** Host only the controls that need the site's transport. Upstream owns all block geometry. */
public final class PostMediaCell extends ChatMessageCell {
    private final LinkedHashMap<RichMessageLayout.RichBlock, View> controls = new LinkedHashMap<>();
    private boolean reserveCheckBox;

    public PostMediaCell(Context context, int account, ChatMessageSharedResources shared, Theme.ResourcesProvider theme) {
        super(context, account, false, shared, theme);
    }

    // ChatMessageCell gives articles 40dp more line width than text. During selection use
    // the text budget so Telegram wraps reactions and time before deciding if its 35dp slide fits.
    @Override public int getParentWidth() {
        return super.getParentWidth() - (reserveCheckBox ? dp(40) : 0);
    }

    @Override public void setCheckBoxVisible(boolean visible, boolean animated) {
        MessageObject message = getMessageObject();
        boolean reserve = visible && message != null && message.type == MessageObject.TYPE_ARTICLE;
        if (reserve != reserveCheckBox) {
            reserveCheckBox = reserve;
            if (isCellAttachedToWindow() && message != null) forceResetMessageObject();
        }
        super.setCheckBoxVisible(visible, animated);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        RichMessageLayout layout = getMessageObject() == null ? null : getMessageObject().richLayout;
        controls.entrySet().removeIf(entry -> {
            if (layout != null && layout.blocks.contains(entry.getKey()) && entry.getKey().isVisible()) return false;
            removeViewInLayout(entry.getValue());
            return true;
        });
        if (layout == null) return;
        for (RichMessageLayout.RichBlock block : layout.blocks) {
            if (!block.isVisible()) continue;
            View control = controls.get(block);
            if (control == null) {
                if (block instanceof RichMessageLayout.RichAudioBlock audio
                        && audio.block instanceof DiscourseCookedHtml.StreamAudio stream) {
                    control = ((RichCellDelegate) getDelegate()).audioControls(this, stream.url);
                } else if (block instanceof RichMessageLayout.RichDocumentBlock file
                        && layout.getDocument(file.block.document_id) instanceof PostDocument document
                        && document.needsDownload()) {
                    control = new AttachmentProgress(getContext(), file, document);
                } else continue;
                controls.put(block, control);
                addViewInLayout(control, -1, new ViewGroup.LayoutParams(-2, -2), true);
            }
            int width = Math.min(block.maxWidth, layout.getMinWidth() - block.padding.left - block.padding.right);
            if (control instanceof AttachmentProgress) width -= dp(28);
            int height = block.getHeight() - block.padding.top - block.padding.bottom;
            control.measure(MeasureSpec.makeMeasureSpec(Math.max(1, width), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            int x = getTextX() + block.padding.left;
            int y = getTextY() + (int) block.currY + block.padding.top;
            control.layout(x, y, x + control.getMeasuredWidth(), y + height);
        }
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        // textX/Y and currY are finalized by the cell's draw, including during an expansion.
        if (!controls.isEmpty()) controls.forEach((block, control) -> {
            // RecyclerListView's long-press hit test reads child bounds, not translations.
            control.offsetLeftAndRight(getTextX() + block.padding.left - control.getLeft());
            control.offsetTopAndBottom(getTextY() + (int) block.currY + block.padding.top - control.getTop());
        });
        super.dispatchDraw(canvas);
    }

    boolean toggleAudio(String target) {
        for (var entry : controls.entrySet()) {
            if (entry.getKey() instanceof RichMessageLayout.RichAudioBlock audio
                    && audio.block instanceof DiscourseCookedHtml.StreamAudio stream && stream.url.equals(target)) {
                return ((PlaybackControls) entry.getValue()).togglePlayback();
            }
        }
        return false;
    }
}
