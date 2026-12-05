package com.gtman.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 싼슬라 홈. 홈 버튼을 누르면 네비를 전체 화면으로 띄우고(패널은 PanelService가 그 위에 띄움),
 * 설정·앱 고르기 화면도 여기서 보여 준다.
 */
public class MainActivity extends Activity {

    static boolean homeMode = false;
    static boolean otherScreen = false; // 설정·앱 고르기 화면이 떠 있음

    private static final int BG = Color.parseColor("#07090D");
    private static final int CARD = Color.parseColor("#161B25");
    private static final int ACCENT = Color.parseColor("#4F8BFF");
    private static final int DIM = Color.parseColor("#9AA3B5");

    private static final String[] APP_DEFAULTS = {
            "app.revanced.android.youtube", "com.opera.browser", "org.jw.jwlibrary.mobile",
            "org.videolan.vlc", "com.vivaldi.browser", "com.android.settings",
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final String APK_URL = "https://github.com/gamtanstudio/gt-home/releases/download/latest/gt-home.apk";

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private SharedPreferences prefs() { return getSharedPreferences("gthome", MODE_PRIVATE); }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 28) {
            try { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("L"); } catch (Throwable ignored) { }
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (!prefs().getBoolean("init3", false)) {
            SharedPreferences.Editor e = prefs().edit();
            int slot = 0;
            for (String d : APP_DEFAULTS) {
                if (slot >= 6) break;
                ComponentName cn = PanelService.resolve(this, d);
                if (cn != null) e.putString("slot_" + slot++, cn.flattenToString());
            }
            e.putBoolean("init3", true).apply();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        String mode = getIntent().getStringExtra("mode");
        int slot = getIntent().getIntExtra("slot", -1);
        getIntent().removeExtra("mode");

        if (PanelService.inst == null) { homeMode = false; showSetup(); return; }
        if (pickedStart) { pickedStart = false; homeMode = false; showSettings(); askStartSec(); return; }
        if (pickedMusic) { pickedMusic = false; homeMode = false; showSettings(); return; }
        if ("settings".equals(mode)) { homeMode = false; showSettings(); return; }
        if ("apps".equals(mode)) { homeMode = false; showApps(-1); return; }
        if ("pick".equals(mode)) { homeMode = false; showApps(slot); return; }
        if ("nav".equals(mode)) { homeMode = false; showApps(-2); return; }
        if ("music".equals(mode)) { homeMode = false; showApps(-3); return; }
        showHome();
    }

    @Override
    protected void onPause() {
        super.onPause();
        homeMode = false;
        if (!prefs().getBoolean("hud_on", true)) PhotoServer.stop();
        PhotoServer.onChange = null;
    }

    @Override
    public void onBackPressed() {
        if (!homeMode) showHome();
    }

    // ======================================================================
    // 홈: 네비를 전체 화면으로
    // ======================================================================

    private void showHome() {
        homeMode = true;
        otherScreen = false;
        checkUpdate();
        askLocationOnce();
        LinearLayout box = page();
        box.setGravity(Gravity.CENTER);
        ComponentName nav = PanelService.navApp(this);
        if (nav == null) {
            box.addView(title("왼쪽에 띄울 네비를 골라 주세요"));
            box.addView(button("네비 고르기", v -> showApps(-2)));
            setContentView(box);
            if (PanelService.inst != null) PanelService.inst.showPanel();
            return;
        }
        if (PanelService.splitLayout(this) && PanelService.inst != null) {   // 반반: 왼쪽 네비, 오른쪽 싼슬라
            box.addView(button("반반 열기", v -> PanelService.inst.goSplitHome()));
            setContentView(box);
            if (prefs().getBoolean("auto_nav", true)) ui.postDelayed(() -> {
                if (homeMode && PanelService.inst != null) PanelService.inst.goSplitHome();
            }, 250);
            return;
        }
        box.addView(button("네비 열기", v -> PanelService.launchFull(this, nav)));
        setContentView(box);
        int wait = 250;
        if (PanelService.inst != null && PanelService.inst.inSplit()) {   // 반반이면 먼저 풀고
            PanelService.inst.exitSplit();
            wait = 800;
        }
        if (PanelService.inst != null) PanelService.inst.showPanel();
        if (prefs().getBoolean("auto_nav", true)) ui.postDelayed(() -> {
            if (homeMode) PanelService.launchFull(this, nav);
        }, wait);
    }

    // ======================================================================
    // 처음 한 번: 접근성 켜기
    // ======================================================================

    private void showSetup() {
        otherScreen = true;
        LinearLayout box = page();
        box.setGravity(Gravity.CENTER);
        box.addView(title("싼슬라 패널 켜기"));
        TextView t = new TextView(this);
        t.setText("설정 → 접근성 → 싼슬라 패널 → 사용");
        t.setTextColor(DIM);
        t.setTextSize(18);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = dp(10);
        box.addView(t, tl);
        box.addView(button("접근성 열기", v -> open(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        setContentView(box);
    }

    // ======================================================================
    // 설정
    // ======================================================================

    private void showSettings() {
        otherScreen = true;
        LinearLayout box = page();
        box.addView(title("싼슬라 설정"));
        ComponentName nav = PanelService.navApp(this);
        String navName = "없음";
        if (nav != null) {
            try { navName = String.valueOf(getPackageManager().getActivityInfo(nav, 0).loadLabel(getPackageManager())); }
            catch (Exception ignored) { }
        }
        boolean auto = prefs().getBoolean("auto_nav", true);
        boolean off = prefs().getBoolean("panel_off", false);

        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        list.addView(row("네비 앱", navName, v -> showApps(-2)));
        boolean split = PanelService.splitLayout(this);
        list.addView(row("화면 방식", split ? "반반(예전)" : "네비 + 아래 버튼", v -> {
            prefs().edit().putString("layout", split ? "float" : "split").apply();
            if (PanelService.inst != null) { PanelService.inst.exitSplit(); PanelService.inst.rebuild(); }
            showSettings();
        }));
        if (split) {
            boolean swap = prefs().getBoolean("split_swap", false);
            list.addView(row("네비 · 패널 자리 바꾸기", swap ? "바꿈" : "처음대로", v -> {
                prefs().edit().putBoolean("split_swap", !swap).apply();
                if (PanelService.inst != null) PanelService.inst.exitSplit();
                showSettings();
            }));
        }
        placeRow(list, "home", "🏠 집 위치");
        placeRow(list, "studio", "📷 사진관 위치");
        toggleRow(list, "auto_size", "달리면 작게 · 서면 크게");
        toggleRow(list, "start_sound", "시동 걸면 시작음");
        list.addView(row("시작음", prefs().getString("start_uri", null) == null ? "기본" : "내 음악 " + prefs().getInt("start_sec", 0) + "초부터", v -> chooseStart()));
        list.addView(row("시작음 들어보기", "▶", v -> { if (PanelService.inst != null) PanelService.inst.playStart(); }));
        toggleRow(list, "auto_music", "시동 걸면 음악 틀기");
        String mt = prefs().getString("music_tree", null), md = prefs().getString("music_dir", null);
        list.addView(row("시동 음악", md != null ? "폴더: " + md.substring(md.lastIndexOf('/') + 1)
                : mt == null ? "VLC 이어 듣기" : "폴더: " + treeName(mt), v -> chooseMusic()));
        toggleRow(list, "commute_ask", "출근길 사진관 안내 묻기");
        list.addView(row("홈 누르면 네비 자동 실행", auto ? "켬" : "끔", v -> {
            prefs().edit().putBoolean("auto_nav", !auto).apply(); showSettings(); }));
        list.addView(row("패널 보이기", off ? "끔" : "켬", v -> {
            prefs().edit().putBoolean("panel_off", !off).apply(); showSettings(); }));
        list.addView(row("패널 폭 처음대로", "", v -> {
            prefs().edit().remove("panel_w").remove("web_w").apply(); toast("다시 기본 폭으로 했어요"); }));
        list.addView(row("음악 앱", musicName(), v -> showApps(-3)));
        list.addView(row("아래 전화 버튼 앱", phoneName(), v -> showApps(-4)));
        list.addView(row("패널 오른쪽 여백", prefs().getInt("right_gap", 72) + "", v -> chooseGapFor("right_gap", "패널 오른쪽 여백")));
        list.addView(row("패널 위 여백", prefs().getInt("top_gap", 72) + "", v -> chooseGapFor("top_gap", "패널 위 여백")));
        list.addView(row("패널 아래 여백", prefs().getInt("bottom_gap", 84) + "", v -> chooseGapFor("bottom_gap", "패널 아래 여백")));
        list.addView(row("사진 넘김 간격", prefs().getInt("interval", 15) + "초", v -> chooseInterval()));
        list.addView(row("🔆 HUD (옛날 폰)", prefs().getBoolean("hud_on", true) ? "켬" : "끔", v -> showHud()));
        list.addView(row("📲 휴대폰 사진 보내기", PhotoServer.photos(this).size() + "장", v -> showReceive()));
        list.addView(row("사진 앨범 (서버)", PanelService.albumToken(this) == null ? "안 됨" : "연결됨", v -> new AlertDialog.Builder(this).setTitle("사진 앨범 연결")
                .setItems(new String[]{"GT-0003 액자로 연결", "직접 입력", "연결 끊기"}, (d, w) -> {
                    if (w == 0) prefs().edit().putString("token", PanelService.CAR_ALBUM).apply();
                    else if (w == 1) { askToken(); return; }
                    else prefs().edit().putString("token", "").apply();
                    if (PanelService.inst != null) { PanelService.inst.loadPhotos(); PanelService.inst.syncAlbum(); }
                    showSettings();
                }).show()));
        list.addView(row("인터넷 첫 화면", prefs().getString("web_home", "https://m.naver.com/"), v -> askWebHome()));
        list.addView(row("업데이트", "지금 " + versionName(), v -> update()));
        list.addView(row("위 막대 색을 바탕과 같게", "배경화면 바꾸기", v -> darkWallpaper()));
        list.addView(row("기본 홈 앱 바꾸기", "", v -> open(Settings.ACTION_HOME_SETTINGS)));
        list.addView(row("접근성 설정", "", v -> open(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        list.addView(row("개발자 옵션", "", v -> open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)));
        list.addView(row("안드로이드 설정", "", v -> open(Settings.ACTION_SETTINGS)));

        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, 0, 1f);
        sl.topMargin = dp(12);
        box.addView(sv, sl);
        box.addView(button("닫기", v -> showHome()));
        setContentView(box);
    }

    private View row(String name, String value, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(16), dp(20), dp(16));
        r.setBackground(round(CARD, dp(14)));
        TextView n = new TextView(this);
        n.setText(name);
        n.setTextColor(Color.WHITE);
        n.setTextSize(17);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(DIM);
        v.setTextSize(15);
        v.setSingleLine(true);
        v.setMaxWidth(dp(360));
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(v);
        r.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        r.setLayoutParams(lp);
        return r;
    }

    private String phoneName() {
        ComponentName c = PanelService.resolve(this, prefs().getString("dock_phone", null));
        if (c == null) return "자동";
        try { return String.valueOf(getPackageManager().getActivityInfo(c, 0).loadLabel(getPackageManager())); }
        catch (Exception e) { return "자동"; }
    }

    private String musicName() {
        ComponentName c = PanelService.musicApp(this);
        if (c == null) return "없음";
        try { return String.valueOf(getPackageManager().getActivityInfo(c, 0).loadLabel(getPackageManager())); }
        catch (Exception e) { return "없음"; }
    }

    // 위치: 달리면 작게·집/사진관 안내에 씀 — 한 번만 물어봄
    private void askLocationOnce() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (PanelService.inst != null) PanelService.inst.startLocation();
            return;
        }
        if (prefs().getBoolean("asked_loc", false)) return;
        prefs().edit().putBoolean("asked_loc", true).apply();
        requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == 42) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) pickMusicDir();
            else toast("파일 접근을 허용해야 노래 폴더를 볼 수 있어요");
            return;
        }
        if (PanelService.inst != null) PanelService.inst.startLocation();
    }

    private void placeRow(LinearLayout list, String key, String label) {
        boolean has = prefs().getString("place_" + key, null) != null;
        list.addView(row(label, has ? "저장됨" : "없음", v -> new AlertDialog.Builder(this).setTitle(label)
                .setItems(new String[]{"지금 위치로 저장", "지우기"}, (d, w) -> {
                    if (w == 0) {
                        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            prefs().edit().putBoolean("asked_loc", false).apply();
                            askLocationOnce();
                            return;
                        }
                        boolean ok = PanelService.inst != null && PanelService.inst.savePlace(key);
                        android.widget.Toast.makeText(this, ok ? "저장했어요" : "아직 위치를 못 찾았어요. 밖에서 잠시 뒤 다시 해 주세요",
                                android.widget.Toast.LENGTH_LONG).show();
                    } else prefs().edit().remove("place_" + key).apply();
                    showSettings();
                }).show()));
    }

    private void chooseStart() {
        boolean mine = prefs().getString("start_uri", null) != null;
        String[] items = mine ? new String[]{"기본 시작음", "내 음악 파일 고르기", "시작 위치 바꾸기", "틀 길이 바꾸기"}
                : new String[]{"기본 시작음", "내 음악 파일 고르기"};
        new AlertDialog.Builder(this).setTitle("시작음").setItems(items, (d, w) -> {
            if (w == 0) { prefs().edit().remove("start_uri").apply(); showSettings(); }
            else if (w == 1) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                try { startActivityForResult(i, 31); } catch (Exception e) {
                    android.widget.Toast.makeText(this, "파일을 고를 수 없어요", android.widget.Toast.LENGTH_LONG).show(); }
            } else if (w == 2) askStartSec();
            else askNumber("틀 길이(초)", "start_len", 8);
        }).show();
    }

    private boolean pickedStart = false, pickedMusic = false;

    /** 싼슬라 자체 폴더 목록 (헤드유닛에 기본 폴더 고르기 화면이 없어서) */
    private void pickMusicDir() {
        toast("노래 폴더 찾는 중…");
        new Thread(() -> {
            final java.util.List<String[]> fs = CarMusic.musicFolders(this);
            runOnUiThread(() -> {
                if (fs.isEmpty()) { toast("노래가 든 폴더를 못 찾았어요"); return; }
                String[] items = new String[fs.size()];
                for (int i = 0; i < fs.size(); i++) {
                    String p = fs.get(i)[0];
                    String name = p.substring(p.lastIndexOf('/') + 1);
                    String parent = p.substring(0, Math.max(0, p.lastIndexOf('/')));
                    items[i] = name + "  (" + fs.get(i)[1] + "곡)\n" + parent;
                }
                new AlertDialog.Builder(this).setTitle("노래 폴더 고르기").setItems(items, (d, w) -> {
                    prefs().edit().putString("music_dir", fs.get(w)[0]).remove("music_tree").apply();
                    CarMusic.get(this).stop();
                    CarMusic.get(this).startFolder();
                    toast("이 폴더 노래를 시동 걸 때 섞어서 틀게요");
                    showSettings();
                }).setNegativeButton("취소", null).show();
            });
        }).start();
    }

    private String treeName(String t) {
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(t));
            int k = id.lastIndexOf('/'); if (k < 0) k = id.lastIndexOf(':');
            return k >= 0 && k < id.length() - 1 ? id.substring(k + 1) : id;
        } catch (Exception e) { return "골라 둠"; }
    }

    private void chooseMusic() {
        String[] items = {"노래 폴더 고르기 (싼슬라가 바로 재생)", "VLC 이어 듣기 (예전 방식)", "지금 틀어 보기"};
        new AlertDialog.Builder(this).setTitle("시동 음악").setItems(items, (d, w) -> {
            if (w == 0) {
                if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, 42);
                else pickMusicDir();
            } else if (w == 1) {
                CarMusic.get(this).stop();
                prefs().edit().remove("music_tree").remove("music_dir").apply(); showSettings();
            } else {
                if (!CarMusic.get(this).hasFolder()) toast("먼저 노래 폴더를 골라 주세요");
                else { CarMusic.get(this).startFolder(); toast("섞어서 틀게요"); }
            }
        }).show();
    }

    private void askStartSec() {
        final EditText min = new EditText(this), sec = new EditText(this);
        int cur = prefs().getInt("start_sec", 0);
        min.setInputType(InputType.TYPE_CLASS_NUMBER);
        sec.setInputType(InputType.TYPE_CLASS_NUMBER);
        min.setText(String.valueOf(cur / 60));
        sec.setText(String.valueOf(cur % 60));
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(24), dp(8), dp(24), 0);
        TextView a = new TextView(this); a.setText("분");
        TextView b = new TextView(this); b.setText("초");
        r.addView(min, new LinearLayout.LayoutParams(dp(80), -2)); r.addView(a);
        r.addView(sec, new LinearLayout.LayoutParams(dp(80), -2)); r.addView(b);
        new AlertDialog.Builder(this).setTitle("시작 위치").setView(r)
                .setPositiveButton("저장", (d, w) -> {
                    int mm = 0, ss = 0;
                    try { mm = Integer.parseInt(min.getText().toString().trim()); } catch (Exception ignored) { }
                    try { ss = Integer.parseInt(sec.getText().toString().trim()); } catch (Exception ignored) { }
                    prefs().edit().putInt("start_sec", Math.max(0, mm * 60 + ss)).apply();
                    if (PanelService.inst != null) PanelService.inst.playStart();
                    showSettings();
                }).setNegativeButton("취소", null).show();
    }

    private void askNumber(String title, String key, int def) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(prefs().getInt(key, def)));
        new AlertDialog.Builder(this).setTitle(title).setView(et)
                .setPositiveButton("저장", (d, w) -> {
                    try { prefs().edit().putInt(key, Math.max(2, Math.min(30, Integer.parseInt(et.getText().toString().trim())))).apply(); }
                    catch (Exception ignored) { }
                    showSettings();
                }).setNegativeButton("취소", null).show();
    }

    @Override
    protected void onActivityResult(int code, int res, Intent data) {
        super.onActivityResult(code, res, data);
        if (code == 41 && res == RESULT_OK && data != null && data.getData() != null) {
            try { getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
            prefs().edit().putString("music_tree", data.getData().toString()).apply();
            CarMusic.get(this).startFolder();
            toast("이 폴더 노래를 시동 걸 때 섞어서 틀게요");
            pickedMusic = true;
            return;
        }
        if (code != 31 || res != RESULT_OK || data == null || data.getData() == null) return;
        try { getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (Exception ignored) { }
        prefs().edit().putString("start_uri", data.getData().toString()).putInt("start_sec", 0).apply();
        pickedStart = true;
    }

    private void toggleRow(LinearLayout list, String key, String label) {
        boolean on = prefs().getBoolean(key, true);
        list.addView(row(label, on ? "켬" : "끔", v -> { prefs().edit().putBoolean(key, !on).apply(); showSettings(); }));
    }

    private void chooseGapFor(String key, String title) {
        final int[] vals = key.equals("top_gap")
                ? new int[]{-40, -32, -24, -16, -8, 0, 24, 48, 72, 96}
                : new int[]{0, 24, 48, 72, 96, 120, 150};
        String[] names = new String[vals.length];
        for (int i = 0; i < vals.length; i++) names[i] = vals[i] == 0 ? "0" : String.valueOf(vals[i]);
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(names, (d, w) -> {
                    prefs().edit().putInt(key, vals[w]).apply(); showSettings(); })
                .show();
    }

    private void chooseInterval() {
        final int[] vals = {10, 15, 30, 60};
        new AlertDialog.Builder(this).setTitle("사진 넘김 간격")
                .setItems(new String[]{"10초", "15초", "30초", "1분"}, (d, w) -> {
                    prefs().edit().putInt("interval", vals[w]).apply(); showSettings(); })
                .show();
    }

    private void askToken() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        String cur = PanelService.albumToken(this);
        et.setText(cur == null ? "" : cur);
        new AlertDialog.Builder(this).setTitle("앨범 토큰").setView(et)
                .setPositiveButton("저장", (d, w) -> {
                    String t = et.getText().toString().trim();
                    if (t.isEmpty()) prefs().edit().putString("token", "").apply();
                    else prefs().edit().putString("token", t).apply();
                    if (PanelService.inst != null) { PanelService.inst.loadPhotos(); PanelService.inst.syncAlbum(); }
                    showSettings();
                })
                .setNegativeButton("취소", null).show();
    }

    private void askWebHome() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et.setText(prefs().getString("web_home", "https://m.naver.com/"));
        new AlertDialog.Builder(this).setTitle("인터넷 첫 화면 주소").setView(et)
                .setPositiveButton("저장", (d, w) -> {
                    String u = et.getText().toString().trim();
                    if (!u.startsWith("http")) u = "https://" + u;
                    prefs().edit().putString("web_home", u).apply();
                    showSettings();
                })
                .setNegativeButton("취소", null).show();
    }

    // ======================================================================
    // 전체 앱 / 앱 고르기
    // ======================================================================

    /** pick: -1 그냥 실행, -2 네비 고르기, -3 음악, 0~5 패널 칸, 100+칸 분할 왼쪽, 200+칸 분할 오른쪽 */
    private String splitLeft = null;

    private void showApps(int pick) {
        homeMode = false;
        otherScreen = true;
        LinearLayout box = page();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = title(pick == -2 ? "네비 고르기" : pick == -3 ? "음악 앱 고르기" : pick == -4 ? "전화 앱 고르기"
                : pick >= 200 ? "오른쪽 반에 띄울 앱" : pick >= 100 ? "왼쪽 반에 띄울 앱"
                : pick >= 0 ? "이 칸에 넣을 앱" : "전체 앱");
        top.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        if (pick >= 0 && pick < 100) {
            top.addView(small("칸 비우기", v -> {
                prefs().edit().remove("slot_" + pick).apply(); showHome(); }));
        }
        top.addView(small("닫기", v -> showHome()));
        box.addView(top);
        if (pick >= 0 && pick < 100) {
            TextView sp = new TextView(this);
            sp.setText("◧   두 앱 반반으로 저장하기");
            sp.setTextColor(Color.WHITE);
            sp.setTextSize(19);
            sp.setGravity(Gravity.CENTER);
            sp.setPadding(dp(20), dp(16), dp(20), dp(16));
            sp.setBackground(round(Color.parseColor("#3D6FE0"), dp(18)));
            sp.setOnClickListener(v -> showApps(100 + pick));
            LinearLayout.LayoutParams spl = new LinearLayout.LayoutParams(-1, -2);
            spl.topMargin = dp(14);
            box.addView(sp, spl);
        }

        final List<ResolveInfo> apps = loadApps();
        final PackageManager pm = getPackageManager();
        GridView gv = new GridView(this);
        gv.setColumnWidth(dp(120));
        gv.setNumColumns(GridView.AUTO_FIT);
        gv.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gv.setVerticalSpacing(dp(14));
        gv.setSelector(new ColorDrawable(Color.TRANSPARENT));
        gv.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return apps.size(); }
            @Override public Object getItem(int p) { return apps.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View cv, ViewGroup parent) {
                LinearLayout cell;
                if (cv == null) {
                    cell = new LinearLayout(MainActivity.this);
                    cell.setOrientation(LinearLayout.VERTICAL);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    cell.setPadding(dp(4), dp(6), dp(4), dp(6));
                    cell.addView(new ImageView(MainActivity.this), new LinearLayout.LayoutParams(dp(54), dp(54)));
                    TextView tv = new TextView(MainActivity.this);
                    tv.setTextColor(Color.parseColor("#D5DBE5"));
                    tv.setTextSize(13);
                    tv.setGravity(Gravity.CENTER);
                    tv.setMaxLines(2);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                    lp.topMargin = dp(6);
                    cell.addView(tv, lp);
                } else cell = (LinearLayout) cv;
                ResolveInfo r = apps.get(p);
                ((ImageView) cell.getChildAt(0)).setImageDrawable(r.loadIcon(pm));
                ((TextView) cell.getChildAt(1)).setText(r.loadLabel(pm));
                return cell;
            }
        });
        gv.setOnItemClickListener((parent, view, pos, id) -> {
            ResolveInfo r = apps.get(pos);
            ComponentName cn = new ComponentName(r.activityInfo.packageName, r.activityInfo.name);
            if (pick == -2) {
                prefs().edit().putString("nav", cn.flattenToString()).apply();
                showHome();
            } else if (pick == -4) {
                prefs().edit().putString("dock_phone", cn.flattenToString()).apply();
                showSettings();
            } else if (pick == -3) {
                prefs().edit().putString("music_app", cn.flattenToString()).apply();
                PanelService.launchFull(this, cn);
            } else if (pick >= 200) {
                if (splitLeft != null) prefs().edit().putString("slot_" + (pick - 200),
                        "split:" + splitLeft + "|" + cn.flattenToString()).apply();
                splitLeft = null;
                showHome();
            } else if (pick >= 100) {
                splitLeft = cn.flattenToString();
                showApps(pick + 100);
            } else if (pick >= 0) {
                prefs().edit().putString("slot_" + pick, cn.flattenToString()).apply();
                showHome();
            } else {
                PanelService.launchFull(this, cn);
            }
        });
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, 0, 1f);
        gl.topMargin = dp(12);
        box.addView(gv, gl);
        setContentView(box);
    }

    private List<ResolveInfo> loadApps() {
        PackageManager pm = getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> all = pm.queryIntentActivities(i, 0);
        List<ResolveInfo> out = new ArrayList<>();
        Map<ResolveInfo, String> labels = new HashMap<>();
        for (ResolveInfo r : all) {
            if (getPackageName().equals(r.activityInfo.packageName)) continue;
            labels.put(r, String.valueOf(r.loadLabel(pm)));
            out.add(r);
        }
        Collator col = Collator.getInstance(Locale.KOREAN);
        Collections.sort(out, (a, b) -> col.compare(labels.get(a), labels.get(b)));
        return out;
    }

    // ======================================================================
    // 업데이트 / 배경화면
    // ======================================================================

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    // 시동 걸고 홈이 뜰 때 새 버전이 있으면 물어봄 (6시간에 한 번 확인, "나중에"는 하루 쉼)
    private static boolean upBusy = false;

    private void checkUpdate() {
        if (upBusy) return;
        long now = System.currentTimeMillis();
        SharedPreferences p = prefs();
        if (now - p.getLong("up_checked", 0) < 6L * 3600 * 1000) return;
        if (now < p.getLong("up_snooze", 0)) return;
        p.edit().putLong("up_checked", now).apply();
        upBusy = true;
        new Thread(() -> {
            int code = 0;
            String name = "";
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                        new java.net.URL(APK_URL.replace("gt-home.apk", "gt-home.json")).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                c.setInstanceFollowRedirects(true);
                if (c.getResponseCode() == 200) {
                    java.io.InputStream in = c.getInputStream();
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                    in.close();
                    org.json.JSONObject o = new org.json.JSONObject(b.toString("UTF-8"));
                    code = o.optInt("code", 0);
                    name = o.optString("name", "");
                }
                c.disconnect();
            } catch (Exception ignored) { }
            upBusy = false;
            int mine = 0;
            try { mine = (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); } catch (Exception ignored) { }
            if (code <= mine) return;
            final String ver = name;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    new AlertDialog.Builder(this)
                            .setTitle("싼슬라 새 버전이 있어요")
                            .setMessage((ver.isEmpty() ? "" : ver + " ") + "업데이트할까요?")
                            .setPositiveButton("업데이트", (d, w) -> update())
                            .setNegativeButton("나중에", (d, w) ->
                                    prefs().edit().putLong("up_snooze", System.currentTimeMillis() + 24L * 3600 * 1000).apply())
                            .show();
                } catch (Exception ignored) { }
            });
        }).start();
    }

    private void update() {
        try {
            final android.app.DownloadManager dm = (android.app.DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request r = new android.app.DownloadManager.Request(android.net.Uri.parse(APK_URL));
            r.setTitle("싼슬라 업데이트");
            r.setMimeType("application/vnd.android.package-archive");
            r.setDestinationInExternalFilesDir(this, android.os.Environment.DIRECTORY_DOWNLOADS,
                    "gt-home-" + System.currentTimeMillis() + ".apk");
            r.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            final long id = dm.enqueue(r);
            toast("업데이트 받는 중…");
            getApplicationContext().registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (i.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                    try { c.unregisterReceiver(this); } catch (Exception ignored) { }
                    android.net.Uri u = dm.getUriForDownloadedFile(id);
                    if (u == null) { Toast.makeText(c, "받기 실패 — 인터넷을 확인해 주세요", Toast.LENGTH_LONG).show(); return; }
                    Intent in = new Intent(Intent.ACTION_VIEW);
                    in.setDataAndType(u, "application/vnd.android.package-archive");
                    in.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(in); } catch (Exception e) { Toast.makeText(c, "설치 화면을 열 수 없어요", Toast.LENGTH_LONG).show(); }
                }
            }, new android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE));
        } catch (Exception e) {
            toast("업데이트를 시작할 수 없어요");
        }
    }

    private void darkWallpaper() {
        try {
            Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            b.eraseColor(BG);
            android.app.WallpaperManager.getInstance(this).setBitmap(b);
            toast("배경화면을 바꿨어요");
        } catch (Exception e) {
            toast("배경화면을 바꿀 수 없어요");
        }
    }

    // ======================================================================
    // 부품
    // ======================================================================

    // HUD: 옛날 폰으로 QR 찍으면 속도·안내 화면이 열림
    private void showHud() {
        homeMode = false;
        otherScreen = true;
        prefs().edit().putBoolean("hud_on", true).apply();
        PhotoServer.start(this);
        if (PanelService.inst != null) PanelService.inst.startHud();
        LinearLayout box = page();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title("HUD 폰으로 찍기"), new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(small("HUD 끄기", v -> { prefs().edit().putBoolean("hud_on", false).apply(); PhotoServer.stop(); showSettings(); }));
        top.addView(small("닫기", v -> showSettings()));
        box.addView(top);
        LinearLayout mid = new LinearLayout(this);
        mid.setGravity(Gravity.CENTER);
        String base = PhotoServer.address();
        if (base == null || !PhotoServer.running()) {
            TextView no = new TextView(this);
            no.setText("휴대폰 핫스팟에 연결해 주세요");
            no.setTextColor(Color.WHITE);
            no.setTextSize(20);
            mid.addView(no);
        } else {
            String url = base + "/hud";
            mid.addView(qrView(url), new LinearLayout.LayoutParams(dp(300), dp(300)));
            TextView addr = new TextView(this);
            addr.setText(url);
            addr.setTextColor(Color.parseColor("#8FA3BF"));
            addr.setTextSize(16);
            addr.setPadding(dp(40), 0, 0, 0);
            mid.addView(addr);
        }
        box.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(box);
    }

    private ImageView qrView(String url) {
        ImageView qr = new ImageView(this);
        try {
            com.google.zxing.common.BitMatrix bm = new com.google.zxing.qrcode.QRCodeWriter()
                    .encode(url, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600);
            Bitmap b = Bitmap.createBitmap(600, 600, Bitmap.Config.RGB_565);
            for (int x = 0; x < 600; x++) for (int y = 0; y < 600; y++) b.setPixel(x, y, bm.get(x, y) ? Color.BLACK : Color.WHITE);
            qr.setImageBitmap(b);
        } catch (Exception ignored) { }
        return qr;
    }

    // 휴대폰 → 차 사진 보내기: QR 찍으면 휴대폰에서 사진 고르는 화면이 열림
    private void showReceive() {
        homeMode = false;
        otherScreen = true;
        PhotoServer.start(this);
        LinearLayout box = page();
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title("휴대폰 카메라로 찍기"), new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(small("닫기", v -> { if (!prefs().getBoolean("hud_on", true)) PhotoServer.stop(); PhotoServer.onChange = null; showSettings(); }));
        box.addView(top);
        LinearLayout mid = new LinearLayout(this);
        mid.setGravity(Gravity.CENTER);
        String url = PhotoServer.address();
        if (url == null || !PhotoServer.running()) {
            TextView no = new TextView(this);
            no.setText("휴대폰 핫스팟에 연결해 주세요");
            no.setTextColor(Color.WHITE);
            no.setTextSize(20);
            mid.addView(no);
        } else {
            ImageView qr = new ImageView(this);
            try {
                com.google.zxing.common.BitMatrix bm = new com.google.zxing.qrcode.QRCodeWriter()
                        .encode(url, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600);
                Bitmap b = Bitmap.createBitmap(600, 600, Bitmap.Config.RGB_565);
                for (int x = 0; x < 600; x++) for (int y = 0; y < 600; y++) b.setPixel(x, y, bm.get(x, y) ? Color.BLACK : Color.WHITE);
                qr.setImageBitmap(b);
            } catch (Exception ignored) { }
            LinearLayout.LayoutParams ql = new LinearLayout.LayoutParams(dp(300), dp(300));
            mid.addView(qr, ql);
            LinearLayout side = new LinearLayout(this);
            side.setOrientation(LinearLayout.VERTICAL);
            side.setPadding(dp(40), 0, 0, 0);
            final TextView count = new TextView(this);
            count.setTextColor(Color.WHITE);
            count.setTextSize(28);
            count.setText("받은 사진 " + PhotoServer.photos(this).size() + "장");
            side.addView(count);
            TextView addr = new TextView(this);
            addr.setText(url);
            addr.setTextColor(Color.parseColor("#8FA3BF"));
            addr.setTextSize(16);
            addr.setPadding(0, dp(12), 0, 0);
            side.addView(addr);
            mid.addView(side);
            PhotoServer.onChange = () -> count.setText("받은 사진 " + PhotoServer.photos(this).size() + "장");
        }
        box.addView(mid, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(box);
    }

    private LinearLayout page() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(32), dp(24), dp(32), dp(20));
        return box;
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(24);
        return t;
    }

    private TextView button(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(18);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(28), dp(14), dp(28), dp(14));
        t.setBackground(round(ACCENT, dp(28)));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(20);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView small(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setPadding(dp(18), dp(10), dp(18), dp(10));
        t.setBackground(round(CARD, dp(22)));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(10);
        t.setLayoutParams(lp);
        return t;
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    private void open(String action) {
        try { startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception ignored) { }
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
