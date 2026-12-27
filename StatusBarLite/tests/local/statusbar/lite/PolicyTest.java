package local.statusbar.lite;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PolicyTest {
    private static int cases;

    private static void check(boolean passed, String name) {
        if (!passed) throw new AssertionError(name);
        System.out.println("PASS " + name);
        cases++;
    }

    public static void main(String[] args) {
        String ui = Policy.SYSTEM_UI;
        check(Policy.supports(ui, ui, 37, 202602260), "known SystemUI build");
        check(Policy.supports(ui, ui, 37, 202602261), "same SDK build is eligible for per-feature probing");
        check(!Policy.supports(ui, ui, 37, 0), "invalid build denied");
        check(Policy.settings(Map.of(Policy.LEFT_ICONS, Set.of("vpn", "unknown"))).leftIcons().equals(Set.of("vpn")),
            "left icon preference independently filters unsupported slots");
        check(Policy.rightUnblock(Set.of("vpn", "bluetooth"), Set.of("vpn")).equals(Set.of("bluetooth")),
            "right force-show cannot duplicate a moved icon");
        check(Policy.suppressRightDuplicate(Set.of("wifi"), "wifi", false)
                && !Policy.suppressRightDuplicate(Set.of("mobile"), "wifi", false),
            "keep the native Wi-Fi copy until the left Wi-Fi is present");
        check(Policy.suppressRightDuplicate(Set.of("mobile"), "stacked_mobile", false)
                && Policy.suppressRightDuplicate(Set.of("stacked_mobile"), "mobile", false)
                && Policy.suppressRightDuplicate(Set.of("mobile"), "", true)
                && !Policy.suppressRightDuplicate(Set.of("wifi"), "", true),
            "mobile variants and isolated type badge only hide when left mobile exists");
        check(Policy.settings(Map.of(Policy.SIGNALS_LEFT, true)).signalsLeft()
                && Policy.settings(Map.of(Policy.SIGNALS_LEFT, true)).leftIcons().isEmpty(),
            "legacy signal opt-in survives upgrade without moving other icons");
        check(!Policy.supports(ui, ui + ":aux", 37, 202602260), "secondary process denied");
        check(!Policy.supports(ui, ui, 36, 202602260), "wrong Android SDK denied");
        check(Policy.height(33) == 34 && Policy.height(38) == 38 && Policy.height(99) == 46, "row height bounds");
        Set<String> selected = Policy.selected(Set.of("vpn", "bluetooth", "camera", "unsupported"));
        check(selected.equals(Set.of("vpn", "bluetooth")), "only supported opt-in slots accepted");
        List<String> nativeList = List.of("vpn", "nfc", "bluetooth", "vpn", "camera");
        check(Policy.unblock(nativeList, selected, true).equals(List.of("nfc", "camera")), "HOME clears selected slots only");
        check(nativeList.size() == 5, "host list is unmodified");
        check(Policy.unblock(nativeList, selected, false) == nativeList, "other surfaces retain input");
        check(Policy.unblock(nativeList, Set.of(), true) == nativeList, "default passthrough");
        List<String> alreadyVisible = List.of("nfc");
        check(Policy.unblock(alreadyVisible, selected, true) == alreadyVisible, "do not manufacture missing icons");
        List<?> unexpected = List.of("vpn", 7);
        check(Policy.unblock(unexpected, selected, true) == unexpected, "unknown data shape passes through");
        Policy.Config damaged = Policy.settings(Map.of(Policy.ICONS, "vpn", Policy.ROWS, true,
            Policy.HEIGHT, "40", Policy.SECONDS, true));
        check(damaged.rows() && damaged.seconds() && damaged.height() == 38 && damaged.icons().isEmpty(),
            "wrong preference types do not disable other features");
        Policy.Config mixed = Policy.settings(Map.of(Policy.ICONS, Set.of("vpn", 12), Policy.HEIGHT, 90));
        check(mixed.icons().equals(Set.of("vpn")) && mixed.height() == 46, "typed preference filtering and clamp");
        check(Policy.settings(Map.of()).equals(new Policy.Config(false, 38, false, Set.of())), "reset restores all defaults");
        check(!Policy.resizeWindow(false, true, true), "rejected home layout cannot enlarge window");
        check(!Policy.resizeWindow(true, false, true) && !Policy.resizeWindow(true, true, false),
            "secondary display and landscape keep native height");
        check(Policy.resizeWindow(true, true, true), "active primary portrait layout enlarges window");
        var weighted = new Policy.RowWidth(0, 1f);
        var wrap = new Policy.RowWidth(-2, 0f);
        var fixed = new Policy.RowWidth(420, 0f);
        check(Policy.restoredRowWidth(weighted, weighted, wrap).equals(wrap),
            "leaving dual rows restores the latest native WRAP_CONTENT instead of stale zero width");
        check(Policy.restoredRowWidth(wrap, wrap, weighted).equals(weighted),
            "zero width with a native weight remains valid after restoring the row");
        check(Policy.restoredRowWidth(fixed, weighted, weighted).equals(fixed),
            "unchanged wrapper constraint does not override independently updated original params");
        check(Policy.restoredRowWidth(fixed, weighted, null).equals(fixed),
            "detached or replaced wrappers cannot overwrite native layout");
        Object left = new Object(), right = new Object();
        check(Policy.notificationParent(left, left, right) && Policy.notificationParent(right, left, right),
            "both native parents accepted without assuming LinearLayout");
        check(!Policy.notificationParent(new Object(), left, right) && !Policy.notificationParent(null, left, right),
            "unrelated or detached notification parents rejected");
        check(Policy.nextSecondDelay(124999) == 1 && Policy.nextSecondDelay(125000) == 1000,
            "tick aligns with second boundary");
        check(Policy.suffix(59999, '0').equals(":59") && Policy.suffix(60000, '0').equals(":00"),
            "minute rollover and leading zero");
        check(Policy.suffix(-1, '\u0660').equals(":\u0665\u0669"), "localized digits and negative epoch");
        check(Policy.secondRowSpeed(true, false, " 1.20 ", " KB/s ").equals("1.20\u00A0KB/s"),
            "second-row speed keeps native precision and unit");
        check(Policy.secondRowSpeed(false, false, "0", "KB/s").isEmpty()
            && Policy.secondRowSpeed(true, true, "0", "KB/s").isEmpty(), "native hiding still applies to speed");
        check(Policy.secondRowSpeed(true, false, "", "KB/s").isEmpty()
            && Policy.secondRowSpeed(true, false, "1", null).isEmpty(), "missing native values do not invent a speed");
        check(Policy.settings(Map.of(Policy.SPEED_ROW, true)).speedSecondRow()
            && !Policy.settings(Map.of()).speedSecondRow(), "speed placement is opt-in");
        System.out.println("Verified " + cases + " policy scenarios.");
    }
}
