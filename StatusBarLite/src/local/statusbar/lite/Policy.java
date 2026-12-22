// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Policy {
    static final String SYSTEM_UI = "com.android.systemui";
    static final String PREFS = "statusbar_lite";
    static final String ROWS = "rows";
    static final String HEIGHT = "height";
    static final String SECONDS = "seconds";
    static final String SPEED_ROW = "speed_second_row";
    static final String SIGNALS_LEFT = "signals_left";
    static final String ICONS = "force_icons";
    static final long HOST_VERSION = 202602260L;
    static final String[][] OPTIONS = {
        {"vpn", "VPN"}, {"bluetooth", "蓝牙"}, {"bluetooth_handsfree_battery", "蓝牙电量"},
        {"wireless_headset", "无线耳机"}, {"headset", "有线耳机"}, {"nfc", "NFC"},
        {"alarm_clock", "闹钟"}, {"zen", "勿扰"}, {"volume", "静音 / 振动"},
        {"hotspot", "热点"}, {"cast", "投屏"}, {"ethernet", "以太网"},
        {"airplane", "飞行模式"}, {"managed_profile", "工作资料"},
        {"wifi", "Wi-Fi"}, {"mobile", "移动信号"}
    };

    private Policy() {}

    static boolean supports(String pkg, String process, int sdk, long version) {
        return SYSTEM_UI.equals(pkg) && SYSTEM_UI.equals(process) && sdk == 37 && version == HOST_VERSION;
    }

    static int height(int value) { return Math.max(34, Math.min(46, value)); }

    static Set<String> selected(Set<?> raw) {
        Set<String> valid = new LinkedHashSet<>();
        if (raw != null) for (String[] pair : OPTIONS) if (raw.contains(pair[0])) valid.add(pair[0]);
        return Collections.unmodifiableSet(valid);
    }

    record Config(boolean rows, int height, boolean seconds, Set<String> icons, boolean speedSecondRow,
                  boolean signalsLeft) {
        Config(boolean rows, int height, boolean seconds, Set<String> icons, boolean speedSecondRow) {
            this(rows, height, seconds, icons, speedSecondRow, false);
        }
        Config(boolean rows, int height, boolean seconds, Set<String> icons) {
            this(rows, height, seconds, icons, false, false);
        }
        Config {
            height = Policy.height(height);
            icons = selected(icons);
        }
    }

    static Config settings(Map<String, ?> values) {
        return new Config(Boolean.TRUE.equals(values.get(ROWS)),
            values.get(HEIGHT) instanceof Integer value ? value : 38,
            Boolean.TRUE.equals(values.get(SECONDS)),
            values.get(ICONS) instanceof Set<?> slots ? selected(slots) : Set.of(),
            Boolean.TRUE.equals(values.get(SPEED_ROW)),
            Boolean.TRUE.equals(values.get(SIGNALS_LEFT)));
    }

    static String secondRowSpeed(boolean hostVisible, boolean hostBlocked, CharSequence number, CharSequence unit) {
        if (!hostVisible || hostBlocked || number == null || unit == null) return "";
        String value = number.toString().strip();
        String suffix = unit.toString().strip();
        return value.isEmpty() || suffix.isEmpty() ? "" : value + '\u00A0' + suffix;
    }

    static boolean resizeWindow(boolean activeHome, boolean primary, boolean portrait) {
        return activeHome && primary && portrait;
    }

    static boolean notificationParent(Object candidate, Object left, Object right) {
        return candidate != null && (candidate == left || candidate == right);
    }

    static long nextSecondDelay(long wallMillis) { return 1000 - Math.floorMod(wallMillis, 1000); }

    static String suffix(long wallMillis, char zero) {
        int second = (int) Math.floorMod(Math.floorDiv(wallMillis, 1000), 60);
        return new String(new char[]{':', (char) (zero + second / 10), (char) (zero + second % 10)});
    }

    // Preserve native order, type, and list identity when no change is needed.
    // This works only on the display's block list. It does not create slots or alter connection state.
    static List<?> unblock(List<?> nativeList, Set<String> slots, boolean home) {
        if (nativeList == null || !home || slots.isEmpty()) return nativeList;
        for (Object value : nativeList) if (!(value instanceof String)) return nativeList;
        List<String> copy = null;
        for (int i = 0; i < nativeList.size(); i++) {
            String slot = (String) nativeList.get(i);
            if (slots.contains(slot)) {
                if (copy == null) {
                    copy = new ArrayList<>();
                    for (int j = 0; j < i; j++) copy.add((String) nativeList.get(j));
                }
            } else if (copy != null) copy.add(slot);
        }
        return copy == null ? nativeList : copy;
    }
}
