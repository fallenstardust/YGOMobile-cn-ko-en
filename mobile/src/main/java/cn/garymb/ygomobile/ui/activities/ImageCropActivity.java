package cn.garymb.ygomobile.ui.activities;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.appcompat.app.AppCompatActivity;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.BitmapUtil;
import cn.garymb.ygomobile.utils.YGOUtil;

/**
 * 图片裁剪页：把选好的图按目标宽高比框选后再输出精确尺寸的文件。
 *
 * <p>取代旧 ImageSelector 库内置的裁剪步骤（{@code cropSize(w, h, w, h)}），因为库要自建相册列表、
 * 必须申请存储权限，在 Android 13+ 上会卡在权限提示上。现在取图走系统图片选择器，裁剪由本页完成：
 * 系统选择器把图拷成本地缓存文件后启动本页，本页只认文件路径，不涉及跨应用 uri 授权时效问题。
 *
 * <p>交互与约束：图片用矩阵变换绘制，可单指拖动、双指缩放；裁剪框按目标比例居中摆放且固定不动，
 * 矩阵每次变化后都夹到"图片始终铺满裁剪框"，所以框内不会出现空白或超出图片的区域的。
 * 点确定时把屏幕坐标的裁剪框用逆矩阵反算回位图坐标，裁出并缩放到目标宽高后落盘，
 * 返回 {@code RESULT_OK}；源位图与裁剪界面共用同一张，坐标系统然一致。
 */
public class ImageCropActivity extends AppCompatActivity {
    private static final String TAG = "ImageCropActivity";
    /** 待裁剪的本地文件路径（由调用方从系统选择器的 uri 拷出来） */
    public static final String EXTRA_SRC = "crop_src_path";
    /** 输出文件路径，决定扩展名即编码格式（jpg/png） */
    public static final String EXTRA_OUT = "crop_out_path";
    public static final String EXTRA_WIDTH = "crop_out_width";
    public static final String EXTRA_HEIGHT = "crop_out_height";

    /** 裁剪框与视图边缘的最小间距（px） */
    private static final int FRAME_PADDING_DP = 20;
    /** 解码余量：按裁剪框屏幕长边的多少倍去解码，留出双指放大的清晰度 */
    private static final float DECODE_SUPERSAMPLE = 2f;
    /** 解码长边封顶：防止极端大图整幅进内存 */
    private static final int DECODE_MAX_LONG_SIDE = 2560;
    /** 最大放大倍数（相对“刚好铺满裁剪框”），防止无限放大成糊图 */
    private static final float MAX_ZOOM_FACTOR = 6f;

    private ImageView imageView;
    private View maskTop;
    private View maskBottom;
    private View maskLeft;
    private View maskRight;
    private View cropFrame;

    /** 显示与裁剪共用的那一张位图（已按 EXIF 转正） */
    private Bitmap source;
    private final Matrix imageMatrix = new Matrix();
    /** 裁剪框，屏幕坐标（相对 imageView） */
    private final RectF cropRect = new RectF();
    /** 刚好铺满裁剪框所需的缩放比，作为缩放下限 */
    private float fitScale = 1f;
    private boolean laidOut;
    private boolean saving;
    private int outWidth;
    private int outHeight;
    private String outPath;
    private ScaleGestureDetector scaleDetector;
    private float lastTouchX;
    private float lastTouchY;

    /** 组装启动参数：源文件、输出文件与目标宽高 */
    public static Intent getIntent(Context context, String srcPath, String outFile, int width, int height) {
        return new Intent(context, ImageCropActivity.class)
                .putExtra(EXTRA_SRC, srcPath)
                .putExtra(EXTRA_OUT, outFile)
                .putExtra(EXTRA_WIDTH, width)
                .putExtra(EXTRA_HEIGHT, height);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        outPath = getIntent().getStringExtra(EXTRA_OUT);
        outWidth = getIntent().getIntExtra(EXTRA_WIDTH, 0);
        outHeight = getIntent().getIntExtra(EXTRA_HEIGHT, 0);
        String src = getIntent().getStringExtra(EXTRA_SRC);
        if (outPath == null || outWidth <= 0 || outHeight <= 0 || src == null) {
            Log.w(TAG, "bad crop request, finish: src=" + src + " out=" + outPath
                    + " size=" + outWidth + "x" + outHeight);
            finish();
            return;
        }
        setContentView(R.layout.activity_image_crop);
        imageView = findViewById(R.id.img_crop);
        maskTop = findViewById(R.id.crop_mask_top);
        maskBottom = findViewById(R.id.crop_mask_bottom);
        maskLeft = findViewById(R.id.crop_mask_left);
        maskRight = findViewById(R.id.crop_mask_right);
        cropFrame = findViewById(R.id.crop_frame);
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector detector) {
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                zoomBy(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        findViewById(R.id.btn_crop_cancel).setOnClickListener(v -> finish());
        findViewById(R.id.btn_crop_ok).setOnClickListener(v -> cropAndSave());
        // 布局没完成前算不出裁剪框，先测好尺寸再解码，避免拿到大图才发现没地方画
        imageView.post(() -> {
            if (!setupCropRect()) {
                finish();
                return;
            }
            decodeThenShow(src);
        });
    }

    /** 按目标宽高比在可见区域里取最大居中矩形作为裁剪框，并把遮罩摆好 */
    private boolean setupCropRect() {
        int w = imageView.getWidth();
        int h = imageView.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        float pad = dp(FRAME_PADDING_DP);
        float availW = w - pad * 2;
        float availH = h - pad * 2;
        if (availW <= 0 || availH <= 0) {
            return false;
        }
        float ratio = (float) outWidth / outHeight;
        float cw = availW;
        float ch = cw / ratio;
        if (ch > availH) {
            ch = availH;
            cw = ch * ratio;
        }
        cropRect.set((w - cw) / 2f, (h - ch) / 2f, (w + cw) / 2f, (h + ch) / 2f);
        laidOut = true;
        return true;
    }

    private void decodeThenShow(String src) {
        // 关键：解码尺寸要按“裁剪框在屏幕上的像素 × 放大余量”算，不能按输出尺寸算。
        // 头像输出只到 128，若按 128 解码，图进页面就已经是 128×128，既铺不满也没得裁；
        // 缩到目标尺寸是点“确定”时才做的事
        int frameLong = Math.round(Math.max(cropRect.width(), cropRect.height()));
        int wanted = Math.min(Math.round(frameLong * DECODE_SUPERSAMPLE), DECODE_MAX_LONG_SIDE);
        final int longSide = Math.max(wanted, Math.max(outWidth, outHeight));
        VUiKit.defer().when(() -> {
            Bitmap bmp = BitmapUtil.decodeForCrop(src, longSide);
            runOnUiThread(() -> onDecoded(bmp));
        }).fail(e -> {
            Log.w(TAG, "decode failed", e);
            runOnUiThread(this::finishQuietly);
        });
    }

    private void onDecoded(Bitmap bmp) {
        if (isFinishing() || isDestroyed()) {
            BitmapUtil.destroy(bmp);
            return;
        }
        if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) {
            finishQuietly();
            return;
        }
        source = bmp;
        imageView.setImageBitmap(source);
        fitScale = Math.max(cropRect.width() / source.getWidth(),
                cropRect.height() / source.getHeight());
        // 初始按 fit-cover 铺满裁剪框并居中
        imageMatrix.reset();
        imageMatrix.postScale(fitScale, fitScale);
        imageMatrix.postTranslate(
                cropRect.centerX() - source.getWidth() * fitScale / 2f,
                cropRect.centerY() - source.getHeight() * fitScale / 2f);
        applyMatrix();
        layoutMasks();
    }

    /** 以 (fx, fy) 为焦点缩放，并夹在 [fitScale, fitScale*MAX_ZOOM_FACTOR] 之间 */
    private void zoomBy(float factor, float fx, float fy) {
        if (source == null || factor <= 0f) {
            return;
        }
        // Matrix 没有 getScaleX()，只能取完整值矩阵（getValues 的索引常量）
        float[] values = new float[9];
        imageMatrix.getValues(values);
        float current = values[Matrix.MSCALE_X];
        float target = Math.min(Math.max(current * factor, fitScale), fitScale * MAX_ZOOM_FACTOR);
        if (Math.abs(target - current) < 0.0001f) {
            return;
        }
        imageMatrix.postScale(target / current, target / current, fx, fy);
        applyMatrix();
    }

    private void panBy(float dx, float dy) {
        if (source == null || (dx == 0f && dy == 0f)) {
            return;
        }
        imageMatrix.postTranslate(dx, dy);
        applyMatrix();
    }

    /** 刷新矩阵并夹住位移：图片任何一边都不许退到裁剪框以内 */
    private void applyMatrix() {
        clampToCrop();
        imageView.setImageMatrix(imageMatrix);
    }

    private void clampToCrop() {
        if (source == null) {
            return;
        }
        float[] pts = new float[8];
        imageMatrix.mapPoints(pts, new float[]{
                0, 0, source.getWidth(), 0, source.getWidth(), source.getHeight(),
                0, source.getHeight()});
        float left = Math.min(pts[0], pts[6]);
        float right = Math.max(pts[0], pts[2]);
        float top = Math.min(pts[1], pts[3]);
        float bottom = Math.max(pts[5], pts[7]);
        float dx = 0f;
        float dy = 0f;
        if (right < cropRect.right) {
            dx = cropRect.right - right;
        } else if (left > cropRect.left) {
            dx = cropRect.left - left;
        }
        if (bottom < cropRect.bottom) {
            dy = cropRect.bottom - bottom;
        } else if (top > cropRect.top) {
            dy = cropRect.top - top;
        }
        if (dx != 0f || dy != 0f) {
            imageMatrix.postTranslate(dx, dy);
        }
    }

    /**
     * 摆放四块遮罩与裁剪框边框。裁剪框在页面里固定不动，所以只需在图准备好后摆一次；
     * 放进手势回调会每帧重设 LayoutParams 触发无谓的重排。
     */
    private void layoutMasks() {
        if (!laidOut || source == null) {
            return;
        }
        int areaW = imageView.getWidth();
        int areaH = imageView.getHeight();
        int l = Math.round(cropRect.left);
        int t = Math.round(cropRect.top);
        int r = Math.round(cropRect.right);
        int b = Math.round(cropRect.bottom);
        setSize(maskTop, areaW, t, 0, 0);
        // 下边遮罩从裁剪框底端起算，不是从顶端起
        setSize(maskBottom, areaW, areaH - b, 0, b);
        setSize(maskLeft, l, b - t, 0, t);
        setSize(maskRight, areaW - r, b - t, r, t);
        setSize(cropFrame, r - l, b - t, l, t);
    }

    private void setSize(View view, int width, int height, int leftMargin, int topMargin) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (!(lp instanceof FrameLayout.LayoutParams)) {
            return;
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) lp;
        params.width = Math.max(0, width);
        params.height = Math.max(0, height);
        params.leftMargin = leftMargin;
        params.topMargin = topMargin;
        view.setLayoutParams(params);
    }

    /** 反算裁剪框到位图坐标，裁出并缩放到精确目标尺寸后落盘 */
    private void cropAndSave() {
        if (source == null || saving) {
            return;
        }
        Matrix inverse = new Matrix();
        if (!imageMatrix.invert(inverse)) {
            Log.w(TAG, "image matrix not invertible");
            YGOUtil.show(R.string.image_pick_failed);
            return;
        }
        RectF region = new RectF(cropRect);
        inverse.mapRect(region);
        final Bitmap cropped = BitmapUtil.cropRectAndScaleTo(source, region, outWidth, outHeight);
        if (cropped == null) {
            YGOUtil.show(R.string.image_pick_failed);
            return;
        }
        saving = true;
        final String target = outPath;
        // JPEG 编码不轻，放子线程；写完再回主线程收页
        new Thread(() -> {
            boolean ok = BitmapUtil.saveBitmap(cropped, target, BitmapUtil.JPEG_QUALITY);
            BitmapUtil.destroy(cropped);
            runOnUiThread(() -> {
                saving = false;
                if (!ok) {
                    YGOUtil.show(R.string.image_pick_failed);
                    return;
                }
                Log.i(Constants.TAG, "裁剪已保存 " + target + " " + outWidth + "x" + outHeight);
                setResult(RESULT_OK);
                finish();
            });
        }, "ImageCropSave").start();
    }

    private void finishQuietly() {
        if (!isFinishing()) {
            YGOUtil.show(R.string.image_pick_failed);
            finish();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() == 1 && !scaleDetector.isInProgress()) {
                    panBy(event.getX() - lastTouchX, event.getY() - lastTouchY);
                }
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 解码期间页面被关掉时，位图由这里统一回收（保存路径上的副本在子线程里已回收）
        if (imageView != null) {
            imageView.setImageDrawable(null);
        }
        BitmapUtil.destroy(source);
        source = null;
    }

    private float dp(int value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
