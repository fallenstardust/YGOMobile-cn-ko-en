package cn.garymb.ygomobile.ui.activities;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;

import java.io.File;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.YGOUtil;

public class ShareFileActivity extends Activity {
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        //TODO setContentView
        doIntent(getIntent());
        hideBottomUIMenu();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
    }

    private void doIntent(Intent intent) {
        String ext = intent.getStringExtra(IrrlichtBridge.EXTRA_SHARE_TYPE);
        // 优先多文件列表（回放多选批量分享）；缺失时回退到单文件 extras
        java.util.ArrayList<String> titles = intent.getStringArrayListExtra(IrrlichtBridge.EXTRA_SHARE_FILE_LIST);
        if (titles == null || titles.isEmpty()) {
            titles = new java.util.ArrayList<>();
            String single = intent.getStringExtra(IrrlichtBridge.EXTRA_SHARE_FILE);
            if (single != null && !single.isEmpty()) titles.add(single);
        }
        String dir = null;
        String mime = "*/*";
        if ("yrp".equals(ext)) {
            dir = AppsSettings.get().getReplayDir();
        } else if ("lua".equals(ext)) {
            dir = AppsSettings.get().getSingleDir();
        } else if ("ydk".equals(ext)) {
            dir = AppsSettings.get().getDeckDir();
        } else if ("jpg".equals(ext)) {
            dir = AppsSettings.get().getCardImagePath();
            mime = "image/jpeg";
        }
        if (dir == null || titles.isEmpty()) {
            finish();
            return;
        }
        try {
            if (titles.size() == 1) {
                File shareFile = new File(dir, titles.get(0));
                Intent shareIntent = new Intent(Intent.ACTION_SEND);
                shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                shareIntent.setType(mime);
                shareIntent.putExtra(Intent.EXTRA_STREAM, FileUtils.toUri(this, shareFile));
                startActivity(Intent.createChooser(shareIntent, getString(R.string.send)));
            } else {
                java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<>();
                for (String name : titles) {
                    uris.add(FileUtils.toUri(this, new File(dir, name)));
                }
                Intent shareIntent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                shareIntent.setType(mime);
                shareIntent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                startActivity(Intent.createChooser(shareIntent, getString(R.string.send)));
            }
        } catch (Exception e) {
            YGOUtil.show(getString(R.string.sending_failed) + e, Toast.LENGTH_LONG);
        }
        finish();
    }

    protected void hideBottomUIMenu() {
        //隐藏虚拟按键，并且全屏
        if (Build.VERSION.SDK_INT > 11 && Build.VERSION.SDK_INT < 19) { // lower api
            View v = this.getWindow().getDecorView();
            v.setSystemUiVisibility(View.GONE);
        } else if (Build.VERSION.SDK_INT >= 19) {
            //for new api versions.
            View decorView = getWindow().getDecorView();
            int uiOptions = View.SYSTEM_UI_FLAG_FULLSCREEN;
//            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
//                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN;
            decorView.setSystemUiVisibility(uiOptions);
        }
    }
}
