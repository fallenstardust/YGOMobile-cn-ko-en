package cn.garymb.ygomobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public class AssetShareProvider extends ContentProvider {
    private static final String TAG = "AssetShareProvider";

    public static final String AUTHORITY_SUFFIX = ".assets";

    public static Uri buildShareUri(Context context, String assetPath) {
        return Uri.parse("content://" + context.getPackageName() + AUTHORITY_SUFFIX + "/" + assetPath);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private static String toAssetPath(Uri uri) throws FileNotFoundException {
        String path = uri.getPath();
        if (path == null || path.length() < 2) {
            throw new FileNotFoundException(uri.toString());
        }
        String assetPath = path.substring(1);
        for (String seg : assetPath.split("/")) {
            if (seg.isEmpty() || "..".equals(seg)) {
                throw new FileNotFoundException(uri.toString());
            }
        }
        return assetPath;
    }

    private static String getTypeFor(String assetPath) {
        String lower = assetPath.toLowerCase();
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".conf")) return "text/plain";
        return "application/octet-stream";
    }

    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new IllegalArgumentException("read-only provider: " + mode);
        }
        final String assetPath = toAssetPath(uri);
        Context context = getContext();
        if (context == null) {
            throw new FileNotFoundException(assetPath);
        }
        final InputStream in;
        try {
            in = context.getAssets().open(assetPath);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw (FileNotFoundException) new FileNotFoundException(assetPath).initCause(e);
        }
        return openPipeHelper(uri, getTypeFor(assetPath), null, in,
                (output, pipeUri, mimeType, opts, stream) -> {
                    if (stream == null) {
                        Log.w(TAG, "null stream for " + assetPath);
                        return;
                    }
                    try (InputStream input = stream;
                         OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = input.read(buffer)) != -1) {
                            out.write(buffer, 0, n);
                        }
                    } catch (IOException e) {
                        // 读端提前关闭（EPIPE）或 assets 读取失败，无需恢复
                        Log.w(TAG, "pipe copy failed: " + assetPath, e);
                    }
                });
    }

    @Override
    public Cursor query(@NonNull Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        String assetPath;
        try {
            assetPath = toAssetPath(uri);
        } catch (FileNotFoundException e) {
            Log.w(TAG, "query invalid uri: " + uri);
            return null;
        }
        Context context = getContext();
        if (context == null){
            Log.w(TAG, "query context is null");
            return null;
        }
        String[] cols = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = assetPath.substring(assetPath.lastIndexOf('/') + 1);
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                // stored 资产用 openFd 拿真实大小；deflate 压缩资产没有独立 fd，返回 -1
                long size = -1;
                try (AssetFileDescriptor afd = context.getAssets().openFd(assetPath)) {
                    size = afd.getLength();
                } catch (IOException ignored) {
                }
                row[i] = size;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(@NonNull Uri uri) {
        try {
            return getTypeFor(toAssetPath(uri));
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public Uri insert(@NonNull Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read-only provider");
    }

    @Override
    public int delete(@NonNull Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only provider");
    }

    @Override
    public int update(@NonNull Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read-only provider");
    }
}
