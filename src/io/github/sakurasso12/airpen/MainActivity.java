package io.github.sakurasso12.airpen;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Головний екран без XML-розміток: картки "Налаштування" (чекліст), "Як керувати",
 * "Жести Samsung", "Параметри", "Калібрування", "Діагностика".
 */
public class MainActivity extends Activity {
    // Палітра
    static final int BG = 0xFF0F1115, CARD = 0xFF1A1D24, CARD2 = 0xFF232731, TEXT = 0xFFE8ECF3,
            MUTED = 0xFF9AA3B2, BLUE = 0xFF5CB2FF, PINK = 0xFFFF79B8, GREEN = 0xFF6EE7A8, AMBER = 0xFFFFB86B;

    private TextView btStatus, svcStatus, penStatus, modeNow, calibPrompt, log, diagToggle;
    private Button btBtn, svcBtn, penBtn, calibBtn;
    private TextView restrictedHint;
    private LinearLayout diagBody;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Hub.load(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setClipToPadding(true);
        scroll.addView(root);
        // Android 15+ малює під системні панелі — відсуваємо вміст
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            // відступ на самому ScrollView + clipToPadding: вміст не заїжджає під рядок статусу
            v.setPadding(0, bars.top, 0, bars.bottom);
            root.setPadding(dp(16), dp(16), dp(16), dp(24));
            return WindowInsets.CONSUMED;
        });

        // ---- Заголовок ----
        TextView title = text(getString(R.string.app_name), 30, TEXT, true);
        root.addView(title);
        TextView tag = text(getString(R.string.tagline), 15, MUTED, false);
        tag.setPadding(0, dp(2), 0, dp(16));
        root.addView(tag);

        // ---- Налаштування (чекліст) ----
        LinearLayout setup = card(root, getString(R.string.setup_title));
        btStatus = new TextView(this);
        btBtn = smallButton(getString(R.string.btn_allow), v ->
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1));
        step(setup, "1", getString(R.string.step_bt), getString(R.string.step_bt_hint), btStatus, btBtn);

        svcStatus = new TextView(this);
        svcBtn = smallButton(getString(R.string.btn_open), v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        step(setup, "2", getString(R.string.step_service), getString(R.string.step_service_hint), svcStatus, svcBtn);
        restrictedHint = text(getString(R.string.step_service_restricted), 13, AMBER, false);
        restrictedHint.setPadding(dp(40), 0, 0, dp(8));
        setup.addView(restrictedHint);

        penStatus = new TextView(this);
        penBtn = smallButton(getString(R.string.btn_reconnect), v -> {
            if (PenService.instance != null) PenService.instance.connectPen();
        });
        step(setup, "3", getString(R.string.step_pen), "", penStatus, penBtn);

        // ---- Як керувати ----
        LinearLayout how = card(root, getString(R.string.howto_title));
        modeNow = text("", 14, BLUE, true);
        modeNow.setPadding(0, 0, 0, dp(8));
        how.addView(modeNow);
        gesture(how, "👆", getString(R.string.g_tap), getString(R.string.g_tap_d));
        gesture(how, "🖊️", getString(R.string.g_move), getString(R.string.g_move_d));
        gesture(how, "⏸️", getString(R.string.g_mode), getString(R.string.g_mode_d));
        gesture(how, "💨", getString(R.string.g_swipe), getString(R.string.g_swipe_d));
        gesture(how, "📥", getString(R.string.g_slot), getString(R.string.g_slot_d));

        // ---- Жести Samsung ----
        LinearLayout air = card(root, getString(R.string.airact_title));
        air.addView(text(getString(R.string.airact_body), 14, MUTED, false));
        air.addView(wideButton(getString(R.string.btn_spen_settings), false, v -> {
            try {
                startActivity(new Intent("com.samsung.android.service.aircommand.action.SPEN_SETTINGS"));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        }));

        // ---- Параметри ----
        LinearLayout set = card(root, getString(R.string.settings_title));
        slider(set, getString(R.string.s_speed), 1, 30, Math.round(Hub.gain * 10), v -> Hub.gain = v / 10f);
        slider(set, getString(R.string.s_smooth), 5, 80, Math.round((1 - Hub.smooth) * 100), v -> Hub.smooth = 1 - v / 100f);
        slider(set, getString(R.string.s_accel), 0, 30, Math.round(Hub.accel * 10), v -> Hub.accel = v / 10f);
        toggle(set, getString(R.string.t_vertical), Hub.verticalOnly, v -> Hub.verticalOnly = v);
        toggle(set, getString(R.string.t_tap), Hub.tapOnClick, v -> Hub.tapOnClick = v);
        toggle(set, getString(R.string.t_invx), Hub.invertX, v -> Hub.invertX = v);
        toggle(set, getString(R.string.t_invy), Hub.invertY, v -> Hub.invertY = v);

        // ---- Калібрування ----
        LinearLayout cal = card(root, getString(R.string.calib_title));
        cal.addView(text(getString(R.string.calib_body), 14, MUTED, false));
        calibPrompt = text("", 18, PINK, true);
        calibPrompt.setGravity(Gravity.CENTER);
        calibPrompt.setPadding(0, dp(12), 0, dp(4));
        cal.addView(calibPrompt);
        calibBtn = wideButton(getString(R.string.btn_calib), true, v -> {
            if (Hub.calibStep >= 0) Hub.calibStep = -1;       // скасувати
            else { Hub.calibJustFinished = false; Hub.calibStep = 0; }
            refresh();
        });
        cal.addView(calibBtn);

        // ---- Діагностика (згорнута) ----
        LinearLayout diag = card(root, null);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView dTitle = text(getString(R.string.diag_title), 17, TEXT, true);
        head.addView(dTitle, new LinearLayout.LayoutParams(0, -2, 1));
        diagToggle = text(getString(R.string.diag_show), 14, BLUE, true);
        head.addView(diagToggle);
        diag.addView(head);
        diagBody = new LinearLayout(this);
        diagBody.setOrientation(LinearLayout.VERTICAL);
        diagBody.setVisibility(View.GONE);
        diag.addView(diagBody);
        head.setOnClickListener(v -> {
            boolean show = diagBody.getVisibility() != View.VISIBLE;
            diagBody.setVisibility(show ? View.VISIBLE : View.GONE);
            diagToggle.setText(show ? R.string.diag_hide : R.string.diag_show);
        });
        toggle(diagBody, getString(R.string.t_cccd), Hub.writeCccd, v -> Hub.writeCccd = v);
        toggle(diagBody, getString(R.string.t_raw), Hub.rawSensor, v -> Hub.rawSensor = v);
        log = text("", 10, MUTED, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        log.setPadding(dp(8), dp(8), dp(8), dp(8));
        log.setBackground(round(CARD2, 10));
        diagBody.addView(log);

        // ---- Підвал ----
        TextView foot = text(getString(R.string.footer), 12, MUTED, false);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(dp(8), dp(8), dp(8), 0);
        root.addView(foot);

        setContentView(scroll);
        Hub.onLog = () -> log.setText(Hub.text());
        Hub.onState = this::refresh;
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        log.setText(Hub.text());
    }

    @Override
    protected void onPause() {
        super.onPause();
        Hub.save(this);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        refresh();
        if (PenService.instance != null) PenService.instance.connectPen();
    }

    /** Оновити всі статуси на екрані. */
    private void refresh() {
        boolean bt = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        boolean svc = PenService.instance != null;
        status(btStatus, bt, null);
        btBtn.setVisibility(bt ? View.GONE : View.VISIBLE);
        status(svcStatus, svc, null);
        svcBtn.setVisibility(svc ? View.GONE : View.VISIBLE);
        restrictedHint.setVisibility(svc ? View.GONE : View.VISIBLE);

        int ps = svc ? Hub.penState : Hub.PEN_OFF;
        String penText;
        int penColor;
        switch (ps) {
            case Hub.PEN_CONNECTED: penText = getString(R.string.pen_connected); penColor = GREEN; break;
            case Hub.PEN_CONNECTING: penText = getString(R.string.pen_connecting); penColor = AMBER; break;
            case Hub.PEN_IN_SLOT: penText = getString(R.string.pen_in_slot); penColor = MUTED; break;
            case Hub.PEN_NOT_FOUND: penText = getString(R.string.pen_not_found); penColor = AMBER; break;
            default: penText = getString(R.string.pen_off); penColor = MUTED;
        }
        penStatus.setText(penText);
        penStatus.setTextColor(penColor);
        penBtn.setVisibility(svc && bt && (ps == Hub.PEN_NOT_FOUND || ps == Hub.PEN_OFF) ? View.VISIBLE : View.GONE);

        modeNow.setText(Hub.scrollMode ? R.string.mode_now_scroll : R.string.mode_now_cursor);
        modeNow.setTextColor(Hub.scrollMode ? PINK : BLUE);

        if (Hub.calibStep >= 0) {
            int[] dirs = {R.string.dir_up, R.string.dir_down, R.string.dir_left, R.string.dir_right};
            calibPrompt.setText(getString(R.string.calib_prompt, Hub.calibStep + 1, Hub.CALIB_STEPS,
                    getString(dirs[Hub.calibStep / 3])));
            calibPrompt.setVisibility(View.VISIBLE);
            calibBtn.setText(R.string.btn_cancel);
        } else {
            calibPrompt.setText(Hub.calibJustFinished ? getString(R.string.calib_done) : "");
            calibPrompt.setVisibility(Hub.calibJustFinished ? View.VISIBLE : View.GONE);
            calibBtn.setText(R.string.btn_calib);
        }
    }

    private void status(TextView t, boolean ok, String custom) {
        t.setText(custom != null ? custom : ok ? "✓" : "✗");
        t.setTextColor(ok ? GREEN : AMBER);
    }

    // ================= Будівельні блоки інтерфейсу =================

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    /** Картка з необов'язковим заголовком; повертає контейнер для вмісту. */
    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(c, lp);
        if (title != null) {
            TextView t = text(title, 17, TEXT, true);
            t.setPadding(0, 0, 0, dp(10));
            c.addView(t);
        }
        return c;
    }

    /** Рядок чекліста: кружечок з номером, назва + підказка, статус, кнопка. */
    private void step(LinearLayout parent, String num, String name, String hint, TextView status, Button btn) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView n = text(num, 14, BG, true);
        n.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(BLUE);
        n.setBackground(circle);
        row.addView(n, new LinearLayout.LayoutParams(dp(26), dp(26)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, dp(8), 0);
        col.addView(text(name, 15, TEXT, true));
        if (!TextUtils.isEmpty(hint)) col.addView(text(hint, 13, MUTED, false));
        col.addView(status);
        status.setTextSize(14);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(btn);
        parent.addView(row);
    }

    private void gesture(LinearLayout parent, String icon, String what, String result) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(6), 0, dp(6));
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView i = text(icon, 20, TEXT, false);
        i.setGravity(Gravity.CENTER);
        i.setBackground(round(CARD2, 12));
        row.addView(i, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, 0, 0);
        col.addView(text(what, 15, TEXT, true));
        col.addView(text(result, 13, MUTED, false));
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row);
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(BG);
        b.setTextSize(14);
        b.setBackground(round(BLUE, 18));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setOnClickListener(l);
        return b;
    }

    private Button wideButton(String label, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? BG : TEXT);
        b.setBackground(round(primary ? PINK : CARD2, 16));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    interface BoolSetter { void set(boolean v); }
    interface IntSetter { void set(int v); }

    private void toggle(LinearLayout parent, String label, boolean init, BoolSetter s) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(TEXT);
        sw.setTextSize(15);
        sw.setChecked(init);
        sw.setPadding(0, dp(10), 0, dp(10));
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{BLUE, 0xFF8A92A0}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0x805CB2FF, 0xFF3A3F4B}));
        sw.setOnCheckedChangeListener((v, on) -> { s.set(on); Hub.save(this); });
        parent.addView(sw);
    }

    private void slider(LinearLayout parent, String name, int min, int max, int init, IntSetter s) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(6), 0, 0);
        TextView label = text(name, 15, TEXT, false);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = text(String.valueOf(init), 14, BLUE, true);
        row.addView(value);
        parent.addView(row);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(init);
        bar.setProgressTintList(ColorStateList.valueOf(BLUE));
        bar.setThumbTintList(ColorStateList.valueOf(BLUE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.GRAY));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean u) { value.setText(String.valueOf(p)); s.set(p); }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) { Hub.save(MainActivity.this); }
        });
        parent.addView(bar);
    }
}
