// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Adds a native HOME icon-manager group for signal slots beside the clock. */
final class SignalLeft {
    static final String BASE_TAG = "StatusBarLite.leftBase";
    private static final String GROUP_TAG = "StatusBarLite.leftSignals";
    private static final Set<String> SIGNALS = Set.of("no_sim", "nosim", "hd", "mobile", "demo_mobile",
        "mobile_type", "mobile_network_type", "mobile_data", "mobile_voice", "stacked_mobile", "airplane", "hotspot",
        "wifi", "demo_wifi");

    private final Entry entry;
    private final ClassLoader host;
    private final Set<String> movedSlots;
    private final boolean movingSignals;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<View, Installed> installed = new WeakHashMap<>();
    private final Set<View> rejected = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<ViewGroup> leftGroups = java.util.Collections.newSetFromMap(new WeakHashMap<>());
    private Object factory;
    private Object iconController;
    private boolean factoryTintReady, factoryLight;
    private int factoryColor;
    private Method createManager;
    private Field managerGroup, managerLocation;

    SignalLeft(Entry entry, ClassLoader host, Policy.Config config) {
        this.entry = entry;
        this.host = host;
        this.movingSignals = config.signalsLeft();
        Set<String> moved = new LinkedHashSet<>(config.leftIcons());
        if (movingSignals) moved.addAll(SIGNALS);
        this.movedSlots = Set.copyOf(moved);
    }

    void install() throws ReflectiveOperationException {
        Class<?> factoryType = Entry.type(host, "statusbar.phone.ui.TintedIconManager$Factory");
        Class<?> locationType = Entry.type(host, "statusbar.phone.StatusBarLocation");
        createManager = Entry.method(factoryType, "createMiuiIconManager", ViewGroup.class,
            locationType, boolean.class, int.class);
        Class<?> phone = Entry.type(host, "statusbar.phone.MiuiPhoneStatusBarView");
        Class<?> iconManager = Entry.type(host, "statusbar.phone.ui.IconManager");
        Class<?> controllerType = Entry.type(host, "statusbar.phone.ui.StatusBarIconControllerImpl");
        Method addIconGroup = Entry.method(controllerType, "addIconGroup", iconManager);
        managerGroup = Entry.field(iconManager, "mGroup");
        managerLocation = Entry.field(iconManager, "mLocation");
        Field managerController = Entry.field(iconManager, "mController");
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
                Object result = chain.proceed();
                Object[] args = chain.getArgs().toArray();
                if (args.length == 4 && args[1] instanceof Enum<?> location && location.name().equals("HOME")
                    && args[2] instanceof Boolean light && args[3] instanceof Integer color) {
                    factoryLight = light;
                    factoryColor = color;
                    factoryTintReady = true;
                }
                return result;
            }));
            hooks.add(entry.intercept(addIconGroup, chain -> {
                Object manager = chain.getArgs().get(0);
                Object group = managerGroup.get(manager);
                Object location = managerLocation.get(manager);
                Object result = chain.proceed();
                if (location instanceof Enum<?> homeLocation && homeLocation.name().equals("HOME")) {
                    iconController = chain.getThisObject();
                    View root = group instanceof View view ? phoneRoot(view) : null;
                    Log.i(Entry.TAG, "signals left: captured HOME controller from addIconGroup; attachedRoot=" + (root != null));
                    if (root != null) main.post(() -> installOn(root, locationType));
                }
                return result;
            }));
            hooks.add(entry.intercept(setBlockList, chain -> {
                Object group = managerGroup.get(chain.getThisObject());
                if (group instanceof View view && Entry.mainDisplay(view) && hasPhoneAncestor(view)) {
                    Object candidate = managerController.get(chain.getThisObject());
                    if (candidate != null) {
                        iconController = candidate;
                        View root = phoneRoot(view);
                        if (root != null) main.post(() -> installOn(root, locationType));
                    }
                }
                return chain.proceed();
            }));
            hooks.add(entry.intercept(setIgnored, chain -> {
                View view = (View) chain.getThisObject();
                if (leftGroups.contains(view)) return chain.proceed(new Object[]{withoutSignals(allSlots(view))});
                return chain.proceed();
            }));
            hooks.add(entry.intercept(addIgnored, chain -> {
                View view = (View) chain.getThisObject();
                if (leftGroups.contains(view) && chain.getArgs().get(0) instanceof List<?> list) {
                    List<String> additions = new ArrayList<>();
                    for (Object item : list) if (item instanceof String slot && !movedSlots.contains(slot)) additions.add(slot);
                    return chain.proceed(new Object[]{additions});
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

    private boolean leftReady(View view) {
        View root = phoneRoot(view);
        return !leftGroups.contains(view) && root != null && installed.containsKey(root)
            && Entry.portrait(root.getContext()) && Entry.unlocked(root.getContext());
    }

    Set<String> filterUnblock(View view, Set<String> selected) {
        if (leftGroups.contains(view)) return Set.of(); // keep the left allow-list intact
        return leftReady(view) ? Policy.rightUnblock(selected, movedSlots) : selected;
    }

    private void installOn(View root, Class<?> locationType) {
        if (!root.isAttachedToWindow() || !Entry.mainDisplay(root) || !Entry.portrait(root.getContext())
            || installed.containsKey(root) || rejected.contains(root)) return;
        ViewGroup group = null;
        Object manager = null, controller = null;
        Method removeGroup = null;
        boolean registering = false;
        try {
            if (factory == null) throw new IllegalStateException("native icon-manager factory is not ready");
            Field leftField = Entry.field(root.getClass(), "mStatusBarLeftContainer");
            View rawLeft = (View) leftField.get(root);
            ViewGroup base = findBase(rawLeft);
            if (base == null) throw new IllegalStateException("left status-bar container missing");
            Object original = Entry.field(root.getClass(), "mDarkIconManager").get(root);
            if (original == null) throw new IllegalStateException("native home icon manager missing");
            Field controllerField = Entry.field(original.getClass(), "mController");
            controller = controllerField.get(original);
            if (controller == null) controller = iconController;
            if (controller == null) return; // Native addIconGroup will retry.
            iconController = controller;
            boolean light = factoryTintReady ? factoryLight : readBoolean(original, "mLight", false);
            int color = factoryTintReady ? factoryColor : readInt(original, "mColor", 0);
            Object home = Enum.valueOf((Class<? extends Enum>) locationType, "HOME");
            group = newIconContainer(root.getContext());
            Placement placement = new Placement(root, group);
            Class<?> iconManagerType = Entry.type(host, "statusbar.phone.ui.IconManager");
            Method setList = Entry.method(iconManagerType, "setBlockList", List.class);
            Method addGroup = Entry.method(controller.getClass(), "addIconGroup", iconManagerType);
            removeGroup = Entry.method(controller.getClass(), "removeIconGroup", iconManagerType);
            Method ignored = Entry.method(group.getClass(), "setIgnoredSlots", List.class);
            List<String> nativeSlots = allSlotsFrom(controller);
            if (nativeSlots.stream().noneMatch(movedSlots::contains)) return;
            List<String> leftBlockList = withoutSignals(nativeSlots);
            group.setTag(GROUP_TAG);
            group.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            int index = base.getChildCount();
            Object drip = Entry.field(root.getClass(), "mDripStatusBarNotificationIconArea").get(root);
            if (drip instanceof View notification && notification.getParent() == base) index = base.indexOfChild(notification);
            base.addView(group, index, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
            leftGroups.add(group);
            manager = createManager.invoke(factory, group, home, light, color);
            setList.invoke(manager, leftBlockList);
            registering = true;
            addGroup.invoke(controller, manager);
            ignored.invoke(group, leftBlockList);
            installed.put(root, new Installed(group, manager, controller, placement));
            placement.observer.addOnPreDrawListener(placement);
            Log.i(Entry.TAG, "signals left: native HOME signal group installed; slots=" + nativeSlots
                + "; leftBlockList=" + leftBlockList + "; children=" + group.getChildCount());
        } catch (ReflectiveOperationException | RuntimeException error) {
            rejected.add(root);
            if (installed.containsKey(root)) removeFrom(root);
            else {
                if (registering) try { removeGroup.invoke(controller, manager); }
                catch (ReflectiveOperationException | RuntimeException cleanup) { error.addSuppressed(cleanup); }
                if (group != null) {
                    leftGroups.remove(group);
                    if (group.getParent() instanceof ViewGroup parent) parent.removeView(group);
                }
            }
            Log.w(Entry.TAG, "signals left: retaining native right-side icons", error);
        }
    }

    private void removeFrom(View root) {
        Installed value = installed.remove(root);
        if (value == null) return;
        value.placement().close();
        try {
            Method remove = Entry.method(value.controller().getClass(), "removeIconGroup",
                Entry.type(host, "statusbar.phone.ui.IconManager"));
            remove.invoke(value.controller(), value.manager());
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
            if (iconController != null) return allSlotsFrom(iconController);
            Object original = Entry.field(root.getClass(), "mDarkIconManager").get(root);
            Object controller = Entry.field(original.getClass(), "mController").get(original);
            return allSlotsFrom(controller);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(Entry.TAG, "signals left: could not enumerate native slots; refusing guessed fallback", error);
            return new ArrayList<>();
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

    private List<String> withoutSignals(List<String> input) {
        List<String> result = new ArrayList<>();
        for (String value : input) if (!movedSlots.contains(value)) result.add(value);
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
        if (!(view instanceof LinearLayout layout)) return null;
        if (layout.getOrientation() == LinearLayout.HORIZONTAL) return layout;
        return layout.getChildAt(0) instanceof LinearLayout first && BASE_TAG.equals(first.getTag())
            && first.getOrientation() == LinearLayout.HORIZONTAL ? first : null;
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

    private static View phoneRoot(View view) {
        View root = null;
        for (View current = view; current != null;
             current = current.getParent() instanceof View parent ? parent : null) {
            if (current.getClass().getName().equals("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView")) {
                root = current;
            }
        }
        return root;
    }

    private final class Placement implements ViewTreeObserver.OnPreDrawListener {
        private final View root;
        private final ViewGroup left;
        private final ViewTreeObserver observer;
        private final Field rightArea, rightIcons, darkDispatcher;
        private final Field ignoredSlots;
        private final Method addReceiver, removeReceiver;
        private final Method getSlot, isIconVisible;
        private final Class<?> displayable;
        private final Class<?> receiverType;
        private final int singleTypeId;
        private final Set<View> tinted = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<View, Float> suppressed = new IdentityHashMap<>();
        private final Map<View, Set<String>> ignoredByUs = new IdentityHashMap<>();
        private Object dispatcher;

        Placement(View root, ViewGroup left) throws ReflectiveOperationException {
            this.root = root;
            this.left = left;
            observer = root.getViewTreeObserver();
            rightArea = Entry.field(root.getClass(), "mSystemIconArea");
            rightIcons = Entry.field(root.getClass(), "mStatusBarStatusIcons");
            ignoredSlots = Entry.field(Entry.type(host, "statusbar.views.MiuiStatusIconContainer"), "ignoredSlots");
            darkDispatcher = Entry.field(root.getClass(), "mDarkIconDispatcher");
            Class<?> type = Entry.type(host, "plugins.DarkIconDispatcher");
            receiverType = Entry.type(host, "plugins.DarkIconDispatcher$DarkReceiver");
            addReceiver = Entry.method(type, "addDarkReceiver", receiverType);
            removeReceiver = Entry.method(type, "removeDarkReceiver", receiverType);
            displayable = Entry.type(host, "statusbar.StatusIconDisplayable");
            getSlot = Entry.method(displayable, "getSlot");
            isIconVisible = Entry.method(displayable, "isIconVisible");
            singleTypeId = root.getResources().getIdentifier("mobile_type_single", "id", Policy.SYSTEM_UI);
        }

        @Override public boolean onPreDraw() {
            try {
                boolean home = Entry.portrait(root.getContext()) && Entry.unlocked(root.getContext());
                int visibility = home ? View.VISIBLE : View.GONE;
                if (left.getVisibility() != visibility) {
                    left.setVisibility(visibility);
                    restoreBadges();
                    clearIgnored();
                    return false;
                }
                if (!home || !left.isShown()) {
                    restoreBadges();
                    clearIgnored();
                    return true;
                }
                Object current = darkDispatcher.get(root);
                if (dispatcher != current) {
                    clearTint();
                    dispatcher = current;
                }
                if (dispatcher != null) {
                    for (View child : List.copyOf(tinted)) if (child.getParent() != left) {
                        removeReceiver.invoke(dispatcher, child);
                        tinted.remove(child);
                    }
                    for (int i = 0; i < left.getChildCount(); i++) {
                        View child = left.getChildAt(i);
                        if (child.getWidth() > 0 && receiverType.isInstance(child) && !tinted.contains(child)) {
                            addReceiver.invoke(dispatcher, child);
                            tinted.add(child);
                        }
                    }
                }
                Set<String> visibleLeft = new LinkedHashSet<>();
                for (int i = 0; i < left.getChildCount(); i++) {
                    View child = left.getChildAt(i);
                    if (child.isShown() && child.getWidth() > 0 && displayable.isInstance(child)
                        && Boolean.TRUE.equals(isIconVisible.invoke(child))
                        && getSlot.invoke(child) instanceof String slot && movedSlots.contains(slot)) {
                        visibleLeft.add(slot);
                    }
                }
                Set<View> keep = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                Set<View> containers = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                if (rightArea.get(root) instanceof View right && phoneRoot(right) == root) {
                    suppressDuplicates(right, visibleLeft, keep, containers);
                }
                if (rightIcons.get(root) instanceof View right && phoneRoot(right) == root) {
                    suppressDuplicates(right, visibleLeft, keep, containers);
                }
                for (View stale : List.copyOf(ignoredByUs.keySet())) {
                    if (!containers.contains(stale)) syncIgnored(stale, Set.of());
                }
                suppressed.entrySet().removeIf(item -> {
                    if (keep.contains(item.getKey())) return false;
                    if (item.getKey().getAlpha() == 0f) item.getKey().setAlpha(item.getValue());
                    return true;
                });
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(Entry.TAG, "signals left: renderer sync failed", error);
                rejected.add(root);
                close();
                main.post(() -> removeFrom(root));
            }
            return true;
        }

        private void suppressDuplicates(View view, Set<String> visibleLeft, Set<View> keep, Set<View> containers)
            throws ReflectiveOperationException {
            if (view == left || view.getVisibility() != View.VISIBLE) return;
            if (ignoredSlots.getDeclaringClass().isInstance(view) && containers.add(view)) syncIgnored(view, visibleLeft);
            String slot = displayable.isInstance(view) && getSlot.invoke(view) instanceof String name ? name : "";
            boolean separateBadge = movingSignals && singleTypeId != 0 && view.getId() == singleTypeId;
            if (Policy.suppressRightDuplicate(visibleLeft, slot, separateBadge)) {
                if (!keep.add(view)) return;
                if (view.getAlpha() != 0f) {
                    if (!suppressed.containsKey(view)) Log.i(Entry.TAG, "icons left: suppressed right "
                        + (separateBadge ? "mobile_type_single" : slot));
                    suppressed.put(view, view.getAlpha());
                    view.setAlpha(0f);
                }
                return;
            }
            if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
                suppressDuplicates(group.getChildAt(i), visibleLeft, keep, containers);
            }
        }

        @SuppressWarnings("unchecked")
        private void syncIgnored(View view, Set<String> desired) throws ReflectiveOperationException {
            List<String> nativeIgnored = (List<String>) ignoredSlots.get(view);
            Set<String> owned = ignoredByUs.computeIfAbsent(view, unused -> new LinkedHashSet<>());
            boolean changed = false;
            for (String slot : List.copyOf(owned)) if (!desired.contains(slot)) {
                changed |= nativeIgnored.remove(slot);
                owned.remove(slot);
            }
            for (String slot : desired) if (!nativeIgnored.contains(slot)) {
                nativeIgnored.add(slot);
                owned.add(slot);
                changed = true;
            }
            if (owned.isEmpty()) ignoredByUs.remove(view);
            if (changed) view.requestLayout();
        }

        private void clearIgnored() throws ReflectiveOperationException {
            for (View view : List.copyOf(ignoredByUs.keySet())) syncIgnored(view, Set.of());
        }

        private void clearTint() throws ReflectiveOperationException {
            if (dispatcher != null) for (View child : tinted) removeReceiver.invoke(dispatcher, child);
            tinted.clear();
        }

        private void restoreBadges() {
            suppressed.forEach((view, alpha) -> { if (view.getAlpha() == 0f) view.setAlpha(alpha); });
            suppressed.clear();
        }

        void close() {
            if (observer.isAlive()) observer.removeOnPreDrawListener(this);
            restoreBadges();
            try { clearIgnored(); }
            catch (ReflectiveOperationException | RuntimeException error) { Log.w(Entry.TAG, "icons left: right cleanup failed", error); }
            try { clearTint(); }
            catch (ReflectiveOperationException error) { Log.w(Entry.TAG, "signals left: tint cleanup failed", error); }
        }
    }

    private record Installed(ViewGroup group, Object manager, Object controller, Placement placement) {}
}
