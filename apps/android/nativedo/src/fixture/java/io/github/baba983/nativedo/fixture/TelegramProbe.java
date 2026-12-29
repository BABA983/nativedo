package io.github.baba983.nativedo.fixture;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.SQLite.SQLiteException;
import org.telegram.tgnet.ConnectionsManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Only fixture-probe.gradle links these methods. No arguments or payloads enter the journal. */
public final class TelegramProbe {
    private static File journal;
    private static final StringBuilder pending = new StringBuilder();

    public static synchronized void start(Application app) {
        if (org.telegram.utils.twidget.WidgetEngineService.isEngineProcess()) return;
        journal = new File(app.getFilesDir(), "telegram-probe");
        record("start " + Process.myPid());
        for (String event : new String[]{"request_attempts", "native_init", "native_sendRequest", "sqlite_opendb"}) {
            if (new File(app.getFilesDir(), "telegram-control-" + event).delete()) {
                new Handler(Looper.getMainLooper()).post(() -> control(event));
            }
        }
    }

    private static synchronized void record(String event) {
        pending.append(event).append('\n');
        if (journal == null) return;
        try (FileOutputStream out = new FileOutputStream(journal, true)) {
            out.write(pending.toString().getBytes(StandardCharsets.US_ASCII));
            pending.setLength(0);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    public static int request() {
        record("request_attempts");
        return 0;
    }

    public static long open() throws SQLiteException {
        record("sqlite_opendb");
        throw new SQLiteException("fixture blocked Telegram database");
    }

    public static void native_sendRequest(int account, long object, int flags, int dc, int type,
                                          boolean immediate, int token, int downloadSize) {
        record("native_sendRequest");
    }

    public static void native_init(int account, int version, int layer, int apiId, String model,
                                   String system, String app, String lang, String systemLang,
                                   String config, String log, String reg, String fingerprint,
                                   String installer, String pkg, int zone, long user, boolean premium,
                                   boolean push, boolean online, int network, int performance) {
        record("native_init");
    }

    private static synchronized void control(String event) {
        // The original entry points must be inaccessible before trying any control.
        for (java.lang.reflect.Method method : ConnectionsManager.class.getMethods()) {
            if (method.getName().equals("native_init") || method.getName().equals("native_sendRequest")) {
                throw new AssertionError("Uninstrumented tgnet");
            }
        }
        record("control_begin");
        switch (event) {
            case "request_attempts" -> ConnectionsManager.getInstance(0).sendRequest(null, null);
            case "native_init" -> ConnectionsManager.native_init(0, 0, 0, 0, "", "", "", "", "", "", "",
                    "", "", "", "", 0, 0, false, false, false, 0, 0);
            case "native_sendRequest" -> ConnectionsManager.native_sendRequest(0, 0, 0, 0, 0, false, 0, 0);
            case "sqlite_opendb" -> {
                try {
                    new SQLiteDatabase(":memory:");
                    throw new AssertionError("Uninstrumented SQLite");
                } catch (SQLiteException blocked) {
                    // A zero handle would let later native calls operate on an invalid database.
                }
            }
        }
        record("control_done");
    }
}
