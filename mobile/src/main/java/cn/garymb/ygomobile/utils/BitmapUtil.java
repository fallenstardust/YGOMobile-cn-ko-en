package cn.garymb.ygomobile.utils;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.os.Build;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Size;
import android.view.View;

import androidx.annotation.RequiresApi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

@SuppressWarnings("deprecation")
public class BitmapUtil {
    private static final String TAG = "BitmapUtil";
    private final static long MAX_BITMAP;

    static {
        DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
        MAX_BITMAP = (dm.widthPixels * dm.heightPixels) / 5 * 4;
    }

    public static void destroy(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled())
            bitmap.recycle();
        bitmap = null;
    }

    public static void destroy(Drawable drawable) {
        if (drawable != null) {
            drawable.setCallback(null);
            if (drawable instanceof BitmapDrawable) {
                BitmapDrawable bitmapDrawable = (BitmapDrawable) drawable;
                destroy(bitmapDrawable.getBitmap());
            }
            drawable = null;
        }
    }

    public static boolean saveBitmap(Bitmap bm, String file, int quality) {
        if (bm == null || file == null)
            return false;
        File f = new File(file);
        File dir = f.getParentFile();
        if (dir == null)
            return false;
        if (!dir.isDirectory() && !dir.mkdirs())
            return false;
        boolean png = f.getName().toLowerCase(Locale.US).endsWith(".png");
        File tmp;
        try {
            tmp = File.createTempFile(".bmp_save_", ".tmp", dir);
        } catch (IOException e) {
            Log.e(TAG, "create temp file failed: " + f, e);
            return false;
        }
        FileOutputStream out = null;
        boolean ok = false;
        try {
            out = new FileOutputStream(tmp);
            ok = png ? bm.compress(Bitmap.CompressFormat.PNG, quality, out)
                    : bm.compress(Bitmap.CompressFormat.JPEG, quality, out);
            out.flush();
            IOUtils.close(out);
            out = null;
            if (!ok || tmp.length() <= 0)
                return false;
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                //rename 失败直接返回失败并保留原图，绝不先删除原文件再重试
                return tmp.renameTo(f);
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "saveBitmap failed: " + f, e);
            return false;
        } finally {
            IOUtils.close(out);
            if (tmp.exists())
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }
    }

    public static BitmapFactory.Options getImageInfo(InputStream inputStream) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true; // 为true里只读图片的信息，如果长宽，返回的bitmap为null
        options.inDither = false;
        BitmapFactory.decodeStream(inputStream, null, options);
        return options;
    }

    public static Bitmap getBitmapFormAssets(Context context, String name, int w, int h) {
        InputStream inputStream = null;
        Bitmap bitmap = null;
        AssetManager assetManager = context.getAssets();
        try {
            inputStream = assetManager.open(name);
            BitmapFactory.Options options = getImageInfo(inputStream);
            inputStream.close();
            inputStream = assetManager.open(name);
            bitmap = BitmapUtil.getBitmapByStream(inputStream, options.outWidth, options.outHeight, w, h);
        } catch (IllegalStateException e) {
            e.printStackTrace();
        } catch (Exception e) {

        } finally {
            IOUtils.close(inputStream);
        }
        return bitmap;
    }

    public static Bitmap getBitmapFormZip(String file, String name, int w, int h) {
        ZipFile zipFile = null;
        InputStream inputStream = null;
        Bitmap bitmap = null;
        try {
            zipFile = new ZipFile(file);
            ZipEntry entry = zipFile.getEntry(name);
            if (entry != null) {
                inputStream = zipFile.getInputStream(entry);
                BitmapFactory.Options options = getImageInfo(inputStream);
                inputStream.close();
                inputStream = zipFile.getInputStream(entry);
                bitmap = BitmapUtil.getBitmapByStream(inputStream, options.outWidth, options.outHeight, w, h);
            }
        } catch (IllegalStateException e) {
            e.printStackTrace();
        } catch (Exception e) {

        } finally {
            IOUtils.close(inputStream);
            IOUtils.closeZip(zipFile);
        }
        return bitmap;
    }

    public static Bitmap getBitmapFromFile(String path, int w, int h) {
        InputStream inputStream = null;
        Bitmap bmp = null;
        try {
            if (!new File(path).exists()) {
                return null;
            }
            inputStream = new FileInputStream(path);
            BitmapFactory.Options options = getImageInfo(inputStream);
            inputStream.close();
            inputStream = new FileInputStream(path);
            bmp = BitmapUtil.getBitmapByStream(inputStream, options.outWidth, options.outHeight, w, h);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            IOUtils.close(inputStream);
        }
        return bmp;
    }

    /***
     * @param drawinput
     * @param srcW      图片的宽
     * @param srcH      图片的高
     * @param dstW      目标的宽
     * @param dstH      目标的宽
     * @return
     */
    public static Bitmap getBitmapByStream(InputStream drawinput, float srcW, float srcH, float dstW, float dstH) {
        Bitmap b = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            if (dstW * dstH >= MAX_BITMAP) {
                options.inSampleSize = (int) ((srcH / dstH + srcW / dstW) / 2.0f);
            }
            options.inPurgeable = true;
            options.inInputShareable = true;
            b = BitmapFactory.decodeStream(drawinput, null, options);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return b;
    }

    public static Bitmap getBitmapFromView(View view) {
        if (view == null) return null;
        view.setDrawingCacheEnabled(true);
        view.destroyDrawingCache();
        view.buildDrawingCache(false);
        return view.getDrawingCache();
    }

    /***
     * @param isAutoScale 是否根据当前缩放
     * @param w           0的时候不缩放
     * @param h           0的时候不缩放
     * @return
     */
    public static Bitmap getBitmapFromView(View view, boolean isAutoScale,
                                           int rWidth, int rHeight, int w, int h) {
        view.setDrawingCacheEnabled(true);
        view.destroyDrawingCache();
        if (w > 0 && h > 0)
            onchildLayout(view, w, h);
        else if (rWidth > 0 && rHeight > 0) {
            onchildLayout(view, rWidth, rHeight);
        }
        view.buildDrawingCache(false);
        return view.getDrawingCache(isAutoScale);
    }

    static void onchildLayout(View view, int w, int h) {
        int widthSpec = View.MeasureSpec.makeMeasureSpec(w,
                View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(h,
                View.MeasureSpec.EXACTLY);

        view.measure(widthSpec, heightSpec);
        view.layout(0, 0, w, h);
    }

    public static Bitmap drawBg4Bitmap(int color, Bitmap orginBitmap) {
        Paint paint = new Paint();
        paint.setColor(color);
        Bitmap bitmap = Bitmap.createBitmap(orginBitmap.getWidth(),
                orginBitmap.getHeight(), orginBitmap.getConfig());
        Canvas canvas = new Canvas(bitmap);
        canvas.drawRect(0, 0, orginBitmap.getWidth(), orginBitmap.getHeight(), paint);
        canvas.drawBitmap(orginBitmap, 0, 0, paint);
        return bitmap;
    }

    public static Paint getPaint(int saturation) {
        Paint mPaint = new Paint();
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(saturation);
        mPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        return mPaint;
    }

    /** 皮肤图（头像/卡背/背景）落盘质量：90 足以避开可见 JPEG 噪点，又不至于把背景顶到几 MB */
    public static final int JPEG_QUALITY = 90;

    @RequiresApi(Build.VERSION_CODES.P)
    private static Bitmap decodeWithDecoder(File file, int longSide) throws IOException {
        ImageDecoder.Source source = ImageDecoder.createSource(file);
        return ImageDecoder.decodeBitmap(source, (decoder, info, decodedSource) -> {
            // 要能在 Canvas 上二次绘制，必须拿到软件位图（硬件位图不可写）
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            // 降采样只用 setTargetSampleSize：它就是把结果缩到源图的 1/sampleSize，宽高严格同比。
            // 不要用 setTargetSize(w, h)：那是“期望尺寸”，部分解码路径会按请求的宽高各自处理，
            // 传 (longSide, longSide) 就把竖拍/横拍照片压成正方形画布，裁剪框里随之出现拉伸与黑边
            Size size = info.getSize();
            int srcLong = Math.max(size.getWidth(), size.getHeight());
            int sample = 1;
            while (srcLong / (sample * 2) >= longSide) {
                sample *= 2;
            }
            decoder.setTargetSampleSize(sample);
        });
    }

    /**
     * 为裁剪界面解码源图：得到一张“长边至少 {@code longSide}”且已按 EXIF 转正的位图。
     *
     * <p>{@code longSide} 必须由调用方按<b>显示与缩放需求</b>给，而不是按最终输出尺寸给：
     * 头像输出只要 128px，若按 128 解码，图进页面就已经是 128×128，既铺不开也没得裁。
     * 裁剪界面与落盘共用这一张图（不跨 Activity 传位图也不重复解码），所以界面上算出的
     * 框选区域与最终裁剪用的坐标系统然一致。
     */
    public static Bitmap decodeForCrop(String path, int longSide) {
        if (TextUtils.isEmpty(path) || longSide <= 0) {
            return null;
        }
        File file = new File(path);
        if (!file.isFile()) {
            return null;
        }
        Bitmap decoded = null;
        Bitmap upright = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decoded = decodeWithDecoder(file, longSide);
                upright = decoded;
            } else {
                decoded = decodeSampled(file, longSide);
                upright = rotateByExif(decoded, path);
            }
            return upright == null ? decoded : upright;
        } catch (Throwable t) {
            Log.w(TAG, "decodeForCrop failed: " + path, t);
            destroy(decoded);
            return null;
        }
    }

    /**
     * 按位图坐标的浮点矩形裁出区域，并缩放到精确 dstW×dstH（返回新位图，调用方负责回收）。
     * 用于裁剪界面的“确定”：区域由用户在界面上框选，已经反算到位图坐标。
     */
    public static Bitmap cropRectAndScaleTo(Bitmap src, RectF region, int dstW, int dstH) {
        if (src == null || region == null || dstW <= 0 || dstH <= 0) {
            return null;
        }
        // 夹到位图范围内，并保证最小尺寸（浮点误差、手指拖到边缘时会算出 0 或负值）
        float x = Math.max(0f, Math.min(region.left, src.getWidth() - 1f));
        float y = Math.max(0f, Math.min(region.top, src.getHeight() - 1f));
        float right = Math.max(x + 1f, Math.min(region.right, src.getWidth()));
        float bottom = Math.max(y + 1f, Math.min(region.bottom, src.getHeight()));
        Bitmap.Config config = src.getConfig() == null ? Bitmap.Config.ARGB_8888 : src.getConfig();
        Bitmap out = Bitmap.createBitmap(dstW, dstH, config);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        Matrix matrix = new Matrix();
        matrix.postTranslate(-x, -y);
        matrix.postScale(dstW / (right - x), dstH / (bottom - y));
        canvas.drawBitmap(src, matrix, paint);
        return out;
    }

    /** API 25~27 用：按长边算 inSampleSize 降采样解码（BitmapFactory 只会取 2 的幂） */
    private static Bitmap decodeSampled(File file, int longSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        InputStream in = new FileInputStream(file);
        try {
            BitmapFactory.decodeStream(in, null, bounds);
        } finally {
            IOUtils.close(in);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        // 以长边为基准：若要求“两边都不小于 longSide”，4000×3000 想把短边保到 2000 就只能全尺寸
        // 解码（≈48MB）；按长边算能真正降到 2000×1500 这种量级，显示与裁剪都够用
        int srcLong = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        while (srcLong / (sample * 2) >= longSide) {
            sample *= 2;
        }
        opts.inSampleSize = sample;
        InputStream in2 = new FileInputStream(file);
        try {
            return BitmapFactory.decodeStream(in2, null, opts);
        } finally {
            IOUtils.close(in2);
        }
    }

    /**
     * 按 EXIF 方向转正（仅 API 28 以下需要：那些版本的 BitmapFactory 不处理方向，而 P+
     * 统一走 {@link ImageDecoder}，它自己会应用方向）。
     */
    private static Bitmap rotateByExif(Bitmap src, String path) throws IOException {
        if (src == null) {
            return null;
        }
        int orientation = new ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        float degrees;
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                degrees = 90f;
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                degrees = 180f;
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                degrees = 270f;
                break;
            default:
                // 包横向镜像等少见情形不单独处理，按原图方向输出
                return src;
        }
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), matrix, true);
    }

}
