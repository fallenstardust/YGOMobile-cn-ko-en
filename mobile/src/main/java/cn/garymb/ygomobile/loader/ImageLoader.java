package cn.garymb.ygomobile.loader;

import android.graphics.drawable.Drawable;
import android.util.Log;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.RequestBuilder;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.lite.BuildConfig;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.glide.GlideCompat;
import ocgcore.data.Card;

public class ImageLoader implements Closeable {
    public enum Type {
        //origin size
        origin(0),
        //44x64
        @Deprecated
        mini(1),
        //177x254
        small(2),
        //531x762
        middle(3);
        private final int id;

        Type(int id) {
            this.id = id;
        }

        public int getId() {
            return id;
        }
    }

    private static final String TAG = ImageLoader.class.getSimpleName();
    //全局共享的zip缓存：所有ImageLoader实例复用已打开的ZipFile，
    //避免每次bindImage都重新new ZipFile解析zip头；记录大小与修改时间以便卡包覆写后重建
    private static final Map<String, CachedZip> ZIP_FILE_CACHE = new ConcurrentHashMap<>();
    //APK assets 内主卡图包（data/pics.zip）的直读缓存：不落地复制，按 asset 路径复用索引
    private static final Map<String, AssetZipFile> ASSET_ZIP_CACHE = new ConcurrentHashMap<>();
    //卡图资源统一版本号：扩展开关切换、卡包增删/替换/重载时递增，纳入 CardImageModel 缓存键使旧 Glide 缓存失效
    private static final AtomicLong CARD_IMAGE_RESOURCE_VERSION = new AtomicLong(1L);
    /** 卡包档案指纹的短时缓存（ms）：避免列表滑动每次 bindImage 都重新 list/sort 扩展目录 */
    private static final long PACK_FINGERPRINT_CACHE_MS = 500L;
    private static volatile long sCachedPackFingerprint;
    private static volatile long sPackFingerprintCachedAt;

    public static long getCardImageResourceVersion() {
        return CARD_IMAGE_RESOURCE_VERSION.get();
    }

    /**
     * expansions/ 下卡包档案（zip/ypk）的稳定指纹（文件名+长度+修改时间组合）：
     * 跨进程重启保持一致，外部文件管理器增删/替换卡包后变化，用于 Glide 磁盘缓存键。
     */
    public static long getExpansionPackFingerprint() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sPackFingerprintCachedAt < PACK_FINGERPRINT_CACHE_MS) {
            return sCachedPackFingerprint;
        }
        synchronized (ImageLoader.class) {
            now = android.os.SystemClock.uptimeMillis();
            if (now - sPackFingerprintCachedAt < PACK_FINGERPRINT_CACHE_MS) {
                return sCachedPackFingerprint;
            }
            long fp = 1L;
            File[] files = AppsSettings.get().getExpansionFiles();
            if (files != null) {
                for (File f : files) {
                    fp = fp * 31 + f.getName().hashCode();
                    fp = fp * 31 + f.length();
                    fp = fp * 31 + f.lastModified();
                }
            }
            sCachedPackFingerprint = fp;
            sPackFingerprintCachedAt = now;
            return fp;
        }
    }

    public static void notifyCardImageResourcesChanged() {
        CARD_IMAGE_RESOURCE_VERSION.incrementAndGet();
    }

    private static final class CachedZip {
        final ZipFile zipFile;
        final long length;
        final long lastModified;

        CachedZip(ZipFile zipFile, long length, long lastModified) {
            this.zipFile = zipFile;
            this.length = length;
            this.lastModified = lastModified;
        }
    }

    public ImageLoader() {
    }

    public ImageLoader(boolean useCache) {
    }

    /**
     * 打开zip(包括ypk)并全局缓存已打开的ZipFile，可被Glide后台线程并发调用。
     * 文件大小或 mtime 变化（卡包被替换/覆写）时关闭旧句柄并重新打开。
     */
    @Nullable
    private static ZipFile openZip(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        String key = file.getAbsolutePath();
        long length = file.length();
        long lastModified = file.lastModified();
        synchronized (ZIP_FILE_CACHE) {
            CachedZip cached = ZIP_FILE_CACHE.get(key);
            if (cached != null) {
                if (cached.length == length && cached.lastModified == lastModified) {
                    return cached.zipFile;
                }
                ZIP_FILE_CACHE.remove(key);
                IOUtils.closeZip(cached.zipFile);
            }
            try {
                ZipFile zipFile = new ZipFile(file);
                ZIP_FILE_CACHE.put(key, new CachedZip(zipFile, length, lastModified));
                return zipFile;
            } catch (Throwable e) {
                return null;
            }
        }
    }

    public void resume() {

    }

    public void clearZipCache() {
        //关闭zip
        synchronized (ZIP_FILE_CACHE) {
            for (CachedZip cached : ZIP_FILE_CACHE.values()) {
                IOUtils.closeZip(cached.zipFile);
            }
            ZIP_FILE_CACHE.clear();
        }
        //关闭 assets 内 zip 直读器
        for (AssetZipFile zipFile : ASSET_ZIP_CACHE.values()) {
            zipFile.close();
        }
        ASSET_ZIP_CACHE.clear();
    }

    @Override
    public void close() {
        if (BuildConfig.DEBUG_MODE) {
            Log.d(TAG, "close and clean cache");
        }
        clearZipCache();
    }

    /**
     * 按卡号查找并读取卡图数据。
     * 该方法由CardImageFetcher在Glide后台线程调用，请勿在主线程调用；
     * 亦供TextureLoader后台解码线程复用，保证GL卡图与bindImage同源同字节。
     * <p>统一优先级（高→低，ES ＞ EZ ＞ RS ＞ A）：expansions/pics 散文件 ＞ 卡包
     * zip/ypk（按文件名字典序倒序，靠后名包优先）＞ 主 pics/ 散文件 ＞ assets
     * {@code data/pics.zip}。与 image_manager.cpp / 两套 C++ 内核统一。
     */
    @Nullable
    public static byte[] findCardImageData(long code) {
        return findImageData(Constants.CORE_IMAGE_PATH + "/" + code,
                Constants.CORE_EXPANSIONS_IMAGE_PATH + "/" + code);
    }

    /**
     * 卡图/场地卡图统一查找入口：各来源已封装成独立方法，
     * 调整优先级只需改这里的方法调用顺序（当前 ES ＞ EZ ＞ RS ＞ A）。
     */
    @Nullable
    private static byte[] findImageData(String name, String expansionName) {
        String resourcePath = AppsSettings.get().getResourcePath();
        byte[] data;
        if (AppsSettings.get().isReadExpansions()) {
            data = readExpansionLooseImage(resourcePath, expansionName);              // ES
            if (data != null) {
                return data;
            }
            data = readExpansionPackImage(name);                                    // EZ
            if (data != null) {
                return data;
            }
        }
        data = readLocalLooseImage(resourcePath, name);                         // RS
        if (data != null) {
            return data;
        }
        return readAssetPicsZipImage(name);                                     // A
    }

    /** ES：expansions/pics 散文件 */
    @Nullable
    private static byte[] readExpansionLooseImage(String resourcePath, String expansionName) {
        for (String ex : Constants.IMAGE_EX) {
            byte[] data = readFile(new File(resourcePath, expansionName + ex));
            if (data != null) {
                return data;
            }
        }
        return null;
    }

    /** EZ：卡包档案（zip/ypk）倒序遍历，字典序靠后的包优先 */
    @Nullable
    private static byte[] readExpansionPackImage(String name) {
        File[] files = AppsSettings.get().getExpansionFiles();
        if (files != null) {
            for (int i = files.length - 1; i >= 0; i--) {
                ZipFile zipFile = openZip(files[i]);
                if (zipFile == null) {
                    continue;
                }
                byte[] data = readZipEntry(zipFile, name);
                if (data != null) {
                    return data;
                }
            }
        }
        return null;
    }

    /** RS：资源目录 pics/ 散文件 */
    @Nullable
    private static byte[] readLocalLooseImage(String resourcePath, String name) {
        for (String ex : Constants.IMAGE_EX) {
            byte[] data = readFile(new File(resourcePath, name + ex));
            if (data != null) {
                return data;
            }
        }
        return null;
    }

    /** A：assets 内主资源 data/pics.zip */
    @Nullable
    private static byte[] readAssetPicsZipImage(String name) {
        return readAssetZipEntry(Constants.ASSETS_PATH + Constants.CORE_PICS_ZIP, name);
    }

    @Nullable
    private static byte[] readZipEntry(ZipFile zipFile, String nameWithoutEx) {
        InputStream inputStream = null;
        try {
            for (String ex : Constants.IMAGE_EX) {
                ZipEntry entry = zipFile.getEntry(nameWithoutEx + ex);
                if (entry != null) {
                    inputStream = zipFile.getInputStream(entry);
                    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
                    IOUtils.copy(inputStream, outputStream);
                    return outputStream.toByteArray();
                }
            }
        } catch (Exception e) {
            //按未找到处理，由Glide显示error占位图
        } finally {
            IOUtils.close(inputStream);
        }
        return null;
    }

    /** 打开并全局缓存 APK assets 内的 zip 档案直读器（data/pics.zip）；打不开返回 null */
    @Nullable
    private static AssetZipFile openAssetZip(String assetPath) {
        AssetZipFile zipFile = ASSET_ZIP_CACHE.get(assetPath);
        if (zipFile != null) {
            return zipFile;
        }
        App app = App.get();
        if (app == null) {
            return null;
        }
        AssetZipFile created = AssetZipFile.open(app, assetPath);
        if (created == null) {
            return null;
        }
        AssetZipFile old = ASSET_ZIP_CACHE.putIfAbsent(assetPath, created);
        if (old != null) {
            created.close();
            return old;
        }
        return created;
    }

    /** 从 assets 内的 zip 档案读取条目（按主卡图扩展名顺序逐个尝试）；失败/不存在返回 null */
    @Nullable
    private static byte[] readAssetZipEntry(String assetPath, String nameWithoutEx) {
        AssetZipFile zip = openAssetZip(assetPath);
        if (zip == null) {
            return null;
        }
        for (String ex : Constants.IMAGE_EX) {
            byte[] data = zip.readEntry(nameWithoutEx + ex);
            if (data != null) {
                return data;
            }
        }
        return null;
    }

    /**
     * 按场地魔法卡号查找场地背景图数据（image_manager.cpp GetTextureField 同源路径）：
     * 与 {@link #findCardImageData} 同一统一优先级——expansions/pics/field 散文件 ＞
     * 卡包 zip/ypk（倒序，靠后名包优先）＞ 主 pics/field 散文件 ＞ pics.zip（assets 直读，
     * 失败回落本地旧副本）。
     */
    @Nullable
    public static byte[] findFieldImageData(long code) {
        String suffix = "/" + Constants.CORE_IMAGE_FIELD_PATH + "/" + code;
        return findImageData(Constants.CORE_IMAGE_PATH + suffix,
                Constants.CORE_EXPANSIONS_IMAGE_PATH + suffix);
    }

    @Nullable
    private static byte[] readFile(File file) {
        InputStream inputStream = null;
        try {
            inputStream = new FileInputStream(file);
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            IOUtils.copy(inputStream, outputStream);
            return outputStream.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            IOUtils.close(inputStream);
        }
    }

    public void bindImage(ImageView imageview, Card card, @NonNull Type type) {
        if (card == null) {
            imageview.setImageResource(R.drawable.unknown);
        } else {
            bindImage(imageview, card.Code, null, type);
        }
    }


    public void bindImage(ImageView imageview, long code, @NonNull Type type) {
        bindImage(imageview, code, null, type);
    }

    public File getImageFile(long code) {
        String resourcePath = AppsSettings.get().getResourcePath();
        //expansions 散文件仅在扩展开关开启时优先，与 findCardImageData 的 ES > RS 优先级保持一致
        if (AppsSettings.get().isReadExpansions()) {
            for (String ex : Constants.IMAGE_EX) {
                File file_ex = new File(resourcePath, Constants.CORE_EXPANSIONS_IMAGE_PATH + "/" + code + ex);
                if (file_ex.isFile()) {
                    return file_ex;
                }
            }
        }
        for (String ex : Constants.IMAGE_EX) {
            File file = new File(resourcePath, Constants.CORE_IMAGE_PATH + "/" + code + ex);
            if (file.isFile()) {
                return file;
            }
        }
        return null;
    }

    public void bindImage(ImageView imageview, long code, Drawable pre, @NonNull Type type) {
        if (BuildConfig.DEBUG_MODE) {
            Log.v(TAG, "bind image:" + code + ", type=" + type);
        }
        try {
            //通过CardImageModelLoader在Glide后台线程完成zip/文件查找与解码，
            //主线程不再有任何磁盘IO；不预设unknown、不用过渡动画，内存缓存命中时卡图立即显示
            RequestBuilder<Drawable> resource = GlideCompat.with(imageview.getContext())
                    .load(new CardImageModel(code));
            if (pre != null) {
                resource.placeholder(pre);
            } else {
                resource.placeholder(R.drawable.unknown);
            }
            resource.error(R.drawable.unknown);
            resource.into(imageview);
        } catch (Exception e) {
            Log.e(TAG, "$", e);
        }
    }

}
