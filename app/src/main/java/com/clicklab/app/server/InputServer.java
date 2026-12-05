package com.clicklab.app.server;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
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
        return okCount == 0 && failCount >= 2;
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
