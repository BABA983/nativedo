package io.github.baba983.nativedo.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.ui.ActionBar.Theme;

/**
 * linux.do's yellow as the default accent of upstream's built-in themes, written once on first run.
 *
 * <p>Each theme gets a local custom accent (never uploaded). Dark themes use the logo's
 * {@code #FFB003}; light themes a darker gold, because upstream derives link and button colours
 * from the accent without a contrast target and the logo yellow reads at about 2.5:1 on white.
 * A theme whose accent the reader already chose is left alone, and the reader can pick any other
 * accent afterwards.</p>
 */
final class BrandAccent {
    static final int DARK = 0xFFFFB003;
    static final int LIGHT = 0xFFB57F00;

    private BrandAccent() {
    }

    static void applyOnce(Context context) {
        SharedPreferences ours = context.getSharedPreferences("nativedo_theme", Context.MODE_PRIVATE);
        if (ours.getBoolean("brand_accent_v1", false)) {
            return;
        }
        SharedPreferences themeConfig = context.getSharedPreferences("themeconfig", Context.MODE_PRIVATE);
        boolean activeChanged = false;
        for (String key : new String[]{"Blue", "Day", "Arctic Blue", "Dark Blue", "Night"}) {
            Theme.ThemeInfo theme = Theme.getTheme(key);
            if (theme == null || theme.themeAccents == null
                    || themeConfig.contains("accent_current_" + theme.assetName)) {
                continue;
            }
            int color = theme.isDark() ? DARK : LIGHT;
            Theme.ThemeAccent existing = null;
            for (Theme.ThemeAccent accent : theme.themeAccents) {
                if (accent.accentColor == color && accent.myMessagesAccentColor == 0) {
                    existing = accent;
                }
            }
            if (existing != null) {
                // Already made, by a run whose flag was cleared: pick it again, add no copy.
                theme.setCurrentAccentId(existing.id);
                Theme.saveThemeAccents(theme, true, false, true, false);
            } else {
                Theme.ThemeAccent accent = theme.getAccent(true);
                if (accent == null) {
                    continue;
                }
                accent.accentColor = color;
                // The copy keeps the base accent's own bubble colours, which are blue in the dark
                // themes; cleared, the reader's bubbles follow the gold as well.
                accent.myMessagesAccentColor = 0;
                accent.myMessagesGradientAccentColor1 = 0;
                accent.myMessagesGradientAccentColor2 = 0;
                accent.myMessagesGradientAccentColor3 = 0;
                Theme.saveThemeAccents(theme, true, false, false, false);
            }
            activeChanged |= Theme.getActiveTheme() == theme;
        }
        ours.edit().putBoolean("brand_accent_v1", true).apply();
        if (activeChanged) {
            Theme.refreshThemeColors();
        }
    }
}
