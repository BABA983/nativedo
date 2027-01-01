package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.app.NativeDoActivity;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.CategorySummary;
import io.github.baba983.nativedo.core.model.SiteDraft;
import io.github.baba983.nativedo.core.model.Tag;
import io.github.baba983.nativedo.core.model.TopicDetail;
import io.github.baba983.nativedo.core.model.CreatedTopic;
import io.github.baba983.nativedo.core.session.SessionSnapshot;
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraft;
import io.github.baba983.nativedo.feature.topic.data.NewTopicDraftKey;
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraft;
import io.github.baba983.nativedo.feature.topic.data.PrivateMessageDraftKey;
import io.github.baba983.nativedo.messages.PrivateMessagesLoader;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EdgeToEdgeSupportMode;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.SizeNotifierFrameLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Starting a topic on linux.do: a title, a category and a body, sent as the site's own
 * {@code POST /posts.json}.
 *
 * <p>The body is the reply composer - upstream's {@link ChatActivityEnterView}, the same field a
 * topic's reply box is - so a reader writes a topic in the field they write replies in. The title is
 * upstream's titled input ({@link EditTextBoldCursor}, the field its own name screens use), and the
 * category is one of the site's own, chosen from a list and carried on the row with the site's
 * color.</p>
 *
 * <p>The same form continues a draft begun on the web, and without its body it changes the title,
 * category and tags of a topic that already exists.</p>
 */
public class NewTopicFragment extends BaseFragment {

    private static final int FIELD_HEIGHT_DP = 36;
    private static final int CATEGORY_ROW_HEIGHT_DP = 50;

    /** The request the attachment sheet's content picker answers on. */
    private static final int PICK_ATTACHMENT_REQUEST = 0x4e45;

    /** The bundle flag that puts the same form into private-message mode, and the recipient to prefill. */
    private static final String ARG_PRIVATE_MESSAGE = "private_message";
    private static final String ARG_RECIPIENT = "recipient";

    private SizeNotifierFrameLayout contentView;
    private EditTextBoldCursor titleField;
    private TextSettingsCell categoryRow;
    /** The recipients field, which stands in for the category row in private-message mode. */
    private EditTextBoldCursor recipientsField;
    private MessageRecipients messageRecipients;
    /** The recipient a profile passed in, prefilled the first time the form is shown. */
    private String initialRecipient;
    private boolean picking;
    private NewTopicFragment picker;
    private MessageSource source;
    private boolean removedQuote;
    private View restoreQuote;
    private DiscourseReplyPanel quotePanel;
    private ChatActivityEnterView composer;
    /**
     * The composer's own delegate, kept so the voice recording host can be bound to it (the delegate
     * carries upstream's microphone gesture in, see {@link DiscourseComposerDelegate}).
     */
    private DiscourseComposerDelegate composerDelegate;
    /** Upstream's floating-composer host: the island bubble the enter view rides in. */
    private org.telegram.ui.Components.chat.ChatInputViewsContainer inputViews;
    private org.telegram.ui.Components.inset.WindowInsetsStateHolder inputInsets;
    private io.github.baba983.nativedo.app.GlassPanelHost glassHost;
    private DiscourseComposerTools composerTools;
    private android.widget.ScrollView formScroll;
    private final List<CategorySummary> categories = new ArrayList<>();
    /** The category the topic goes to. Nothing is posted without one, so it starts empty. */
    private CategorySummary category;
    /** The topic's tags; some categories refuse a topic without one. */
    private List<Tag> tags = new ArrayList<>();
    private TextSettingsCell tagsRow;
    private TextView tagHint;
    private View topicAttachButton;
    private int tagRequest;
    private AppContainer container;
    private boolean sending;
    /** The stored form at send time, invalidated by the next edit on this screen. */
    private Object sentDraft;
    /** Runs once this screen has closed and the one under it can show something. */
    private Runnable afterClose;
    /** True while a stored draft is being put back, so the restore is not written over itself. */
    private boolean restoringDraft;
    private boolean posted;
    private NewTopicDraftKey formDraftKey;
    /** The category id a restored draft asked for, held until the site's categories arrive. */
    private Integer pendingCategoryId;
    /** True when this form writes a private message instead of a public topic. */
    private boolean privateMessageMode;
    /** The private-message draft key, resolved once both the container and the session are known. */
    private PrivateMessageDraftKey pmDraftKey;
    /** Set once the fragment is destroyed, so a write that lands afterwards is dropped. */
    private boolean destroyed;
    /** The attachment sheet, kept so the screen takes its dialog down when it leaves. */
    private DiscourseAttachSheet attachSheet;
    /** True while a picked file is uploading; the sheet's entry takes no second tap. */
    private boolean uploadingAttachment;
    private DiscourseComposerDelegate.UploadProgress uploadProgress;

    /** The web draft this form continues, or null; what it held when the form took it over. */
    private SiteDraft siteDraft;
    private Object siteDraftForm;
    /** Runs when the site's copy of the draft changed or went. */
    private Runnable onSiteDraftChanged;
    /** The topic whose title, category and tags are being changed, or null. */
    private TopicDetail editing;
    private java.util.function.Consumer<TopicDetail> onEdited;
    /** What another app shared, until the form has taken it in. */
    private io.github.baba983.nativedo.app.SharedContent shared;

    public NewTopicFragment(android.os.Bundle args) {
        super(args);
    }

    public static NewTopicFragment create() {
        return new NewTopicFragment(new android.os.Bundle());
    }

    /** A known recipient goes straight to writing. Otherwise pick the audience before opening any draft. */
    public static NewTopicFragment privateMessage(String recipient) {
        return privateMessage(recipient, null);
    }

    public static NewTopicFragment privateMessage(String recipient, MessageSource source) {
        android.os.Bundle args = new android.os.Bundle();
        args.putBoolean(ARG_PRIVATE_MESSAGE, true);
        if (recipient != null && !recipient.trim().isEmpty()) {
            args.putString(ARG_RECIPIENT, recipient.trim());
        }
        NewTopicFragment form = new NewTopicFragment(args);
        if (source != null && source.getAuthor().equalsIgnoreCase(recipient)) form.source = source;
        return form;
    }

    /** The form as the reader left it on the web. Leaving it changed puts the change back there. */
    public static NewTopicFragment fromSiteDraft(SiteDraft draft, Runnable onChanged) {
        android.os.Bundle args = new android.os.Bundle();
        args.putBoolean(ARG_PRIVATE_MESSAGE, draft.isPrivateMessage());
        NewTopicFragment form = new NewTopicFragment(args);
        form.siteDraft = draft;
        form.onSiteDraftChanged = onChanged;
        // A stored tag comes back without its slug, so the site's are read the same way.
        form.siteDraftForm = draft.isPrivateMessage()
                ? new PrivateMessageDraft(draft.getTitle(), draft.getRecipients(), draft.getRaw())
                : new NewTopicDraft(draft.getTitle(), draft.getCategoryId(), draft.getRaw(), draft.getTags());
        return form;
    }

    /** Adds what another app shared to the form, after the draft it may already hold. */
    public NewTopicFragment withShared(io.github.baba983.nativedo.app.SharedContent content) {
        shared = content;
        return this;
    }

    /** What a topic is called and where it lives; its first post is edited in the topic itself. */
    public static NewTopicFragment editTopic(TopicDetail topic, java.util.function.Consumer<TopicDetail> onEdited) {
        NewTopicFragment form = create();
        form.editing = topic;
        form.onEdited = onEdited;
        return form;
    }

    @Override
    protected View createView(Context context) {
        container = NativeDo.container(getParentActivity());
        privateMessageMode = arguments != null && arguments.getBoolean(ARG_PRIVATE_MESSAGE, false);
        boolean newTopic = editing == null && !privateMessageMode;
        initialRecipient = arguments == null ? null : arguments.getString(ARG_RECIPIENT);
        picking = privateMessageMode && initialRecipient == null && siteDraft == null;
        actionBar.setTitle(editing != null ? "编辑话题" : picking ? "选择收件人" : privateMessageMode ? "写私信" : "发新帖");
        if (initialRecipient != null) actionBar.setSubtitle("发给 @" + initialRecipient.replace(",", "、@"));
        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1 && onBackPressed(true)) {
                    finishFragment();
                } else if (id == 1) {
                    openRichEditor();
                } else if (id == 2) {
                    saveTopic();
                } else if (id == 3) {
                    continueMessage();
                } else if (id == 4) {
                    openAttachmentSheet();
                } else if (id == 5 && removedQuote && !sending) {
                    setQuoteRemoved(false);
                }
            }
        });
        if (picking) {
            actionBar.createMenu().addItem(3, org.telegram.messenger.R.drawable.ic_ab_done)
                    .setContentDescription("下一步");
        } else if (editing != null) {
            actionBar.createMenu().addItem(2, org.telegram.messenger.R.drawable.ic_ab_done)
                    .setContentDescription("保存");
        } else if (newTopic) {
            topicAttachButton = actionBar.createMenu().addItem(4, org.telegram.messenger.R.drawable.msg_input_attach2);
            topicAttachButton.setContentDescription("添加附件");
            topicAttachButton.setVisibility(View.GONE);
        } else {
            actionBar.createMenu().addItem(1, org.telegram.messenger.R.drawable.msg_edit)
                    .setContentDescription("富文本");
        }

        contentView = new SizeNotifierFrameLayout(context) {
            @Override
            public void onViewAdded(View child) {
                super.onViewAdded(child);
                if (composer != null && child == composer.controlsView && glassHost != null) {
                    composer.controlsView.setBlurredBackgroundFactory(glassHost.getFactory());
                }
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                if (composer == null) return;
                // ChatActivityFragmentView: recording overlays share the input island's inset.
                int inset = inputInsets == null ? 0 : inputInsets.getCurrentMaxBottomInset();
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (composer.isRecordCircleOrControlsView(child)) {
                        child.offsetTopAndBottom(-inset - AndroidUtilities.dp(7));
                        child.offsetLeftAndRight(-AndroidUtilities.dp(3));
                    } else if (child == composer.recordedAudioPanel) {
                        child.offsetTopAndBottom(-inset - AndroidUtilities.dp(9));
                    }
                }
            }
        };
        contentView.setClipChildren(false);
        contentView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        if (!picking) {
            titleField = createTitleField(context);
            form.addView(titleField, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT, FIELD_HEIGHT_DP, 24, 12, 24, 0));
        }
        if (privateMessageMode && initialRecipient == null) {
            recipientsField = createRecipientsField(context);
            form.addView(recipientsField, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT, FIELD_HEIGHT_DP, 24, 8, 24, 0));
        } else if (!privateMessageMode && (editing == null || editing.getCategoryId() > 0)) {
            categoryRow = new TextSettingsCell(context, resourceProvider);
            categoryRow.setBackground(Theme.createSelectorDrawable(
                    Theme.getColor(Theme.key_listSelector), 3));
            categoryRow.setOnClickListener(v -> pickCategory());
            tagsRow = new TextSettingsCell(context, resourceProvider);
            tagsRow.setBackground(Theme.createSelectorDrawable(
                    Theme.getColor(Theme.key_listSelector), 3));
            tagsRow.setOnClickListener(v -> pickTags());
            if (newTopic) {
                LinearLayout choices = new LinearLayout(context);
                for (TextSettingsCell choice : new TextSettingsCell[]{categoryRow, tagsRow}) {
                    choice.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText, resourceProvider));
                    choices.addView(choice, LayoutHelper.createLinear(0, CATEGORY_ROW_HEIGHT_DP, 1f));
                }
                form.addView(choices, 0);
                tagHint = new TextView(context);
                tagHint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourceProvider));
                tagHint.setOnClickListener(v -> pickTags());
                form.addView(tagHint, 1, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT,
                        LayoutHelper.WRAP_CONTENT, 24, 4, 24, 0));
                titleField.setTypeface(AndroidUtilities.bold());
                titleField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21);
            } else {
                form.addView(categoryRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, CATEGORY_ROW_HEIGHT_DP));
                form.addView(tagsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, CATEGORY_ROW_HEIGHT_DP));
            }
            showTags();
        }
        formScroll = new android.widget.ScrollView(context);
        formScroll.setFillViewport(newTopic);
        formScroll.addView(form, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        contentView.addView(formScroll, LayoutHelper.createFrameMatchParent());

        if (editing == null && !picking) {
            // Keep the island for Telegram's attachment, emoji, recording and send controls.
            glassHost = new io.github.baba983.nativedo.app.GlassPanelHost(formScroll, contentView);
            inputViews = new org.telegram.ui.Components.chat.ChatInputViewsContainer(context);
            inputViews.setClipChildren(false);
            inputInsets = new org.telegram.ui.Components.inset.WindowInsetsStateHolder(() -> {
                if (inputViews != null) {
                    inputViews.checkInsets();
                    placeForm();
                }
            });
            inputViews.setWindowInsetsProvider(inputInsets);
            if (getParentActivity() instanceof NativeDoActivity) {
                inputInsets.setupAnimatedInsetsProvider(
                        ((NativeDoActivity) getParentActivity()).getRootAnimatedInsetsListener(), contentView);
            }
            inputViews.getInputIslandBubbleContainer().setClipChildren(false);
            org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProvider inputProvider =
                    org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl
                            .bottomPanelChatActivity(resourceProvider);
            inputViews.setInputIslandBubbleDrawable(glassHost.createPanel(inputViews, inputProvider));
            inputViews.setUnderKeyboardBackgroundDrawable(glassHost.createPanel(inputViews, inputProvider));
            contentView.addView(inputViews, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            inputViews.getInputIslandBubbleContainer().addView(createComposer(contentView),
                    LayoutHelper.createFrame(
                            LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                            Gravity.LEFT | Gravity.BOTTOM, 7, 0, 7, 0));

            if (newTopic) {
                // Move the actual editor, so selection, spans, attachments and drafts share one Editable.
                org.telegram.ui.Components.EditTextCaption body = composer.getEditField();
                ((ViewGroup) body.getParent()).removeView(body);
                body.setMaxLines(Integer.MAX_VALUE);
                body.setGravity(Gravity.TOP | Gravity.START);
                // The chat hint is vertically centered. Let TextView align it to the first line.
                body.setHintVisible(false, false);
                body.setHint(LocaleController.getString(org.telegram.messenger.R.string.TypeMessage));
                FrameLayout page = new FrameLayout(context) {
                    @Override
                    protected void onMeasure(int width, int height) {
                        // ChatActivityEnterView still reserves side margins for its buttons.
                        ((LayoutParams) body.getLayoutParams()).setMargins(0, 0, 0, 0);
                        super.onMeasure(width, height);
                    }

                    @Override
                    protected void onLayout(boolean changed, int l, int t, int r, int b) {
                        // The island measures after this page and reapplies its emoji inset.
                        body.layout(0, 0, r - l, b - t);
                    }
                };
                page.addView(body, LayoutHelper.createFrameMatchParent());
                form.addView(page, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT,
                        LayoutHelper.WRAP_CONTENT, 1f, 24, 0, 24, 0));
                TextView rich = new TextView(context);
                rich.setText("富文本");
                rich.setGravity(Gravity.CENTER);
                rich.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText, resourceProvider));
                rich.setOnClickListener(v -> openRichEditor());
                inputViews.getInputIslandBubbleContainer().addView(rich,
                        LayoutHelper.createFrame(88, 44, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
                Bulletin.addDelegate(this, new Bulletin.Delegate() {
                    @Override
                    public int getBottomOffset(int tag) {
                        // Undo must never intercept a tap on Send after applying an article.
                        return formScroll == null ? 0 : ((FrameLayout.LayoutParams) formScroll.getLayoutParams()).bottomMargin;
                    }
                });
            }
            composerTools = new DiscourseComposerTools(
                    this, container, composer, inputViews, inputInsets, glassHost, null, composerDelegate);
            composerTools.installPreview(null, () -> null, this::placeForm);
        }
        fragmentView = contentView;
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(contentView, this::onInsetsInternal);
        if (categoryRow != null) {
            showCategory();
            loadCategories();
        }
        // A half-written draft is handed back whole: title, recipients (or category) and body.
        if (!picking) loadDraft();
        if (recipientsField != null) {
            messageRecipients = new MessageRecipients(this, container, form, recipientsField, () -> {
                updateComposerActions();
                saveDraft();
            });
        }
        if (source != null) {
            restoreQuote = actionBar.createMenu().addItem(5, org.telegram.messenger.R.drawable.ic_ab_reply);
            restoreQuote.setContentDescription("恢复引用");
            quotePanel = new DiscourseReplyPanel(this, composer, resourceProvider, glassHost.getFactory(),
                    () -> setQuoteRemoved(true));
            showQuoteState();
        }
        takeShared();
        return fragmentView;
    }

    private static String defaultMessageTitle(String names) {
        return "给 @" + names.replace(",", "、@") + " 的私信";
    }

    private void setQuoteRemoved(boolean removed) {
        removedQuote = removed;
        showQuoteState();
        String previous = removed ? source.getTitle() : defaultMessageTitle(initialRecipient);
        if (previous.contentEquals(titleField.getText())) {
            titleField.setText(removed ? defaultMessageTitle(initialRecipient) : source.getTitle());
        }
        saveDraft();
    }

    private void showQuoteState() {
        restoreQuote.setVisibility(removedQuote ? View.VISIBLE : View.GONE);
        if (removedQuote) {
            quotePanel.hide();
        } else {
            quotePanel.showSource("@" + initialRecipient + " · 第 " + source.getNumber() + " 楼", source.getExcerpt(),
                    () -> presentFragment(TopicFragment.forFloor(source.getTopicId(), source.getTopicTitle(), source.getNumber())));
        }
    }

    private void continueMessage() {
        String names = messageRecipients.names();
        MessageRecipients.check(this, container, names, () -> {
            if (!names.equals(messageRecipients.names())) return;
            NewTopicFragment form = privateMessage(names).withShared(shared);
            form.picker = this;
            if (presentFragment(form)) {
                shared = null;
            }
        });
    }

    private void takeShared() {
        if (shared == null || composer == null) {
            return;
        }
        final io.github.baba983.nativedo.app.SharedContent taken = shared;
        shared = null;
        CharSequence written = composer.getFieldText();
        StringBuilder raw = new StringBuilder(DiscourseComposerMarkdown.raw(written));
        String text = taken.getText();
        if (titleField.length() == 0) {
            titleField.setText(taken.getTitle());
        } else if (!taken.getTitle().isEmpty()) {
            text = taken.getTitle() + "\n" + text;
        }
        if (!text.isEmpty()) {
            raw.append(raw.length() == 0 ? "" : "\n\n").append(text);
            composer.setFieldText(raw);
        }
        saveDraft();
        attachMediaUris(taken.getFiles(), null);
    }

    /**
     * The title, in upstream's own field for one: the title of a topic is one line, and the field is
     * the one upstream's screens that ask for a name draw.
     */
    private EditTextBoldCursor createTitleField(Context context) {
        EditTextBoldCursor field = new EditTextBoldCursor(context) {
            @Override
            protected Theme.ResourcesProvider getResourcesProvider() {
                return resourceProvider;
            }
        };
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        field.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText, resourceProvider));
        field.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        field.setBackgroundDrawable(null);
        field.setLineColors(
                Theme.getColor(Theme.key_windowBackgroundWhiteInputField, resourceProvider),
                Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider));
        field.setMaxLines(1);
        field.setLines(1);
        field.setSingleLine(true);
        field.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        field.setInputType(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        field.setHint("标题");
        field.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_NEXT && recipientsField != null) {
                recipientsField.requestFocus();
                recipientsField.setSelection(recipientsField.length());
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_NEXT && composer != null) {
                composer.setFieldFocused();
                AndroidUtilities.showKeyboard(composer.getEditField());
                return true;
            }
            return false;
        });
        field.setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        field.setCursorSize(AndroidUtilities.dp(20));
        field.setCursorWidth(1.5f);
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable text) {
                updateComposerActions();
                saveDraft();
            }
        });
        return field;
    }

    /**
     * Who a private message goes to: a comma-separated list of usernames, which is what the site's
     * own {@code target_recipients} field takes. It is upstream's titled input, the same control the
     * title uses, and a change in it is part of the draft.
     */
    private EditTextBoldCursor createRecipientsField(Context context) {
        EditTextBoldCursor field = new EditTextBoldCursor(context) {
            @Override
            protected Theme.ResourcesProvider getResourcesProvider() {
                return resourceProvider;
            }
        };
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        field.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText, resourceProvider));
        field.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        field.setBackgroundDrawable(null);
        field.setLineColors(
                Theme.getColor(Theme.key_windowBackgroundWhiteInputField, resourceProvider),
                Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider));
        field.setMaxLines(1);
        field.setLines(1);
        field.setSingleLine(true);
        field.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        field.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        field.setHint("收件人（用逗号分隔）");
        field.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_NEXT && picking) {
                continueMessage();
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_NEXT && composer != null) {
                composer.setFieldFocused();
                AndroidUtilities.showKeyboard(composer.getEditField());
                return true;
            }
            return false;
        });
        field.setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        field.setCursorSize(AndroidUtilities.dp(20));
        field.setCursorWidth(1.5f);
        return field;
    }

    /**
     * The body, in upstream's own composer - the field a reply is written in, with the emoji panel
     * and the send button that comes with it.
     */
    private View createComposer(SizeNotifierFrameLayout parent) {
        ChatActivityEnterView view = new ArticleComposer(
                getParentActivity(), parent, resourceProvider, this::openRichEditor) {
            @Override
            public boolean sendMessage() {
                return !uploadingAttachment && !sending && super.sendMessage();
            }

            @Override
            public void hideTopView(boolean animated) {
                // Telegram hides replies before sending. This source stays attached until removed,
                // even if validation or the site refuses the message and the writer tries again.
                if (source == null || removedQuote) super.hideTopView(animated);
            }

            @Override
            protected void onChangedIslandTotalHeight(float height) {
                if (inputViews != null) {
                    inputViews.setInputBubbleHeight(Math.max(height, AndroidUtilities.dp(44)));
                    placeForm();
                }
            }
        };
        view.shouldDrawBackground = false;
        view.setMinimumHeight(AndroidUtilities.dp(51));
        view.setInAppInsetsController(inputInsets);
        view.setViewParentForEmoji(inputViews.getInAppKeyboardBubbleContainer());
        view.setAllowStickersAndGifs(false, false, false);
        composerDelegate = new SendDelegate();
        view.setDelegate(composerDelegate);
        if (uploadProgress != null) uploadProgress.cancel();
        uploadProgress = DiscourseComposerDelegate.installUploadProgress(view);
        // The composer decides the button again whenever it is laid out (a keyboard, an emoji panel,
        // a first layout), so the decision is repeated there too; the island's own height is what
        // the capsule and the insets follow.
        view.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            updateComposerActions();
            if (inputViews != null) {
                inputViews.setInputBubbleHeight(Math.max(view.getIslandTotalHeight(false), AndroidUtilities.dp(44)));
                inputViews.checkInsets();
                placeForm();
            }
        });
        composer = view;
        return view;
    }

    private void placeForm() {
        if (composerTools == null) return;
        int bottom = composerTools.updatePosition();
        android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) formScroll.getLayoutParams();
        if (params.bottomMargin != bottom) {
            params.bottomMargin = bottom;
            formScroll.setLayoutParams(params);
        }
    }

    /**
     * The composer's own paperclip: the same Telegram-shaped sheet a reply opens, over the actions
     * the site can carry. A new topic and a private message attach the way a reply does; only the
     * draft identity differs, which is the store's own key, not the sheet's.
     */
    private void openAttachmentSheet() {
        openAttachmentSheet(false);
    }

    private void openAttachmentSheet(boolean fullArticle) {
        if (getParentActivity() == null || uploadingAttachment || sending || posted || container == null) {
            return;
        }
        if (composer == null) return;
        if (attachSheet != null) attachSheet.invalidateRichUndo();
        ChatActivityEnterView owner = composer;
        int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        CharSequence raw = composer.getFieldText();
        attachSheet = new DiscourseAttachSheet(getParentActivity(), this, resourceProvider,
                new DiscourseAttachSheet.Listener() {
                    @Override
                    public void onAttachAction(DiscourseAttachSheet.Action action) {
                        NewTopicFragment.this.onAttachAction(action);
                    }

                    @Override
                    public void onAttachUris(java.util.List<android.net.Uri> uris, Runnable release) {
                        attachMediaUris(uris, release);
                    }

                }, this::insertPollRaw, DiscourseComposerMarkdown.raw(raw)) {
            @Override
            public String richAttachSeedHtml() {
                String html = super.richAttachSeedHtml();
                // Topics and private messages already have a title outside the article body.
                return html == null ? "<p></p>" : html;
            }
        };
        attachSheet.bindComposer(owner, () -> !isFinished && composer == owner && !sending && !posted
                && container != null && generation == container.getSessionCoordinator().currentRequestContext().getGeneration());
        attachSheet.init();
        if (showDialog(attachSheet) != null && fullArticle) attachSheet.openFullArticle();
    }

    /** The sheet's answer: a picker for a file or the rich editor. The poll stays in the sheet. */
    private void onAttachAction(DiscourseAttachSheet.Action action) {
        switch (action) {
            case GALLERY:
                openAttachmentPicker("image/*");
                break;
            case FILES:
                openAttachmentPicker("*/*");
                break;
            case RICH_EDITOR:
                openRichEditor();
                break;
        }
    }

    /** The system's content picker; what it answers is uploaded by [onActivityResultFragment]. */
    private void openAttachmentPicker(String mimeType) {
        if (getParentActivity() == null || uploadingAttachment) {
            return;
        }
        attachSheet.openPicker(this, PICK_ATTACHMENT_REQUEST, mimeType);
    }

    /**
     * Opens upstream's own rich editor on what is already in the field; its blocks come back here
     * as the markdown the site stores. The same entry the reply screen has, shared with the sheet.
     */
    private void openRichEditor() {
        openAttachmentSheet(true);
    }

    /**
     * The inline poll's raw, written into the body field at the caret like any other markup. The
     * sheet hands it here when its own Poll form is submitted, so the poll is written where it is
     * read instead of in a second popup.
     */
    private void insertPollRaw(String raw) {
        if (composer == null) {
            return;
        }
        io.github.baba983.nativedo.core.media.ReplyMarkupKt.insertReplyMarkup(composer.getEditField(), raw);
        updateComposerActions();
        saveDraft();
    }

    /** The picker's answer: the file is uploaded and the field gets the site's own markdown. */
    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, android.content.Intent data) {
        if (requestCode != PICK_ATTACHMENT_REQUEST || attachSheet == null) return;
        attachSheet.takePickerResult(resultCode, data);
    }

    /**
     * Uploads one readable URI into the body field - the seam a recorder or another screen can
     * drive with a locally written FileProvider URI, without faking an Activity result. A failure
     * leaves the form exactly as the reader typed it and reports the site's or the reader's error.
     */
    public void attachMediaUri(android.net.Uri uri) {
        attachMediaUri(uri, null);
    }

    /**
     * The same path for a URI the reader's keyboard committed or pasted. The upload owner copies
     * the URI into the app's cache in the background, and the IME's read grant -
     * {@code releasePermission}, a no-op for a paste - is released once those bytes are ours. A
     * form that can no longer take the file releases it without inserting anything, so the grant
     * never outlives its commit.
     */
    public void attachMediaUri(android.net.Uri uri, Runnable releasePermission) {
        attachMediaUris(uri == null ? java.util.Collections.emptyList()
                : java.util.Collections.singletonList(uri), releasePermission);
    }

    private void attachMediaUris(java.util.List<android.net.Uri> uris, Runnable releasePermission) {
        if (uris.isEmpty() || getParentActivity() == null || container == null || composer == null
                || uploadingAttachment || sending || posted || destroyed || isFinished) {
            if (releasePermission != null) releasePermission.run();
            return;
        }
        ChatActivityEnterView owner = composer;
        DiscourseAttachmentUpload.upload(getParentActivity(), container, uris, releasePermission, uploadProgress,
                new DiscourseAttachmentUpload.Sink() {
                    @Override
                    public boolean isActive() {
                        return !isFinished && !destroyed && composer == owner;
                    }

                    @Override
                    public void onUploadingChanged(boolean uploading) {
                        uploadingAttachment = uploading;
                        composer.sendButtonContainer.setVisibility(uploading ? View.GONE : View.VISIBLE);
                        updateComposerActions();
                    }

                    @Override
                    public void onUploaded(String markup) {
                        io.github.baba983.nativedo.core.media.ReplyMarkupKt.insertReplyMarkup(
                                composer.getEditField(), markup);
                        saveDraft();
                    }

                    @Override
                    public void onUploadFailed(Throwable error) {
                        showError("上传失败", error);
                    }
                });
    }

    /**
     * The site's categories, for the row to choose from. A failure leaves the row saying that no
     * category can be chosen, which is also what the send button reads.
     */
    private void loadCategories() {
        DiscourseLoader.INSTANCE.categories(container,
                loaded -> {
                    categories.clear();
                    for (CategorySummary loadedCategory : loaded) {
                        if (loadedCategory.getParentCategoryId() == null) {
                            categories.add(loadedCategory);
                        }
                    }
                    showCategory();
                    applyPendingCategory();
                    return kotlin.Unit.INSTANCE;
                },
                error -> {
                    FileLog.e("new topic categories failed", error);
                    return kotlin.Unit.INSTANCE;
                });
    }

    /** The site's categories in the searchable sheet the home's tag filter uses, with their colors. */
    private void pickCategory() {
        if (getParentActivity() == null || categories.isEmpty()) {
            return;
        }
        showDialog(SearchPickerSheet.forCategories(this, categories, category, picked -> {
            if (category != null && category.getId() == picked.getId()) return;
            category = picked;
            pendingCategoryId = null;
            showCategory();
            updateComposerActions();
            saveDraft();
            refreshTagRequirement(true);
        }));
    }

    private void refreshTagRequirement(boolean changedCategory) {
        // Suggestions are additions, not a verdict on tags already in the draft.
        int asked = ++tagRequest;
        showTags("正在读取标签…");
        DiscourseLoader.INSTANCE.topicTags(container, "", category.getId(), TopicTagsSheet.tagIds(tags), choices -> {
            if (!destroyed && asked == tagRequest) {
                String rule = TopicTagsSheet.requirement(choices);
                showTags(rule != null ? rule : changedCategory && !tags.isEmpty() ? "请核对标签" : "标签");
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!destroyed && asked == tagRequest) showTags("标签读取失败，点此重试");
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The tags the site lets this topic have, several at once; the draft follows every choice. */
    private void pickTags() {
        if (getParentActivity() == null || container == null) {
            return;
        }
        // A restored category stands for itself until the site's list arrives.
        Integer categoryId = category == null ? pendingCategoryId : (Integer) category.getId();
        showDialog(new TopicTagsSheet(this, container, categoryId, tags, chosen -> {
            tags = chosen;
            showTags();
            saveDraft();
        }, rule -> {
            if (destroyed) return;
            tagRequest++;
            showTags(rule == null ? "标签" : rule);
        }));
    }

    private void showTags() {
        tagRequest++;
        showTags("标签");
    }

    private void showTags(String label) {
        StringBuilder names = new StringBuilder();
        for (Tag tag : tags) {
            names.append(names.length() == 0 ? "#" : " #").append(tag.getName());
        }
        CharSequence value = tags.isEmpty() ? "选择标签" : names;
        if (tagHint != null) {
            tagsRow.setText(value, true);
            tagHint.setText(label);
            tagHint.setVisibility("标签".equals(label) ? View.GONE : View.VISIBLE);
        } else {
            tagsRow.setTextAndValue(label, value, true);
        }
    }

    /** What the row says: the site's name and color, or that there is nothing chosen yet. */
    private void showCategory() {
        if (categoryRow == null) {
            return;
        }
        CharSequence value = category != null ? CategoryLabels.of(category)
                : categories.isEmpty() ? "无法读取分类" : "选择分类";
        if (editing == null) {
            categoryRow.setText(value, true);
        } else {
            categoryRow.setTextAndValue("分类", value, true);
        }
    }

    /**
     * The key a new-topic draft is stored under: the site and the account. There is no topic id
     * yet, so the whole form is one draft per reader, the way the site keeps it.
     */
    private NewTopicDraftKey draftKey() {
        if (formDraftKey != null) {
            return formDraftKey;
        }
        String username = "";
        if (container != null) {
            SessionSnapshot snapshot = container.getSessionStore().snapshot();
            if (snapshot != null) {
                username = snapshot.getUsername();
            }
        }
        return formDraftKey = new NewTopicDraftKey(
                container == null ? "" : container.getBaseUrl(), username, siteDraftKey());
    }

    private String siteDraftKey() {
        return siteDraft == null ? "" : siteDraft.getKey();
    }

    /**
     * The key a private-message draft is stored under: the site, the account and the person the form
     * was opened for, so what was written to one never appears in a message to another. A message to
     * this same person begun from a form opened for nobody is still that one draft.
     */
    private PrivateMessageDraftKey pmDraftKey() {
        if (pmDraftKey != null) {
            return pmDraftKey;
        }
        String username = "";
        if (container != null) {
            SessionSnapshot snapshot = container.getSessionStore().snapshot();
            if (snapshot != null) {
                username = snapshot.getUsername();
            }
        }
        String baseUrl = container == null ? "" : container.getBaseUrl();
        if (source != null) {
            return pmDraftKey = new PrivateMessageDraftKey(baseUrl, username, initialRecipient, "", source.getDraftId());
        }
        PrivateMessageDraftKey unaddressed = new PrivateMessageDraftKey(baseUrl, username, "", siteDraftKey());
        if (initialRecipient == null || container == null) {
            return pmDraftKey = unaddressed;
        }
        PrivateMessageDraftKey addressed = new PrivateMessageDraftKey(baseUrl, username, initialRecipient, "");
        PrivateMessageDraft begun = container.getTopicReplyDraftStore().loadPrivateMessage(unaddressed);
        boolean same = PrivateMessageDraftKey.sameRecipients(initialRecipient, begun.getRecipients())
                && !(begun.getTitle().trim().isEmpty() && begun.getRaw().trim().isEmpty())
                && container.getTopicReplyDraftStore().loadPrivateMessage(addressed).equals(new PrivateMessageDraft());
        return pmDraftKey = same ? unaddressed : addressed;
    }

    /** Puts the form back: the title, the body, and the recipients (or the category) it carried. */
    private void loadDraft() {
        if (container == null) {
            return;
        }
        restoringDraft = true;
        try {
            if (editing != null) {
                titleField.setText(editing.getTitle());
                if (categoryRow != null) {
                    pendingCategoryId = editing.getCategoryId();
                    tags = new ArrayList<>(editing.getTags());
                    showTags();
                    applyPendingCategory();
                }
                return;
            }
            if (privateMessageMode) {
                PrivateMessageDraft draft = container.getTopicReplyDraftStore().loadPrivateMessage(pmDraftKey());
                if (siteDraft != null && draft.equals(new PrivateMessageDraft())) {
                    draft = (PrivateMessageDraft) siteDraftForm;
                }
                pendingCategoryId = null;
                if (initialRecipient != null && (!PrivateMessageDraftKey.sameRecipients(initialRecipient, draft.getRecipients())
                        || emptySourceDraft(draft))) {
                    draft = new PrivateMessageDraft();
                }
                removedQuote = source != null && draft.getRemovedQuote();
                String title = draft.getTitle();
                if (initialRecipient != null && draft.equals(new PrivateMessageDraft()) && shared == null) {
                    title = source == null ? defaultMessageTitle(initialRecipient) : source.getTitle();
                } else if (initialRecipient != null && title.equals(defaultMessageTitle(draft.getRecipients()))) {
                    title = defaultMessageTitle(initialRecipient);
                }
                titleField.setText(title);
                if (recipientsField != null) recipientsField.setText(draft.getRecipients());
                if (composer != null && !draft.getRaw().isEmpty()) {
                    composer.setFieldText(draft.getRaw());
                }
                updateComposerActions();
                return;
            }
            NewTopicDraft draft = container.getTopicReplyDraftStore().loadNewTopic(draftKey());
            if (siteDraft != null && draft.equals(new NewTopicDraft())) {
                draft = (NewTopicDraft) siteDraftForm;
            }
            pendingCategoryId = draft.getCategoryId();
            tags = new ArrayList<>(draft.getTags());
            showTags();
            if (titleField != null && !draft.getTitle().isEmpty()) {
                titleField.setText(draft.getTitle());
            }
            if (composer != null && !draft.getRaw().isEmpty()) {
                composer.setFieldText(draft.getRaw());
            }
        } finally {
            restoringDraft = false;
        }
        applyPendingCategory();
        updateComposerActions();
    }

    /** The saved category, once the site's own list has arrived to find it in. */
    private void applyPendingCategory() {
        if (pendingCategoryId == null || categories.isEmpty()) {
            return;
        }
        for (CategorySummary candidate : categories) {
            if (candidate.getId() == pendingCategoryId) {
                category = candidate;
                pendingCategoryId = null;
                showCategory();
                if (!destroyed && editing == null) refreshTagRequirement(false);
                return;
            }
        }
    }

    /** Writes the form down; a restore does not write, and a category-less form still saves. */
    private void saveDraft() {
        if (container == null || restoringDraft || posted || editing != null || picking || titleField == null
                || (privateMessageMode && initialRecipient == null && messageRecipients == null)) {
            return;
        }
        sentDraft = null;
        saveDraft(composer == null || composer.getFieldText() == null
                ? "" : DiscourseComposerMarkdown.raw(composer.getFieldText()));
    }

    private boolean emptySourceDraft(PrivateMessageDraft draft) {
        return source != null && draft.getRaw().trim().isEmpty()
                && (draft.getTitle().trim().isEmpty() || draft.getTitle().equals(defaultMessageTitle(initialRecipient))
                || draft.getTitle().equals(source.getTitle()));
    }

    private void saveDraft(String raw) {
        String title = titleField == null ? "" : titleField.getText().toString();
        if (privateMessageMode) {
            String recipients = initialRecipient != null ? initialRecipient : messageRecipients.value();
            PrivateMessageDraft draft = new PrivateMessageDraft(title, recipients, raw, removedQuote);
            // Unchanged, it is the site's to keep; a copy here would hide what the web does to it next.
            container.getTopicReplyDraftStore().savePrivateMessage(
                    pmDraftKey(), draft.equals(siteDraftForm) || emptySourceDraft(draft) ? new PrivateMessageDraft() : draft);
            return;
        }
        // A restored category counts before the site's list has arrived to name it.
        Integer categoryId = category == null ? pendingCategoryId : (Integer) category.getId();
        NewTopicDraft draft = new NewTopicDraft(title, categoryId, raw, tags);
        container.getTopicReplyDraftStore().saveNewTopic(
                draftKey(), draft.equals(siteDraftForm) ? new NewTopicDraft() : draft);
    }

    private Object storedDraft() {
        return privateMessageMode ? container.getTopicReplyDraftStore().loadPrivateMessage(pmDraftKey())
                : container.getTopicReplyDraftStore().loadNewTopic(draftKey());
    }

    private void beginSend(String raw) {
        sending = true;
        if (quotePanel != null) quotePanel.setCancelEnabled(false);
        // Upstream just emptied the field. Persist the submitted body once, not over later edits.
        saveDraft(raw);
        sentDraft = storedDraft();
        updateComposerActions();
    }

    /** A reopened form can have changed the same key even after this fragment was destroyed. */
    private boolean finishSend() {
        sending = false;
        if (quotePanel != null && !destroyed) quotePanel.setCancelEnabled(true);
        boolean unchanged = sentDraft != null && sentDraft.equals(storedDraft());
        sentDraft = null;
        return unchanged;
    }

    /** Only a write the site accepted earns this; a failure keeps the form for the next press. */
    private void clearDraft() {
        if (container == null) {
            return;
        }
        if (siteDraft != null) {
            final android.app.Activity host = getParentActivity();
            DiscourseLoader.INSTANCE.deleteDraft(container, siteDraft, () -> {
                onSiteDraftChanged.run();
                return kotlin.Unit.INSTANCE;
            }, error -> {
                FileLog.e("posted draft was not removed", error);
                noteOutcome(host, org.telegram.messenger.R.raw.error, "已发出，但网页上的草稿还在，请手动删除");
                return kotlin.Unit.INSTANCE;
            });
        }
        if (privateMessageMode) {
            container.getTopicReplyDraftStore().savePrivateMessage(
                    pmDraftKey(), new PrivateMessageDraft("", "", ""));
            return;
        }
        container.getTopicReplyDraftStore().saveNewTopic(draftKey(), new NewTopicDraft());
    }

    /**
     * Puts what the reader changed back on the site as the form goes away. The phone's copy stays
     * until the site has taken it, so a refused or lost save is offered again from the draft list.
     */
    private void saveSiteDraft(android.app.Activity host) {
        if (siteDraft == null || container == null || posted || sending) {
            return;
        }
        final io.github.baba983.nativedo.feature.topic.data.TopicReplyDraftStore store =
                container.getTopicReplyDraftStore();
        final SiteDraft changed;
        final java.util.function.BooleanSupplier stillThis;
        final Runnable forget;
        final String account;
        if (privateMessageMode) {
            PrivateMessageDraftKey key = pmDraftKey();
            PrivateMessageDraft kept = store.loadPrivateMessage(key);
            if (kept.equals(new PrivateMessageDraft())) {
                return;
            }
            account = key.getUsername();
            changed = siteDraft.withForm(kept.getTitle(), kept.getRaw(), null, new ArrayList<>(), kept.getRecipients());
            stillThis = () -> store.loadPrivateMessage(key).equals(kept);
            forget = () -> store.savePrivateMessage(key, new PrivateMessageDraft());
        } else {
            NewTopicDraftKey key = draftKey();
            NewTopicDraft kept = store.loadNewTopic(key);
            if (kept.equals(new NewTopicDraft())) {
                return;
            }
            account = key.getUsername();
            changed = siteDraft.withForm(kept.getTitle(), kept.getRaw(), kept.getCategoryId(), kept.getTags(), "");
            stillThis = () -> store.loadNewTopic(key).equals(kept);
            forget = () -> store.saveNewTopic(key, new NewTopicDraft());
        }
        if (!senderMatches(account)) {
            return;
        }
        final Runnable onChanged = onSiteDraftChanged;
        DiscourseLoader.INSTANCE.saveDraft(container, changed, () -> {
            if (stillThis.getAsBoolean()) {
                forget.run();
            }
            onChanged.run();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            FileLog.e("draft was not saved to the site", error);
            noteOutcome(host, org.telegram.messenger.R.raw.error, "改动存在手机上，没有同步到网页");
            return kotlin.Unit.INSTANCE;
        });
    }

    private boolean topicChanged() {
        return editing != null && !posted
                && (!editing.getTitle().equals(titleField.getText().toString().trim())
                || chosenCategory() != editing.getCategoryId() || tagsChanged());
    }

    /** The category as the row has it, or the topic's own until the site's list names it. */
    private int chosenCategory() {
        return category == null ? editing.getCategoryId() : category.getId();
    }

    private boolean tagsChanged() {
        java.util.Set<Long> before = new java.util.HashSet<>();
        java.util.Set<Long> now = new java.util.HashSet<>();
        for (Tag tag : editing.getTags()) {
            before.add(tag.getId());
        }
        for (Tag tag : categoryRow == null ? editing.getTags() : tags) {
            now.add(tag.getId());
        }
        return !before.equals(now);
    }

    /** Sends what changed; a refusal keeps the form, with the site's reason. */
    private void saveTopic() {
        if (sending) {
            return;
        }
        if (!topicChanged()) {
            finishFragment();
            return;
        }
        String title = titleField.getText().toString().trim();
        if (title.isEmpty()) {
            showError("还不能保存", new java.io.IOException("请先填写标题"));
            return;
        }
        sending = true;
        final int categoryId = chosenCategory();
        final List<Tag> chosen = tagsChanged() ? tags : editing.getTags();
        DiscourseLoader.INSTANCE.editTopic(container, editing, title,
                categoryId == editing.getCategoryId() ? null : categoryId, tagsChanged() ? chosen : null, cleaned -> {
            sending = false;
            posted = true;
            onEdited.accept(editing.withEdit(cleaned, categoryId, chosen));
            if (!destroyed) {
                finishFragment();
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            sending = false;
            if (!destroyed) {
                showError("没有保存", error);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    @Override
    public boolean canBeginSlide() {
        return super.canBeginSlide() && (composerTools == null || composerTools.canBeginSlide());
    }

    /** A swipe would drop the changes without the question Back asks. */
    @Override
    public boolean isSwipeBackEnabled(android.view.MotionEvent event) {
        return !topicChanged() && super.isSwipeBackEnabled(event);
    }

    @Override
    public boolean dismissDialogOnPause(android.app.Dialog dialog) {
        return dialog != attachSheet && super.dismissDialogOnPause(dialog);
    }

    /** The reader is leaving: the form is written down and the composer told, as a chat screen does. */
    @Override
    public void onPause() {
        super.onPause();
        if (attachSheet != null) attachSheet.onPause();
        // During a send, either the submitted form or its subsequent edits are already stored.
        if (!sending) saveDraft();
        if (composerTools != null) {
            composerTools.onPause();
        }
        if (composer != null) {
            composer.onPause();
        }
    }

    /** The microphone permission answer; the recording host waits for it before a second request. */
    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (attachSheet != null) attachSheet.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (composerTools != null) {
            composerTools.onPermissionResult(requestCode);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (attachSheet != null) attachSheet.onResume();
        if (composer != null) {
            composer.onResume();
        }
        if (composerTools != null) {
            composerTools.onResume();
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (composerTools != null && composerTools.onBackPressed(invoked)) {
            return false;
        }
        if (topicChanged()) {
            if (invoked) {
                showDialog(new AlertDialog.Builder(getParentActivity(), resourceProvider)
                        .setTitle("放弃修改？")
                        .setMessage("改过的内容还没有保存。")
                        .setPositiveButton("放弃", (dialog, which) -> finishFragment())
                        .setNegativeButton("继续编辑", null)
                        .create());
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    @Override
    public void onFragmentDestroy() {
        if (tagHint != null) Bulletin.removeDelegate(this);
        if (messageRecipients != null) messageRecipients.destroy();
        if (uploadProgress != null) uploadProgress.cancel();
        if (inputInsets != null) {
            if (getParentActivity() instanceof NativeDoActivity) {
                ((NativeDoActivity) getParentActivity()).getRootAnimatedInsetsListener()
                        .unsubscribeFromWindowInsetsAnimation(inputInsets);
            }
            inputInsets.reset();
        }
        // A write that has not landed yet must not be written into a screen that is gone.
        destroyed = true;
        if (!sending) saveDraft();
        saveSiteDraft(getParentActivity());
        if (attachSheet != null) {
            attachSheet.invalidateRichUndo();
            attachSheet.dismissInternal();
            attachSheet = null;
        }
        if (composerTools != null) {
            composerTools.onDestroy();
            composerTools = null;
        }
        if (composer != null) {
            composer.onDestroy();
            composer = null;
            uploadProgress = null;
        }
        inputViews = null;
        formScroll = null;
        super.onFragmentDestroy();
        if (afterClose != null) {
            afterClose.run();
            afterClose = null;
        }
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    public EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {
        return EdgeToEdgeSupportMode.FULL;
    }

    @Override
    public boolean drawEdgeNavigationBar() {
        return false;
    }

    @Override
    public androidx.core.view.WindowInsetsCompat onInsetsInternal(@androidx.annotation.NonNull View view,
            @androidx.annotation.NonNull androidx.core.view.WindowInsetsCompat insets) {
        androidx.core.graphics.Insets bars = AndroidUtilities.getDefaultWindowInsets(insets, false);
        onInsets(bars.left, bars.top, bars.right, bars.bottom);
        if (inputInsets != null) {
            inputInsets.setInsets(insets);
        }
        return androidx.core.view.WindowInsetsCompat.CONSUMED;
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        super.onInsets(left, top, right, bottom);
        if (inputViews != null) {
            inputViews.checkInsets();
        }
    }

    /**
     * The composer's own state, decided the way the reply box decides it: the button is the send
     * arrow while the body has something in it and this client's own microphone while it is empty.
     * A topic needs more than a body, so what is missing is said when the press happens rather than
     * by a button that never appears.
     */
    private void updateComposerActions() {
        if (composer == null || uploadingAttachment) {
            return;
        }
        boolean hasText = composer.getEditField() != null
                && composer.getEditField().length() > 0;
        // Telegram hides the island's paperclip when Send replaces it.
        if (topicAttachButton != null) topicAttachButton.setVisibility(hasText ? View.VISIBLE : View.GONE);
        boolean hasMicrophone = composerTools != null && composerTools.isVoiceReady();
        View button = composer.getSendButton();
        if (button == null) {
            return;
        }
        int wanted = hasText || hasMicrophone ? View.VISIBLE : View.GONE;
        if (button.getVisibility() != wanted) {
            button.setVisibility(wanted);
        }
        // The field's own decision runs last, and it is upstream's: it is the same call it makes on
        // every change, and it is what puts the send arrow (or this client's microphone, when the
        // field is empty) in the button. Written the other way round, a change that arrives in one
        // piece - a pasted body, a restored draft - leaves the button drawn from the state before it.
        composer.checkSendButton(false);
    }

    /**
     * What the site is told: the title from the field, the category chosen, and the body as the
     * composer handed it over.
     *
     * <p>The body comes from the press, not from the field: upstream empties the field before it
     * asks its delegate to send - the message it passes is the text the reader wrote - so reading the
     * field here would post an empty topic.</p>
     */
    private void send(CharSequence message) {
        if (container == null || sending) {
            return;
        }
        if (attachSheet != null) attachSheet.invalidateRichUndo();
        String title = titleField == null ? "" : titleField.getText().toString().trim();
        String raw = DiscourseComposerMarkdown.raw(message).trim();
        if (raw.isEmpty()) {
            return;
        }
        if (privateMessageMode) {
            sendPrivateMessage(title, raw);
            return;
        }
        // A topic needs three things and the composer only knows the body, so a press that is missing
        // one of the other two says which, rather than doing nothing.
        String missing = title.isEmpty() ? "标题" : category == null ? "分类" : null;
        if (missing != null) {
            composer.setFieldText(raw);
            showError("还不能发帖", new java.io.IOException("请先填写" + missing));
            return;
        }
        final android.app.Activity host = getParentActivity();
        beginSend(raw);
        DiscourseLoader.INSTANCE.newTopic(container, title, category.getId(), raw, TopicTagsSheet.tagIds(tags), created -> {
            if (finishSend()) {
                onTopicCreated(host, created == null);
            } else {
                noteOutcome(host, org.telegram.messenger.R.raw.contact_check,
                        created == null ? "已提交，等待审核" : "帖子已发出");
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!finishSend()) {
                noteOutcome(host, org.telegram.messenger.R.raw.error, "帖子没有发出：" + TopicLoadFailure.textOf(error));
                return kotlin.Unit.INSTANCE;
            }
            if (destroyed) {
                // The form was stored as the writer left, body included.
                noteOutcome(host, org.telegram.messenger.R.raw.error, "帖子没有发出，已存为草稿");
                return kotlin.Unit.INSTANCE;
            }
            if (composer != null) {
                composer.setFieldText(raw);
            }
            saveDraft();
            updateComposerActions();
            showError("发帖失败", error);
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * A private message goes the same route a topic does - {@code POST /posts.json} - with its
     * recipients and the {@code private_message} archetype in place of a category. The site owns the
     * permission check: a reader who may not message one of the recipients is refused with the
     * site's own words, and nothing is treated as sent. The sender is read from the authenticated
     * session at the press, and a completion that arrives after the account changed (or after this
     * screen is gone) is dropped rather than written into the next account's screen.
     */
    private void sendPrivateMessage(String title, String raw) {
        String recipients = initialRecipient != null ? initialRecipient : messageRecipients.value().trim();
        String missing = title.isEmpty() ? "标题" : recipients.isEmpty() ? "收件人" : null;
        if (missing != null) {
            composer.setFieldText(raw);
            showError("还不能发送", new java.io.IOException("请先填写" + missing));
            return;
        }
        final String sender = pmDraftKey().getUsername();
        if (sender.isEmpty() || !senderMatches(sender)) {
            composer.setFieldText(raw);
            saveDraft();
            showError("还不能发送", new java.io.IOException("账号已改变，请重新打开私信编辑器"));
            return;
        }
        final int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        final android.app.Activity host = getParentActivity();
        beginSend(raw);
        String body = source == null || removedQuote ? raw : source.body(container.getBaseUrl(), recipients, raw);
        PrivateMessagesLoader.INSTANCE.send(container, title, recipients, body, created -> {
            boolean unchanged = finishSend();
            if (!senderMatches(sender)
                    || generation != container.getSessionCoordinator().currentRequestContext().getGeneration()) {
                return kotlin.Unit.INSTANCE;
            }
            if (!unchanged) {
                noteOutcome(host, org.telegram.messenger.R.raw.contact_check,
                        created == null ? "已提交，等待审核" : "私信已发出");
            } else if (destroyed || isFinishing() || isRemovingFromStack() || !isLastFragment()) {
                // Back has handed the picker to the reader again. Only retire this submitted draft.
                posted = true;
                clearDraft();
            } else {
                if (picker != null) picker.removeSelfFromStack();
                if (created == null) onTopicCreated(host, true);
                else onPrivateMessageCreated(created);
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            boolean unchanged = finishSend();
            if (!senderMatches(sender)
                    || generation != container.getSessionCoordinator().currentRequestContext().getGeneration()) {
                return kotlin.Unit.INSTANCE;
            }
            if (!unchanged) {
                noteOutcome(host, org.telegram.messenger.R.raw.error, "私信没有发出：" + TopicLoadFailure.textOf(error));
                return kotlin.Unit.INSTANCE;
            }
            if (destroyed) {
                noteOutcome(host, org.telegram.messenger.R.raw.error, "私信没有发出，已存为草稿");
                return kotlin.Unit.INSTANCE;
            }
            if (composer != null) {
                composer.setFieldText(raw);
            }
            saveDraft();
            updateComposerActions();
            showError("发送失败", error);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The signed-in username, or the empty string when there is no usable session. */
    private String sessionUsername() {
        if (container == null) {
            return "";
        }
        SessionSnapshot snapshot = container.getSessionStore().snapshot();
        if (snapshot == null) {
            return "";
        }
        String username = snapshot.getUsername();
        return username == null ? "" : username;
    }

    /** Whether the account a write was sent for is still the signed-in one. */
    private boolean senderMatches(String sender) {
        return sender.equals(sessionUsername());
    }

    /**
     * The site made the topic for the message. A private message has no list the writer came from -
     * it can start from a profile or the inbox - so the created topic is opened directly, the way a
     * notification's own topic is, and this screen is replaced rather than left behind it.
     */
    private void onPrivateMessageCreated(CreatedTopic created) {
        posted = true;
        if (composer != null) {
            composer.setFieldText("");
        }
        clearDraft();
        String typed = titleField == null ? "" : titleField.getText().toString().trim();
        String topicTitle = created.getTitle().isEmpty() ? typed : created.getTitle();
        TopicFragment topic = TopicFragment.forTopic(created.getTopicId(), topicTitle);
        if (getParentActivity() instanceof NativeDoActivity) {
            ((NativeDoActivity) getParentActivity()).replace(topic);
        } else {
            presentFragment(topic);
            finishFragment();
        }
    }

    /**
     * The topic is the site's now: this screen has nothing left to do, and the list the reader came
     * from reloads as it comes back - the new topic is the newest thing on it. A topic or message
     * [heldForReview] is not on any list yet, so the reader is told it was taken.
     */
    private void onTopicCreated(android.app.Activity host, boolean heldForReview) {
        posted = true;
        if (composer != null) {
            composer.setFieldText("");
        }
        // The topic is the site's now; the draft it came from is not.
        clearDraft();
        if (heldForReview) {
            Runnable note = () -> noteOutcome(
                    host, org.telegram.messenger.R.raw.contact_check, "已提交，等待审核");
            if (destroyed) {
                note.run();
            } else {
                afterClose = note;
            }
        }
        if (!destroyed) {
            finishFragment();
        }
    }

    /** Says how a write ended on whatever screen is in front, since this one is gone or closing. */
    private static void noteOutcome(android.app.Activity host, int iconRawId, String text) {
        if (host instanceof NativeDoActivity) {
            ((NativeDoActivity) host).showNote(iconRawId, text);
        }
    }

    private void showError(String title, Throwable error) {
        if (getParentActivity() == null) {
            return;
        }
        FileLog.e(title, error);
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(title);
        builder.setMessage(TopicLoadFailure.textOf(error));
        builder.setPositiveButton("好", null);
        showDialog(builder.create());
    }

    /** The title, the composer and the row, as the render harness drives them. */
    EditTextBoldCursor titleField() {
        return titleField;
    }

    TextSettingsCell categoryRow() {
        return categoryRow;
    }

    /** The recipients field of a private message, for the harness; null on a public new topic. */
    EditTextBoldCursor recipientsField() {
        return recipientsField;
    }

    /** Whether this form writes a private message; the composer's own mode, for a screen test. */
    boolean isPrivateMessageMode() {
        return privateMessageMode;
    }

    /** The screen's own voice host, so a test drives the real record/review/upload contract. */
    ComposerVoiceController voiceControllerForTest() {
        return composerTools == null ? null : composerTools.getVoice();
    }

    /** What the composer tells us; the two messages this screen has an answer for. */
    private class SendDelegate extends DiscourseComposerDelegate {

        @Override
        public void onMessageSend(CharSequence message, boolean notify, int scheduleDate, int scheduleRepeatPeriod, long payStars) {
            send(message);
        }

        @Override
        public void onTextChanged(CharSequence text, boolean bigChange, boolean fromDraft) {
            if (attachSheet != null) attachSheet.invalidateRichUndo();
            updateComposerActions();
            saveDraft();
        }

        @Override
        public void onWindowSizeChanged(int size) {
            updateComposerActions();
        }

        /** The paperclip opens the shared attachment sheet, the same one a reply opens. */
        @Override
        public void didPressAttachButton() {
            openAttachmentSheet();
        }

        /** A keyboard's GIF/sticker commit or a pasted image is an attachment, never a Telegram photo. */
        @Override
        public void onComposerMediaInput(android.net.Uri uri, Runnable releasePermission) {
            attachMediaUri(uri, releasePermission);
        }
    }
}
