package io.github.baba983.nativedo.settings;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import org.telegram.messenger.FileLog;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ManageChatUserCell;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.UserPreferences;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.core.session.SessionSnapshot;
import io.github.baba983.nativedo.profile.ProfileFragment;
import io.github.baba983.nativedo.sessionui.SessionUi;

/**
 * A linux.do preference page drawn the way Telegram draws its own settings sub-pages: a
 * {@code UniversalRecyclerView} of upstream's cells, section headers over shadow lines, check
 * rows for switches and value rows whose tap opens the choice dialog.
 *
 * <p>There is no upstream screen to host here. Telegram's Notifications and Privacy pages read
 * the Telegram account through {@code MessagesController}/{@code ContactsController} - its chats,
 * its blocked peers, its account RPCs - and this client has none of that behind it. What the
 * reader actually changes on linux.do is a set of per-account options, which the site serves from
 * {@code GET /u/{username}.json}'s {@code user_option} and writes back through
 * {@code PUT /u/{username}.json}; this screen draws exactly those options, with the site's own
 * enum values, so a switch flips the same value the site's own preferences page flips.</p>
 */
public class PreferencesFragment extends BaseFragment {

    /** The reader's notification and tracking options: what linux.do tells them about. */
    public static final int MODE_NOTIFICATIONS = 0;
    /** The reader's profile visibility and private-message options. */
    public static final int MODE_PRIVACY = 1;
    /** Where the reader is signed in, from {@code user_auth_tokens}, with sign-out per device. */
    public static final int MODE_DEVICES = 2;

    private static final int ROW_LOADING = 1;
    private static final int ROW_RETRY = 2;
    private static final int ROW_LIKE_FREQUENCY = 10;
    private static final int ROW_LINKED_POSTS = 11;
    private static final int ROW_REPLY_LEVEL = 12;
    private static final int ROW_AUTO_TRACK = 13;
    private static final int ROW_NEW_TOPIC = 14;
    private static final int ROW_HIDE_PROFILE = 20;
    private static final int ROW_ALLOW_PM = 21;
    private static final int ROW_ADD_MUTED = 40;
    private static final int ROW_ADD_IGNORED = 41;
    private static final int ROW_MUTED_USER = 42;
    private static final int ROW_IGNORED_USER = 43;
    private static final int ROW_DEVICE = 9000;
    private static final int ROW_EMAIL_LEVEL = 30;
    private static final int ROW_EMAIL_MESSAGES = 31;
    private static final int ROW_DIGEST = 32;

    /*
     * The site's own enums, not re-numbered: UserOption::like_notification_frequency_type,
     * NotificationLevels, and the preference arrays of Discourse's tracking preferences page.
     */
    private static final int[] LIKE_FREQUENCY_VALUES = {0, 1, 2, 3};
    private static final String[] LIKE_FREQUENCY_LABELS = {"总是", "首次及每日摘要", "仅首次", "从不"};
    private static final int[] REPLY_LEVEL_VALUES = {3, 2, 1};
    private static final String[] REPLY_LEVEL_LABELS = {"关注话题", "跟踪话题", "不做任何事"};
    private static final int[] AUTO_TRACK_VALUES = {-1, 0, 30000, 60000, 120000, 180000, 240000, 300000, 600000};
    private static final String[] AUTO_TRACK_LABELS =
            {"从不", "立即", "30 秒后", "1 分钟后", "2 分钟后", "3 分钟后", "4 分钟后", "5 分钟后", "10 分钟后"};
    private static final int[] NEW_TOPIC_VALUES = {-1, 1440, 2880, 10080, 20160, -2};
    private static final String[] NEW_TOPIC_LABELS =
            {"尚未查看的", "1 天内的", "2 天内的", "1 周内的", "2 周内的", "我上次访问后的"};
    /* UserOption.email_level_types and DigestEmailSiteSetting, with 0 standing for "never". */
    private static final int[] EMAIL_LEVEL_VALUES = {0, 1, 2};
    private static final String[] EMAIL_LEVEL_LABELS = {"总是", "仅在我离开时", "从不"};
    private static final int[] DIGEST_VALUES = {30, 60, 1440, 10080, 43200, 259200, 0};
    /*
     * The ignore lengths of the site's own ignore dialog (its time shortcuts), in days; the
     * site requires a date, and its "forever" is a date a thousand years out.
     */
    private static final int[] IGNORE_DAYS = {14, 30, 90, 180, 365, 365250};
    private static final String[] IGNORE_LABELS = {"两周", "一个月", "三个月", "半年", "一年", "永久"};
    private static final String[] DIGEST_LABELS =
            {"每 30 分钟", "每小时", "每天", "每周", "每月", "每六个月", "从不"};

    private final int mode;
    private AppContainer container;
    private String username = "";
    private kotlinx.coroutines.Job sessionObserver;
    private UserPreferences preferences;
    private final Map<String, String> pendingFields = new LinkedHashMap<>();
    private boolean loading = true;
    private boolean failed;

    private UniversalRecyclerView listView;

    /** The day/night switch recolors this page in place, the way it does the settings tab. */
    private final org.telegram.messenger.NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> {
                if (id != org.telegram.messenger.NotificationCenter.needSetDayNightTheme) {
                    return;
                }
                if (listView != null && listView.adapter != null) {
                    listView.adapter.update(false);
                }
                if (simpleActionBar != null) {
                    simpleActionBar.updateColors();
                    simpleActionBar.invalidate();
                }
                if (fragmentView != null) {
                    fragmentView.invalidate();
                }
            };

    public PreferencesFragment(int mode) {
        this.mode = mode;
    }

    /** Upstream's simple glass header, the same one its settings sub-pages use. */
    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected View createView(Context context) {
        setHasOwnBackground(true);
        container = NativeDo.container(getParentActivity());
        SessionSnapshot reader = container == null ? null : container.getSessionStore().snapshot();
        if (username.isEmpty() && reader != null) {
            username = reader.getUsername();
            sessionObserver = SessionUi.observe(container, state -> {
                if (state == AppSessionState.Anonymous.INSTANCE || !sameReader()) finishFragment();
                return kotlin.Unit.INSTANCE;
            });
        }

        simpleActionBar.setTitle(mode == MODE_NOTIFICATIONS ? "通知" : mode == MODE_DEVICES ? "登录设备" : "隐私");
        simpleActionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        simpleActionBar.setActionBarMenuOnItemClick(new org.telegram.ui.ActionBar.ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });
        simpleActionBar.setBackground(null);

        listView = new UniversalRecyclerView(this,
                (items, adapter) -> fillItems(items),
                (item, view, position, x, y) -> onClick(item),
                (item, view, position, x, y) -> showUserMenu(item, view));
        listView.setRecyclerListener(holder -> {
            if (holder.itemView instanceof ManageChatUserCell) {
                ((ManageChatUserCell) holder.itemView).recycle();
            }
        });
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        listView.setVerticalScrollBarEnabled(false);

        FrameLayout contentView = new FrameLayout(context);
        contentView.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL));
        fragmentView = contentView;
        load();

        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        return fragmentView;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    private boolean sameReader() {
        SessionSnapshot reader = container == null ? null : container.getSessionStore().snapshot();
        return !isFinished && reader != null && !username.isEmpty() && username.equals(reader.getUsername());
    }

    private void load() {
        if (!sameReader()) {
            loading = false;
            failed = true;
            notifyRowsChanged();
            return;
        }
        loading = true;
        failed = false;
        notifyRowsChanged();
        PreferencesLoader.INSTANCE.load(container, username, loaded -> {
            if (!sameReader()) return kotlin.Unit.INSTANCE;
            preferences = loaded;
            loading = false;
            failed = false;
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!sameReader()) return kotlin.Unit.INSTANCE;
            FileLog.e("preferences load failed", error);
            loading = false;
            failed = true;
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        });
    }

    private void notifyRowsChanged() {
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    private void fillItems(ArrayList<UItem> items) {
        if (loading || failed || preferences == null) {
            // The checkbox-shaped shimmer stands until the site's answer arrives, and the retry
            // row stands in for one that did not.
            items.add(UItem.asFlicker(ROW_LOADING, FlickerLoadingView.CHECKBOX_TYPE));
            items.add(UItem.asFlicker(ROW_LOADING + 1, FlickerLoadingView.CHECKBOX_TYPE));
            items.add(UItem.asShadow(failed ? "没能读到偏好设置" : null));
            if (failed) {
                items.add(UItem.asButton(ROW_RETRY, "重试"));
            }
            return;
        }

        UserPreferences preferences = withFields(pendingFields);
        if (mode == MODE_DEVICES) {
            java.util.List<io.github.baba983.nativedo.core.model.LoginDevice> current = new ArrayList<>();
            java.util.List<io.github.baba983.nativedo.core.model.LoginDevice> others = new ArrayList<>();
            for (io.github.baba983.nativedo.core.model.LoginDevice device : preferences.getDevices()) {
                (device.getCurrent() ? current : others).add(device);
            }
            items.add(UItem.asHeader("当前设备"));
            for (io.github.baba983.nativedo.core.model.LoginDevice device : current) {
                items.add(LoginDeviceCell.Factory.of(ROW_DEVICE + items.size(), device));
            }
            items.add(UItem.asShadow(null));
            if (!others.isEmpty()) {
                items.add(UItem.asHeader("其他设备"));
                for (io.github.baba983.nativedo.core.model.LoginDevice device : others) {
                    items.add(LoginDeviceCell.Factory.of(ROW_DEVICE + items.size(), device));
                }
            }
            items.add(UItem.asShadow(others.isEmpty()
                    ? "没有其他登录中的设备。"
                    : "点按查看详情或退出其他设备。位置由 linux.do 根据网络粗略推断。"));
            return;
        }
        if (mode == MODE_NOTIFICATIONS) {
            items.add(UItem.asHeader("通知"));
            items.add(UItem.asSettingsCell(ROW_LIKE_FREQUENCY, "点赞通知", chooseValue(
                    LIKE_FREQUENCY_VALUES, LIKE_FREQUENCY_LABELS, preferences.getLikeNotificationFrequency())));
            items.add(UItem.asCheck(ROW_LINKED_POSTS, "有人引用或提及时通知我")
                    .setChecked(preferences.getNotifyOnLinkedPosts()));
            items.add(UItem.asShadow("这些选项保存在你的 linux.do 账号上，和网页版「偏好设置 → 通知」是同一组。"));

            items.add(UItem.asHeader("跟踪"));
            items.add(UItem.asSettingsCell(ROW_REPLY_LEVEL, "回复话题时", chooseValue(
                    REPLY_LEVEL_VALUES, REPLY_LEVEL_LABELS, preferences.getNotificationLevelWhenReplying())));
            items.add(UItem.asSettingsCell(ROW_AUTO_TRACK, "自动跟踪我阅读的话题", chooseValue(
                    AUTO_TRACK_VALUES, AUTO_TRACK_LABELS, preferences.getAutoTrackTopicsAfterMsecs())));
            items.add(UItem.asSettingsCell(ROW_NEW_TOPIC, "新话题的判定", chooseValue(
                    NEW_TOPIC_VALUES, NEW_TOPIC_LABELS, preferences.getNewTopicDurationMinutes())));
            items.add(UItem.asShadow(null));

            items.add(UItem.asHeader("邮件"));
            items.add(UItem.asSettingsCell(ROW_EMAIL_LEVEL, "回复与提及", chooseValue(
                    EMAIL_LEVEL_VALUES, EMAIL_LEVEL_LABELS, preferences.getEmailLevel())));
            items.add(UItem.asSettingsCell(ROW_EMAIL_MESSAGES, "私信", chooseValue(
                    EMAIL_LEVEL_VALUES, EMAIL_LEVEL_LABELS, preferences.getEmailMessagesLevel())));
            items.add(UItem.asSettingsCell(ROW_DIGEST, "活动摘要", chooseValue(
                    DIGEST_VALUES, DIGEST_LABELS, digestValue(preferences))));
            items.add(UItem.asShadow("「仅在我离开时」指你没有在 linux.do 上活跃的时候；活动摘要汇总你没看到的热门话题。"));
        } else {
            items.add(UItem.asHeader("资料"));
            items.add(UItem.asCheck(ROW_HIDE_PROFILE, "隐藏公开资料与在线状态")
                    .setChecked(preferences.getHideProfile()));
            items.add(UItem.asShadow("开启后其他用户看不到你的资料页，也看不到你是否在线；网页版「偏好设置 → 个人资料」是同一个开关。"));

            items.add(UItem.asHeader("私信"));
            items.add(UItem.asCheck(ROW_ALLOW_PM, "允许用户给我发私信")
                    .setChecked(preferences.getAllowPrivateMessages()));
            items.add(UItem.asShadow("关闭后其他用户不能给你发站内私信；管理人员仍可通过其他方式联系你。"));

            items.add(UItem.asHeader("已屏蔽的用户"));
            addUserRows(items, preferences.getMutedUsernames(), ROW_MUTED_USER);
            items.add(UItem.asButton(ROW_ADD_MUTED, org.telegram.messenger.R.drawable.msg_add, "屏蔽用户").accent());
            items.add(UItem.asShadow("屏蔽后不再收到对方的通知和私信。长按名字可以取消屏蔽。"));

            if (preferences.getCanIgnoreUsers() || !preferences.getIgnoredUsernames().isEmpty()) {
                items.add(UItem.asHeader("已忽略的用户"));
                addUserRows(items, preferences.getIgnoredUsernames(), ROW_IGNORED_USER);
                if (preferences.getCanIgnoreUsers()) {
                    items.add(UItem.asButton(ROW_ADD_IGNORED, org.telegram.messenger.R.drawable.msg_add, "忽略用户").accent());
                }
                items.add(UItem.asShadow("忽略还会隐藏对方的帖子和回复，到期后自动解除。长按名字可以取消忽略。"));
            }
        }
    }

    private void addUserRows(ArrayList<UItem> items, java.util.List<String> usernames, int id) {
        for (String target : usernames) {
            UItem row = PrivacyUserFactory.of(id, target);
            items.add(row.setClickCallback(view -> showUserMenu(row, view)));
        }
    }

    public static class PrivacyUserFactory extends UItem.UItemFactory<ManageChatUserCell> {
        static { setup(new PrivacyUserFactory()); }

        static UItem of(int id, String target) {
            UItem item = UItem.ofFactory(PrivacyUserFactory.class).setId(id);
            item.text = target;
            return item;
        }

        @Override
        public ManageChatUserCell createView(Context context, RecyclerListView list, int account, int guid, Theme.ResourcesProvider resources) {
            return new ManageChatUserCell(context, 7, 6, true, resources);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView list) {
            ManageChatUserCell cell = (ManageChatUserCell) view;
            cell.setDelegate((anchor, click) -> {
                if (click) item.clickCallback.onClick(anchor);
                return true;
            });
            // The site supplies only usernames. Explicit status bypasses Telegram presence.
            TLRPC.User user = new TLRPC.TL_user();
            user.first_name = user.username = item.text.toString();
            cell.setData(user, item.text, item.id == ROW_MUTED_USER ? "已屏蔽" : "已忽略", divider);
        }
    }

    private boolean showUserMenu(UItem item, View view) {
        if ((item.id != ROW_MUTED_USER && item.id != ROW_IGNORED_USER) || !sameReader() || getParentActivity() == null) return false;
        String target = item.text.toString();
        String action = item.id == ROW_MUTED_USER ? "取消屏蔽" : "取消忽略";
        ItemOptions.makeOptions(this, view)
                .setScrimViewBackground(new ColorDrawable(Theme.getColor(Theme.key_windowBackgroundWhite)))
                .add(0, action, () -> confirmLift(this, target, action, () -> setUserLevel(target, "normal", null)))
                .setMinWidth(190).show();
        return true;
    }

    /** The label of the value a choice row currently has, for the row's right-hand side. */
    private static String chooseValue(int[] values, String[] labels, int value) {
        for (int a = 0; a < values.length; a++) {
            if (values[a] == value) {
                return labels[a];
            }
        }
        return String.valueOf(value);
    }

    private void onClick(UItem item) {
        if (item.id == ROW_RETRY) {
            load();
            return;
        }
        if (preferences == null || !sameReader()) {
            return;
        }
        if (item.id >= ROW_DEVICE && item.object instanceof io.github.baba983.nativedo.core.model.LoginDevice) {
            LoginDeviceCell.showDetails(this, (io.github.baba983.nativedo.core.model.LoginDevice) item.object);
            return;
        }
        if (item.id == ROW_MUTED_USER || item.id == ROW_IGNORED_USER) {
            String target = item.text.toString();
            presentFragment(ProfileFragment.forUser(target, target));
            return;
        }
        switch (item.id) {
            case ROW_ADD_MUTED:
                askUsername("屏蔽用户", target -> {
                    for (String ignored : preferences.getIgnoredUsernames()) {
                        if (ignored.equalsIgnoreCase(target)) {
                            confirmLift(this, target, "取消忽略并屏蔽", () -> setUserLevel(target, "mute", null));
                            return;
                        }
                    }
                    setUserLevel(target, "mute", null);
                });
                break;
            case ROW_ADD_IGNORED:
                askUsername("忽略用户", target -> chooseIgnoreDuration(this, target,
                        until -> setUserLevel(target, "ignore", until)));
                break;
            case ROW_LIKE_FREQUENCY:
                chooseField("点赞通知", "like_notification_frequency", LIKE_FREQUENCY_VALUES,
                        LIKE_FREQUENCY_LABELS, preferences.getLikeNotificationFrequency());
                break;
            case ROW_LINKED_POSTS:
                flip("notify_on_linked_posts", !preferences.getNotifyOnLinkedPosts());
                break;
            case ROW_REPLY_LEVEL:
                chooseField("回复话题时", "notification_level_when_replying", REPLY_LEVEL_VALUES,
                        REPLY_LEVEL_LABELS, preferences.getNotificationLevelWhenReplying());
                break;
            case ROW_AUTO_TRACK:
                chooseField("自动跟踪我阅读的话题", "auto_track_topics_after_msecs", AUTO_TRACK_VALUES,
                        AUTO_TRACK_LABELS, preferences.getAutoTrackTopicsAfterMsecs());
                break;
            case ROW_NEW_TOPIC:
                chooseField("新话题的判定", "new_topic_duration_minutes", NEW_TOPIC_VALUES,
                        NEW_TOPIC_LABELS, preferences.getNewTopicDurationMinutes());
                break;
            case ROW_EMAIL_LEVEL:
                chooseField("回复与提及邮件", "email_level", EMAIL_LEVEL_VALUES,
                        EMAIL_LEVEL_LABELS, preferences.getEmailLevel());
                break;
            case ROW_EMAIL_MESSAGES:
                chooseField("私信邮件", "email_messages_level", EMAIL_LEVEL_VALUES,
                        EMAIL_LEVEL_LABELS, preferences.getEmailMessagesLevel());
                break;
            case ROW_DIGEST:
                if (pendingFields.containsKey("email_digests")) return;
                choose("活动摘要", DIGEST_VALUES, DIGEST_LABELS, digestValue(preferences), value -> {
                    // The site's own page shows one "never" choice for two fields: it switches the
                    // summary off and leaves the frequency alone, or switches it on at a frequency.
                    Map<String, String> fields = new LinkedHashMap<>();
                    fields.put("email_digests", value == 0 ? "false" : "true");
                    if (value != 0) {
                        fields.put("digest_after_minutes", String.valueOf(value));
                    }
                    write(fields);
                });
                break;
            case ROW_HIDE_PROFILE:
                flip("hide_profile", !preferences.getHideProfile());
                break;
            case ROW_ALLOW_PM:
                flip("allow_private_messages", !preferences.getAllowPrivateMessages());
                break;
        }
    }

    private interface UsernameEntered {
        void apply(String username);
    }

    /** Accept a leading @, but keep the prompt open for empty input or the reader's own name. */
    private void askUsername(String title, UsernameEntered onEntered) {
        if (getParentActivity() == null) {
            return;
        }
        org.telegram.ui.Components.EditTextBoldCursor input =
                new org.telegram.ui.Components.EditTextBoldCursor(getParentActivity());
        input.setHint("用户名");
        input.setSingleLine(true);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16);
        input.setTextColor(org.telegram.ui.ActionBar.Theme.getColor(
                org.telegram.ui.ActionBar.Theme.key_dialogTextBlack, getResourceProvider()));
        input.setHintTextColor(org.telegram.ui.ActionBar.Theme.getColor(
                org.telegram.ui.ActionBar.Theme.key_dialogTextHint, getResourceProvider()));
        input.setCursorColor(org.telegram.ui.ActionBar.Theme.getColor(
                org.telegram.ui.ActionBar.Theme.key_dialogTextBlack, getResourceProvider()));
        input.setLineColors(
                org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_dialogInputField, getResourceProvider()),
                org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_dialogInputFieldActivated, getResourceProvider()),
                org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_text_RedBold, getResourceProvider()));
        input.setBackground(null);
        FrameLayout inputContainer = new FrameLayout(getParentActivity());
        inputContainer.addView(input, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, 36, Gravity.LEFT | Gravity.TOP, 24, 4, 24, 8));
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(title);
        builder.setView(inputContainer);
        builder.setPositiveButton("确定", (dialog, which) -> {
            String target = input.getText().toString().trim();
            while (target.startsWith("@")) {
                target = target.substring(1).trim();
            }
            if (target.isEmpty() || target.equalsIgnoreCase(username)) {
                String error = target.isEmpty() ? "请输入用户名" : "不能选择自己";
                input.setErrorText(error);
                ((AlertDialog) dialog).setMessage(error);
                input.requestFocus();
                return;
            }
            dialog.dismiss();
            onEntered.apply(target);
        });
        builder.setNegativeButton("取消", (dialog, which) -> dialog.dismiss());
        AlertDialog prompt = builder.create();
        prompt.setDismissDialogByButtons(false);
        showDialog(prompt);
    }

    public static void chooseIgnoreDuration(BaseFragment host, String target, java.util.function.Consumer<String> onChosen) {
        if (host.getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(host.getParentActivity());
        builder.setTitle("忽略 " + target + " 多久");
        builder.setItems(IGNORE_LABELS, (dialog, which) -> onChosen.accept(expiringAt(IGNORE_DAYS[which])));
        builder.setNegativeButton("取消", null);
        host.showDialog(builder.create());
    }

    public static void confirmLift(BaseFragment host, String target, String action, Runnable onConfirmed) {
        if (host.getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(host.getParentActivity());
        builder.setTitle(action);
        builder.setMessage(action + " " + target + "？");
        builder.setPositiveButton(action, (dialog, which) -> onConfirmed.run());
        builder.setNegativeButton("取消", null);
        host.showDialog(builder.create());
    }

    /** The site refuses to revoke this app's own session, so the current row asks nothing. */
    void confirmRevoke(io.github.baba983.nativedo.core.model.LoginDevice device) {
        if (device.getCurrent() || !sameReader() || getParentActivity() == null) {
            return;
        }
        String name = device.getBrowser().isEmpty() ? device.getDevice() : device.getBrowser() + " · " + device.getOs();
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle("退出这台设备");
        builder.setMessage("让「" + name + "」退出 linux.do 登录？");
        builder.setPositiveButton("退出登录", (dialog, which) -> {
            if (!sameReader() || !preferences.getDevices().contains(device)) return;
            UserPreferences before = preferences;
            preferences = preferences.withoutDevice(device.getId());
            notifyRowsChanged();
            PreferencesLoader.INSTANCE.revokeDevice(container, username, device.getId(),
                    () -> kotlin.Unit.INSTANCE,
                    error -> {
                        if (!sameReader()) return kotlin.Unit.INSTANCE;
                        preferences = before;
                        notifyRowsChanged();
                        showSaveFailure(error);
                        return kotlin.Unit.INSTANCE;
                    });
        });
        builder.setNegativeButton("取消", null);
        AlertDialog alert = builder.create();
        showDialog(alert);
        android.view.View positive = alert.getButton(DialogInterface.BUTTON_POSITIVE);
        if (positive instanceof android.widget.TextView) {
            ((android.widget.TextView) positive).setTextColor(org.telegram.ui.ActionBar.Theme.getColor(
                    org.telegram.ui.ActionBar.Theme.key_text_RedBold, getResourceProvider()));
        }
    }

    /** An ISO 8601 instant [days] from now, the form the site's ignore takes. */
    private static String expiringAt(int days) {
        java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
        format.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return format.format(new java.util.Date(System.currentTimeMillis() + days * 86_400_000L));
    }

    /** Draws the lists as the site will hold them and puts them back when it refuses. */
    private void setUserLevel(String target, String level, String expiringAt) {
        if (!sameReader()) return;
        UserPreferences before = preferences;
        preferences = preferences.withUserLevel(target, level);
        notifyRowsChanged();
        PreferencesLoader.INSTANCE.setUserLevel(container, target, level, expiringAt,
                () -> kotlin.Unit.INSTANCE,
                error -> {
                    if (!sameReader()) return kotlin.Unit.INSTANCE;
                    preferences = before;
                    notifyRowsChanged();
                    showSaveFailure(error);
                    return kotlin.Unit.INSTANCE;
                });
    }

    /** The digest row's value: 0 when the summary is off, its frequency otherwise. */
    private static int digestValue(UserPreferences preferences) {
        return preferences.getEmailDigests() ? preferences.getDigestAfterMinutes() : 0;
    }

    private void flip(String field, boolean next) {
        write(Collections.singletonMap(field, next ? "true" : "false"));
    }

    private void chooseField(String title, String field, int[] values, String[] labels, int current) {
        if (pendingFields.containsKey(field)) return;
        choose(title, values, labels, current,
                value -> write(Collections.singletonMap(field, String.valueOf(value))));
    }

    private UserPreferences withFields(Map<String, String> fields) {
        UserPreferences updated = preferences;
        for (Map.Entry<String, String> field : fields.entrySet()) {
            updated = updated.withField(field.getKey(), field.getValue());
        }
        return updated;
    }

    /** Draw pending fields over the confirmed values. A refusal drops only this row's overlay. */
    private void write(Map<String, String> fields) {
        if (!sameReader() || !Collections.disjoint(pendingFields.keySet(), fields.keySet())) return;
        pendingFields.putAll(fields);
        notifyRowsChanged();
        PreferencesLoader.INSTANCE.save(container, username, fields,
                () -> {
                    if (!sameReader()) return kotlin.Unit.INSTANCE;
                    preferences = withFields(fields);
                    pendingFields.keySet().removeAll(fields.keySet());
                    return kotlin.Unit.INSTANCE;
                },
                error -> {
                    if (!sameReader()) return kotlin.Unit.INSTANCE;
                    pendingFields.keySet().removeAll(fields.keySet());
                    notifyRowsChanged();
                    showSaveFailure(error);
                    return kotlin.Unit.INSTANCE;
                });
    }

    private interface ValueChoice {
        void apply(int value);
    }

    /** Upstream's own single-choice dialog: an item list the way Telegram asks for one value. */
    private void choose(String title, int[] values, String[] labels, int current, ValueChoice onChosen) {
        if (getParentActivity() == null) {
            return;
        }
        int selected = -1;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) selected = i;
        }
        // Upstream's own single-choice list: the reader sees which value is in force.
        showDialog(org.telegram.ui.Components.AlertsCreator.createSingleChoiceDialog(
                getParentActivity(), labels, title, selected, (dialog, which) -> {
                    int value = values[which];
                    if (value != current) onChosen.apply(value);
                }));
    }

    /** The site's own message when it refused the write, a plain one otherwise. */
    private void showSaveFailure(Throwable error) {
        showSaveFailure(this, error);
    }

    public static void showSaveFailure(BaseFragment host, Throwable error) {
        if (host.getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(host.getParentActivity());
        builder.setTitle("没能保存");
        builder.setMessage(io.github.baba983.nativedo.topic.TopicLoadFailure.textOf(error));
        builder.setPositiveButton("确定", null);
        host.showDialog(builder.create());
    }

    @Override
    public void onFragmentDestroy() {
        SessionUi.cancel(sessionObserver);
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        super.onFragmentDestroy();
    }
}
