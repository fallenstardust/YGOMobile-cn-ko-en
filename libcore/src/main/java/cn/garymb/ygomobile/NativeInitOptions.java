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

    //int main(int argc, char*[] argv)
    public final List<String> mArgvList;

    public int mCardQuality;

    public boolean mIsFontAntiAliasEnabled;

    public boolean mIsPendulumScaleEnabled;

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
                ", mIsFontAntiAliasEnabled=" + mIsFontAntiAliasEnabled +
                ", mIsPendulumScaleEnabled=" + mIsPendulumScaleEnabled +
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
