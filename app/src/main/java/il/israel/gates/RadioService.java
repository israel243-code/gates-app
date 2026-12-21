package il.israel.gates;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaLibraryService;
import androidx.media3.session.MediaSession;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;

/**
 * 📻 20/12 (הבעלים: "רדיו בלי פרסומות, כל התחנות הישראליות, גם באנדרואיד אוטו, במקום השערים"):
 * נגן רדיו של גוגל (Media3, באישור הבעלים). השידור ישיר מהתחנות (assets/radio/stations.json), הלוגואים ב-assets/radio/<id>.png.
 * ברכב: לשוניות "מועדפים" / "כל התחנות" עם הלוגואים, הבא / הקודם = התחנה הבאה. השהיה = ניתוק, וחזרה = מתחברים מחדש לשידור החי
 * (בלי להמשיך מאיפה שעצרנו). נפילת אינטרנט = התחברות מחדש לבד.
 */
public class RadioService extends MediaLibraryService {
    static volatile String curId = "", state = "stop"; // לגשר בדף: radioState()
    private MediaLibrarySession session;
    private ExoPlayer exo;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int fails = 0, directFails = 0;
    private String loggedId = "";
    private St cs0() { MediaItem m = exo == null ? null : exo.getCurrentMediaItem(); return m == null ? null : find(this, m.mediaId); }

    // ---------- התחנות ----------
    // 20/12 (הבעלים: "פרסומות כמו בטיון אין"): תחנות כאן עוברות ב-Triton (StreamTheWorld) שמכניסה פרסומות משלה.
    // direct = השידור הישיר של כאן (HLS, פתוח רק בישראל); kan = שמות שרת לחיפוש הכתובת הישירה מהטלפון (probeKan).
    static final class St { String id, name, sub, url; volatile String direct; String[] kan = new String[0]; }
    static boolean viaDirect(St s) { return s.direct != null && !s.direct.isEmpty(); }
    static String srcLabel(St s) { return viaDirect(s) ? "שידור ישיר של כאן" : s.kan.length > 0 ? "מחפש את השידור הישיר של כאן…" : ""; }
    // 21/12 (הבעלים: "לשום תחנה שלא יהיו פרסומות"): תחנת כאן בלי כתובת ישירה לא מתנגנת דרך Triton – כתובת ריקה (שגיאה) + חיפוש מיד
    static String uri(St s) { return viaDirect(s) ? s.direct : s.kan.length > 0 ? "about:noads" : s.url; }
    private static List<St> cache;
    static synchronized List<St> stations(Context c) {
        if (cache != null) return cache;
        List<St> l = new ArrayList<>();
        try (InputStream in = c.getAssets().open("radio/stations.json"); Scanner sc = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
            JSONArray a = new JSONArray(sc.hasNext() ? sc.next() : "[]");
            for (int i = 0; i < a.length(); i++) { JSONObject o = a.getJSONObject(i); St s = new St(); s.id = o.getString("id"); s.name = o.getString("name"); s.sub = o.optString("sub"); s.url = o.getString("url");
                JSONArray k = o.optJSONArray("kan"); if (k != null) { s.kan = new String[k.length()]; for (int j = 0; j < k.length(); j++) s.kan[j] = k.getString(j); }
                String d = prefs(c).getString("direct:" + s.id, null); // נמצא בחיפוש / "" = לא עובד
                s.direct = d != null && !d.isEmpty() ? d : o.optString("direct", ""); l.add(s); } // 21/12: "" ישן מגיבוי שנכשל לא דורס את הכתובת הקבועה
        } catch (Exception e) { /* אין רשימה */ }
        return cache = l;
    }
    static St find(Context c, String id) { for (St s : stations(c)) if (s.id.equals(id)) return s; return null; }
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("radio", Context.MODE_PRIVATE); }
    static List<String> favs(Context c) { String f = prefs(c).getString("fav", ""); return f.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(f.split(","))); }

    /** סדר התחנות: מועדפים קודם, אחר כך כל השאר */
    static List<St> ordered(Context c) {
        List<St> out = new ArrayList<>(); List<String> f = favs(c);
        for (String id : f) { St s = find(c, id); if (s != null) out.add(s); }
        for (St s : stations(c)) if (!f.contains(s.id)) out.add(s);
        return out;
    }

    static MediaItem item(St s) {
        boolean d = viaDirect(s);
        return new MediaItem.Builder().setMediaId(s.id).setUri(uri(s)).setMimeType(d ? androidx.media3.common.MimeTypes.APPLICATION_M3U8 : null)
                .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(d ? 30000 : C.TIME_UNSET).build()) // 21/12: כאן (HLS) – 30 שנ׳ מאחור = מרווח נגד ניתוקים
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(s.name).setDisplayTitle(s.name).setArtist(s.sub).setSubtitle(s.sub).setStation(s.name)
                        .setArtworkUri(Uri.parse("content://" + RadioArt.AUTH + "/" + s.id + ".png"))
                        .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION).build()).build();
    }
    private static MediaItem folder(String id, String title) {
        return new MediaItem.Builder().setMediaId(id).setMediaMetadata(new MediaMetadata.Builder().setTitle(title)
                .setIsPlayable(false).setIsBrowsable(true).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS).build()).build();
    }


    // ---------- שליטה מהדף באפליקציה (GatesApp.radioPlay / radioStop) ----------
    private static ListenableFuture<androidx.media3.session.MediaController> ctl;
    static void withCtl(Context c, java.util.function.Consumer<androidx.media3.session.MediaController> f) {
        Context a = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                if (ctl == null || (ctl.isDone() && !ctl.get().isConnected())) ctl = new androidx.media3.session.MediaController.Builder(a,
                        new androidx.media3.session.SessionToken(a, new android.content.ComponentName(a, RadioService.class))).buildAsync();
                final ListenableFuture<androidx.media3.session.MediaController> fu = ctl;
                fu.addListener(() -> { try { f.accept(fu.get()); } catch (Exception e) { ctl = null; } }, androidx.core.content.ContextCompat.getMainExecutor(a));
            } catch (Exception e) { ctl = null; }
        });
    }
    static void play(Context c, String id) {
        if (find(c, id) == null) return;
        withCtl(c, m -> { m.setMediaItem(new MediaItem.Builder().setMediaId(id).build()); m.prepare(); m.play(); });
    }
    static void stop(Context c) { withCtl(c, m -> m.pause()); }
    static void setFavs(Context c, String csv) {
        StringBuilder b = new StringBuilder();
        for (String id : csv == null ? new String[0] : csv.split(",")) if (find(c, id) != null && b.indexOf(id + ",") < 0) b.append(id).append(',');
        prefs(c).edit().putString("fav", b.length() > 0 ? b.substring(0, b.length() - 1) : "").apply();
    }
    static String stateJson() { return "{\"id\":\"" + curId + "\",\"st\":\"" + state + "\"}"; }

    // 20/12 (הבעלים: "האפליקציה לא מפסיקה לשדר כשאני מתחיל להקליט הודעה"): הקלטה בוואטסאפ לא תמיד מבקשת את השמע,
    // אז מקשיבים להקלטות במכשיר: אפליקציה אחרת מקליטה = עוצרים; סיימה = ממשיכים (רק אם אנחנו עצרנו).
    // + חזרת אינטרנט (הסים ברכב) = מתחברים מחדש מיד, בלי לחכות לניסיון הבא.
    private boolean micPaused = false;
    private android.media.AudioManager.AudioRecordingCallback recCb;
    private android.net.ConnectivityManager.NetworkCallback netCb;
    private void watchMicAndNet() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            recCb = new android.media.AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(List<android.media.AudioRecordingConfiguration> cfg) {
                    boolean rec = cfg != null && !cfg.isEmpty();
                    if (rec && exo.isPlaying()) { micPaused = true; exo.pause(); }
                    else if (!rec && micPaused) { micPaused = false; if (exo.getMediaItemCount() > 0) { exo.seekToDefaultPosition(); exo.prepare(); exo.play(); } }
                }
            };
            am.registerAudioRecordingCallback(recCb, main);
        } catch (Throwable t) { /* מכשיר ישן */ }
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            netCb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(@NonNull android.net.Network n) {
                    main.post(() -> { if (exo.getPlayWhenReady() && exo.getPlayerError() != null && exo.getMediaItemCount() > 0) { fails = 0; exo.prepare(); } });
                }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Throwable t) { /* בלי */ }
    }
    private void unwatch() {
        try { if (recCb != null) ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).unregisterAudioRecordingCallback(recCb); } catch (Throwable t) { }
        try { if (netCb != null) ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Throwable t) { }
    }

    // 20/12: חיפוש הכתובות הישירות של כאן מהטלפון (בישראל – מהשרת בגרמניה זה חסום). פעם ביום, ברקע:
    // לכל תחנת כאן בלי כתובת: שם שרת שקיים (DNS) × מספר שידור סביב זה של כאן ב (2024811) → playlist.m3u8 שמתחיל ב-#EXTM3U.
    private volatile boolean probing = false;
    private void probeKan() { probeKan(false); }
    private void probeKan(boolean now) {
        final SharedPreferences pr = prefs(this);
        if (probing) return;
        long ago = System.currentTimeMillis() - pr.getLong("kanProbe", 0);
        if (ago < (now ? 600000L : 86400000L)) return; // כשמנגנים תחנה בלי כתובת – לכל היותר פעם ב-10 דק׳
        probing = true;
        pr.edit().putLong("kanProbe", System.currentTimeMillis()).apply();
        new Thread(() -> {
            for (St s : stations(this)) {
                if (s.kan.length == 0) continue;
                if (viaDirect(s) && okM3u8(s.direct)) continue;
                String found = "";
                for (String host : s.kan) {
                    String h = host + ".media.kan.org.il";
                    try { java.net.InetAddress a = java.net.InetAddress.getByName(h); if (a.isLoopbackAddress()) continue; } catch (Exception e) { continue; }
                    for (int n = 2024800; n <= 2024840 && found.isEmpty(); n++) {
                        String u = "https://" + h + "/hls/live/" + n + "/" + n + "/playlist.m3u8";
                        if (okM3u8(u)) found = u;
                    }
                    if (!found.isEmpty()) break;
                }
                if (found.isEmpty() && viaDirect(s)) continue; // כתובת קבועה (כאן ב') / שנמצאה קודם – לא נמחקת בגלל נפילה רגעית
                s.direct = found; pr.edit().putString("direct:" + s.id, found).apply();
                LocalEngine.log("📻 חיפוש שידור ישיר – " + s.name + ": " + (found.isEmpty() ? "לא נמצא (לא מתנגנת, בלי פרסומות)" : "נמצא"));
            }
            probing = false;
            main.post(() -> { // התחנה שמנסים לנגן עכשיו קיבלה כתובת – מנגנים
                MediaItem cm = exo == null ? null : exo.getCurrentMediaItem(); St cs = cm == null ? null : find(this, cm.mediaId);
                if (cs != null && viaDirect(cs) && exo.getPlayWhenReady() && exo.getPlayerError() != null) { exo.replaceMediaItem(exo.getCurrentMediaItemIndex(), item(cs)); exo.prepare(); }
            });
        }, "kan-probe").start();
    }
    static boolean okM3u8(String u) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection(); c.setConnectTimeout(4000); c.setReadTimeout(4000);
            if (c.getResponseCode() != 200) return false;
            byte[] b = new byte[7]; int n = c.getInputStream().read(b);
            return n == 7 && "#EXTM3U".equals(new String(b, "US-ASCII"));
        } catch (Exception e) { return false; } finally { if (c != null) c.disconnect(); }
    }

    // ---------- הנגן ----------
    @Override
    public void onCreate() {
        super.onCreate();
        LocalEngine.init(this);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8000).setReadTimeoutMs(20000).setUserAgent("Mozilla/5.0 (Linux; Android) GatesRadio");
        exo = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                // 20/12 (הבעלים: "ברכב מלא ניתוקים"): שומרים עד דקה מראש (היה 30 שנ׳) – נפילה קצרה של הסים לא נשמעת;
                // 21/12 (הבעלים: "לא אכפת לי להגדיל קצת"): מתחילים אחרי 8 שנ׳ (היה 2.5), ואחרי תקיעה – רק כשיש 15 שנ׳ (היה 6)
                .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(30000, 60000, 8000, 15000).setPrioritizeTimeOverSizeThresholds(true).build())
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build();
        exo.addListener(new Player.Listener() {
            @Override public void onPlayerError(@NonNull PlaybackException e) {
                state = "err";
                // 21/12 (הבעלים: "לא רוצה פרסומות"): בלי מעבר ל-Triton כשהשידור הישיר של כאן נופל – מתחברים שוב לשידור הישיר
                if (cs0() != null && !viaDirect(cs0()) && cs0().kan.length > 0) { probeKan(true); return; } // תחנת כאן בלי כתובת ישירה – מחפשים, לא Triton
                // נפילת אינטרנט / שרת: מתחברים מחדש לבד, כל עוד לא לחצו עצירה
                long wait = Math.min(10000, 1000L << Math.min(fails++, 4)); // 1, 2, 4, 8, 10 שנ׳
                main.postDelayed(() -> { if (exo.getPlayWhenReady() && exo.getMediaItemCount() > 0) { exo.prepare(); } }, wait);
            }
            @Override public void onEvents(@NonNull Player p, @NonNull Player.Events ev) {
                MediaItem m = p.getCurrentMediaItem(); curId = m == null ? "" : m.mediaId;
                int s = p.getPlaybackState();
                if (s == Player.STATE_IDLE) loggedId = ""; // אחרי נפילה / עצירה = נרשם שוב דרך מה חזר
                if (s == Player.STATE_READY && p.isPlaying()) { state = "play"; fails = 0; directFails = 0;
                    St ps = m == null ? null : find(RadioService.this, m.mediaId); // 21/12: ביומן – דרך איזה חיבור התחנה מתנגנת (בדיקת הפרסומות)
                    if (ps != null && !ps.id.equals(loggedId)) { loggedId = ps.id; LocalEngine.log("📻 " + ps.name + ": " + (viaDirect(ps) ? "שידור ישיר של כאן" : ps.kan.length > 0 ? "דרך Triton (ייתכנו פרסומות)" : "שידור רגיל")); } }
                else if (s == Player.STATE_BUFFERING && p.getPlayWhenReady()) state = "buf";
                else if (p.getPlayerError() == null) state = "stop";
                if (m != null) prefs(RadioService.this).edit().putString("last", m.mediaId).apply();
            }
        });
        watchMicAndNet();
        probeKan();
        // השהיה = ניתוק מהשידור (כמו רדיו), וחזרה = השידור החי של עכשיו
        Player live = new ForwardingPlayer(exo) {
            @Override public void pause() { micPaused = false; super.pause(); super.stop(); } // עצירה ידנית – לא לחזור לבד אחרי הקלטה
            @Override public void play() { if (getPlaybackState() == Player.STATE_IDLE) prepare(); super.play(); }
        };
        session = new MediaLibrarySession.Builder(this, live, new Cb()).setSessionActivity(android.app.PendingIntent.getActivity(this, 7,
                new android.content.Intent(this, RadioActivity.class).putExtra("player", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK), // 20/12: לחיצה על ההתראה = ישר לנגן
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT)).build();
        DefaultMediaNotificationProvider np = new DefaultMediaNotificationProvider.Builder(this).build();
        np.setSmallIcon(R.drawable.ic_stat);
        setMediaNotificationProvider(np);
    }

    @Nullable @Override public MediaLibrarySession onGetSession(@NonNull MediaSession.ControllerInfo c) { return session; }

    @Override public void onTaskRemoved(@Nullable android.content.Intent i) { if (!exo.getPlayWhenReady()) stopSelf(); }

    @Override
    public void onDestroy() {
        state = "stop"; unwatch();
        if (session != null) { session.getPlayer().release(); session.release(); session = null; }
        super.onDestroy();
    }

    private class Cb implements MediaLibrarySession.Callback {
        @NonNull @Override
        public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(@NonNull MediaLibrarySession s, @NonNull MediaSession.ControllerInfo b, @Nullable LibraryParams p) {
            Bundle x = new Bundle(); // ברכב: אריחים גדולים עם הלוגואים
            x.putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true);
            x.putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 2);
            x.putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1);
            return Futures.immediateFuture(LibraryResult.ofItem(folder("root", "רדיו"), new LibraryParams.Builder().setExtras(x).build()));
        }

        @NonNull @Override
        public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(@NonNull MediaLibrarySession s, @NonNull MediaSession.ControllerInfo b, @NonNull String parent, int page, int size, @Nullable LibraryParams p) {
            ImmutableList.Builder<MediaItem> l = ImmutableList.builder();
            Context c = RadioService.this;
            if ("root".equals(parent)) {
                if (!favs(c).isEmpty()) l.add(folder("fav", "⭐ מועדפים"));
                l.add(folder("all", "📻 כל התחנות"));
            } else if ("fav".equals(parent)) { for (String id : favs(c)) { St st = find(c, id); if (st != null) l.add(item(st)); } }
            else for (St st : ordered(c)) l.add(item(st));
            return Futures.immediateFuture(LibraryResult.ofItemList(l.build(), p));
        }

        @NonNull @Override
        public ListenableFuture<LibraryResult<MediaItem>> onGetItem(@NonNull MediaLibrarySession s, @NonNull MediaSession.ControllerInfo b, @NonNull String id) {
            St st = find(RadioService.this, id);
            return Futures.immediateFuture(st == null ? LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) : LibraryResult.ofItem(item(st), null));
        }

        /** לחיצה על תחנה (ברכב / בדף / בעוזר הקולי): כל התחנות בתור, כדי שהבא / הקודם יעברו תחנה */
        @NonNull @Override
        public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onSetMediaItems(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo b, @NonNull List<MediaItem> items, int idx, long pos) {
            Context c = RadioService.this;
            String want = items.isEmpty() ? "" : items.get(Math.max(0, Math.min(idx, items.size() - 1))).mediaId;
            if (find(c, want) == null) { // חיפוש קולי ("נגן גלגלצ") – לפי שם
                String q = items.isEmpty() ? "" : String.valueOf(items.get(0).requestMetadata.searchQuery);
                for (St st : stations(c)) if (!q.isEmpty() && (q.contains(st.name) || st.name.contains(q))) { want = st.id; break; }
            }
            if (find(c, want) == null) want = prefs(c).getString("last", stations(c).isEmpty() ? "" : stations(c).get(0).id);
            List<MediaItem> all = new ArrayList<>(); int at = 0;
            for (St st : ordered(c)) { if (st.id.equals(want)) at = all.size(); all.add(item(st)); }
            fails = 0;
            return Futures.immediateFuture(new MediaSession.MediaItemsWithStartPosition(all, at, C.TIME_UNSET));
        }

        /** "המשך לנגן" מהרכב / מהאוזניות: התחנה האחרונה */
        @NonNull @Override
        public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onPlaybackResumption(@NonNull MediaSession s, @NonNull MediaSession.ControllerInfo b) {
            return onSetMediaItems(s, b, new ArrayList<>(), 0, C.TIME_UNSET);
        }
    }

    /** הלוגואים לרכב ולהתראה (content://), קבצים מ-assets/radio – רק תמונות, בלי שום מידע אחר */
    public static class RadioArt extends ContentProvider {
        static final String AUTH = "il.israel.gates.radioart";
        @Override public boolean onCreate() { return true; }
        @Nullable @Override public AssetFileDescriptor openAssetFile(@NonNull Uri uri, @NonNull String mode) {
            String n = uri.getLastPathSegment();
            if (n == null || !n.matches("[a-z0-9]+\\.png")) return null;
            try { return getContext().getAssets().openFd("radio/" + n); } catch (Exception e) { return null; }
        }
        @Nullable @Override public String getType(@NonNull Uri uri) { return "image/png"; }
        @Nullable @Override public Cursor query(@NonNull Uri u, @Nullable String[] p, @Nullable String s, @Nullable String[] a, @Nullable String o) { return null; }
        @Nullable @Override public Uri insert(@NonNull Uri u, @Nullable ContentValues v) { return null; }
        @Override public int delete(@NonNull Uri u, @Nullable String s, @Nullable String[] a) { return 0; }
        @Override public int update(@NonNull Uri u, @Nullable ContentValues v, @Nullable String s, @Nullable String[] a) { return 0; }
    }
}
