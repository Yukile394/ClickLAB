package com.clicklab.app.server;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * app_process ile shell yetkisinde çalışır (ADB veya Shizuku başlatır).
 * 127.0.0.1:PORT üzerinden satır tabanlı komut alır ve dokunuşları sistemin gerçek
 * giriş kanalına enjekte eder. İlk satır "AUTH token" olmak zorundadır.
 */
public final class InputServer {

    static final int VERSION = 2;

    private static final class Inj {
        String name;
        Object target;
        Method m;
        int arity;
    }

    private static final ArrayList<Inj> INJS = new ArrayList<Inj>();
    private static int cur = 0;
    private static String lastErr = "";
    private static volatile long okCount = 0;
    private static volatile long failCount = 0;
    private static volatile int shellInflight = 0;

    private static final Object LOCK = new Object();
    private static final ArrayList<Ptr> PTRS = new ArrayList<Ptr>();
    private static long downTime;

    private static final Map<String, Burst> BURSTS = new HashMap<String, Burst>();
    private static final ExecutorService POOL = Executors.newCachedThreadPool();

    private static final class Ptr {
        String key;
        int id;
        float x;
        float y;
    }

    private static final class Burst extends Thread {
        final String key;
        final float x;
        final float y;
        final int cps;
        volatile boolean stop;

        Burst(String key, float x, float y, int cps) {
            this.key = key;
            this.x = x;
            this.y = y;
            this.cps = cps;
        }

        @Override
        public void run() {
            long period = 1000000000L / Math.max(1, cps);
            long hold = Math.min(12000000L, period / 2);
            long next = System.nanoTime();
            while (!stop) {
                if (useShell()) {
                    shellTap(x, y);
                } else {
                    down(key, x, y);
                    sleepNanos(hold);
                    up(key);
                }
                next += period;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    sleepNanos(wait);
                } else {
                    next = System.nanoTime();
                }
            }
            up(key);
        }
    }

    // ---------- evdev: gerçek dokunmatik cihaz üzerinden enjeksiyon ----------
    // Android 13 ve eskisinde, gerçek parmak ekrandayken (joystick) başka bir cihazdan gelen dokunuşlar
    // sistem tarafından düşürülür. Bu yüzden dokunuşlar doğrudan dokunmatik panelin /dev/input düğümüne,
    // boş bir multi-touch slotuyla yazılır; sistem bunu ek bir parmak olarak görür.

    private static final Object EV_LOCK = new Object();
    private static final HashMap<String, Integer> EVS = new HashMap<String, Integer>();
    private static FileOutputStream evOut;
    private static boolean evReady = false;
    private static String evPath = "";
    private static int evMaxX = 0, evMaxY = 0, evMaxSlot = -1, evMaxPress = 0, evMaxMajor = 0;
    private static int evTrack = 0;
    private static volatile int injMode = 0; // 0 otomatik, 1 sistem, 2 dokunmatik
    private static volatile int scrRot = 0, scrW = 0, scrH = 0;

    private static final class EvCand {
        String path;
        int x = -1, y = -1, slot = -1, press = 0, major = 0;
        boolean direct;
    }

    private static void initEvdev() {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"getevent", "-pl"});
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            ArrayList<EvCand> list = new ArrayList<EvCand>();
            EvCand cur = null;
            Pattern abs = Pattern.compile("(ABS_MT_[A-Z_]+|\\b[0-9a-fA-F]{4}\\b)\\s*:\\s*value\\s+-?\\d+,\\s*min\\s+-?\\d+,\\s*max\\s+(-?\\d+)");
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("add device")) {
                    cur = new EvCand();
                    int i = line.indexOf(':');
                    cur.path = i >= 0 ? line.substring(i + 1).trim() : "";
                    list.add(cur);
                } else if (cur != null) {
                    if (line.contains("INPUT_PROP_DIRECT")) cur.direct = true;
                    Matcher m = abs.matcher(line);
                    if (m.find()) {
                        String n = m.group(1).toUpperCase();
                        int mx = Integer.parseInt(m.group(2));
                        if (n.equals("ABS_MT_SLOT") || n.equals("002F")) cur.slot = mx;
                        else if (n.equals("ABS_MT_POSITION_X") || n.equals("0035")) cur.x = mx;
                        else if (n.equals("ABS_MT_POSITION_Y") || n.equals("0036")) cur.y = mx;
                        else if (n.equals("ABS_MT_PRESSURE") || n.equals("003A")) cur.press = mx;
                        else if (n.equals("ABS_MT_TOUCH_MAJOR") || n.equals("0030")) cur.major = mx;
                    }
                }
            }
            try { pr.destroy(); } catch (Throwable ignored) { }
            EvCand best = null;
            for (EvCand c : list) {
                if (c.path == null || c.path.length() == 0 || c.x <= 0 || c.y <= 0 || c.slot < 2) continue;
                if (best == null || (c.direct && !best.direct) ||
                        (c.direct == best.direct && (long) c.x * c.y > (long) best.x * best.y)) best = c;
            }
            if (best == null) { evPath = "yok"; return; }
            evOut = new FileOutputStream(best.path);
            evPath = best.path;
            evMaxX = best.x;
            evMaxY = best.y;
            evMaxSlot = best.slot;
            evMaxPress = best.press;
            evMaxMajor = best.major;
            evReady = true;
        } catch (Throwable t) {
            evReady = false;
            evPath = "hata:" + t.getClass().getSimpleName();
        }
    }

    private static boolean useEv() {
        if (injMode == 1 || !evReady || scrW <= 0 || scrH <= 0) return false;
        if (injMode == 2) return true;
        return android.os.Build.VERSION.SDK_INT <= 33;
    }

    private static int[] rawXY(float x, float y) {
        float w = scrW, h = scrH;
        int rot = scrRot;
        float nw = (rot == 1 || rot == 3) ? h : w;
        float nh = (rot == 1 || rot == 3) ? w : h;
        float nx, ny;
        switch (rot) {
            case 1: nx = nw - y; ny = x; break;
            case 2: nx = nw - x; ny = nh - y; break;
            case 3: nx = y; ny = nh - x; break;
            default: nx = x; ny = y; break;
        }
        int rx = Math.round(nx / nw * evMaxX);
        int ry = Math.round(ny / nh * evMaxY);
        rx = Math.max(0, Math.min(evMaxX, rx));
        ry = Math.max(0, Math.min(evMaxY, ry));
        return new int[]{rx, ry};
    }

    /** triples: (type, code, value) üçlüleri; tek write ile yazılır. */
    private static void evWrite(int[] tcv, int n) throws java.io.IOException {
        boolean is64 = android.os.Process.is64Bit();
        int sz = is64 ? 24 : 16;
        ByteBuffer bb = ByteBuffer.allocate(n * sz).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            if (is64) { bb.putLong(0L); bb.putLong(0L); } else { bb.putInt(0); bb.putInt(0); }
            bb.putShort((short) tcv[i * 3]);
            bb.putShort((short) tcv[i * 3 + 1]);
            bb.putInt(tcv[i * 3 + 2]);
        }
        evOut.write(bb.array());
        evOut.flush();
    }

    private static void evDown(String key, float x, float y) {
        synchronized (EV_LOCK) {
            if (EVS.containsKey(key)) return;
            int slot = -1;
            for (int i = 0; i < 4; i++) {
                int cand = evMaxSlot - i;
                if (cand < 1) break;
                if (!EVS.containsValue(cand)) { slot = cand; break; }
            }
            if (slot < 0) return;
            EVS.put(key, slot);
            evTrack = (evTrack + 1) % 5000;
            int[] r = rawXY(x, y);
            int[] a = new int[24];
            int n = 0;
            a[n++] = 3; a[n++] = 0x2f; a[n++] = slot;
            a[n++] = 3; a[n++] = 0x39; a[n++] = 50000 + evTrack;
            a[n++] = 3; a[n++] = 0x35; a[n++] = r[0];
            a[n++] = 3; a[n++] = 0x36; a[n++] = r[1];
            if (evMaxPress > 0) { a[n++] = 3; a[n++] = 0x3a; a[n++] = Math.max(1, evMaxPress / 3); }
            if (evMaxMajor > 0) { a[n++] = 3; a[n++] = 0x30; a[n++] = Math.max(1, evMaxMajor / 3); }
            a[n++] = 0; a[n++] = 0; a[n++] = 0;
            try { evWrite(a, n / 3); okCount++; } catch (Throwable e) { lastErr = "ev: " + e; failCount++; EVS.remove(key); }
        }
    }

    private static void evMove(String key, float x, float y) {
        synchronized (EV_LOCK) {
            Integer slot = EVS.get(key);
            if (slot == null) return;
            int[] r = rawXY(x, y);
            int[] a = {3, 0x2f, slot, 3, 0x35, r[0], 3, 0x36, r[1], 0, 0, 0};
            try { evWrite(a, 4); } catch (Throwable e) { lastErr = "ev: " + e; }
        }
    }

    private static void evUp(String key) {
        synchronized (EV_LOCK) {
            Integer slot = EVS.remove(key);
            if (slot == null) return;
            int[] a = {3, 0x2f, slot, 3, 0x39, -1, 0, 0, 0};
            try { evWrite(a, 3); } catch (Throwable e) { lastErr = "ev: " + e; }
        }
    }

    private static void sleepNanos(long n) {
        try {
            Thread.sleep(n / 1000000L, (int) (n % 1000000L));
        } catch (InterruptedException ignored) {
        }
    }

    public static void main(String[] args) {
        try {
            if (args.length < 2) {
                System.exit(2);
                return;
            }
            System.out.println("InputServer basliyor uid=" + android.os.Process.myUid());
            final int port = Integer.parseInt(args[0]);
            final String token = args[1];
            initInjector();
            initEvdev();
            if (INJS.isEmpty()) System.err.println("Enjeksiyon yolu yok: " + lastErr);
            ServerSocket ss = null;
            Throwable bindErr = null;
            // Eski sunucu kapanırken port kısa süre dolu kalabilir: tekrar dene.
            for (int i = 0; i < 15 && ss == null; i++) {
                try {
                    ServerSocket cand = new ServerSocket();
                    cand.setReuseAddress(true);
                    cand.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8);
                    ss = cand;
                } catch (Throwable e) {
                    bindErr = e;
                    sleepNanos(400000000L);
                }
            }
            if (ss == null) {
                System.err.println("Port " + port + " baglanamadi: " + bindErr);
                System.exit(1);
                return;
            }
            System.out.println("InputServer hazir port=" + port + " yol=" + INJS.size());
            while (true) {
                final Socket s = ss.accept();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handle(s, token);
                    }
                });
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void handle(Socket s, String token) {
        try {
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            final OutputStream out = s.getOutputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String first = r.readLine();
            if (first == null || !first.equals("AUTH " + token)) {
                s.close();
                return;
            }
            reply(out, "OK " + VERSION);
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length == 0 || p[0].length() == 0) continue;
                String c = p[0];
                try {
                    if (c.equals("PING")) {
                        reply(out, "PONG");
                    } else if (c.equals("TAP") && p.length >= 4) {
                        final float x = Float.parseFloat(p[1]);
                        final float y = Float.parseFloat(p[2]);
                        final long hold = Long.parseLong(p[3]);
                        POOL.execute(new Runnable() {
                            @Override
                            public void run() {
                                if (useShell()) {
                                    shellTap(x, y);
                                    return;
                                }
                                String k = "tap" + System.nanoTime();
                                down(k, x, y);
                                sleepNanos(Math.max(5L, hold) * 1000000L);
                                up(k);
                            }
                        });
                    } else if (c.equals("BURST") && p.length >= 5) {
                        startBurst(p[1], Float.parseFloat(p[2]), Float.parseFloat(p[3]), Integer.parseInt(p[4]));
                    } else if (c.equals("STOP") && p.length >= 2) {
                        stopBurst(p[1]);
                    } else if (c.equals("DOWN") && p.length >= 4) {
                        down(p[1], Float.parseFloat(p[2]), Float.parseFloat(p[3]));
                    } else if (c.equals("MOVE") && p.length >= 4) {
                        move(p[1], Float.parseFloat(p[2]), Float.parseFloat(p[3]));
                    } else if (c.equals("UP") && p.length >= 2) {
                        up(p[1]);
                    } else if (c.equals("SCR") && p.length >= 4) {
                        scrRot = Integer.parseInt(p[1]);
                        scrW = Integer.parseInt(p[2]);
                        scrH = Integer.parseInt(p[3]);
                    } else if (c.equals("MODE") && p.length >= 2) {
                        injMode = Integer.parseInt(p[1]);
                    } else if (c.equals("DIAG")) {
                        reply(out, diag());
                    } else if (c.equals("STOPALL")) {
                        stopAll();
                    } else if (c.equals("FOCUS")) {
                        reply(out, "FOCUS " + focusedPackage());
                    } else if (c.equals("QUIT")) {
                        stopAll();
                        reply(out, "BYE");
                        System.exit(0);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            stopAll();
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static synchronized void reply(OutputStream out, String line) {
        try {
            out.write((line + "\n").getBytes("UTF-8"));
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    // ---------- burst ----------

    private static void startBurst(String key, float x, float y, int cps) {
        stopBurst(key);
        Burst b = new Burst(key, x, y, Math.min(Math.max(cps, 1), 60));
        b.setDaemon(true);
        synchronized (BURSTS) {
            BURSTS.put(key, b);
        }
        b.start();
    }

    private static void stopBurst(String key) {
        Burst b;
        synchronized (BURSTS) {
            b = BURSTS.remove(key);
        }
        if (b != null) {
            b.stop = true;
            b.interrupt();
        }
    }

    private static void stopAll() {
        ArrayList<String> keys;
        synchronized (BURSTS) {
            keys = new ArrayList<String>(BURSTS.keySet());
        }
        for (String k : keys) stopBurst(k);
        ArrayList<String> held = new ArrayList<String>();
        synchronized (LOCK) {
            for (Ptr p : PTRS) held.add(p.key);
        }
        for (String k : held) up(k);
        ArrayList<String> evHeld;
        synchronized (EV_LOCK) {
            evHeld = new ArrayList<String>(EVS.keySet());
        }
        for (String k : evHeld) evUp(k);
    }

    // ---------- enjeksiyon ----------

    private static int freeId() {
        for (int i = 0; i < 10; i++) {
            boolean used = false;
            for (Ptr p : PTRS) {
                if (p.id == i) {
                    used = true;
                    break;
                }
            }
            if (!used) return i;
        }
        return 9;
    }

    static void down(String key, float x, float y) {
        if (useEv()) { evDown(key, x, y); return; }
        synchronized (LOCK) {
            for (Ptr p : PTRS) if (p.key.equals(key)) return;
            Ptr np = new Ptr();
            np.key = key;
            np.id = freeId();
            np.x = x;
            np.y = y;
            long now = SystemClock.uptimeMillis();
            int action;
            if (PTRS.isEmpty()) {
                downTime = now;
                PTRS.add(np);
                action = MotionEvent.ACTION_DOWN;
            } else {
                PTRS.add(np);
                action = MotionEvent.ACTION_POINTER_DOWN
                        | ((PTRS.size() - 1) << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            }
            dispatch(action, now);
        }
    }

    static void move(String key, float x, float y) {
        if (useEv()) { evMove(key, x, y); return; }
        synchronized (LOCK) {
            for (Ptr p : PTRS) {
                if (p.key.equals(key)) {
                    p.x = x;
                    p.y = y;
                    dispatch(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis());
                    return;
                }
            }
        }
    }

    static void up(String key) {
        synchronized (EV_LOCK) {
            if (EVS.containsKey(key)) { evUp(key); return; }
        }
        synchronized (LOCK) {
            int idx = -1;
            for (int i = 0; i < PTRS.size(); i++) {
                if (PTRS.get(i).key.equals(key)) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) return;
            long now = SystemClock.uptimeMillis();
            int action;
            if (PTRS.size() == 1) {
                action = MotionEvent.ACTION_UP;
            } else {
                action = MotionEvent.ACTION_POINTER_UP | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            }
            dispatch(action, now);
            PTRS.remove(idx);
        }
    }

    private static void dispatch(int action, long now) {
        int n = PTRS.size();
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] pc = new MotionEvent.PointerCoords[n];
        for (int i = 0; i < n; i++) {
            Ptr p = PTRS.get(i);
            pp[i] = new MotionEvent.PointerProperties();
            pp[i].id = p.id;
            pp[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            pc[i] = new MotionEvent.PointerCoords();
            pc[i].x = p.x;
            pc[i].y = p.y;
            pc[i].pressure = 1f;
            pc[i].size = 1f;
        }
        MotionEvent ev = MotionEvent.obtain(downTime, now, action, n, pp, pc, 0, 0, 1f, 1f, -1, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0);
        boolean ok = false;
        try {
            int size = INJS.size();
            for (int t = 0; t < size && !ok; t++) {
                int idx = (cur + t) % size;
                Inj j = INJS.get(idx);
                try {
                    Object r = (j.arity == 2) ? j.m.invoke(j.target, ev, 0) : j.m.invoke(j.target, ev, 0, -1);
                    if (r == null || Boolean.TRUE.equals(r)) {
                        ok = true;
                        cur = idx;
                    } else {
                        lastErr = j.name + " false";
                    }
                } catch (Throwable e) {
                    Throwable c = e.getCause() != null ? e.getCause() : e;
                    lastErr = j.name + ": " + c;
                }
            }
        } finally {
            ev.recycle();
        }
        if (ok) okCount++; else failCount++;
    }

    /** Hiçbir enjeksiyon yolu çalışmıyorsa "input" komutuna düşülür. */
    private static boolean useShell() {
        return !useEv() && okCount == 0 && failCount >= 2;
    }

    private static void shellTap(final float x, final float y) {
        if (shellInflight >= 4) return;
        shellInflight++;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"input", "tap", String.valueOf((int) x), String.valueOf((int) y)});
                    p.waitFor();
                } catch (Throwable ignored) {
                } finally {
                    shellInflight--;
                }
            }
        });
    }

    private static String diag() {
        StringBuilder sb = new StringBuilder("DIAG v").append(VERSION).append(" yol=");
        for (Inj j : INJS) sb.append(j.name).append('/').append(j.arity).append(' ');
        sb.append("ok=").append(okCount).append(" hata=").append(failCount).append(" kabuk=").append(useShell());
        sb.append(" ev=").append(evReady ? evPath : "kapali:" + evPath);
        sb.append(" mod=").append(injMode).append(" ekran=").append(scrRot).append('/').append(scrW).append('x').append(scrH);
        sb.append(" sdk=").append(android.os.Build.VERSION.SDK_INT).append(" kullanim=").append(useEv() ? "evdev" : "sistem");
        sb.append(" son=").append(lastErr.replace('\n', ' '));
        return sb.toString();
    }

    private static void addInj(String name, Object inst) {
        if (inst == null) return;
        Class<?> c = inst.getClass();
        try {
            Method m = c.getMethod("injectInputEvent", InputEvent.class, int.class);
            m.setAccessible(true);
            Inj j = new Inj();
            j.name = name;
            j.target = inst;
            j.m = m;
            j.arity = 2;
            INJS.add(j);
        } catch (Throwable ignored) {
        }
        try {
            Method m = c.getMethod("injectInputEvent", InputEvent.class, int.class, int.class);
            m.setAccessible(true);
            Inj j = new Inj();
            j.name = name;
            j.target = inst;
            j.m = m;
            j.arity = 3;
            INJS.add(j);
        } catch (Throwable ignored) {
        }
    }

    private static void tryClass(String cls, String getter) {
        try {
            Class<?> c = Class.forName(cls);
            Method gi = c.getDeclaredMethod(getter);
            gi.setAccessible(true);
            addInj(cls.substring(cls.lastIndexOf('.') + 1), gi.invoke(null));
        } catch (Throwable t) {
            lastErr = cls + ": " + t;
        }
    }

    private static void initInjector() {
        tryClass("android.hardware.input.InputManager", "getInstance");
        tryClass("android.hardware.input.InputManagerGlobal", "getInstance");
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method gs = sm.getDeclaredMethod("getService", String.class);
            IBinder b = (IBinder) gs.invoke(null, "input");
            Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
            Method asI = stub.getMethod("asInterface", IBinder.class);
            addInj("IInputManager", asI.invoke(null, b));
        } catch (Throwable t) {
            lastErr = "IInputManager: " + t;
        }
    }

    // ---------- ön plandaki uygulama ----------

    private static final Pattern FOCUS = Pattern.compile("mCurrentFocus=Window\\{[0-9a-f]+ u\\d+ ([^/ }]+)");

    private static String focusedPackage() {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"sh", "-c", "dumpsys window | grep mCurrentFocus"});
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line;
            String found = "none";
            while ((line = br.readLine()) != null) {
                Matcher m = FOCUS.matcher(line);
                if (m.find()) {
                    found = m.group(1);
                    break;
                }
            }
            try {
                pr.destroy();
            } catch (Throwable ignored) {
            }
            return found;
        } catch (Throwable t) {
            return "none";
        }
    }
}
