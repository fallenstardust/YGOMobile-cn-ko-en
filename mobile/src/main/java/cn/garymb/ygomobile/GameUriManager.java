package cn.garymb.ygomobile;

import static cn.garymb.ygomobile.Constants.ACTION_OPEN_DECK;
import static cn.garymb.ygomobile.Constants.ACTION_OPEN_GAME;
import static cn.garymb.ygomobile.Constants.ACTION_SHARE_RESOURCE;
import static cn.garymb.ygomobile.Constants.CORE_EXPANSIONS;
import static cn.garymb.ygomobile.Constants.CORE_LIMIT_PATH;
import static cn.garymb.ygomobile.Constants.ARG_OPEN_DECK_PATH;
import static cn.garymb.ygomobile.Constants.CORE_REPLAY_PATH;
import static cn.garymb.ygomobile.Constants.CORE_SINGLE_PATH;
import static cn.garymb.ygomobile.Constants.REQUEST_SETTINGS_CODE;
import static cn.garymb.ygomobile.Constants.YDK_FILE_EX;
import static cn.garymb.ygomobile.Constants.YPK_FILE_EX;
import static cn.garymb.ygomobile.Constants.YRP_FILE_EX;
import static cn.garymb.ygomobile.utils.ServerUtil.loadServerInfoFromZipOrYpk;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import com.ourygo.lib.duelassistant.util.YGODAUtil;

import java.io.File;
import java.io.FileInputStream;
import java.util.Locale;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.bean.Deck;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.activities.ResourceShareActivity;
import cn.garymb.ygomobile.ui.home.AppSelfUpdateDialog;
import cn.garymb.ygomobile.ui.home.HomeActivity;
import cn.garymb.ygomobile.ui.home.MainActivity;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.StringManager;


public class GameUriManager {
    /** 短时窗内同一个 VIEW uri 只处理一次：onCreate 前后台生命周期/多重 onNewIntent 可能重发同一 uri，
     *  重复处理会复制同一录像并二次 startGame（singleTop 下变=二次 loadAndPlay，旧会话未收尾就重启引擎决斗） */
    private static Uri lastViewUri;
    private static long lastViewTime;

    private static boolean isDuplicateView(Uri uri) {
        long now = System.currentTimeMillis();
        if (uri != null && uri.equals(lastViewUri) && now - lastViewTime < 5000) {
            Log.w(Constants.TAG, "duplicate VIEW uri ignored: " + uri);
            return true;
        }
        lastViewUri = uri;
        lastViewTime = now;
        return false;
    }

    private final Activity activity;
    private LimitManager limitManager;
    private StringManager stringManager;

    public GameUriManager(Activity activity) {
        this.activity = activity;
        limitManager = new LimitManager();
        stringManager = new StringManager();
    }

    /**
     * 根据intent的getData()和getXXXExtra()执行逻辑，
     *
     * @param intent
     * @return false当传入的intent.getAction()不符合可处理的action时，不做处理，返回false
     */
    public boolean doIntent(Intent intent) {
        Log.i(Constants.TAG, "doIntent");
        if (ACTION_OPEN_DECK.equals(intent.getAction())) {
            if (intent.getData() != null) {
                doUri(intent.getData());
            } else {
                String name = intent.getStringExtra(Intent.EXTRA_TEXT);
                doOpenPath(name);
            }
        } else if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            if (intent.getData() != null) {
                if (isDuplicateView(intent.getData())) {
                    return true;    // 当作已处理，不再 finish
                }
                doUri(intent.getData());
            } else {
                activity.finish();
            }
        } else if (ACTION_OPEN_GAME.equals(intent.getAction())) {
            try {
                YGOGameOptions options = new YGOGameOptions();
                options.mServerAddr = intent.getStringExtra(Constants.QUERY_HOST);
                options.mUserName = intent.getStringExtra(Constants.QUERY_USER);
                options.mPort = intent.getIntExtra(Constants.QUERY_PORT, 0);
                options.mRoomName = intent.getStringExtra(Constants.QUERY_ROOM);
                YGOStarter.startGame(getActivity(), options);
            } catch (Exception e) {
                YGOUtil.show(activity.getString(R.string.start_game_error));
                activity.finish();
            }
        } else if (ACTION_SHARE_RESOURCE.equals(intent.getAction())) {
            // 启动ResourceShareActivity处理资源分享
            Intent shareIntent = new Intent(intent);
            shareIntent.setClass(getActivity(), ResourceShareActivity.class);
            getActivity().startActivity(shareIntent);
            activity.finish();
        } else {
            return false;
        }
        return true;
    }

    public Activity getActivity() {
        return activity;
    }


    private String getPathName(String path, boolean withOutEx) {
        Log.d(Constants.TAG, "path=" + path);
        if (path != null) {
            int index = path.lastIndexOf("/");
            if (index > 0) {
                String name = path.substring(index + 1);
                if (withOutEx) {
                    index = name.lastIndexOf(".");
                    if (index > 0) {
                        //1.ydk
                        name = name.substring(0, index);
                    }
                }
                return name;
            }
        }
        return "tmp_" + System.currentTimeMillis();
    }

    private File getDeckFile(File dir, String name) {
        File file = new File(dir, name);
        if (file.exists()) {
            for (int i = 2; i < 10; i++) {
                file = new File(dir, name + "(" + i + ").ydk");
                if (!file.exists()) {
                    return file;
                }
            }
            return new File(dir, "tmp_" + System.currentTimeMillis() + YDK_FILE_EX);
        } else {
            IOUtils.createFolder(dir);
            file = new File(dir, name + YDK_FILE_EX);
        }
        return file;
    }

    private boolean isDeckDir(File file) {
        if (!Constants.COPY_YDK_FILE) {
            return true;
        }
        String deck = new File(AppsSettings.get().getDeckDir()).getAbsolutePath();
        return TextUtils.equals(deck, file.getParentFile().getAbsolutePath());
    }

    /** 文件名是否带本应用可识别的资源扩展名（yrp/ydk/ypk/lua/conf/ymp） */
    private static boolean hasKnownExt(String name) {
        if (TextUtils.isEmpty(name)) {
            return false;
        }
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(YDK_FILE_EX) || n.endsWith(YPK_FILE_EX) || n.endsWith(YRP_FILE_EX)
                || n.endsWith(Constants.YMP_FILE_EX) || n.endsWith(".lua") || n.endsWith(".conf");
    }

    /** content:// 的 uri.getPath() 常不含真实文件名/扩展名（QQ、微信等分享时落到 temp 分支
     *  导致 yrp 不被识别），改从 MediaStore 查 DISPLAY_NAME */
    private String queryDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getActivity().getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    return cursor.getString(idx);
                }
            }
        } catch (Throwable e) {
            Log.w(Constants.TAG, "query DISPLAY_NAME " + uri, e);
        } finally {
            IOUtils.close(cursor);
        }
        return null;
    }

    private File toLocalFile(Uri uri) {
        String path = uri.getPath();
        File remoteFile = null;
        if ("file".equals(uri.getScheme())) {
            remoteFile = new File(uri.getPath());
            try {
                if (!remoteFile.canRead()) {
                    Log.w(Constants.TAG, "don't read file " + remoteFile.getAbsolutePath());
                    // 读不到且分区存储对本包生效：此时没有任何运行时权限能换来公共目录访问，
                    // 只能靠系统设置里的“所有文件访问”，未授予时把用户引导过去
                    if (canAskAllFilesAccess()) {
                        openAllFilesAccessSettings();
                    }
                    return null;
                }
            } catch (Throwable e) {
                Log.e(Constants.TAG, "don't read file " + remoteFile.getAbsolutePath(), e);
                return null;
            }
        }
        String name = getPathName(path, false);
        if ("content".equals(uri.getScheme()) && !hasKnownExt(name)) {
            String display = queryDisplayName(uri);
            if (hasKnownExt(display)) {
                Log.i(Constants.TAG, "content uri name resolved: " + name + " -> " + display);
                name = display;
            }
        }
        File local;
        if (name.toLowerCase(Locale.US).endsWith(YDK_FILE_EX)) {
            File dir = Constants.COPY_YDK_FILE ? new File(AppsSettings.get().getDeckDir()) : new File(getActivity().getApplicationInfo().dataDir, "cache");
            local = getDeckFile(dir, hasKnownExt(name) ? getPathName(name, true) : getPathName(path, true));
        } else if (name.toLowerCase(Locale.US).endsWith(YPK_FILE_EX)) {
            String[] words = name.trim().split("[()（） ]+");
            File[] ypkList = AppsSettings.get().getExpansionFiles();
            for (int i = 0; i < ypkList.length; i++) {
                if (ypkList[i].getName().contains(words[0])) {
                    FileUtils.delFile(AppsSettings.get().getExpansionsPath().getAbsolutePath() + "/" + ypkList[i].getName());
                }
            }
            local = new File(AppsSettings.get().getExpansionsPath(), name);
        } else if (name.toLowerCase(Locale.US).endsWith(YRP_FILE_EX)) {
            local = new File(AppsSettings.get().getResourcePath() + "/" + CORE_REPLAY_PATH, name);
        } else if (name.toLowerCase(Locale.US).endsWith(".lua")) {
            local = new File(AppsSettings.get().getResourcePath() + "/" + CORE_SINGLE_PATH, name);
        } else if (name.toLowerCase(Locale.US).endsWith(".conf")) {
            String rename = name.contains("lflist") ? CORE_LIMIT_PATH : name;
            local = new File(AppsSettings.get().getResourcePath() + "/" + CORE_EXPANSIONS, rename);
        } else {
            local = new File(AppsSettings.get().getResourcePath() + "/temp", name);
        }
        if (local.exists()) {
            Log.w(Constants.TAG, "Overwrite file " + local.getAbsolutePath());
        }
        if (remoteFile != null && TextUtils.equals(remoteFile.getAbsolutePath(), local.getAbsolutePath())) {
            //is same path
            Log.i(Constants.TAG, "is same file " + remoteFile.getAbsolutePath() + "==" + local.getAbsolutePath());
            return local;
        }
        //copy
        ParcelFileDescriptor pfd = null;
        FileInputStream input = null;
        try {
            IOUtils.createFolder(local.getParentFile());
            if (remoteFile != null) {
                FileUtils.copyFile(remoteFile, local);
            } else {
                pfd = getActivity().getContentResolver().openFileDescriptor(uri, "r");
                input = new FileInputStream(pfd.getFileDescriptor());
                FileUtils.copyFile(input, local);
            }
        } catch (Throwable e) {
            Log.w(Constants.TAG, "copy file " + path + "->" + local.getAbsolutePath(), e);
            return null;
        } finally {
            IOUtils.close(input);
            IOUtils.close(pfd);
        }
        return local;
    }

    /**
     * 是否该把用户引去“所有文件访问”：设备与包 targetSdk 都到 30（分区存储真生效）且尚未授予。
     * 旧写法把条件判反了（已授予才跳设置页），判据还写成 {@code > 28}，在本包早就是 29 的情况下
     * 就已成立，导致已授权的反而被赶去设置页、未授权的静默读失败。
     */
    private boolean canAskAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false;
        }
        if (getActivity().getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.R) {
            return false;
        }
        try {
            return !Environment.isExternalStorageManager();
        } catch (Throwable t) {
            Log.w(Constants.TAG, "query all-files access failed", t);
            return false;
        }
    }

    /** 跳系统“所有文件访问”设置页；部分 ROM 没有这一页，打不开就当普通读失败处理 */
    private void openAllFilesAccessSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            // 旧写法直写了 "package:$packageName"（脚本里的变量写法，Java 不会展开），系统拿不到包名
            intent.setData(Uri.parse("package:" + getActivity().getPackageName()));
            getActivity().startActivityForResult(intent, REQUEST_SETTINGS_CODE);
            Log.i(Constants.TAG, "外部文件读不到，已引导去开启所有文件访问");
        } catch (Exception e) {
            Log.w(Constants.TAG, "打不开所有文件访问设置", e);
        }
    }

    private void doUri(Uri uri) {
        Intent startSetting = new Intent(activity, MainActivity.class);
        if ("file".equals(uri.getScheme()) || "content".equals(uri.getScheme())) {
            //增量升级包：交给应用内更新导入，不往资源目录落
            if (isYmp(uri)) {
                AppSelfUpdateDialog.importPatch(activity, uri);
                return;
            }
            File file = toLocalFile(uri);
            if (file == null || !file.exists()) {
                YGOUtil.show("open file error", Toast.LENGTH_LONG);
                return;
            }
            boolean isYdk = file.getName().toLowerCase(Locale.US).endsWith(YDK_FILE_EX);
            boolean isYpk = file.getName().toLowerCase(Locale.US).endsWith(YPK_FILE_EX);
            boolean isYrp = file.getName().toLowerCase(Locale.US).endsWith(YRP_FILE_EX);
            boolean isLua = file.getName().toLowerCase(Locale.US).endsWith(".lua");
            boolean isConf = file.getName().toLowerCase(Locale.US).endsWith(".conf");
            Log.i(Constants.TAG, "open file:" + uri + "->" + file.getAbsolutePath());
            if (isYdk) {
                startSetting.putExtra(Intent.EXTRA_TEXT, file.getAbsolutePath());
                activity.startActivity(startSetting);
            } else if (isYpk) {
                if (!AppsSettings.get().isReadExpansions()) {
                    startSetting.putExtra("flag", 4);
                    activity.startActivity(startSetting);//todo ??再次打开MainActivity?
                    YGOUtil.show(activity.getString(R.string.start_game_error), Toast.LENGTH_LONG);
                } else {
                    DataManager.get().loadAsync(true);
                    YGOUtil.show(activity.getString(R.string.ypk_installed), Toast.LENGTH_LONG);
                    loadServerInfoFromZipOrYpk(getActivity(), file);
                  //ypk不与excard机制相干涉

                }
            } else if (isYrp) {
                // 新 UI 的决斗界面（主进程）正在游戏：不得从外部强行切去播录像，只提示并把对局
                // 界面带回前台（用户反馈：被拒后停在首页 HomeFragment，还要再手点一次「返回决斗」）；
                // 录像已导入 replay 目录，退出对局后可在录像列表里看
                if (YGOProActivityBase.isGameDuelBusy()) {
                    Log.w(Constants.TAG, "replay open ignored, duel in progress: " + file.getName());
                    YGOUtil.show(activity.getString(R.string.replay_blocked_in_duel), Toast.LENGTH_LONG);
                    YGOStarter.bringDuelToFront(activity);
                } else if (!YGOStarter.isGameRunning(getActivity())) {
                    // 经典界面对局页（:game 进程）未开：照常起播
                    YGOStarter.startGame(getActivity(), null, "-r", file.getName());
                    YGOUtil.show(activity.getString(R.string.file_installed), Toast.LENGTH_LONG);
                } else {
                    // 经典界面正在对局：同样不接管，只提示（那个界面不走新 UI 的带回前台，避免误重建）
                    Log.w(Constants.TAG, "classic game is running, replay open ignored");
                    YGOUtil.show(activity.getString(R.string.replay_blocked_in_duel), Toast.LENGTH_LONG);
                }
            } else if (isLua) {
                // 与上面的 .yrp 同一闸门（外部起残局不得抓走当前会话）：新 UI 正在对局或正在
                // 播录像时只提示并把对局界面带回前台——残局与录像共用同一条实况管线与同一个
                // GameField，不能并行（判据差异见 YGOProActivityBase.isDuelOrReplayBusy）
                if (YGOProActivityBase.isDuelOrReplayBusy()) {
                    Log.w(Constants.TAG, "single open ignored, session in progress: " + file.getName());
                    YGOUtil.show(activity.getString(R.string.single_blocked_in_duel), Toast.LENGTH_LONG);
                    YGOStarter.bringDuelToFront(activity);
                } else if (!YGOStarter.isGameRunning(getActivity())) {
                    YGOStarter.startGame(getActivity(), null, "-s", file.getName());
                    YGOUtil.show("load single lua file", Toast.LENGTH_LONG);
                } else {
                    // 经典界面正在对局：同样不接管，只提示（不走新 UI 的带回前台，避免误重建）
                    Log.w(Constants.TAG, "classic game is running, single open ignored");
                    YGOUtil.show(activity.getString(R.string.single_blocked_in_duel), Toast.LENGTH_LONG);
                }
            } else if (isConf) {
                DataManager.get().loadAsync(true);
                YGOUtil.show(activity.getString(R.string.file_installed), Toast.LENGTH_LONG);
            }
        } else {
            String host = uri.getHost();
//            if (!Constants.URI_HOST.equalsIgnoreCase(host)) {
//                return;
//            }
            if (Constants.URI_DECK.equals(host)) {
                String name = uri.getQueryParameter(ARG_OPEN_DECK_PATH);
                if (!TextUtils.isEmpty(name)) {
                    doOpenPath(name);
                } else {
                    YGODAUtil.deDeckListener(uri, (uri1, mainList, exList, sideList, isCompleteDeck, exception) -> {
                        if (!TextUtils.isEmpty(exception)) {
                            YGOUtil.show("卡组解析失败，原因为：" + exception);
                            return;
                        }
                        Deck deckInfo = new Deck(uri, mainList, exList, sideList);
                        File file = deckInfo.saveTemp(AppsSettings.get().getDeckDir());
                        if (!deckInfo.isCompleteDeck()) {
                            YGOUtil.show(activity.getString(R.string.tip_deckInfo_isNot_completeDeck));
                        }
                        startSetting.putExtra(Intent.EXTRA_TEXT, file.getAbsolutePath());
                        activity.startActivity(startSetting);
                    });
                }
            } else if (Constants.URI_ROOM.equals(host)) {
                YGODAUtil.deRoomListener(uri, (host1, port, password, exception) -> {
                    if (TextUtils.isEmpty(exception))
                        if (activity instanceof MainActivity) {
                            ((HomeActivity) activity).fragment_home.quickjoinRoom(host1, port, password);
                        } else {
                            YGOUtil.show(exception);
                        }
                });
            }
//            else if (PATH_ROOM.equals(path)) {
//                try {
//                    YGOGameOptions options = new YGOGameOptions();
//                    options.mServerAddr = uri.getQueryParameter(Constants.QUERY_HOST);
//                    options.mUserName = uri.getQueryParameter(Constants.QUERY_USER);
//                    options.mPort = Integer.parseInt(uri.getQueryParameter(Constants.QUERY_PORT));
//                    options.mRoomName = uri.getQueryParameter(Constants.QUERY_ROOM);
//                    YGOStarter.startGame(getActivity(), options, null);
//                } catch (Exception e) {
//                    Toast.makeText(getActivity(), R.string.start_game_error, Toast.LENGTH_SHORT).show();
//                    activity.finish();
//                }
//            }
        }
    }

    /** 增量升级包（.ymp）：content uri 的 path 常不含文件名，改查 DISPLAY_NAME */
    private boolean isYmp(Uri uri) {
        String name = getPathName(uri.getPath(), false);
        if (name.toLowerCase(Locale.US).endsWith(Constants.YMP_FILE_EX)) {
            return true;
        }
        if ("content".equals(uri.getScheme())) {
            String display = queryDisplayName(uri);
            return display != null && display.toLowerCase(Locale.US).endsWith(Constants.YMP_FILE_EX);
        }
        return false;
    }

    private void doOpenPath(String name) {
        File deck = null;
        if (!TextUtils.isEmpty(name)) {
            deck = new File(name);
            if (!deck.exists()) {
                deck = new File(AppsSettings.get().getDeckDir(), name);
            }
        }
        if (deck != null && deck.exists()) {
            Intent startSetting = new Intent(activity, MainActivity.class);
            startSetting.putExtra(Intent.EXTRA_TEXT, deck.getAbsolutePath());
            activity.startActivity(startSetting);
        } else {
            Log.w("kk", "no find " + name);
            activity.finish();
        }
    }
}
