// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.LinkedHashSet;
import java.util.Set;

/** Compact, native settings screen for the SystemUI hooks. */
public final class SettingsActivity extends Activity implements SettingsApplication.Observer {
    private static final java.util.concurrent.atomic.AtomicBoolean RESTART_PENDING =
        new java.util.concurrent.atomic.AtomicBoolean();
    private int INK, MUTED, ACCENT, SURFACE, PAGE, BORDER;
    private SettingsApplication bridge;
    private LinearLayout content;
    private ScrollView scroll;
    private Button save, reset;
    private TextView status;
    private TextView heightValue;
    private CheckBox rows, seconds, speed, signalsLeft, darkMode;
    private SeekBar height;
    private final java.util.Map<String, CheckBox> icons = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, CheckBox> leftIcons = new java.util.LinkedHashMap<>();
    private boolean dirty, rendering;
    private long shownWrite;
    private boolean dark;
    private long seenNotice;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        dark = getPreferences(MODE_PRIVATE).getBoolean("dark_mode",
            (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
        applyPalette();
        bridge = (SettingsApplication) getApplication();
        shownWrite = bridge.confirmedWrite();
        seenNotice = bridge.noticeId();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAGE);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(PAGE);
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout footer = buildSaveBar();
        page.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(page);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                | android.view.WindowInsets.Type.displayCutout());
            content.setPadding(dp(18) + safe.left, dp(14) + safe.top, dp(18) + safe.right, dp(12));
            footer.setPadding(dp(18) + safe.left, dp(8), dp(18) + safe.right, dp(10) + safe.bottom);
            return insets;
        });
        page.requestApplyInsets();
        build();
        if (state != null) {
            restoreDraft(state);
            scroll.post(() -> scroll.scrollTo(0, state.getInt("scroll_y")));
        }
        bridge.observe(this);
    }

    private LinearLayout buildSaveBar() {
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(SURFACE);
        footer.setPadding(dp(18), dp(8), dp(18), dp(10));
        footer.setElevation(dp(3));
        int fill = dark ? ACCENT : Color.rgb(177, 63, 42);
        int foreground = dark ? PAGE : Color.WHITE;
        save = restartDialogButton("保存设置", foreground, fill, Color.TRANSPARENT);
        var states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(PAGE, 14, BORDER));
        states.addState(new int[0], save.getBackground());
        save.setBackground(states);
        save.setTextColor(new android.content.res.ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]}, new int[]{MUTED, foreground}));
        save.setOnClickListener(view -> bridge.save(draft(), false));
        footer.addView(save, new LinearLayout.LayoutParams(-1, -2));
        return footer;
    }

    private void build() {
        LinearLayout hero = card();
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(getResources().getIdentifier("ic_launcher", "mipmap", getPackageName()));
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setBackground(shape(Color.WHITE, 18, Color.TRANSPARENT));
        icon.setClipToOutline(true);
        hero.addView(icon, new LinearLayout.LayoutParams(dp(58), dp(58)));
        LinearLayout title = new LinearLayout(this);
        title.setOrientation(LinearLayout.VERTICAL);
        title.setPadding(dp(14), 0, 0, 0);
        title.addView(text("状态栏 Lite", 21, INK, true));
        title.addView(text("双排 · 显秒 · 图标与网速布局", 12, MUTED, false));
        hero.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button restart = new Button(this);
        restart.setText("重启 SystemUI");
        restart.setTextSize(12);
        restart.setTextColor(Color.WHITE);
        restart.setAllCaps(false);
        restart.setPadding(dp(10), 0, dp(10), 0);
        restart.setBackground(shape(ACCENT, 16, ACCENT));
        restart.setOnClickListener(view -> confirmSystemUiRestart());
        LinearLayout.LayoutParams restartParams = new LinearLayout.LayoutParams(-2, dp(42));
        restartParams.leftMargin = dp(8);
        hero.addView(restart, restartParams);
        content.addView(hero, spaced());

        LinearLayout stateCard = card();
        stateCard.setOrientation(LinearLayout.VERTICAL);
        stateCard.addView(text("运行状态", 14, INK, true));
        status = text("正在读取 LSPosed 状态…", 13, MUTED, false);
        status.setPadding(0, dp(7), 0, 0);
        stateCard.addView(status);
        content.addView(stateCard, spaced());

        LinearLayout layout = section("布局与网速");
        rows = toggle(layout, "双排状态栏", "为主状态栏增加第二排布局");
        watch(rows);
        LinearLayout heightLine = new LinearLayout(this);
        heightLine.setGravity(Gravity.CENTER_VERTICAL);
        heightLine.setMinimumHeight(dp(48));
        heightLine.setPadding(dp(4), dp(6), dp(4), dp(6));
        heightLine.addView(text("状态栏高度", 14, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        heightValue = text("38 dp", 13, ACCENT, true);
        heightLine.addView(heightValue);
        layout.addView(heightLine);
        height = new SeekBar(this);
        height.setMax(12);
        height.setProgress(4);
        height.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        height.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        height.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                heightValue.setText((34 + value) + " dp");
                if (user) draftChanged();
            }
        });
        layout.addView(height);
        signalsLeft = toggle(layout, "Wi-Fi 与移动信号移至左侧", "将连接图标放到时钟旁，为右侧状态图标留出空间");
        watch(signalsLeft);
        speed = toggle(layout, "网速移至第二排", "在右侧第二排显示系统原生实时网速");
        watch(speed);
        content.addView(layout, spaced());
        LinearLayout positions = section("状态栏图标移至左侧");
        for (String[] option : Policy.LEFT_OPTIONS) {
            CheckBox check = toggle(positions, option[1], "在解锁状态下显示在时钟旁");
            watch(check);
            leftIcons.put(option[0], check);
        }
        content.addView(positions, spaced());

        LinearLayout appearance = section("外观");
        darkMode = toggle(appearance, "深色模式", "模块设置界面使用深色配色");
        darkMode.setChecked(dark);
        darkMode.setOnCheckedChangeListener((button, checked) -> {
            if (dark != checked) {
                dark = checked;
                getPreferences(MODE_PRIVATE).edit().putBoolean("dark_mode", dark).apply();
                recreate();
            }
        });
        content.addView(appearance, spaced());

        LinearLayout clock = section("时钟");
        seconds = toggle(clock, "显示时钟秒数", "秒数随系统时钟更新");
        watch(seconds);
        content.addView(clock, spaced());

        LinearLayout system = section("状态栏图标");
        TextView explanation = text("解除选中图标的显示限制；是否出现仍由系统状态决定。", 12, MUTED, false);
        explanation.setPadding(0, 0, 0, dp(4));
        system.addView(explanation);
        for (String[] option : Policy.OPTIONS) {
            CheckBox check = toggle(system, option[1], null);
            watch(check);
            icons.put(option[0], check);
        }
        content.addView(system, spaced());

        reset = restartDialogButton("恢复默认", INK, SURFACE, MUTED);
        reset.setOnClickListener(view -> bridge.save(new Policy.Config(false, 38, false, Set.of(), false), true));
        content.addView(reset, spaced());
    }

    private void confirmSystemUiRestart() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(22), dp(22), dp(18));
        panel.setBackground(shape(SURFACE, 24, BORDER));
        TextView title = text("重启 SystemUI？", 20, INK, true);
        title.setAccessibilityHeading(true);
        panel.addView(title);
        int warning = dark ? Color.rgb(255, 170, 122) : Color.rgb(152, 58, 30);
        TextView rootNotice = text("需要 root 权限，请在授权弹窗中手动允许", 13, warning, true);
        LinearLayout.LayoutParams noticeParams = new LinearLayout.LayoutParams(-1, -2);
        noticeParams.topMargin = dp(8);
        panel.addView(rootNotice, noticeParams);
        TextView message = text("状态栏和导航栏会短暂消失，系统界面随后自动恢复。", 14, MUTED, false);
        message.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(-1, -2);
        messageParams.topMargin = dp(8);
        panel.addView(message, messageParams);
        LinearLayout actions = new LinearLayout(this);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-1, -2);
        actionParams.topMargin = dp(22);
        panel.addView(actions, actionParams);
        int cancelBorder = dark ? Color.rgb(119, 128, 148) : Color.rgb(112, 121, 139);
        Button cancel = restartDialogButton("取消", INK, PAGE, cancelBorder);
        Button confirm = restartDialogButton("重启", dark ? PAGE : Color.WHITE,
            dark ? ACCENT : Color.rgb(177, 63, 42), Color.TRANSPARENT);
        actions.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams confirmParams = new LinearLayout.LayoutParams(0, -2, 1f);
        confirmParams.setMarginStart(dp(10));
        actions.addView(confirm, confirmParams);
        AlertDialog confirmation = new AlertDialog.Builder(this)
            .setView(panel)
            .create();
        cancel.setOnClickListener(view -> confirmation.dismiss());
        confirm.setOnClickListener(view -> {
            confirmation.dismiss();
            restartSystemUi();
        });
        confirmation.setOnShowListener(ignored -> {
            if (confirmation.getWindow() != null) {
                confirmation.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                confirmation.getWindow().setDimAmount(0.52f);
            }
        });
        confirmation.show();
    }

    private Button restartDialogButton(String label, int foreground, int background, int border) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTextColor(foreground);
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(48, Color.red(foreground),
                Color.green(foreground), Color.blue(foreground))),
            shape(background, 14, border), null));
        return button;
    }

    private void restartSystemUi() {
        if (!RESTART_PENDING.compareAndSet(false, true)) {
            Toast.makeText(this, "正在等待上一次重启请求", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在请求 root 重启 SystemUI…", Toast.LENGTH_SHORT).show();
        Thread worker = new Thread(() -> {
            String notice = "重启失败：请检查 root 授权";
            Process process = null;
            try {
                process = new ProcessBuilder("su", "-c", "killall com.android.systemui")
                    .redirectErrorStream(true).redirectOutput(new java.io.File("/dev/null")).start();
                if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    notice = "等待 root 响应超时，请确认授权后重试";
                } else if (process.exitValue() == 0) {
                    notice = "SystemUI 重启命令已执行";
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException | RuntimeException ignored) {
                // Report the failure without blocking the settings screen.
            } finally {
                try { if (process != null && process.isAlive()) process.destroyForcibly(); }
                finally { RESTART_PENDING.set(false); }
            }
            String result = notice;
            runOnUiThread(() -> Toast.makeText(getApplicationContext(), result, Toast.LENGTH_LONG).show());
        }, "StatusBarLite-SystemUI-restart");
        worker.start();
    }

    private LinearLayout section(String heading) {
        LinearLayout box = card();
        box.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(heading, 16, INK, true);
        title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
        titleParams.bottomMargin = dp(8);
        box.addView(title, titleParams);
        return box;
    }
    private void applyPalette() {
        PAGE = dark ? Color.rgb(18, 20, 25) : Color.rgb(247, 247, 249);
        SURFACE = dark ? Color.rgb(31, 34, 42) : Color.WHITE;
        INK = dark ? Color.rgb(239, 241, 245) : Color.rgb(34, 38, 47);
        MUTED = dark ? Color.rgb(165, 171, 183) : Color.rgb(112, 119, 132);
        ACCENT = dark ? Color.rgb(255, 133, 103) : Color.rgb(226, 91, 63);
        BORDER = dark ? Color.rgb(57, 61, 72) : Color.rgb(235, 236, 239);
        getWindow().setStatusBarColor(PAGE);
        getWindow().setNavigationBarColor(PAGE);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 :
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }
    private CheckBox toggle(LinearLayout parent, String label, String hint) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(dp(4), dp(6), dp(4), dp(6));
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setFocusable(false);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(label, 14, INK, true));
        if (hint != null) {
            LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-1, -2);
            hintParams.topMargin = dp(4);
            words.addView(text(hint, 12, MUTED, false), hintParams);
        }
        words.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        CheckBox check = new CheckBox(this);
        check.setContentDescription(hint == null ? label : label + "，" + hint);
        check.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        row.addView(check);
        parent.addView(row);
        row.setOnClickListener(view -> { if (check.isEnabled()) check.performClick(); });
        row.setFocusable(false);
        return check;
    }
    private void watch(CheckBox check) {
        check.setOnCheckedChangeListener((button, checked) -> draftChanged());
    }
    private void draftChanged() {
        if (rendering) return;
        dirty = !draft().equals(bridge.confirmed());
        updateActions();
    }
    private void updateActions() {
        boolean busy = bridge.busy();
        boolean ready = bridge.connected() && !busy;
        save.setText(busy ? "保存中…" : !bridge.connected() ? "等待框架连接" : "保存设置");
        save.setEnabled(ready && dirty);
        reset.setEnabled(ready);
        rows.setEnabled(!busy);
        seconds.setEnabled(!busy);
        signalsLeft.setEnabled(!busy);
        height.setEnabled(!busy);
        speed.setEnabled(!busy && rows.isChecked());
        darkMode.setEnabled(!busy);
        icons.values().forEach(check -> check.setEnabled(!busy));
        leftIcons.values().forEach(check -> check.setEnabled(!busy));
    }
    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        box.setBackground(shape(SURFACE, 20, BORDER));
        return box;
    }
    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) d.setStroke(dp(1), stroke);
        return d;
    }
    private LinearLayout.LayoutParams spaced() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.bottomMargin = dp(12); return p; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return v;
    }
    private Policy.Config draft() {
        Set<String> selected = new LinkedHashSet<>();
        Set<String> left = new LinkedHashSet<>();
        for (var entry : icons.entrySet()) if (entry.getValue().isChecked()) selected.add(entry.getKey());
        for (var entry : leftIcons.entrySet()) if (entry.getValue().isChecked()) left.add(entry.getKey());
        return new Policy.Config(rows.isChecked(), 34 + height.getProgress(), seconds.isChecked(), selected,
            speed.isChecked(), signalsLeft.isChecked(), left);
    }
    private void render(Policy.Config value) {
        rendering = true;
        rows.setChecked(value.rows()); seconds.setChecked(value.seconds()); speed.setChecked(value.speedSecondRow());
        signalsLeft.setChecked(value.signalsLeft());
        for (var entry : leftIcons.entrySet()) entry.getValue().setChecked(value.leftIcons().contains(entry.getKey()));
        speed.setEnabled(value.rows()); height.setProgress(value.height() - 34);
        for (var entry : icons.entrySet()) entry.getValue().setChecked(value.icons().contains(entry.getKey()));
        rendering = false;
    }
    private void restoreDraft(Bundle b) {
        if (!b.getBoolean("dirty")
            || !bridge.canRestoreDraft(b.getString("draft_session"), b.getLong("draft_revision"))) return;
        render(new Policy.Config(b.getBoolean("rows"), b.getInt("height", 38), b.getBoolean("seconds"),
            b.getStringArrayList("icons") == null ? Set.of() : new LinkedHashSet<>(b.getStringArrayList("icons")),
            b.getBoolean("speed"), b.getBoolean("signals_left"), readLeftDraft(b)));
        dirty = true;
    }
    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putBoolean("dirty", dirty);
        out.putString("draft_session", bridge.draftSession());
        out.putLong("draft_revision", shownWrite);
        out.putInt("scroll_y", scroll.getScrollY());
        Policy.Config c = draft(); out.putBoolean("rows", c.rows()); out.putInt("height", c.height());
        out.putBoolean("seconds", c.seconds()); out.putBoolean("speed", c.speedSecondRow());
        out.putBoolean("signals_left", c.signalsLeft());
        out.putStringArrayList(Policy.LEFT_ICONS, new java.util.ArrayList<>(c.leftIcons()));
        out.putStringArrayList("icons", new java.util.ArrayList<>(c.icons()));
    }
    private static Set<String> readLeftDraft(Bundle state) {
        var values = state.getStringArrayList(Policy.LEFT_ICONS);
        return values == null ? Set.of() : new LinkedHashSet<>(values);
    }
    @Override protected void onDestroy() { bridge.forget(this); super.onDestroy(); }
    @Override public void changed() {
        status.setText(bridge.message());
        if (bridge.noticeId() != seenNotice) {
            seenNotice = bridge.noticeId();
            Toast.makeText(this, bridge.writeNotice(), Toast.LENGTH_SHORT).show();
        }
        if (!bridge.busy() && (!dirty || bridge.confirmedWrite() != shownWrite)) {
            render(bridge.confirmed()); dirty = false; shownWrite = bridge.confirmedWrite();
        }
        if (dirty && draft().equals(bridge.confirmed())) dirty = false;
        updateActions();
    }
}
