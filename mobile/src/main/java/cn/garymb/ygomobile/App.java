package cn.garymb.ygomobile;


import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.widget.ImageView;

import androidx.appcompat.app.AppCompatDelegate;

import com.tencent.smtt.export.external.TbsCoreSettings;
import com.tencent.smtt.sdk.QbSdk;
import com.yuyh.library.imgsel.ISNav;
import com.yuyh.library.imgsel.common.ImageLoader;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import cn.garymb.ygomobile.bean.DeckType;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.engine.NativeScriptBootstrap;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckSquareApiUtil;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.MyDeckResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.MyOnlineDeckDetail;
import cn.garymb.ygomobile.ui.home.AppSelfUpdate;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.CrashHandler;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.ProcessUtils;
import cn.garymb.ygomobile.utils.TxEndpoint;
import cn.garymb.ygomobile.utils.glide.GlideCompat;

public class App extends GameApplication {

    /**
     * 显式在 App 上声明静态 get()（协变返回类型），避免 IDE 跨模块解析
     * 继承自 libcore 的静态方法时误报 Cannot resolve method 'get'；
     * 同时让 App.get() 直接返回 App 类型，调用本类实例方法无需强转。
     */
    public static App get() {
        GameApplication application = GameApplication.get();
        return application instanceof App ? (App) application : null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        AppCompatDelegate.setCompatVectorFromResourcesEnabled(true);
        AppsSettings.init(this);
        //初始化异常工具类
        CrashHandler crashHandler = CrashHandler.getInstance();
        crashHandler.init(getApplicationContext());
        //初始化bugly
        //initBugly();
        if (ProcessUtils.getCurrentProcessName(this).endsWith(":game")) {
            //经典界面的对局页面在这个进程，开/关时告诉主进程（DuelPresence）
            DuelPresence.reportFromGameProcess(this);
        }
        if(!ProcessUtils.getCurrentProcessName(this).endsWith(":game")){
            //初始化图片选择器
            initImgsel();
            //x5
            HashMap map = new HashMap();
            map.put(TbsCoreSettings.TBS_SETTINGS_USE_SPEEDY_CLASSLOADER, true);
            map.put(TbsCoreSettings.TBS_SETTINGS_USE_DEXLOADER_SERVICE, true);
            QbSdk.initTbsSettings(map);
        }
        // 决斗引擎预热再提前到进程诞生时刻（已在 CrashHandler.init 之后，挂线程钩子
        // 可用）：档案直读式 cdb 加载全部在子线程后台进行，用 Logo/主页/
        // 资源检查/导航/建房/猜拳/选先后攻的全部自然耗时覆盖首次引导开销，使
        // ServerDuel#startDuel 开局闸门即时通过、选完直接发牌。仅主进程预热
        //（:game/:dexopt 等子进程不跑内置局域网服务器，无需引擎数据）；
        // ensureEngineReady 同步幂等，与 YGOProActivity 启动预热/建主引导并发时
        // 串行合并互不重复
        // TX 云固定源站（cdntx.moecube.com / cdn02.moecube.com:444）近期因风控不稳定：打开 app
        // 时异步查一次可用节点接口，取返回列表的第一个主机用于替换这两类源站（仅主进程、
        // 进程生命周期内一次，见 TxEndpoint）；查不到或结果未回来就沿用原固定源站，不阻塞任何流程
        if (!ProcessUtils.getCurrentProcessName(this).contains(":")) {
            //对局页面开没开；应用内更新据此在对局中暂停下载、通知不切出对局
            DuelPresence.watch(this);
            AppSelfUpdate.init(this);
            TxEndpoint.refreshAsync();
            NativeScriptBootstrap.warmUpAsync("AppEngineWarmUp", "App启动-引擎预热");
        }
    }

    @Override
    public NativeInitOptions getNativeInitOptions() {
        return AppsSettings.get().getNativeInitOptions();
    }

    @Override
    public float getSmallerSize() {
        return AppsSettings.get().getSmallerSize();
    }

    @Override
    public void attachGame(Activity activity) {
        super.attachGame(activity);
        AppsSettings.get().update(activity);
    }

    @Override
    public float getXScale() {
        return AppsSettings.get().getXScale(getGameWidth(), getGameHeight());
    }

    @Override
    public float getYScale() {
        return AppsSettings.get().getYScale(getGameWidth(), getGameHeight());
    }
//
//    @Override
//    public int getGameHeight() {
//        return 720;
//    }
//
//    @Override
//    public int getGameWidth() {
//        return 1280;
//    }

    @Override
    public String getCardImagePath() {
        return AppsSettings.get().getCardImagePath();
    }

    @Override
    public String getFontPath() {
        return AppsSettings.get().getFontPath();
    }

    @Override
    public boolean isKeepScale() {
        return AppsSettings.get().isKeepScale();
    }

    @Override
    public void saveSetting(String key, String value) {
        AppsSettings.get().saveSettings(key, value);
    }

    @Override
    public String getSetting(String key) {
        return AppsSettings.get().getSettings(key);
    }

    @Override
    public int getIntSetting(String key, int def) {
        return AppsSettings.get().getIntSettings(key, def);
    }

    @Override
    public void saveIntSetting(String key, int value) {
        AppsSettings.get().saveIntSettings(key, value);
    }

    @Override
    public float getScreenWidth() {
        return AppsSettings.get().getScreenWidth();
    }

    @Override
    public boolean isLockSreenOrientation() {
        return AppsSettings.get().isLockSreenOrientation();
    }

    @Override
    public boolean isLockPortraitOrientation() {
        return AppsSettings.get().isLockPortraitOrientation();
    }

    @Override
    public boolean canNdkCash() {
        return false;
    }

    @Override
    public boolean isImmerSiveMode() {
        return AppsSettings.get().isImmerSiveMode();
    }

    public boolean isSensorRefresh() {
        return AppsSettings.get().isSensorRefresh();
    }

    @Override
    public float getScreenHeight() {
        return AppsSettings.get().getScreenHeight();
    }

    @Override
    public void runWindbot(String args) {
        Intent intent = new Intent();
        intent.putExtra("args", args);
        intent.setAction("RUN_WINDBOT");
        getBaseContext().sendBroadcast(intent);
    }

    public void deleteDeckSync(String deckPath) {
        File deckFileObj = new File(deckPath);
        
        if (!deckFileObj.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步删除: " + deckPath);
            return;
        }
        
        String deckId = DeckUtil.getDeckId(deckFileObj);
        String typeName = DeckUtil.getDeckTypeName(deckPath);
        String fileName = deckFileObj.getName();
        int firstCode = DeckUtil.getFirstCardCode(deckPath);
        
        if (deckId == null || deckId.isEmpty()) {
            LogUtil.d("App", "卡组没有 deckId，跳过在线删除同步: " + deckPath);
            return;
        }
        
        DeckFile deckFile = new DeckFile(deckId, DeckType.ServerType.LOCAL);
        deckFile.setName(fileName.replace(Constants.YDK_FILE_EX, ""));
        deckFile.setTypeName(typeName);
        deckFile.setFirstCode(firstCode);
        
        List<DeckFile> deckFileList = new ArrayList<>();
        deckFileList.add(deckFile);
        DeckSquareApiUtil.deleteDecks(deckFileList);
    }

    public void syncMoveDeck(String oldDeckPath, String newDeckPath) {
        if (oldDeckPath == null || oldDeckPath.isEmpty() || newDeckPath == null || newDeckPath.isEmpty()) {
            return;
        }
        
        File oldDeckFile = new File(oldDeckPath);
        if (!oldDeckFile.exists()) {
            LogUtil.w("App", "原卡组文件不存在，无法同步移动: " + oldDeckPath);
            return;
        }
        
        String deckId = DeckUtil.getDeckId(oldDeckFile);
        if (deckId == null || deckId.isEmpty()) {
            LogUtil.d("App", "卡组没有 deckId，跳过同步移动: " + oldDeckPath);
            return;
        }
        
        String newTypeName = DeckUtil.getDeckTypeName(newDeckPath);
        
        VUiKit.defer().when(() -> {
            if (DeckSquareApiUtil.needLogin()) {
                return null;
            }
            
            LoginToken loginToken = DeckSquareApiUtil.getLoginData();
            if (loginToken == null) {
                return null;
            }
            
            MyDeckResponse result = DeckSquareApiUtil.getUserDecks(loginToken);
            if (result == null || result.getData() == null) {
                throw new RuntimeException("获取用户卡组信息失败");
            }
            
            List<MyOnlineDeckDetail> onlineDecks = result.getData();
            MyOnlineDeckDetail targetDeck = null;
            
            for (MyOnlineDeckDetail deck : onlineDecks) {
                if (deckId.equals(deck.getDeckId())) {
                    targetDeck = deck;
                    break;
                }
            }
            
            if (targetDeck == null) {
                LogUtil.d("App", "未找到匹配的在线卡组，跳过同步移动: deckId=" + deckId);
                return null;
            }
            
            targetDeck.setDeckType(newTypeName != null ? newTypeName : "");
            LogUtil.d("App", "同步移动卡组分类: " + targetDeck.getDeckName() 
                    + " 到新分类 [" + newTypeName + "]");
            
            DeckUtil deckUtil = new DeckUtil();
            List<MyDeckItem> deckItems = deckUtil.toDeckItemList(onlineDecks);
            for (MyDeckItem item : deckItems) {
                if (deckId.equals(item.getDeckId())) {
                    item.setDeckPath(newDeckPath);
                    break;
                }
            }
            DeckSquareApiUtil.UploadMyDecks(deckItems, loginToken);
            LogUtil.d("App", "卡组移动同步成功");
            
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "同步移动卡组失败!", e);
        }).done((result) -> {
            LogUtil.d("App", "卡组移动同步完成");
        });
    }

    public void syncRenameDeck(String deckPath, String newDeckName) {
        if (deckPath == null || deckPath.isEmpty() || newDeckName == null || newDeckName.isEmpty()) {
            return;
        }
        
        File deckFile = new File(deckPath);
        if (!deckFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步重命名: " + deckPath);
            return;
        }
        
        String deckId = DeckUtil.getDeckId(deckFile);
        if (deckId == null || deckId.isEmpty()) {
            LogUtil.d("App", "卡组没有 deckId，跳过同步重命名: " + deckPath);
            return;
        }
        
        VUiKit.defer().when(() -> {
            if (DeckSquareApiUtil.needLogin()) {
                return null;
            }
            
            LoginToken loginToken = DeckSquareApiUtil.getLoginData();
            if (loginToken == null) {
                return null;
            }
            
            MyDeckResponse result = DeckSquareApiUtil.getUserDecks(loginToken);
            if (result == null || result.getData() == null) {
                throw new RuntimeException("获取用户卡组信息失败");
            }
            
            List<MyOnlineDeckDetail> onlineDecks = result.getData();
            MyOnlineDeckDetail targetDeck = null;
            
            for (MyOnlineDeckDetail deck : onlineDecks) {
                if (deckId.equals(deck.getDeckId())) {
                    targetDeck = deck;
                    break;
                }
            }
            
            if (targetDeck == null) {
                LogUtil.d("App", "未找到匹配的在线卡组，跳过同步重命名: deckId=" + deckId);
                return null;
            }
            
            targetDeck.setDeckName(newDeckName.replace(Constants.YDK_FILE_EX, ""));
            LogUtil.d("App", "同步重命名卡组: " + newDeckName);
            
            DeckUtil deckUtil = new DeckUtil();
            List<MyDeckItem> deckItems = deckUtil.toDeckItemList(onlineDecks);
            for (MyDeckItem item : deckItems) {
                if (deckId.equals(item.getDeckId())) {
                    item.setDeckPath(deckPath);
                    break;
                }
            }
            DeckSquareApiUtil.UploadMyDecks(deckItems, loginToken);
            LogUtil.d("App", "卡组重命名同步成功");
            
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "同步重命名卡组失败!", e);
        }).done((result) -> {
            LogUtil.d("App", "卡组重命名同步完成");
        });
    }

    public void deleteCategoryDecksSync(String categoryName) {
        if (categoryName == null || categoryName.isEmpty()) {
            return;
        }
        
        // 获取该分类下的所有卡组文件
        File categoryDir = new File(AppsSettings.get().getDeckDir(), categoryName);
        if (!categoryDir.exists() || !categoryDir.isDirectory()) {
            return;
        }
        
        File[] ydkFiles = categoryDir.listFiles((dir, name) -> name.toLowerCase().endsWith(".ydk"));
        if (ydkFiles == null || ydkFiles.length == 0) {
            return;
        }
        
        // 创建 DeckFile 列表
        List<DeckFile> deckFileList = new ArrayList<>();
        for (File file : ydkFiles) {
            DeckFile deckFile = new DeckFile(file);
            deckFile.setTypeName(categoryName);
            deckFileList.add(deckFile);
        }
        
        // 调用批量删除
        DeckSquareApiUtil.deleteDecks(deckFileList);
    }

    public void renameCategoryDecksSync(String oldCategoryName, String newCategoryName) {
        if (oldCategoryName == null || oldCategoryName.isEmpty() 
                || newCategoryName == null || newCategoryName.isEmpty()) {
            return;
        }
        
        // 检查用户是否登录
        if (DeckSquareApiUtil.needLogin()) {
            return;
        }
        
        LoginToken loginToken = DeckSquareApiUtil.getLoginData();
        if (loginToken == null) {
            return;
        }
        
        // 在后台线程执行
        VUiKit.defer().when(() -> {
            // 获取在线卡组列表
            MyDeckResponse result = DeckSquareApiUtil.getUserDecks(loginToken);
            if (result == null || result.getData() == null) {
                throw new RuntimeException("获取用户卡组信息失败");
            }
            
            List<MyOnlineDeckDetail> onlineDecks = result.getData();
            boolean hasChanges = false;
            
            // 遍历所有在线卡组，找到属于旧分类的卡组并更新分类名
            for (MyOnlineDeckDetail deck : onlineDecks) {
                if (oldCategoryName.equals(deck.getDeckType())) {
                    deck.setDeckType(newCategoryName);
                    hasChanges = true;
                    LogUtil.d("App", "重命名卡组分类: " + deck.getDeckName()
                            + " 从 [" + oldCategoryName + "] 到 [" + newCategoryName + "]");
                }
            }
            
            // 如果有修改，上传更新
            if (hasChanges) {
                DeckUtil deckUtil = new DeckUtil();
                DeckSquareApiUtil.UploadMyDecks(deckUtil.toDeckItemList(onlineDecks), loginToken);
                LogUtil.d("App", "卡组分类重命名同步成功: " + oldCategoryName + " -> " + newCategoryName);
            } else {
                LogUtil.d("App", "没有找到需要更新的在线卡组: " + oldCategoryName);
            }
            
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "重命名卡组分类失败!", e);
        }).done((result) -> {
            LogUtil.d("App", "卡组分类重命名完成");
        });
    }

    public void syncSaveDeck(String deckPath) {
        if (deckPath == null || deckPath.isEmpty()) {
            return;
        }
        
        File deckFile = new File(deckPath);
        if (!deckFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步: " + deckPath);
            return;
        }
        
        // 检查用户是否登录
        if (DeckSquareApiUtil.needLogin()) {
            return;
        }
        
        LoginToken loginToken = DeckSquareApiUtil.getLoginData();
        if (loginToken == null) {
            return;
        }
        
        // 从文件中读取 deckId
        String deckId = DeckUtil.getDeckId(deckFile);
        if (deckId == null || deckId.isEmpty()) {
            LogUtil.d("App", "卡组没有 deckId，跳过同步: " + deckPath);
            return;
        }
        
        // 在后台线程执行
        VUiKit.defer().when(() -> {
            // 获取在线卡组列表
            MyDeckResponse result =
                    DeckSquareApiUtil.getUserDecks(loginToken);
            if (result == null || result.getData() == null) {
                throw new RuntimeException("获取用户卡组信息失败");
            }
            
            List<MyOnlineDeckDetail> onlineDecks = result.getData();
            MyOnlineDeckDetail targetDeck = null;
            
            // 查找匹配的在线卡组
            for (MyOnlineDeckDetail deck : onlineDecks) {
                if (deckId.equals(deck.getDeckId())) {
                    targetDeck = deck;
                    break;
                }
            }
            
            if (targetDeck == null) {
                LogUtil.d("App", "未找到匹配的在线卡组，跳过同步: deckId=" + deckId);
                return null;
            }
            
            // 构建 MyDeckItem 用于上传
            MyDeckItem deckItem = new MyDeckItem();
            deckItem.setDeckPath(deckPath);
            deckItem.setDeckId(deckId);
            deckItem.setDeckName(targetDeck.getDeckName().replace(Constants.YDK_FILE_EX, ""));
            deckItem.setDeckType(targetDeck.getDeckType());
            deckItem.setUpdateTimestamp(System.currentTimeMillis());
            deckItem.setUserId(loginToken.getUserId());
            deckItem.setDelete(false); // 明确设置为 false，避免 null
            
            // 提取封面卡片
            deckItem.setDeckCoverCard1(DeckUtil.getFirstCardCode(deckFile.getPath())); // Changed from DeckUtil.getFirstCardCode(deckFile);
            
            // 上传更新
            List<MyDeckItem> deckItems = new ArrayList<>();
            deckItems.add(deckItem);
            
            DeckSquareApiUtil.UploadMyDecks(deckItems, loginToken);
            LogUtil.d("App", "卡组同步保存成功: " + targetDeck.getDeckName() + " (deckId=" + deckId + ")");
            
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "同步保存卡组失败!", e);
        }).done((result) -> {
            if (result != null && result) {
                LogUtil.d("App", "卡组同步完成");
            }
        });
    }

    public void requestNewDeckIdAndSync(String deckPath) {
        if (deckPath == null || deckPath.isEmpty()) {
            return;
        }

        File deckFile = new File(deckPath);
        if (!deckFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法请求新deckId: " + deckPath);
            return;
        }

        if (DeckSquareApiUtil.needLogin()) {
            return;
        }

        LoginToken loginToken = DeckSquareApiUtil.getLoginData();
        if (loginToken == null) {
            return;
        }

        VUiKit.defer().when(() -> {
            MyDeckItem deckItem = new MyDeckItem();
            deckItem.setDeckPath(deckPath);
            deckItem.setDeckName(deckFile.getName().replace(Constants.YDK_FILE_EX, ""));

            String parentName = deckFile.getParentFile().getName();
            String deckDir = AppsSettings.get().getDeckDir();
            File deckDirFile = new File(deckDir);
            if (deckDirFile.getName().equals(parentName)) {
                deckItem.setDeckType("");
            } else {
                deckItem.setDeckType(parentName);
            }

            deckItem.setUpdateTimestamp(System.currentTimeMillis());
            deckItem.setUserId(loginToken.getUserId());
            deckItem.setDeckCoverCard1(DeckUtil.getFirstCardCode(deckPath));
            deckItem.setDelete(false);

            List<MyDeckItem> deckItems = new ArrayList<>();
            deckItems.add(deckItem);

            DeckSquareApiUtil.requestIdAndPushNewDecks(deckItems, loginToken);
            LogUtil.d("App", "请求新deckId并推送成功: " + deckPath);
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "请求新deckId失败!", e);
        }).done((result) -> {
            LogUtil.d("App", "requestNewDeckIdAndSync 完成");
        });
    }

    private void initImgsel() {
        // 自定义图片加载器
        ISNav.getInstance().init(new ImageLoader() {
            @Override
            public void displayImage(Context context, String path, ImageView imageView) {
                GlideCompat.with(context).load(path).into(imageView);
            }
        });
    }
/*
    public void initBugly() {
        Beta.initDelay = 0;
        Beta.showInterruptedStrategy = true;
        Beta.largeIconId = R.drawable.ic_icon_round;
        Beta.defaultBannerId = R.drawable.ic_icon_round;
        Beta.strToastYourAreTheLatestVersion = this.getString(R.string.Already_Lastest);
        Beta.strToastCheckingUpgrade = this.getString(R.string.Checking_Update);
        Beta.upgradeDialogLayoutId = R.layout.dialog_upgrade;
        Beta.enableHotfix = false;
        Beta.autoCheckHotfix = false;
        Beta.autoCheckUpgrade = false;
        Beta.autoCheckAppUpgrade = false;
        //添加可显示弹窗的Activity
        Beta.canShowUpgradeActs.add(MainActivity.class);
        ApplicationInfo appInfo = null;
        try {
            appInfo = this.getPackageManager().getApplicationInfo(getPackageName(), PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
        }
        String msg = appInfo.metaData.getString("BUGLY_APPID");
        Bugly.init(this, msg, BuildConfig.DEBUG_MODE);
    }*/
}
