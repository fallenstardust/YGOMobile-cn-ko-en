package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.os.Build;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ourygo.lib.duelassistant.util.PermissionUtil;
import com.ourygo.lib.duelassistant.util.Util;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.YGOStarter;
import cn.garymb.ygomobile.bean.ServerInfo;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.ui.plus.VUiKit;

public class YGOUtil {
    private static Toast mToast;

    /** 取全局 Context：经 Object 承接再 instanceof 下转，既保住判空又避开 IDE 对 App→GameApplication(libcore)→Application 跨模块父类链的识别缺失（否则 Context xx = App.get() 报 Incompatible types） */
    private static Context appCtx() {
        Object app = App.get();
        return app instanceof Context ? (Context) app : null;
    }

    //提示
    public static void showTextToast(int resId) {
        showTextToast(s(resId));
    }

    public static void showTextToast(String message) {
        showTextToast(Gravity.BOTTOM, message, Toast.LENGTH_SHORT);
    }

    public static void showTextToast(int resId, int duration) {
        showTextToast(s(resId), duration);
    }

    public static void showTextToast(String message, int duration) {
        showTextToast(Gravity.BOTTOM, message, duration);
    }

    public static void showTextToast(int gravity, String message) {
        showTextToast(gravity, message, Toast.LENGTH_SHORT);
    }

    public static void showTextToast(int gravity, int resId, int duration) {
        showTextToast(gravity, s(resId), duration);
    }

    public static void showTextToast(int gravity, String message, int duration) {
        // Toast.makeText 的 Context 形参要求非空（App 未 attach 时 App.get() 为 null），统一经 appCtx() 判空后取值
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "showTextToast(): App 未初始化，message=" + message);
            return;
        }
        // 一律经 SafeToast 上屏：安卓 7.0/7.1 的 Toast 是在主线程 Looper 里处理 SHOW 消息时才加窗，
        // 那一刻窗口 token 已失效就会抛 BadTokenException 直接把进程带走（调用点 catch 不到）
        mToast = Toast.makeText(context, message, duration);
        mToast.setGravity(gravity, 0, 0);
        mToast.setText(message);
        SafeToast.show(mToast);
    }

    public static void show(int id, Object... args) {
        Context context = appCtx();
        final String str = args.length == 0 ? context.getString(id) : context.getString(id, args);
        VUiKit.post(() -> {
            if (mToast == null) {
                showTextToast(str);
            } else {
                mToast.setText(str);
            }
            // 上面取不到 Context 时 showTextToast 不会建出 Toast，此处不能再无条件解引用
            if (mToast != null) SafeToast.show(mToast);
        });
    }

    public static void show(String str) {
        VUiKit.post(() -> {
            if (mToast == null) {
                showTextToast(str);
            } else {
                mToast.setText(str);
            }
            // 同上：showTextToast 可能因 App 未初始化而未建出 Toast
            if (mToast != null) SafeToast.show(mToast);
        });
    }

    public static void show(String str, int gravity) {
        VUiKit.post(() -> {
            showTextToast(gravity, str, Toast.LENGTH_SHORT);
        });
    }

    public static int getScreenWidth() {
        return Resources.getSystem().getDisplayMetrics().widthPixels;
    }

    public static int getScreenHeiget() {
        return Resources.getSystem().getDisplayMetrics().heightPixels;
    }

    public static int c(int colorId) {
        // App 未 attach 时取不到 Context，直接传给 ContextCompat 会 NPE，统一经 appCtx() 判空
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "c(): App 未初始化，colorId=" + colorId);
            return 0;   // 颜色资源只能查应用 Resources（系统 Resources 无本应用资源 id），给透明色不崩
        }
        return ContextCompat.getColor(context, colorId);
    }

    public static String s(int stringId) {
        // App.get() 在 Application 尚未 attach（或实例不是 App）时为 null，经 appCtx() 统一判空
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "s(): App 未初始化，stringId=" + stringId);
            return "";
        }
        return context.getResources().getString(stringId);
    }

    /**
     * 根据卡密获取高清图下载地址
     *
     * @param code 卡密
     * @return 高清图url
     */
    public static String getCardImageDetailUrl(int code) {
        return Constants.URL_CARD_IMAGE_DOWNLOAD_LINK + code + Constants.IMAGE_URL_EX;
    }

    //关闭输入法
    public static void closeKeyboard(Activity activity) {
        InputMethodManager inputMethodManager = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethodManager == null)
            return;
        View view = activity.getCurrentFocus();
        if (view == null)
            return;
        inputMethodManager.hideSoftInputFromWindow(view.getWindowToken()
                , InputMethodManager.HIDE_NOT_ALWAYS);
    }


    //复制字符串到剪贴板
    public static void copyMessage(Context context, String message) {
        ClipboardManager cmb = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cmb == null)
            return;
        cmb.setPrimaryClip(ClipData.newPlainText(null, message));//复制命令
    }

    public static boolean isVisBottom(RecyclerView recyclerView) {
        LinearLayoutManager layoutManager = (LinearLayoutManager) recyclerView.getLayoutManager();
        //屏幕中最后一个可见子项的position
        int lastVisibleItemPosition = layoutManager.findLastCompletelyVisibleItemPosition();
        //当前屏幕所看到的子项个数
        int visibleItemCount = layoutManager.getChildCount();
        //当前RecyclerView的所有子项个数
        int totalItemCount = layoutManager.getItemCount();
        //RecyclerView的滑动状态
        int state = recyclerView.getScrollState();

        final int offset = recyclerView.computeVerticalScrollOffset();
        final int range = recyclerView.computeVerticalScrollRange() - recyclerView.computeVerticalScrollExtent();
        return visibleItemCount > 0 && lastVisibleItemPosition >= totalItemCount - 3 && state == RecyclerView.SCROLL_STATE_IDLE;
    }

    //判断是否有悬浮窗权限
    public static boolean isServicePermission(Context context, boolean isIntentPermission) {
        if (!PermissionUtil.isServicePermission(context)) {
            if (isIntentPermission) {
                DialogPlus dialog = new DialogPlus(context);
                dialog.setTitle(R.string.tip);
                dialog.setMessage(R.string.SYSTEM_ALERT_WINDOW);
                dialog.setLeftButtonText(R.string.to_open);
                dialog.setRightButtonText(R.string.Cancel);
                dialog.setLeftButtonListener(new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialogInterface, int i) {
                        dialog.dismiss();
                        context.startActivity(Util.getServicePermissionIntent(context));
                    }
                });
                dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialogInterface) {
                        Log.e("YGOUtil", "当前版本" + Build.VERSION.SDK_INT);
                        Log.e("YGOUtil", "o的版本" + Build.VERSION_CODES.O);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !PermissionUtil.isNotificationListenerEnabled(context)) {
                            getNotificationPermissionDialog(context).show();
                        }
                    }
                });
                dialog.setRightButtonListener(new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialogInterface, int i) {
                        dialog.dismiss();
                    }
                });
                dialog.show();
            }
            return false;
        }
        return true;
    }

    public static DialogPlus getNotificationPermissionDialog(Context context) {

        DialogPlus dialog = new DialogPlus(context);
        dialog.setTitle(R.string.tip);
        dialog.setMessage(R.string.EXPAND_STATUS_BAR);
        dialog.setLeftButtonText(R.string.to_open);
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setLeftButtonListener(new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialogInterface, int i) {
                // 根据isOpened结果，判断是否需要提醒用户跳转AppInfo页面，去打开App通知权限
                context.startActivity(Util.getNotificationPermissionInitent(context));
                dialog.dismiss();
            }
        });

        dialog.setRightButtonListener(new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialogInterface, int i) {
                dialog.dismiss();
            }
        });
        return dialog;
    }

    /** 全局 Resources 取用口：App 未 attach（或实例不是 App）时 appCtx() 为 null，未初始化时退回系统 Resources（density/scaledDensity 与显示同源） */
    private static Resources res() {
        Context context = appCtx();
        return context != null ? context.getResources() : Resources.getSystem();
    }

    /**
     * dp转px
     */
    public static int dp2px(float dp) {
        if (dp == 0) {
            return 0;
        }
        float density = res().getDisplayMetrics().density;
        int px = Math.round(dp * density);// 4.9->5 4.4->4
        return px;
    }

    public static float px2dp(int px) {
        float density = res().getDisplayMetrics().density;
        float dp = px / density;
        return dp;
    }

    public static int px2sp(float pxValue) {
        float fontScale = res().getDisplayMetrics().scaledDensity;
        return (int) (pxValue / fontScale + 0.5f);
    }

    public static int px(int dimen) {
        // 尺寸资源必须查应用 Resources（系统 Resources 里没有本应用资源 id，硬查会抛 NotFoundException）
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "px(): App 未初始化，dimen=" + dimen);
            return 0;
        }
        return context.getResources().getDimensionPixelOffset(dimen);
    }

    public static int sp(int dimen) {
        return px2sp((float) px(dimen));
    }

    public static String message2Base64(String message) {
        return Base64.encodeToString(message.getBytes(), Base64.NO_WRAP);
    }

    //加入游戏
    public static void joinGame(Activity activity, ServerInfo serverInfo, String password) {
        YGOGameOptions options = null;
        if (serverInfo != null) {
            options = new YGOGameOptions();
            options.mServerAddr = serverInfo.getServerAddr();
            options.mUserName = serverInfo.getPlayerName();
            options.mPort = serverInfo.getPort();
            options.mRoomName = password;
        }
        YGOStarter.startGame(activity, options);
    }

    public static String getWatchDuelPassword(String password, int userId, int u16SecretStr) {
        byte[] bytes = new byte[6];
        bytes[1] = (byte) (3 << 4);
        int checksum = 0;
        for (int i = 1; i < bytes.length; i++) {
            checksum -= bytes[i];
        }
        bytes[0] = (byte) (checksum & 0xff);
        int secret = u16SecretStr % 65535 + 1;
        int i = 0;
        while (i < bytes.length) {
            int x = 0;
            x = x | (bytes[i] & 0xff);
            x = x | ((bytes[i + 1] & 0xff) << 8);
            x = x ^ secret;
            bytes[i] = (byte) (x & 0xff);
            bytes[i + 1] = (byte) ((x >> 8) & 0xff);
            i += 2;
        }
        String messageString = Base64.encodeToString(bytes, Base64.NO_WRAP);
        return messageString + password;
    }
}



