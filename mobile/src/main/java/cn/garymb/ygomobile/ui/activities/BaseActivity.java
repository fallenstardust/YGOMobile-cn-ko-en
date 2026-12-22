package cn.garymb.ygomobile.ui.activities;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.SharedStoragePaths;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.data.Card;


public class BaseActivity extends AppCompatActivity {
    protected final static int REQUEST_PERMISSIONS = 0x1000 + 1;
    public static int[] enImgs = new int[]{
            R.drawable.right_top_1,
            R.drawable.top_1,
            R.drawable.left_top_1,
            R.drawable.right_1,
            0,
            R.drawable.left_1,
            R.drawable.right_bottom_1,
            R.drawable.bottom_1,
            R.drawable.left_bottom_1
    };
    public static int[] disImgs = new int[]{
            R.drawable.right_top_0,
            R.drawable.top_0,
            R.drawable.left_top_0,
            R.drawable.right_0,
            0,
            R.drawable.left_0,
            R.drawable.right_bottom_0,
            R.drawable.bottom_0,
            R.drawable.left_bottom_0,
    };
    public static int[] ids = new int[]{
            R.id.iv_9,
            R.id.iv_8,
            R.id.iv_7,
            R.id.iv_6,
            0,
            R.id.iv_4,
            R.id.iv_3,
            R.id.iv_2,
            R.id.iv_1
    };
    private boolean mExitAnim = true;
    private boolean mEnterAnim = true;
    private Toast mToast;

    public static void showLinkArrows(Card cardInfo, View view) {
        String lk = Integer.toBinaryString(cardInfo.Defense);
        String Linekey = String.format("%09d", Integer.parseInt(lk));
        for (int i = 0; i < ids.length; i++) {
            String arrow = Linekey.substring(i, i + 1);
            if (i != 4) {
                if ("1".equals(arrow)) {
                    view.findViewById(ids[i]).setBackgroundResource(enImgs[i]);
                } else {
                    view.findViewById(ids[i]).setBackgroundResource(disImgs[i]);
                }
            }
        }
    }

    /**
     * 读写公共目录（{@code /storage/emulated/0/} 下非应用私有的位置）需要的运行时权限。
     *
     * <p>直接用实测结果判定：公共根目录此刻可写（legacy 存储设备）才值得申请存储权限；
     * 写不了的话申请也换不来访问（分区存储下只有系统设置里的“所有文件访问”可以），
     * 此时返回空数组让动作直接执行——{@code SharedStoragePaths} 会把落点自动降到应用私有目录，
     * 而不是把用户锁在“缺少权限”提示上。
     *
     * <p>选相册图片不在本表范围内：那条链路已改走系统图片选择器（见
     * {@code SettingFragmentBase#pickSystemImage}），不需要任何存储/媒体权限。
     */
    public static String[] sharedStoragePermissions(Context context) {
        if (!SharedStoragePaths.publicRootWritable()) {
            return new String[0];
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE};
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    protected void setupActionBar() {
        Toolbar toolbar = findViewById(R.id.toolbar);
        if (toolbar != null) {
            setSupportActionBar(toolbar);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
    }

    public Resources getResources() {
        Resources res = super.getResources();
        Configuration config = new Configuration();
        config.setToDefaults();
        res.updateConfiguration(config, res.getDisplayMetrics());
        return res;
    }

    public Activity getActivity() {
        return this;
    }

    public Context getContext() {
        return this;
    }

    protected <T extends View> T $(int id) {
        return findViewById(id);
    }

    public void setEnterAnimEnable(boolean disableEnterAnim) {
        this.mEnterAnim = disableEnterAnim;
    }

    public void setExitAnimEnable(boolean disableExitAnim) {
        this.mExitAnim = disableExitAnim;
    }

    protected int getActivityHeight() {
        Rect rect = new Rect();
        getWindow().getDecorView().getWindowVisibleDisplayFrame(rect);
        return rect.height();
    }

    public void enableBackHome() {
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
//            View view = $(R.id.btn_back);
//            if (view != null) {
//                view.setVisibility(View.VISIBLE);
//                view.setOnClickListener((v) -> {
//                    onBackHome();
//                });
//            }
            actionBar.setDisplayHomeAsUpEnabled(true);
        }
    }

    protected void onBackHome() {
        finish();
    }

    protected int getStatusBarHeight() {
        Rect rect = new Rect();
        getWindow().getDecorView().getWindowVisibleDisplayFrame(rect);
        return rect.top;
    }

    public void setActionBarTitle(String title) {
        if (TextUtils.isEmpty(title)) {
            return;
        }
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setTitle(title);
        }
    }

    public void setActionBarSubTitle(String title) {
        if (TextUtils.isEmpty(title)) {
            return;
        }
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setSubtitle(title);
        }
    }

    @Override
    public void startActivity(Intent intent) {
        super.startActivity(intent);
        if (mEnterAnim) {
            setAnim();
        }
    }

    @Override
    public void startActivityForResult(Intent intent, int requestCode) {
        super.startActivityForResult(intent, requestCode);
        if (mEnterAnim) {
            setAnim();
        }
    }

    @Override
    public void finish() {
        super.finish();
        if (mExitAnim) {
            overridePendingTransition(R.anim.slide_left_in, R.anim.slide_right_out);
        }
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(api = Build.VERSION_CODES.JELLY_BEAN)
    @Override
    public void startActivityForResult(Intent intent, int requestCode, @Nullable Bundle options) {
        super.startActivityForResult(intent, requestCode, options);
        if (mEnterAnim) {
            setAnim();
        }
    }

    private void setAnim() {
        overridePendingTransition(R.anim.slide_right_in, R.anim.slide_left_out);
    }

    public void setActionBarTitle(int rid) {
        setActionBarTitle(getString(rid));
    }

    /** 授权后待执行的动作（权限申请是独立 Activity，结果经 onActivityResult → onPermission 回来） */
    private Runnable pendingPermissionAction;

    /**
     * 按需申请权限并在授权后执行动作：只在真正需要读写公共外部目录时调用（如备份/还原卡组、
     * 选文件/选目录）。权限已满足或无需申请则立即执行；缺失则先跳权限申请页，授权通过后由
     * {@link #onPermission(boolean)} 补执行，不再在页面初始化阶段提前申请。
     *
     * <p>权限表由调用方传：{@link #sharedStoragePermissions(android.content.Context)}；
     * 传空数组表示“这个动作不需要运行时权限”（不弹权限页、直接执行）。相册选图已改走系统
     * 选择器，不在本机制里。
     *
     * @return 是否已受理（已执行或已挂起等待授权）
     */
    public boolean runWithPermissions(Runnable action, String[] permissions) {
        if (action == null) {
            return false;
        }
        if (!startPermissionsActivity(permissions)) {
            // 权限已满足（或系统低于 M、本版本无需申请）：直接执行
            action.run();
            return true;
        }
        pendingPermissionAction = action;
        return true;
    }

    /**
     * 只弹一次系统授权框、不拦后续动作：适用于“缺了也能继续、只是体验降级”的权限（目前只有通知）。
     *
     * <p>不走 {@link PermissionsActivity}：那条链路自带“缺权限 → 去设置/退出”的重流程与
     * {@link #onPermission(boolean)} 回调，用在通知这种可选权限上会把可选变成必选。
     * 非 Activity 上下文（服务、application）弹不了权限框，直接返回；调用方自己保证别反复调。
     */
    public static void requestPermissionsOnly(Context context, String[] permissions) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        if (!(context instanceof Activity) || permissions == null || permissions.length == 0) {
            return;
        }
        Activity activity = (Activity) context;
        if (activity.isFinishing()) {
            return;
        }
        if (!PermissionsChecker.getPermissionsChecker(context).lacksPermissions(permissions)) {
            return;
        }
        ActivityCompat.requestPermissions(activity, permissions, REQUEST_PERMISSIONS);
    }

    /**
     * 权限申请
     *
     * @param permissions 要申请的权限列表
     * @return 是否满足权限申请条件
     */
    public boolean startPermissionsActivity(String[] permissions) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M)
            return false;
        if (permissions == null || permissions.length == 0)
            return false;
        return PermissionsActivity.startActivityForResult(this, REQUEST_PERMISSIONS, permissions);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackHome();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 被拒与授权都只回调 onPermission：按需申请不再关页面、不退出应用（见该方法）
        if (requestCode == REQUEST_PERMISSIONS) {
            switch (resultCode) {
                case PermissionsActivity.PERMISSIONS_DENIED:
                    onPermission(false);
                    break;
                case PermissionsActivity.PERMISSIONS_GRANTED:
                    onPermission(true);
                    break;
            }
        }
    }

    /**
     * 权限申请回调
     *
     * @param isOk 权限申请是否成功
     */
    protected void onPermission(boolean isOk) {
        Runnable pending = pendingPermissionAction;
        pendingPermissionAction = null;
        if (isOk) {
            // 按需申请成功：补执行发起申请时挂起的动作（卡组备份/还原、选文件/选目录）
            if (pending != null) {
                pending.run();
            }
        } else {
            // 按需申请被拒：只放弃本次动作，不关闭当前页面、不退出应用（用户稍后可在系统设置里补授权）
            YGOUtil.show(R.string.string_help_text);
        }
    }
}
