package com.clicklab.app.server;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.FileInputStream;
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

    static final int VERSION = 6;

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
            // Oyun dokunuşu kare başına okur: çok kısa basış kaçırılır. En az 16 ms bas, periyodun içinde kal.
            long hold = Math.max(16000000L, period / 2);
            hold = Math.min(hold, period - 6000000L);
            if (hold < 4000000L) hold = 4000000L;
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
    private static String evNote = "";
    private static int evMaxX = 0, evMaxY = 0, evMaxSlot = -1, evMaxPress = 0, evMaxMajor = 0;
    private static int evTrack = 0;
    private static volatile int injMode = 0; // 0 otomatik, 1 sistem, 2 dokunmatik
    private static volatile int devMode = 0; // 0 sanal cihaz (-1), 1 gerçek dokunmatiğin kimliği
    private static volatile int realDev = -2; // -2: henüz aranmadı
    private static volatile int scrRot = 0, scrW = 0, scrH = 0;

    private static final class EvCand {
        String path;
        int x = -1, y = -1, slot = -1, press = 0, major = 0;
        boolean direct;
    }

    private static EvCand scanDevices(String flags) throws Exception {
        Process pr = Runtime.getRuntime().exec(new String[]{"getevent", flags});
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
        return best;
    }

    private static void initEvdev() {
        try {
            EvCand best = null;
            try { best = scanDevices("-pl"); } catch (Throwable t) { evPath = "getevent-pl:" + t.getClass().getSimpleName(); }
            if (best == null) {
                try { best = scanDevices("-p"); } catch (Throwable t) { evPath = "getevent-p:" + t.getClass().getSimpleName(); }
            }
            if (best == null) { evPath = "dokunmatik-bulunamadi"; return; }
            evPath = best.path;
            evMaxX = best.x;
            evMaxY = best.y;
            evMaxSlot = best.slot;
            evMaxPress = best.press;
            evMaxMajor = best.major;
            try {
                evOut = new FileOutputStream(best.path);
            } catch (Throwable t) {
                evNote = " yazma:" + t.getClass().getSimpleName();
                // Yazamasa bile izleme (okuma) çalışabilir.
                evOut = null;
            }
            evReady = true;
        } catch (Throwable t) {
            evReady = false;
            evPath = "hata:" + t.getClass().getSimpleName();
        }
    }

    // Ardışık evdev yazma hatası sayacı: otomatik modda 3 hatadan sonra sistem enjeksiyonuna düşülür.
    private static volatile int evFail = 0;

    private static boolean useEv() {
        if (gForward) return false;
        if (injMode == 1 || !evReady || evOut == null || scrW <= 0 || scrH <= 0) return false;
        if (injMode == 2) return true;
        // Otomatik: gerçek dokunmatiğin kendi parmak yuvasına yazmak, joystick/kamera parmaklarını bozmaz.
        // Sistem enjeksiyonu (ayrı sanal cihaz) ise oyunun gerçek parmaklarını iptal edebilir; sadece evdev bozuksa kullanılır.
        return evFail < 3;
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
            try { evWrite(a, n / 3); okCount++; evFail = 0; } catch (Throwable e) { lastErr = "ev: " + e; failCount++; evFail++; EVS.remove(key); }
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

    // ---------- gözlemci: gerçek dokunuşları /dev/input'tan izler (halka penceresi olmadan) ----------
    // Halka dokunuşu yakalayan bir pencere olursa joystick ve kamera parmakları ölür. Bunun yerine halkalar
    // sadece görsel kalır; gerçek parmak oyuna gider, sunucu parmağın halka içinde olup olmadığını izler.

    private static final Object RING_LOCK = new Object();
    private static final HashMap<Integer, float[]> RINGS = new HashMap<Integer, float[]>();
    private static final HashMap<Integer, Integer> RCOUNT = new HashMap<Integer, Integer>();
    private static volatile OutputStream evtOut;
    private static volatile boolean evObs = false;
    private static volatile int obsReal = 0, obsHits = 0, obsDrops = 0;

    // ---- dokunmatik yakalama (JITTR yöntemi) ----
    private static volatile boolean gForward = false;
    private static volatile long lastCmd = System.currentTimeMillis();
    private static final Object G_LOCK = new Object();
    private static Thread gThread;
    private static volatile FileInputStream gIn;
    private static int fwdFail = 0;

    /**
     * on=true: dokunmatik panele EVIOCGRAB uygular. Tüm gerçek parmakları biz okuruz; halkaya denk gelenleri
     * oyuna iletmeyiz, diğerlerini sistem enjeksiyonuyla (tek tutarlı akış olarak) Android'e geri veririz.
     * Yakalama başarısız olursa yalnızca izleme yapılır (halka dokunuşu oyuna da gider).
     */
    private static volatile boolean grabNow = false;

    static void grab(boolean on) { grab(on, false); }

    /**
     * immediate=true: parmak yokken (örn. düzenlemeden dönüşte) yakalamayı ilk dokunuşu beklemeden başlatır.
     * Aksi halde ilk dokunuş yakalama devreye girmeden oyuna gider; halka oyunun düğmesinin üstündeyse
     * gerçek parmak ile enjekte edilen dokunuşlar çakışıp oyunun dokunmatiği takılıyordu.
     */
    static void grab(boolean on, boolean immediate) {
        synchronized (G_LOCK) {
            if (on) {
                if (gThread != null && gThread.isAlive()) return;
                if (!evReady) return;
                lastCmd = System.currentTimeMillis();
                grabNow = immediate;
                final String path = evPath;
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        touchLoop(path);
                    }
                }, "clicklab-touch");
                t.setDaemon(true);
                gThread = t;
                t.start();
            } else {
                FileInputStream in = gIn;
                gThread = null;
                if (in != null) {
                    try { in.close(); } catch (Throwable ignored) { }
                }
            }
        }
    }

    private static boolean tryGrab(FileInputStream in) {
        try {
            Class<?> lc = Class.forName("libcore.io.Libcore");
            Object os = lc.getField("os").get(null);
            java.io.FileDescriptor fd = in.getFD();
            final int EVIOCGRAB = 0x40044590;
            for (java.lang.reflect.Method m : os.getClass().getMethods()) {
                if (!m.getName().equals("ioctlInt")) continue;
                Class<?>[] pt = m.getParameterTypes();
                m.setAccessible(true);
                if (pt.length == 2) {
                    m.invoke(os, fd, EVIOCGRAB);
                    return true;
                }
                if (pt.length == 3) {
                    Object ref = pt[2].getConstructor(int.class).newInstance(1);
                    m.invoke(os, fd, EVIOCGRAB, ref);
                    return true;
                }
            }
            lastErr = "grab: ioctlInt yok";
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            lastErr = "grab: " + c;
        }
        return false;
    }

    /** Yakalamadan önce Android'in bildiği tüm parmakları bırak (aksi halde takılı kalan dokunuş enjeksiyonu engeller). */
    private static void releaseAllContacts() throws java.io.IOException {
        if (evOut == null) return;
        int n = evMaxSlot + 1;
        int[] a = new int[(n * 2 + 1) * 3];
        int k = 0;
        for (int i = 0; i < n; i++) {
            a[k++] = 3; a[k++] = 0x2f; a[k++] = i;
            a[k++] = 3; a[k++] = 0x39; a[k++] = -1;
        }
        a[k++] = 0; a[k++] = 0; a[k++] = 0;
        synchronized (EV_LOCK) { evWrite(a, k / 3); }
    }

    private static void touchLoop(String path) {
        FileInputStream in = null;
        boolean forward = false;
        int[] bound = null;
        boolean[] fwd = null;
        try {
            in = new FileInputStream(path);
            gIn = in;
            evObs = true;
            // Yazma izni olmasa da yakalama çalışır (EVIOCGRAB okuma tanıtıcısıyla yapılır). Yakalamayı parmak
            // yokken başlatırız: böylece Android'in bildiği takılı bir parmak kalmaz. İlk dokunuş serbest geçer.
            boolean wantGrab = !INJS.isEmpty() && scrW > 0 && scrH > 0;
            fwdFail = 0;
            gForward = false;
            if (wantGrab && grabNow) {
                grabNow = false;
                wantGrab = false;
                try { releaseAllContacts(); } catch (Throwable ignored) { }
                forward = tryGrab(in);
                gForward = forward;
            }
            final int sz = android.os.Process.is64Bit() ? 24 : 16;
            final int n = evMaxSlot + 1;
            int[] trk = new int[n], sx = new int[n], sy = new int[n];
            boolean[] dirty = new boolean[n], down = new boolean[n], up = new boolean[n];
            boolean[] moved = new boolean[n], own = new boolean[n];
            bound = new int[n];
            fwd = new boolean[n];
            java.util.Arrays.fill(trk, -1);
            java.util.Arrays.fill(bound, -1);
            String[] mk = new String[n];
            float[] mx = new float[n], my = new float[n];
            int cs = 0;
            byte[] buf = new byte[sz * 64];
            int have = 0;
            while (true) {
                int r = in.read(buf, have, buf.length - have);
                if (r < 0) break;
                have += r;
                int off = 0;
                while (have - off >= sz) {
                    ByteBuffer bb = ByteBuffer.wrap(buf, off + sz - 8, 8).order(ByteOrder.LITTLE_ENDIAN);
                    int type = bb.getShort() & 0xffff;
                    int code = bb.getShort() & 0xffff;
                    int val = bb.getInt();
                    off += sz;
                    if (type == 3) {
                        if (code == 0x2f) {
                            if (val >= 0 && val < n) cs = val;
                        } else if (code == 0x39) {
                            if (val >= 0) {
                                trk[cs] = val; down[cs] = true; dirty[cs] = true;
                                synchronized (EV_LOCK) { own[cs] = val >= 50000 || EVS.containsValue(cs); }
                            } else {
                                if (trk[cs] >= 0) { up[cs] = true; dirty[cs] = true; }
                                trk[cs] = -1;
                            }
                        } else if (code == 0x35) {
                            sx[cs] = val;
                            if (trk[cs] >= 0) { moved[cs] = true; dirty[cs] = true; }
                        } else if (code == 0x36) {
                            sy[cs] = val;
                            if (trk[cs] >= 0) { moved[cs] = true; dirty[cs] = true; }
                        }
                    } else if (type == 0) {
                        if (code == 0) {
                            int bn = 0;
                            boolean frameUp = false;
                            for (int i = 0; i < n; i++) {
                                if (!dirty[i]) continue;
                                dirty[i] = false;
                                if (down[i]) {
                                    down[i] = false;
                                    moved[i] = false;
                                    if (!own[i]) {
                                        obsReal++;
                                        int rid = obsDown(sx[i], sy[i]);
                                        bound[i] = rid;
                                        if (rid >= 0) obsHits++;
                                        if (forward && rid < 0) {
                                            float[] sp = screenXY(sx[i], sy[i]);
                                            down("R" + i, sp[0], sp[1]);
                                            fwd[i] = true;
                                        }
                                    } else if (forward) {
                                        // Kendi tetik vuruşumuz: halkanın içine denk gelse bile oyuna ilet,
                                        // halka olayı üretme (yoksa vuruş yutuluyordu).
                                        float[] sp = screenXY(sx[i], sy[i]);
                                        down("R" + i, sp[0], sp[1]);
                                        fwd[i] = true;
                                    }
                                } else if (moved[i]) {
                                    moved[i] = false;
                                    if (forward && fwd[i] && !up[i]) {
                                        float[] sp = screenXY(sx[i], sy[i]);
                                        mk[bn] = "R" + i; mx[bn] = sp[0]; my[bn] = sp[1];
                                        bn++;
                                    }
                                }
                                if (up[i]) {
                                    up[i] = false;
                                    moved[i] = false;
                                    frameUp = true;
                                    if (!own[i]) {
                                        if (bound[i] >= 0) { obsUp(bound[i]); bound[i] = -1; }
                                        if (fwd[i]) { fwd[i] = false; up("R" + i); }
                                    } else {
                                        if (fwd[i]) { fwd[i] = false; up("R" + i); }
                                        synchronized (EV_LOCK) { if (EVS.containsValue(i)) obsDrops++; }
                                    }
                                    own[i] = false;
                                }
                            }
                            if (bn > 0) moveBatch(mk, mx, my, bn);
                            if (wantGrab && !forward && frameUp) {
                                boolean idle = true;
                                for (int i = 0; i < n; i++) if (trk[i] >= 0) { idle = false; break; }
                                if (idle) {
                                    wantGrab = false;
                                    forward = tryGrab(in);
                                    fwdFail = 0;
                                    gForward = forward;
                                }
                            }
                        } else if (code == 3) { // SYN_DROPPED
                            for (int i = 0; i < n; i++) {
                                if (bound[i] >= 0) { obsUp(bound[i]); bound[i] = -1; }
                                if (fwd[i]) { fwd[i] = false; up("R" + i); }
                                trk[i] = -1; dirty[i] = false; down[i] = false; up[i] = false; moved[i] = false; own[i] = false;
                            }
                        }
                    }
                }
                if (off < have) System.arraycopy(buf, off, buf, 0, have - off);
                have -= off;
            }
        } catch (Throwable t) {
            lastErr = "touch: " + t;
        } finally {
            // Önce takılı kalan parmakları bırak, sonra cihazı kapat (yakalama kapanırken kendiliğinden biter).
            if (bound != null) for (int i = 0; i < bound.length; i++) if (bound[i] >= 0) obsUp(bound[i]);
            if (fwd != null) for (int i = 0; i < fwd.length; i++) if (fwd[i]) up("R" + i);
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            if (gIn == in) {
                gIn = null;
                gForward = false;
                evObs = false;
                // Yakalama bitti: bizim enjekte ettiğimiz parmakları bırak ve Android'in
                // hayalet parmak sanabileceği tüm temasları kapat (yoksa ekran dokunuşa cevap vermez).
                try { stopAll(); } catch (Throwable ignored) { }
                try { releaseAllContacts(); } catch (Throwable ignored) { }
            }
        }
    }

    static void moveBatch(String[] keys, float[] xs, float[] ys, int n) {
        synchronized (LOCK) {
            boolean any = false;
            for (int i = 0; i < n; i++) {
                for (Ptr p : PTRS) {
                    if (p.key.equals(keys[i])) { p.x = xs[i]; p.y = ys[i]; any = true; break; }
                }
            }
            if (any) dispatch(MotionEvent.ACTION_MOVE, SystemClock.uptimeMillis());
        }
    }

    private static float[] screenXY(int rawX, int rawY) {
        float w = scrW, h = scrH;
        int rot = scrRot;
        float nw = (rot == 1 || rot == 3) ? h : w;
        float nh = (rot == 1 || rot == 3) ? w : h;
        float nx = rawX / (float) Math.max(1, evMaxX) * nw;
        float ny = rawY / (float) Math.max(1, evMaxY) * nh;
        switch (rot) {
            case 1: return new float[]{ny, nw - nx};
            case 2: return new float[]{nw - nx, nh - ny};
            case 3: return new float[]{nh - ny, nx};
            default: return new float[]{nx, ny};
        }
    }

    private static void emit(String line) {
        OutputStream o = evtOut;
        if (o != null) reply(o, line);
    }

    private static int obsDown(int rawX, int rawY) {
        if (scrW <= 0 || scrH <= 0) return -1;
        float[] sp = screenXY(rawX, rawY);
        int bestId = -1;
        float bestD = Float.MAX_VALUE;
        synchronized (RING_LOCK) {
            for (Map.Entry<Integer, float[]> e : RINGS.entrySet()) {
                float[] r = e.getValue();
                float d = (float) Math.hypot(sp[0] - r[0], sp[1] - r[1]);
                if (d <= r[2] * 1.1f + 8f && d < bestD) { bestD = d; bestId = e.getKey(); }
            }
            if (bestId < 0) return -1;
            Integer c = RCOUNT.get(bestId);
            int n = (c == null ? 0 : c) + 1;
            RCOUNT.put(bestId, n);
            if (n == 1) emit("RD " + bestId);
        }
        return bestId;
    }

    private static void obsUp(int ringId) {
        if (ringId < 0) return;
        synchronized (RING_LOCK) {
            Integer c = RCOUNT.get(ringId);
            int n = (c == null ? 0 : c) - 1;
            if (n <= 0) { RCOUNT.remove(ringId); emit("RU " + ringId); }
            else RCOUNT.put(ringId, n);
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
            // Nabız bekçisi: uygulama 3,5 sn susarsa yakalamayı bırak (telefonun dokunmatiği asla kilitli kalmasın).
            Thread wd = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                        Thread g = gThread;
                        if (g != null && g.isAlive() && System.currentTimeMillis() - lastCmd > 3500) grab(false);
                    }
                }
            }, "clicklab-wd");
            wd.setDaemon(true);
            wd.start();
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
        boolean isSub = false;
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
                lastCmd = System.currentTimeMillis();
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
                    } else if (c.equals("SUB")) {
                        isSub = true;
                        evtOut = out;
                        reply(out, "SUBOK " + (evReady ? 1 : 0));
                    } else if (c.equals("DEVMODE") && p.length >= 2) {
                        devMode = Integer.parseInt(p[1]);
                    } else if (c.equals("TESTTAP") && p.length >= 3) {
                        final float tx = Float.parseFloat(p[1]);
                        final float ty = Float.parseFloat(p[2]);
                        POOL.execute(new Runnable() {
                            @Override
                            public void run() {
                                down("TEST", tx, ty);
                                sleepNanos(60000000L);
                                up("TEST");
                            }
                        });
                    } else if (c.equals("GRAB") && p.length >= 2) {
                        grab(p[1].equals("1") || p[1].equals("2"), p[1].equals("2"));
                    } else if (c.equals("RINGCLR")) {
                        synchronized (RING_LOCK) { RINGS.clear(); RCOUNT.clear(); }
                    } else if (c.equals("RING") && p.length >= 5) {
                        synchronized (RING_LOCK) {
                            RINGS.put(Integer.parseInt(p[1]), new float[]{
                                Float.parseFloat(p[2]), Float.parseFloat(p[3]), Float.parseFloat(p[4])});
                        }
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
            if (isSub) {
                if (evtOut != null) evtOut = null;
            } else {
                grab(false);
                stopAll();
            }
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
        Burst old;
        synchronized (BURSTS) { old = BURSTS.get(key); }
        stopBurst(key);
        if (old != null) {
            try { old.join(80); } catch (InterruptedException ignored) { }
        }
        Burst b = new Burst(key, x, y, Math.min(Math.max(cps, 1), 99));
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

    // Gerçek parmaklar 0..7 numaralarını kullanır; enjekte ettiğimiz parmaklar 8'den başlar
    // (aynı numara olursa oyun joystick parmağını enjekte edilen dokunuşla karıştırıp bırakıyordu).
    private static int freeId() {
        int base = gForward ? 0 : 5; // yakalıyken tüm parmaklar bizden: doğal numaralar
        for (int i = base; i < base + 8; i++) {
            boolean used = false;
            for (Ptr p : PTRS) {
                if (p.id == i) {
                    used = true;
                    break;
                }
            }
            if (!used) return i;
        }
        return base + 7;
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

    private static int findRealDev() {
        try {
            int[] ids = InputDevice.getDeviceIds();
            for (int id : ids) {
                InputDevice d = InputDevice.getDevice(id);
                if (d == null) continue;
                if ((d.getSources() & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN && !d.isVirtual()) return id;
            }
        } catch (Throwable t) {
            lastErr = "dev: " + t;
        }
        return -1;
    }

    private static int devIdForInject() {
        // Yakalıyken gerçek akış Android'e gitmiyor: enjekte ettiğimiz parmaklar gerçek dokunmatiğin kimliğini taşısın.
        if (!gForward && devMode != 1) return -1;
        if (realDev == -2) realDev = findRealDev();
        return realDev >= 0 ? realDev : -1;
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
        MotionEvent ev = MotionEvent.obtain(downTime, now, action, n, pp, pc, 0, 0, 1f, 1f, devIdForInject(), 0,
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
        if (ok) {
            okCount++;
            fwdFail = 0;
        } else {
            failCount++;
            // Dokunmatik yakalıyken enjeksiyon çalışmıyorsa telefon kilitlenir: hemen bırak.
            if (gForward && ++fwdFail >= 8) grab(false);
        }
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
        if ((gForward || devMode == 1) && realDev == -2) realDev = findRealDev();
        StringBuilder sb = new StringBuilder("DIAG v").append(VERSION).append(" yol=");
        for (Inj j : INJS) sb.append(j.name).append('/').append(j.arity).append(' ');
        sb.append("ok=").append(okCount).append(" hata=").append(failCount).append(" kabuk=").append(useShell());
        sb.append(" ev=").append(evReady ? evPath + evNote : "kapali:" + evPath);
        sb.append(" izleme=").append(evObs ? "acik" : "kapali").append(" yakala=").append(gForward ? "evet" : "hayir");
        sb.append(" gercek=").append(obsReal).append(" halkaya=").append(obsHits).append(" dusen=").append(obsDrops);
        sb.append(" cihaz=").append(devMode == 1 ? "gercek(" + (realDev == -2 ? "?" : String.valueOf(realDev)) + ")" : "sanal");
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
