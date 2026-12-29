package cn.garymb.ygomobile;

import android.text.TextUtils;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class NativeInitOptions {

    private static final int BUFFER_MAX_SIZE = 8192;

    public int mOpenglVersion;

    //工作目录
    public String mWorkPath;

    // /data/data/cards.cdb;a.cdb;b.cdb
    public final List<String> mDbList;

    //asset:pics/scripts 标记（主资源 pics.zip/scripts.zip 现直读 APK assets，如 asset:data/pics.zip）；
    //卡包 zip/ypk 为本地绝对路径（libYGOMobile.so 靠本列表把 scripts.zip 挂进 irrlicht
    //FileArchives 读主卡片脚本；libygoengine.so 薄 JNI 引擎另走自身直读，不依赖本列表）
    public final List<String> mArchiveList;

    // 以下五项为主资料文件的 asset 直读路径，均带 Constants.ASSET_ARCHIVE_PREFIX 前缀（native 侧
    // 统一剥前缀后交给 IFileSystem::createAndOpenFile / AAssetManager_open）：不再将
    // ygo.ttf / strings.conf / bot.conf / lflist.conf / single/ 拷贝到 files/ygocore，而按当前资料语言直读 APK assets
    public String mFontPath;
    public String mStringsConfPath;
    public String mBotConfPath;
    /** 当前资料语言残局目录 asset 前缀（"asset:data/single" 或 "asset:en/data/single"） */
    public String mSingleAssetPrefix;
    /** 内置禁限卡表 asset 路径（不分语言，恒为 "asset:data/conf/lflist.conf"） */
    public String mLflistConfPath;

    //int main(int argc, char*[] argv)
    public final List<String> mArgvList;

    public int mCardQuality;

    public boolean mIsFontAntiAliasEnabled;

    public boolean mIsPendulumScaleEnabled;

    /** 是否读取 expansions/ 下的扩展卡包与散资源 */
    public boolean mIsReadExpansionsEnabled = true;

    public NativeInitOptions() {
        mDbList = new ArrayList<>();
        mArchiveList = new ArrayList<>();
        mArgvList = new ArrayList<>();
    }

    public ByteBuffer toNativeBuffer() {
        ByteBuffer buffer = ByteBuffer.allocateDirect(BUFFER_MAX_SIZE);
        putInt(buffer, mOpenglVersion);
        putInt(buffer, mCardQuality);
        putInt(buffer, mIsFontAntiAliasEnabled ? 1 : 0);
        putInt(buffer, mIsPendulumScaleEnabled ? 1 : 0);

        putString(buffer, mWorkPath);
        putInt(buffer, mDbList.size());
        for(String str:mDbList){
            putString(buffer, str);
        }
        putInt(buffer, mArchiveList.size());
        for (String str : mArchiveList) {
            putString(buffer, str);
        }
        putInt(buffer, mArgvList.size());
        for (String str : mArgvList) {
            putString(buffer, str);
        }
        // native 侧需按相同顺序 ReadString（android_tools.cpp::InitOptions::InitOptions）
        putString(buffer, mFontPath);
        putString(buffer, mStringsConfPath);
        putString(buffer, mBotConfPath);
        putString(buffer, mSingleAssetPrefix);
        putString(buffer, mLflistConfPath);
        putInt(buffer, mIsReadExpansionsEnabled ? 1 : 0);
        return buffer;
    }

    @Override
    public String toString() {
        return "NativeInitOptions{" +
                "mOpenglVersion=" + mOpenglVersion +
                ", mWorkPath='" + mWorkPath + '\'' +
                ", mDbList='" + mDbList + '\'' +
                ", mArchiveList='" + mArchiveList + '\'' +
                ", mCardQuality=" + mCardQuality +
                ", mArgvList='" + mArgvList + '\'' +
                ", mFontPath='" + mFontPath + '\'' +
                ", mStringsConfPath='" + mStringsConfPath + '\'' +
                ", mBotConfPath='" + mBotConfPath + '\'' +
                ", mSingleAssetPrefix='" + mSingleAssetPrefix + '\'' +
                ", mLflistConfPath='" + mLflistConfPath + '\'' +
                ", mIsFontAntiAliasEnabled=" + mIsFontAntiAliasEnabled +
                ", mIsPendulumScaleEnabled=" + mIsPendulumScaleEnabled +
                ", mIsReadExpansionsEnabled=" + mIsReadExpansionsEnabled +
                '}';
    }

    private void putString(ByteBuffer buffer, String str) {
        if (TextUtils.isEmpty(str)) {
            buffer.putInt(Integer.reverseBytes(0));
        } else {
            buffer.putInt(Integer.reverseBytes(str.getBytes().length));
            buffer.put(str.getBytes());
        }
    }

    @SuppressWarnings("unused")
    private void putChar(ByteBuffer buffer, char value) {
        Short svalue = (short) value;
        buffer.putShort((Short.reverseBytes(svalue)));
    }

    private void putInt(ByteBuffer buffer, int value) {
        buffer.putInt((Integer.reverseBytes(value)));
    }
}
