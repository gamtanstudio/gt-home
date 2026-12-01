package com.gtman.home;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 시동 음악: 골라 둔 폴더의 노래를 섞어서 싼슬라가 직접 틀어 줌 (VLC 안 거침).
 * 다른 앱이 음악을 틀면(오디오 포커스를 가져가면) 알아서 멈춤.
 */
class CarMusic {
    private static CarMusic inst;
    static CarMusic get(Context c) { if (inst == null) inst = new CarMusic(c.getApplicationContext()); return inst; }

    private final Context c;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private MediaPlayer mp;
    private MediaSession ses;
    private AudioFocusRequest afr;
    private final List<Uri> list = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private int idx = 0, fails = 0;
    private boolean pausedByFocus = false;

    private CarMusic(Context c) {
        this.c = c;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    }

    private android.content.SharedPreferences prefs() { return c.getSharedPreferences("gthome", Context.MODE_PRIVATE); }

    boolean hasFolder() { return prefs().getString("music_dir", null) != null || prefs().getString("music_tree", null) != null; }

    static boolean isAudio(String name) {
        String lo = name == null ? "" : name.toLowerCase();
        return lo.endsWith(".mp3") || lo.endsWith(".m4a") || lo.endsWith(".flac")
                || lo.endsWith(".wav") || lo.endsWith(".ogg") || lo.endsWith(".aac");
    }

    /** 기기 안에서 노래가 들어 있는 폴더 목록: {경로, 곡 수} (곡 많은 순) */
    static List<String[]> musicFolders(Context c) {
        java.util.Map<String, Integer> m = new java.util.HashMap<>();
        try (Cursor cur = c.getContentResolver().query(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{android.provider.MediaStore.Audio.Media.DATA}, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                String d = cur.getString(0);
                if (d == null) continue;
                int k = d.lastIndexOf('/');
                if (k <= 0) continue;
                String dir = d.substring(0, k);
                m.put(dir, m.getOrDefault(dir, 0) + 1);
            }
        } catch (Exception ignored) { }
        // USB·SD카드는 미디어 목록에 안 잡히는 경우가 많아서 직접 찾아보기
        java.util.Set<String> roots = removableRoots(c);
        if (m.isEmpty()) roots.add("/sdcard");
        for (String r : roots) walkDirs(new java.io.File(r), m, 0);
        List<String[]> out = new ArrayList<>();
        for (java.util.Map.Entry<String, Integer> e : m.entrySet()) out.add(new String[]{e.getKey(), String.valueOf(e.getValue())});
        Collections.sort(out, (x, y) -> Integer.parseInt(y[1]) - Integer.parseInt(x[1]));
        return out;
    }

    /** USB·SD카드 등 내부 저장소가 아닌 저장 장치들의 맨 위 경로 */
    static java.util.Set<String> removableRoots(Context c) {
        java.util.Set<String> roots = new java.util.LinkedHashSet<>();
        try {   // 안드로이드가 알고 있는 저장 장치
            android.os.storage.StorageManager sm = (android.os.storage.StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            for (android.os.storage.StorageVolume v : sm.getStorageVolumes()) {
                if (v.isPrimary()) continue;
                try {
                    String p = (String) v.getClass().getMethod("getPath").invoke(v);
                    if (p != null) roots.add(p);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        try {   // 앱 폴더 경로에서 장치 맨 위 찾기
            for (java.io.File f : c.getExternalFilesDirs(null)) {
                if (f == null) continue;
                String p = f.getPath(); int k = p.indexOf("/Android/");
                if (k > 0 && !p.startsWith("/storage/emulated")) roots.add(p.substring(0, k));
            }
        } catch (Exception ignored) { }
        for (String base : new String[]{"/storage", "/mnt/media_rw", "/mnt"}) {
            java.io.File[] st = new java.io.File(base).listFiles();
            if (st == null) continue;
            for (java.io.File f : st) {
                String n = f.getName();
                if (n.equals("self") || n.equals("emulated") || n.equals("runtime") || n.equals("user")
                        || n.equals("asec") || n.equals("obb") || n.equals("secure") || n.equals("appfuse")
                        || n.equals("sdcard") || n.equals("media_rw") || n.equals("expand") || n.equals("vendor")
                        || n.equals("product") || n.equals("installer") || n.equals("pass_through")) continue;
                if (f.isDirectory() && f.canRead()) roots.add(f.getPath());
            }
        }
        return roots;
    }

    private static void walkDirs(java.io.File dir, java.util.Map<String, Integer> m, int depth) {
        if (depth > 4 || m.size() > 300) return;
        java.io.File[] fs = dir.listFiles();
        if (fs == null) return;
        int n = 0;
        for (java.io.File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) { if (!f.getName().equals("Android")) walkDirs(f, m, depth + 1); }
            else if (isAudio(f.getName())) n++;
        }
        if (n > 0) m.put(dir.getPath(), n);
    }

    /** 경로 폴더(하위 폴더 포함)의 노래 */
    private void scanDir(String dir, List<Uri> out, List<String> names) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        try (Cursor cur = c.getContentResolver().query(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{android.provider.MediaStore.Audio.Media.DATA}, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                String d = cur.getString(0);
                if (d == null || !d.startsWith(dir + "/")) continue;
                if (!new java.io.File(d).exists() || !seen.add(d)) continue;
                out.add(Uri.fromFile(new java.io.File(d)));
                names.add(baseName(d));
            }
        } catch (Exception ignored) { }
        walkFiles(new java.io.File(dir), out, names, seen, 0);
    }

    private void walkFiles(java.io.File dir, List<Uri> out, List<String> names, java.util.Set<String> seen, int depth) {
        if (depth > 4 || out.size() > 2000) return;
        java.io.File[] fs = dir.listFiles();
        if (fs == null) return;
        for (java.io.File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) walkFiles(f, out, names, seen, depth + 1);
            else if (isAudio(f.getName()) && seen.add(f.getPath())) { out.add(Uri.fromFile(f)); names.add(baseName(f.getName())); }
        }
    }

    private static String baseName(String p) {
        int s = p.lastIndexOf('/'); String n = s >= 0 ? p.substring(s + 1) : p;
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    boolean isOn() { return mp != null; }

    /** 폴더 노래를 처음부터 섞어서 재생 (다른 스레드에서 목록 만들고 재생) */
    void startFolder() {
        final String t = prefs().getString("music_tree", null);
        final String dir = prefs().getString("music_dir", null);
        if (t == null && dir == null) return;
        new Thread(() -> {
            List<Uri> u = new ArrayList<>();
            List<String> n = new ArrayList<>();
            if (dir != null) scanDir(dir, u, n);
            else try {
                Uri tree = Uri.parse(t);
                scan(tree, DocumentsContract.getTreeDocumentId(tree), u, n, 0);
            } catch (Exception ignored) { }
            if (u.isEmpty()) return;
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < u.size(); i++) order.add(i);
            Collections.shuffle(order);
            ui.post(() -> {
                list.clear(); names.clear();
                for (int i : order) { list.add(u.get(i)); names.add(n.get(i)); }
                idx = 0; fails = 0;
                playIdx();
            });
        }).start();
    }

    private void scan(Uri tree, String docId, List<Uri> out, List<String> names, int depth) {
        if (depth > 3 || out.size() > 2000) return;
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor cur = c.getContentResolver().query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cur == null) return;
            while (cur.moveToNext()) {
                String id = cur.getString(0), name = cur.getString(1), mime = cur.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) { scan(tree, id, out, names, depth + 1); continue; }
                String lo = name == null ? "" : name.toLowerCase();
                boolean audio = (mime != null && mime.startsWith("audio/"))
                        || lo.endsWith(".mp3") || lo.endsWith(".m4a") || lo.endsWith(".flac")
                        || lo.endsWith(".wav") || lo.endsWith(".ogg") || lo.endsWith(".aac");
                if (!audio) continue;
                out.add(DocumentsContract.buildDocumentUriUsingTree(tree, id));
                int dot = name.lastIndexOf('.');
                names.add(dot > 0 ? name.substring(0, dot) : name);
            }
        } catch (Exception ignored) { }
    }

    private void playIdx() {
        if (list.isEmpty()) return;
        if (idx < 0) idx = list.size() - 1;
        if (idx >= list.size()) { idx = 0; Collections.shuffle(list); }   // 한 바퀴 돌면 다시 섞기
        releasePlayer();
        if (!focus()) return;
        final Uri u = list.get(idx);
        final String fallback = idx < names.size() ? names.get(idx) : "";
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setDataSource(c, u);
            mp.setOnPreparedListener(p -> { fails = 0; p.start(); session(); meta(u, fallback); state(PlaybackState.STATE_PLAYING); });
            mp.setOnCompletionListener(p -> { idx++; playIdx(); });
            mp.setOnErrorListener((p, w, e) -> {
                if (++fails > 5) { stop(); return true; }
                idx++; ui.post(this::playIdx); return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            if (++fails <= 5) { idx++; ui.post(this::playIdx); } else stop();
        }
    }

    void next() { if (mp == null && !list.isEmpty()) { playIdx(); return; } idx++; playIdx(); }

    void prev() {
        if (mp != null && mp.getCurrentPosition() > 4000) { mp.seekTo(0); return; }   // 4초 넘게 들었으면 처음으로
        idx--; playIdx();
    }

    void toggle() { if (mp != null && mp.isPlaying()) pause(); else resume(); }

    void pause() {
        if (mp == null) return;
        try { mp.pause(); } catch (Exception ignored) { }
        state(PlaybackState.STATE_PAUSED);
    }

    void resume() {
        if (mp == null) { if (!list.isEmpty()) playIdx(); else startFolder(); return; }
        if (!focus()) return;
        try { mp.start(); } catch (Exception ignored) { }
        state(PlaybackState.STATE_PLAYING);
    }

    void stop() {
        releasePlayer();
        state(PlaybackState.STATE_STOPPED);
        if (ses != null) { try { ses.setActive(false); ses.release(); } catch (Exception ignored) { } ses = null; }
        if (afr != null) { try { am.abandonAudioFocusRequest(afr); } catch (Exception ignored) { } }
    }

    private void releasePlayer() {
        if (mp == null) return;
        try { mp.release(); } catch (Exception ignored) { }
        mp = null;
    }

    // ---------- 다른 앱이 소리를 가져가면 멈춤 ----------
    private final AudioManager.OnAudioFocusChangeListener focusCb = f -> ui.post(() -> {
        if (f == AudioManager.AUDIOFOCUS_LOSS) { pausedByFocus = false; stop(); }
        else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { if (mp != null && mp.isPlaying()) { pausedByFocus = true; pause(); } }
        else if (f == AudioManager.AUDIOFOCUS_GAIN) { if (pausedByFocus) { pausedByFocus = false; resume(); } }
    });

    private boolean focus() {
        if (afr == null) {
            afr = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusCb, ui).build();
        }
        return am.requestAudioFocus(afr) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    // ---------- 곡명 막대·운전대 버튼과 연결 ----------
    private void session() {
        if (ses != null) return;
        ses = new MediaSession(c, "sansla-music");
        ses.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onStop() { stop(); }
        }, ui);
        ses.setActive(true);
    }

    private void state(int s) {
        if (ses == null) return;
        long pos = 0;
        try { if (mp != null) pos = mp.getCurrentPosition(); } catch (Exception ignored) { }
        ses.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(s, pos, 1f).build());
    }

    private void meta(Uri u, String fallback) {
        final MediaSession s = ses;
        new Thread(() -> {
            String title = fallback, artist = "";
            Bitmap art = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(c, u);
                String t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                String a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                if (t != null && !t.trim().isEmpty()) title = t.trim();
                if (a != null) artist = a.trim();
                byte[] pic = r.getEmbeddedPicture();
                if (pic != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 2;
                    art = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                }
            } catch (Exception ignored) {
            } finally {
                try { r.release(); } catch (Exception ignored) { }
            }
            final String ft = title, fa = artist;
            final Bitmap fb = art;
            ui.post(() -> {
                if (s == null || s != ses) return;
                MediaMetadata.Builder b = new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, ft)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, fa);
                if (fb != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, fb);
                s.setMetadata(b.build());
            });
        }).start();
    }
}
