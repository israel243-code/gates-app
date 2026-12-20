package il.israel.gates;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 📻 20/12 (הבעלים: "לא מצאתי את הרדיו במסך הרכב"): מסך רדיו בתוך האפליקציה – אייקון נפרד "רדיו" ברשימת האפליקציות.
 * עובד גם כשמסך הרכב נעול (בלי דשבורד), בלי שרת: התחנות והלוגואים מתוך האפליקציה.
 * 20/12 (הבעלים: "לחיצה על תחנה פותחת את הנגן שלה בלבד; חזור למסך הראשי; מסך מועדפים גדול וכל התחנות בנפרד"):
 * שלושה מסכים – ראשי (מועדפים גדולים + "כל התחנות"), כל התחנות, נגן של תחנה אחת. לחיצה על תחנה = ניגון + הנגן שלה;
 * "→ חזור" / כפתור החזור = למסך הראשי. לחיצה ארוכה = מועדף.
 */
public class RadioActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, View> tiles = new HashMap<>();
    private final Map<String, Bitmap> art = new HashMap<>();
    private FrameLayout stage; private View vMain, vAll, vPlay; private String cur = "main";
    private LinearLayout mini, favBox; private GridLayout favGrid; private ImageView miniImg, plImg; private TextView miniName, miniSt, plName, plSt, plSrc, plFav, noFav; private Ico miniPp, plPp;
    private String plId = "", shown = "", shownSt = "";
    private final Runnable tick = new Runnable() { @Override public void run() { refresh(); h.postDelayed(this, 1000); } };

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    int W() { return getResources().getDisplayMetrics().widthPixels; }
    int H() { return getResources().getDisplayMetrics().heightPixels; }

    Bitmap logo(String id) {
        if (art.containsKey(id)) return art.get(id);
        Bitmap b = null;
        try (InputStream in = getAssets().open("radio/" + id + ".png")) { BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = 2; b = BitmapFactory.decodeStream(in, null, o); } catch (Exception e) { /* אין */ }
        art.put(id, b); return b;
    }

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        getWindow().setStatusBarColor(0xFF0B1220);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(0xFF0B1220);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // פס "מנגן עכשיו" קטן למטה (במסך הראשי ובכל התחנות) – לחיצה = הנגן
        mini = new LinearLayout(this); mini.setGravity(Gravity.CENTER_VERTICAL); mini.setPadding(dp(14), dp(10), dp(14), dp(10)); mini.setBackgroundColor(0xFF131C2E);
        miniImg = new ImageView(this); miniImg.setScaleType(ImageView.ScaleType.CENTER_CROP); round(miniImg, 10, Color.WHITE);
        mini.addView(miniImg, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout mt = new LinearLayout(this); mt.setOrientation(LinearLayout.VERTICAL); mt.setPadding(dp(12), 0, dp(12), 0);
        miniName = text("", 18, Color.WHITE, true); miniSt = text("", 14, 0xFF94A3B8, false); mt.addView(miniName); mt.addView(miniSt);
        mini.addView(mt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        miniPp = btn(Ico.STOP, 0xFF2563EB, 56); miniPp.setOnClickListener(v -> toggle());
        mini.addView(miniPp, lp(56));
        mini.setOnClickListener(v -> openPlayer(RadioService.curId.isEmpty() ? last() : RadioService.curId, false));
        root.addView(mini);
        setContentView(root);

        vMain = buildMain(); vAll = buildAll(); vPlay = buildPlayer();
        show("main");
        fromIntent(getIntent());
    }

    // 20/12 (הבעלים: "לחיצה על הנגן בהתראה – ישר לתוך הנגן"): ההתראה של הנגן פותחת את מסך הנגן של התחנה שמתנגנת
    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); setIntent(i); fromIntent(i); }
    void fromIntent(android.content.Intent i) {
        if (i == null || !i.getBooleanExtra("player", false)) return;
        i.removeExtra("player");
        openPlayer(RadioService.curId.isEmpty() ? last() : RadioService.curId, false);
    }

    // ---- מסך ראשי: מועדפים גדולים + כפתור לכל התחנות
    View buildMain() {
        ScrollView sc = new ScrollView(this);
        LinearLayout b = new LinearLayout(this); b.setOrientation(LinearLayout.VERTICAL); b.setPadding(dp(12), dp(12), dp(12), dp(24));
        b.addView(text("📻 רדיו", 26, Color.WHITE, true));
        favBox = new LinearLayout(this); favBox.setOrientation(LinearLayout.VERTICAL);
        favBox.addView(text("⭐ מועדפים", 20, Color.WHITE, true));
        favGrid = grid(260); favBox.addView(favGrid);
        b.addView(favBox);
        noFav = text("אין עדיין מועדפים.\nב\"כל התחנות\" – לחיצה ארוכה על תחנה מוסיפה אותה לכאן.", 17, 0xFF94A3B8, false);
        noFav.setPadding(dp(4), dp(16), dp(4), dp(16)); b.addView(noFav);
        TextView all = text("📻  כל התחנות  ›", 20, Color.WHITE, true); all.setGravity(Gravity.CENTER); all.setPadding(0, dp(18), 0, dp(18));
        GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(16)); g.setColor(0xFF1F2A40); all.setBackground(g);
        all.setOnClickListener(v -> show("all"));
        b.addView(all, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sc.addView(b); drawFavs(); return sc;
    }

    // ---- כל התחנות
    View buildAll() {
        LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL);
        v.addView(topBar("📻 כל התחנות"));
        TextView hint = text("לחיצה = הנגן של התחנה · לחיצה ארוכה = מועדף ⭐", 14, 0xFF94A3B8, false); hint.setPadding(dp(14), 0, dp(14), 0); v.addView(hint);
        ScrollView sc = new ScrollView(this);
        GridLayout all = grid(150); all.setPadding(dp(12), dp(8), dp(12), dp(24));
        for (RadioService.St st : RadioService.stations(this)) all.addView(tile(st, "a:", 150));
        sc.addView(all); v.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return v;
    }

    // ---- הנגן של תחנה אחת
    View buildPlayer() {
        LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL);
        v.addView(topBar(""));
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); c.setGravity(Gravity.CENTER); c.setPadding(dp(16), 0, dp(16), dp(16));
        int sz = Math.min(W() - dp(64), (int) (H() * 0.42));
        plImg = new ImageView(this); plImg.setScaleType(ImageView.ScaleType.CENTER_CROP); round(plImg, 28, Color.WHITE);
        c.addView(plImg, new LinearLayout.LayoutParams(sz, sz));
        plName = text("", 30, Color.WHITE, true); plName.setGravity(Gravity.CENTER); plName.setPadding(0, dp(16), 0, dp(4)); c.addView(plName);
        plSt = text("", 18, 0xFF94A3B8, false); plSt.setGravity(Gravity.CENTER); c.addView(plSt);
        plSrc = text("", 14, 0xFF64748B, false); plSrc.setGravity(Gravity.CENTER); c.addView(plSrc); // מאיפה השידור (בתחנות כאן)
        Ico prev = btn(Ico.PREV, 0xFF1F2A40, 72), next = btn(Ico.NEXT, 0xFF1F2A40, 72);
        plPp = btn(Ico.PLAY, 0xFF2563EB, 96);
        prev.setOnClickListener(v1 -> step(-1)); next.setOnClickListener(v1 -> step(1)); plPp.setOnClickListener(v1 -> toggle());
        LinearLayout ctl = new LinearLayout(this); ctl.setGravity(Gravity.CENTER_VERTICAL); ctl.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); ctl.setPadding(0, dp(22), 0, dp(10));
        ctl.addView(prev, lp(72)); ctl.addView(plPp, lp(96)); ctl.addView(next, lp(72));
        c.addView(ctl);
        plFav = text("", 18, 0xFFFBBF24, true); plFav.setGravity(Gravity.CENTER); plFav.setPadding(dp(20), dp(10), dp(20), dp(10));
        plFav.setOnClickListener(v1 -> { toggleFav(plId); drawPlayer(); });
        c.addView(plFav);
        ScrollView sc = new ScrollView(this); sc.setFillViewport(true); sc.addView(c);
        v.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return v;
    }

    LinearLayout topBar(String title) {
        LinearLayout t = new LinearLayout(this); t.setGravity(Gravity.CENTER_VERTICAL); t.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView back = text("→ חזור", 20, Color.WHITE, true); back.setGravity(Gravity.CENTER); back.setPadding(dp(18), dp(12), dp(18), dp(12));
        GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(14)); g.setColor(0xFF1F2A40); back.setBackground(g);
        back.setOnClickListener(v -> show("main"));
        t.addView(back);
        TextView tt = text(title, 22, Color.WHITE, true); tt.setPadding(dp(16), 0, dp(16), 0); t.addView(tt);
        return t;
    }

    void show(String k) {
        cur = k; stage.removeAllViews();
        stage.addView("all".equals(k) ? vAll : "play".equals(k) ? vPlay : vMain);
        if ("main".equals(k)) drawFavs();
        shown = ""; refresh();
    }

    void openPlayer(String id, boolean start) {
        if (id == null || id.isEmpty() || RadioService.find(this, id) == null) return;
        plId = id;
        if (start && !(id.equals(RadioService.curId) && !"stop".equals(RadioService.state))) RadioService.play(this, id);
        drawPlayer(); show("play");
    }

    void drawPlayer() {
        RadioService.St s = RadioService.find(this, plId); if (s == null) return;
        plImg.setImageBitmap(logo(s.id)); plName.setText(s.name);
        String src = RadioService.srcLabel(s); plSrc.setText(src); plSrc.setVisibility(src.isEmpty() ? View.GONE : View.VISIBLE);
        plSrc.setTextColor(RadioService.viaDirect(s) ? 0xFF34D399 : 0xFFFBBF24);
        boolean f = RadioService.favs(this).contains(s.id);
        plFav.setText(f ? "⭐ במועדפים (לחץ להסרה)" : "☆ הוסף למועדפים");
    }

    // הבא / הקודם – בתוך המועדפים אם התחנה מועדפת, אחרת בכל התחנות
    void step(int d) {
        List<String> ids = new java.util.ArrayList<>(); List<String> f = RadioService.favs(this);
        if (f.contains(plId) && f.size() > 1) { for (String x : f) if (RadioService.find(this, x) != null) ids.add(x); }
        else for (RadioService.St st : RadioService.stations(this)) ids.add(st.id);
        if (ids.isEmpty()) return;
        int i = ids.indexOf(plId); i = ((i < 0 ? 0 : i + d) % ids.size() + ids.size()) % ids.size();
        plId = ids.get(i); RadioService.play(this, plId); drawPlayer(); shown = ""; refresh();
    }

    void toggle() {
        String id = "play".equals(cur) ? plId : (RadioService.curId.isEmpty() ? last() : RadioService.curId);
        boolean on = !"stop".equals(RadioService.state) && id.equals(RadioService.curId);
        if (on) RadioService.stop(this); else RadioService.play(this, id);
    }

    @Override public void onBackPressed() { if (!"main".equals(cur)) show("main"); else super.onBackPressed(); }
    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { h.removeCallbacks(tick); super.onPause(); }

    String last() { String l = RadioService.prefs(this).getString("last", ""); List<RadioService.St> a = RadioService.stations(this); return RadioService.find(this, l) != null ? l : a.isEmpty() ? "" : a.get(0).id; }

    int cols(int min) { return Math.max(2, (W() - dp(24)) / dp(min)); }
    GridLayout grid(int min) { GridLayout g = new GridLayout(this); g.setColumnCount(cols(min)); g.setPadding(0, dp(8), 0, dp(16)); return g; }

    View tile(RadioService.St st, String pre, int min) {
        int size = (W() - dp(24)) / cols(min) - dp(12);
        LinearLayout t = new LinearLayout(this); t.setOrientation(LinearLayout.VERTICAL); t.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout f = new FrameLayout(this);
        ImageView im = new ImageView(this); im.setImageBitmap(logo(st.id)); im.setScaleType(ImageView.ScaleType.CENTER_CROP); round(im, min > 200 ? 24 : 18, Color.WHITE);
        f.addView(im, new FrameLayout.LayoutParams(size, size));
        t.addView(f);
        TextView n = text(st.name, min > 200 ? 18 : 14, Color.WHITE, true); n.setGravity(Gravity.CENTER); n.setSingleLine(true); n.setMaxWidth(size);
        t.addView(n);
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(); p.setMargins(dp(6), dp(6), dp(6), dp(10)); t.setLayoutParams(p);
        t.setOnClickListener(v -> openPlayer(st.id, true));
        t.setOnLongClickListener(v -> { toggleFav(st.id); return true; });
        tiles.put(pre + st.id, f);
        return t;
    }

    void toggleFav(String id) {
        List<String> f = RadioService.favs(this);
        if (f.contains(id)) f.remove(id); else f.add(id);
        RadioService.setFavs(this, String.join(",", f));
        android.widget.Toast.makeText(this, f.contains(id) ? "⭐ נוסף למועדפים" : "הוסר מהמועדפים", android.widget.Toast.LENGTH_SHORT).show();
        drawFavs(); shown = "";
    }

    void drawFavs() {
        if (favGrid == null) return;
        favGrid.removeAllViews();
        for (String k : new java.util.ArrayList<>(tiles.keySet())) if (k.startsWith("f:")) tiles.remove(k);
        List<String> f = RadioService.favs(this); int n = 0;
        for (String id : f) { RadioService.St st = RadioService.find(this, id); if (st != null) { favGrid.addView(tile(st, "f:", 260)); n++; } }
        favBox.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
        noFav.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
    }

    String stTxt(String st) { return "play".equals(st) ? "🔴 בשידור חי" : "buf".equals(st) ? "⏳ מתחבר…" : "📶 אין קליטה – מתחבר מחדש…"; }

    void refresh() {
        String id = RadioService.curId, st = RadioService.state;
        if (id.equals(shown) && st.equals(shownSt)) return;
        shown = id; shownSt = st;
        boolean on = !"stop".equals(st) && !id.isEmpty();
        // פס קטן: רק כשמנגן ולא בתוך הנגן
        RadioService.St s = RadioService.find(this, id);
        mini.setVisibility(on && s != null && !"play".equals(cur) ? View.VISIBLE : View.GONE);
        if (s != null) { miniImg.setImageBitmap(logo(s.id)); miniName.setText(s.name); }
        miniSt.setText(on ? stTxt(st) : ""); miniSt.setTextColor("play".equals(st) ? 0xFFF87171 : 0xFF94A3B8);
        miniPp.set(on ? Ico.STOP : Ico.PLAY);
        // הנגן: אם התחנה התחלפה מבחוץ (הגה / התראה) – הנגן עובר אליה
        if ("play".equals(cur)) {
            if (on && !id.equals(plId) && RadioService.find(this, id) != null) { plId = id; drawPlayer(); }
            boolean me = on && id.equals(plId);
            plSt.setText(me ? stTxt(st) : "עצור – לחץ לניגון"); plSt.setTextColor(me && "play".equals(st) ? 0xFFF87171 : 0xFF94A3B8);
            plPp.set(me ? Ico.STOP : Ico.PLAY); drawPlayer(); // גם אם השידור עבר ל-Triton
        }
        for (Map.Entry<String, View> e : tiles.entrySet()) {
            String k = e.getKey().substring(2);
            e.getValue().setForeground(on && k.equals(id) ? ring() : null);
        }
    }

    GradientDrawable ring() { GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(18)); g.setStroke(dp(5), 0xFF3B82F6); return g; }
    void round(ImageView v, int r, int bg) { GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(r)); g.setColor(bg); v.setBackground(g); v.setClipToOutline(true); }
    TextView text(String s, int sp, int c, boolean bold) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c); if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); t.setPadding(0, dp(4), 0, dp(2)); return t; }
    Ico btn(int k, int bg, int size) { Ico b = new Ico(this, k); GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(bg); b.setBackground(g); return b; }

    /** 20/12 (הבעלים: "הריבוע הזה ילדותי"): סמלי נגן מצוירים בלבן – לא אימוג'י (⏹ יצא ריבוע כתום). */
    static class Ico extends View {
        static final int PLAY = 0, STOP = 1, PREV = 2, NEXT = 3;
        int k; final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        Ico(android.content.Context c, int k) { super(c); this.k = k; p.setColor(Color.WHITE); }
        void set(int n) { if (n != k) { k = n; invalidate(); } }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight(), s = Math.min(w, h) * 0.34f, cx = w / 2, cy = h / 2;
            android.graphics.Path t = new android.graphics.Path();
            p.setPathEffect(new android.graphics.CornerPathEffect(s * 0.16f)); // פינות מעוגלות קלות
            // משולש: מרכז הכובד שלו (לא המלבן החוסם) באמצע העיגול – כך הוא נראה ממורכז
            if (k == STOP) { float r = s * 0.78f; c.drawRoundRect(cx - r, cy - r, cx + r, cy + r, r * 0.22f, r * 0.22f, p); return; }
            if (k == PLAY) { t.moveTo(cx - s * 0.62f, cy - s); t.lineTo(cx + s, cy); t.lineTo(cx - s * 0.62f, cy + s); t.close(); c.drawPath(t, p); return; }
            float d = k == NEXT ? 1 : -1, bw = s * 0.22f, a = s * 0.8f; // שני משולשים + קו
            for (int i = 0; i < 2; i++) { float x0 = cx + d * (i == 0 ? -a : 0); t.reset(); t.moveTo(x0, cy - a); t.lineTo(x0 + d * a, cy); t.lineTo(x0, cy + a); t.close(); c.drawPath(t, p); }
            float xb = cx + d * a; c.drawRect(Math.min(xb, xb + d * bw), cy - a, Math.max(xb, xb + d * bw), cy + a, p);
        }
    }
    LinearLayout.LayoutParams lp(int s) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(s), dp(s)); p.setMargins(dp(8), 0, dp(8), 0); return p; }
}
