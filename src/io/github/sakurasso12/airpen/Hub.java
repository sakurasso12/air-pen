package io.github.sakurasso12.airpen;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;

/** Спільний стан між екраном (MainActivity) і службою (PenService): налаштування, стан пера, лог. */
public final class Hub {
    public static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    public static Runnable onLog;    // екран перемальовує лог
    public static Runnable onState;  // екран оновлює статус (перо, служба, калібрування)

    // ---- Налаштування (зберігаються в SharedPreferences) ----
    public static volatile float gain = 0.6f;          // швидкість курсора
    public static volatile float smooth = 0.35f;       // частка шляху за кадр: менше = плавніше
    public static volatile float accel = 0.8f;         // прискорення
    public static volatile boolean invertX = false;
    public static volatile boolean invertY = false;
    public static volatile boolean tapOnClick = true;
    public static volatile boolean verticalOnly = false;
    public static volatile float swipeLen = 0.4f;      // довжина свайпу — частка екрана

    // ---- Діагностика / експерименти (не зберігаються) ----
    public static volatile boolean writeCccd = false;
    public static volatile boolean rawSensor = false;

    // ---- Стан пера (пише служба, читає екран) ----
    public static final int PEN_OFF = 0, PEN_CONNECTING = 1, PEN_CONNECTED = 2, PEN_IN_SLOT = 3, PEN_NOT_FOUND = 4;
    public static volatile int penState = PEN_OFF;
    public static volatile boolean scrollMode = false;

    // ---- Калібрування: -1 = вимкнено, інакше крок 0..11 (по 3 махання ↑ ↓ ← →) ----
    public static final int CALIB_STEPS = 12;
    public static volatile int calibStep = -1;
    public static volatile boolean calibJustFinished = false;

    public static void setPenState(int s) { penState = s; notifyState(); }

    public static void notifyState() {
        MAIN.post(() -> { if (onState != null) onState.run(); });
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("airpen", Context.MODE_PRIVATE);
    }

    public static void load(Context c) {
        SharedPreferences p = prefs(c);
        gain = p.getFloat("gain", gain);
        smooth = p.getFloat("smooth", smooth);
        accel = p.getFloat("accel", accel);
        invertX = p.getBoolean("invertX", invertX);
        invertY = p.getBoolean("invertY", invertY);
        tapOnClick = p.getBoolean("tapOnClick", tapOnClick);
        verticalOnly = p.getBoolean("verticalOnly", verticalOnly);
    }

    public static void save(Context c) {
        prefs(c).edit()
                .putFloat("gain", gain).putFloat("smooth", smooth).putFloat("accel", accel)
                .putBoolean("invertX", invertX).putBoolean("invertY", invertY)
                .putBoolean("tapOnClick", tapOnClick).putBoolean("verticalOnly", verticalOnly)
                .apply();
    }

    public static void log(String s) {
        android.util.Log.i("AirPen", s); // дубль у logcat: adb logcat -s AirPen
        MAIN.post(() -> {
            LINES.addLast(s);
            while (LINES.size() > 120) LINES.removeFirst();
            if (onLog != null) onLog.run();
        });
    }

    public static String text() {
        StringBuilder b = new StringBuilder();
        for (String s : LINES) b.append(s).append('\n');
        return b.toString();
    }

    public static String hex(byte[] v) {
        StringBuilder b = new StringBuilder();
        for (byte x : v) b.append(x & 0xff).append(' ');
        return b.toString().trim();
    }

    private Hub() {}
}
