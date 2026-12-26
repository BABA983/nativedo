package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.SiteDraft;
import io.github.baba983.nativedo.core.session.SessionSnapshot;
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraft;
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey;
import io.github.baba983.nativedo.feature.topic.data.PostEditDraft;
import io.github.baba983.nativedo.feature.topic.data.PostEditDraftKey;
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraft;
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey;
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraft;
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftKey;
import io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftStore;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;

/**
 * What the reader began writing on the web and has not sent: a tap takes it up here. A new topic or
 * message opens in its form, a reply or an edit in its topic. Where the phone holds its own unsent
 * text for the same thing the reader chooses between the two; neither is dropped unasked.
 */
public class DraftsFragment extends BaseFragment {

    private static final int LOAD_MORE_THRESHOLD = 3;
    /** The most the site gives at once. */
    private static final int PAGE_SIZE = 50;

    private final List<SiteDraft> drafts = new ArrayList<>();
    private final java.util.Set<String> pendingDeletion = new java.util.HashSet<>();
    private AppContainer container;
    private RecyclerListView listView;
    private FlickerLoadingView progressView;
    private EmptyTextProgressView emptyView;
    private SessionUiState failure;
    private boolean loading;
    private boolean reachedTheEnd;
    private boolean shownBefore;
    /** The newest read; an older one's answer is dropped. */
    private int request;
    /** A tap whose post is still being read, so that a second one does not open two topics. */
    private boolean opening;

    @Override
    protected View createView(Context context) {
        container = NativeDo.container(getParentActivity());
        actionBar.setTitle("草稿");
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        listView = new RecyclerListView(context);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setAdapter(new DraftAdapter());
        listView.setVerticalScrollBarEnabled(false);
        listView.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));
        listView.setOnItemClickListener((view, position) -> {
            if (position >= 0 && position < drafts.size()) {
                open(drafts.get(position));
            }
        });
        listView.setOnItemLongClickListener((view, position) -> {
            if (position < 0 || position >= drafts.size()) {
                return false;
            }
            SiteDraft draft = drafts.get(position);
            ItemOptions.makeOptions(this, view)
                    .setScrimViewBackground(listView.getClipBackground(view))
                    .add(R.drawable.msg_delete, "删除草稿", true, () -> confirmDelete(draft))
                    .setMinWidth(190)
                    .show();
            return true;
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
                if (!drafts.isEmpty() && manager != null
                        && manager.findLastVisibleItemPosition() >= drafts.size() - 1 - LOAD_MORE_THRESHOLD) {
                    load(false);
                }
            }
        });
        progressView = new FlickerLoadingView(context);
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        emptyView = new EmptyTextProgressView(context, null, resourceProvider);
        emptyView.setVisibility(View.GONE);
        // The view consumes touches in its own constructor; the tap that retries has to get through.
        emptyView.setOnTouchListener(null);
        emptyView.setOnClickListener(view -> onStateAction());

        FrameLayout frame = new FrameLayout(context);
        frame.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        frame.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frame.addView(progressView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frame.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = frame;
        load(true);
        return fragmentView;
    }

    /** A reply sent or an edit finished in the topic opened from here took its draft with it. */
    @Override
    public void onResume() {
        super.onResume();
        if (shownBefore) {
            load(true);
        }
        shownBefore = true;
    }

    private void load(boolean fromTheTop) {
        if (container == null || !fromTheTop && (loading || reachedTheEnd)) {
            return;
        }
        final int asked = ++request;
        loading = true;
        failure = null;
        updateStateView();
        DiscourseLoader.INSTANCE.drafts(container, fromTheTop ? 0 : drafts.size(), PAGE_SIZE, loaded -> {
            if (asked == request) {
                loading = false;
                if (fromTheTop) {
                    drafts.clear();
                }
                drafts.addAll(loaded);
                reachedTheEnd = loaded.size() < PAGE_SIZE;
                listView.getAdapter().notifyDataSetChanged();
                updateStateView();
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (asked == request) {
                loading = false;
                FileLog.e("drafts failed", error);
                failure = SessionUi.stateForLoadFailure(error);
                updateStateView();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The rows, their shimmer, or the words for why there are none. */
    private void updateStateView() {
        String text = !drafts.isEmpty() || loading ? null
                : failure != null ? SessionUi.text(emptyView.getContext(), failure).toString()
                : "没有草稿\n在网页上写了一半的内容会出现在这里";
        emptyView.setVisibility(text == null ? View.GONE : View.VISIBLE);
        progressView.setVisibility(drafts.isEmpty() && loading ? View.VISIBLE : View.GONE);
        if (text != null) {
            emptyView.setText(text);
            emptyView.showTextView();
        }
    }

    private void onStateAction() {
        if (failure == null) {
            return;
        }
        SessionUiAction action = SessionUi.action(failure);
        if (action == SessionUiAction.Retry) {
            load(true);
            return;
        }
        LoginWebViewFragment[] holder = new LoginWebViewFragment[1];
        // Coming back to this screen reads the list again.
        holder[0] = new LoginWebViewFragment(() -> holder[0].finishFragment(), action == SessionUiAction.OpenVerification);
        presentFragment(holder[0]);
    }

    private String username() {
        SessionSnapshot snapshot = container.getSessionStore().snapshot();
        return snapshot == null ? "" : snapshot.getUsername();
    }

    private void open(SiteDraft draft) {
        if (pendingDeletion.contains(draft.getKey())) return;
        TopicReplyDraftStore store = container.getTopicReplyDraftStore();
        String site = container.getBaseUrl();
        if (draft.isNewTopic()) {
            NewTopicDraftKey key = new NewTopicDraftKey(site, username(), draft.getKey());
            choose(store.loadNewTopic(key).getRaw(), draft,
                    () -> store.saveNewTopic(key, new NewTopicDraft()), () -> openForm(draft));
        } else if (draft.isPrivateMessage()) {
            PrivateMessageDraftKey key = new PrivateMessageDraftKey(site, username(), "", draft.getKey());
            choose(store.loadPrivateMessage(key).getRaw(), draft,
                    () -> store.savePrivateMessage(key, new PrivateMessageDraft()), () -> openForm(draft));
        } else if (draft.isReply() && draft.getPostId() <= 0) {
            openReply(draft, null);
        } else if (draft.isReply() || draft.isEdit()) {
            if (opening) {
                return;
            }
            // The draft names its post by id; the topic is opened, and answered, by floor.
            opening = true;
            DiscourseLoader.INSTANCE.fetchPost(container, draft.getPostId(), post -> {
                opening = false;
                if (getParentActivity() == null || isFinished) {
                    return kotlin.Unit.INSTANCE;
                }
                if (draft.isEdit()) {
                    openEdit(draft, post.getPostNumber(), post.getRaw());
                } else {
                    openReply(draft, post.getPostNumber());
                }
                return kotlin.Unit.INSTANCE;
            }, error -> {
                opening = false;
                FileLog.e("draft's post failed", error);
                note("这份草稿对应的帖子没有读出来，请重试");
                return kotlin.Unit.INSTANCE;
            });
        } else {
            note("这种草稿只能在网页上继续");
        }
    }

    private void openForm(SiteDraft draft) {
        presentFragment(NewTopicFragment.fromSiteDraft(draft, () -> {
            if (!isFinished) {
                load(true);
            }
        }));
    }

    private void openReply(SiteDraft draft, Integer floor) {
        TopicReplyDraftStore store = container.getTopicReplyDraftStore();
        TopicReplyDraftKey key = new TopicReplyDraftKey(container.getBaseUrl(), username(), draft.getTopicId(), null);
        choose(store.load(key).getRaw(), draft,
                () -> store.save(key, new TopicReplyDraft(draft.getRaw(), floor)),
                () -> presentFragment(TopicFragment.forFloor(draft.getTopicId(), draft.getTopicTitle(), floor)));
    }

    private void openEdit(SiteDraft draft, Integer floor, String raw) {
        TopicReplyDraftStore store = container.getTopicReplyDraftStore();
        PostEditDraftKey key = new PostEditDraftKey(container.getBaseUrl(), username(), draft.getPostId());
        PostEditDraft kept = store.loadEdit(key);
        String original = draft.getOriginalText().isEmpty() ? raw : draft.getOriginalText();
        choose(kept == null ? "" : kept.getRaw(), draft,
                () -> store.saveEdit(key, new PostEditDraft(draft.getRaw(), original)),
                () -> presentFragment(TopicFragment.forFloor(draft.getTopicId(), draft.getTopicTitle(), floor)
                        .editing(draft.getPostId())));
    }

    /** [here] is the phone's own unsent text for the same thing; [takeSite] puts the web's in its place. */
    private void choose(String here, SiteDraft draft, Runnable takeSite, Runnable open) {
        if (here.trim().isEmpty() || here.equals(draft.getRaw())) {
            takeSite.run();
            open.run();
            return;
        }
        showDialog(new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle("手机和网页上的内容不一样")
                .setMessage("手机上：" + shorten(here) + "\n\n网页上：" + shorten(draft.getRaw()))
                .setPositiveButton("用手机上的", (dialog, which) -> open.run())
                .setNegativeButton("用网页上的", (dialog, which) -> {
                    takeSite.run();
                    open.run();
                })
                .create());
    }

    private static String shorten(String text) {
        String line = text.trim();
        return line.length() <= 80 ? line : line.substring(0, 80) + "…";
    }

    private void confirmDelete(SiteDraft draft) {
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle("删除草稿")
                .setMessage("网页上的这份草稿也会删除，不能恢复。")
                .setPositiveButton("删除", (d, which) -> {
                    if (!pendingDeletion.add(draft.getKey())) return;
                    int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
                    BulletinFactory.of(this).createUndoBulletin("即将删除草稿",
                            () -> pendingDeletion.remove(draft.getKey()), () -> {
                                if (isFinished || !drafts.contains(draft) || generation !=
                                        container.getSessionCoordinator().currentRequestContext().getGeneration()) {
                                    pendingDeletion.remove(draft.getKey());
                                    return;
                                }
                                delete(draft);
                            }).show();
                })
                .setNegativeButton("取消", null)
                .create();
        showDialog(dialog);
        dialog.redPositive();
    }

    private void delete(SiteDraft draft) {
        DiscourseLoader.INSTANCE.deleteDraft(container, draft, () -> {
            pendingDeletion.remove(draft.getKey());
            int index = drafts.indexOf(draft);
            if (index >= 0) {
                drafts.remove(index);
                listView.getAdapter().notifyItemRemoved(index);
                updateStateView();
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            pendingDeletion.remove(draft.getKey());
            FileLog.e("delete draft failed", error);
            note("草稿没有删除，请重试");
            return kotlin.Unit.INSTANCE;
        });
    }

    private void note(String text) {
        if (getParentActivity() != null && !isFinished) {
            BulletinFactory.of(this).createErrorBulletin(text).show();
        }
    }

    private class DraftAdapter extends RecyclerListView.SelectionAdapter {

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            DialogCell cell = new DialogCell(null, parent.getContext(), false, false, currentAccount, resourceProvider);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(72)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((DialogCell) holder.itemView).setDialog(DiscourseRows.draftRow(drafts.get(position)));
        }

        @Override
        public int getItemCount() {
            return drafts.size();
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }
    }
}
