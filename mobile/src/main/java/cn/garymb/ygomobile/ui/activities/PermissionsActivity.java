package cn.garymb.ygomobile.ui.activities;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.LogUtil;

/**
 * 权限获取页面
 * <p/>
 * Created by wangchenlong on 16/1/26.
 */
public class PermissionsActivity extends AppCompatActivity {

    public static final int PERMISSIONS_GRANTED = 0; // 权限授权
    public static final int PERMISSIONS_DENIED = 1; // 权限拒绝

    private static final int PERMISSION_REQUEST_CODE = 0; // 系统权限管理页面的参数
    private static final String EXTRA_PERMISSIONS =
            "me.chunyu.clwang.permission.extra_permission"; // 权限参数
    private static final String PACKAGE_URL_SCHEME = "package:"; // 方案

    private PermissionsChecker mChecker; // 权限检测器
    private boolean isRequireCheck; // 是否需要系统权限检测

    // 启动当前权限页面的公开接口
    /**
     * 启动权限请求页面并等待结果
     *
     * @param activity 当前Activity上下文
     * @param requestCode 请求码，用于在onActivityResult中识别返回结果
     * @param permissions 需要检查的权限数组
     * @return 如果需要请求权限则返回true，否则返回false
     */
    public static boolean startActivityForResult(Activity activity, int requestCode, String... permissions) {
        // 检查权限参数是否有效
        if (permissions == null || permissions.length == 0) return false;

        // 获取权限检查器实例
        PermissionsChecker checker = PermissionsChecker.getPermissionsChecker(activity);

        // 检查是否缺少指定权限
        if (checker.lacksPermissions(permissions)) {
            // 创建权限请求Intent
            Intent intent = new Intent(activity, PermissionsActivity.class);
            intent.putExtra(EXTRA_PERMISSIONS, permissions);
            ActivityCompat.startActivityForResult(activity, intent, requestCode, null);
            return true;
        }
        return false;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent() == null || !getIntent().hasExtra(EXTRA_PERMISSIONS)) {
            allPermissionsGranted();
        } else {
            mChecker = PermissionsChecker.getPermissionsChecker(this);
            DialogPlus dialog = new DialogPlus(this);
            dialog.setTitle(R.string.tip);
            dialog.setMessage(R.string.explain_permission);
            dialog.setLeftButtonText(R.string.OK);
            dialog.setLeftButtonListener((dlg, i) -> {
                isRequireCheck = true;
                doPermission();
                //jumpToRequestInstallPackage();
                dialog.dismiss();
            });
            dialog.show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        doPermission();
    }

    private void doPermission() {
        String[] permissions = getPermissions();
        if (isRequireCheck) {
            if (mChecker.lacksPermissions(permissions)) {
                requestPermissions(permissions); // 请求权限
            } else {
                allPermissionsGranted(); // 全部权限都已获取

            }
        } else {
            isRequireCheck = true;
        }
    }

    // 返回传递的权限参数
    private String[] getPermissions() {
        return getIntent().getStringArrayExtra(EXTRA_PERMISSIONS);
    }

    // 请求权限兼容低版本
    private void requestPermissions(String... permissions) {
        ActivityCompat.requestPermissions(this, permissions, PERMISSION_REQUEST_CODE);
    }

    // 全部权限均已获取
    private void allPermissionsGranted() {
        setResult(PERMISSIONS_GRANTED);
        finish();
    }

    /**
     * 用户权限处理,
     * 如果全部获取, 则直接过.
     * 如果权限缺失, 则提示Dialog.
     *
     * @param requestCode  请求码
     * @param permissions  权限
     * @param grantResults 结果
     */
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE && hasAnyPermissionGranted(grantResults)) {
            isRequireCheck = true;
            allPermissionsGranted();
        } else {
            isRequireCheck = false;
            showMissingPermissionDialog(getNoPermission(permissions, grantResults));
        }
    }

    //获取未同意的权限
    private List<String> getNoPermission(String[] permissions, int[] grantResults) {
        List<String> permissionList = new ArrayList<>();
        for (int i = 0; i < grantResults.length; i++) {
            int grantResult = grantResults[i];
            if (grantResult == PackageManager.PERMISSION_DENIED) {
                permissionList.add(permissions[i]);
            }
        }
        return permissionList;
    }

    /**
     * 至少授得一项就算授权流程走通了（全被拒才算失败）。
     *
     * <p>不要求“全部到手”：表里有项可能在当前系统上根本申请不到（如 Android 13 起
     * {@code WRITE_EXTERNAL_STORAGE} 不弹框直接回未授予），要求全部到手会把整个功能锁死在
     * “缺少权限”提示上。调用方自己按实际拿到多少能力降级（见 {@code SharedStoragePaths}）。
     */
    private boolean hasAnyPermissionGranted(@NonNull int[] grantResults) {
        for (int grantResult : grantResults) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        }
        return false;
    }

    /**
     * 显示缺权限提示：文案用七语言都有的 {@code string_help_text}，不把 {@code android.permission.*}
     * 原名拼给用户看（看不懂）；被拒的具体哪几项写进日志供排查。
     *
     * <p>左按钮只代表“这次操作不做了”：回 {@code PERMISSIONS_DENIED} 后由调用方放弃动作，
     * 不关调用方的页面、更不退出应用——按需申请的权限缺失只影响这一个功能。
     */
    private void showMissingPermissionDialog(List<String> permissionList) {
        DialogPlus builder = new DialogPlus(PermissionsActivity.this);
        builder.setTitle(R.string.tip);
        builder.setMessage(R.string.string_help_text);
        LogUtil.i("PermissionsActivity", "未获得授权：" + permissionList);
        builder.setLeftButtonText(R.string.OK);
        builder.setLeftButtonListener((dialog, which) -> {
            setResult(PERMISSIONS_DENIED);
            finish();
        });
        builder.setRightButtonText(R.string.settings);
        builder.setRightButtonListener((dialog, which) -> startAppSettings());
        builder.show();
    }

    // 启动应用的设置
    private void startAppSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse(PACKAGE_URL_SCHEME + getPackageName()));
        startActivity(intent);
    }

    public void jumpToRequestInstallPackage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !this.getPackageManager().canRequestPackageInstalls()) {
            getApplicationContext().startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + this.getPackageName())).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }
}

/**
 * 检查权限的工具类
 * <p/>
 * Created by wangchenlong on 16/1/26.
 */
class PermissionsChecker {
    private final Context mContext;
    private static PermissionsChecker sPermissionsChecker;

    public static PermissionsChecker getPermissionsChecker(Context context) {
        if (sPermissionsChecker == null) {
            synchronized (PermissionsChecker.class) {
                if (sPermissionsChecker == null) {
                    sPermissionsChecker = new PermissionsChecker(context);
                }
            }
        }
        return sPermissionsChecker;
    }

    private PermissionsChecker(Context context) {
        mContext = context.getApplicationContext();
    }

    // 判断权限集合
    public boolean lacksPermissions(String... permissions) {
        for (String permission : permissions) {
            if (lacksPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    // 判断是否缺少权限
    private boolean lacksPermission(String permission) {
        return ContextCompat.checkSelfPermission(mContext, permission) ==
                PackageManager.PERMISSION_DENIED;
    }
}