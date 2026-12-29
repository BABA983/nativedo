// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.profile;

import android.content.Context;
import android.view.MotionEvent;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;

import java.util.Collection;
import java.util.LinkedHashMap;

import io.github.baba983.nativedo.core.model.UserProfile;
import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.hooks.NativeDoHooks.ProfileButton;

/** Supply site actions to Telegram's row before it diffs and animates the buttons. */
public final class ProfileActionsView extends org.telegram.ui.Components.ProfileActionsView
        implements NativeDoHooks.ProfileActionsHost {
    public static final int KEY_FOLLOW = 18;
    public static final int KEY_UNFOLLOW = 19;
    public static final int KEY_BOOKMARKS = 20;
    public static final int KEY_CHAT = 21;

    private final LinkedHashMap<Integer, ProfileButton> buttons = new LinkedHashMap<>();

    ProfileActionsView(Context context, int targetHeight) {
        super(context, targetHeight);
        // No Telegram preset: the site supplies the entire list, including on our own profile.
        mode = -1;
    }

    void bind(UserProfile user, boolean own, boolean followed, boolean muted, boolean ignored) {
        // A release after a rebind must not act on the previous account's button.
        MotionEvent cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        onTouchEvent(cancel);
        cancel.recycle();
        beginApplyingActions();
        buttons.clear();
        if (own) {
            add(KEY_BOOKMARKS, "书签", R.drawable.msg_saved, R.drawable.outline_saved_24);
            add(KEY_SETTINGS, LocaleController.getString(R.string.Settings),
                    R.drawable.filled_profile_settings, R.drawable.outline_profile_settings);
        } else {
            if (user.getCanChatUser()) {
                add(KEY_CHAT, "聊天", R.drawable.filled_profile_message_24, R.drawable.outline_profile_message_24);
            }
            if (user.getCanSendPrivateMessage()) {
                add(KEY_MESSAGE, "私信", R.drawable.msg2_email, R.drawable.msg2_email);
            }
            if (user.getCanFollow()) {
                if (followed) {
                    add(KEY_UNFOLLOW, "取消关注", R.drawable.msg_user_remove, R.drawable.msg_user_remove);
                } else {
                    add(KEY_FOLLOW, "关注", R.drawable.filled_profile_member_24, R.drawable.outline_profile_member_24);
                }
            }
            if (user.getCanMuteUser() && !ignored) {
                setNotifications(!muted);
                add(KEY_NOTIFICATION, null, 0, 0);
            }
        }
        add(KEY_SHARE, "分享", R.drawable.action_share, R.drawable.msg_share);
        commitActions();
    }

    private void add(int key, CharSequence title, int filled, int outline) {
        buttons.put(key, new ProfileButton(key, title, filled, outline));
    }

    @Override
    public Collection<ProfileButton> profileButtons() {
        return buttons.values();
    }

    boolean hasAction(int key) {
        return buttons.containsKey(key);
    }

    void startLoading(int key) {
        buttons.get(key).startLoading();
        invalidate();
    }
}
