// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.ProfileSearchCell;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import io.github.baba983.nativedo.app.NativeDoMainTabsActivity;
import io.github.baba983.nativedo.chat.ChatChannelFragment;
import io.github.baba983.nativedo.profile.ProfileFragment;

/** DialogsActivity's avatar hold: only a landscape card follows the finger and closes on release. */
public abstract class RowLongPress implements RecyclerListView.OnItemLongClickListenerExtended {
    private final BaseFragment host;
    private boolean passive;

    protected RowLongPress(BaseFragment host) {
        this.host = host;
    }

    @Override
    public final boolean onItemClick(View view, int position, float x, float y) {
        passive = false;
        if (host.getParentActivity() == null || host.getParentLayout() == null
                || host.getParentLayout().isInPreviewMode() || !(view.getParent() instanceof RecyclerListView list)
                || position < 0 || list.getChildAdapterPosition(view) != position) return false;
        // RecyclerListView.longClickItem sends (0, 0) for an accessibility row action.
        boolean avatar = (x != 0 || y != 0) && !AndroidUtilities.isTablet()
                && (view instanceof DialogCell cell && cell.isPointInsideAvatar(x, y)
                || view instanceof ProfileSearchCell person && person.avatarImage.isInsideImage(x, y));
        return onHold(view, position, avatar);
    }

    protected abstract boolean onHold(View view, int position, boolean avatar);

    protected boolean present(BaseFragment card, ItemOptions options) {
        if (AndroidUtilities.displaySize.x > AndroidUtilities.displaySize.y) {
            passive = host.presentFragmentAsPreview(card);
            return passive;
        }
        options.setOnDismiss(card::finishPreviewFragment);
        var menu = (ActionBarPopupWindowLayout) options.getLayout();
        if (card instanceof TopicFragment topic) topic.previewMenu = menu;
        if (card instanceof ChatChannelFragment chat) chat.setPreviewMenu(menu);
        if (card instanceof ProfileFragment profile) profile.setPreviewMenu(menu);
        host.getParentLayout().setHighlightActionButtons(true);
        if (host.presentFragmentAsPreviewWithMenu(card, menu)) return true;
        host.getParentLayout().setHighlightActionButtons(false);
        return false;
    }

    @Override
    public void onMove(float dx, float dy) {
        if (passive && host.getParentLayout() != null) host.movePreviewFragment(dy);
    }

    @Override
    public void onLongClickRelease() {
        if (passive) host.finishPreviewFragment();
        passive = false;
    }

    /** DialogsActivity.prepareBlurBitmap: capture once, before the card joins the stack. */
    public static final class Blur {
        private View overlay;
        private NativeDoMainTabsActivity tabs;

        public void capture(BaseFragment source) {
            ViewGroup root = (ViewGroup) source.getFragmentView();
            if (source.getParentLayout().getLastFragment() instanceof NativeDoMainTabsActivity host) {
                tabs = host;
                host.setPreviewOpen(true);
            }
            int w = Math.max(1, root.getMeasuredWidth() / 9);
            int h = Math.max(1, root.getMeasuredHeight() / 9);
            Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(source.getThemedColor(Theme.key_windowBackgroundWhite));
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(1f / 9, 1f / 9);
            root.draw(canvas);
            Utilities.stackBlurBitmap(bitmap, Math.max(9, Math.max(w, h) / 180));
            overlay = new View(root.getContext());
            overlay.setBackground(new BitmapDrawable(root.getResources(), bitmap));
            overlay.setAlpha(0f);
            root.addView(overlay, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        }

        public void setAlpha(float alpha) {
            overlay.setAlpha(alpha);
        }

        public void clear() {
            overlay.setBackground(null);
            AndroidUtilities.removeFromParent(overlay);
            if (tabs != null) tabs.setPreviewOpen(false);
        }
    }
}
