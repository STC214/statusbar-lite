// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/** Mirrors only the original HOME speed view, leaving its IconManager ownership intact. */
final class NetworkSpeedRow {
    private final Class<?> nativeType;
    private final Field number, unit, visible, blocked, numberText;
    private final Method setBlocked;
    private final WeakHashMap<View, Placement> bindings = new WeakHashMap<>();
    private View ownWrite;

    NetworkSpeedRow(Entry entry, ClassLoader host) throws ReflectiveOperationException {
        nativeType = Entry.type(host, "statusbar.views.NetworkSpeedView");
        number = Entry.field(nativeType, "mNetworkSpeedNumber");
        unit = Entry.field(nativeType, "mNetworkSpeedUnit");
        visible = Entry.field(nativeType, "mVisibleByController");
        blocked = Entry.field(nativeType, "mBlocked");
        numberText = Entry.field(nativeType, "mNetworkSpeedNumberText");
        setBlocked = Entry.method(nativeType, "setBlocked", boolean.class);
        List<Method> setters = List.of(Entry.method(nativeType, "setNetworkSpeed", String.class, String.class),
            Entry.method(nativeType, "setVisibilityByController", boolean.class),
            Entry.method(nativeType, "onDarkChanged", ArrayList.class, float.class, int.class));
        List<HookHandle> handles = new ArrayList<>();
        try {
            handles.add(entry.intercept(setBlocked, chain -> {
                Object target = chain.getThisObject();
                if (!(target instanceof View view) || view == ownWrite) return chain.proceed();
                Placement placement = bindings.get(view);
                if (placement == null) return chain.proceed();
                boolean nativeRequest = (boolean) chain.getArgs().get(0);
                placement.nativeBlocked = nativeRequest;
                Object result = placement.ownedBlock && !nativeRequest
                    ? chain.proceed(new Object[]{true}) : chain.proceed();
                placement.update();
                return result;
            }));
            for (Method method : setters) handles.add(entry.intercept(method, chain -> {
                Object result = chain.proceed();
                Placement placement = bindings.get(chain.getThisObject());
                if (placement != null) placement.update();
                return result;
            }));
        } catch (RuntimeException | LinkageError error) {
            handles.forEach(HookHandle::unhook);
            throw error;
        }
    }

    Placement mount(View firstRow, FrameLayout secondRow) {
        Placement value = new Placement(firstRow, secondRow);
        value.start();
        return value;
    }

    private void set(View view, boolean value) throws ReflectiveOperationException {
        View previous = ownWrite;
        ownWrite = view;
        try { setBlocked.invoke(view, value); }
        finally { ownWrite = previous; }
    }

    private View sourceIn(View root) {
        if (nativeType.isInstance(root)) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View match = sourceIn(group.getChildAt(i));
            if (match != null) return match;
        }
        return null;
    }

    private static boolean inside(View view, View root) {
        for (Object current = view; current instanceof View ancestor; current = ancestor.getParent()) {
            if (ancestor == root) return true;
        }
        return false;
    }

    private static String ancestry(View view) {
        StringBuilder path = new StringBuilder();
        for (Object current = view; current instanceof View node; current = node.getParent()) {
            if (!path.isEmpty()) path.append(" <- ");
            path.append(node.getClass().getName());
        }
        return path.toString();
    }

    final class Placement implements ViewTreeObserver.OnPreDrawListener {
        private final View firstRow;
        private final FrameLayout secondRow;
        private final TextView mirror;
        private View source;
        private ViewTreeObserver observer;
        private long nextSearch;
        private boolean nativeBlocked, ownedBlock, closed;
        private boolean searchReported, stateReported;

        Placement(View firstRow, FrameLayout secondRow) {
            this.firstRow = firstRow;
            this.secondRow = secondRow;
            mirror = new TextView(secondRow.getContext());
            mirror.setSingleLine(true);
            mirror.setIncludeFontPadding(false);
            mirror.setEllipsize(TextUtils.TruncateAt.END);
            mirror.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            mirror.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            mirror.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            mirror.setVisibility(View.GONE);
        }

        void start() {
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL);
            secondRow.addView(mirror, params);
            observer = firstRow.getViewTreeObserver();
            if (observer.isAlive()) observer.addOnPreDrawListener(this);
            onPreDraw();
        }

        @Override public boolean onPreDraw() {
            if (closed) return true;
            if (source != null && inside(source, firstRow)) return true;
            long now = SystemClock.uptimeMillis();
            if (now < nextSearch) return true;
            nextSearch = now + 200;
            release();
            View candidate = sourceIn(firstRow);
            if (candidate == null) {
                if (!searchReported) {
                    View anywhere = sourceIn(firstRow.getRootView());
                    String location = anywhere == null ? "not present in root" : "outside right row at " + ancestry(anywhere);
                    Log.i(Entry.TAG, "speed: source lookup; right=" + firstRow.getClass().getName() + "; " + location);
                    searchReported = true;
                }
                return true;
            }
            if (bindings.containsKey(candidate)) return true;
            try {
                nativeBlocked = blocked.getBoolean(candidate);
                source = candidate;
                bindings.put(source, this);
                Log.i(Entry.TAG, "speed: source found at " + ancestry(source) + "; visible=" + visible.getBoolean(source)
                    + "; blocked=" + nativeBlocked + "; number=" + number.get(source) + "; unit=" + unit.get(source));
                update();
            } catch (ReflectiveOperationException | RuntimeException error) {
                fail(error);
            }
            return true;
        }

        void update() {
            if (closed || source == null) return;
            try {
                String display = Policy.secondRowSpeed(visible.getBoolean(source), nativeBlocked,
                    (CharSequence) number.get(source), (CharSequence) unit.get(source));
                boolean show = !display.isEmpty() && secondRow.isAttachedToWindow() && inside(source, firstRow);
                if (!stateReported) {
                    Log.i(Entry.TAG, "speed: display state=" + display + "; secondAttached=" + secondRow.isAttachedToWindow()
                        + "; inRight=" + inside(source, firstRow));
                    stateReported = true;
                }
                if (show) {
                    if (!TextUtils.equals(mirror.getText(), display)) mirror.setText(display);
                    if (numberText.get(source) instanceof TextView nativeText && mirror.getCurrentTextColor() != nativeText.getCurrentTextColor()) {
                        mirror.setTextColor(nativeText.getCurrentTextColor());
                    }
                    if (mirror.getVisibility() != View.VISIBLE) mirror.setVisibility(View.VISIBLE);
                    if (!ownedBlock) {
                        ownedBlock = true;
                        set(source, true);
                        Log.i(Entry.TAG, "speed: HOME native reading moved to row 2");
                    }
                } else {
                    mirror.setVisibility(View.GONE);
                    restoreSource();
                }
            } catch (ReflectiveOperationException | RuntimeException error) { fail(error); }
        }

        private void restoreSource() throws ReflectiveOperationException {
            if (source != null && ownedBlock) {
                set(source, nativeBlocked);
                ownedBlock = false;
            }
        }

        private void release() {
            if (source != null) {
                try { restoreSource(); }
                catch (ReflectiveOperationException | RuntimeException error) { Log.w(Entry.TAG, "speed: native restore failed", error); }
                finally {
                    bindings.remove(source);
                    source = null;
                    ownedBlock = false;
                }
            }
            mirror.setVisibility(View.GONE);
        }

        void close() {
            closed = true;
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
            release();
            secondRow.removeView(mirror);
        }

        private void fail(Exception error) {
            Log.w(Entry.TAG, "speed: reverting to the native path", error);
            close();
        }
    }
}
