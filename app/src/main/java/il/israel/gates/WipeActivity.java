package il.israel.gates;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/**
 * 🔧 26/12: מצב פרטיות – רץ בתהליך נפרד (":wipe"): סוגר את האפליקציה עצמה (כך גם הזיכרון שלה נמחק ואף אחד לא כותב קבצים),
 * מוחק את כל תיקיית הנתונים, ופותח אותה מחדש במסך הברקוד. לא להשתמש כאן ב-Prefs / Ui – הם טוענים הגדרות לזיכרון.
 */
public class WipeActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(null);
        TextView t = new TextView(this);
        t.setText("🧹 מוחק את הנתונים מהרכב…"); t.setTextSize(26); t.setGravity(Gravity.CENTER);
        setContentView(t);
        final int pid = getIntent().getIntExtra("pid", 0);
        new Thread(() -> {
            if (pid > 0 && pid != android.os.Process.myPid()) android.os.Process.killProcess(pid);
            pause(500);
            boolean ok = clean();
            if (!ok) { pause(700); ok = clean(); }
            final boolean done = ok;
            if (getIntent().hasExtra("carScreen")) getSharedPreferences("gates", MODE_PRIVATE).edit().putBoolean("carScreen", getIntent().getBooleanExtra("carScreen", true)).commit();
            runOnUiThread(() -> {
                Toast.makeText(getApplicationContext(), done ? "✅ הנתונים נמחקו מהרכב" : "⚠️ חלק מהקבצים לא נמחקו – כדאי למחוק את נתוני האפליקציה בהגדרות הרכב", Toast.LENGTH_LONG).show();
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                finish();
                new android.os.Handler(getMainLooper()).postDelayed(() -> System.exit(0), 4000); // אחרי שההודעה נראתה
            });
        }).start();
    }

    private static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { /* ממשיכים */ } }

    private boolean clean() {
        boolean ok = true;
        File[] top = getDataDir().listFiles();
        if (top != null) for (File f : top) if (!f.getName().equals("lib")) ok &= del(f, false);
        for (File f : new File[]{getExternalFilesDir(null), getExternalCacheDir()}) if (f != null) ok &= del(f, false);
        return ok;
    }

    /** מוחק את התוכן; התיקיות הראשיות עצמן נשארות (המערכת יצרה אותן) */
    private static boolean del(File f, boolean self) {
        boolean ok = true;
        File[] in = java.nio.file.Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (in != null) for (File x : in) ok &= del(x, true);
        else if (!f.isDirectory()) self = true;
        return self ? f.delete() && ok : ok;
    }
}
