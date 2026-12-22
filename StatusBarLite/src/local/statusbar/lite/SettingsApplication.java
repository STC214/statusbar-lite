// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class SettingsApplication extends Application {
    interface Observer { void changed(); }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor worker = Executors.newSingleThreadExecutor();
    private final Set<Observer> observers = new LinkedHashSet<>();
    private final SettingsState<XposedService> state = new SettingsState<>();
    private final Map<XposedService, SharedPreferences> preferencesByService = new HashMap<>();
    private long noticeId;
    private String writeNotice = "";
    private String message = "等待 LSPosed / Vector（libxposed API 102）连接。";

    @Override public void onCreate() {
        super.onCreate();
        // libxposed v102 delivers the initial cached binder only to the first listener.
        // Register for the whole process, not each Activity instance.
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override public void onServiceBind(XposedService service) { worker.execute(() -> connect(service)); }
            @Override public void onServiceDied(XposedService service) {
                worker.execute(() -> main.post(() -> {
                    preferencesByService.remove(service);
                    if (!state.disconnect(service)) return;
                    message = state.connected() ? "已切换到另一可用框架连接。未确认的草稿请重试保存。"
                        : "框架连接已断开。草稿未自动保存。";
                    publish();
                }));
            }
        });
    }

    private void connect(XposedService service) {
        try {
            if (service.getApiVersion() < 102) throw new IllegalStateException("API < 102");
            SharedPreferences preferences = service.getRemotePreferences(Policy.PREFS);
            Policy.Config snapshot = Policy.settings(preferences.getAll());
            main.post(() -> {
                preferencesByService.putIfAbsent(service, preferences);
                if (!state.connect(service, snapshot)) return;
                message = "框架已连接。保存后重新启动系统界面。";
                publish();
            });
        } catch (RuntimeException error) {
            main.post(() -> {
                if (state.connected()) return;
                message = "读取框架设置失败：" + error.getClass().getSimpleName();
                publish();
            });
        }
    }

    void observe(Observer observer) { observers.add(observer); observer.changed(); }
    void forget(Observer observer) { observers.remove(observer); }
    boolean connected() { return state.connected(); }
    boolean busy() { return state.busy(); }
    String message() { return message; }
    Policy.Config confirmed() { return state.confirmed(); }
    long confirmedWrite() { return state.confirmedWrite(); }
    String draftSession() { return state.session(); }
    boolean canRestoreDraft(String session, long revision) { return state.canRestoreDraft(session, revision); }
    long noticeId() { return noticeId; }
    String writeNotice() { return writeNotice; }

    void save(Policy.Config config, boolean reset) {
        var write = state.begin(config, reset);
        if (write == null) {
            postNotice(state.busy() ? "正在保存，请稍候" : "框架未连接，草稿已保留");
            publish();
            return;
        }
        SharedPreferences destination = preferencesByService.get(write.backend());
        message = "正在向框架保存…";
        publish();
        worker.execute(() -> {
            boolean ok;
            try {
                var editor = destination.edit();
                if (reset) editor.clear();
                else editor.putBoolean(Policy.ROWS, config.rows()).putInt(Policy.HEIGHT, config.height())
                    .putBoolean(Policy.SECONDS, config.seconds())
                    .putBoolean(Policy.SPEED_ROW, config.speedSecondRow())
                    .putBoolean(Policy.SIGNALS_LEFT, config.signalsLeft())
                    .putStringSet(Policy.LEFT_ICONS, new LinkedHashSet<>(config.leftIcons()))
                    .putStringSet(Policy.ICONS, new LinkedHashSet<>(config.icons()));
                ok = editor.commit();
            } catch (RuntimeException error) {
                ok = false;
            }
            boolean committed = ok;
            main.post(() -> {
                if (!state.complete(write, committed)) return;
                if (committed) {
                    message = reset ? "已恢复默认；重启系统界面后移除本模块改动。"
                        : "已保存；请重新启动系统界面。";
                    postNotice(reset ? "默认设置已恢复" : "设置已保存");
                } else {
                    // RemotePreferences updates its local cache before sending the RPC.
                    // Keep the last acknowledged snapshot, not the cache after a failed write.
                    message = "框架未确认保存，已保留草稿。请重试。";
                    postNotice("保存失败，草稿已保留");
                }
                publish();
            });
        });
    }

    private void postNotice(String notice) { writeNotice = notice; noticeId++; }

    private void publish() { for (Observer observer : List.copyOf(observers)) observer.changed(); }
}
