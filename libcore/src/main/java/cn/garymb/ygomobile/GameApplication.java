package cn.garymb.ygomobile;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioManager;
import android.media.SoundPool;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import cn.garymb.ygomobile.core.IrrlichtBridge;


public abstract class GameApplication extends Application implements IrrlichtBridge.IrrlichtApplication {

    private static GameApplication sGameApplication;

    @Override
    public void onCreate() {
        super.onCreate();
//        Reflection.unseal(this);
        Log.i("webCrwaler", "application");
    }

    public static GameApplication get() {
        return sGameApplication;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        sGameApplication = this;
    }

    @Override
    public void onTerminate() {
        super.onTerminate();
    }

    public int getGameWidth(){
        return 1024;
    }

    public int getGameHeight(){
        return 640;
    }

    public abstract boolean isKeepScale();

    public abstract NativeInitOptions getNativeInitOptions();

    public abstract float getSmallerSize();

    public abstract boolean isLockSreenOrientation();

    /**
     * 游戏竖屏锁定（与横屏锁定互斥，由设置界面保证两者不会同时开启）。
     * <p>
     * 只供新游戏 UI（YGOProActivity 一侧）使用；本库的 {@link YGOMobileActivity} 是旧 UI，
     * 只有横屏排版，不会据此覆写方向（保留本方法只为宿主实现的 API 完整）。
     */
    public abstract boolean isLockPortraitOrientation();

    public abstract boolean isSensorRefresh();

    /**
     * @deprecated
     */
    public boolean canNdkCash() {
        return true;
    }

    public void attachGame(Activity activity) {

    }

    /***
     * 隐藏底部导航栏
     */
    public abstract boolean isImmerSiveMode();

}
