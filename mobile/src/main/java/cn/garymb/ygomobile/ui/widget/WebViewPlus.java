package cn.garymb.ygomobile.ui.widget;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.LocaleList;
import android.util.AttributeSet;
import android.webkit.JavascriptInterface;

import java.util.Locale;

import cn.garymb.ygomobile.ui.mycard.X5WebView;

public class WebViewPlus extends X5WebView {
    public WebViewPlus(Context context) {
        super(context);
    }

    public WebViewPlus(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /**
     * 注入内置页面（更新日志、隐私政策等）使用的 JavaScript 接口
     */
    public void addAppJavaScriptInterface() {
        addJavascriptInterface(new AppJavaScriptInterface(getContext()), "AppInterface");
    }

    /**
     * 提供版本号、当前系统语言等信息的 JavaScript 接口类
     */
    private static class AppJavaScriptInterface {
        private final Context mContext;

        AppJavaScriptInterface(Context context) {
            mContext = context;
        }

        @JavascriptInterface
        public String getVersionName() {
            try {
                PackageManager packageManager = mContext.getPackageManager();
                PackageInfo packageInfo = packageManager.getPackageInfo(mContext.getPackageName(), 0);
                return packageInfo.versionName;
            } catch (PackageManager.NameNotFoundException e) {
                return "Unknown";
            }
        }

        /**
         * 当前系统语言代号（zh/en/ja/ko/es/pt），
         * 合并后的多语言页面据此只显示对应语言的部分
         */
        @JavascriptInterface
        public String getLanguage() {
            LocaleList locales = mContext.getResources().getConfiguration().getLocales();
            Locale locale = locales.isEmpty() ? Locale.getDefault() : locales.get(0);
            return locale.getLanguage();
        }
    }
}
