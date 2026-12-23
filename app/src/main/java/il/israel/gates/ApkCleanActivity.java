package il.israel.gates;

import android.app.Activity;
import android.os.Bundle;

/** 🧹 חלון המחיקה שנפתח מההתראה (ApkClean) – שקוף, בלי להיכנס לאפליקציה */
public class ApkCleanActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!ApkClean.relevant(this)) { finish(); return; }
        ApkClean.ask(this, this::finish);
    }
}
