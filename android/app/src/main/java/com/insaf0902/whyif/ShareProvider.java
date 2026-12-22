package com.insaf0902.whyif;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/** Read-only access to converted files, for apps the user shares them to. */
public class ShareProvider extends ContentProvider {
    static final String AUTHORITY = "com.insaf0902.whyif.share";

    /** file is &lt;cache&gt;/export/&lt;id&gt;/&lt;name&gt; */
    static Uri uriFor(File file) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath(file.getParentFile().getName()).appendPath(file.getName()).build();
    }

    static String mimeOf(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).endsWith(".gif") ? "image/gif" : "video/mp4";
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (parts.size() != 2) throw new FileNotFoundException(uri.toString());
        try {
            File root = MainActivity.exportDir(getContext()).getCanonicalFile();
            File file = new File(new File(root, parts.get(0)), parts.get(1)).getCanonicalFile();
            if (file.getPath().startsWith(root.getPath() + File.separator) && file.isFile()) return file;
        } catch (IOException ignored) { }
        throw new FileNotFoundException(uri.toString());
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) { return mimeOf(String.valueOf(uri.getLastPathSegment())); }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String sel, String[] args, String order) {
        File file;
        try { file = resolve(uri); } catch (FileNotFoundException e) { return null; }
        String[] cols = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = file.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = file.length();
        }
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        cursor.addRow(row);
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String sel, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String sel, String[] args) { throw new UnsupportedOperationException(); }
}
