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
 * עובד גם כשמסך הרכב נעול (בלי דשבורד), בלי שרת: התחנות והלוגואים מתוך האפליקציה. לחיצה = ניגון, לחיצה ארוכה = מועדף.
 */
public class RadioActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, View> tiles = new HashMap<>();
    private final Map<String, Bitmap> art = new HashMap<>();
    private ImageView nowImg; private TextView nowName, nowSt, pp;
    private LinearLayout favBox; private GridLayout favGrid;
    private String shown = "", shownSt = "";
    private final Runnable tick = new Runnable() { @Override public void run() { refresh(); h.postDelayed(this, 1000); } };

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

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

        // עכשיו מנגן
        LinearLayout now = new LinearLayout(this); now.setGravity(Gravity.CENTER_VERTICAL); now.setPadding(dp(16), dp(14), dp(16), dp(14));
        now.setBackgroundColor(0xFF131C2E);
        nowImg = new ImageView(this); nowImg.setScaleType(ImageView.ScaleType.CENTER_CROP); round(nowImg, 14, Color.WHITE);
        now.addView(nowImg, new LinearLayout.LayoutParams(dp(72), dp(72)));
        LinearLayout tx = new LinearLayout(this); tx.setOrientation(LinearLayout.VERTICAL); tx.setPadding(dp(14), 0, dp(14), 0);
        nowName = text("📻 רדיו", 22, Color.WHITE, true); nowSt = text("בחר תחנה", 15, 0xFF94A3B8, false);
        tx.addView(nowName); tx.addView(nowSt);
        now.addView(tx, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView prev = btn("⏮", 0xFF1F2A40, 56), next = btn("⏭", 0xFF1F2A40, 56);
        pp = btn("▶", 0xFF2563EB, 68);
        prev.setOnClickListener(v -> RadioService.withCtl(this, m -> { m.seekToPreviousMediaItem(); m.prepare(); m.play(); }));
        next.setOnClickListener(v -> RadioService.withCtl(this, m -> { m.seekToNextMediaItem(); m.prepare(); m.play(); }));
        pp.setOnClickListener(v -> { if (!"stop".equals(RadioService.state)) RadioService.stop(this); else RadioService.play(this, last()); });
        LinearLayout ctl = new LinearLayout(this); ctl.setGravity(Gravity.CENTER_VERTICAL); ctl.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        ctl.addView(prev, lp(56)); ctl.addView(pp, lp(68)); ctl.addView(next, lp(56));
        now.addView(ctl);
        root.addView(now);

        ScrollView sc = new ScrollView(this);
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(12), dp(8), dp(12), dp(24));
        favBox = new LinearLayout(this); favBox.setOrientation(LinearLayout.VERTICAL);
        favBox.addView(text("⭐ מועדפים", 18, Color.WHITE, true));
        favGrid = grid(); favBox.addView(favGrid);
        body.addView(favBox);
        body.addView(text("📻 כל התחנות   (לחיצה ארוכה = מועדף)", 18, Color.WHITE, true));
        GridLayout all = grid();
        for (RadioService.St st : RadioService.stations(this)) all.addView(tile(st, false));
        body.addView(all);
        sc.addView(body);
        root.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        drawFavs();
    }

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { h.removeCallbacks(tick); super.onPause(); }

    String last() { String l = RadioService.prefs(this).getString("last", ""); List<RadioService.St> a = RadioService.stations(this); return RadioService.find(this, l) != null ? l : a.isEmpty() ? "" : a.get(0).id; }

    GridLayout grid() {
        GridLayout g = new GridLayout(this);
        int w = getResources().getDisplayMetrics().widthPixels - dp(24);
        g.setColumnCount(Math.max(3, w / dp(150)));
        g.setPadding(0, dp(8), 0, dp(16));
        return g;
    }

    View tile(RadioService.St st, boolean fav) {
        int cols = Math.max(3, (getResources().getDisplayMetrics().widthPixels - dp(24)) / dp(150));
        int size = (getResources().getDisplayMetrics().widthPixels - dp(24)) / cols - dp(12);
        LinearLayout t = new LinearLayout(this); t.setOrientation(LinearLayout.VERTICAL); t.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout f = new FrameLayout(this);
        ImageView im = new ImageView(this); im.setImageBitmap(logo(st.id)); im.setScaleType(ImageView.ScaleType.CENTER_CROP); round(im, 18, Color.WHITE);
        f.addView(im, new FrameLayout.LayoutParams(size, size));
        t.addView(f);
        TextView n = text(st.name, 14, Color.WHITE, true); n.setGravity(Gravity.CENTER); n.setSingleLine(true); n.setMaxWidth(size);
        t.addView(n);
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(); p.setMargins(dp(6), dp(6), dp(6), dp(10)); t.setLayoutParams(p);
        t.setOnClickListener(v -> { if (st.id.equals(RadioService.curId) && !"stop".equals(RadioService.state)) RadioService.stop(this); else RadioService.play(this, st.id); });
        t.setOnLongClickListener(v -> { toggleFav(st.id); return true; });
        if (!fav) tiles.put(st.id, f);
        else tiles.put("f:" + st.id, f);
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
        favGrid.removeAllViews();
        for (String k : new java.util.ArrayList<>(tiles.keySet())) if (k.startsWith("f:")) tiles.remove(k);
        List<String> f = RadioService.favs(this);
        for (String id : f) { RadioService.St st = RadioService.find(this, id); if (st != null) favGrid.addView(tile(st, true)); }
        favBox.setVisibility(f.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void refresh() {
        String id = RadioService.curId, st = RadioService.state;
        if (id.equals(shown) && st.equals(shownSt)) return;
        shown = id; shownSt = st;
        RadioService.St s = RadioService.find(this, id.isEmpty() ? last() : id);
        if (s != null) { nowImg.setImageBitmap(logo(s.id)); nowName.setText(s.name); }
        boolean on = !"stop".equals(st) && !id.isEmpty();
        nowSt.setText(!on ? "לחץ על תחנה" : "play".equals(st) ? "🔴 בשידור חי" : "buf".equals(st) ? "⏳ מתחבר…" : "📶 אין קליטה – מתחבר מחדש…");
        nowSt.setTextColor("play".equals(st) ? 0xFFF87171 : 0xFF94A3B8);
        pp.setText(on ? "⏹" : "▶");
        for (Map.Entry<String, View> e : tiles.entrySet()) {
            String k = e.getKey().startsWith("f:") ? e.getKey().substring(2) : e.getKey();
            e.getValue().setForeground(on && k.equals(id) ? ring() : null);
        }
    }

    GradientDrawable ring() { GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(18)); g.setStroke(dp(5), 0xFF3B82F6); return g; }
    void round(ImageView v, int r, int bg) { GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(r)); g.setColor(bg); v.setBackground(g); v.setClipToOutline(true); }
    TextView text(String s, int sp, int c, boolean bold) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c); if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); t.setPadding(0, dp(4), 0, dp(2)); return t; }
    TextView btn(String s, int bg, int size) { TextView b = text(s, size > 60 ? 28 : 22, Color.WHITE, true); b.setGravity(Gravity.CENTER); b.setPadding(0, 0, 0, 0); GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(bg); b.setBackground(g); return b; }
    LinearLayout.LayoutParams lp(int s) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(s), dp(s)); p.setMargins(dp(6), 0, dp(6), 0); return p; }
}
