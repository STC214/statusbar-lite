// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.View;
import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Entry extends XposedModule {
    static final String TAG = "StatusBarLite";
    private String process;
    private boolean initialized;

    @Override public void onModuleLoaded(ModuleLoadedParam param) { process = param.getProcessName(); }

    @Override public synchronized void onPackageReady(PackageReadyParam param) {
        if (initialized || !Policy.SYSTEM_UI.equals(param.getPackageName())) return;
        try {
            long version = nativeVersion(param);
            if (!Policy.supports(param.getPackageName(), process, Build.VERSION.SDK_INT, version)) {
                Log.i(TAG, "Unsupported host: sdk=" + Build.VERSION.SDK_INT + " version=" + version);
                return;
            }
            initialized = true;
            SharedPreferences preferences = getRemotePreferences(Policy.PREFS);
            ClassLoader host = param.getClassLoader();
            Policy.Config config = Policy.settings(preferences.getAll());
            Set<String> icons = config.icons();
            Log.i(TAG, "Probing SystemUI host sdk=" + Build.VERSION.SDK_INT + " version=" + version);
            if (config.rows()) {
                runFeature("rows", () -> new Rows(this, host, config.height(), config.speedSecondRow()).install());
            }
            SignalLeft position = !config.leftIcons().isEmpty() || config.signalsLeft()
                ? new SignalLeft(this, host, config) : null;
            if (position != null) runFeature("icons left", position::install);
            if (!icons.isEmpty()) runFeature("icons", () -> installIcons(host, icons, position));
            if (config.seconds()) runFeature("seconds", () -> new Seconds(this, host).install());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, "Host setup skipped", error);
        }
    }

    private static long nativeVersion(PackageReadyParam param) throws ReflectiveOperationException {
        // ApplicationInfo does not expose its long version code in the public SDK stubs.
        Field version = field(param.getApplicationInfo().getClass(), "longVersionCode");
        return version.getLong(param.getApplicationInfo());
    }

    private void installIcons(ClassLoader host, Set<String> selected, SignalLeft position) throws ReflectiveOperationException {
        Class<?> manager = type(host, "statusbar.phone.ui.IconManager");
        Class<?> container = type(host, "statusbar.views.MiuiStatusIconContainer");
        Class<?> binder = type(host, "statusbar.pipeline.shared.ui.binder.HomeStatusBarIconBlockListBinder$bind$1$1$1");
        Class<?> phone = type(host, "statusbar.phone.MiuiPhoneStatusBarView");
        Method setBlockList = method(manager, "setBlockList", List.class);
        Method setIgnored = method(container, "setIgnoredSlots", List.class);
        Method addIgnored = method(container, "addIgnoredSlots", List.class);
        Field location = field(manager, "mLocation");
        Field group = field(manager, "mGroup");
        Class<?> policy = type(host, "statusbar.phone.MiuiIconManagerUtils");
        Field defaults = field(policy, "RIGHT_BLOCK_LIST");
        if (!deoptimize(method(binder, "emit", Object.class, Class.forName("kotlin.coroutines.Continuation", false, host)))
            || !deoptimize(method(phone, "updateCutoutLocation")) || !deoptimize(setIgnored)) {
            throw new IllegalStateException("Home caller deoptimization failed");
        }
        List<HookHandle> installed = new ArrayList<>();
        ThreadLocal<View> homeDispatch = new ThreadLocal<>();
        AtomicBoolean ready = new AtomicBoolean();
        try {
            installed.add(intercept(setBlockList, chain -> {
                if (!ready.get()) return chain.proceed();
                Object input = chain.getArgs().get(0);
                List<?> replacement = null;
                View home = null;
                try {
                    Object value = location.get(chain.getThisObject());
                    Object view = group.get(chain.getThisObject());
                    if (value instanceof Enum<?> e && e.name().equals("HOME") && view instanceof View v && mainDisplay(v)) home = v;
                    if (home != null && input instanceof List<?> list) {
                        replacement = Policy.unblock(list, rightUnblock(home, selected, position), true);
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Fall through without altering the host's list.
                }
                View previous = homeDispatch.get();
                if (home == null) homeDispatch.remove(); else homeDispatch.set(home);
                try {
                    if (replacement != null && replacement != input) return chain.proceed(new Object[]{replacement});
                    return chain.proceed();
                } finally { if (previous == null) homeDispatch.remove(); else homeDispatch.set(previous); }
            }));
            installed.add(intercept(setIgnored, chain -> ready.get()
                ? filterContainer(chain, selected, defaults, homeDispatch, position) : chain.proceed()));
            installed.add(intercept(addIgnored, chain -> ready.get()
                ? filterContainer(chain, selected, defaults, homeDispatch, position) : chain.proceed()));
            ready.set(true);
        } catch (RuntimeException | LinkageError error) {
            installed.forEach(HookHandle::unhook);
            throw error;
        }
    }

    private static Object filterContainer(Chain chain, Set<String> selected, Field nativeRight,
                                          ThreadLocal<View> homeDispatch, SignalLeft position) throws Throwable {
        Object input = chain.getArgs().get(0);
        List<?> replacement = null;
        try {
            if (input instanceof List<?> list && chain.getThisObject() instanceof View view && mainDisplay(view)
                && (homeDispatch.get() == view || (input == nativeRight.get(null) && hasPhoneAncestor(view)))) {
                replacement = Policy.unblock(list, rightUnblock(view, selected, position), true);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Ignore unsupported data. Never modify a static/global blacklist.
        }
        if (replacement != null && replacement != input) return chain.proceed(new Object[]{replacement});
        return chain.proceed();
    }

    private static Set<String> rightUnblock(View view, Set<String> selected, SignalLeft position) {
        return position == null ? selected : position.filterUnblock(view, selected);
    }

    private static boolean hasPhoneAncestor(View view) {
        Object parent = view;
        while (parent instanceof View p) {
            if (p.getClass().getName().equals("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView")) return true;
            parent = p.getParent();
        }
        return false;
    }

    HookHandle intercept(Executable target, io.github.libxposed.api.XposedInterface.Hooker callback) {
        return hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(callback);
    }

    private static void runFeature(String name, Installer installer) {
        try {
            installer.run();
            Log.i(TAG, name + " installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, name + " skipped", error);
        }
    }

    private interface Installer { void run() throws ReflectiveOperationException; }

    static boolean mainDisplay(View view) {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        Display display = view.getDisplay();
        return display != null ? display.getDisplayId() == Display.DEFAULT_DISPLAY : mainDisplay(view.getContext());
    }

    static boolean mainDisplay(Context context) {
        try { return context.getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY; }
        catch (RuntimeException error) { return false; }
    }

    static boolean portrait(Context context) {
        return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    static boolean unlocked(Context context) {
        var keyguard = context.getSystemService(android.app.KeyguardManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked();
    }

    static Class<?> type(ClassLoader host, String suffix) throws ClassNotFoundException {
        return Class.forName(Policy.SYSTEM_UI + "." + suffix, false, host);
    }

    static Method method(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, parameters);
        m.setAccessible(true);
        return m;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            try {
                Field f = current.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // check superclass
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }
}
