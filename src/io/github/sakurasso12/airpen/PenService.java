package io.github.sakurasso12.airpen;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Служба спеціальних можливостей:
 *  1) підключається до S Pen по BLE поруч із системною службою Samsung і слухає UUID_BUTTON_EVENT;
 *  2) малює курсор поверх усього;
 *  3) коротке натискання кнопки пера = тап у місці курсора.
 *
 * Формат пакетів (з logcat 19.12):
 *  [3]                                   — кнопку натиснуто
 *  [240, n, (15, dxLo, dxHi, dyLo, dyHi, seq) × n] — рух, тільки поки кнопка затиснута, ~50 Гц
 */
public class PenService extends AccessibilityService {
    public static volatile PenService instance;

    static final UUID BUTTON_EVENT = UUID.fromString("6c290d2e-1c03-aca1-ab48-a9b908bae79e");
    static final UUID RAW_SENSOR = UUID.fromString("ddb42396-ca00-4db3-b87d-2ee458279360");
    static final UUID MODE = UUID.fromString("aca1ab48-08ba-e79e-ab48-a9b9e6429293");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final long UP_TIMEOUT_MS = 220;   // нема пакетів стільки — вважаємо, що кнопку відпущено
    private static final long CLICK_MAX_MS = 350;
    private static final float CLICK_MAX_MOVE_PX = 30;

    private WindowManager wm;
    private CursorView cursor;
    private WindowManager.LayoutParams lp;
    private int screenW, screenH;
    private float x, y;      // де курсор намальований зараз
    private float tx, ty;    // куди він має прийти (сюди пише рух пера)
    private boolean animating;
    /** Щокадру (синхронно з екраном) підтягуємо курсор до цілі — замість стрибків по 25 Гц. */
    private final android.view.Choreographer.FrameCallback frame = new android.view.Choreographer.FrameCallback() {
        @Override public void doFrame(long nanos) {
            float k = Hub.smooth;            // яка частка відстані проходиться за кадр
            x += (tx - x) * k;
            y += (ty - y) * k;
            if (Math.abs(tx - x) < 0.5f && Math.abs(ty - y) < 0.5f) { x = tx; y = ty; animating = false; }
            placeCursor();
            if (animating) android.view.Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private BluetoothGatt gatt;
    private final ArrayDeque<BluetoothGattDescriptor> cccdQueue = new ArrayDeque<>();
    private final Map<UUID, Integer> packetCount = new HashMap<>();

    private boolean down;
    private long downAt, lastPacketAt;
    private float movedSinceDown;
    private float vecX, vecY;
    private int rawX, rawY, rawPeak, rawSamples;
    private final StringBuilder samples = new StringBuilder(); // усі (dx,dy) за затискання
    private final java.util.ArrayList<int[]> sampleList = new java.util.ArrayList<>();

    // Зразки напрямків (сирі одиниці пера, нормовані): ↑ ↓ ← →. Значення за замовчуванням — з калібрування 19.12,
    // після нового калібрування перезаписуються і зберігаються в SharedPreferences.
    private static final String[] DIRS = {"↑", "↓", "←", "→"};
    private final float[][] tpl = {{0.22f, -0.97f}, {-0.41f, 0.91f}, {-0.91f, -0.42f}, {0.99f, 0.08f}};
    private final float[][] calibSum = new float[4][2];
    private static final float SWIPE_MIN_RAW = 120;  // менший рух — не свайп
    private static final float CLICK_MAX_RAW = 80;   // рух при кліку (тремтіння) не більше цього // сирі дані пера за одне затискання (для калібрування)          // сумарний рух за одне затискання (для свайпу)
    private boolean scrollMode;        // false = курсор, true = гортання
    // Довге натискання без руху = перемкнути режим (замість подвійного — щоб не було зайвих тапів)
    private static final long LONG_PRESS_MS = 600;
    private boolean longFired;
    private final Runnable longPress = () -> {
        if (!down || Math.hypot(rawX, rawY) > CLICK_MAX_RAW) return; // рухали — це не довге натискання
        longFired = true;
        toggleMode();
        buzz();
    };

    private void buzz() {
        android.os.Vibrator v = getSystemService(android.os.VibratorManager.class).getDefaultVibrator();
        v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_CLICK));
    }
    private final Runnable upWatchdog = new Runnable() {
        @Override public void run() {
            if (!down) return;
            if (System.currentTimeMillis() - lastPacketAt >= UP_TIMEOUT_MS) onButtonUp("timeout");
            else Hub.MAIN.postDelayed(this, 60);
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Rect b = wm.getCurrentWindowMetrics().getBounds();
        screenW = b.width();
        screenH = b.height();
        x = tx = screenW / 2f;
        y = ty = screenH / 2f;
        Hub.load(this);
        addCursor();
        loadTemplates();
        Hub.log("Service started, screen " + screenW + "×" + screenH);
        // Samsung шле "com.samsung.pen.INSERT" (extra penInsert=true/false), коли перо всувають/виймають.
        // Броадкаст "липкий": registerReceiver одразу повертає останній стан.
        android.content.Intent last = registerReceiver(penSlot,
                new android.content.IntentFilter("com.samsung.pen.INSERT"), Context.RECEIVER_EXPORTED);
        boolean inserted = last != null && last.getBooleanExtra("penInsert", false);
        Hub.log("Pen is " + (inserted ? "in the slot" : "out"));
        setActive(!inserted);
    }

    private boolean active;

    private final android.content.BroadcastReceiver penSlot = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, android.content.Intent i) {
            if (isInitialStickyBroadcast()) return; // початковий стан уже взяли в onServiceConnected
            boolean inserted = i.getBooleanExtra("penInsert", false);
            Hub.log(inserted ? "Pen inserted → pausing" : "Pen removed → resuming");
            setActive(!inserted);
        }
    };

    /** Перо витягли — показати курсор і підключитися; вставили — сховати й відключитися. */
    private void setActive(boolean on) {
        active = on;
        cursor.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) Hub.setPenState(Hub.PEN_IN_SLOT);
        if (on) {
            connectPen();
        } else {
            down = false;
            Hub.MAIN.removeCallbacks(longPress);
            if (gatt != null) { gatt.close(); gatt = null; }
        }
    }

    // ---------- Курсор ----------

    private void addCursor() {
        cursor = new CursorView(this);
        int size = CursorView.SIZE;
        lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        placeCursor();
        wm.addView(cursor, lp);
    }

    private void placeCursor() {
        lp.x = Math.round(x) - CursorView.SIZE / 2;
        lp.y = Math.round(y) - CursorView.SIZE / 2;
        if (cursor.isAttachedToWindow()) wm.updateViewLayout(cursor, lp);
    }

    private void move(int dx, int dy) {
        rawX += dx; rawY += dy; rawSamples++;
        samples.append(dx).append(',').append(dy).append(' ');
        sampleList.add(new int[]{dx, dy});
        rawPeak = Math.max(rawPeak, (int) Math.hypot(dx, dy));
        // Прискорення як у мишки: повільно — точно, різко — далеко
        float speed = (float) Math.hypot(dx, dy);
        float g = Hub.gain * (1f + Hub.accel * Math.min(speed / 150f, 2f));
        if (speed < 2) g = 0;                // мертва зона: тремтіння руки
        float mx = dx * g * (Hub.invertX ? -1 : 1);
        float my = dy * g * (Hub.invertY ? -1 : 1);
        movedSinceDown += Math.abs(mx) + Math.abs(my);
        vecX += mx;
        vecY += my;
        if (scrollMode) return; // у режимі гортання курсор стоїть, рух копиться для свайпу
        tx = Math.max(0, Math.min(screenW - 1, tx + mx));
        ty = Math.max(0, Math.min(screenH - 1, ty + my));
        if (!animating) {
            animating = true;
            android.view.Choreographer.getInstance().postFrameCallback(frame);
        }
    }

    private void tap() {
        x = tx; y = ty;                      // тапаємо туди, куди курсор їхав, а не де він на півдорозі
        placeCursor();
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 40))
                .build();
        cursor.flash();
        dispatchGesture(g, null, null);
        Hub.log("Tap at " + Math.round(x) + "," + Math.round(y));
    }

    /**
     * Напрямок махання = останні 2 ненульові вимірювання ("удар" в кінці жесту).
     * Махання починається із замаху в протилежний бік — якщо рахувати весь рух, замах з'їдає удар.
     * Перевірено на логах 19.12: збіг із детектором Samsung 9/9 (весь рух — 5/9).
     */
    private float[] flickVector() {
        float fx = 0, fy = 0;
        int taken = 0;
        for (int k = sampleList.size() - 1; k >= 0 && taken < 2; k--) {
            int[] d = sampleList.get(k);
            if (d[0] == 0 && d[1] == 0) continue;
            fx += d[0];
            fy += d[1];
            taken++;
        }
        return new float[]{fx, fy};
    }

    /** Найближчий зразок за косинусом кута. */
    private int classify(float[] v) {
        double len = Math.hypot(v[0], v[1]);
        int bestDir = 0; double bestCos = -2;
        for (int d = 0; d < 4; d++) {
            double c = (v[0] * tpl[d][0] + v[1] * tpl[d][1]) / len;
            if (c > bestCos) { bestCos = c; bestDir = d; }
        }
        return bestDir;
    }

    /** Свайп "пальцем" через центр екрана: ↑ = палець іде вгору (наступне відео в TikTok). */
    private void swipe(int dir) {
        float cx = screenW / 2f, cy = screenH / 2f;
        float hv = screenH * Hub.swipeLen / 2, hh = screenW * Hub.swipeLen / 2;
        float sx = cx, sy = cy, ex = cx, ey = cy;
        switch (dir) {
            case 0: sy = cy + hv; ey = cy - hv; break; // ↑
            case 1: sy = cy - hv; ey = cy + hv; break; // ↓
            case 2: sx = cx + hh; ex = cx - hh; break; // ←
            default: sx = cx - hh; ex = cx + hh;       // →
        }
        Path p = new Path();
        p.moveTo(sx, sy);
        p.lineTo(ex, ey);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 120)).build(), null, null);
        cursor.flash();
        Hub.log("Swipe " + DIRS[dir]);
    }

    private void loadTemplates() {
        android.content.SharedPreferences sp = getSharedPreferences("airpen", MODE_PRIVATE);
        for (int d = 0; d < 4; d++) {
            tpl[d][0] = sp.getFloat("tx" + d, tpl[d][0]);
            tpl[d][1] = sp.getFloat("ty" + d, tpl[d][1]);
        }
    }

    private void saveTemplates() {
        android.content.SharedPreferences.Editor e = getSharedPreferences("airpen", MODE_PRIVATE).edit();
        StringBuilder b = new StringBuilder("New templates:");
        for (int d = 0; d < 4; d++) {
            double l = Math.hypot(calibSum[d][0], calibSum[d][1]);
            if (l < 1) continue;
            tpl[d][0] = (float) (calibSum[d][0] / l);
            tpl[d][1] = (float) (calibSum[d][1] / l);
            e.putFloat("tx" + d, tpl[d][0]).putFloat("ty" + d, tpl[d][1]);
            b.append(String.format(java.util.Locale.US, " %s(%.2f,%.2f)", DIRS[d], tpl[d][0], tpl[d][1]));
        }
        e.apply();
        Hub.log(b.toString());
    }

    private void toggleMode() {
        scrollMode = !scrollMode;
        cursor.setScrollMode(scrollMode);
        Hub.scrollMode = scrollMode;
        Hub.notifyState();
        Hub.log("Mode: " + (scrollMode ? "scroll" : "cursor"));
    }

    // ---------- Кнопка ----------

    private void onButtonDown() {
        if (down) return;
        down = true;
        downAt = System.currentTimeMillis();
        lastPacketAt = downAt;
        movedSinceDown = 0;
        vecX = vecY = 0;
        rawX = rawY = rawPeak = rawSamples = 0;
        samples.setLength(0);
        sampleList.clear();
        cursor.setPressed(true);
        longFired = false;
        Hub.MAIN.postDelayed(longPress, LONG_PRESS_MS);
        Hub.MAIN.postDelayed(upWatchdog, 60);
    }

    private void onButtonUp(String why) {
        if (!down) return;
        down = false;
        cursor.setPressed(false);
        long held = System.currentTimeMillis() - downAt;
        Hub.log("Button up (" + why + "), " + held + " ms, moved " + Math.round(movedSinceDown) + " px");
        Hub.log("RAW sumX=" + rawX + " sumY=" + rawY + " peak=" + rawPeak + " n=" + rawSamples
                + " mode=" + (scrollMode ? "scroll" : "cursor"));
        if (Hub.calibStep >= 0) {          // калібрування: тільки записуємо, нічого не робимо
            if (rawSamples < 3) return;      // випадкове натискання — не рахуємо
            Hub.log("CAL " + DIRS[Hub.calibStep / 3] + " | " + samples.toString().trim());
            if (Hub.calibStep == 0) for (float[] c : calibSum) { c[0] = 0; c[1] = 0; }
            float[] v = flickVector();
            double l = Math.hypot(v[0], v[1]);
            int d = Hub.calibStep / 3;           // по 3 махання на напрямок: ↑ ↓ ← →
            if (l > 1) { calibSum[d][0] += v[0] / l; calibSum[d][1] += v[1] / l; }
            Hub.calibStep++;
            if (Hub.calibStep >= Hub.CALIB_STEPS) {
                Hub.calibStep = -1;
                Hub.calibJustFinished = true;
                saveTemplates();
            }
            buzz();
            Hub.notifyState();
            return;
        }
        float[] fv = flickVector();
        float flick = (float) Math.hypot(fv[0], fv[1]);
        boolean click = held <= CLICK_MAX_MS + UP_TIMEOUT_MS && Math.hypot(rawX, rawY) <= CLICK_MAX_RAW;
        Hub.MAIN.removeCallbacks(longPress);
        if (longFired) return;                // режим уже перемкнули, тапати не треба
        if (click) {
            if (Hub.tapOnClick) tap();
        } else if (scrollMode && Math.hypot(rawX, rawY) >= SWIPE_MIN_RAW) {
            int dir = classify(fv);
            if (Hub.verticalOnly && dir >= 2) dir = (fv[0] * 0.62f + fv[1] * -0.78f) > 0 ? 0 : 1;
            swipe(dir);
        }
    }

    // ---------- BLE ----------

    public void connectPen() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            Hub.log("No Bluetooth permission");
            Hub.setPenState(Hub.PEN_OFF);
            return;
        }
        if (gatt != null) { gatt.close(); gatt = null; }
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        // Samsung не показує S Pen серед спарених, тому дивимось і на вже підключені по BLE (GATT)
        java.util.LinkedHashSet<BluetoothDevice> all = new java.util.LinkedHashSet<>(
                bm.getConnectedDevices(BluetoothProfile.GATT));
        all.addAll(bm.getAdapter().getBondedDevices());
        BluetoothDevice pen = null;
        for (BluetoothDevice d : all) {
            String n = d.getName();
            if (n != null && n.toUpperCase().replace(" ", "").contains("SPEN")) pen = d;
        }
        if (pen == null) {
            Hub.log("S Pen not found. Connected BLE devices:");
            Hub.setPenState(Hub.PEN_NOT_FOUND);
            for (BluetoothDevice d : bm.getConnectedDevices(BluetoothProfile.GATT))
                Hub.log("  · " + d.getName() + "  " + d.getAddress());
            return;
        }
        Hub.log("Connecting to " + pen.getName() + "…");
        Hub.setPenState(Hub.PEN_CONNECTING);
        gatt = pen.connectGatt(this, false, callback, BluetoothDevice.TRANSPORT_LE);
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            Hub.log("GATT " + (state == BluetoothProfile.STATE_CONNECTED ? "connected" : "disconnected") + " (status " + status + ")");
            if (state != BluetoothProfile.STATE_CONNECTED && active) Hub.setPenState(Hub.PEN_NOT_FOUND);
            if (state == BluetoothProfile.STATE_CONNECTED) g.discoverServices();
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            Hub.log("Services discovered (status " + status + "):");
            cccdQueue.clear();
            for (BluetoothGattService s : g.getServices()) {
                Hub.log("S " + s.getUuid());
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    int p = c.getProperties();
                    String flags = ((p & BluetoothGattCharacteristic.PROPERTY_READ) != 0 ? "R" : "")
                            + ((p & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ? "W" : "")
                            + ((p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ? "N" : "")
                            + ((p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 ? "I" : "");
                    boolean target = BUTTON_EVENT.equals(c.getUuid());
                    boolean raw = RAW_SENSOR.equals(c.getUuid());
                    String tag = target ? "  ← BUTTON/MOTION" : raw ? "  ← RAW_SENSOR" : MODE.equals(c.getUuid()) ? "  ← MODE" : "";
                    Hub.log("  C " + c.getUuid() + " [" + flags + "]" + tag);
                    if ((p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                        // Локальна підписка: пакети, які перо вже шле системній службі, підуть і нам.
                        g.setCharacteristicNotification(c, true);
                        BluetoothGattDescriptor d = c.getDescriptor(CCCD);
                        if (d != null && ((target && Hub.writeCccd) || (raw && Hub.rawSensor))) cccdQueue.add(d);
                    }
                }
            }
            Hub.log("Subscribed. Hold the pen button and move.");
            Hub.setPenState(Hub.PEN_CONNECTED);
            writeNextCccd(g);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            Hub.log("CCCD " + d.getCharacteristic().getUuid().toString().substring(0, 8) + " written (status " + status + ")");
            writeNextCccd(g);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) {
            handlePacket(c.getUuid(), v.clone());
        }
    };

    private void writeNextCccd(BluetoothGatt g) {
        BluetoothGattDescriptor d = cccdQueue.poll();
        if (d == null) return;
        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
    }

    private void handlePacket(UUID uuid, byte[] v) {
        Hub.MAIN.post(() -> {
            if (!active) return;
            int n = packetCount.merge(uuid, 1, Integer::sum);
            if (n <= 3 || n % 100 == 0) Hub.log("#" + n + " " + uuid.toString().substring(0, 8) + ": " + Hub.hex(v));
            if (!BUTTON_EVENT.equals(uuid) || v.length == 0) return;

            lastPacketAt = System.currentTimeMillis();
            int head = v[0] & 0xff;
            if (head == 240 && v.length >= 2) {
                onButtonDown(); // рух іде тільки при затиснутій кнопці
                int count = v[1] & 0xff;
                for (int i = 0; i < count; i++) {
                    int o = 2 + i * 6;
                    if (o + 5 > v.length) break;
                    int dx = (short) ((v[o + 1] & 0xff) | (v[o + 2] << 8));
                    int dy = (short) ((v[o + 3] & 0xff) | (v[o + 4] << 8));
                    move(dx, dy);
                }
            } else if (v.length == 1) {
                if (head != 0) onButtonDown(); else onButtonUp("packet");
            } else if (head == 0 && v.length == 6) {
                onButtonUp("packet"); // [0 0 0 0 0 seq] — кнопку відпущено
            } else {
                Hub.log("Unknown packet: " + Hub.hex(v));
            }
        });
    }

    // ---------- Життєвий цикл ----------

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override
    public void onDestroy() {
        instance = null;
        Hub.setPenState(Hub.PEN_OFF);
        try { unregisterReceiver(penSlot); } catch (IllegalArgumentException ignored) {}
        if (gatt != null) gatt.close();
        if (cursor != null && cursor.isAttachedToWindow()) wm.removeView(cursor);
        super.onDestroy();
    }

    /** Кружечок-курсор. Під час затиснутої кнопки — заливається, при тапі — блимає. */
    static class CursorView extends View {
        static final int SIZE = 56;
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean pressedState, flashing;

        CursorView(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(5);
            ring.setColor(Color.rgb(92, 178, 255));
            fill.setColor(Color.argb(120, 92, 178, 255));
        }

        @Override public void setPressed(boolean p) { pressedState = p; invalidate(); }

        private int base = Color.rgb(92, 178, 255);
        void setScrollMode(boolean on) {
            base = on ? Color.rgb(255, 121, 184) : Color.rgb(92, 178, 255);
            ring.setColor(base);
            invalidate();
        }

        void flash() {
            flashing = true;
            invalidate();
            postDelayed(() -> { flashing = false; invalidate(); }, 150);
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = SIZE / 2f - 4;
            if (pressedState || flashing) {
                fill.setColor(flashing ? Color.argb(220, 255, 255, 255)
                        : Color.argb(120, Color.red(base), Color.green(base), Color.blue(base)));
                c.drawCircle(SIZE / 2f, SIZE / 2f, r, fill);
            }
            c.drawCircle(SIZE / 2f, SIZE / 2f, r, ring);
            c.drawCircle(SIZE / 2f, SIZE / 2f, 3, ring);
        }
    }
}
