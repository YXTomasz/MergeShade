package com.yxtomasz.mergeshade;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.MotionEvent;

import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 触摸测试记录器（只在 App 设置打开「触摸测试记录」时才会在通知标题旁出现录制按钮）。
 *
 * 录制内容：每个 MotionEvent 的原始坐标/压力/指针、关键状态快照、触摸传导层
 * （Overlay dispatch → 子 View / RowTouch → BounceScrollView intercept/touch → handleMove）、
 * 关键帧（拖动每帧 translation/scroll/overTop/overAccum、回弹每帧 pos/vel）、
 * 函数激活标记（分组展开/折叠、rowDrag、springBack 等）。
 *
 * 日志通过 ConfigProvider 写入 App data：files/touch_logs/touch_时间戳.log
 * （SystemUI 进程没有写 App 私有目录的权限，所以由 App 的 Provider 落盘）。
 * 日志缓冲后在单独线程批量写入，避免在主线程做文件 IPC。
 */
final class TouchTrace {
    private static final String TAG = "MergeShadeTrace";
    private static final Object LOCK = new Object();
    private static final StringBuilder BUFFER = new StringBuilder(128 * 1024);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mergeshade-touch-log");
        t.setDaemon(true);
        return t;
    });
    private static final Runnable FLUSH_TASK = new Runnable() {
        @Override
        public void run() {
            flushAsync();
            if (recording) MAIN.postDelayed(this, 350L);
        }
    };

    private static Context appContext;
    private static WeakReference<BounceScrollView> scrollRef = new WeakReference<>(null);
    private static boolean enabled;
    private static boolean recording;
    private static String fileName;
    private static volatile String savedPath;
    private static long sessionUptime;
    private static long sessionWall;
    private static long seq;
    private static boolean pendingReset;
    private static long lastFrameUptime = -1L;
    /** 连续关键帧（拖动每帧状态/弹簧每帧状态）统一限流到约 15fps，离散触摸事件仍逐条记录。 */
    private static final long FRAME_INTERVAL_MS = 66L;

    private TouchTrace() {
    }

    static void init(Context ctx, boolean on) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            appContext = app != null ? app : ctx;
        }
        enabled = on;
        if (on && appContext != null && fileName != null && !recording) {
            Log.i(TAG, "touch trace available (idle), lastFile=" + fileName + " saved=" + savedPath);
        }
    }

    static void bindScroll(BounceScrollView scrollView) {
        scrollRef = new WeakReference<>(scrollView);
    }

    static boolean isEnabled() {
        return enabled;
    }

    static boolean isRecording() {
        return recording;
    }

    static String currentFileName() {
        return fileName;
    }

    static String savedPath() {
        return savedPath;
    }

    /** 返回切换后的状态：true=正在记录。 */
    static boolean toggle(Context uiContext) {
        if (!enabled) return false;
        if (uiContext != null) init(uiContext, true);
        if (recording) {
            stop();
            return false;
        }
        start();
        return true;
    }

    private static void start() {
        long now = SystemClock.uptimeMillis();
        sessionUptime = now;
        sessionWall = System.currentTimeMillis();
        fileName = "touch_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(new Date(sessionWall)) + ".log";
        savedPath = null;
        seq = 0;
        lastFrameUptime = -1L;
        synchronized (LOCK) {
            BUFFER.setLength(0);
            pendingReset = true;
        }
        recording = true;
        rawLine("t=0ms event=SESSION_START file=" + fileName
                + " wall=" + sessionWall + " uptime=" + now
                + " mode=touch_test_v1");
        Context c = appContext;
        if (c != null) {
            try {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                int screenW = dm.widthPixels;
                int screenH = dm.heightPixels;
                String orient = screenW >= screenH ? "landscape" : "portrait";
                rawLine("t=0ms event=ENV screen=" + screenW + "x" + screenH
                        + " density=" + fmt(dm.density) + " orientation=" + orient
                        + " sdk=" + android.os.Build.VERSION.SDK_INT
                        + " device=" + android.os.Build.MODEL.replace(' ', '_'));
            } catch (Throwable ignored) {
            }
        }
        MAIN.removeCallbacks(FLUSH_TASK);
        MAIN.postDelayed(FLUSH_TASK, 350L);
        Log.i(TAG, "start recording file=" + fileName);
    }

    private static void stop() {
        if (!recording) return;
        ev("SESSION_STOP", "file=" + fileName);
        recording = false;
        MAIN.removeCallbacks(FLUSH_TASK);
        flushAsyncBlocking();
        Log.i(TAG, "stop recording file=" + fileName + " path=" + savedPath);
    }

    static void ev(String event, String fields) {
        if (!recording) return;
        long up = SystemClock.uptimeMillis();
        long t = Math.max(0L, up - sessionUptime);
        BounceScrollView sv = scrollRef.get();
        synchronized (LOCK) {
            BUFFER.append("t=").append(t).append("ms seq=").append(++seq)
                    .append(" event=").append(event);
            if (fields != null && !fields.isEmpty()) BUFFER.append(' ').append(fields);
            if (sv != null) {
                try {
                    BUFFER.append(" scroll={").append(sv.traceState()).append('}');
                } catch (Throwable ignored) {
                }
            }
            BUFFER.append('\n');
            if (BUFFER.length() >= 64 * 1024) {
                submitLocked();
            }
        }
    }

    /** 连续关键帧用：同一时刻只保留一条，约 15fps（66ms 间隔），显著缩短日志体积。 */
    static void frame(String event, String fields) {
        if (!recording) return;
        long now = SystemClock.uptimeMillis();
        if (lastFrameUptime >= 0L && now - lastFrameUptime < FRAME_INTERVAL_MS) return;
        lastFrameUptime = now;
        ev(event, fields);
    }

    private static void rawLine(String line) {
        synchronized (LOCK) {
            BUFFER.append(line).append('\n');
        }
    }

    /** 在持有 LOCK 时把缓冲交给单线程写盘队列。 */
    private static void submitLocked() {
        if (BUFFER.length() == 0) return;
        final String name = fileName;
        final String chunk = BUFFER.toString();
        final boolean reset = pendingReset;
        BUFFER.setLength(0);
        pendingReset = false;
        IO.submit(() -> {
            String p = ConfigBridge.appendTouchLog(appContext, name, chunk, reset);
            if (p != null) savedPath = p;
            else Log.w(TAG, "append touch log failed (reset=" + reset + ", bytes=" + chunk.length() + ")");
        });
    }

    private static void flushAsync() {
        synchronized (LOCK) {
            submitLocked();
        }
    }

    private static void flushAsyncBlocking() {
        synchronized (LOCK) {
            submitLocked();
        }
        try {
            Future<?> done = IO.submit(() -> { });
            done.get(2000L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    static String actionName(int action) {
        switch (action) {
            case MotionEvent.ACTION_DOWN: return "DOWN";
            case MotionEvent.ACTION_UP: return "UP";
            case MotionEvent.ACTION_MOVE: return "MOVE";
            case MotionEvent.ACTION_CANCEL: return "CANCEL";
            case MotionEvent.ACTION_POINTER_DOWN: return "PTR_DOWN";
            case MotionEvent.ACTION_POINTER_UP: return "PTR_UP";
            case MotionEvent.ACTION_OUTSIDE: return "OUTSIDE";
            default: return "OTHER_" + action;
        }
    }

    /** 一个紧凑、包含所有关键触摸参数的 MotionEvent 描述。 */
    static String motion(MotionEvent ev) {
        if (ev == null) return "motion=null";
        StringBuilder sb = new StringBuilder(160);
        sb.append("action=").append(actionName(ev.getActionMasked()))
                .append(" rawAction=").append(ev.getAction())
                .append(" pointers=").append(ev.getPointerCount())
                .append(" rawX=").append(fmt(ev.getRawX()))
                .append(" rawY=").append(fmt(ev.getRawY()))
                .append(" x=").append(fmt(ev.getX()))
                .append(" y=").append(fmt(ev.getY()));
        for (int i = 0; i < ev.getPointerCount(); i++) {
            float rx, ry;
            try {
                rx = ev.getRawX(i);
                ry = ev.getRawY(i);
            } catch (Throwable t) {
                rx = ev.getRawX();
                ry = ev.getRawY();
            }
            sb.append(" p").append(i).append("{id=").append(ev.getPointerId(i))
                    .append(",x=").append(fmt(ev.getX(i)))
                    .append(",y=").append(fmt(ev.getY(i)))
                    .append(",rx=").append(fmt(rx))
                    .append(",ry=").append(fmt(ry))
                    .append(",p=").append(fmt(ev.getPressure(i)))
                    .append(",s=").append(fmt(ev.getSize(i)))
                    .append(",tool=").append(ev.getToolType(i)).append('}');
        }
        sb.append(" pressure=").append(fmt(ev.getPressure()))
                .append(" size=").append(fmt(ev.getSize()))
                .append(" edge=").append(ev.getEdgeFlags())
                .append(" flags=").append(ev.getFlags())
                .append(" source=").append(ev.getSource())
                .append(" downTime=").append(ev.getDownTime())
                .append(" eventTime=").append(ev.getEventTime());
        return sb.toString();
    }

    static String fmt(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return String.valueOf(v);
        return String.format(Locale.US, "%.1f", v);
    }
}
