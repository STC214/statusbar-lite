// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.WeakHashMap;

final class Rows {
    private final Entry entry;
    private final ClassLoader host;
    private final int height;
    private final boolean relocateSpeed;
    private NetworkSpeedRow speed;
    private final ThreadLocal<Integer> statusWindow = new ThreadLocal<>();
    private final WeakHashMap<View, WeakReference<Layout>> states = new WeakHashMap<>();
    private final WeakHashMap<View, Boolean> rejected = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<Object> window = new WeakReference<>(null);
    private WeakReference<View> pendingHome = new WeakReference<>(null);
    private WeakReference<View> activeHome = new WeakReference<>(null);
    private WeakReference<View> homeView = new WeakReference<>(null);
    private boolean nativeHomeState = true;
    private Method refreshHeight;
    private final Runnable refresh = this::refreshWindow;
    private boolean ready;
    private Field leftField, rightField, dripField, fullscreenField;

    Rows(Entry entry, ClassLoader host, int height, boolean relocateSpeed) {
        this.entry = entry; this.host = host; this.height = height; this.relocateSpeed = relocateSpeed;
    }

    void install() throws ReflectiveOperationException {
        Class<?> phone = Entry.type(host, "statusbar.phone.MiuiPhoneStatusBarView");
        leftField = Entry.field(phone, "mStatusBarLeftContainer");
        rightField = Entry.field(phone, "mSystemIconArea");
        dripField = Entry.field(phone, "mDripStatusBarNotificationIconArea");
        fullscreenField = Entry.field(phone, "mFullscreenStatusBarNotificationIconArea");
        Method attach = Entry.method(phone, "onAttachedToWindow");
        Method configuration = Entry.method(phone, "onConfigurationChanged", Configuration.class);
        Method cutout = Entry.method(phone, "updateCutoutLocation");
        Method setState = Entry.method(Entry.type(host, "statusbar.StatusBarStateControllerImpl"),
            "setState", int.class, boolean.class);
        Class<?> bar = Entry.type(host, "statusbar.window.StatusBarWindowControllerImpl");
        Class<?> barState = Entry.type(host, "statusbar.window.StatusBarWindowControllerImpl$State");
        Field windowContext = Entry.field(bar, "mContext");
        refreshHeight = Entry.method(bar, "refreshStatusBarHeight");
        Class<?> utils = Class.forName("com.android.internal.policy.SystemBarUtils", false, host);
        Method simpleHeight = Entry.method(utils, "getStatusBarHeight", Context.class);
        Method rotationHeight = Entry.method(utils, "getStatusBarHeightForRotation", Context.class, int.class);
        List<Executable> heightCallers = List.of(Entry.method(bar, "apply", barState), refreshHeight);
        for (Executable caller : heightCallers) {
            if (!entry.deoptimize(caller)) throw new IllegalStateException("Window caller deoptimization failed: " + caller.getName());
        }
        List<HookHandle> installed = new ArrayList<>();
        try {
            for (Executable caller : heightCallers) installed.add(entry.intercept(caller, chain -> {
                if (!ready) return chain.proceed();
                Object controller = chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper()
                    || !(windowContext.get(controller) instanceof Context context) || !Entry.mainDisplay(context)) {
                    return chain.proceed();
                }
                if (window.get() != controller) window = new WeakReference<>(controller);
                View pending = pendingHome.get();
                if (pending != null) {
                    pendingHome.clear();
                    main.post(() -> applySafely(pending));
                }
                Integer depth = statusWindow.get();
                statusWindow.set(depth == null ? 1 : depth + 1);
                try { return chain.proceed(); }
                finally { if (depth == null) statusWindow.remove(); else statusWindow.set(depth); }
            }));
            for (Method target : List.of(simpleHeight, rotationHeight)) installed.add(entry.intercept(target, chain -> {
                Object nativeHeight = chain.proceed();
                if (!ready || statusWindow.get() == null || !(nativeHeight instanceof Integer px)
                    || !(chain.getArgs().get(0) instanceof Context context)) return nativeHeight;
                boolean portrait = chain.getArgs().size() == 2
                    ? ((int) chain.getArgs().get(1) == Surface.ROTATION_0 || (int) chain.getArgs().get(1) == Surface.ROTATION_180)
                    : Entry.portrait(context);
                View active = activeHome.get();
                return Policy.resizeWindow(active != null && active.isAttachedToWindow() && nativeHomeState,
                    Entry.mainDisplay(context), portrait)
                    ? Math.max(px, Math.round(height * context.getResources().getDisplayMetrics().density)) : nativeHeight;
            }));
            installed.add(entry.intercept(attach, chain -> {
                Object result = chain.proceed();
                if (ready && chain.getThisObject() instanceof View view && Entry.mainDisplay(view)) {
                    homeView = new WeakReference<>(view);
                    applySafely(view);
                }
                return result;
            }));
            installed.add(entry.intercept(setState, chain -> {
                Object result = chain.proceed();
                if (ready && Boolean.TRUE.equals(result) && Looper.myLooper() == Looper.getMainLooper()) {
                    nativeHomeState = ((int) chain.getArgs().get(0)) == 0; // SHADE, not KEYGUARD or SHADE_LOCKED.
                    View view = homeView.get();
                    if (view != null) main.post(() -> {
                        if (homeView.get() != view) return;
                        if (nativeHomeState) applySafely(view);
                        else restoreSafely(view);
                    });
                }
                return result;
            }));
            installed.add(entry.intercept(configuration, chain -> {
                View view = (View) chain.getThisObject();
                if (ready) restoreSafely(view);
                Object result = chain.proceed();
                if (ready) applySafely(view);
                return result;
            }));
            installed.add(entry.intercept(cutout, chain -> {
                Object result = chain.proceed();
                if (ready && chain.getThisObject() instanceof View view) {
                    Layout layout = find(view);
                    if (layout != null) layout.nativeCutoutUpdated();
                }
                return result;
            }));
            if (relocateSpeed) {
                try { speed = new NetworkSpeedRow(entry, host); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    Log.w(Entry.TAG, "speed: keeping the native position", error);
                }
            }
            ready = true;
        } catch (RuntimeException | LinkageError error) {
            installed.forEach(HookHandle::unhook);
            throw error;
        }
    }

    private Layout find(View root) {
        WeakReference<Layout> ref = states.get(root);
        return ref == null ? null : ref.get();
    }

    private void applySafely(View root) {
        if (!nativeHomeState || !root.isAttachedToWindow() || !Entry.mainDisplay(root) || !Entry.portrait(root.getContext())
            || rejected.containsKey(root)) return;
        if (window.get() == null) {
            pendingHome = new WeakReference<>(root);
            return;
        }
        if (find(root) != null) return;
        Layout layout = null;
        try {
            Object l = leftField.get(root), r = rightField.get(root);
            if (!(l instanceof LinearLayout left) || !(r instanceof View right) || left == right
                || !(left.getParent() instanceof LinearLayout parent) || right.getParent() != parent
                || !(left.getLayoutParams() instanceof LinearLayout.LayoutParams)
                || !(right.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
                Log.w(Entry.TAG, "rows: unfamiliar home parent; keeping native hierarchy");
                rejected.put(root, true);
                return;
            }
            List<Position> notifications = new ArrayList<>();
            for (Field field : List.of(dripField, fullscreenField)) {
                Object candidate = field.get(root);
                if (!(candidate instanceof View node) || !(node.getParent() instanceof ViewGroup group)
                    || !Policy.notificationParent(group, left, right) || notifications.stream().anyMatch(p -> p.view == node)) {
                    Log.w(Entry.TAG, "rows: unfamiliar notification parent; keeping native hierarchy");
                    rejected.put(root, true);
                    return;
                }
                notifications.add(new Position(node, group));
            }
            layout = new Layout(root, parent, left, right, notifications);
            layout.apply();
            states.put(root, new WeakReference<>(layout));
            activeHome = new WeakReference<>(root);
            queueRefresh();
            Log.i(Entry.TAG, "rows: primary portrait hierarchy applied");
        } catch (ReflectiveOperationException | RuntimeException error) {
            rejected.put(root, true);
            if (layout != null) {
                try { layout.restore(); } catch (ReflectiveOperationException | RuntimeException rollback) { error.addSuppressed(rollback); }
            }
            Log.w(Entry.TAG, "rows: layout reverted after failure", error);
        }
    }

    private void restoreSafely(View root) {
        Layout current = find(root);
        if (current == null) return;
        if (activeHome.get() == root) {
            activeHome.clear();
            queueRefresh();
        }
        try { current.restore(); states.remove(root); }
        catch (ReflectiveOperationException | RuntimeException error) {
            rejected.put(root, true);
            Log.w(Entry.TAG, "rows: restore failed; no further layout changes for this view", error);
        }
    }

    private void queueRefresh() {
        main.removeCallbacks(refresh);
        main.post(refresh);
    }

    private void refreshWindow() {
        Object controller = window.get();
        if (controller == null) return;
        try { refreshHeight.invoke(controller); }
        catch (ReflectiveOperationException | RuntimeException error) {
            View root = activeHome.get();
            if (root != null) {
                rejected.put(root, true);
                restoreSafely(root);
            }
            Log.w(Entry.TAG, "rows: window height refresh failed", error);
        }
    }

    private final class Layout implements View.OnAttachStateChangeListener {
        private final View root;
        private final Position left, right;
        private final List<Position> notifications;
        private final LinearLayout leftWrapper, rightWrapper, second;
        private final FrameLayout secondRight;
        private final Object originalLeftTag;
        private Policy.RowWidth measuredLeft, measuredRight;
        private NetworkSpeedRow.Placement speedPlacement;

        Layout(View root, LinearLayout parent, LinearLayout left, View right, List<Position> notifications) {
            this.root = root;
            this.left = new Position(left, parent);
            this.right = new Position(right, parent);
            this.notifications = notifications;
            originalLeftTag = left.getTag();
            leftWrapper = new LinearLayout(root.getContext());
            rightWrapper = new LinearLayout(root.getContext());
            second = new LinearLayout(root.getContext());
            secondRight = new FrameLayout(root.getContext());
            for (LinearLayout wrapper : List.of(leftWrapper, rightWrapper)) wrapper.setOrientation(LinearLayout.VERTICAL);
            second.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            leftWrapper.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> fit());
        }

        void apply() throws IllegalAccessException {
            replace(left, leftWrapper);
            replace(right, rightWrapper);
            measuredLeft = rowWidth(leftWrapper);
            measuredRight = rowWidth(rightWrapper);
            leftWrapper.addView(left.view, row());
            leftWrapper.addView(second, row());
            rightWrapper.addView(right.view, row());
            rightWrapper.addView(secondRight, row());
            for (Position node : notifications) {
                detach(node.view);
                LinearLayout.LayoutParams lp = node.params instanceof LinearLayout.LayoutParams original
                    ? new LinearLayout.LayoutParams(original)
                    : node.params instanceof ViewGroup.MarginLayoutParams margins
                        ? new LinearLayout.LayoutParams(margins)
                        : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.weight = 0;
                second.addView(node.view, lp);
            }
            leftField.set(root, leftWrapper);
            rightField.set(root, rightWrapper);
            left.view.setTag(SignalLeft.BASE_TAG);
            root.addOnAttachStateChangeListener(this);
            attachSpeed();
            fit();
        }

        private void attachSpeed() {
            if (speed == null || speedPlacement != null) return;
            try { speedPlacement = speed.mount(right.view, secondRight); }
            catch (RuntimeException error) { Log.w(Entry.TAG, "speed: row mount failed", error); }
        }

        private void detachSpeed() {
            if (speedPlacement == null) return;
            speedPlacement.close();
            speedPlacement = null;
        }

        @Override public void onViewAttachedToWindow(View view) {
            if (find(view) == this && Entry.portrait(view.getContext())) {
                activeHome = new WeakReference<>(view);
                attachSpeed();
                queueRefresh();
            }
        }

        @Override public void onViewDetachedFromWindow(View view) {
            detachSpeed();
            if (activeHome.get() == view) {
                activeHome.clear();
                queueRefresh();
            }
            // Defer reparenting until Android has finished dispatching the detach.
            main.post(() -> { if (!view.isAttachedToWindow() && find(view) == this) restoreSafely(view); });
        }

        void fit() {
            // Keep a strong reference through the attach-scoped listener. Native cutout code
            // may adjust the wrappers' widths; the first/second row weights stay internal.
            if (leftWrapper.getParent() != null && rightWrapper.getParent() != null) {
                gravity(leftWrapper, Gravity.TOP | Gravity.START);
                gravity(rightWrapper, Gravity.TOP | Gravity.END);
            }
        }

        void nativeCutoutUpdated() throws IllegalAccessException {
            fit();
            Policy.RowWidth latestLeft = ownedWidth(left, leftWrapper, leftField);
            Policy.RowWidth latestRight = ownedWidth(right, rightWrapper, rightField);
            // The host may mutate the existing LayoutParams directly without requesting
            // a new child measure. Refresh only the rows whose constraints changed.
            if (latestLeft != null && !latestLeft.equals(measuredLeft)) {
                measuredLeft = latestLeft;
                left.view.requestLayout();
            }
            if (latestRight != null && !latestRight.equals(measuredRight)) {
                measuredRight = latestRight;
                right.view.requestLayout();
            }
        }

        private Policy.RowWidth ownedWidth(Position position, LinearLayout wrapper, Field field)
            throws IllegalAccessException {
            return field.get(root) == wrapper && wrapper.getParent() == position.parent
                && position.view.getParent() == wrapper ? rowWidth(wrapper) : null;
        }

        void restore() throws IllegalAccessException {
            // Capture while the host fields and parents still identify our wrappers.
            Policy.RowWidth restoreLeft = ownedWidth(left, leftWrapper, leftField);
            Policy.RowWidth restoreRight = ownedWidth(right, rightWrapper, rightField);
            detachSpeed();
            root.removeOnAttachStateChangeListener(this);
            if (SignalLeft.BASE_TAG.equals(left.view.getTag())) left.view.setTag(originalLeftTag);
            if (leftField.get(root) == leftWrapper) leftField.set(root, left.view);
            if (rightField.get(root) == rightWrapper) rightField.set(root, right.view);
            detach(leftWrapper);
            detach(rightWrapper);
            List<Position> wings = new ArrayList<>(List.of(left, right));
            wings.sort(Comparator.comparingInt(p -> p.index));
            for (Position wing : wings) {
                boolean isLeft = wing == left;
                wing.restoreWidth(isLeft ? restoreLeft : restoreRight);
                wing.restore(isLeft ? leftWrapper : rightWrapper);
            }
            for (Position node : notifications.stream().sorted(Comparator.comparingInt(p -> p.index)).toList()) node.restore(second);
        }
    }

    private static void gravity(LinearLayout layout, int desired) {
        if (layout.getGravity() != desired) layout.setGravity(desired);
    }

    private static void replace(Position original, LinearLayout wrapper) {
        int current = original.parent.indexOfChild(original.view);
        if (current < 0) throw new IllegalStateException("original view changed parent before modification");
        detach(original.view);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams((LinearLayout.LayoutParams) original.params);
        params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        original.parent.addView(wrapper, current, params);
    }

    private static LinearLayout.LayoutParams row() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
    }

    private static Policy.RowWidth rowWidth(View view) {
        return view.getLayoutParams() instanceof LinearLayout.LayoutParams params ? rowWidth(params) : null;
    }

    private static Policy.RowWidth rowWidth(LinearLayout.LayoutParams params) {
        return new Policy.RowWidth(params.width, params.weight);
    }

    private static void detach(View view) {
        if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
    }

    private static final class Position {
        final View view;
        final ViewGroup parent;
        final int index;
        final ViewGroup.LayoutParams params;
        final Policy.RowWidth mountedWidth;
        Position(View view, ViewGroup parent) {
            this.view = view;
            this.parent = parent;
            this.index = parent.indexOfChild(view);
            this.params = view.getLayoutParams();
            this.mountedWidth = rowWidth(view);
        }
        void restoreWidth(Policy.RowWidth latest) {
            if (params instanceof LinearLayout.LayoutParams layout) {
                Policy.RowWidth width = Policy.restoredRowWidth(rowWidth(layout), mountedWidth, latest);
                layout.width = width.width();
                layout.weight = width.weight();
            }
        }
        void restore(ViewGroup ownedParent) {
            if (view.getParent() == parent) return;
            if (view.getParent() != null && view.getParent() != ownedParent) return;
            detach(view);
            parent.addView(view, Math.min(Math.max(0, index), parent.getChildCount()), params);
        }
    }
}
