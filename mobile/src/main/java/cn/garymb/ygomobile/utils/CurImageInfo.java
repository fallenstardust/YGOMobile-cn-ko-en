package cn.garymb.ygomobile.utils;

/**
 * 一次“从相册选图”的待处理上下文：选定后要写到哪里、裁到多大、回填哪个预览位（kind 记在
 * {@code SettingFragmentBase#mPendingPurpose}）。输出格式由 {@code mOutFile} 的后缀决定，
 * 所以不再保留旧的 mJpeg/mCurTitle（那是 ImageSelector 库裁剪链路的入参）。
 */
public class CurImageInfo {
    public String mOutFile;
    public int width;
    public int height;

    public CurImageInfo() {

    }
}
