// SPDX-License-Identifier: GPL-2.0-or-later
// Port of org/telegram/ui/Components/ChatAttachAlert.java: upstream's attachment alert, bound to
// Discourse instead of a Telegram account.

package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.VideoEditedInfo;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.ui.ActionBar.ActionBarLayout;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.ChatAttachAlert;
import org.telegram.ui.Components.ChatAttachAlert.ChatAttachViewDelegate;
import org.telegram.ui.Components.ChatAttachAlertDocumentLayout;
import org.telegram.ui.Components.ChatAttachAlertPhotoLayout;
import org.telegram.ui.iv.BlockRow;
import org.telegram.ui.iv.ChatAttachAlertRichLayout;
import org.telegram.ui.iv.RichEditorListView;
import org.telegram.ui.iv.RichTextCell;
import org.telegram.ui.iv.RichTextStyle;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BooleanSupplier;

import io.github.baba983.nativedo.app.SharedContent;
import io.github.baba983.nativedo.core.media.ReplyMarkupKt;
import io.github.baba983.nativedo.hooks.NativeDoHooks;

/**
 * The paperclip's attachment sheet: upstream's own {@link ChatAttachAlert}, bound to Discourse.
 *
 * <p>This is not a lookalike. Upstream's alert is the real container - its {@code BottomSheet}
 * drag, its glass tab capsule, its {@code RecyclerListView} of tabs, its pane transitions, its
 * photo grid, its document browser and its rich article pane. What this subclass changes is only
 * what the tabs mean: the gallery and files panes hand their selection to this client's own
 * URI upload path, the article pane is seeded and read back as Discourse markdown, and the poll
 * pane is the site's own poll raw rather than a Telegram poll message. Nothing here builds a
 * Telegram message, reaches Telegram RPC or writes Telegram's database. A video the reader edited
 * in the alert's own editor is exported locally before any URI in the batch is delivered.</p>
 *
 * <p>The alert's own account-backed behavior is answered through the instance-bound
 * {@link NativeDoHooks.AttachSheetHost} seam: this alert is the host, so the upstream call sites
 * hand the alert straight in and a real Telegram alert (not an instance of the interface) runs
 * unchanged. The tab set, the poll pane and the rich pane are the three places that seam is
 * reached.</p>
 *
 * <p>The screen owns the field the raw lands in. This sheet reports what the reader chose through
 * {@link Listener} (a picked URI set) and {@link PollSink} (the site's poll
 * raw); it never writes a Telegram draft or sends a Telegram message. Leaving the article pane
 * saves supported text back into the host draft; other cancelled panes leave the field alone.</p>
 */
public class DiscourseAttachSheet extends ChatAttachAlert
        implements NativeDoHooks.AttachSheetHost, ChatAttachViewDelegate,
        ChatAttachAlertDocumentLayout.DocumentSelectActivityDelegate {

    /** The actions the site can carry. Wire them to the content picker, the rich editor or a poll. */
    public enum Action {
        GALLERY,
        FILES,
        RICH_EDITOR,
        POLL,
    }

    /** What a chosen tab means to the host screen. */
    public interface Listener {
        /**
         * A tab that hands off to the screen's own picker (the files pane's system-file entry) or
         * that the screen owns end to end. The gallery and files panes do not use this for a picked
         * file: they report it through {@link #onAttachUris(List, Runnable)}.
         */
        void onAttachAction(Action action);

        /**
         * Files the reader picked in the gallery or files pane, as local URIs for the screen's own
         * upload path. Release temporary exports after the batch is copied or abandoned.
         */
        void onAttachUris(@NonNull List<Uri> uris, @Nullable Runnable release);
    }

    /**
     * Where the sheet's poll raw goes: the host writes the poll into its own field. The site's
     * {@code [poll]} raw, exactly as the site's own composer would write it.
     */
    public interface PollSink {
        void onPoll(String raw);
    }

    private final Listener listener;
    private final PollSink pollSink;
    private final String initialRaw;
    private final Theme.ResourcesProvider resourcesProvider;
    /** The site's own poll pane, created once and reused, so its identity is stable. */
    private DiscoursePollLayout pollLayout;
    private AlertDialog discardPoll;
    private boolean confirmingClose;
    private List<BlockRow> articleRows;
    private boolean fullArticle;
    private boolean trackingEdge, slidingBack;
    private float edgeX, edgeY;
    private DiscourseRichText.Draft articleDraft;
    private String lastArticleRaw;
    private ChatActivityEnterView composer;
    private BooleanSupplier ownsDraft;
    private SpannableStringBuilder original;
    private int selectionStart, selectionEnd;
    private Bulletin richUndo;
    private boolean applied;
    private AlertDialog editRefusal;
    private volatile AlertDialog exporting;
    private boolean checkedEncoder;
    private int pickerLimit;

    /**
     * @param host         the screen hosting the sheet; upstream uses it for the activity and the
     *                     clipboard, and this client uses it as the non-chat host fragment. It must
     *                     not be a {@code ChatActivity} - that path is Telegram's.
     * @param listener     where a chosen tab and its picked files go
     * @param pollSink     where the site's poll raw goes; null for a host that posts no articles or
     *                     polls (a chat channel), whose sheet has only the gallery and files tabs
     * @param initialRaw   the composer's markdown, seeding the article pane; may be null
     */
    public DiscourseAttachSheet(@NonNull Context context, @NonNull BaseFragment host,
            Theme.ResourcesProvider resourcesProvider, @NonNull Listener listener, @Nullable PollSink pollSink,
            @Nullable String initialRaw) {
        super(context, host, false, false, false, resourcesProvider);
        this.listener = listener;
        this.pollSink = pollSink;
        this.initialRaw = initialRaw == null ? "" : initialRaw;
        this.lastArticleRaw = this.initialRaw;
        this.resourcesProvider = resourcesProvider;

        // The alert's own actions are answered by this sheet: the gallery exit and the files pane's
        // system-file entry. Upstream's Telegram send never runs because the delegate is this.
        setDelegate((ChatAttachViewDelegate) this);
        setDocumentsDelegate(this);
        setMaxSelectedPhotos(10, true);
        getPhotoLayout().setIncludeVideosInGallery(true);
        // Like ChatActivity, request the initial snapshot even when no permission result is due.
        getPhotoLayout().loadGalleryPhotos();
        // The gallery recomputes these rows on every selection change, including in preview.
        selectedMenuItem.setSubMenuDelegate(new ActionBarMenuItem.ActionBarSubMenuItemDelegate() {
            @Override
            public void onShowSubMenu() {
                selectedMenuItem.hideSubItem(ChatAttachAlertPhotoLayout.group);
                selectedMenuItem.hideSubItem(ChatAttachAlertPhotoLayout.quality);
            }

            @Override
            public void onHideSubMenu() {
            }
        });
        selectedMenuItem.setDelegate(id -> {
            if (destroyed || isDismissed()) return;
            if (id == ChatAttachAlertPhotoLayout.open_in) {
                // Upstream launches ACTION_PICK with request 1, owned by Telegram's ChatActivity.
                if (getCurrentAttachLayout() == getPhotoLayout() && getPhotoLayout().getSelectedItemsCount() == 0) {
                    listener.onAttachAction(Action.GALLERY);
                }
            } else {
                actionBar.getActionBarMenuOnItemClick().onItemClick(id);
            }
        });
    }

    /** The activity forwards results to its current top screen, not necessarily the picker owner. */
    public void openPicker(BaseFragment owner, int requestCode, String mimeType) {
        if (destroyed || isDismissed() || owner != getBaseFragment() || pickerLimit != 0) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimeType);
        int limit = "*/*".equals(mimeType) ? maxSelectedPhotos : 1;
        if (limit > 1) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            owner.startActivityForResult(intent, requestCode);
            pickerLimit = limit;
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            BulletinFactory.of(owner).createSimpleBulletin(org.telegram.messenger.R.raw.error,
                    "无法打开系统文件选择器", true).show();
        }
    }

    public void takePickerResult(int resultCode, @Nullable Intent data) {
        int limit = pickerLimit;
        pickerLimit = 0;
        if (limit <= 0 || destroyed || isDismissed()) return;
        if (resultCode != android.app.Activity.RESULT_OK || data == null
                || (ownsDraft != null && !ownsDraft.getAsBoolean())) return;
        // Providers can mirror the first selection in data. Keep ClipData's order, not the mirror's.
        LinkedHashSet<Uri> picked = new LinkedHashSet<>();
        android.content.ClipData clip = data.getClipData();
        int count = clip == null ? 0 : clip.getItemCount();
        for (int i = 0; i <= count; i++) {
            Uri uri = i == count ? data.getData() : clip.getItemAt(i).getUri();
            if (!SharedContent.isExternalFile(getContext(), uri)) continue;
            if (picked.size() == limit && !picked.contains(uri)) {
                BulletinFactory.of(getBaseFragment()).createSimpleBulletin(org.telegram.messenger.R.raw.error,
                        "仅添加前 " + limit + " 个附件", true).show();
                break;
            }
            picked.add(uri);
        }
        if (picked.isEmpty()) return;
        if (getCurrentAttachLayout() instanceof ChatAttachAlertDocumentLayout documents) {
            List<Uri> batch = new ArrayList<>();
            for (String path : documents.selectedFilesOrder) batch.add(Uri.fromFile(new File(path)));
            if (batch.size() + picked.size() > maxSelectedPhotos) {
                showEditRefusal("无法添加附件", "最多选择 " + maxSelectedPhotos + " 个附件，请减少选择后重试。");
                return;
            }
            batch.addAll(picked);
            deliver(batch, getCommentView().getText(), null);
        } else {
            deliver(new ArrayList<>(picked), null, null);
        }
    }

    /**
     * Shows the alert the way upstream's chat does: {@code init()} picks the opening pane (the
     * gallery, the default) and lays out the tabs, then the sheet is shown. A caller that only
     * calls the ordinary dialog {@code show()} would leave the alert on a blank frame.
     */
    public void open() {
        init();
        show();
    }

    public void openFullArticle() {
        fullArticle = true;
        // init() leaves the IME with the underlying composer until a cell is tapped.
        setFocusable(true);
        selectAction(Action.RICH_EDITOR);
    }

    @Override
    public void focusFullArticle(RichEditorListView list) {
        if (destroyed || isDismissed() || original == null || !ownsDraft.getAsBoolean()
                || selectionStart < 0 || selectionEnd < 0 || !initialRaw.contentEquals(original)) return;
        // BottomSheet measures its invisible container before startOpenAnimation reveals it.
        if (!list.isShown()) {
            androidx.core.view.OneShotPreDrawListener.add(list, () -> focusFullArticle(list));
            return;
        }
        // loadHtml keeps soft breaks in one cell, unlike RichEditor.setInitialText. Only transfer
        // offsets when the imported paragraphs reproduce the source, including their separators.
        int start = Math.min(selectionStart, selectionEnd), end = Math.max(selectionStart, selectionEnd);
        int offset = 0, first = -1, last = -1, from = 0, to = 0;
        for (int i = 0; i < articleRows.size(); i++) {
            BlockRow row = articleRows.get(i);
            if (!(row.block instanceof TL_iv.pageBlockParagraph) || row.isInList() || !row.path.isEmpty()) return;
            if (i > 0) {
                if (!initialRaw.startsWith("\n\n", offset)) return;
                offset += 2;
            }
            String text = RichTextStyle.plainOf(row.block.text);
            if (!initialRaw.startsWith(text, offset)) return;
            if (start >= offset && start <= offset + text.length()) {
                first = i;
                from = start - offset;
            }
            if (end >= offset && end <= offset + text.length()) {
                last = i;
                to = end - offset;
            }
            offset += text.length();
        }
        if (first < 0 || last < 0 || offset != initialRaw.length()) return;
        if (list.findViewByItemObject(articleRows.get(first)) == null) {
            list.scrollToPosition(first);
            int startRow = first, endRow = last, startOffset = from, endOffset = to;
            androidx.core.view.OneShotPreDrawListener.add(list,
                    () -> selectArticleText(list, startRow, startOffset, endRow, endOffset));
        } else {
            selectArticleText(list, first, from, last, to);
        }
    }

    private void selectArticleText(RichEditorListView list, int first, int from, int last, int to) {
        if (destroyed || isDismissed() || !ownsDraft.getAsBoolean() || !list.isShown() || last >= articleRows.size()
                || !(list.findViewByItemObject(articleRows.get(first)) instanceof RichTextCell start)
                || !(list.findViewByItemObject(articleRows.get(last)) instanceof RichTextCell end)
                || from > start.getEditText().length() || to > end.getEditText().length()) return;
        start.requestEditFocus();
        if (first == last) {
            start.getEditText().setSelection(from, to);
            return;
        }
        var helper = list.getTextSelectionHelper();
        for (int i = first; i <= last; i++) {
            helper.cacheText(i, RichTextStyle.plainOf(articleRows.get(i).block.text), null);
        }
        int length = start.getEditText().length();
        if (helper.selectRangeOf(start, from, from == length ? Math.max(0, length - 1) : length)) {
            helper.extendSelectionTo(end, to);
        }
    }

    private boolean canSlideArticle() {
        return getCurrentAttachLayout() instanceof ChatAttachAlertRichLayout pane && pane.hasWindowFocus()
                && pane.emojiVisibleHeight() == 0 && !pane.getTextSelectionHelper().isInSelectionMode()
                && (!(getCurrentFocus() instanceof EditText field) || !field.hasSelection());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (!fullArticle || isDismissed()) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            getContainer().animate().cancel();
            getContainer().setTranslationX(0);
            slidingBack = false;
            edgeX = event.getX();
            edgeY = event.getY();
            trackingEdge = edgeX <= AndroidUtilities.dp(24) && canSlideArticle()
                    && ActionBarLayout.findScrollingChild(getContainer(), edgeX, edgeY) == null;
        } else if (trackingEdge) {
            float dx = event.getX() - edgeX, dy = Math.abs(event.getY() - edgeY);
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1 || !canSlideArticle()) {
                trackingEdge = false;
            } else if (!slidingBack && action == MotionEvent.ACTION_MOVE) {
                // ActionBarLayout's horizontal intent threshold. Leave taps, holds and scrolling alone.
                if (event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()
                        || dy > AndroidUtilities.dp(10) || dx < -AndroidUtilities.dp(10)) {
                    trackingEdge = false;
                } else if (dx >= AndroidUtilities.getPixelsInCM(0.4f, true) && dx > 3 * dy) {
                    slidingBack = true;
                    edgeX = event.getX();
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                getContainer().setTranslationX(Math.max(0, dx));
            } else if (action == MotionEvent.ACTION_UP) {
                trackingEdge = false;
                if (slidingBack && dx >= getContainer().getWidth() / 3f) onBackPressed();
            }
            if (slidingBack && !trackingEdge && !isDismissed()) {
                float fraction = getContainer().getTranslationX() / getContainer().getWidth();
                getContainer().animate().translationX(0).setDuration(Math.max(120, (int) (320 * fraction))).start();
                slidingBack = false;
                return true;
            }
        }
        return slidingBack || super.dispatchTouchEvent(event);
    }

    @Override
    protected boolean onCustomCloseAnimation() {
        if (!slidingBack || trackingEdge) return super.onCustomCloseAnimation();
        // This dialog isn't on ActionBarLayout's fragment stack. Finish its own close horizontally
        // only after normal Back has accepted the draft and the sheet has approved dismissal.
        hideSoftInput(getCurrentFocus());
        int width = getContainer().getWidth();
        float remaining = 1 - getContainer().getTranslationX() / width;
        getContainer().animate().translationX(width).setDuration(Math.max(50, (int) (200 * remaining)))
                .withEndAction(this::dismissInternal).start();
        return true;
    }

    @Override
    public boolean fullArticle() {
        return fullArticle;
    }

    @Override
    public int getTypeButtonsHeight() {
        return fullArticle ? 0 : super.getTypeButtonsHeight();
    }

    /** Capture the actual field before any article autosave can flatten its spans or move the caret. */
    public void bindComposer(ChatActivityEnterView view, BooleanSupplier ownsDraft) {
        composer = view;
        this.ownsDraft = ownsDraft;
        if (pollSink == null) return;
        EditText field = view.getEditField();
        original = new SpannableStringBuilder(field.getText());
        selectionStart = field.getSelectionStart();
        selectionEnd = field.getSelectionEnd();
    }

    void invalidateRichUndo() {
        Bulletin undo = richUndo;
        richUndo = null;
        if (undo != null) undo.hide();
    }

    private void writeArticle(String raw, boolean explicit) {
        if (applied || composer == null || !ownsDraft.getAsBoolean()) return;
        applied = explicit;
        // Avoid flattening spans, moving the caret or triggering persistence on an unchanged draft.
        if (!raw.equals(lastArticleRaw)) {
            lastArticleRaw = raw;
            composer.setFieldText(raw);
        }
        if (!explicit || raw.equals(initialRaw)) return;
        richUndo = BulletinFactory.of(getBaseFragment()).createUndoBulletin("已应用富文本", () -> {
            if (richUndo == null || !ownsDraft.getAsBoolean()) return;
            richUndo = null;
            composer.setFieldText(original);
            if (selectionStart >= 0 && selectionEnd >= 0) {
                composer.getEditField().setSelection(selectionStart, selectionEnd);
            }
        }, () -> richUndo = null);
        // This action belongs to the composer and must survive the sheet's dismissal.
        richUndo.hideAfterBottomSheet(false).show();
    }

    @Override
    public void showLayout(ChatAttachAlert.AttachAlertLayout layout) {
        if (articleRows != null && getCurrentAttachLayout() instanceof ChatAttachAlertRichLayout
                && getCurrentAttachLayout() != layout) {
            if (!canCloseRichAttachPane(articleRows, true)) {
                return;
            }
            onRichAttachPersistDraft(articleRows);
            setTypeButtonsHidden(false, false);
        }
        super.showLayout(layout);
    }

    @Override
    public void setTypeButtonsHidden(boolean hidden, boolean animated) {
        super.setTypeButtonsHidden(hidden, animated);
        // Creating a seeded article hides the tabs before showLayout resets their alpha. Its
        // onShow repeats the same hidden state, which upstream treats as a no-op. Apply that
        // settled state again so the attachment capsule cannot cover the article toolbar.
        if (hidden && !animated) {
            buttonsRecyclerViewWrapper.setAlpha(0f);
            buttonsRecyclerViewWrapper.setVisibility(android.view.View.INVISIBLE);
        }
    }

    /** Drive the upstream tab's own action, including its layout registration and transitions. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void selectAction(Action action) {
        int position = action.ordinal();
        androidx.recyclerview.widget.RecyclerView.Adapter adapter = buttonsRecyclerView.getAdapter();
        androidx.recyclerview.widget.RecyclerView.ViewHolder holder =
                adapter.createViewHolder(buttonsRecyclerView, adapter.getItemViewType(position));
        adapter.bindViewHolder(holder, position);
        buttonsRecyclerView.getOnItemClickListener().onItemClick(holder.itemView, position);
    }

    // ------------------------------------------------------ lifecycle

    // Guard before ChatAttachAlert clears the article rows. Confirm a pending selection in the
    // same dialog so neither confirmation can outlive the other if the reader changes their mind.
    private boolean confirmPollDiscard(Runnable close) {
        if (destroyed || isDismissed()) return false;
        if (confirmingClose || pollLayout == null || !pollLayout.hasPendingPoll()) return true;
        if (getCurrentAttachLayout() == getPhotoLayout() && getPhotoLayout().cameraOpened) return true;
        // dismiss(true) sets this flag before calling dismiss(), including after a file handoff.
        boolean selectionPending = !allowPassConfirmationAlert && getCurrentAttachLayout().getSelectedItemsCount() > 0;
        allowPassConfirmationAlert = false;
        if (discardPoll != null) return false;
        android.view.View editor = isKeyboardVisible() ? getCurrentFocus() : null;
        discardPoll = new AlertDialog.Builder(getContext(), resourcesProvider)
                .setTitle("放弃投票")
                .setMessage(selectionPending ? "确定放弃未创建的投票和已选择的附件吗？" : "你填写的投票还没创建，确定放弃吗？")
                .setPositiveButton("放弃", (dialog, which) -> {
                    if (destroyed || isDismissed() || discardPoll != dialog) return;
                    confirmingClose = true;
                    allowPassConfirmationAlert = true;
                    try {
                        close.run();
                    } finally {
                        allowPassConfirmationAlert = false;
                        confirmingClose = false;
                    }
                })
                .setNegativeButton("取消", null)
                .makeRed(AlertDialog.BUTTON_POSITIVE)
                .setOnDismissListener(dialog -> {
                    if (discardPoll != dialog) return;
                    discardPoll = null;
                    if (editor != null && !destroyed && !isDismissed() && editor.isShown() && editor.hasFocus()) {
                        showSoftInput(editor);
                    }
                }).show();
        return false;
    }

    @Override
    public void dismiss() {
        if (confirmPollDiscard(super::dismiss)) super.dismiss();
    }

    @Override
    public void dismissWithButtonClick(int item) {
        if (confirmPollDiscard(() -> super.dismissWithButtonClick(item))) super.dismissWithButtonClick(item);
    }

    @Override
    public boolean canDismiss() {
        // The caption editor can close AttachSheetDialog directly, skipping ChatAttachAlert.dismiss().
        return confirmPollDiscard(super::dismiss);
    }

    /**
     * Upstream's dismissal removes the panes it built ({@code layouts[1..]}) but leaves the gallery
     * ({@code layouts[0]}) and every {@code NotificationCenter} observer this alert registered
     * alive until the host calls {@link #onDestroy()}. A chat screen calls it from its own destroy;
     * this client's screens only {@link #dismiss()} the sheet, so without this the gallery keeps its
     * observers for the life of the activity and a dismissed alert is never really torn down.
     *
     * <p>This runs after upstream's own removal, so the panes upstream already destroyed are gone
     * and only the gallery and the alert's observers are torn down - exactly once. It is the
     * teardown of a sheet that has actually closed; a pane that refuses to close (an unsaved
     * article the site cannot store, upstream's {@code checkDiscard}) never reaches a dismissal at
     * all, and this writes nothing: Apply, back, pane changes and pause persist the article before
     * its rows are cleared, so teardown cannot double-write the composer's field.</p>
     */
    @Override
    public void dismissInternal() {
        if (discardPoll != null) {
            AlertDialog dialog = discardPoll;
            discardPoll = null;
            dialog.dismiss();
        }
        cancelExport();
        dismissEditRefusal();
        super.dismissInternal();
        if (!destroyed) {
            onDestroy();
        }
    }

    /**
     * The screens keep their {@code attachSheet} field until the fragment is destroyed and call
     * these on it even after the reader dismissed it. Once the alert is torn down they are no-ops:
     * upstream's own {@code onPause}/{@code onResume} iterate the panes and the gallery, which no
     * longer have a live sheet to drive.
     */
    @Override
    public void onPause() {
        if (!destroyed) {
            cancelExport();
            dismissEditRefusal();
            if (!isDismissed() && articleRows != null
                    && getCurrentAttachLayout() instanceof ChatAttachAlertRichLayout) {
                onRichAttachPersistDraft(articleRows);
            }
            super.onPause();
        }
    }

    @Override
    public void onResume() {
        if (!destroyed) {
            super.onResume();
        }
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        if (destroyed) {
            return;
        }
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (requestCode == org.telegram.ui.BasePermissionsActivity.REQUEST_CODE_EXTERNAL_STORAGE) {
            getPhotoLayout().checkStorage();
            MediaController.loadGalleryPhotosAlbums(0);
        }
    }

    // ------------------------------------------------------ NativeDoHooks.AttachSheetHost

    @Override
    public ChatAttachAlert.AttachAlertLayout attachSheetPollLayout(ChatAttachAlert alert) {
        if (pollLayout == null) {
            pollLayout = new DiscoursePollLayout(alert, alert.getContext(), resourcesProvider, raw -> {
                dismiss();
                pollSink.onPoll(raw);
            });
        }
        return pollLayout;
    }

    @Override
    public boolean attachSheetHasPostTabs() {
        return pollSink != null;
    }

    @Override
    public boolean attachSheetIsPollLayout(ChatAttachAlert.AttachAlertLayout layout) {
        return layout != null && layout == pollLayout;
    }

    /**
     * The gallery's local still images may be painted or filtered before they are attached.
     *
     * <p>Only stills: {@link NativeDoHooks#hostedStillEditAvailable} keeps videos, GIF animations,
     * live photos and the document picker out, because the only thing this sheet can upload is the
     * entry's {@code imagePath}. Both editors are upstream's local ones; the paint editor is built
     * with this capability so it hides Telegram's sticker/GIF search and its account-backed photo
     * picker rather than offering tools whose result this sheet cannot carry.</p>
     */
    @Override
    public boolean attachSheetHostedStillEdit() {
        return true;
    }

    /** The composer's markdown, as the HTML upstream's rich list seeds from. */
    @Override
    public String richAttachSeedHtml() {
        if (initialRaw.trim().isEmpty()) {
            return null;
        }
        return DiscourseRichText.INSTANCE.rawToHtml(initialRaw);
    }

    @Override
    public void bindRichAttachRows(List<BlockRow> rows) {
        articleRows = rows;
        articleDraft = new DiscourseRichText.Draft(initialRaw, rows);
    }

    /**
     * The article pane's Apply. The markdown is written back to the composer and the pane closes;
     * content the site cannot store keeps the pane open and tells the reader, and the answer stays
     * "handled" so upstream's Telegram article send never runs for it.
     */
    @Override
    public boolean onRichAttachApply(List<BlockRow> rows) {
        try {
            String raw = articleDraft.raw(rows);
            if (confirmPollDiscard(() -> onRichAttachApply(rows))) {
                writeArticle(raw, true);
                dismiss();
            }
        } catch (DiscourseRichText.UnsupportedContentException unsupported) {
            showUnsupported(unsupported);
        }
        return true;
    }

    /**
     * The article pane is keeping the reader's work (a back press, a transition out). The markdown
     * is written back; the pane is already leaving.
     */
    @Override
    public boolean onRichAttachPersistDraft(List<BlockRow> rows) {
        try {
            writeArticle(articleDraft.raw(rows), false);
        } catch (DiscourseRichText.UnsupportedContentException ignored) {
            // Nothing can be written for content the site cannot store; the draft is left alone.
        }
        return true;
    }

    @Override
    public boolean canCloseRichAttachPane(List<BlockRow> rows, boolean showError) {
        try {
            articleDraft.raw(rows);
            return true;
        } catch (DiscourseRichText.UnsupportedContentException unsupported) {
            if (showError) {
                showUnsupported(unsupported);
            }
            return false;
        }
    }

    private void showUnsupported(DiscourseRichText.UnsupportedContentException unsupported) {
        BaseFragment base = getBaseFragment();
        if (base == null) {
            return;
        }
        BulletinFactory.of(base)
                .createSimpleBulletin(org.telegram.messenger.R.raw.error,
                        "暂不支持的内容：" + unsupported.getConstruct(), true)
                .show();
    }

    // ------------------------------------------------------ ChatAttachViewDelegate

    /**
     * Done (7), Send as file (4) and camera Done (8) use the same ordered video selection.
     * Export failures keep the whole batch here.
     */
    @Override
    public void didPressedButton(int button, boolean arg, boolean notify, int scheduleDate,
            int scheduleRepeatPeriod, long effectId, boolean invertMedia, boolean forceDocument, long payStars) {
        if (destroyed || isDismissed() || exporting != null || (button != 7 && button != 4 && button != 8)) {
            return;
        }
        List<MediaController.PhotoEntry> selection = selectedPhotoEntries();
        if (button == 8 && selection.stream().noneMatch(entry -> entry.isVideo)) return;
        List<Uri> picked = photoUris(selection);
        if (picked == null) {
            showEditRefusal("无法上传已编辑的图片", "未找到编辑后的图片，原图不会上传。请重新编辑或取消选择这张图片。");
            return;
        }
        if (picked.size() != selection.size() || selection.size() != getPhotoLayout().getSelectedPhotosOrder().size()) {
            showEditRefusal("无法添加附件", "部分文件不可用，未上传任何附件。");
            return;
        }
        // Snapshot before PhotoViewer clears its entries. A shared caption lives on the first item.
        StringBuilder captions = new StringBuilder();
        for (MediaController.PhotoEntry entry : selection) {
            if (android.text.TextUtils.isEmpty(entry.caption)) continue;
            if (captions.length() != 0) captions.append('\n');
            captions.append(entry.caption);
        }
        if (picked.contains(null)) {
            // The upstream photo pool resets entries as viewers close and new selections start.
            selection.replaceAll(entry -> entry.isVideo ? entry.clone() : entry);
            exportVideos(selection, picked, captions.toString());
            return;
        }
        deliver(picked, captions, null);
    }

    private void deliver(List<Uri> picked, CharSequence caption, Runnable release) {
        if (picked.isEmpty() || (ownsDraft != null && !ownsDraft.getAsBoolean())) {
            if (release != null) release.run();
            return;
        }
        // Discourse has one editable draft. Keep the text even if the subsequent upload fails.
        if (composer != null && !android.text.TextUtils.isEmpty(caption)) {
            EditText field = composer.getEditField();
            field.setSelection(field.length());
            ReplyMarkupKt.insertReplyMarkup(field, caption.toString());
        }
        listener.onAttachUris(picked, release);
        // The selection was handed off, not discarded; bypass upstream's discard confirmation.
        dismiss(true);
    }

    // ------------------------------------------------------ DocumentSelectActivityDelegate

    /**
     * The files pane's own list produced paths. Each becomes a local URI for the screen's upload
     * path; the sheet closes.
     */
    @Override
    public void didSelectFiles(ArrayList<String> files, String caption, ArrayList<TLRPC.MessageEntity> captionEntities,
            ArrayList<MessageObject> fmessages, boolean notify, int scheduleDate, int scheduleRepeatPeriod,
            long effectId, boolean invertMedia, long payStars) {
        if (destroyed || isDismissed() || (ownsDraft != null && !ownsDraft.getAsBoolean())) return;
        LinkedHashSet<Uri> picked = new LinkedHashSet<>();
        if (files != null) {
            for (String path : files) {
                if (path != null && !path.isEmpty()) {
                    picked.add(Uri.fromFile(new File(path)));
                    if (picked.size() == maxSelectedPhotos) break;
                }
            }
        }
        deliver(new ArrayList<>(picked), caption, null);
    }

    /** Keep the pane and its selection until the picker actually hands back usable files. */
    @Override
    public void startDocumentSelectActivity() {
        listener.onAttachAction(Action.FILES);
    }

    // ------------------------------------------------------------- selected media

    /** The gallery pane's selection, in the order the reader picked it. */
    private List<MediaController.PhotoEntry> selectedPhotoEntries() {
        List<MediaController.PhotoEntry> entries = new ArrayList<>();
        ChatAttachAlertPhotoLayout photoLayout = getPhotoLayout();
        if (photoLayout == null) {
            return entries;
        }
        HashMap<Object, Object> selected = photoLayout.getSelectedPhotos();
        ArrayList<Object> order = photoLayout.getSelectedPhotosOrder();
        if (selected == null || order == null) {
            return entries;
        }
        for (Object key : order) {
            Object item = selected.get(key);
            if (item instanceof MediaController.PhotoEntry) {
                entries.add((MediaController.PhotoEntry) item);
            }
        }
        return entries;
    }

    /** Those entries as local URIs for the screen's upload path, in the same order. */
    @Nullable
    private List<Uri> photoUris(List<MediaController.PhotoEntry> entries) {
        List<Uri> uris = new ArrayList<>();
        for (MediaController.PhotoEntry photo : entries) {
            boolean editedStill = !photo.isVideo && (photo.imagePath != null || photo.isCropped || photo.isPainted
                    || photo.isFiltered || !isEmptyCrop(photo.cropState) || photo.savedFilterState != null
                    || photo.paintPath != null || photo.filterPath != null || photo.fullPaintPath != null
                    || photo.croppedPaintPath != null || (photo.mediaEntities != null && !photo.mediaEntities.isEmpty())
                    || (photo.croppedMediaEntities != null && !photo.croppedMediaEntities.isEmpty()));
            if (editedStill) {
                if (photo.imagePath == null || photo.imagePath.isEmpty()) return null;
                File output = new File(photo.imagePath);
                try {
                    if (!output.isFile() || !output.canRead() || output.length() == 0
                            || (photo.path != null && output.getCanonicalFile().equals(new File(photo.path).getCanonicalFile()))) {
                        return null;
                    }
                } catch (java.io.IOException | SecurityException unreadable) {
                    return null;
                }
                uris.add(Uri.fromFile(output));
            } else if (isEditedVideo(photo)) {
                // Never put an edited video's source URI into the deliverable list, even temporarily.
                uris.add(null);
            } else if (photo.path != null && !photo.path.isEmpty()) {
                uris.add(Uri.fromFile(new File(photo.path)));
            }
        }
        return uris;
    }

    @Override
    public boolean exportingVideo() { return exporting != null; }

    @Override
    public void onVideoPreview() {
        if (checkedEncoder || destroyed || isDismissed()) return;
        checkedEncoder = true;
        // A decoder can play a clip even on a device that cannot create the editor's AVC encoder.
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            try {
                android.media.MediaCodec.createEncoderByType("video/avc").release();
            } catch (java.io.IOException | RuntimeException | LinkageError unavailable) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (destroyed || isDismissed() || exporting != null) return;
                    if (org.telegram.ui.PhotoViewer.getInstance().getParentAlert() != this) {
                        checkedEncoder = false;
                        return;
                    }
                    showEditRefusal("当前设备无法导出视频", "仅可上传未编辑的视频。请勿在此修剪或静音，可先在其他应用中编辑后再选择成品。");
                });
            }
        });
    }

    private void cancelExport() {
        AlertDialog dialog = exporting;
        if (dialog == null) return;
        exporting = null;
        setButtonPressed(false);
        dialog.dismiss();
    }

    private void exportVideos(List<MediaController.PhotoEntry> entries, List<Uri> picked, String captions) {
        AlertDialog dialog = new AlertDialog(getContext(), AlertDialog.ALERT_TYPE_LOADING, resourcesProvider);
        exporting = dialog;
        dialog.setMessage("正在导出视频…");
        dialog.setCanceledOnTouchOutside(false);
        dialog.setNegativeButton("取消", (ignored, which) -> cancelExport());
        dialog.setOnDismissListener(ignored -> {
            if (exporting == dialog) cancelExport();
        });
        dialog.show();
        File cache = getContext().getCacheDir();
        List<File> outputs = new ArrayList<>();
        Runnable release = () -> outputs.forEach(File::delete);
        new Thread(() -> {
            try {
                for (int i = 0; i < entries.size(); i++) {
                    if (exporting != dialog) break;
                    MediaController.PhotoEntry entry = entries.get(i);
                    if (picked.get(i) == null) {
                        File output = File.createTempFile("clip-", ".mp4", cache);
                        outputs.add(output);
                        int index = i;
                        LocalVideoExport.write(entry, output, () -> exporting != dialog, percent ->
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (exporting == dialog) dialog.setProgress((100 * index + percent) / entries.size());
                                }));
                        picked.set(i, Uri.fromFile(output));
                    }
                    File file = new File(picked.get(i).getPath());
                    if (!file.isFile() || !file.canRead() || file.length() == 0) throw new java.io.IOException();
                }
            } catch (Exception | LinkageError failed) {
                release.run();
                AndroidUtilities.runOnUIThread(() -> {
                    if (exporting != dialog) return;
                    cancelExport();
                    if (!destroyed && !isDismissed()) showEditRefusal("视频导出失败", "未上传任何附件。请重试或取消选择该视频。");
                });
                return;
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (exporting != dialog || !dialog.isShowing() || destroyed || isDismissed()
                        || (ownsDraft != null && !ownsDraft.getAsBoolean())) {
                    if (exporting == dialog) cancelExport();
                    release.run();
                    return;
                }
                cancelExport();
                deliver(picked, captions, release);
            });
        }, "NativeDo-video-export").start();
    }

    // VideoEditedInfo.needConvert() is true even for untouched non-round gallery videos.
    private static boolean isEditedVideo(MediaController.PhotoEntry photo) {
        if (photo == null || !photo.isVideo) {
            return false;
        }
        // The editor's own marks on the entry: a crop, a filter or paint it applied.
        if (photo.isCropped || photo.isFiltered || photo.isPainted || photo.savedFilterState != null
                || photo.paintPath != null || photo.croppedPaintPath != null || photo.coverPath != null || photo.isMuted
                || (photo.croppedMediaEntities != null && !photo.croppedMediaEntities.isEmpty())
                || (photo.mediaEntities != null && !photo.mediaEntities.isEmpty())) {
            return true;
        }
        if (!isEmptyCrop(photo.cropState)) {
            return true;
        }
        VideoEditedInfo edited = photo.editedInfo;
        if (edited == null) {
            return false;
        }
        // The video itself: cropped, filtered, painted, annotated or muted.
        if (!isEmptyCrop(edited.cropState) || edited.filterState != null) {
            return true;
        }
        if (edited.paintPath != null || edited.blurPath != null
                || edited.messagePath != null || edited.messageVideoMaskPath != null
                || edited.backgroundPath != null) {
            return true;
        }
        if (edited.mediaEntities != null && !edited.mediaEntities.isEmpty()) {
            return true;
        }
        // The mute button: the editor sets `muted` only for a video the reader silenced.
        if (edited.muted) {
            return true;
        }
        // The reader's trim. Untrimmed, the editor records 0..1 and the -1 sentinels.
        if (edited.start > 0f || (edited.end > 0f && edited.end < 1f)) {
            return true;
        }
        if (edited.startTime > 0) {
            return true;
        }
        // PhotoViewer uses microseconds for both boundaries, milliseconds for estimatedDuration.
        return edited.endTime > 0 && edited.endTime != edited.originalDuration;
    }

    private static boolean isEmptyCrop(MediaController.CropState crop) {
        return crop == null || crop.isEmpty();
    }

    /**
     * Says why edited media cannot be attached, over the sheet the reader chose it in. It stays
     * up until the reader dismisses it; the sheet, the selection and the draft are untouched, so
     * unselecting the video and pressing Done again is all it takes.
     */
    private void showEditRefusal(String title, String message) {
        setButtonPressed(false);
        if (editRefusal != null && editRefusal.isShowing()) {
            return;
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        AlertDialog refusal = new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("好", null)
                .create();
        refusal.setOnDismissListener(dialog -> {
            if (editRefusal == dialog) {
                editRefusal = null;
            }
        });
        editRefusal = refusal;
        refusal.show();
    }

    /** The refusal is this sheet's own window: it never outlives the sheet or its screen. */
    private void dismissEditRefusal() {
        AlertDialog refusal = editRefusal;
        editRefusal = null;
        if (refusal != null && refusal.isShowing()) {
            refusal.dismiss();
        }
    }
}
