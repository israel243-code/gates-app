package il.israel.gates;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import java.util.Arrays;

// 21/11: שם האפליקציה במסך הבית – "העוזר שלי" רק למנהל (קישור דשבורד שמור), "שערים" לכל השאר ולמסך הרכב
final class Brand {
    static void apply(Context c) {
        try {
            boolean admin = !Prefs.admin(c).isEmpty() && !Prefs.carScreen(c);
            PackageManager pm = c.getPackageManager();
            set(pm, new ComponentName(c, "il.israel.gates.AdminLauncher"), admin);
            set(pm, new ComponentName(c, "il.israel.gates.GatesLauncher"), !admin);
            set(pm, new ComponentName(c, "il.israel.gates.ShareActivity"), admin);
            for (String w : new String[] {"Car", "Tasks", "Quick"}) set(pm, new ComponentName(c, "il.israel.gates.Widgets$" + w), admin); // 📲 28/12
            set(pm, new ComponentName(c, "il.israel.gates.PhoneSms$Receiver"), admin); // 📱 30/12
            if (admin) PhoneSms.retry(c);
            shortcuts(c, admin);
        } catch (Exception e) { /* בלי */ }
    }
    private static void set(PackageManager pm, ComponentName cn, boolean on) {
        int want = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        if (pm.getComponentEnabledSetting(cn) != want) pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP);
    }
    // 📲 26/12: לחיצה ארוכה על הסמל – קיצורים (רק למנהל)
    private static void shortcuts(Context c, boolean admin) {
        ShortcutManager sm = c.getSystemService(ShortcutManager.class);
        if (sm == null) return;
        if (!admin) { sm.removeAllDynamicShortcuts(); return; }
        ComponentName home = new ComponentName(c, "il.israel.gates.AdminLauncher");
        sm.setDynamicShortcuts(Arrays.asList(
            one(c, home, "tasks", "✅ משימות", "openHash", "tasks"),
            one(c, home, "mtg", "🎙️ הקלטת פגישה", "mtgStart", null),
            one(c, home, "gates", "🚧 שערים", "openHash", "go-gates"),
            one(c, home, "car", "🚗 רכב", "openHash", "go-car")));
    }
    private static ShortcutInfo one(Context c, ComponentName home, String id, String label, String key, String hash) {
        Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW);
        if (hash == null) i.putExtra(key, true); else i.putExtra(key, hash);
        return new ShortcutInfo.Builder(c, id).setActivity(home).setShortLabel(label)
            .setIcon(Icon.createWithResource(c, R.drawable.ic_launcher)).setIntent(i).build();
    }
}
