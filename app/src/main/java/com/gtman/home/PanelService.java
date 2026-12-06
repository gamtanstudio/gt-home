package com.gtman.home;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.net.Uri;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 싼슬라 패널: 네비(전체 화면) 위에 떠 있는 오른쪽 유리 패널.
 * 접근성 서비스의 오버레이 창을 써서, 네비가 앞에 있을 때만 보이고
 * 다른 앱(360 카메라 등)이 뜨면 자동으로 숨는다.
 */
public class PanelService extends AccessibilityService {

    static PanelService inst;

    static final int MODE_FULL = 0, MODE_MINI = 1, MODE_WEB = 2, MODE_BUBBLE = 3, MODE_STRIP = 4;

    private static final int GLASS = Color.parseColor("#E6111620");
    private static final int CARD = Color.parseColor("#1AFFFFFF");
    private static final int DIM = Color.parseColor("#9AA3B5");

    private static final String SB_URL = "https://sdjhvtljrzkvniwdtwir.supabase.co";
    private static final String SB_KEY = "sb_publishable_qoIwl7-UfHB2L3LsqnCu-g_t-_6B53R";
    private static final String BUCKET = "frame-photos";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private FrameLayout root;
    private boolean attached = false;
    private int mode = MODE_FULL;

    private ImageView photoA, photoB;
    private boolean showA = true;
    private int photoIdx = -1;
    private final List<Object> photos = new ArrayList<>();
    private WebView web;

    // 지금 재생 중인 곡
    private MediaController ctrl;
    private TextView mTitle, mArtist, mPlay, mFav;
    static final String GT_PKG = "com.gtman.browser";
    static final ComponentName GT_MUSIC = new ComponentName(GT_PKG, "com.gtman.browser.MusicActivity");
    private ImageView mArt;

    // ------------------------------------------------------------------
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private SharedPreferences prefs() { return getSharedPreferences("gthome", MODE_PRIVATE); }

    @Override
    protected void onServiceConnected() {
        inst = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (!prefs().getBoolean("dock_v1", false))   // 7.9: 패널 대신 네비 + 아래 버튼 줄로 한 번 바꿔 둠
            prefs().edit().putBoolean("dock_v1", true).putString("layout", "float").apply();
        loadPhotos();
        setupMedia();
        startAuto();
        ui.post(syncTick);
        ui.postDelayed(slideTick, interval());
    }

    @Override
    public boolean onUnbind(Intent intent) {
        hidePanel();
        hideDock();
        ui.removeCallbacksAndMessages(null);
        inst = null;
        return super.onUnbind(intent);
    }

    @Override public void onInterrupt() { }

    // ------------------------------------------------------------------
    // 언제 보일지: 네비가 맨 앞이거나 싼슬라 홈일 때만
    // ------------------------------------------------------------------

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) { checkSplit(); checkKeyboard(); checkShade(); return; }
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = e.getPackageName();
        if (p == null) return;
        String pkg = p.toString();
        if (MediaListener.isPhone(pkg) && !pkg.equals("com.android.systemui")) {
            StringBuilder sb = new StringBuilder();
            for (CharSequence cs : e.getText()) if (cs != null) sb.append(cs).append(' ');
            String txt = sb.toString().trim();
            if (!txt.isEmpty()) { MediaListener.callText = txt; MediaListener.callAt = System.currentTimeMillis(); }
        }
        if (pkg.equals("com.android.systemui")) checkShade();
        if (pkg.equals("com.android.systemui") || pkg.contains("inputmethod") || pkg.contains("keyboard")
                || pkg.equals(defaultIme())) return;
        if (splitLayout(this)) { onSplitEvent(pkg, e.getClassName()); return; }
        if (pkg.equals(getPackageName())) {
            // 싼슬라 자신의 패널·영상 창 같은 건 무시하고, 홈 화면일 때만 판단
            CharSequence cls = e.getClassName();
            if (cls == null || !cls.toString().endsWith("MainActivity")) return;
            // 홈 버튼으로 싼슬라 홈이 잠깐 지나갈 때는 패널을 내리지 않음 (영상이 끊기지 않게).
            // 설정·앱 고르기 화면은 열 때 따로 숨김.
            if (MainActivity.otherScreen) { hidePanel(); navFront = false; updateDock(); return; }
            navFront = false; updateDock();
            wantShow = true;
            if (!keyboardUp) showPanel();
            return;
        }
        lastPkg = pkg;
        if (splitting || inSplit()) { wantShow = false; hidePanel(); updateDock(); return; } // 반반 화면일 땐 패널 숨김
        ComponentName nav = navApp(this);
        boolean isNavOrHome = (nav != null && pkg.equals(nav.getPackageName())) || pkg.equals(getPackageName());
        if (!isNavOrHome && !isBigWindow(pkg, e.getClassName())) return; // 볼륨 창 같은 작은 팝업은 무시
        boolean show = (nav != null && pkg.equals(nav.getPackageName()))
                || (pkg.equals(getPackageName()) && MainActivity.homeMode);
        wantShow = show;
        navFront = nav != null && pkg.equals(nav.getPackageName());
        updateDock();
        if (show && !keyboardUp) showPanel(); else hidePanel();
    }

    /** 그 앱이 화면 대부분을 덮는 진짜 화면(액티비티 또는 큰 창)인지 */
    private boolean isBigWindow(String pkg, CharSequence cls) {
        if (cls != null) {
            try { getPackageManager().getActivityInfo(new ComponentName(pkg, cls.toString()), 0); return true; }
            catch (Exception ignored) { }
        }
        try {
            int area = screenW() * screenH();
            android.graphics.Rect r = new android.graphics.Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null) continue;
                if (!pkg.equals(root.getPackageName().toString())) continue;
                w.getBoundsInScreen(r);
                if ((long) r.width() * r.height() > area * 0.5) return true;
            }
            return false;
        } catch (Exception e) {
            return true; // 모르면 안전하게 숨김
        }
    }

    // 키보드가 올라오면 잠깐 숨었다가, 내려가면 다시 나타남
    private boolean wantShow = false, keyboardUp = false;

    private String lastPkg = "";

    // 반반이 끝나고 네비만 남으면 패널을 다시 띄움
    private void checkSplit() {
        if (splitLayout(this)) { if (pill != null && inSplit() != pillSplit) showPill(); return; }
        boolean now = inSplit();
        if (now == wasSplit) return;
        wasSplit = now;
        ui.postDelayed(this::updateDock, 300);
        if (now) { wantShow = false; hidePanel(); return; }
        if (splitting) return;
        ComponentName nav = navApp(this);
        if (nav != null && nav.getPackageName().equals(lastPkg)) {
            wantShow = true;
            ui.postDelayed(() -> { if (wantShow && !keyboardUp && !inSplit()) showPanel(); }, 400);
        }
    }

    /** 위에서 내리는 빠른 설정 창이 내려와 있으면 버튼 줄을 숨김 (겹쳐 보이지 않게) */
    private boolean shadeDown = false;
    private void checkShade() {
        boolean down = false;
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) continue;
                w.getBoundsInScreen(r);
                if (r.height() < screenH() / 3) continue;
                android.view.accessibility.AccessibilityNodeInfo n = w.getRoot();
                if (n == null) continue;
                CharSequence wp = n.getPackageName();
                if (wp != null && wp.toString().equals("com.android.systemui")) { down = true; break; }
            }
        } catch (Exception ignored) { }
        if (down == shadeDown) return;
        shadeDown = down;
        updateDock();
    }

    private void checkKeyboard() {
        boolean up = false;
        android.graphics.Rect ime = new android.graphics.Rect();
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    up = true; w.getBoundsInScreen(ime); break; }
            }
        } catch (Exception ignored) { }
        // 패널 안(유튜브·인터넷)에서 글자를 치는 중이면 패널을 숨기지 않고, 키보드 위까지만 줄임
        if (up && attached && mode == MODE_WEB && root != null && root.hasWindowFocus()) {
            typingInPanel = true;
            keyboardUp = false;
            if (ime.top > lp.y + dp(120)) {
                lp.height = ime.top - lp.y - dp(8);
                try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            }
            return;
        }
        if (!up && typingInPanel) {
            typingInPanel = false;
            if (attached) {
                int keepW = lp.width, keepX = lp.x;
                makeParams();
                lp.width = keepW; lp.x = keepX;
                try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            }
            return;
        }
        if (up == keyboardUp) return;
        keyboardUp = up;
        updateDock();
        if (up) hidePanel();
        else if (wantShow) ui.postDelayed(() -> { if (!keyboardUp && wantShow) showPanel(); }, 300);
    }
    private boolean typingInPanel = false;

    private String defaultIme() {
        try {
            String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (s != null && s.contains("/")) return s.substring(0, s.indexOf('/'));
        } catch (Exception ignored) { }
        return "";
    }

    void showPanel() {
        if (prefs().getBoolean("panel_off", false) || splitLayout(this)) { hidePanel(); return; }
        if (attached) return;
        mode = MODE_BUBBLE;   // 패널 없이 동그란 사진만 (아래 버튼 줄은 따로)
        build();
        try { wm.addView(root, lp); attached = true; } catch (Exception ignored) { }
    }

    void hidePanel() {
        hideBubbleMenu();
        exitVideoFull(true);
        parkWeb();
        if (!attached) return;
        try { wm.removeView(root); } catch (Exception ignored) { }
        attached = false;
    }

    void rebuild() {
        if (sideHost != null && splitLayout(this)) { buildSide(); return; }
        boolean was = attached;
        hidePanel();
        if (was) showPanel();
    }

    // ------------------------------------------------------------------
    // 창 크기
    // ------------------------------------------------------------------

    private int screenW() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm.widthPixels;
    }

    private int screenH() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm.heightPixels;
    }

    private int statusBarH() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private int panelWidth() {
        if (mode == MODE_MINI) return dp(124);
        int def = Math.round(screenW() * (mode == MODE_WEB ? 0.42f : 0.32f));
        int w = prefs().getInt(mode == MODE_WEB ? "web_w" : "panel_w", def);
        return clampW(w);
    }

    private int clampW(int w) {
        return Math.max(dp(300), Math.min(w, Math.round(screenW() * 0.65f)));
    }

    /** 동그라미·곡명 막대 위치: 처음엔 오른쪽 아래, 끌어서 옮기면 그 자리 기억 */
    private int floatY(int h, int top) {
        int bottom = prefs().getInt("float_bottom", screenH() - dp(prefs().getInt("bottom_gap", 84)));
        return Math.max(top, Math.min(bottom - h, screenH() - h));
    }

    private void makeParams() {
        int top = statusBarH();
        lp = new WindowManager.LayoutParams(
                panelWidth(), screenH() - top - dp(prefs().getInt("top_gap", 72)) - dp(prefs().getInt("bottom_gap", 84)),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (mode == MODE_WEB ? 0 : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = dp(prefs().getInt("right_gap", 72));   // 네이버 오른쪽 버튼·속도 표시가 보이게
        lp.y = top + dp(prefs().getInt("top_gap", 72));
        if (mode == MODE_STRIP) {
            lp.width = dp(330);
            lp.height = dp(62);
            lp.x = dp(prefs().getInt("right_gap", 72));
            lp.y = floatY(lp.height, top);
            return;
        }
        if (mode == MODE_BUBBLE) {   // 조금 큰 동그란 사진: 처음엔 오른쪽 가운데, 끌어서 옮기면 그 자리 기억
            int sz = bubbleSize();
            lp.width = sz;
            lp.height = sz;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = Math.max(0, Math.min(prefs().getInt("bub_x", screenW() - sz - dp(24)), screenW() - sz));
            lp.y = Math.max(top, Math.min(prefs().getInt("bub_y", Math.round(screenH() * 0.40f)), screenH() - sz));
        }
    }

    // ------------------------------------------------------------------
    // 화면 만들기
    // ------------------------------------------------------------------

    private void build() {
        makeParams();
        if (mode != MODE_WEB) parkWeb();
        root = new FrameLayout(this);
        if (mode == MODE_BUBBLE) { root.addView(buildBubble(), new FrameLayout.LayoutParams(-1, -1)); return; }
        if (mode == MODE_STRIP) { root.addView(buildStrip(), new FrameLayout.LayoutParams(-1, -1)); return; }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(row, new FrameLayout.LayoutParams(-1, -1));

        // 왼쪽 손잡이 (끌어서 폭 조절)
        FrameLayout handle = new FrameLayout(this);
        View pill = new View(this);
        GradientDrawable pg = new GradientDrawable();
        pg.setColor(Color.parseColor("#88FFFFFF"));
        pg.setCornerRadius(dp(3));
        pill.setBackground(pg);
        handle.addView(pill, new FrameLayout.LayoutParams(dp(6), dp(80), Gravity.CENTER));
        row.addView(handle, new LinearLayout.LayoutParams(mode == MODE_MINI ? dp(10) : dp(26), -1));
        if (mode != MODE_MINI) handle.setOnTouchListener(dragger);
        else pill.setVisibility(View.GONE);

        FrameLayout glass = new FrameLayout(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(GLASS);
        gb.setCornerRadius(dp(24));
        gb.setStroke(1, Color.parseColor("#22FFFFFF"));
        glass.setBackground(gb);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, -1, 1f);
        glp.setMargins(0, dp(10), dp(10), dp(10));
        row.addView(glass, glp);

        if (mode == MODE_MINI) glass.addView(buildMini(), new FrameLayout.LayoutParams(-1, -1));
        else if (mode == MODE_WEB) glass.addView(buildWeb(), new FrameLayout.LayoutParams(-1, -1));
        else glass.addView(buildFull(), new FrameLayout.LayoutParams(-1, -1));
    }

    private final View.OnTouchListener dragger = new View.OnTouchListener() {
        float startX; int startW;
        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = e.getRawX(); startW = lp.width; return true;
                case MotionEvent.ACTION_MOVE:
                    lp.width = clampW(startW - Math.round(e.getRawX() - startX));
                    try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    prefs().edit().putInt(mode == MODE_WEB ? "web_w" : "panel_w", lp.width).apply();
                    return true;
            }
            return false;
        }
    };

    // ---------- A: 기본 패널 ----------
    private View buildFull() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(14), dp(14), dp(10));

        col.addView(buildPhotoCard(), new LinearLayout.LayoutParams(-1, 0, 4.2f));

        View media = buildMedia();
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(12);
        col.addView(media, mlp);

        LinearLayout quick = new LinearLayout(this);
        TextView br = chip("🌐  싼슬라브라우저", v -> openWeb(prefs().getString("web_home", "https://m.naver.com/")));
        br.setTextSize(13);
        br.setSingleLine(true);
        br.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quick.addView(br, new LinearLayout.LayoutParams(0, -2, 1f));
        if (resolve(this, GT_MUSIC.flattenToString()) != null) {
            View qs = new View(this);
            quick.addView(qs, new LinearLayout.LayoutParams(dp(10), 1));
            TextView gm = chip("🎵  GT 뮤직", v -> launchFull(this, GT_MUSIC));
            gm.setTextSize(13);
            gm.setSingleLine(true);
            quick.addView(gm, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.topMargin = dp(10);
        col.addView(quick, qlp);

        LinearLayout go = new LinearLayout(this);
        TextView gh = chip("🏠  집", v -> goPlace("home"));
        gh.setTextSize(13);
        go.addView(gh, new LinearLayout.LayoutParams(0, -2, 1f));
        View sp2 = new View(this);
        go.addView(sp2, new LinearLayout.LayoutParams(dp(10), 1));
        TextView gs = chip("📷  사진관", v -> goPlace("studio"));
        gs.setTextSize(13);
        go.addView(gs, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams glp2 = new LinearLayout.LayoutParams(-1, -2);
        glp2.topMargin = dp(8);
        col.addView(go, glp2);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        PackageManager pm = getPackageManager();
        for (int r = 0; r < 2; r++) {
            LinearLayout line = new LinearLayout(this);
            for (int c = 0; c < 3; c++) {
                line.addView(tile(r * 3 + c, pm, true), new LinearLayout.LayoutParams(0, -1, 1f));
            }
            grid.addView(line, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, 0, 3.3f);
        gl.topMargin = dp(8);
        col.addView(grid, gl);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        if (building4Side) {
            bottom.addView(textBtn("⤢  네비 크게", v -> exitSplit()));
        } else {
            bottom.addView(textBtn("●  숨기기", v -> setMode(MODE_BUBBLE)));
            bottom.addView(textBtn("━  곡명", v -> setMode(MODE_STRIP)));
        }
        View fill = new View(this);
        bottom.addView(fill, new LinearLayout.LayoutParams(0, 1, 1f));
        bottom.addView(textBtn("전체 앱", v -> openHome("apps", -1)));
        bottom.addView(textBtn("⚙", v -> openHome("settings", -1)));
        col.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
        return col;
    }

    private View buildPhotoCard() {
        FrameLayout card = new FrameLayout(this);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(18)); }
        });
        card.setClipToOutline(true);
        card.setBackgroundColor(Color.parseColor("#20262F"));
        photoA = new ImageView(this);
        photoB = new ImageView(this);
        for (ImageView iv : new ImageView[]{photoA, photoB}) {
            iv.setScaleType(ImageView.ScaleType.MATRIX);
            iv.setAlpha(0f);
            card.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            iv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> fitTop((ImageView) v));
        }
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, Color.TRANSPARENT, Color.parseColor("#B0000000")}));
        card.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout clock = new LinearLayout(this);
        clock.setOrientation(LinearLayout.VERTICAL);
        clock.setPadding(dp(16), 0, dp(16), dp(12));
        TextClock t = new TextClock(this);
        t.setFormat24Hour("HH:mm");
        t.setFormat12Hour("HH:mm");
        t.setTextColor(Color.WHITE);
        t.setTextSize(44);
        t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        clock.addView(t);
        TextClock d = new TextClock(this);
        d.setFormat24Hour("M월 d일 EEEE");
        d.setFormat12Hour("M월 d일 EEEE");
        d.setTextColor(Color.parseColor("#E6ECF5"));
        d.setTextSize(14);
        clock.addView(d);
        card.addView(clock, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));

        card.setOnClickListener(v -> nextPhoto());
        card.setOnLongClickListener(v -> { openHome("settings", -1); return true; });
        showA = true;
        photoIdx = Math.max(-1, photoIdx - 1);
        ui.post(this::nextPhoto);
        return card;
    }

    // ---------- B: 접은 패널 ----------
    private View buildMini() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(8), dp(16), dp(8), dp(12));

        ImageView face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        face.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        face.setClipToOutline(true);
        if (!photos.isEmpty()) {
            Bitmap bm = decode(photos.get(Math.max(0, photoIdx) % photos.size()), 400);
            if (bm != null) face.setImageBitmap(bm);
        }
        col.addView(face, new LinearLayout.LayoutParams(dp(76), dp(76)));

        TextClock t = new TextClock(this);
        t.setFormat24Hour("HH:mm");
        t.setFormat12Hour("HH:mm");
        t.setTextColor(Color.WHITE);
        t.setTextSize(24);
        t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = dp(10);
        col.addView(t, tl);

        for (Object[] m : new Object[][]{{"⏮", KeyEvent.KEYCODE_MEDIA_PREVIOUS}, {"⏯", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE}, {"⏭", KeyEvent.KEYCODE_MEDIA_NEXT}}) {
            col.addView(mediaBtn((String) m[0], (Integer) m[1]));
        }
        PackageManager pm = getPackageManager();
        for (int i = 0; i < 3; i++) {
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, dp(78));
            l.topMargin = dp(4);
            col.addView(tile(i, pm, false), l);
        }
        View fill = new View(this);
        col.addView(fill, new LinearLayout.LayoutParams(1, 0, 1f));
        if (web != null) col.addView(textBtn("▶ 영상", v -> setMode(MODE_WEB)));
        col.addView(textBtn("● 숨기기", v -> setMode(MODE_BUBBLE)));
        col.addView(textBtn("펼치기 ▶", v -> setMode(MODE_FULL)));
        return col;
    }

    // ---------- D: 동그라미 (네비만 볼 때) ----------
    private View buildBubble() {
        FrameLayout b = new FrameLayout(this);
        b.setPadding(dp(4), dp(4), dp(4), dp(4));
        ImageView face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        face.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        face.setClipToOutline(true);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.parseColor("#CC111620"));
        ring.setStroke(dp(2), Color.parseColor("#AAFFFFFF"));
        b.setBackground(ring);
        if (!photos.isEmpty()) {
            Bitmap bm = decode(photos.get(Math.max(0, photoIdx) % photos.size()), 700);
            if (bm != null) face.setImageBitmap(bm);
        }
        face.setAlpha(0.95f);
        b.addView(face, new FrameLayout.LayoutParams(-1, -1));
        bubbleFace = face;
        // 톡: 크게↔작게 · 꾹: 메뉴 · 끌기: 옮기기 · 30초마다 자동 다음 사진
        b.setOnTouchListener(bubbleTouch());
        ui.removeCallbacks(autoNext);
        ui.postDelayed(autoNext, 30000);
        return b;
    }

    private ImageView bubbleFace;

    /** 사진 크기: 평소 크게(160), 톡 누르면 작게(60) */
    private int bubbleSize() { return prefs().getBoolean("bub_small", false) ? dp(60) : Math.min(dp(320), Math.round(screenH() * 0.6f)); }

    /** 톡: 크게 ↔ 작게 (가운데 자리는 그대로) */
    private void bubbleToggle() {
        boolean small = !prefs().getBoolean("bub_small", false);
        int cx = lp.x + lp.width / 2, cy = lp.y + lp.height / 2;
        prefs().edit().putBoolean("bub_small", small).apply();
        int sz = bubbleSize();
        lp.width = sz; lp.height = sz;
        lp.x = Math.max(0, Math.min(cx - sz / 2, screenW() - sz));
        lp.y = Math.max(statusBarH(), Math.min(cy - sz / 2, screenH() - sz));
        prefs().edit().putInt("bub_x", lp.x).putInt("bub_y", lp.y).apply();
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
    }

    /** 30초마다 다음 사진 */
    private final Runnable autoNext = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            if (mode == MODE_BUBBLE && attached && bubbleFace != null && bubbleFace.isAttachedToWindow()) bubbleNext();
            ui.postDelayed(this, 30000);
        }
    };

    private View.OnTouchListener bubbleTouch() {
        return new View.OnTouchListener() {
            float sx, sy; int x0, y0; boolean moved, longDone;
            final Runnable longPress = () -> { longDone = true; showBubbleMenu(); };
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); x0 = lp.x; y0 = lp.y;
                        moved = false; longDone = false;
                        ui.postDelayed(longPress, 700);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (longDone) return true;
                        int dx = Math.round(e.getRawX() - sx), dy = Math.round(e.getRawY() - sy);
                        if (!moved && Math.hypot(dx, dy) > dp(10)) { moved = true; ui.removeCallbacks(longPress); }
                        if (moved) {
                            lp.x = Math.max(0, Math.min(x0 + dx, screenW() - lp.width));
                            lp.y = Math.max(statusBarH(), Math.min(y0 + dy, screenH() - lp.height));
                            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        ui.removeCallbacks(longPress);
                        if (moved) prefs().edit().putInt("bub_x", lp.x).putInt("bub_y", lp.y).apply();
                        else if (!longDone) bubbleToggle();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        ui.removeCallbacks(longPress);
                        return true;
                }
                return false;
            }
        };
    }

    // 사진 꾹: 작은 메뉴 (전체 앱 · 설정)
    private View bubbleMenu;

    private void hideBubbleMenu() {
        if (bubbleMenu == null) return;
        try { wm.removeView(bubbleMenu); } catch (Exception ignored) { }
        bubbleMenu = null;
    }

    private void showBubbleMenu() {
        hideBubbleMenu();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));
        box.setBackground(round(Color.parseColor("#EE14161C"), dp(18)));
        TextView apps = pillBtn("▦  전체 앱", v -> { hideBubbleMenu(); openHome("apps", -1); });
        TextView set = pillBtn("⚙  설정", v -> { hideBubbleMenu(); openHome("settings", -1); });
        apps.setTextSize(17); set.setTextSize(17);
        box.addView(apps);
        box.addView(set);
        box.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { hideBubbleMenu(); return true; }
            return false;
        });
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        int mw = dp(150);
        boolean leftSide = lp.x > screenW() / 2;           // 사진이 오른쪽이면 메뉴는 왼쪽에
        p.x = leftSide ? Math.max(0, lp.x - mw - dp(8)) : Math.min(screenW() - mw, lp.x + lp.width + dp(8));
        p.y = Math.max(statusBarH(), lp.y + lp.height / 2 - dp(50));
        try { wm.addView(box, p); bubbleMenu = box; } catch (Exception ignored) { }
        ui.postDelayed(this::hideBubbleMenu, 6000);
    }

    /** 메모리 정리: 직접 깐 앱 중 뒤에서 노는 것만 정리 (네비·싼슬라·GT 앱·음악·전화·기본 앱은 그대로) */
    void cleanMemory(boolean quiet) {
        final android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return;
        final long before = availMem(am);
        java.util.Set<String> keep = new java.util.HashSet<>();
        keep.add(getPackageName());
        keep.add("com.gtman.browser");
        keep.add("com.gtman.hud");
        ComponentName nav = navApp(this);
        if (nav != null) keep.add(nav.getPackageName());
        ComponentName mus = musicApp(this);
        if (mus != null) keep.add(mus.getPackageName());
        ComponentName ph = phoneApp();
        if (ph != null) keep.add(ph.getPackageName());
        if (lastPkg != null) keep.add(lastPkg);                       // 지금 보고 있는 앱
        if (ctrl != null) keep.add(ctrl.getPackageName());            // 지금 소리 내는 앱
        String ime = defaultIme();
        if (ime != null) keep.add(ime);
        int n = 0;
        for (android.content.pm.ApplicationInfo ai : getPackageManager().getInstalledApplications(0)) {
            if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) continue;   // 기본 앱은 안 건드림
            if (keep.contains(ai.packageName)) continue;
            try { am.killBackgroundProcesses(ai.packageName); n++; } catch (Exception ignored) { }
        }
        if (quiet) return;
        final int count = n;
        ui.postDelayed(() -> {
            long after = availMem(am);
            toast(String.format(Locale.KOREA, "메모리 정리 · 남은 메모리 %.1fGB → %.1fGB", before / 1e9, after / 1e9));
        }, 1500);
    }

    private static long availMem(android.app.ActivityManager am) {
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem;
    }

    private void bubbleNext() {
        if (photos.isEmpty() || bubbleFace == null) return;
        photoIdx = (photoIdx + 1) % photos.size();
        Bitmap bm = decode(photos.get(photoIdx), 700);
        if (bm == null) return;
        final ImageView f = bubbleFace;
        f.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            f.setImageBitmap(bm);
            f.animate().alpha(0.95f).setDuration(220).start();
        }).start();
    }

    // ---------- 아래 버튼 줄: 튜브 · 브라우저 · 음악 · 전화 (네비가 앞에 있을 때·반반일 때만) ----------
    private final List<View> dockViews = new ArrayList<>();
    private boolean navFront = false, dockSplit = false;
    private static final String[] DOCK_ICON = {"▶", "◎", "♪", "✆"};
    private static final String[] DOCK_LABEL = {"튜브", "브라우저", "음악", "전화"};
    private static final int[] DOCK_COLOR = {0xFFE04848, 0xFF4A6FD0, 0xFF2EA06C, 0xFF3C96DC};

    void updateDock() {
        boolean split = inSplit();
        boolean want = !splitLayout(this) && !keyboardUp && !splitting && !MainActivity.otherScreen && !shadeDown
                && (split || navFront);
        if (!want) { hideDock(); return; }
        if (!dockViews.isEmpty() && dockSplit == split) return;
        showDock(split);
    }

    private void hideDock() {
        for (View v : dockViews) { try { wm.removeView(v); } catch (Exception ignored) { } }
        dockViews.clear();
    }

    private void showDock(boolean split) {
        // 테슬라처럼: 맨 위 상태바 줄(집·N 아이콘 오른쪽)에 하얀 아이콘 4개를 한 줄로
        hideDock();
        dockSplit = split;
        int W = screenW();
        int barH = Math.max(dp(28), statusBarH());
        int sz = barH;                                  // 아이콘 칸 크기 = 상태바 높이
        int gap = Math.round(barH * 0.55f);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView ic = new TextView(this);
            ic.setText(DOCK_ICON[i]);
            ic.setTextColor(Color.WHITE);
            ic.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sz * 0.52f);
            ic.setGravity(Gravity.CENTER);
            ic.setShadowLayer(dp(3), 0, 0, Color.parseColor("#AA000000"));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Color.parseColor("#55000000"));
            ic.setBackground(bg);
            ic.setOnClickListener(v -> dockTap(idx));
            ic.setOnLongClickListener(v -> { dockLong(idx); return true; });
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(Math.round(sz * 0.92f), Math.round(sz * 0.92f));
            if (i > 0) l.leftMargin = gap;
            row.addView(ic, l);
        }
        row.setAlpha(0.9f);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, barH,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = Math.round(W * 0.19f);                    // 집·N 아이콘 다음부터
        p.y = 0;
        try { wm.addView(row, p); dockViews.add(row); } catch (Exception ignored) { }
    }

    private ComponentName dockApp(int i) {
        String b = "com.gtman.browser/com.gtman.browser.";
        switch (i) {
            case 0: return resolve(this, b + "TubeActivity");
            case 1: return resolve(this, b + "MainActivity");
            case 2: return resolve(this, b + "MusicActivity");
            default: return phoneApp();
        }
    }

    /** 블루투스 전화 앱 찾기 (설정에서 골라 둔 게 있으면 그것) */
    private ComponentName phoneApp() {
        ComponentName cn = resolve(this, prefs().getString("dock_phone", null));
        if (cn != null) return cn;
        PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN);
        q.addCategory(Intent.CATEGORY_LAUNCHER);
        ComponentName best = null;
        int bestScore = 0;
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            String pkg = ri.activityInfo.packageName.toLowerCase(Locale.ROOT);
            String label = String.valueOf(ri.loadLabel(pm)).toLowerCase(Locale.ROOT);
            int sc = 0;
            if (pkg.equals("com.syu.bt")) sc = 100;
            else if (label.contains("블루투스") || label.contains("bluetooth") || label.equals("bt")) sc = 60;
            else if (label.contains("전화") || label.contains("phone") || label.contains("dialer")) sc = 40;
            else if (pkg.contains(".bt") || pkg.contains("bluetooth")) sc = 30;
            if (sc > bestScore) { bestScore = sc; best = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name); }
        }
        return best;
    }

    /** 톡: 전체 화면 (반반일 땐 오른쪽만 바꿈) */
    private void dockTap(int i) {
        ComponentName cn = dockApp(i);
        if (cn == null) { toast(DOCK_LABEL[i] + " 앱을 못 찾았어요"); return; }
        if (inSplit()) { launchRight(cn); return; }
        hideDock();
        launchFull(this, cn);
    }

    /** 꾹: 왼쪽 네비 + 오른쪽 그 앱 반반 */
    private void dockLong(int i) {
        ComponentName cn = dockApp(i);
        if (cn == null) { toast(DOCK_LABEL[i] + " 앱을 못 찾았어요"); return; }
        hideDock();
        launchRight(cn);
        ui.postDelayed(this::updateDock, 3500);
    }

    private View.OnTouchListener moveOrOpen() {
        return (new View.OnTouchListener() {
            float sy; int startY; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: sy = e.getRawY(); startY = lp.y; moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        int dy = Math.round(e.getRawY() - sy);
                        if (Math.abs(dy) > dp(8)) moved = true;
                        if (moved) {
                            lp.y = Math.max(statusBarH(), Math.min(startY + dy, screenH() - lp.height));
                            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) prefs().edit().putInt("float_bottom", lp.y + lp.height).apply();
                        else setMode(MODE_FULL);
                        return true;
                }
                return false;
            }
        });
    }

    // ---------- E: 얇은 가로 막대 (사진 + 곡명) ----------
    private TextView stripText;
    private TextClock stripClock;

    private View buildStrip() {
        if (mTitle == null) buildMedia();   // 곡 정보 받을 준비
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(5), dp(5), dp(16), dp(5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#D9111620"));
        bg.setCornerRadius(dp(31));
        bg.setStroke(dp(1), Color.parseColor("#33FFFFFF"));
        bar.setBackground(bg);
        ImageView face = new ImageView(this);
        face.setScaleType(ImageView.ScaleType.CENTER_CROP);
        face.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        face.setClipToOutline(true);
        if (!photos.isEmpty()) {
            Bitmap bm = decode(photos.get(Math.max(0, photoIdx) % photos.size()), 200);
            if (bm != null) face.setImageBitmap(bm);
        }
        bar.addView(face, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView note = new TextView(this);
        note.setText("♪");
        note.setTextColor(Color.parseColor("#8FB4FF"));
        note.setTextSize(15);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, -2);
        nl.leftMargin = dp(12);
        nl.rightMargin = dp(8);
        bar.addView(note, nl);
        stripText = new TextView(this);
        stripText.setTextColor(Color.WHITE);
        stripText.setTextSize(16);
        stripText.setSingleLine(true);
        stripText.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        stripText.setMarqueeRepeatLimit(-1);
        stripText.setHorizontallyScrolling(true);
        stripText.setSelected(true);
        bar.addView(stripText, new LinearLayout.LayoutParams(0, -2, 1f));
        stripClock = new TextClock(this);
        stripClock.setFormat24Hour("HH:mm");
        stripClock.setFormat12Hour("HH:mm");
        stripClock.setTextColor(Color.WHITE);
        stripClock.setTextSize(16);
        bar.addView(stripClock, new LinearLayout.LayoutParams(0, -2, 1f));
        bar.setOnTouchListener(moveOrOpen());
        updateStrip();
        return bar;
    }

    private void updateStrip() {
        if (stripText == null || mTitle == null) return;
        String t = String.valueOf(mTitle.getText());
        boolean none = t.isEmpty() || t.equals("재생 중인 음악 없음") || t.equals("음악");
        String a = mArtist == null ? "" : String.valueOf(mArtist.getText());
        if (!none && !a.isEmpty() && !a.startsWith("눌러서")) t = t + "  ·  " + a;
        if (!t.equals(String.valueOf(stripText.getText()))) stripText.setText(t);
        stripText.setVisibility(none ? View.GONE : View.VISIBLE);
        if (stripClock != null) stripClock.setVisibility(none ? View.VISIBLE : View.GONE);
    }

    // ---------- C: 패널 안 유튜브 / 인터넷 ----------
    private View buildWeb() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), dp(10), dp(10), dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(chip("◀  홈", v -> setMode(MODE_FULL)));
        View s1 = new View(this);
        top.addView(s1, new LinearLayout.LayoutParams(dp(8), 1));
        top.addView(chip("←", v -> { if (web != null && web.canGoBack()) web.goBack(); }));
        View s2 = new View(this);
        top.addView(s2, new LinearLayout.LayoutParams(dp(8), 1));
        if (building4Side) top.addView(chip("⤢  크게", v -> webBig()));
        else top.addView(chip("작게", v -> setMode(MODE_MINI)));
        View fill = new View(this);
        top.addView(fill, new LinearLayout.LayoutParams(0, 1, 1f));
        TextClock t = new TextClock(this);
        t.setFormat24Hour("HH:mm");
        t.setFormat12Hour("HH:mm");
        t.setTextColor(Color.WHITE);
        t.setTextSize(16);
        top.addView(t);
        col.addView(top, new LinearLayout.LayoutParams(-1, -2));

        if (web == null) {
            web = new WebView(getApplicationContext());
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setLoadWithOverviewMode(true);
            s.setUseWideViewPort(true);
            web.setBackgroundColor(Color.BLACK);
            web.addJavascriptInterface(new WebBridge(), "GT");
            web.setOnTouchListener((v, ev) -> { lastWebTouch = android.os.SystemClock.uptimeMillis(); return false; });
            web.setWebViewClient(new WebViewClient() {
                @Override public void onPageStarted(WebView v, String url, Bitmap fav) {
                    v.evaluateJavascript(KEEP_JS, null);
                }
                @Override
                public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, android.webkit.WebResourceRequest req) {
                    String u = req.getUrl().toString();
                    for (String bad : AD_HOSTS) if (u.contains(bad))
                        return new android.webkit.WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                    return null;
                }
                @Override public void onPageFinished(WebView v, String url) {
                    prefs().edit().putString("web_last", url).apply();
                    v.evaluateJavascript(KEEP_JS, null);
                    v.evaluateJavascript(AD_JS, null);
                }
            });
            web.setWebChromeClient(new WebChromeClient() {
                @Override public void onShowCustomView(View v, CustomViewCallback cb) { enterVideoFull(v, cb); }
                @Override public void onHideCustomView() { exitVideoFull(false); }
            });
            web.loadUrl(prefs().getString("web_last", "https://m.youtube.com/"));
        } else {
            if (web.getParent() != null) ((android.view.ViewGroup) web.getParent()).removeView(web);
            removeHolder();
            web.onResume();
        }
        FrameLayout box = new FrameLayout(this);
        box.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(14)); }
        });
        box.setClipToOutline(true);
        box.addView(web, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, 0, 1f);
        bl.topMargin = dp(8);
        col.addView(box, bl);
        return col;
    }

    private View buildMedia() {
        LinearLayout media = new LinearLayout(this);
        media.setGravity(Gravity.CENTER_VERTICAL);
        media.setPadding(dp(10), dp(10), dp(6), dp(10));
        media.setBackground(round(CARD, dp(18)));
        mArt = new ImageView(this);
        mArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mArt.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#7C4DFF"), Color.parseColor("#4F8BFF")}));
        mArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(10)); }
        });
        mArt.setClipToOutline(true);
        media.addView(mArt, new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(dp(12), 0, dp(4), 0);
        mTitle = new TextView(this);
        mTitle.setTextColor(Color.WHITE);
        mTitle.setTextSize(15);
        mTitle.setSingleLine(true);
        mTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        txt.addView(mTitle);
        mArtist = new TextView(this);
        mArtist.setTextColor(DIM);
        mArtist.setTextSize(12);
        mArtist.setSingleLine(true);
        mArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        txt.addView(mArtist);
        media.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
        media.addView(mediaBtn("⏮", KeyEvent.KEYCODE_MEDIA_PREVIOUS));
        mPlay = mediaBtn("⏯", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        media.addView(mPlay);
        media.addView(mediaBtn("⏭", KeyEvent.KEYCODE_MEDIA_NEXT));
        mFav = new TextView(this);
        mFav.setText("♡");
        mFav.setTextSize(20);
        mFav.setTextColor(Color.parseColor("#FF6B8A"));
        mFav.setGravity(Gravity.CENTER);
        mFav.setVisibility(View.GONE);
        mFav.setOnClickListener(v -> {
            try {
                if (ctrl != null && GT_PKG.equals(ctrl.getPackageName())) {
                    ctrl.getTransportControls().sendCustomAction("gt_fav", null);
                    mFav.setText("♥");
                    ui.postDelayed(() -> { if (mFav != null) mFav.setText("♡"); }, 1500);
                    toast("GT 뮤직 보관함 ♥");
                }
            } catch (Exception ignored) { }
        });
        media.addView(mFav, new LinearLayout.LayoutParams(dp(40), dp(44)));
        txt.setOnClickListener(v -> {
            if (webIsMedia()) { setMode(MODE_WEB); return; }
            if (!mediaAllowed()) { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS); return; }
            if (ctrl != null && GT_PKG.equals(ctrl.getPackageName()) && resolve(this, GT_MUSIC.flattenToString()) != null) {
                launchFull(this, GT_MUSIC);
                return;
            }
            ComponentName app = musicApp(this);
            if (app != null) launchFull(this, app); else openHome("music", -1);
        });
        txt.setOnLongClickListener(v -> { openHome("music", -1); return true; });
        refreshMedia();
        return media;
    }

    private boolean mediaAllowed() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(getPackageName());
    }

    private void openSettings(String action) {
        hidePanel();
        try { startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception ignored) { }
    }

    private final MediaController.Callback ctrlCb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { ui.post(PanelService.this::refreshMedia); }
        @Override public void onPlaybackStateChanged(PlaybackState st) { ui.post(PanelService.this::refreshMedia); }
        @Override public void onSessionDestroyed() { ui.post(() -> { pickController(); refreshMedia(); }); }
    };

    private void setupMedia() {
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, MediaListener.class);
            msm.addOnActiveSessionsChangedListener(list -> ui.post(() -> { pickController(); refreshMedia(); }), me, ui);
            pickController();
        } catch (Throwable ignored) {
            ui.postDelayed(this::setupMedia, 30000); // 권한 켜질 때까지 가끔 다시 시도
        }
    }

    private void pickController() {
        try {
            MediaSessionManager msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> list = msm.getActiveSessions(new ComponentName(this, MediaListener.class));
            MediaController best = null;
            for (MediaController c : list) {
                PlaybackState st = c.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) { best = c; break; }
                if (best == null) best = c;
            }
            if (ctrl != null) { try { ctrl.unregisterCallback(ctrlCb); } catch (Exception ignored) { } }
            ctrl = best;
            if (ctrl != null) ctrl.registerCallback(ctrlCb, ui);
        } catch (Throwable ignored) {
            ctrl = null;
        }
    }

    private void refreshMedia() { noteMusic(); refreshMedia0(); updateStrip(); }

    private void refreshMedia0() {
        if (mTitle == null) return;
        if (mFav != null) {
            boolean gt = !webIsMedia() && ctrl != null && GT_PKG.equals(ctrl.getPackageName());
            mFav.setVisibility(gt ? View.VISIBLE : View.GONE);
        }
        if (webIsMedia()) {
            mTitle.setText(webTitle.isEmpty() ? "싼슬라튜브" : webTitle);
            mArtist.setText("싼슬라튜브");
            mArt.setImageBitmap(web.getFavicon());
            if (mPlay != null) mPlay.setText(webPlaying ? "⏸" : "▶");
            return;
        }
        if (!mediaAllowed()) {
            mTitle.setText("음악");
            mArtist.setText("눌러서 곡 제목 보이게 하기");
            return;
        }
        MediaMetadata m = ctrl == null ? null : ctrl.getMetadata();
        String title = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null && m != null) artist = m.getString(MediaMetadata.METADATA_KEY_ALBUM);
        mTitle.setText(title == null || title.isEmpty() ? "재생 중인 음악 없음" : title);
        String app = "";
        if (ctrl != null) {
            try { app = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(ctrl.getPackageName(), 0))); }
            catch (Exception ignored) { }
        }
        mArtist.setText(artist == null || artist.isEmpty() ? app : artist + (app.isEmpty() ? "" : "  ·  " + app));
        Bitmap art = null;
        if (m != null) {
            art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        }
        mArt.setImageBitmap(art);
        PlaybackState st = ctrl == null ? null : ctrl.getPlaybackState();
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        if (mPlay != null) mPlay.setText(playing ? "⏸" : "▶");
    }

    // ---------- 영상 전체 화면 ↔ 원래대로 ----------
    private FrameLayout videoRoot;
    private WebChromeClient.CustomViewCallback videoCb;

    private void enterVideoFull(View v, WebChromeClient.CustomViewCallback cb) {
        exitVideoFull(true);
        videoCb = cb;
        videoRoot = new FrameLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                lastWebTouch = android.os.SystemClock.uptimeMillis();
                return super.dispatchTouchEvent(ev);
            }
        };
        videoRoot.setBackgroundColor(Color.BLACK);
        if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
        videoRoot.addView(v, new FrameLayout.LayoutParams(-1, -1));
        TextView back = new TextView(this);
        back.setText("⤡  원래대로");
        back.setTextColor(Color.WHITE);
        back.setTextSize(15);
        back.setPadding(dp(18), dp(10), dp(18), dp(10));
        back.setBackground(round(Color.parseColor("#88000000"), dp(22)));
        back.setOnClickListener(x -> exitVideoFull(true));
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        bl.setMargins(0, dp(16), dp(16), 0);
        videoRoot.addView(back, bl);
        videoRoot.setFocusableInTouchMode(true);
        videoRoot.setOnKeyListener((x, code, ev) -> {
            if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP) { exitVideoFull(true); return true; }
            return code == KeyEvent.KEYCODE_BACK;
        });
        WindowManager.LayoutParams fl = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.OPAQUE);
        try {
            wm.addView(videoRoot, fl);
            videoRoot.requestFocus();
        } catch (Exception e) {
            videoRoot = null;
            if (cb != null) cb.onCustomViewHidden();
            videoCb = null;
        }
    }

    /** tellWeb=true 면 웹페이지에도 전체 화면이 끝났다고 알려 줌 */
    private void exitVideoFull(boolean tellWeb) {
        if (videoRoot == null) return;
        FrameLayout r = videoRoot;
        videoRoot = null;
        try { wm.removeView(r); } catch (Exception ignored) { }
        r.removeAllViews();
        WebChromeClient.CustomViewCallback cb = videoCb;
        videoCb = null;
        if (webBigOn) { webBigOn = false; ui.post(() -> { if (sideHost != null) buildSide(); }); }
        if (tellWeb && cb != null) { try { cb.onCustomViewHidden(); } catch (Exception ignored) { } }
    }

    private static final String[] AD_HOSTS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "/pagead/", "/api/stats/ads", "/get_midroll_", "/ptracking", "adservice.google", "/ad_status",
            "imasdk.googleapis.com", "/youtubei/v1/log_event"
    };

    private static final String AD_JS = "(function(){if(window.__sslAd)return;window.__sslAd=1;"
            + "setInterval(function(){try{"
            + "var p=document.querySelector('.ad-showing,.ad-interrupting');var v=document.querySelector('video');"
            + "if(p&&v){v.muted=true;if(isFinite(v.duration)&&v.duration>0)v.currentTime=v.duration;v.playbackRate=16;}"
            + "else if(v&&v.playbackRate==16){v.playbackRate=1;v.muted=false;}"
            + "var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,.ytp-ad-skip-button-container button');if(b)b.click();"
            + "document.querySelectorAll('ytm-promoted-sparkles-web-renderer,ytm-companion-ad-renderer,ad-slot-renderer,ytm-promoted-video-renderer,ytm-ad-slot-renderer,.ytd-ad-slot-renderer,ytm-display-ad-renderer').forEach(function(e){e.remove()});"
            + "}catch(e){}},400);})();";

    // 페이지가 "안 보인다"고 느끼지 않게 해서, 패널을 접거나 홈으로 나가도 소리가 계속 나오게
    private static final String KEEP_JS = "(function(){if(window.__sslKeep)return;window.__sslKeep=1;"
            + "try{Object.defineProperty(document,'hidden',{get:function(){return false},configurable:true});"
            + "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible'},configurable:true});"
            + "Object.defineProperty(document,'webkitHidden',{get:function(){return false},configurable:true});}catch(e){}"
            + "var stop=function(e){e.stopImmediatePropagation();};"
            + "window.addEventListener('visibilitychange',stop,true);document.addEventListener('visibilitychange',stop,true);"
            + "window.addEventListener('webkitvisibilitychange',stop,true);"
            + "window.addEventListener('pagehide',stop,true);window.addEventListener('blur',stop,true);"
            + "setInterval(function(){try{var v=document.querySelector('video');"
            + "if(window.GT)GT.st(!!(v&&!v.paused&&!v.ended),(document.title||'').replace(/ - YouTube$/,''));"
            + "}catch(e){}},1500);})();";

    public class WebBridge {
        @android.webkit.JavascriptInterface
        public void st(boolean playing, String title) {
            ui.post(() -> {
                boolean ch = playing != webPlaying || !String.valueOf(title).equals(webTitle);
                boolean was = webPlaying;
                webPlaying = playing; webTitle = title;
                long now = android.os.SystemClock.uptimeMillis();
                if (playing) { lastPlayAt = now; userPaused = false; }
                // 네비 안내 등 다른 앱 때문에 멈춘 거면 (내가 멈춘 게 아니면) 잠시 뒤 한 번만 다시 재생
                if (was && !playing && !userPaused && now - lastWebTouch > 2500 && now - lastAutoResume > 8000) {
                    lastAutoResume = now;
                    ui.postDelayed(() -> {
                        if (!webPlaying && !userPaused && web != null) web.evaluateJavascript(RESUME_JS, null);
                    }, 2500);
                }
                if (ch) refreshMedia();
            });
        }
    }

    private long lastPlayAt = -100000, lastWebTouch = -100000, lastAutoResume = -100000;
    private boolean userPaused = false;
    private boolean bgKeep = false;   // 화면 바뀔 때 듣고 있던 유튜브는 계속 이어서 재생
    private static final String RESUME_JS = "(function(){try{var v=document.querySelector('video');if(!v||v.ended)return;"
            + "if(v.paused){v.play();}else{var t=v.currentTime;setTimeout(function(){if(v.currentTime==t&&!v.paused){v.pause();v.play();}},700);}"
            + "}catch(e){}})();";

    private void markTransition() {
        if (web == null) return;
        if (!webPlaying && android.os.SystemClock.uptimeMillis() - lastPlayAt > 3500) { bgKeep = false; return; }
        bgKeep = true;
        for (int d : new int[]{500, 1300, 2500, 4000, 6000}) ui.postDelayed(this::resumeWeb, d);
    }

    private void resumeWeb() {
        if (web != null && bgKeep) web.evaluateJavascript(RESUME_JS, null);
    }

    private boolean webPlaying = false;
    private String webTitle = null;
    private FrameLayout holder;

    /** 패널 밖에서도 영상·음악이 끊기지 않게 작은 보이지 않는 창에 맡겨 둠 */
    private void parkWeb() {
        if (web == null) return;
        if (sideHost != null && mode == MODE_WEB && isInside(web, sideHost)) return;
        if (holder != null && web.getParent() == holder) return;
        try {
            if (holder == null) {
                holder = new FrameLayout(this);
                WindowManager.LayoutParams h = new WindowManager.LayoutParams(2, 2,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                h.gravity = Gravity.TOP | Gravity.START;
                h.x = 0; h.y = 0;
                holder.setAlpha(0.01f);
                wm.addView(holder, h);
            }
            if (web.getParent() != null) ((android.view.ViewGroup) web.getParent()).removeView(web);
            holder.addView(web, new FrameLayout.LayoutParams(dp(320), dp(240)));
            web.onResume();
            web.resumeTimers();
        } catch (Exception ignored) { }
    }

    private void removeHolder() {
        if (holder == null) return;
        try { holder.removeAllViews(); wm.removeView(holder); } catch (Exception ignored) { }
        holder = null;
    }

    /** 음악 카드가 패널 유튜브를 다룰 차례인지 */
    private boolean webIsMedia() {
        if (web == null || webTitle == null) return false;
        PlaybackState st = ctrl == null ? null : ctrl.getPlaybackState();
        boolean other = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        return webPlaying || !other && ctrl == null;
    }

    private void webMedia(int code) {
        if (web == null) return;
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) { bgKeep = !webPlaying; if (webPlaying) { lastPlayAt = -100000; userPaused = true; } }
        String js = code == KeyEvent.KEYCODE_MEDIA_NEXT
                ? "var v=document.querySelector('video');if(v&&isFinite(v.duration))v.currentTime=v.duration-0.3;"
                : code == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                ? "var v=document.querySelector('video');if(v)v.currentTime=0;"
                : "var v=document.querySelector('video');if(v){if(v.paused)v.play();else v.pause();}";
        web.evaluateJavascript("(function(){try{" + js + "}catch(e){}})();", null);
        ui.postDelayed(() -> { if (web != null) web.evaluateJavascript(
                "(function(){var v=document.querySelector('video');if(window.GT)GT.st(!!(v&&!v.paused&&!v.ended),(document.title||'').replace(/ - YouTube$/,''));})();", null); }, 400);
    }

    private void openWeb(String url) {
        prefs().edit().putString("web_last", url).apply();
        if (web != null) web.loadUrl(url);
        setMode(MODE_WEB);
    }

    void setMode(int m) {
        if (!autoChanging) autoShrunk = false;
        if (m == MODE_MINI) m = MODE_STRIP;   // 세로 막대는 없앰 → 가로 막대로
        if (sideHost != null && splitLayout(this)) {
            mode = (m == MODE_WEB) ? MODE_WEB : MODE_FULL;
            buildSide();
            return;
        }
        mode = MODE_BUBBLE;   // 패널은 없앰: 늘 동그란 사진
        boolean was = attached;
        hidePanel();
        if (was) showPanel();
    }

    // ------------------------------------------------------------------
    // 작은 부품들
    // ------------------------------------------------------------------

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    private TextView chip(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setBackground(round(CARD, dp(20)));
        t.setOnClickListener(l);
        return t;
    }

    private TextView textBtn(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(DIM);
        t.setTextSize(14);
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
        t.setOnClickListener(l);
        return t;
    }

    private TextView mediaBtn(String s, int code) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(20);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(44)));
        t.setOnClickListener(v -> {
            if (webIsMedia()) { webMedia(code); return; }
            PlaybackState cs = ctrl == null ? null : ctrl.getPlaybackState();
            boolean live = cs != null && cs.getState() != PlaybackState.STATE_NONE
                    && cs.getState() != PlaybackState.STATE_STOPPED && cs.getState() != PlaybackState.STATE_ERROR;
            if (ctrl != null && live) {
                try {
                    MediaController.TransportControls tc = ctrl.getTransportControls();
                    if (code == KeyEvent.KEYCODE_MEDIA_NEXT) { tc.skipToNext(); return; }
                    if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { tc.skipToPrevious(); return; }
                    PlaybackState st = ctrl.getPlaybackState();
                    if (st != null && st.getState() == PlaybackState.STATE_PLAYING) tc.pause(); else tc.play();
                    return;
                } catch (Exception ignored) { }
            }
            // 시동 음악 폴더가 있으면 싼슬라 음악으로
            CarMusic cm = CarMusic.get(this);
            if (cm.hasFolder()) {
                if (code == KeyEvent.KEYCODE_MEDIA_NEXT) cm.next();
                else if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) cm.prev();
                else cm.toggle();
                return;
            }
            // 틀고 있는 앱이 없으면 기본 음악 앱(VLC)으로
            ComponentName app = musicApp(this);
            if (app != null) {
                int k = code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ? KeyEvent.KEYCODE_MEDIA_PLAY : code;
                for (int a : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                    Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON);
                    mb.setPackage(app.getPackageName());
                    mb.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(a, k));
                    sendBroadcast(mb);
                }
                return;
            }
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        });
        return t;
    }

    private View tile(int slot, PackageManager pm, boolean label) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        String raw = prefs().getString("slot_" + slot, null);
        if (raw != null && raw.startsWith("split:")) return splitTile(t, slot, raw, pm, label);
        ComponentName cn = resolve(this, raw);
        ActivityInfo info = null;
        if (cn != null) { try { info = pm.getActivityInfo(cn, 0); } catch (Exception ignored) { } }
        if (info == null) {
            TextView plus = new TextView(this);
            plus.setText("+");
            plus.setTextSize(24);
            plus.setTextColor(Color.parseColor("#55FFFFFF"));
            t.addView(plus);
            t.setOnClickListener(v -> openHome("pick", slot));
            return t;
        }
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(info.loadIcon(pm));
        t.addView(icon, new LinearLayout.LayoutParams(dp(50), dp(50)));
        if (label) {
            TextView l = new TextView(this);
            l.setText(info.loadLabel(pm));
            l.setTextColor(Color.parseColor("#C9D1DC"));
            l.setTextSize(12);
            l.setSingleLine(true);
            l.setEllipsize(android.text.TextUtils.TruncateAt.END);
            l.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
            ll.topMargin = dp(6);
            t.addView(l, ll);
        }
        final ComponentName target = cn;
        t.setOnClickListener(v -> { if (sideHost != null && splitLayout(this)) launchRight(target); else launchFull(this, target); });
        t.setOnLongClickListener(v -> { openHome("pick", slot); return true; });
        return t;
    }

    // ------------------------------------------------------------------
    // 분할 칸: 두 앱을 저장해 두었다가 한 번에 반반으로
    // ------------------------------------------------------------------

    private View splitTile(LinearLayout t, int slot, String raw, PackageManager pm, boolean label) {
        String[] ab = raw.substring(6).split("\\|");
        final ComponentName a = ab.length > 0 ? resolve(this, ab[0]) : null;
        final ComponentName b = ab.length > 1 ? resolve(this, ab[1]) : null;
        LinearLayout pair = new LinearLayout(this);
        pair.setGravity(Gravity.CENTER);
        pair.setPadding(dp(7), dp(5), dp(7), dp(5));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.parseColor("#22FFFFFF"));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#33FFFFFF"));
        pair.setBackground(bg);
        pair.addView(splitIcon(a, pm), new LinearLayout.LayoutParams(dp(34), dp(34)));
        View bar = new View(this);
        bar.setBackgroundColor(Color.parseColor("#88FFFFFF"));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(2), dp(26));
        bl.leftMargin = dp(5); bl.rightMargin = dp(5);
        pair.addView(bar, bl);
        pair.addView(splitIcon(b, pm), new LinearLayout.LayoutParams(dp(34), dp(34)));
        t.addView(pair, new LinearLayout.LayoutParams(-2, dp(50)));
        if (label) {
            TextView l = new TextView(this);
            l.setText(shortName(a, pm) + " · " + shortName(b, pm));
            l.setTextColor(Color.parseColor("#C9D1DC"));
            l.setTextSize(12);
            l.setSingleLine(true);
            l.setEllipsize(android.text.TextUtils.TruncateAt.END);
            l.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
            ll.topMargin = dp(6);
            t.addView(l, ll);
        }
        t.setOnClickListener(v -> { if (a != null && b != null) launchSplit(a, b); else openHome("pick", slot); });
        t.setOnLongClickListener(v -> { openHome("pick", slot); return true; });
        return t;
    }

    private ImageView splitIcon(ComponentName cn, PackageManager pm) {
        ImageView iv = new ImageView(this);
        try { iv.setImageDrawable(pm.getActivityInfo(cn, 0).loadIcon(pm)); } catch (Exception e) { iv.setAlpha(0.3f); }
        return iv;
    }

    private String shortName(ComponentName cn, PackageManager pm) {
        try {
            String n = pm.getActivityInfo(cn, 0).loadLabel(pm).toString().trim();
            int sp = n.indexOf(' ');
            return sp > 0 ? n.substring(0, sp) : n;
        } catch (Exception e) { return "?"; }
    }

    /** 화면이 지금 반반으로 나뉘어 있는지 (가운데 막대가 있는지) */
    boolean inSplit() {
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows())
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) return true;
        } catch (Exception ignored) { }
        return false;
    }

    void exitSplit() {
        if (inSplit()) performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
    }

    private void launchSplit(ComponentName a, ComponentName b) {
        splitting = true;
        wantShow = false;
        hidePanel();
        int wait = 0;
        if (inSplit()) { performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN); wait = 700; }
        ui.postDelayed(() -> {
            if (!a.getPackageName().equals(lastPkg)) lastPkg = "";   // 이미 네비가 앞이면 바로 진행
            launchFull(this, a);                                   // 왼쪽 앱(네비)을 먼저 맨 앞으로
            final long t0 = System.currentTimeMillis();
            // 네비가 진짜 맨 앞에 올 때까지 기다린 뒤에 반으로 접음 (안 그러면 다른 앱이 왼쪽에 붙음)
            waitFor(() -> a.getPackageName().equals(lastPkg), 4000, () -> ui.postDelayed(() -> {
                boolean navOk = a.getPackageName().equals(lastPkg);
                splitLog("① " + (navOk ? "네비 앞에 뜸 " + (System.currentTimeMillis() - t0) / 100 / 10f + "초"
                        : "네비가 안 떠서 그냥 진행 (앞 앱: " + shortPkg(lastPkg) + ")"));
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN); // 그 앱을 왼쪽 반으로
                waitFor(this::inSplit, 2500, () -> ui.postDelayed(() -> {
                    splitLog("② " + (inSplit() ? "반으로 접힘" : "반으로 안 접힘") + " → ③ 오른쪽 " + shortPkg(b.getPackageName()));
                    launchSecondary(b);   // 오른쪽 칸에 콕 집어서 (왼쪽 네비를 밀어내지 않게)
                    ui.postDelayed(() -> { splitting = false; updateDock(); }, 1500);
                }, 400));
            }, 350));
        }, wait);
    }

    /** 반반 만드는 단계를 잠깐 화면에 보여 줌 (원인 찾기용, 설정에서 끌 수 있게 나중에) */
    private void splitLog(String m) {
        if (prefs().getBoolean("split_log", true)) toast(m);
    }

    private static String shortPkg(String p) {
        if (p == null || p.isEmpty()) return "?";
        if (p.contains("nmap")) return "네이버지도";
        if (p.equals("com.gtman.browser")) return "GT";
        int k = p.lastIndexOf('.');
        return k >= 0 ? p.substring(k + 1) : p;
    }

    /** 조건이 맞을 때까지(최대 ms) 0.15초마다 보고, 맞거나 시간이 다 되면 다음 일 */
    private void waitFor(java.util.function.BooleanSupplier cond, int ms, Runnable then) {
        final long until = System.currentTimeMillis() + ms;
        ui.post(new Runnable() {
            @Override public void run() {
                boolean ok;
                try { ok = cond.getAsBoolean(); } catch (Exception e) { ok = false; }
                if (ok || System.currentTimeMillis() > until) then.run();
                else ui.postDelayed(this, 150);
            }
        });
    }
    private boolean splitting = false, wasSplit = false;

    // ------------------------------------------------------------------
    // 반반 방식: 왼쪽 네비, 오른쪽 싼슬라 화면(SideActivity)
    // ------------------------------------------------------------------

    static boolean splitLayout(Context c) {
        return "split".equals(c.getSharedPreferences("gthome", MODE_PRIVATE).getString("layout", "split"));
    }

    private FrameLayout sideHost;
    private boolean building4Side = false, webBigOn = false;
    private String rightPkg = null;
    private ComponentName rightApp = null;
    private FrameLayout pill;

    private static boolean isInside(View v, View parent) {
        android.view.ViewParent p = v.getParent();
        while (p != null) { if (p == parent) return true; p = p.getParent(); }
        return false;
    }

    void attachSide(FrameLayout host) {
        hidePanel();
        hidePill();
        boolean same = sideHost == host && host.getChildCount() > 0;
        sideHost = host;
        if (mode != MODE_WEB) mode = MODE_FULL;
        if (!same) buildSide();
        // 오른쪽이 잠깐 가려졌다 돌아오면, 듣던 유튜브를 한 번만 이어서 재생
        if (web != null && android.os.SystemClock.uptimeMillis() - lastPlayAt < 5000) {
            bgKeep = true;
            ui.postDelayed(this::resumeWeb, 900);
            ui.postDelayed(() -> bgKeep = false, 1200);
        }
    }

    void detachSide(FrameLayout host) {
        if (sideHost != host) return;
        mode = MODE_FULL;
        parkWeb();
        host.removeAllViews();
        sideHost = null;
    }

    boolean sideBack() {
        if (mode == MODE_WEB) {
            if (web != null && web.canGoBack()) web.goBack(); else setMode(MODE_FULL);
            return true;
        }
        return true;
    }

    private void buildSide() {
        if (sideHost == null) return;
        if (mode != MODE_WEB) parkWeb();
        else if (web != null && web.getParent() != null && !isInside(web, sideHost)) {
            ((android.view.ViewGroup) web.getParent()).removeView(web);
        }
        sideHost.removeAllViews();
        FrameLayout glass = new FrameLayout(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(GLASS);
        gb.setCornerRadius(dp(24));
        gb.setStroke(1, Color.parseColor("#22FFFFFF"));
        glass.setBackground(gb);
        building4Side = true;
        try {
            glass.addView(mode == MODE_WEB ? buildWeb() : buildFull(), new FrameLayout.LayoutParams(-1, -1));
        } finally { building4Side = false; }
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(-1, -1);
        gl.setMargins(dp(8), dp(8), dp(8), dp(8));
        sideHost.addView(glass, gl);
    }

    /** 집 버튼: 왼쪽 네비 + 오른쪽 싼슬라 */
    void goSplitHome() {
        ComponentName nav = navApp(this);
        if (nav == null) return;
        hidePill();
        if (inSplit()) { openSide(); return; }
        splitWithNav(nav, new ComponentName(this, SideActivity.class));
    }

    /** 네비와 다른 화면을 반반으로. 설정에서 자리를 바꾸면 순서가 바뀜 */
    private void splitWithNav(ComponentName nav, ComponentName other) {
        // 지금 방식(네비 + 위 버튼)은 항상 왼쪽이 네비. 예전 '자리 바꾸기' 설정은 반반(예전) 방식에서만
        if (splitLayout(this) && prefs().getBoolean("split_swap", false)) launchSplit(other, nav);
        else launchSplit(nav, other);
    }

    private void openSide() {
        Intent i = new Intent(this, SideActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); } catch (Exception ignored) { }
    }

    /** 패널에서 고른 앱을 오른쪽 칸에 띄움 */
    private void launchRight(ComponentName cn) {
        rightApp = cn;
        rightPkg = cn.getPackageName();
        if (!inSplit()) { ComponentName nav = navApp(this); if (nav != null) { splitWithNav(nav, cn); return; } }
        launchSecondary(cn);
    }

    /** 반반의 오른쪽(둘째) 칸에 앱을 띄움. '옆 칸에 띄우기'는 기준 칸이 헷갈리면 왼쪽 네비 자리로 들어가 버려서,
     *  안드로이드에 "둘째 칸"이라고 직접 지정함 */
    private void launchSecondary(ComponentName cn) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setComponent(cn);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            ActivityOptions o = ActivityOptions.makeBasic();
            try {
                Method m = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
                m.invoke(o, 4); // 4 = 반반 둘째 칸
            } catch (Throwable ignored) { }
            startActivity(i, o.toBundle());
        } catch (Exception e) {
            try { startActivity(i); } catch (Exception ignored) { }
        }
    }

    /** 오른쪽 앱을 전체 화면으로 */
    private void rightBig() {
        if (rightApp == null) return;
        hidePill();
        if (inSplit()) performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
        final ComponentName cn = rightApp;
        ui.postDelayed(() -> launchFull(this, cn), 700);
    }

    /** 전체 화면 앱을 다시 오른쪽 반으로 */
    private void rightBack() {
        ComponentName nav = navApp(this);
        if (rightApp == null || nav == null) return;
        hidePill();
        splitWithNav(nav, rightApp);
    }

    private void webBig() {
        if (web == null) return;
        webBigOn = true;
        if (web.getParent() != null) ((android.view.ViewGroup) web.getParent()).removeView(web);
        enterVideoFull(web, null);
        if (android.os.SystemClock.uptimeMillis() - lastPlayAt < 3000) {
            bgKeep = true; ui.postDelayed(this::resumeWeb, 600); ui.postDelayed(() -> bgKeep = false, 900);
        }
    }

    private void onSplitEvent(String pkg, CharSequence cls) {
        if (attached) hidePanel();
        ComponentName nav = navApp(this);
        if (pkg.equals(getPackageName()) || (nav != null && pkg.equals(nav.getPackageName()))) {
            if (!pkg.equals(getPackageName()) || cls == null || !cls.toString().contains("Video")) hidePill();
            return;
        }
        if (!isBigWindow(pkg, cls)) return;
        if (pkg.equals(rightPkg)) showPill(); else hidePill();
    }

    private boolean pillSplit = false;

    private void showPill() {
        boolean split = inSplit();
        hidePill();
        pillSplit = split;
        pill = new FrameLayout(this);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(4), dp(6), dp(4));
        row.setBackground(round(Color.parseColor("#CC111620"), dp(22)));
        if (split) {
            row.addView(pillBtn("⤢  크게", v -> rightBig()));
            row.addView(pillBtn("◧  패널", v -> { hidePill(); openSide(); }));
        } else {
            row.addView(pillBtn("◧  반반으로", v -> rightBack()));
        }
        pill.addView(row, new FrameLayout.LayoutParams(-2, -2));
        WindowManager.LayoutParams pl = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        pl.gravity = Gravity.BOTTOM | Gravity.END;
        pl.x = dp(16);
        pl.y = dp(16);
        try { wm.addView(pill, pl); } catch (Exception e) { pill = null; }
    }

    private TextView pillBtn(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setOnClickListener(l);
        return t;
    }

    private void hidePill() {
        if (pill == null) return;
        try { wm.removeView(pill); } catch (Exception ignored) { }
        pill = null;
    }

    // ------------------------------------------------------------------
    // 자동화: 달리면 작게/서면 크게, 집·사진관 바로 안내, 시동 걸면 음악·출근길 안내
    // ------------------------------------------------------------------

    private android.location.LocationManager locMgr;
    Location lastLoc;
    private long fastSince = 0, slowSince = 0;
    private boolean autoShrunk = false, autoChanging = false;
    private int autoFrom = MODE_FULL;
    private FrameLayout askPill;

    private final android.location.LocationListener locListener = new android.location.LocationListener() {
        @Override public void onLocationChanged(Location l) { lastLoc = l; onSpeed(l.hasSpeed() ? l.getSpeed() : -1f); }
        @Override public void onStatusChanged(String p, int s, android.os.Bundle b) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };

    // ---------- HUD: 옛날 폰에 띄울 속도·안내·곡명 ----------
    static volatile String hudJson = "{}";

    private final Runnable hudTick = new Runnable() {
        @Override public void run() {
            if (!prefs().getBoolean("hud_on", true)) { hudJson = "{}"; return; }
            PhotoServer.start(PanelService.this);
            try {
                org.json.JSONObject j = new org.json.JSONObject();
                int sp = -1;
                if (lastLoc != null && System.currentTimeMillis() - lastLoc.getTime() < 6000 && lastLoc.hasSpeed())
                    sp = Math.round(lastLoc.getSpeed() * 3.6f);
                j.put("speed", sp);
                j.put("time", new java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(new java.util.Date()));
                String song = "";
                if (mTitle != null) {
                    String t = String.valueOf(mTitle.getText());
                    if (!t.isEmpty() && !t.equals("재생 중인 음악 없음") && !t.equals("음악")) song = t;
                }
                j.put("song", song);
                boolean fresh = System.currentTimeMillis() - MediaListener.navAt < 10 * 60 * 1000L;
                String[] pn = parseNavScreen(navScreen);
                j.put("navTitle", pn != null ? pn[0] : fresh ? MediaListener.navTitle : "");
                j.put("navText", pn != null ? pn[1] : fresh ? MediaListener.navText : "");
                boolean callNow = System.currentTimeMillis() - MediaListener.callAt < 40000 && !MediaListener.callText.isEmpty();
                j.put("call", callNow ? MediaListener.callText : "");
                if (++navScanN % 2 == 0) navScreen = readNavScreen();
                j.put("raw", "");   // 확인판 끝 — 노란 글씨 안 보냄
                hudJson = j.toString();
            } catch (Exception ignored) { }
            ui.postDelayed(this, 500);
        }
    };

    private int navScanN = 0;
    static volatile String navScreen = "";

    /** 네이버 지도(내비) 화면에 떠 있는 글자를 읽어 옴 — 알림에 안내가 없어서 */
    private String readNavScreen() {
        try {
            ComponentName nav = navApp(this);
            String np = nav != null ? nav.getPackageName() : "com.nhn.android.nmap";
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                if (r == null || r.getPackageName() == null || !np.equals(r.getPackageName().toString())) continue;
                StringBuilder sb = new StringBuilder();
                collectText(r, sb, 0);
                return sb.toString();
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** 네이버 지도 화면 글자 → {"44m 우회전", "어린이보호 30 (52m) · 9:17 · 13분 · 6.2km"} */
    static String[] parseNavScreen(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        java.util.List<String> t = new java.util.ArrayList<>();
        java.util.List<Integer> hs = new java.util.ArrayList<>();
        for (String x : raw.split("\\|")) {
            x = x.trim();
            int h = 0, k = x.lastIndexOf('§');
            if (k >= 0) { try { h = Integer.parseInt(x.substring(k + 1)); } catch (Exception ignored) { } x = x.substring(0, k).trim(); }
            if (x.isEmpty()) continue;
            if ((x.equals("m") || x.equals("km") || x.equals("분") || x.equals("시간")) && !t.isEmpty()
                    && t.get(t.size() - 1).matches("[\\d.,]+")) {
                int last = t.size() - 1;
                t.set(last, t.get(last) + x);
                hs.set(last, Math.max(hs.get(last), h));
                continue;
            }
            t.add(x);
            hs.add(h);
        }
        int menu = -1, search = -1, ampm = -1;
        for (int i = 0; i < t.size(); i++) {
            String x = t.get(i);
            if (menu < 0 && x.startsWith("[메뉴")) menu = i;
            if (search < 0 && x.equals("[검색]")) search = i;
            if (ampm < 0 && (x.equals("AM") || x.equals("PM") || x.equals("오전") || x.equals("오후"))) ampm = i;
        }
        if (menu < 0) return null;
        // 지금 안내 = 메뉴 버튼 뒤에서 글씨가 제일 큰 거리 (작은 건 그다음 안내)
        String turnDist = "", turn = "", name = "";
        int di = -1, dh = -1, th = -1;
        for (int i = menu + 1; i < t.size(); i++) {
            String x = t.get(i);
            if (x.startsWith("[")) continue;
            if (x.matches("[\\d.,]+k?m") && hs.get(i) > dh) { dh = hs.get(i); di = i; turnDist = x; }
            if (x.matches(".*(회전|유턴|U턴|직진|진입|출구|분기|방면|목적지|도착|경유).*") && hs.get(i) > th) { th = hs.get(i); turn = x; }
        }
        if (di > 0 && di + 1 < t.size()) {
            String x = t.get(di + 1);
            if (!x.startsWith("[") && !x.matches("[\\d.,:]+.*") && !x.equals(turn) && hs.get(di + 1) * 3 >= dh) name = x;
        }
        if (!name.isEmpty()) turn = (turn + " " + name).trim();
        if (turnDist.isEmpty() && turn.isEmpty()) return null;
        java.util.List<String> info = new java.util.ArrayList<>();
        int end = search > 0 ? search : menu;
        for (int i = 0; i < end; i++) {
            String x = t.get(i);
            if (x.matches(".*(보호|카메라|단속|과속|신호|사고|공사|위험).*")) {
                String a = x;
                if (i + 1 < end && t.get(i + 1).matches("\\d+")) a += " " + t.get(i + 1);
                if (i > 0 && t.get(i - 1).matches("[\\d.,]+k?m")) a += " (" + t.get(i - 1) + ")";
                info.add(a);
                break;
            }
        }
        if (ampm > 0) info.add(t.get(ampm - 1));
        for (int i = Math.max(ampm, 0); i < menu; i++) if (t.get(i).matches("\\d+(분|시간)")) { info.add(t.get(i)); break; }
        for (int i = Math.max(ampm, 0); i < menu; i++) if (t.get(i).matches("[\\d.,]+km")) { info.add(t.get(i)); break; }
        return new String[]{(turnDist + " " + turn).trim(), android.text.TextUtils.join(" · ", info)};
    }

    private void collectText(android.view.accessibility.AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        if (n == null || depth > 40 || sb.length() > 1400) return;
        if (n.isVisibleToUser()) {
            CharSequence t = n.getText(), d = n.getContentDescription();
            String id = n.getViewIdResourceName();
            if (id != null) id = id.substring(id.indexOf('/') + 1);
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            String h = "§" + r.height();   // 글자 칸 높이 — 큰 글씨가 지금 안내
            if (t != null && t.toString().trim().length() > 0)
                sb.append(id != null ? id + ":" : "").append(t.toString().trim()).append(h).append(" | ");
            else if (d != null && d.toString().trim().length() > 0)
                sb.append(id != null ? id + ":" : "").append("[").append(d.toString().trim()).append("]").append(h).append(" | ");
        }
        for (int i = 0; i < n.getChildCount(); i++) collectText(n.getChild(i), sb, depth + 1);
    }

    void startHud() { ui.removeCallbacks(hudTick); ui.post(hudTick); }

    private void startAuto() {
        startLocation();
        startHud();
        ui.post(aliveTick);
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
            registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { ui.removeCallbacks(aliveTick); ui.post(aliveTick); }
            }, f);
        } catch (Exception ignored) { }
    }

    void startLocation() {
        if (locMgr != null) return;
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        try {
            locMgr = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            Location k = locMgr.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
            if (k != null) lastLoc = k;
            locMgr.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000, 0, locListener, Looper.getMainLooper());
        } catch (Exception e) { locMgr = null; }
    }

    /** 15km/h 넘게 3초 달리면 곡명 막대로, 5초 서 있으면 원래대로 */
    private void onSpeed(float sp) {
        if (!prefs().getBoolean("auto_size", true) || splitLayout(this)) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (sp >= 4.2f) {
            slowSince = 0;
            if (fastSince == 0) fastSince = now;
            if (now - fastSince >= 3000 && !autoShrunk && (mode == MODE_FULL || mode == MODE_WEB) && videoRoot == null) {
                autoFrom = mode;
                autoChanging = true;
                setMode(MODE_STRIP);
                autoChanging = false;
                autoShrunk = true;
            }
        } else if (sp >= 0 && sp < 0.8f) {
            fastSince = 0;
            if (slowSince == 0) slowSince = now;
            if (now - slowSince >= 5000 && autoShrunk && mode == MODE_STRIP) {
                autoChanging = true;
                setMode(autoFrom);
                autoChanging = false;
                autoShrunk = false;
            }
        } else {
            fastSince = 0;
            slowSince = 0;
        }
    }

    /** 집·사진관: 저장된 위치로 네비 길안내 바로 시작 */
    void goPlace(String key) {
        String name = key.equals("home") ? "집" : "감탄사진관";
        String v = prefs().getString("place_" + key, null);
        ComponentName nav = navApp(this);
        String navPkg = nav == null ? "" : nav.getPackageName();
        String uri;
        if (v == null) {
            if (key.equals("home")) { toast("⚙에서 집 위치를 먼저 저장해 주세요"); return; }
            uri = navPkg.equals("com.nhn.android.nmap")
                    ? "nmap://search?query=" + Uri.encode(name) + "&appname=" + getPackageName()
                    : "geo:0,0?q=" + Uri.encode(name);
        } else {
            String[] ll = v.split(",");
            if (navPkg.equals("com.nhn.android.nmap"))
                uri = "nmap://navigation?dlat=" + ll[0] + "&dlng=" + ll[1] + "&dname=" + Uri.encode(name) + "&appname=" + getPackageName();
            else if (navPkg.equals("com.skt.tmap.ku"))
                uri = "tmap://route?goalx=" + ll[1] + "&goaly=" + ll[0] + "&goalname=" + Uri.encode(name);
            else
                uri = "geo:" + ll[0] + "," + ll[1] + "?q=" + ll[0] + "," + ll[1] + "(" + Uri.encode(name) + ")";
        }
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
        if (!navPkg.isEmpty() && !uri.startsWith("geo:")) i.setPackage(navPkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); }
        catch (Exception e) {
            try { Intent g = new Intent(Intent.ACTION_VIEW, Uri.parse(uri)); g.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(g); }
            catch (Exception e2) { toast("네비에서 열 수 없어요"); }
        }
    }

    boolean savePlace(String key) {
        if (lastLoc == null) return false;
        prefs().edit().putString("place_" + key, lastLoc.getLatitude() + "," + lastLoc.getLongitude()).apply();
        return true;
    }

    private void toast(String s) {
        try { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); } catch (Exception ignored) { }
    }

    /** 30초마다 살아 있다고 적어 둠 — 3분 넘게 비어 있었으면 시동을 새로 건 것 */
    private final Runnable aliveTick = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            long last = prefs().getLong("alive_at", 0);
            prefs().edit().putLong("alive_at", now).apply();
            if (now - last > 3 * 60 * 1000L) ui.postDelayed(PanelService.this::onNewDrive, 6000);
            ui.removeCallbacks(this);
            ui.postDelayed(this, 30000);
        }
    };

    private void onNewDrive() {
        startLocation();
        ui.postDelayed(() -> cleanMemory(true), 3000);   // 시동 걸 때 한 번 메모리 정리
        if (prefs().getBoolean("start_sound", true)) ui.postDelayed(this::playStart, 1500);
        if (prefs().getBoolean("auto_music", true)) ui.postDelayed(this::resumeMusic, prefs().getBoolean("start_sound", true) ? 9000 : 4000);
        if (prefs().getBoolean("commute_ask", true)) ui.postDelayed(this::maybeCommute, 2000);
    }

    // ---------- 시작음: 기본 소리 또는 내 음악 파일의 한 부분 ----------
    private android.media.MediaPlayer startPlayer;

    void playStart() {
        stopStart();
        try {
            android.media.MediaPlayer mp;
            String uri = prefs().getString("start_uri", null);
            final int startMs = prefs().getInt("start_sec", 0) * 1000;
            final int lenMs = prefs().getInt("start_len", 8) * 1000;
            if (uri != null) {
                mp = new android.media.MediaPlayer();
                mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
                mp.setDataSource(this, Uri.parse(uri));
                mp.prepare();
                if (startMs > 0) mp.seekTo(startMs);
            } else {
                mp = android.media.MediaPlayer.create(this, R.raw.start_chime);
                if (mp == null) return;
            }
            startPlayer = mp;
            mp.setOnCompletionListener(x -> stopStart());
            mp.start();
            if (uri != null) {   // 정한 길이만 틀고, 끝 1.5초는 부드럽게 줄임
                final android.media.MediaPlayer m = mp;
                final int fade = 1500, steps = 15;
                for (int i = 1; i <= steps; i++) {
                    final float v = 1f - i / (float) steps;
                    ui.postDelayed(() -> { if (startPlayer == m) m.setVolume(v, v); }, lenMs - fade + (long) fade * i / steps);
                }
                ui.postDelayed(() -> { if (startPlayer == m) stopStart(); }, lenMs + 50);
            }
        } catch (Exception e) {
            stopStart();
            toast("시작음을 틀 수 없어요");
        }
    }

    private void stopStart() {
        if (startPlayer == null) return;
        try { startPlayer.stop(); } catch (Exception ignored) { }
        try { startPlayer.release(); } catch (Exception ignored) { }
        startPlayer = null;
    }

    // ---------- 시동 인사 (기기의 한국어 음성으로 읽어 줌) ----------
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingSay = null;

    void greet() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String hi = h < 11 ? "좋은 아침이에요." : h < 17 ? "좋은 오후예요." : "좋은 저녁이에요.";
        say("싼슬라에 오신 것을 환영합니다. " + hi + " 오늘도 즐거운 운행 되세요. 자, 출발!");
    }

    void say(String text) {
        if (tts != null && ttsReady) { speakNow(text); return; }
        pendingSay = text;
        if (tts != null) return;
        tts = new android.speech.tts.TextToSpeech(getApplicationContext(), st -> {
            if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(java.util.Locale.KOREAN);
                ttsReady = r != android.speech.tts.TextToSpeech.LANG_MISSING_DATA && r != android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED;
                if (!ttsReady) toast("이 기기에 한국어 음성이 없어요");
                tts.setSpeechRate(1.0f);
                tts.setPitch(1.05f);
                if (ttsReady && pendingSay != null) { String t = pendingSay; pendingSay = null; ui.post(() -> speakNow(t)); }
            } else {
                toast("이 기기에서 음성을 쓸 수 없어요");
            }
        });
    }

    private void speakNow(String text) {
        android.os.Bundle b = new android.os.Bundle();
        b.putInt(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
        tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, b, "greet");
    }

    private void noteMusic() {
        try {
            if (ctrl == null) return;
            PlaybackState st = ctrl.getPlaybackState();
            if (st != null && st.getState() == PlaybackState.STATE_PLAYING)
                prefs().edit().putString("last_music_pkg", ctrl.getPackageName()).apply();
        } catch (Exception ignored) { }
    }

    /** 기본 음악 앱: 고른 게 없으면 VLC */
    static ComponentName musicApp(Context c) {
        ComponentName cn = resolve(c, c.getSharedPreferences("gthome", MODE_PRIVATE).getString("music_app", null));
        return cn != null ? cn : resolve(c, "org.videolan.vlc");
    }

    /** 시동 걸면 기본 음악 앱(VLC)을 이어서 재생 */
    private void resumeMusic() {
        if (CarMusic.get(this).hasFolder()) {   // 시동 음악 폴더가 있으면 싼슬라가 직접 재생
            try { if (((AudioManager) getSystemService(Context.AUDIO_SERVICE)).isMusicActive()) return; } catch (Exception ignored) { }
            CarMusic.get(this).startFolder();
            return;
        }
        ComponentName app = musicApp(this);
        String last = app != null ? app.getPackageName() : prefs().getString("last_music_pkg", null);
        if (last == null) return;
        try {
            pickController();
            if (ctrl != null) {
                PlaybackState st = ctrl.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) return;
                if (last.equals(ctrl.getPackageName())) { ctrl.getTransportControls().play(); return; }
            }
        } catch (Exception ignored) { }
        try {
            AudioManager am0 = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am0.isMusicActive()) return;
            for (int a : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON);
                mb.setPackage(last);
                mb.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(a, KeyEvent.KEYCODE_MEDIA_PLAY));
                sendBroadcast(mb);
            }
            ui.postDelayed(() -> {   // 그래도 안 나오면 일반 재생 버튼
                try {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am.isMusicActive()) return;
                    am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY));
                    am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY));
                } catch (Exception ignored) { }
            }, 2500);
        } catch (Exception ignored) { }
    }

    /** 출근길(화·수 빼고, 아침 7~11시) 시동 걸면 사진관 안내를 물어봄 — 하루 한 번 */
    private void maybeCommute() {
        String studio = prefs().getString("place_studio", null);
        if (studio == null) return;
        java.util.Calendar c = java.util.Calendar.getInstance();
        int dow = c.get(java.util.Calendar.DAY_OF_WEEK), hour = c.get(java.util.Calendar.HOUR_OF_DAY);
        if (dow == java.util.Calendar.TUESDAY || dow == java.util.Calendar.WEDNESDAY) return;
        if (hour < 7 || hour >= 11) return;
        String today = c.get(java.util.Calendar.YEAR) + "-" + c.get(java.util.Calendar.DAY_OF_YEAR);
        if (today.equals(prefs().getString("commute_day", ""))) return;
        if (lastLoc != null) {
            String[] ll = studio.split(",");
            float[] d = new float[1];
            Location.distanceBetween(lastLoc.getLatitude(), lastLoc.getLongitude(), Double.parseDouble(ll[0]), Double.parseDouble(ll[1]), d);
            if (d[0] < 1000) return;   // 이미 사진관 근처
        }
        prefs().edit().putString("commute_day", today).apply();
        showAsk("📷  사진관으로 안내할까요?", () -> goPlace("studio"));
    }

    private void showAsk(String text, Runnable yes) {
        hideAsk();
        askPill = new FrameLayout(this);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(8), dp(8), dp(8));
        row.setBackground(round(Color.parseColor("#E6111620"), dp(28)));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(17);
        row.addView(t);
        TextView ok = pillBtn("안내 시작", v -> { hideAsk(); yes.run(); });
        ok.setBackground(round(Color.parseColor("#3D6FE0"), dp(22)));
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-2, -2);
        ol.leftMargin = dp(16);
        row.addView(ok, ol);
        row.addView(pillBtn("✕", v -> hideAsk()));
        askPill.addView(row, new FrameLayout.LayoutParams(-2, -2));
        WindowManager.LayoutParams pl = new WindowManager.LayoutParams(-2, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        pl.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pl.y = statusBarH() + dp(16);
        try { wm.addView(askPill, pl); } catch (Exception e) { askPill = null; return; }
        ui.postDelayed(this::hideAsk, 25000);
    }

    private void hideAsk() {
        if (askPill == null) return;
        try { wm.removeView(askPill); } catch (Exception ignored) { }
        askPill = null;
    }

    private void openHome(String what, int slot) {
        MainActivity.otherScreen = true;
        hidePanel();
        if (splitLayout(this) && inSplit()) {   // 설정·앱 고르기는 반반을 풀고 전체 화면으로
            hidePill();
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
            ui.postDelayed(() -> openHomeNow(what, slot), 700);
            return;
        }
        openHomeNow(what, slot);
    }

    private void openHomeNow(String what, int slot) {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("mode", what);
        i.putExtra("slot", slot);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    // ------------------------------------------------------------------
    // 앱 열기 (항상 전체 화면)
    // ------------------------------------------------------------------

    static void launchFull(Context c, ComponentName cn) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setComponent(cn);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            ActivityOptions o = ActivityOptions.makeBasic();
            try {
                Method m = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
                m.invoke(o, 1); // 전체 화면
            } catch (Throwable ignored) { }
            c.startActivity(i, o.toBundle());
        } catch (Exception e) {
            try { c.startActivity(i); } catch (Exception ignored) { }
        }
    }

    static ComponentName resolve(Context c, String d) {
        if (d == null) return null;
        PackageManager pm = c.getPackageManager();
        if (d.contains("/")) {
            ComponentName cn = ComponentName.unflattenFromString(d);
            if (cn == null) return null;
            try { pm.getActivityInfo(cn, 0); return cn; } catch (Exception e) { return null; }
        }
        Intent li = pm.getLaunchIntentForPackage(d);
        return li == null ? null : li.getComponent();
    }

    static final String[] NAV_DEFAULTS = {"com.nhn.android.nmap", "com.skt.tmap.ku", "com.locnall.KimGiSaNavi", "net.daum.android.map"};

    static ComponentName navApp(Context c) {
        SharedPreferences p = c.getSharedPreferences("gthome", MODE_PRIVATE);
        ComponentName cn = resolve(c, p.getString("nav", null));
        if (cn != null) return cn;
        for (String d : NAV_DEFAULTS) { cn = resolve(c, d); if (cn != null) return cn; }
        return null;
    }

    // ------------------------------------------------------------------
    // 사진
    // ------------------------------------------------------------------

    private long interval() { return prefs().getInt("interval", 15) * 1000L; }

    private final Runnable slideTick = new Runnable() {
        @Override public void run() {
            if (attached && mode == MODE_FULL) nextPhoto();
            ui.postDelayed(this, interval());
        }
    };

    /** 휴대폰에서 사진이 새로 들어오면 바로 보여 줌 */
    void reloadPhotos() {
        loadPhotos();
        photoIdx = -1;
        if (photoA != null) nextPhoto();
    }

    void loadPhotos() {
        photos.clear();
        photos.addAll(PhotoServer.photos(this));   // 휴대폰에서 보낸 사진
        File dir = new File(getFilesDir(), "album");
        File[] fs = dir.listFiles();
        if (fs != null && fs.length > 0 && albumToken(this) != null) {
            List<File> l = new ArrayList<>();
            for (File f : fs) if (f.length() > 0 && !f.getName().endsWith(".tmp")) l.add(f);
            Collections.sort(l, (a, b) -> a.getName().compareTo(b.getName()));
            photos.addAll(l);
        }
        if (photos.isEmpty()) {
            photos.add(R.drawable.photo1);
            photos.add(R.drawable.photo2);
            photos.add(R.drawable.photo3);
        }
        if (photoIdx >= photos.size()) photoIdx = -1;
    }

    private void nextPhoto() {
        if (photos.isEmpty() || photoA == null) return;
        photoIdx = (photoIdx + 1) % photos.size();
        Bitmap bm = decode(photos.get(photoIdx), 1280);
        if (bm == null) return;
        ImageView in = showA ? photoA : photoB;
        ImageView out = showA ? photoB : photoA;
        showA = !showA;
        in.setImageBitmap(bm);
        fitTop(in);
        in.animate().alpha(1f).setDuration(1000).start();
        out.animate().alpha(0f).setDuration(1000).start();
    }

    private Bitmap decode(Object src, int max) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            if (src instanceof Integer) BitmapFactory.decodeResource(getResources(), (Integer) src, o);
            else BitmapFactory.decodeFile(((File) src).getPath(), o);
            int s = 1;
            while (o.outWidth / (s * 2) >= max || o.outHeight / (s * 2) >= max) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            if (src instanceof Integer) return BitmapFactory.decodeResource(getResources(), (Integer) src, o2);
            return BitmapFactory.decodeFile(((File) src).getPath(), o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private void fitTop(ImageView iv) {
        Drawable d = iv.getDrawable();
        int vw = iv.getWidth(), vh = iv.getHeight();
        if (d == null || vw == 0 || vh == 0) return;
        int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        float s = Math.max((float) vw / dw, (float) vh / dh);
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((vw - dw * s) / 2f, (vh - dh * s) * 0.3f);
        iv.setImageMatrix(m);
    }

    // ---------- 휴대폰 앨범 동기화 ----------
    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            syncAlbum();
            ui.postDelayed(this, 10 * 60 * 1000L);
        }
    };

    /** 차 앨범으로 쓸 테스트 액자 GT-0003 (설정에서 골라야 연결됨) */
    static final String CAR_ALBUM = "e7c1d842-0762-46a5-8620-048f90b5e80c";

    static String albumToken(Context c) {
        String t = c.getSharedPreferences("gthome", MODE_PRIVATE).getString("token", null);
        return t == null || t.isEmpty() ? null : t;
    }

    void syncAlbum() {
        final String token = albumToken(this);
        if (token == null) return;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(SB_URL + "/rest/v1/rpc/frame_manifest").openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setDoOutput(true);
                c.setRequestProperty("apikey", SB_KEY);
                c.setRequestProperty("Authorization", "Bearer " + SB_KEY);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(new JSONObject().put("p_token", token).toString().getBytes("UTF-8"));
                }
                if (c.getResponseCode() != 200) return;
                JSONObject d = new JSONObject(readAll(c.getInputStream()));
                JSONArray arr = d.optJSONArray("photos");
                if (arr == null) return;
                File dir = new File(getFilesDir(), "album");
                dir.mkdirs();
                Set<String> keep = new HashSet<>();
                boolean changed = false;
                for (int i = 0; i < Math.min(arr.length(), 60); i++) {   // 데이터 아끼려고 최대 60장
                    String path = arr.getJSONObject(i).optString("path", null);
                    if (path == null || path.isEmpty()) continue;
                    // 순서가 바뀌어도 다시 받지 않게 이름은 경로로만
                    String name = path.replaceAll("[^A-Za-z0-9._-]", "_");
                    keep.add(name);
                    File f = new File(dir, name);
                    if (f.exists() && f.length() > 0) continue;
                    if (download(SB_URL + "/storage/v1/object/public/" + BUCKET + "/" + path, f)) changed = true;
                }
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) if (!keep.contains(f.getName())) { f.delete(); changed = true; }
                if (changed) ui.post(() -> { photoIdx = -1; loadPhotos(); nextPhoto(); });
            } catch (Throwable ignored) { }
        }).start();
    }

    private boolean download(String url, File to) {
        File tmp = new File(to.getPath() + ".tmp");
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200) return false;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
            return tmp.renameTo(to);
        } catch (Throwable t) {
            tmp.delete();
            return false;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }
}
