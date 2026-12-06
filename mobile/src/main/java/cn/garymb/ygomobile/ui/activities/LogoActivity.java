package cn.garymb.ygomobile.ui.activities;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Toast;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.YGOStarter;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.home.HomeActivity;
import cn.garymb.ygomobile.ui.home.MainActivity;
import cn.garymb.ygomobile.utils.FullScreenUtils;
import cn.garymb.ygomobile.utils.YGOUtil;

public class LogoActivity extends Activity {
    Handler handler;
    Runnable runnable;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 从桌面图标冷启动（本页为任务根）：清掉「上次所在页签」记忆，首页回到默认 HomeFragment
        //（应用运行期间退出决斗界面返回/Activity 重建仍按记忆回显，见 HomeActivity）；
        // 非任务根说明是被别处拉起的残留实例，不动记忆
        if (isTaskRoot()) {
            HomeActivity.clearSavedTabIndex();
        }
        hideBottomUIMenu();
        setContentView(R.layout.activity_logo);
        if (AppsSettings.get().isOnlyGame()) {
            YGOStarter.startGame(this, null);
            finish();
            return;
        } else {
           // File file = new File(AppsSettings.get().getDeckDir(), "1.ydk");
           // Uri uri = FileUtils.toUri(this, file);
           // Log.w("kk-test", file.getAbsolutePath() + "->" + uri);
            handler = new Handler();
            runnable = new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(LogoActivity.this, MainActivity.class));
                    finish();
                }
            };
            handler.postDelayed(runnable, 1000);
            YGOUtil.showTextToast(LogoActivity.this.getString(R.string.logo_text), Toast.LENGTH_SHORT);
        }
        if (!isTaskRoot()) {
            finish();
        }

    }

    protected void hideBottomUIMenu() {
        // 隐藏虚拟按键与状态栏并全屏（标志组合、轻扫临时唤出等行为见 FullScreenUtils.applyImmersive）；
        // 本页与主界面共用同一入口，保证从 Logo 交接到 MainActivity 时沉浸式不断档
        FullScreenUtils.applyImmersive(this);
    }
}

