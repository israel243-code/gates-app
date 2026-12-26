package il.israel.gates;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.webkit.CookieManager;
import android.widget.EditText;
import android.widget.Toast;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;

/** 📲 26/12: "שתף" מאפליקציה אחרת אל העוזר – קובץ עולה לצ'אט העבודה, טקסט יכול להפוך למשימה. מוצג רק במצב מנהל (Brand). */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        final Context c = getApplicationContext();
        if (!Prefs.isDash(Prefs.admin(c))) { finish(); return; }
        Intent in = getIntent();
        final ArrayList<Uri> files = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> l = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) for (Uri u : l) add(files, u);
        } else add(files, (Uri) in.getParcelableExtra(Intent.EXTRA_STREAM));
        CharSequence t = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
        final String text = t == null ? "" : t.toString().trim();
        if (files.isEmpty() && text.isEmpty()) { finish(); return; }

        final EditText note = new EditText(this);
        note.setHint("מה לעשות עם זה? (לא חובה)");
        StringBuilder what = new StringBuilder();
        for (Uri u : files) what.append("📄 ").append(name(u)).append('\n');
        if (files.isEmpty()) what.append(text.length() > 200 ? text.substring(0, 200) + "…" : text);

        AlertDialog.Builder d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("📲 העוזר שלי").setMessage(what.toString().trim()).setView(note)
            .setPositiveButton("📤 שלח לעוזר", (x, w) -> run(c, files, text, note.getText().toString().trim(), false))
            .setNegativeButton("ביטול", null)
            .setOnDismissListener(x -> finish());
        if (files.isEmpty()) d.setNeutralButton("✅ הוסף כמשימה", (x, w) -> run(c, files, text, note.getText().toString().trim(), true));
        d.show();
    }

    // רק content של אפליקציה אחרת – שאף אחד לא יגרום לנו להעלות קובץ פנימי של האפליקציה
    private void add(ArrayList<Uri> l, Uri u) {
        if (u == null || !"content".equals(u.getScheme()) || u.getAuthority() == null || u.getAuthority().contains(getPackageName())) return;
        if (l.size() < 10) l.add(u);
    }

    private String name(Uri u) {
        try (Cursor q = getContentResolver().query(u, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (Exception e) { /* בלי שם */ }
        return "קובץ";
    }

    private void run(Context c, ArrayList<Uri> files, String text, String note, boolean task) {
        Toast.makeText(c, "⏳ שולח…", Toast.LENGTH_SHORT).show();
        // ההרשאה לקרוא את הקבצים חיה כל עוד המסך חי – פותחים את הזרמים לפני הסגירה
        final ArrayList<InputStream> streams = new ArrayList<>();
        final ArrayList<String> names = new ArrayList<>(), mimes = new ArrayList<>();
        for (Uri u : files) {
            try { streams.add(getContentResolver().openInputStream(u)); names.add(name(u)); String m = getContentResolver().getType(u); mimes.add(m == null ? "" : m); }
            catch (Exception e) { /* נספר ככישלון */ }
        }
        final int total = files.size();
        new Thread(() -> {
            String msg;
            try {
                if (task) {
                    String title = note.isEmpty() ? text : note + " – " + text;
                    if (title.length() > 300) title = title.substring(0, 300);
                    HttpURLConnection h = open(c, "/task");
                    h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    try (OutputStream o = h.getOutputStream()) { o.write(("id=0&act=add&title=" + Uri.encode(title)).getBytes("UTF-8")); }
                    msg = result(h.getResponseCode(), "✅ נוספה משימה");
                } else if (total == 0) {
                    HttpURLConnection h = open(c, "/task?a=wchat");
                    h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    String m = note.isEmpty() ? "[שיתוף מהטלפון]\n" + text : note + "\n[שיתוף מהטלפון]\n" + text;
                    try (OutputStream o = h.getOutputStream()) { o.write(("text=" + Uri.encode(m)).getBytes("UTF-8")); }
                    msg = result(h.getResponseCode(), "✅ נשלח – התשובה בצ'אט העבודה");
                } else {
                    int code = 200, done = 0;
                    for (int i = 0; i < streams.size(); i++) {
                        HttpURLConnection h = open(c, "/task?a=wchat_up");
                        h.setRequestProperty("x-name", Uri.encode(names.get(i)));
                        h.setRequestProperty("x-mime", mimes.get(i));
                        h.setRequestProperty("x-note", Uri.encode(note));
                        h.setRequestProperty("x-tab", Uri.encode("📲 שיתוף מהטלפון"));
                        h.setChunkedStreamingMode(65536);
                        try (InputStream is = streams.get(i); OutputStream o = h.getOutputStream()) {
                            byte[] buf = new byte[65536]; int n; long sum = 0;
                            while ((n = is.read(buf)) > 0) { sum += n; if (sum > 40_000_000L) throw new Exception("big"); o.write(buf, 0, n); }
                        }
                        code = h.getResponseCode();
                        if (code == 200 && body(h).contains("\"ok\":true")) done++;
                    }
                    msg = done == total ? "✅ הועלה – התשובה בצ'אט העבודה" : result(code == 200 ? 0 : code, "");
                }
            } catch (Exception e) { msg = "big".equals(e.getMessage()) ? "⚠️ הקובץ גדול מ-40MB" : "⚠️ לא נשלח – בדוק את החיבור ונסה שוב"; }
            final String out = msg;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(c, out, Toast.LENGTH_LONG).show());
        }).start();
    }

    private static String result(int code, String ok) {
        if (code == 200) return ok;
        if (code == 401 || code == 403) return "⚠️ פתח את האפליקציה, התחבר, ושתף שוב";
        return "⚠️ לא הכול נשלח – נסה שוב";
    }

    private static String body(HttpURLConnection h) throws Exception {
        try (InputStream in = h.getInputStream()) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toString("UTF-8");
        }
    }

    private static HttpURLConnection open(Context c, String path) throws Exception {
        String base = Prefs.admin(c).split("#")[0].replaceAll("/+$", "");
        HttpURLConnection h = (HttpURLConnection) new URL(base + path).openConnection();
        h.setConnectTimeout(15000); h.setReadTimeout(120000);
        h.setRequestMethod("POST"); h.setDoOutput(true);
        String ck = CookieManager.getInstance().getCookie(base + "/");
        if (ck != null) h.setRequestProperty("Cookie", ck);
        h.setRequestProperty("User-Agent", "GatesApp Share");
        return h;
    }
}
