// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Adds a native HOME icon-manager group for signal slots beside the clock. */
final class SignalLeft {
    static final String BASE_TAG = "StatusBarLite.leftBase";
    private static final String GROUP_TAG = "StatusBarLite.leftSignals";
    private static final Set<String> SIGNALS = Set.of("no_sim", "hd", "mobile", "demo_mobile",
        "airplane", "hotspot", "wifi", "demo_wifi");

    private final Entry entry;
    private final ClassLoader host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<View, Installed> installed = new WeakHashMap<>();
    private final Set<ViewGroup> leftGroups = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private Object factory;
    private Method createManager;
    private Field managerGroup, managerLocation;

    SignalLeft(Entry entry, ClassLoader host) { this.entry = entry; this.host = host; }

    void install() throws ReflectiveOperationException {
        Class<?> factoryType = Entry.type(host, "statusbar.phone.ui.TintedIconManager$Factory");
        Class<?> locationType = Entry.type(host, "statusbar.phone.StatusBarLocation");
        createManager = Entry.method(factoryType, "createMiuiIconManager", ViewGroup.class,
            locationType, boolean.class, int.class);
        Class<?> phone = Entry.type(host, "statusbar.phone.MiuiPhoneStatusBarView");
        Class<?> iconManager = Entry.type(host, "statusbar.phone.ui.IconManager");
        managerGroup = Entry.field(iconManager, "mGroup");
        managerLocation = Entry.field(iconManager, "mLocation");
        Method setBlockList = Entry.method(iconManager, "setBlockList", List.class);
        Class<?> iconContainer = Entry.type(host, "statusbar.views.MiuiStatusIconContainer");
        Method setIgnored = Entry.method(iconContainer, "setIgnoredSlots", List.class);
        Method addIgnored = Entry.method(iconContainer, "addIgnoredSlots", List.class);
        Method attach = Entry.method(phone, "onAttachedToWindow");
        Method detach = Entry.method(phone, "onDetachedFromWindow");
        List<HookHandle> hooks = new ArrayList<>();
        try {
            hooks.add(entry.intercept(createManager, chain -> {
                factory = chain.getThisObject();
                return chain.proceed();
            }));
            hooks.add(entry.intercept(setBlockList, chain -> {
                Object group = managerGroup.get(chain.getThisObject());
                if (group instanceof ViewGroup view && !leftGroups.contains(view)
                    && isHomeManager(chain.getThisObject(), view) && chain.getArgs().get(0) instanceof List<?> list) {
                    return chain.proceed(new Object[]{withSignals(list)});
                }
                return chain.proceed();
            }));
            hooks.add(entry.intercept(setIgnored, chain -> {
                View view = (View) chain.getThisObject();
                if (leftGroups.contains(view)) return chain.proceed(new Object[]{withoutSignals(allSlots(view))});
                if (Entry.mainDisplay(view) && hasPhoneAncestor(view) && chain.getArgs().get(0) instanceof List<?> list) {
                    return chain.proceed(new Object[]{withSignals(list)});
                }
                return chain.proceed();
            }));
            hooks.add(entry.intercept(addIgnored, chain -> {
                View view = (View) chain.getThisObject();
                if (leftGroups.contains(view) && chain.getArgs().get(0) instanceof List<?> list) {
                    List<String> additions = new ArrayList<>();
                    for (Object item : list) if (item instanceof String slot && !SIGNALS.contains(slot)) additions.add(slot);
                    return chain.proceed(new Object[]{additions});
                }
                if (Entry.mainDisplay(view) && hasPhoneAncestor(view) && chain.getArgs().get(0) instanceof List<?> list) {
                    return chain.proceed(new Object[]{withSignals(list)});
                }
                return chain.proceed();
            }));
            hooks.add(entry.intercept(attach, chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof View root) main.post(() -> installOn(root, locationType));
                return result;
            }));
            hooks.add(entry.intercept(detach, chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof View root) main.post(() -> removeFrom(root));
                return result;
            }));
        } catch (RuntimeException | LinkageError error) {
            hooks.forEach(HookHandle::unhook);
            throw error;
        }
    }

    private boolean isHomeManager(Object manager, ViewGroup group) throws ReflectiveOperationException {
        Object location = managerLocation.get(manager);
        return location instanceof Enum<?> e && e.name().equals("HOME") && Entry.mainDisplay(group);
    }

    private void installOn(View root, Class<?> locationType) {
        if (!root.isAttachedToWindow() || !Entry.mainDisplay(root) || !Entry.portrait(root.getContext())
            || installed.containsKey(root)) return;
        try {
            if (factory == null) throw new IllegalStateException("native icon-manager factory is not ready");
            Field leftField = Entry.field(root.getClass(), "mStatusBarLeftContainer");
            View rawLeft = (View) leftField.get(root);
            ViewGroup base = findBase(rawLeft);
            if (base == null) throw new IllegalStateException("left status-bar container missing");
            Object original = Entry.field(root.getClass(), "mDarkIconManager").get(root);
            if (original == null) throw new IllegalStateException("native home icon manager missing");
            Field controllerField = Entry.field(original.getClass(), "mController");
            Object controller = controllerField.get(original);
            if (controller == null) throw new IllegalStateException("native icon controller missing");
            boolean light = readBoolean(original, "mLight", false);
            int color = readInt(original, "mColor", 0);
            Object home = Enum.valueOf((Class<? extends Enum>) locationType, "HOME");
            ViewGroup group = newIconContainer(root.getContext());
            group.setTag(GROUP_TAG);
            group.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            int index = base.getChildCount();
            Object drip = Entry.field(root.getClass(), "mDripStatusBarNotificationIconArea").get(root);
            if (drip instanceof View notification && notification.getParent() == base) index = base.indexOfChild(notification);
            base.addView(group, index, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
            leftGroups.add(group);
            Object leftManager = createManager.invoke(factory, group, home, light, color);
            Method setList = Entry.method(leftManager.getClass(), "setBlockList", List.class);
            setList.invoke(leftManager, withoutSignals(allSlotsFrom(controller)));
            Class<?> iconManagerType = Entry.type(host, "statusbar.phone.ui.IconManager");
            Method addGroup = Entry.method(controller.getClass(), "addIconGroup", iconManagerType);
            addGroup.invoke(controller, leftManager);
            Method ignored = Entry.method(group.getClass(), "setIgnoredSlots", List.class);
            ignored.invoke(group, withoutSignals(allSlotsFrom(controller)));
            installed.put(root, new Installed(group, leftManager, controller));
            Log.i(Entry.TAG, "signals left: native HOME signal group installed");
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(Entry.TAG, "signals left: retaining native right-side icons", error);
        }
    }

    private void removeFrom(View root) {
        Installed value = installed.remove(root);
        if (value == null) return;
        try {
            Method remove = Entry.method(value.controller().getClass(), "removeIconGroup",
                Entry.type(host, "statusbar.phone.ui.IconManager"));
            remove.invoke(value.controller(), value.manager());
            Entry.method(value.manager().getClass(), "destroy").invoke(value.manager());
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(Entry.TAG, "signals left: native group teardown incomplete", error);
        } finally {
            leftGroups.remove(value.group());
            if (value.group().getParent() instanceof ViewGroup parent) parent.removeView(value.group());
        }
    }

    private ViewGroup newIconContainer(Context context) throws ReflectiveOperationException {
        Class<?> type = Entry.type(host, "statusbar.views.MiuiStatusIconContainer");
        Constructor<?> constructor = type.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        return (ViewGroup) constructor.newInstance(context);
    }

    private List<String> allSlots(View view) {
        View root = view.getRootView();
        try {
            Object original = Entry.field(root.getClass(), "mDarkIconManager").get(root);
            Object controller = Entry.field(original.getClass(), "mController").get(original);
            return allSlotsFrom(controller);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return new ArrayList<>(Policy.selected(Set.of()).isEmpty() ? List.of("vpn", "bluetooth", "mobile", "wifi") : List.of());
        }
    }

    private List<String> allSlotsFrom(Object controller) throws ReflectiveOperationException {
        Object iconList = Entry.field(controller.getClass(), "mStatusBarIconList").get(controller);
        Object slots = Entry.field(iconList.getClass(), "mSlots").get(iconList);
        if (!(slots instanceof List<?> values)) throw new IllegalStateException("native slot list missing");
        List<String> result = new ArrayList<>();
        for (Object slot : values) {
            Object name = Entry.field(slot.getClass(), "mName").get(slot);
            if (name instanceof String value) result.add(value);
        }
        return result;
    }

    private static List<String> withSignals(List<?> input) {
        LinkedHashSet<String> result = strings(input);
        result.addAll(SIGNALS);
        return new ArrayList<>(result);
    }

    private static List<String> withoutSignals(List<String> input) {
        List<String> result = new ArrayList<>();
        for (String value : input) if (!SIGNALS.contains(value)) result.add(value);
        return result;
    }

    private static LinkedHashSet<String> strings(List<?> input) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Object value : input) if (value instanceof String slot) result.add(slot);
        return result;
    }

    private boolean readBoolean(Object target, String name, boolean fallback) {
        try { return Entry.field(target.getClass(), name).getBoolean(target); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return fallback; }
    }

    private int readInt(Object target, String name, int fallback) {
        try { return Entry.field(target.getClass(), name).getInt(target); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return fallback; }
    }

    private static ViewGroup findBase(View view) {
        if (view instanceof ViewGroup group && BASE_TAG.equals(group.getTag())) return group;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            ViewGroup match = findBase(group.getChildAt(i));
            if (match != null) return match;
        }
        return view instanceof ViewGroup group ? group : null;
    }

    private static boolean hasPhoneAncestor(View view) {
        for (android.content.Context context = view.getContext(); context != null;) {
            if (context.getClass().getName().contains("MiuiPhoneStatusBarView")) return true;
            if (!(context instanceof android.content.ContextWrapper wrapper)) break;
            context = wrapper.getBaseContext();
        }
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            if (current.getClass().getName().contains("MiuiPhoneStatusBarView")) return true;
        }
        return false;
    }

    private record Installed(ViewGroup group, Object manager, Object controller) {}
}
