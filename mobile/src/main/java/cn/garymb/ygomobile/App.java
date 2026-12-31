package cn.garymb.ygomobile;


import android.app.Activity;
import android.content.Context;

import androidx.appcompat.app.AppCompatDelegate;

import com.tencent.smtt.export.external.TbsCoreSettings;
import com.tencent.smtt.sdk.QbSdk;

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
import cn.garymb.ygomobile.utils.ClassicCodes;
import cn.garymb.ygomobile.utils.CrashHandler;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.ProcessUtils;
import ocgcore.MultiLangData;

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
        if (!ProcessUtils.getCurrentProcessName(this).contains(":")) {
            if (!PreReleaseCodes.ON) {
                AppsSettings.get().removeKeptCardCodes();
            }
            //对局页面开没开；应用内更新据此在对局中暂停下载、通知不切出对局
            DuelPresence.watch(this);
            AppSelfUpdate.init(this);
            NativeScriptBootstrap.warmUpAsync("AppEngineWarmUp", "App启动-引擎预热");
            // 卡详多语言切 tab（用户新规格）：子线程解析全部 6 种语言的 strings.conf；
            // 6 语言 cards.cdb 卡名/描述由 CardManager.loadCards 初始化时一次性缓存在每张 Card 上；
            // 只主进程需要（:game 等子进程不渲染卡详）
            MultiLangData.initAsync(this);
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

    /** native（:game 进程）设置里用户主动切换禁卡表时的落盘入口：表名、锁定标记、N/A 记账一次写齐 */
    public void selectLimitList(String limitName, boolean genesys, boolean locked) {
        AppsSettings.get().setLastLimitByUser(limitName, genesys, locked);
    }

    private ClassicCodes classicCodes;

    @Override
    public int[] cardCodes(String request, String server, int[] values) {
        if (!PreReleaseCodes.ON) {
            return new int[0]; // 对照表为空：经典界面不再询问
        }
        synchronized (this) {
            if (classicCodes == null) {
                classicCodes = new ClassicCodes(PreReleaseCodes.table(), AppsSettings.SERVER_CARD_CODES);
            }
        }
        return classicCodes.ask(request, server, values);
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
        // 统一走 WindBotService（内部已限定到本包，接收器按 NOT_EXPORTED 注册）
        WindBotService.broadcastRun(this, args);
    }

    public void deleteDeckSync(String deckPath) {
        File deckFileObj = DeckUtil.resolveDeckPath(deckPath);
        
        if (deckFileObj == null || !deckFileObj.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步删除: " + deckPath);
            return;
        }
        
        String deckId = DeckUtil.getDeckId(deckFileObj);
        //云端存的分类是目录名（未分类为空串），不能用 getDeckTypeName 的界面显示名
        String typeName = DeckUtil.deckTypeOfPath(deckFileObj.getPath());
        String fileName = deckFileObj.getName();
        int firstCode = DeckUtil.getFirstCardCode(deckFileObj.getPath());
        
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

    /**
     * native 侧卡组换分类后的同步入口（deck_con.cpp 在改名前后都可能调过来）。
     * 两个路径都是相对游戏工作目录的写法，先解成 Java 能读到的实体；
     * ydk 里的 deckId 不随位置变化，拿它命中云端记录只改分类名，不会另建一条。
     */
    public void syncMoveDeck(String oldDeckPath, String newDeckPath) {
        if (oldDeckPath == null || oldDeckPath.isEmpty() || newDeckPath == null || newDeckPath.isEmpty()) {
            return;
        }
        
        File newDeckFile = DeckUtil.resolveDeckPath(newDeckPath);
        File oldDeckFile = DeckUtil.resolveDeckPath(oldDeckPath);
        // 本方法异步执行，调度到后台时文件可能已经换完位置：哪一份还在磁盘上就用哪一份读 deckId
        File ydkFile = (newDeckFile != null && newDeckFile.exists()) ? newDeckFile : oldDeckFile;
        if (ydkFile == null || !ydkFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步移动: " + oldDeckPath + " -> " + newDeckPath);
            return;
        }
        
        LogUtil.d("App", "同步移动卡组分类: " + oldDeckPath + " -> " + ydkFile.getAbsolutePath());
        DeckSquareApiUtil.syncDeckIdentityChangeAsync(ydkFile, oldDeckPath);
    }

    /**
     * native 侧卡组改名后的同步入口（传入的是改名后的路径与新名）。
     * 文件名变了但 ydk 里的 deckId 没变，按 deckId 命中云端原记录并把卡组名改成新名，
     * 不会再因为“名字对不上”被当成新卡组另建一条。
     */
    public void syncRenameDeck(String deckPath, String newDeckName) {
        if (deckPath == null || deckPath.isEmpty() || newDeckName == null || newDeckName.isEmpty()) {
            return;
        }
        
        File deckFile = DeckUtil.resolveDeckPath(deckPath);
        if (deckFile == null || !deckFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步重命名: " + deckPath);
            return;
        }
        
        LogUtil.d("App", "同步重命名卡组: " + deckFile.getAbsolutePath() + " -> " + newDeckName);
        // 旧名未知（native 只传了新路径），因此旧路径传 null：ydk 里有 deckId 即可命中云端记录
        DeckSquareApiUtil.syncDeckIdentityChangeAsync(deckFile, null);
    }

    /**
     * native 侧删除分类的同步入口（deck_manager.cpp 在删目录之前调过来）：先按 ydk 内 deckId
     * 精确删掉对应云端记录，再清扫该分类下本地没有 ydk 的云端残留记录——否则下次同步会把
     * 刚删掉的目录连卡组一起重建回来。目录为空或已被删时仍需清扫。
     */
    public void deleteCategoryDecksSync(String categoryName) {
        if (categoryName == null || categoryName.isEmpty()) {
            return;
        }

        // 获取该分类下仍存在的卡组文件（DeckFile 要从 ydk 里读 deckId，必须在目录被删之前构造）
        File categoryDir = new File(AppsSettings.get().getDeckDir(), categoryName);
        List<DeckFile> deckFileList = new ArrayList<>();
        File[] ydkFiles = categoryDir.isDirectory()
                ? categoryDir.listFiles((dir, name) -> name.toLowerCase().endsWith(Constants.YDK_FILE_EX))
                : null;
        if (ydkFiles == null) {
            LogUtil.d("App", "分类目录下没有可读的 ydk（可能已被删），仅按分类名清扫云端记录: " + categoryName);
        } else {
            for (File file : ydkFiles) {
                DeckFile deckFile = new DeckFile(file);
                deckFile.setTypeName(categoryName);
                deckFileList.add(deckFile);
            }
        }

        // 精确删除 + 分类清扫一并交给同一个后台任务（内部与双向同步串行）
        DeckSquareApiUtil.syncCategoryDeleteAsync(deckFileList, categoryName);
    }

    /**
     * native 侧分类改名后的同步入口（deck_manager.cpp 在目录改名之前就把本方法发了出去）：
     * 只把云端该分类下的记录改成新分类名，各自沿用原 deckId。
     * 不读本地 ydk（此刻新目录还不存在），也不把整份云端列表回传（拼不出本地路径的记录
     * 会被当成删除，改个分类名反而把别的在线备份删掉）。
     */
    public void renameCategoryDecksSync(String oldCategoryName, String newCategoryName) {
        if (oldCategoryName == null || oldCategoryName.isEmpty() 
                || newCategoryName == null || newCategoryName.isEmpty()) {
            return;
        }

        LogUtil.d("App", "同步重命名卡组分类: " + oldCategoryName + " -> " + newCategoryName);
        DeckSquareApiUtil.renameOnlineDeckCategoryAsync(oldCategoryName, newCategoryName);
    }

    /**
     * native 侧保存卡组后的同步入口：按 ydk 内的 deckId 命中云端记录覆盖上传；
     * ydk 没有 deckId 时按同名同分类认领云端记录（并把 deckId 回写 ydk），
     * 两者都对不上才申请新 deckId 新建记录。
     */
    public void syncSaveDeck(String deckPath) {
        File deckFile = DeckUtil.resolveDeckPath(deckPath);
        if (deckFile == null || !deckFile.exists()) {
            LogUtil.w("App", "卡组文件不存在，无法同步: " + deckPath);
            return;
        }

        DeckSquareApiUtil.syncDeckIdentityChangeAsync(deckFile, deckFile.getAbsolutePath());
    }

    public void requestNewDeckIdAndSync(String deckPath) {
        if (deckPath == null || deckPath.isEmpty()) {
            return;
        }

        File deckFile = DeckUtil.resolveDeckPath(deckPath);
        if (deckFile == null || !deckFile.exists()) {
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
            //卡组名/分类/封面统一由 ydk 路径推导，与 Java 侧新建卡组同一口径
            List<MyDeckItem> deckItems = new ArrayList<>();
            MyDeckItem deckItem = DeckUtil.getMyDeckItem(deckFile);
            deckItem.setUserId(loginToken.getUserId());
            deckItems.add(deckItem);

            DeckSquareApiUtil.requestIdAndPushNewDecks(deckItems, loginToken);
            LogUtil.d("App", "请求新deckId并推送成功: " + deckFile.getAbsolutePath());
            return true;
        }).fail((e) -> {
            LogUtil.e("App", "请求新deckId失败!", e);
        }).done((result) -> {
            LogUtil.d("App", "requestNewDeckIdAndSync 完成");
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
