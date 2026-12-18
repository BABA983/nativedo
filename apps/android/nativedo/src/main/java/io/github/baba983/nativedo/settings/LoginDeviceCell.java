package io.github.baba983.nativedo.settings;

import android.content.Context;
import android.view.View;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.SessionCell;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

import io.github.baba983.nativedo.core.model.LoginDevice;

/**
 * A linux.do login drawn by upstream's own {@link SessionCell}, the row Telegram's Devices page
 * uses. The cell reads a {@code TL_authorization}; this builds a presentation-only one from the
 * site's fields, so the browser and OS pick upstream's device icons the same way a Telegram
 * session does. Nothing here talks to Telegram's servers.
 */
final class LoginDeviceCell {

    private LoginDeviceCell() {
    }

    /** The upstream session shape of [device]: browser as model, OS as platform, device as app. */
    static TLRPC.TL_authorization asAuthorization(LoginDevice device) {
        TLRPC.TL_authorization auth = new TLRPC.TL_authorization();
        auth.flags = device.getCurrent() ? 1 : 0;
        auth.current = device.getCurrent();
        auth.device_model = device.getBrowser();
        auth.platform = device.getOs();
        auth.system_version = "";
        auth.app_name = device.getDevice();
        auth.app_version = "";
        auth.country = device.getLocation();
        auth.region = "";
        auth.ip = "";
        auth.date_active = (int) device.getSeenAt();
        return auth;
    }

    public static class Factory extends UItem.UItemFactory<SessionCell> {
        static { setup(new Factory()); }

        @Override
        public SessionCell createView(Context context, RecyclerListView listView, int currentAccount, int classGuid, Theme.ResourcesProvider resourcesProvider) {
            return new SessionCell(context, 0);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView listView) {
            ((SessionCell) view).setSession(asAuthorization((LoginDevice) item.object), divider);
        }

        @Override
        public boolean isClickable() {
            return true;
        }

        public static UItem of(int id, LoginDevice device) {
            UItem item = UItem.ofFactory(Factory.class);
            item.id = id;
            item.object = device;
            return item;
        }

        @Override
        public boolean equals(UItem a, UItem b) {
            return a.id == b.id;
        }

        @Override
        public boolean contentsEquals(UItem a, UItem b) {
            return a.object != null && a.object.equals(b.object);
        }
    }
}
