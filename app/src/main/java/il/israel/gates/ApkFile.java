package il.israel.gates;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** ⬇️ 28/12: מוסר למתקין של אנדרואיד רק את קובץ העדכון שהורדנו (upd.apk), ורק למי שקיבל הרשאה בלחיצה הזו */
public final class ApkFile extends ContentProvider {
    static Uri uri(Context c) { return Uri.parse("content://il.israel.gates.apkfile/upd.apk"); }
    private File file() { return new File(getContext().getCacheDir(), "upd.apk"); }

    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException { return ParcelFileDescriptor.open(file(), ParcelFileDescriptor.MODE_READ_ONLY); }
    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        MatrixCursor m = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        m.addRow(new Object[] {"gates.apk", file().length()});
        return m;
    }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
