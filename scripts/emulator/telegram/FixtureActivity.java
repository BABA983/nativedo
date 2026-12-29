package offline;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

public class FixtureActivity extends LaunchActivity {
  static TLRPC.TL_peerUser peer(long id) {
    TLRPC.TL_peerUser p = new TLRPC.TL_peerUser();
    p.user_id = id;
    return p;
  }

  @Override
  protected void onCreate(android.os.Bundle state) {
    ApplicationLoader.postInitApplication();
    int a = UserConfig.selectedAccount;
    TLRPC.TL_messages_dialogs data = new TLRPC.TL_messages_dialogs();
    TLRPC.TL_messages_messages history = new TLRPC.TL_messages_messages();
    int now = (int) (System.currentTimeMillis() / 1000);
    String[] names = {
      "Local Demo",
      "林夏",
      "River · 城市漫步计划与路线讨论（含雨天备选方案）",
      "小林",
      "Mina",
      "海风",
      "Alex",
      "小白",
      "北辰",
      "木棉",
      "Sora",
      "飞鸟",
      "Ada",
      "小满",
      "Hayden",
      "Max",
      "مريم",
      "テスト",
      "Été",
      "🌱",
      "Brook",
      "墨白",
      "Morning",
      "Lin",
      "南风"
    };
    String[] texts = {
      "明天几点出发？", "九点，在图书馆门口集合。", "好，我带上相机。", "上次你拍的照片我看到了，傍晚的云很好看。", "See you tomorrow!", "收到，下次再聊。"
    };
    for (int n = 0; n < names.length; n++) {
      TLRPC.TL_user u = new TLRPC.TL_user();
      u.id = 910000 + n;
      u.first_name = names[n];
      u.flags = 2;
      u.self = n == 0;
      u.contact = n > 0;
      data.users.add(u);
      if (u.self) {
        u.phone = "12025550129";
        UserConfig.getInstance(a).setCurrentUser(u);
        continue;
      }
      TLRPC.TL_dialog d = new TLRPC.TL_dialog();
      d.id = u.id;
      d.peer = peer(u.id);
      d.notify_settings = new TLRPC.TL_peerNotifySettings();
      d.top_message = 10000 - n * 120;
      d.last_message_date = now - 180 * n - (n > 12 ? 86400 : 0);
      d.read_inbox_max_id = d.read_outbox_max_id = d.top_message;
      if (n == 2 || n == 3 || n == 5) {
        d.unread_count = n == 2 ? 128 : n;
        d.read_inbox_max_id -= d.unread_count;
      }
      if (n == 1) {
        d.pinned = true;
        d.pinnedNum = 1;
      }
      data.dialogs.add(d);
      for (int j = 0; j < (n == 1 ? 84 : 1); j++) {
        TLRPC.TL_message m = new TLRPC.TL_message();
        m.id = d.top_message - j;
        m.date = d.last_message_date - 60 * j;
        m.dialog_id = u.id;
        m.out = j % 4 == 1;
        m.peer_id = peer(m.out ? u.id : 910000);
        m.from_id = peer(m.out ? 910000 : u.id);
        m.flags = 256;
        m.message = texts[(n + j) % texts.length];
        if (n == 1) {
          if (j >= 9) m.date -= 86400;
          if (j >= 45) m.date -= 86400;
          if (j > 9) m.message = (84 - j) + " / " + m.message;
          if (j == 0) {
            m.message = "九点，在图书馆门口集合。";
            m.reply_to = new TLRPC.TL_messageReplyHeader();
            m.reply_to.flags = 16;
            m.reply_to.reply_to_msg_id = m.id - 2;
            m.flags |= 8;
          }
          if (j == 1) m.message = "收到！🌿";
          if (j == 2) m.message = "明天几点出发？";
          if (j == 3) {
            m.message = "集合地点：图书馆\n拍照后沿河边步道往南走，过桥再右转。如果明天下雨，就改去室内展厅。";
            TLRPC.TL_messageEntityBold e = new TLRPC.TL_messageEntityBold();
            e.length = 4;
            m.entities.add(e);
            m.flags |= 128;
          }
          if (j == 4) {
            m.message = "https://example.org/route/walk/2026/12/29?day=morning";
            TLRPC.TL_messageEntityUrl e = new TLRPC.TL_messageEntityUrl();
            e.length = m.message.length();
            m.entities.add(e);
            m.flags |= 128;
          }
          if (j == 5) {
            m.message = "路线编号 WALK-2901";
            TLRPC.TL_messageEntityCode e = new TLRPC.TL_messageEntityCode();
            e.offset = 5;
            e.length = 9;
            m.entities.add(e);
            m.flags |= 128;
          }
          if (j == 6) {
            m.message = "彩蛋：藏在桥下";
            TLRPC.TL_messageEntitySpoiler e = new TLRPC.TL_messageEntitySpoiler();
            e.offset = 3;
            e.length = 4;
            m.entities.add(e);
            m.flags |= 128;
          }
          if (j == 7) m.message = "👨‍👩‍👧‍👦 ☕️ 🎒";
        }
        if (j == 0) data.messages.add(m);
        if (n == 1) history.messages.add(m);
      }
    }
    MessagesController.getInstance(a).putUsers(data.users, false);
    MessagesStorage.getInstance(a).putDialogs(data, 0);
    MessagesStorage.getInstance(a).putMessages(history, 910001L, 0, Integer.MAX_VALUE, false, 0, 0);
    super.onCreate(state);
    getWindow()
        .getDecorView()
        .postDelayed(
            () ->
                MessagesController.getInstance(a)
                    .processLoadedDialogs(data, null, null, 0, 0, 20, 1, false, false, true),
            1200);
  }
}
