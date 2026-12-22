// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.os.PowerManager;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.text.DecimalFormatSymbols;
import java.util.WeakHashMap;

final class Seconds {
    private final Entry entry;
    private final ClassLoader host;
    private final WeakHashMap<TextView, Tick> clocks = new WeakHashMap<>();

    Seconds(Entry entry, ClassLoader host) { this.entry = entry; this.host = host; }

    void install() throws ReflectiveOperationException {
        Class<?> clock = Entry.type(host, "statusbar.views.MiuiClock");
        Method update = Entry.method(clock, "updateTime");
        Method attach = Entry.method(clock, "onAttachedToWindow");
        HookHandle attached = entry.intercept(attach, chain -> {
            Object result = chain.proceed();
            if (chain.getThisObject() instanceof TextView v && homeClock(v)) state(v, update).observe(v);
            return result;
        });
        try {
            entry.intercept(update, chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof TextView v && homeClock(v)) {
                    Tick tick = state(v, update);
                    tick.observe(v);
                    if (eligible(v)) tick.render(v);
                    else tick.pause(v);
                }
                return result;
            });
        } catch (RuntimeException | LinkageError error) {
            attached.unhook();
            throw error;
        }
    }

    private Tick state(TextView view, Method update) {
        return clocks.computeIfAbsent(view, v -> new Tick(v, update));
    }

    private static boolean homeClock(TextView view) {
        if (!view.isAttachedToWindow() || !Entry.mainDisplay(view)) return false;
        int id = view.getResources().getIdentifier("clock", "id", Policy.SYSTEM_UI);
        if (id == 0 || id != view.getId()) return false;
        Object parent = view.getParent();
        while (parent instanceof View p) {
            if (p.getClass().getName().equals("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView")) return true;
            parent = p.getParent();
        }
        return false;
    }

    private static boolean eligible(TextView view) {
        if (!view.isAttachedToWindow() || !view.isShown() || !Entry.mainDisplay(view)) return false;
        PowerManager power = view.getContext().getSystemService(PowerManager.class);
        return power != null && power.isInteractive();
    }

    private static final class Tick implements Runnable, ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private final WeakReference<TextView> view;
        private final Method update;
        private final Object marker = new Object();
        private ViewTreeObserver observer;
        private boolean scheduled;
        private boolean faulted;

        Tick(TextView view, Method update) { this.view = new WeakReference<>(view); this.update = update; }

        void observe(TextView current) {
            if (observer != null || !current.isAttachedToWindow()) return;
            observer = current.getViewTreeObserver();
            if (!observer.isAlive()) { observer = null; return; }
            observer.addOnPreDrawListener(this);
            current.addOnAttachStateChangeListener(this);
        }

        void pause(TextView current) {
            if (scheduled) current.removeCallbacks(this);
            scheduled = false;
        }

        @Override public boolean onPreDraw() {
            TextView current = view.get();
            if (!scheduled && !faulted && current != null && eligible(current)) render(current);
            return true;
        }

        @Override public void onViewAttachedToWindow(View current) {}

        @Override public void onViewDetachedFromWindow(View current) {
            pause((TextView) current);
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
            current.removeOnAttachStateChangeListener(this);
            faulted = false;
        }

        void render(TextView current) {
            if (faulted) return;
            CharSequence base = current.getText();
            if (base == null || base.length() == 0) return;
            SpannableStringBuilder output = new SpannableStringBuilder(base);
            int stale = output.getSpanStart(marker);
            if (stale >= 0 && output.getSpanEnd(marker) == output.length()) output.delete(stale, output.length());
            long now = System.currentTimeMillis();
            var locale = current.getResources().getConfiguration().getLocales().get(0);
            char zero = DecimalFormatSymbols.getInstance(locale).getZeroDigit();
            int start = output.length();
            output.append(Policy.suffix(now, zero));
            output.setSpan(marker, start, output.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            current.setText(output, TextView.BufferType.SPANNABLE);
            pause(current);
            scheduled = current.postDelayed(this, Policy.nextSecondDelay(now));
        }

        @Override public void run() {
            TextView current = view.get();
            scheduled = false;
            if (current == null || !eligible(current)) return;
            try { update.invoke(current); }
            catch (IllegalAccessException | InvocationTargetException error) {
                faulted = true;
                android.util.Log.w(Entry.TAG, "seconds: native refresh failed; tick stopped", error);
            }
        }
    }
}
