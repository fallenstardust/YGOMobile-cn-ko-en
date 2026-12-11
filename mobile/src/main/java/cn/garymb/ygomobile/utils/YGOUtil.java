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

    //==================== Toast 提示：统一入口只有 show ====================
    // 只保留“内容 + 可选位置 + 可选时长”这一族重载，刻意不提供 (int, int) 两参重载：
    // show(Gravity.TOP, R.string.xxx) 里的 R.string.xxx 是 int，一旦存在 (int, int) 重载，
    // 编译器会把 Gravity.TOP(=0x30) 静默绑成 resId、把字符串 id 绑成 duration，
    // getString(0x30) 直接抛 Resources$NotFoundException（卡组加卡处曾因此崩溃）。
    // 资源 id + 时长的写法请先在调用点 getString(...)，位置参数一律放在第一个。

    /** 资源文案，底部短提示；取不到文案（Context 未就绪/资源缺失）时跳过本次，不弹空气泡也不影响其它提示 */
    public static void show(int resId) {
        VUiKit.post(() -> {
            String message = str(resId);
            if (message == null || message.isEmpty()) {
                Log.w("YGOUtil", "show(): 字符串资源不可用，跳过本次提示 resId=0x" + Integer.toHexString(resId));
                return;
            }
            showNow(Gravity.BOTTOM, message, Toast.LENGTH_SHORT);
        });
    }

    /** 文本，底部短提示 */
    public static void show(String message) {
        VUiKit.post(() -> showNow(Gravity.BOTTOM, message, Toast.LENGTH_SHORT));
    }

    /** 文本，指定位置，短提示 */
    public static void show(int gravity, String message) {
        VUiKit.post(() -> showNow(gravity, message, Toast.LENGTH_SHORT));
    }

    /** 文本，指定时长，底部 */
    public static void show(String message, int duration) {
        VUiKit.post(() -> showNow(Gravity.BOTTOM, message, duration));
    }

    /** 文本，指定位置与时长 */
    public static void show(int gravity, String message, int duration) {
        VUiKit.post(() -> showNow(gravity, message, duration));
    }

    /**
     * 真正上屏：所有 show 都投递到主线程后经 SafeToast。
     * 非主线程直接 Toast.makeText 会因 Looper 未 prepare 抛异常；SafeToast 再兜安卓 7.x
     * SHOW 消息里窗口 token 失效的 BadTokenException（调用点 catch 不到的那种）。
     */
    private static void showNow(int gravity, String message, int duration) {
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "show(): App 未初始化，message=" + message);
            return;
        }
        try {
            if (mToast == null) {
                mToast = Toast.makeText(context, message, duration);
            } else {
                mToast.setText(message);
                mToast.setDuration(duration);
            }
            mToast.setGravity(gravity, 0, 0);
            SafeToast.show(mToast);
        } catch (Throwable t) {
            // 构造/上屏失败都只丢一次提示，不能把进程带走
            Log.w("YGOUtil", "show(): toast 显示失败，忽略本次提示", t);
        }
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
        // 取不到时保持旧契约返回空串（调用方大多是拼接/展示，不需要区分 null），具体原因由 str() 记日志
        String value = str(stringId);
        return value != null ? value : "";
    }

    /**
     * 字符串资源的安全取用口：Context 未 attach 或资源 id 非法/缺失时返回 null，绝不向上抛异常。
     * 支持格式化参数供类内复用；不对外提供 show(int, Object...) —— 变参会把
     * show(R.string.x, Toast.LENGTH_LONG) 这种误写静默吞掉，正是之前 Gravity 被当 resId 的同类陷阱。
     */
    private static String str(int resId, Object... args) {
        Context context = appCtx();
        if (context == null) {
            Log.w("YGOUtil", "str(): App 未初始化，resId=0x" + Integer.toHexString(resId));
            return null;
        }
        try {
            return args.length == 0 ? context.getString(resId) : context.getString(resId, args);
        } catch (Resources.NotFoundException e) {
            Log.e("YGOUtil", "str(): 找不到字符串资源，resId=0x" + Integer.toHexString(resId), e);
        } catch (Throwable t) {
            // 个别 ROM 资源表异常等极端情况：只丢本次文案，不影响提示流程
            Log.e("YGOUtil", "str(): 取字符串资源失败，resId=0x" + Integer.toHexString(resId), t);
        }
        return null;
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



