package dev.myvault.testing;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Serves {@code content://dev.myvault.test.sizedsource/<bytes>}: an MP4 signature
 * followed by zeros, with {@code _size} reporting {@code <bytes>} without the file
 * existing anywhere. Only the first {@link #SERVED_BYTES} are streamed.
 *
 * <p>Plain Java on purpose: a provider of the test APK runs in the test package's
 * own process, which has no Kotlin standard library (it lives in the app APK).
 */
public final class SizedSourceProvider extends ContentProvider {
    public static final String AUTHORITY = "dev.myvault.test.sizedsource";
    private static final long SERVED_BYTES = 1024L * 1024;

    public static Uri uri(long declaredBytes) {
        return Uri.parse("content://" + AUTHORITY + "/" + declaredBytes);
    }

    private static long declaredSize(Uri uri) {
        try {
            return Long.parseLong(uri.getLastPathSegment());
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static byte[] mp4Header() {
        byte[] header = new byte[24];
        header[3] = 24;
        System.arraycopy("ftypisom".getBytes(StandardCharsets.US_ASCII), 0, header, 4, 8);
        header[14] = 2;
        System.arraycopy("isomavc1".getBytes(StandardCharsets.US_ASCII), 0, header, 16, 8);
        return header;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] columns = projection != null ? projection : new String[] {OpenableColumns.SIZE};
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = declaredSize(uri);
            } else if ("mime_type".equals(columns[i])) {
                row[i] = "video/mp4";
            }
        }
        MatrixCursor cursor = new MatrixCursor(columns);
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "video/mp4";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            throw new java.io.FileNotFoundException("pipe");
        }
        ParcelFileDescriptor write = pipe[1];
        long total = Math.min(declaredSize(uri), SERVED_BYTES);
        new Thread(() -> {
            try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(write)) {
                byte[] header = mp4Header();
                out.write(header);
                out.write(new byte[(int) Math.max(0L, total - header.length)]);
            } catch (IOException e) {
                // The reader closed the pipe.
            }
        }, "sized-source").start();
        return pipe[0];
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
