package com.zylong.clicker;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * 无障碍服务：负责悬浮球（取点）、控制面板、以及按间隔重复派发点击手势。
 *
 * 点击用 AccessibilityService#dispatchGesture，坐标是绝对屏幕像素。
 */
public class ClickService extends AccessibilityService {

    private static ClickService instance;

    private WindowManager wm;

    private View ball;
    private WindowManager.LayoutParams ballLp;
    private int ballSize = 0;

    private View panel;
    private WindowManager.LayoutParams panelLp;

    private TextView toggleBtn;
    private WindowManager.LayoutParams toggleLp;

    private TextView intervalLabel;
    private TextView delayLabel;
    private TextView pointsLabel;

    private static final int MAX_POINTS = 5;
    private static final int[] POINT_COLORS = {
            0xFFFF3B30, 0xFF34C759, 0xFF0A84FF, 0xFFFF9F0A, 0xFFBF5AF2
    };

    /** 每个点是 {x, y, 点完这个点后等待的毫秒数} */
    private final List<int[]> points = new ArrayList<>();
    private final List<View> markers = new ArrayList<>();
    private int intervalMs = 500;          // 默认间隔：新取的点用它
    private int delaySec = 0;
    private boolean showMarkers = true;
    private boolean loopMode = true;       // 一轮走完后是否重来

    private boolean running = false;      // 真的在点
    private boolean started = false;      // 从按下开始到停止（含倒计时）
    private int session = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private int waitOf(int[] p) {
        return p.length > 2 && p[2] > 0 ? p[2] : intervalMs;
    }

    /**
     * 顺序执行：点第 i 个点 → 等它自己的间隔 → 走下一个。
     * 不会像之前那样 1→2→3 高频循环轰炸，每个点都能单独设"点完等多久"。
     */
    private void stepTo(final int index) {
        if (!running) return;
        if (points.isEmpty()) {
            stopClicking();
            return;
        }

        final int i = index % points.size();
        final int[] p = points.get(i);
        click(p[0], p[1]);

        final boolean last = (i == points.size() - 1);
        final int wait = Math.max(30, waitOf(p));

        if (last && !loopMode) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!running) return;
                    toast("一轮完成，已停止");
                    stopClicking();
                }
            }, wait);
            return;
        }

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                stepTo(i + 1);
            }
        }, wait);
    }

    public static ClickService get() {
        return instance;
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        loadSettings();

        if (!canOverlay()) {
            toast("请先授予「显示在其他应用上层」权限");
            return;
        }
        addBall();
        addToggle();
        refreshMarkers();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不需要监听事件
    }

    @Override
    public void onInterrupt() {
        stopClicking();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        instance = null;
        super.onDestroy();
    }

    private void cleanup() {
        running = false;
        session++;
        handler.removeCallbacksAndMessages(null);
        clearMarkers();
        try { if (toggleBtn != null) { wm.removeView(toggleBtn); toggleBtn = null; } } catch (Exception ignored) {}
        try { if (panel != null) { wm.removeView(panel); panel = null; } } catch (Exception ignored) {}
        try { if (ball != null) { wm.removeView(ball); ball = null; } } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("clicker", MODE_PRIVATE);
    }

    private int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    private int screenW() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    private int screenH() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    private int statusBarHeight() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Exception ignored) {
        }
        return dp(24);
    }

    private int overlayType() {
        return Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private boolean canOverlay() {
        return Settings.canDrawOverlays(this);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private TextView label(String text, float sizeSp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setPadding(dp(4), dp(2), dp(4), dp(2));
        return t;
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinHeight(dp(36));
        b.setMinWidth(0);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    // ------------------------------------------------------------------
    // 悬浮球
    // ------------------------------------------------------------------

    private void addBall() {
        if (ball != null) return;

        final int size = dp(56);
        ballSize = size;
        TextView b = new TextView(this);
        b.setText("点");
        b.setTextColor(Color.WHITE);
        b.setTextSize(17);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCC3B6EF0);
        b.setBackground(bg);

        ballLp = new WindowManager.LayoutParams(
                size, size,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.START;
        ballLp.x = dp(12);
        ballLp.y = dp(200);

        b.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            long downT;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = ballLp.x;
                        startY = ballLp.y;
                        downT = System.currentTimeMillis();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        ballLp.x = clamp((int) (startX + (e.getRawX() - downX)), 0,
                                Math.max(0, screenW() - size));
                        ballLp.y = clamp((int) (startY + (e.getRawY() - downY)), statusBarHeight(),
                                Math.max(0, screenH() - size));
                        try { wm.updateViewLayout(ball, ballLp); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        float moved = Math.abs(e.getRawX() - downX) + Math.abs(e.getRawY() - downY);
                        if (moved < dp(10) && System.currentTimeMillis() - downT < 400) {
                            togglePanel();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        ball = b;
        try {
            wm.addView(ball, ballLp);
        } catch (Exception e) {
            toast("悬浮球创建失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 控制面板
    // ------------------------------------------------------------------

    private void togglePanel() {
        if (panel != null) {
            hidePanel();
        } else {
            showPanel();
        }
    }

    private void showPanel() {
        if (panel != null) return;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0xF21B1B22);
        root.setBackground(bg);
        root.setPadding(dp(12), dp(10), dp(12), dp(12));

        // 标题
        LinearLayout head = row();
        TextView title = label("连点器", 15, Color.WHITE);
        LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(title, titleLp);
        head.addView(btn("收起", new View.OnClickListener() {
            @Override public void onClick(View v) { hidePanel(); }
        }));
        root.addView(head);

        // 默认间隔（新取的点用这个值）
        LinearLayout r1 = row();
        r1.addView(label("默认间隔", 13, 0xFFB9B9C4));
        r1.addView(btn("−100", new View.OnClickListener() {
            @Override public void onClick(View v) { changeInterval(-100); }
        }));
        intervalLabel = label(intervalMs + " ms", 14, Color.WHITE);
        intervalLabel.setMinWidth(dp(64));
        intervalLabel.setGravity(Gravity.CENTER);
        r1.addView(intervalLabel);
        r1.addView(btn("+100", new View.OnClickListener() {
            @Override public void onClick(View v) { changeInterval(100); }
        }));
        root.addView(r1);

        // 每个点自己的间隔
        for (int i = 0; i < points.size(); i++) {
            final int idx = i;
            LinearLayout rp = row();
            rp.addView(label(String.valueOf(i + 1), 13, POINT_COLORS[i % POINT_COLORS.length]));
            rp.addView(btn("−100", new View.OnClickListener() {
                @Override public void onClick(View v) { changePointWait(idx, -100); }
            }));
            TextView val = label(waitOf(points.get(i)) + " ms", 13, Color.WHITE);
            val.setMinWidth(dp(70));
            val.setGravity(Gravity.CENTER);
            rp.addView(val);
            rp.addView(btn("+100", new View.OnClickListener() {
                @Override public void onClick(View v) { changePointWait(idx, 100); }
            }));
            root.addView(rp);
        }

        // 延迟
        LinearLayout r2 = row();
        r2.addView(label("延迟", 13, 0xFFB9B9C4));
        r2.addView(btn("−1", new View.OnClickListener() {
            @Override public void onClick(View v) { changeDelay(-1); }
        }));
        delayLabel = label(delaySec + " s", 14, Color.WHITE);
        delayLabel.setMinWidth(dp(64));
        delayLabel.setGravity(Gravity.CENTER);
        r2.addView(delayLabel);
        r2.addView(btn("+1", new View.OnClickListener() {
            @Override public void onClick(View v) { changeDelay(1); }
        }));
        root.addView(r2);

        // 点击点
        LinearLayout r3 = row();
        r3.addView(btn("取点", new View.OnClickListener() {
            @Override public void onClick(View v) { takePoint(); }
        }));
        r3.addView(btn("删末", new View.OnClickListener() {
            @Override public void onClick(View v) { deleteLastPoint(); }
        }));
        r3.addView(btn("清空", new View.OnClickListener() {
            @Override public void onClick(View v) {
                points.clear();
                saveSettings();
                refreshMarkers();
                hidePanel();
                showPanel();
            }
        }));
        pointsLabel = label("", 12, 0xFF8F8F9C);
        LinearLayout.LayoutParams plp =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(6);
        r3.addView(pointsLabel, plp);
        root.addView(r3);

        // 循环 + 标记开关
        LinearLayout r4 = row();
        r4.addView(btn(loopMode ? "循环：开" : "循环：关", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleLoop(); }
        }));
        r4.addView(btn(showMarkers ? "标记：开" : "标记：关", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleMarkers(); }
        }));
        root.addView(r4);

        // 开始
        Button start = btn("开始连点", new View.OnClickListener() {
            @Override public void onClick(View v) { startClicking(); }
        });
        start.setTextSize(15);
        start.setMinHeight(dp(46));
        root.addView(start);

        refreshPointsLabel();

        int panelWidth = Math.min(dp(310),
                getResources().getDisplayMetrics().widthPixels - dp(32));
        int maxHeight = getResources().getDisplayMetrics().heightPixels - dp(170);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));

        // 先量一下内容高度：比屏幕矮就刚好，比屏幕高就限制高度并可滚动
        root.measure(View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int contentHeight = root.getMeasuredHeight();
        int panelHeight = Math.min(contentHeight > 0 ? contentHeight : dp(420), maxHeight);

        panelLp = new WindowManager.LayoutParams(
                panelWidth,
                panelHeight,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;

        int savedPanelX = prefs().getInt("panelX", -1);
        int savedPanelY = prefs().getInt("panelY", -1);
        panelLp.x = savedPanelX >= 0
                ? clamp(savedPanelX, 0, Math.max(0, screenW() - panelWidth))
                : Math.max(0, (screenW() - panelWidth) / 2);
        panelLp.y = savedPanelY >= 0
                ? clamp(savedPanelY, statusBarHeight(), Math.max(0, screenH() - panelHeight))
                : Math.max(statusBarHeight(), screenH() - panelHeight - dp(90));

        attachPanelDrag(head);

        panel = scroll;
        try {
            wm.addView(panel, panelLp);
        } catch (Exception e) {
            panel = null;
            toast("面板创建失败：" + e.getMessage());
        }
    }

    /** 拖动标题栏即可移动面板（位置会记住） */
    private void attachPanelDrag(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = panelLp.x;
                        startY = panelLp.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved) {
                            float d = Math.abs(e.getRawX() - downX) + Math.abs(e.getRawY() - downY);
                            if (d < dp(6)) return true;
                            moved = true;
                        }
                        panelLp.x = clamp((int) (startX + (e.getRawX() - downX)), 0,
                                Math.max(0, screenW() - panelLp.width));
                        panelLp.y = clamp((int) (startY + (e.getRawY() - downY)), 0,
                                Math.max(0, screenH() - panelLp.height));
                        try { wm.updateViewLayout(panel, panelLp); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            prefs().edit().putInt("panelX", panelLp.x)
                                    .putInt("panelY", panelLp.y).apply();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void hidePanel() {
        if (panel == null) return;
        try { wm.removeView(panel); } catch (Exception ignored) {}
        panel = null;
    }

    private void changeInterval(int delta) {
        intervalMs += delta;
        if (intervalMs < 50) intervalMs = 50;
        if (intervalMs > 3000) intervalMs = 3000;
        if (intervalLabel != null) intervalLabel.setText(intervalMs + " ms");
        saveSettings();
    }

    private void changePointWait(int index, int delta) {
        if (index < 0 || index >= points.size()) return;
        int[] p = points.get(index);
        int w = waitOf(p) + delta;
        if (w < 50) w = 50;
        if (w > 5000) w = 5000;
        if (p.length < 3) {
            points.set(index, new int[]{p[0], p[1], w});
        } else {
            p[2] = w;
        }
        saveSettings();
        hidePanel();
        showPanel();
    }

    private void toggleLoop() {
        loopMode = !loopMode;
        saveSettings();
        hidePanel();
        showPanel();
        toast(loopMode ? "循环：一轮结束后重来" : "循环：只走一轮就停");
    }

    private void changeDelay(int delta) {
        delaySec += delta;
        if (delaySec < 0) delaySec = 0;
        if (delaySec > 60) delaySec = 60;
        if (delayLabel != null) delayLabel.setText(delaySec + " s");
        saveSettings();
    }

    private void takePoint() {
        if (ball == null || ballLp == null) return;
        if (points.size() >= MAX_POINTS) {
            toast("最多 " + MAX_POINTS + " 个点，先「删末」或「清空」");
            return;
        }
        int cx = ballLp.x + ballSize / 2;
        int cy = ballLp.y + ballSize / 2;
        points.add(new int[]{cx, cy, intervalMs});
        saveSettings();
        refreshMarkers();
        hidePanel();
        showPanel();
        toast("已记录点 " + points.size() + "：" + cx + ", " + cy);
    }

    private void deleteLastPoint() {
        if (points.isEmpty()) {
            toast("还没有点");
            return;
        }
        points.remove(points.size() - 1);
        saveSettings();
        refreshMarkers();
        hidePanel();
        showPanel();
    }

    private void toggleMarkers() {
        showMarkers = !showMarkers;
        saveSettings();
        refreshMarkers();
        hidePanel();
        showPanel();
        toast(showMarkers ? "点位标记已显示" : "点位标记已隐藏");
    }

    /** 把每个点画成一个带编号的圆圈（不可触摸，不会挡住点击） */
    private void refreshMarkers() {
        clearMarkers();
        if (!showMarkers || started || wm == null) return;

        for (int i = 0; i < points.size(); i++) {
            int[] p = points.get(i);
            int color = POINT_COLORS[i % POINT_COLORS.length];
            int size = dp(34);

            TextView v = new TextView(this);
            v.setText(String.valueOf(i + 1));
            v.setTextColor(Color.WHITE);
            v.setTextSize(13);
            v.setGravity(Gravity.CENTER);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor((color & 0x00FFFFFF) | 0x33000000);
            bg.setStroke(dp(2), color);
            v.setBackground(bg);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    size, size,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = p[0] - size / 2;
            lp.y = p[1] - size / 2;

            try {
                wm.addView(v, lp);
                markers.add(v);
            } catch (Exception ignored) {
            }
        }
    }

    private void clearMarkers() {
        for (int i = 0; i < markers.size(); i++) {
            try { wm.removeView(markers.get(i)); } catch (Exception ignored) {}
        }
        markers.clear();
    }

    private void refreshPointsLabel() {
        if (pointsLabel == null) return;
        if (points.isEmpty()) {
            pointsLabel.setText("还没取点");
        } else {
            pointsLabel.setText("已取 " + points.size() + "/" + MAX_POINTS);
        }
    }

    // ------------------------------------------------------------------
    // 开始 / 停止
    // ------------------------------------------------------------------

    private void startClicking() {
        if (points.isEmpty()) {
            toast("请先把悬浮球拖到目标位置，再点「取当前点」");
            return;
        }
        hidePanel();
        clearMarkers();          // 点起来的时候把标记收起来，免得挡着看
        if (ball != null) ball.setVisibility(View.GONE);

        started = true;
        updateToggleLook();

        running = false;
        final int my = ++session;
        handler.removeCallbacksAndMessages(null);

        if (delaySec > 0) toast(delaySec + " 秒后开始");

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (my != session) return;
                if (points.isEmpty()) return;
                running = true;
                stepTo(0);
            }
        }, delaySec * 1000L);
    }

    private void stopClicking() {
        session++;
        running = false;
        started = false;
        handler.removeCallbacksAndMessages(null);
        updateToggleLook();
        if (ball != null) ball.setVisibility(View.VISIBLE);
        refreshMarkers();
    }

    // ------------------------------------------------------------------
    // 一键开关（常驻小圆钮：▶ 开始 / ■ 停止），可拖动
    // ------------------------------------------------------------------

    private void addToggle() {
        if (toggleBtn != null) return;

        final int size = dp(46);
        TextView t = new TextView(this);
        t.setText("▶");
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        t.setGravity(Gravity.CENTER);
        t.setBackground(roundBg(0xDD1F9D55, size / 2));

        int savedX = prefs().getInt("toggleX", -1);
        int savedY = prefs().getInt("toggleY", -1);

        toggleLp = new WindowManager.LayoutParams(
                size, size,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        toggleLp.gravity = Gravity.TOP | Gravity.START;
        toggleLp.x = savedX >= 0 ? clamp(savedX, 0, Math.max(0, screenW() - size)) : dp(76);
        toggleLp.y = savedY >= 0 ? clamp(savedY, 0, Math.max(0, screenH() - size)) : dp(200);

        t.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            long downT;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = toggleLp.x;
                        startY = toggleLp.y;
                        downT = System.currentTimeMillis();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        toggleLp.x = clamp((int) (startX + (e.getRawX() - downX)), 0,
                                Math.max(0, screenW() - size));
                        toggleLp.y = clamp((int) (startY + (e.getRawY() - downY)), statusBarHeight(),
                                Math.max(0, screenH() - size));
                        try { wm.updateViewLayout(toggleBtn, toggleLp); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        float moved = Math.abs(e.getRawX() - downX) + Math.abs(e.getRawY() - downY);
                        if (moved < dp(10) && System.currentTimeMillis() - downT < 400) {
                            if (started) stopClicking(); else startClicking();
                        } else {
                            prefs().edit().putInt("toggleX", toggleLp.x)
                                    .putInt("toggleY", toggleLp.y).apply();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        toggleBtn = t;
        try {
            wm.addView(toggleBtn, toggleLp);
        } catch (Exception e) {
            toggleBtn = null;
        }
        updateToggleLook();
    }

    private void updateToggleLook() {
        if (toggleBtn == null) return;
        toggleBtn.setText(started ? "■" : "▶");
        toggleBtn.setBackground(roundBg(started ? 0xDDD93025 : 0xDD1F9D55, dp(23)));
    }

    private GradientDrawable roundBg(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setCornerRadius(radius);
        bg.setColor(color);
        return bg;
    }

    // ------------------------------------------------------------------
    // 点击
    // ------------------------------------------------------------------

    private void click(int x, int y) {
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 40);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();
            dispatchGesture(gesture, null, null);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 设置持久化
    // ------------------------------------------------------------------

    private void loadSettings() {
        try {
            intervalMs = getSharedPreferences("clicker", MODE_PRIVATE).getInt("interval", 100);
            delaySec = getSharedPreferences("clicker", MODE_PRIVATE).getInt("delay", 0);
            showMarkers = getSharedPreferences("clicker", MODE_PRIVATE).getBoolean("showMarkers", true);
            loopMode = getSharedPreferences("clicker", MODE_PRIVATE).getBoolean("loop", true);
            String json = getSharedPreferences("clicker", MODE_PRIVATE).getString("points", "[]");
            points.clear();
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length() && i < MAX_POINTS; i++) {
                JSONArray p = arr.getJSONArray(i);
                points.add(new int[]{p.getInt(0), p.getInt(1), p.optInt(2, intervalMs)});
            }
        } catch (Exception ignored) {
        }
    }

    private void saveSettings() {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < points.size(); i++) {
                int[] p = points.get(i);
                JSONArray o = new JSONArray();
                o.put(p[0]);
                o.put(p[1]);
                o.put(waitOf(p));
                arr.put(o);
            }
            getSharedPreferences("clicker", MODE_PRIVATE).edit()
                    .putInt("interval", intervalMs)
                    .putInt("delay", delaySec)
                    .putBoolean("showMarkers", showMarkers)
                    .putBoolean("loop", loopMode)
                    .putString("points", arr.toString())
                    .apply();
        } catch (Exception ignored) {
        }
    }
}
