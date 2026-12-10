package cn.garymb.ygomobile.utils;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Message;
import android.util.Log;
import android.view.Gravity;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Toast 的统一出口，专治 Android 7.0/7.1 的 {@code WindowManager$BadTokenException} 闪退。
 *
 * <p>系统 bug 的成因：7.0/7.1 里 {@code Toast#show()} 只是把请求交给 NotificationManagerService，
 * 由服务端取一个窗口 token 回投给应用的 {@code Toast$TN.mHandler}；真正加窗的
 * {@code Toast$TN#handleShow → WindowManager#addView} 是在主线程<u>稍后</u>处理这条 SHOW 消息时才跑的。
 * 只要这段时间里那个 token 失效（对应 Activity 已销毁/结束，或主线程被卡组刷新一类重活压住几秒），
 * {@code addView} 就抛 {@code BadTokenException}。栈顶只有框架帧：
 * <pre>
 *   android.widget.Toast$TN.handleShow(Toast.java:459)
 *   android.widget.Toast$TN$2.handleMessage(Toast.java:342)
 *   android.os.Looper.loop(Looper.java:154)
 * </pre>
 * 因此调用点上包 {@code try/catch(toast.show())} 抓不到——异常出在 Looper 派发的消息里，
 * 直接把进程带走。8.0 起系统自己在 {@code handleShow} 里 catch 了这条异常，故本类只给
 * 7.x–8.1 打补丁，做法与官方修法一致：把 {@code Toast$TN.mHandler} 的 {@code mCallback}
 * 换成一个吞掉异常的同款转发（{@code Handler.dispatchMessage} 优先走 mCallback）。
 *
 * <p>用法：所有 Toast 一律经本类显示，不要再直接调用 {@code Toast.makeText(...).show()}——
 * {@link #show(Context, CharSequence, int)} / {@link #show(Context, int, int)} 用于普通文本提示，
 * {@link #show(Toast)} 用于已自行配置过（gravity / 自定义 view / 复用实例）的 Toast。
 */
public final class SafeToast {

    private static final String TAG = "SafeToast";

    /**
     * 需要挂钩的版本区间：7.0 起系统给 Toast 加了窗口 token 校验并在 8.0 里补上了 catch。
     * 上限放到 8.1：同一套 TN/mHandler 字段在那里仍可反射，且能顺手把官方只 catch
     * {@code BadTokenException} 没盖到的其他异常（如 removeView 的 IllegalArgumentException）一并守住；
     * 9.0+ 隐藏字段访问受限，不再尝试（避免无意义的反射告警）。
     */
    private static final boolean NEED_HANDLER_HOOK =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                    && Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1;

    /**
     * 反射缓存：Toast 里那个声明类型为 {@code android.widget.Toast$TN} 的字段（即 mTN）。
     * 字段一律按声明类型挑而不是按名字面量取，缘由见 {@link #hookToastHandler(Toast)}。
     */
    private static Field sFieldTN;
    /** {@code Toast$TN} 里声明类型为 {@link Handler} 的字段（通常只有 mHandler 一个） */
    private static Field[] sFieldTNHandlers;
    /** {@link Handler} 里声明类型为 {@link Handler.Callback} 的字段（mCallback） */
    private static Field sFieldHandlerCallback;
    /** 框架私有内部类 {@code android.widget.Toast$TN} 的全限定名 */
    private static final String TN_CLASS_NAME = "android.widget.Toast$TN";
    /** 反射失败一次（个别 ROM 改过字段名或限制反射）就不再反复尝试，降级为只 catch 同步异常 */
    private static boolean sHookAvailable = NEED_HANDLER_HOOK;

    private SafeToast() {
    }

    /** 文本提示（短） */
    public static void show(Context context, CharSequence text) {
        show(context, text, Toast.LENGTH_SHORT);
    }

    /** 文本提示 */
    public static void show(Context context, CharSequence text, int duration) {
        if (context == null) {
            Log.w(TAG, "show(): context 为空，放弃提示 " + text);
            return;
        }
        // 构一个 Toast 也可能报错（非主线程 Looper 未 prepare、资源 id 失效等），一并守住：
        // “只丢一次提示”的代价远小于把整个软件带崩
        try {
            show(Toast.makeText(context, text, duration));
        } catch (Throwable t) {
            Log.w(TAG, "toast 构造失败，忽略本次提示", t);
        }
    }

    /** 资源文案提示 */
    public static void show(Context context, int resId, int duration) {
        if (context == null) {
            Log.w(TAG, "show(): context 为空，放弃提示资源 id=" + resId);
            return;
        }
        try {
            show(Toast.makeText(context, resId, duration));
        } catch (Throwable t) {
            Log.w(TAG, "toast 构造失败，忽略资源提示 " + resId, t);
        }
    }

    /**
     * 屏幕中部文本提示（{@link Gravity#CENTER}）：专供决斗界面未就绪/残局等场景的知会类
     * 文本回退通道（见 {@code YesOrNoDialog.showMessageDialog} 与
     * {@code GameFieldControllerBase.showHint}）。默认的底部 Toast 会落在聊天行与输入法一带，
     * 既不醒目也会挡住正在进行的输入，故改居中显示（用户规格）。
     */
    public static void showCenter(Context context, CharSequence text, int duration) {
        if (context == null) {
            Log.w(TAG, "showCenter(): context 为空，放弃提示 " + text);
            return;
        }
        try {
            Toast toast = Toast.makeText(context, text, duration);
            toast.setGravity(Gravity.CENTER, 0, 0);
            show(toast);
        } catch (Throwable t) {
            Log.w(TAG, "居中 toast 构造失败，忽略本次提示", t);
        }
    }

    /**
     * 显示一个已配置好的 Toast：先给 7.x–8.1 的实例挂上吞异常的回调，
     * 再把 {@code show()} 自身（跨进程投递那一段）也罩住，任何一环失败都只是丢一次提示。
     */
    public static void show(Toast toast) {
        if (toast == null) return;
        hookToastHandler(toast);
        try {
            toast.show();
        } catch (Throwable t) {
            Log.w(TAG, "toast 投递失败，忽略本次提示", t);
        }
    }

    /**
     * 把 {@code Toast$TN} 里 Handler 的 {@code mCallback} 换成 {@link CallbackProxy}。原回调可能
     * 本身就是 null（7.1 的 TN 用的是覆写 {@code handleMessage} 的匿名 Handler），此时由代理去调
     * 那个 {@code handleMessage}，保证提示照常显示、只有加窗失败被吞掉。
     * <p>字段一律按<b>声明类型</b>从 {@code getDeclaredFields()} 里挑，不写
     * {@code getDeclaredField("mTN")} 这类字段名字面量：
     * <ul>
     * <li>字面量会被 lint 的 {@code DiscouragedPrivateApi}（PrivateApiDetector）解析成框架私有成员，
     * 判为「targeting API 29 及以上反射它会抛异常」（本工程 targetSdk 29，故必报），也会被 IDE
     * 注入成字段引用而报 {@code Cannot resolve field 'mTN'}（SDK 桩里该字段是 private，注入引用
     * 无法解析）——两条告警都只针对字面量本身，不是编译错误；</li>
     * <li>该判定在本处本就不成立：隐藏字段限制是 Android 9（API 28）才引入的，而
     * {@link #NEED_HANDLER_HOOK} 只在 7.0–8.1（SDK_INT 24–27）为真，28+ 的设备在
     * {@link #sHookAvailable} 闸门处就返回，永远走不到反射；按类型取还顺带对个别 ROM 改名免疫。</li>
     * </ul>
     * 真挑不到字段也只是置 {@link #sHookAvailable} 为假，降级为只 catch 同步异常，不影响提示本身。
     */
    private static void hookToastHandler(Toast toast) {
        if (!sHookAvailable) return;
        try {
            if (sFieldTN == null) {
                sFieldTN = findFieldByTypeName(Toast.class, TN_CLASS_NAME);
                sFieldTNHandlers = sFieldTN == null ? null
                        : findFieldsByType(sFieldTN.getType(), Handler.class);
                sFieldHandlerCallback = findFieldByType(Handler.class, Handler.Callback.class);
                if (sFieldTN == null || sFieldTNHandlers == null || sFieldTNHandlers.length == 0
                        || sFieldHandlerCallback == null) {
                    sHookAvailable = false;
                    Log.w(TAG, "未能定位 Toast$TN / Handler / Callback 字段，降级为仅捕获同步异常");
                    return;
                }
            }
            Object tn = sFieldTN.get(toast);
            if (tn == null) return;
            // TN 里若有多个 Handler 字段，逐个挂钩：错选一个就会把代理挂在不管派发 SHOW 消息的
            // Handler 上，那才是真失效（挂钩幂等，多挂无害）
            for (Field handlerField : sFieldTNHandlers) {
                Object value = handlerField.get(tn);
                if (!(value instanceof Handler)) continue;
                Handler handler = (Handler) value;
                Handler.Callback origin = (Handler.Callback) sFieldHandlerCallback.get(handler);
                // 复用同一个 Toast 实例反复 show 时不叠加代理
                if (origin instanceof CallbackProxy) continue;
                sFieldHandlerCallback.set(handler, new CallbackProxy(handler, origin));
            }
        } catch (Throwable t) {
            sHookAvailable = false;
            Log.w(TAG, "挂钩 Toast$TN 的 Handler 失败，降级为仅捕获同步异常", t);
        }
    }

    /** 按声明类型取第一个字段（已 setAccessible）；没有则返回 null */
    private static Field findFieldByType(Class<?> owner, Class<?> type) {
        Field[] fields = findFieldsByType(owner, type);
        return fields.length == 0 ? null : fields[0];
    }

    /** 按声明类型取全部字段（含其子类/实现，已 setAccessible） */
    private static Field[] findFieldsByType(Class<?> owner, Class<?> type) {
        List<Field> matched = new ArrayList<>(2);
        for (Field field : owner.getDeclaredFields()) {
            // 用 isAssignableFrom 而非 ==：个别 ROM 会把 mHandler 声明成 Handler 的子类
            if (type.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                matched.add(field);
            }
        }
        return matched.toArray(new Field[matched.size()]);
    }

    /**
     * 按声明类型的<b>全限定名</b>取字段：{@code Toast$TN} 是框架私有内部类，代码里拿不到它的
     * Class 常量，只能比名字；Toast 中该类型的字段唯一（即 mTN）。
     */
    private static Field findFieldByTypeName(Class<?> owner, String typeName) {
        for (Field field : owner.getDeclaredFields()) {
            if (field.getType().getName().equals(typeName)) {
                field.setAccessible(true);
                return field;
            }
        }
        return null;
    }

    /** 转发原消息处理并吞掉框架 Toast 加窗失败的代理（等价于 8.0 里官方加的那层 try-catch） */
    private static final class CallbackProxy implements Handler.Callback {
        private final Handler mHandler;
        private final Handler.Callback mOrigin;

        CallbackProxy(Handler handler, Handler.Callback origin) {
            mHandler = handler;
            mOrigin = origin;
        }

        @Override
        public boolean handleMessage(Message msg) {
            try {
                if (mOrigin != null) {
                    mOrigin.handleMessage(msg);
                } else {
                    //直接调 handleMessage 而不是 dispatchMessage，避免又绕回本代理
                    mHandler.handleMessage(msg);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Toast 显示失败（多为窗口 token 已失效），丢弃本次提示: " + t);
            }
            return true;
        }
    }
}
