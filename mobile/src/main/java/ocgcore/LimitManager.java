package ocgcore;


import android.text.TextUtils;
import android.util.Log;

import com.file.zip.ZipEntry;
import com.file.zip.ZipFile;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.LogUtil;
import ocgcore.data.LimitList;

public class LimitManager implements Closeable {
    /**
     * “无禁限”表名（对齐 C++ {@code DeckManager::LoadLFList} 追加的 nolimit 项，见 deck_manager.cpp）：
     * 卡搜索面板的禁卡表下拉选它，就表示“不适用任何禁止限制规则”。
     */
    public static final String LIMIT_NAME_NA = "N/A";
    /** 历史遗留的占位表名：{@code new LimitList()} 的默认名，本来就解析不到任何表，等同 N/A */
    private static final String LIMIT_NAME_PLACEHOLDER = "?";
    /* key为时间，如“2023.7” ，value为禁止卡、限制卡、准限制卡的列表 */
    // 以下实例字段仅在 load()/loadFile() 构建期写入，完成后打包为单一不可变 Snapshot 原子发布
    private Map<String, LimitList> mLimitLists = new HashMap<>();
    // Genesys禁卡表单独整合为一个列表
    private Map<String, LimitList> mGenesys_LimitLists = new HashMap<>();
    /* 只存储key的列表，其元素形如“2023.7” */
    private List<String> mLimitNames = new ArrayList<>();
    private List<String> mGenesys_LimitNames = new ArrayList<>();
    private int mCount;
    private int mGenesys_Count;
    /** 无禁限（N/A）空表的兜底引用：禁卡表目录还没加载出来时也能把 N/A 解析成空表 */
    private LimitList mNaLimit;
    private LimitList mNaGenesysLimit;

    /** 禁卡表完整快照：名称列表、映射、计数与 N/A 兜底表始终来自同一次加载，杜绝跨快照混读 */
    private static final class Snapshot {
        final Map<String, LimitList> limitLists;
        final Map<String, LimitList> genesysLimitLists;
        final List<String> limitNames;
        final List<String> genesysLimitNames;
        final int count;
        final int genesysCount;
        final LimitList naLimit;
        final LimitList naGenesysLimit;

        Snapshot() {
            limitLists = new HashMap<>();
            genesysLimitLists = new HashMap<>();
            limitNames = new ArrayList<>();
            genesysLimitNames = new ArrayList<>();
            count = 0;
            genesysCount = 0;
            naLimit = null;
            naGenesysLimit = null;
        }

        Snapshot(LimitManager m) {
            limitLists = m.mLimitLists;
            genesysLimitLists = m.mGenesys_LimitLists;
            limitNames = m.mLimitNames;
            genesysLimitNames = m.mGenesys_LimitNames;
            count = m.mCount;
            genesysCount = m.mGenesys_Count;
            naLimit = m.mNaLimit;
            naGenesysLimit = m.mNaGenesysLimit;
        }
    }

    private volatile Snapshot mSnapshot = new Snapshot();

    public LimitManager() {

    }

    @Override
    public void close() {
        mSnapshot = new Snapshot();
    }

    public int getCount() {
        return mSnapshot.count;
    }
    public int getGenesysCount() {
        return mSnapshot.genesysCount;
    }

    public Map<String, LimitList> getLimitLists() {
        return new HashMap<>(mSnapshot.limitLists);
    }
    public Map<String, LimitList> getGenesys_LimitLists() {
        return new HashMap<>(mSnapshot.genesysLimitLists);
    }

    public List<String> getLimitNames() {
        return new ArrayList<>(mSnapshot.limitNames);
    }
    public List<String> getGenesysLimitNames() {
        return new ArrayList<>(mSnapshot.genesysLimitNames);
    }

    public LimitList getLimit(String name) {
        return mSnapshot.limitLists.get(name);
    }
    public LimitList getGenesysLimit(String name) {
        return mSnapshot.genesysLimitLists.get(name);
    }

    public int getLimitHash(String name) {
        LimitList list = mSnapshot.limitLists.get(name);
        return list != null ? list.getLfHash() : 0;
    }

    public int getGenesysLimitHash(String name) {
        LimitList list = mSnapshot.genesysLimitLists.get(name);
        return list != null ? list.getLfHash() : 0;
    }

    public String getLimitNameByHash(int hash) {
        for (Map.Entry<String, LimitList> entry : mSnapshot.limitLists.entrySet()) {
            if (entry.getValue().getLfHash() == hash) return entry.getKey();
        }
        return null;
    }

    public String getGenesysLimitNameByHash(int hash) {
        for (Map.Entry<String, LimitList> entry : mSnapshot.genesysLimitLists.entrySet()) {
            if (entry.getValue().getLfHash() == hash) return entry.getKey();
        }
        return null;
    }

    public LimitList getLastLimit() {
        return getLastLimit(mSnapshot);
    }

    private LimitList getLastLimit(Snapshot s) {
        if (s.limitNames.isEmpty()) {
            return null;
        }
        // 读取上次使用的LimitList，如果有非空值存在且和禁卡表列表中有相同名称对应，则使用，否则设置第一个禁卡表
        String lastLimitName = AppsSettings.get().getLastLimit();
        if (AppsSettings.get().isBanListChosenNa(false) || isNaLimitName(lastLimitName)) {
            // 用户选的是N/A（记账或表名）时必须解析到无禁限空表，
            // 不能当成“解析不到”让调用方退回最新禁卡表
            return getNaLimit(s, false);
        }
        // 未手动固定到某期旧表时始终跟随当前最新禁卡表；固定表已被移除时回退最新表
        if (!AppsSettings.get().isLastLimitLocked(false)) {
            return getTopLimit(s);
        }
        LimitList saved = TextUtils.isEmpty(lastLimitName) ? null : s.limitLists.get(lastLimitName);
        return saved != null ? saved : getTopLimit(s);
    }

    public LimitList getLastGenesysLimit() {
        return getLastGenesysLimit(mSnapshot);
    }

    private LimitList getLastGenesysLimit(Snapshot s) {
        if (s.genesysLimitNames.isEmpty()) {
            return null;
        }
        // 读取上次使用的LimitList，如果有非空值存在且和禁卡表列表中有相同名称对应，则使用，否则设置第一个禁卡表
        String lastLimitName = AppsSettings.get().getLastGenesysLimit();
        if (AppsSettings.get().isBanListChosenNa(true) || isNaLimitName(lastLimitName)) {
            return getNaLimit(s, true);
        }
        if (!AppsSettings.get().isLastLimitLocked(true)) {
            return getGenesysTopLimit(s);
        }
        LimitList saved = TextUtils.isEmpty(lastLimitName) ? null : s.genesysLimitLists.get(lastLimitName);
        return saved != null ? saved : getGenesysTopLimit(s);
    }

    /**
     * 表名是否表达“不适用任何禁限规则”：下拉里的 N/A 项，以及早年写进设置里的占位名“?”。
     * <p>
     * 故意不含“没记下名字”（null/空）——那是“还没选出过表”，要按默认表处理，否则全新安装
     * 或资源检查未完成时永远补不出禁限标识。
     */
    public static boolean isNaLimitName(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.trim();
        return LIMIT_NAME_NA.equals(trimmed) || LIMIT_NAME_PLACEHOLDER.equals(trimmed);
    }

    /** 本模式的禁限开关是否打开（use_lflist / use_genesys_lflist，与 gframe 同键，默认开） */
    private static boolean isSwitchOn(boolean genesys) {
        return AppsSettings.get()
                .getIntSettings(genesys ? "use_genesys_lflist" : "use_lflist", 1) == 1;
    }

    /**
     * 禁限卡表是否生效：对应模式的开关开启（use_lflist/use_genesys_lflist）且已选的禁卡表名不是 N/A。
     * 不生效时不做禁限校验、不显示禁限角标与GeneSys记分板。
     * <p>
     * 与 {@link #effectiveLimit(boolean)} 的差别只在“名字还没记下过”：这里算不生效（决斗内卡组编辑器
     * 一直如此，没选出表前不套任何禁限）；而卡组管理页要保留“资源检查完成后按最新表补齐禁限标识”的行为，
     * 那里空名按第一张（最新）表处理。
     */
    public boolean isBanListActive(boolean genesys) {
        if (!isSwitchOn(genesys)) {
            return false;
        }
        // 用户选了N/A的记账优先于表名：表名会被对端回写（见 AppsSettingsBase#recordBanListNaChoice）
        if (AppsSettings.get().isBanListChosenNa(genesys)) {
            return false;
        }
        String name = genesys ? AppsSettings.get().getLastGenesysLimit() : AppsSettings.get().getLastLimit();
        if (name == null || name.trim().isEmpty()) {
            return false;
        }
        return !isNaLimitName(name);
    }

    /** 按当前模式（genesys_mode）判断禁限是否生效 */
    public boolean isBanListActive() {
        return isBanListActive(AppsSettings.get().getGenesysMode() == 1);
    }

    /**
     * 取“无禁限”空表：{@link #load()} 已按 C++ 的做法为两个模式各登记一份；这里再兜一层——
     * 设置里存了 N/A 而表还没 load 出来时返回已缓存的同名空表（不往表映射与名称列表里添东西，
     * 免得 getCount() 与名称列表对不上），保证 N/A 任何时刻都解析得到。否则 {@code getLastLimit()}
     * 返回 null，页面就会退回“最新禁卡表”，用户选的 N/A 等于白选（退后台再回来又套上禁限）。
     */
    public LimitList getNaLimit(boolean genesys) {
        return getNaLimit(mSnapshot, genesys);
    }

    private LimitList getNaLimit(Snapshot s, boolean genesys) {
        LimitList registered = (genesys ? s.genesysLimitLists : s.limitLists).get(LIMIT_NAME_NA);
        if (registered != null) {
            return registered;
        }
        LimitList cached = genesys ? s.naGenesysLimit : s.naLimit;
        //读取路径不修改共享状态：未缓存时直接返回一张新的空表
        return cached != null ? cached : createNaLimit();
    }

    private static LimitList createNaLimit() {
        LimitList na = new LimitList(LIMIT_NAME_NA);
        na.setLfHash(0);
        return na;
    }

    /** 现造一张无禁限空表并记为构建实例的兜底引用（load() 登记进映射时也走它，两处拿到同一份） */
    private LimitList newNaLimit(boolean genesys) {
        LimitList na = createNaLimit();
        if (genesys) {
            mNaGenesysLimit = na;
        } else {
            mNaLimit = na;
        }
        return na;
    }

    /**
     * 页面实际应适用的禁卡表（单一口径）：
     * <ul>
     *     <li>用户选过 N/A（记账与表名两处任一命中）→ 无禁限空表，绝不退回别的表；</li>
     *     <li>未手动固定（跟随最新）时取当期第一张最新表；手动固定某期旧表/自定义表时取该表，
     *         名字没记下或那张表已被删时退回第一张（最新）表。</li>
     * </ul>
     *
     * @param genesys 是否按 GeneSys 起源点数模式取
     * @return 应适用的禁卡表；一张表都没加载出来时返回 null（调用方保持现状）
     */
    public LimitList effectiveLimit(boolean genesys) {
        Snapshot s = mSnapshot;
        String name = genesys ? AppsSettings.get().getLastGenesysLimit() : AppsSettings.get().getLastLimit();
        if (AppsSettings.get().isBanListChosenNa(genesys) || isNaLimitName(name)) {
            return getNaLimit(s, genesys);
        }
        LimitList last = genesys ? getLastGenesysLimit(s) : getLastLimit(s);
        if (last != null) {
            return last;
        }
        return genesys ? getGenesysTopLimit(s) : getTopLimit(s);
    }

    /**
     * 把调用方想要套用的表按“用户是否选了 N/A”收口一次：选了 N/A 时任何真实表都换成无禁限空表。
     * <p>
     * 最后一道闸门：适配器的表不止一个入口会写（载入卡组、回到本页补齐、对端联动…），
     * 只靠调用方自觉总会被某条路径绕过；收口放在 setter 里，角标与限制规则就不可能
     * 在用户已经选了 N/A 的情况下又冒出来。
     * <p>
     * 模式按这张表自己判：有积分上限算 genesys，N/A 表两模式共用、沿用当前模式。
     */
    public LimitList enforceBanListChoice(LimitList requested) {
        if (requested == null) {
            return null;
        }
        boolean na = isNaLimitName(requested.getName());
        boolean genesys = na ? AppsSettings.get().getGenesysMode() == 1 : requested.getCreditLimits() != null;
        return AppsSettings.get().isBanListChosenNa(genesys) || na ? getNaLimit(genesys) : requested;
    }

    public LimitList getTopLimit() {
        return getTopLimit(mSnapshot);
    }

    private LimitList getTopLimit(Snapshot s) {
        if (s.limitNames.isEmpty()) {
            return null;
        }
        return s.limitLists.get(s.limitNames.get(0));
    }

    public LimitList getGenesysTopLimit() {
        return getGenesysTopLimit(mSnapshot);
    }

    private LimitList getGenesysTopLimit(Snapshot s) {
        if (s.genesysLimitNames.isEmpty()) {
            return null;
        }
        return s.genesysLimitLists.get(s.genesysLimitNames.get(0));
    }

    /**
     * 加载禁卡表lflist.conf数据
     *
     * @return boolean 加载成功返回true，否则返回false
     */
    /**
     * 统一优先级：ES(expansions 散 *lflist*.conf) > EZ(expansions 卡包内 lflist.conf)
     * > RS(资源目录 lflist.conf) > A(assets 内置)。
     * 同名表后写覆盖（map put），因此按 低→高 顺序调用各来源；调整优先级只需调整下面的调用顺序。
     */
    public synchronized boolean load() {
        LimitManager tmp = new LimitManager();
        boolean assetOk = tmp.loadMainLimitFromAssets();     // A
        boolean localOk = tmp.loadMainLimitFromLocal();      // RS
        boolean packOk = true;
        boolean looseOk = true;
        if (AppsSettings.get().isReadExpansions()) {
            packOk = tmp.loadExpansionLimitArchives();       // EZ
            looseOk = tmp.loadExpansionLimitLooseFiles();    // ES
        }

        // 添加一个空卡表N/A（为了和ygopro显示一致才这么写） 无禁限
        tmp.mLimitLists.put(LIMIT_NAME_NA, tmp.newNaLimit(false));
        tmp.mGenesys_LimitLists.put(LIMIT_NAME_NA, tmp.newNaLimit(true));
        // N/A作为"无禁限"选项追加到名称列表末尾（供下拉菜单选择，不影响getTopLimit默认禁卡表）
        if (!tmp.mLimitNames.contains(LIMIT_NAME_NA)) {
            tmp.mLimitNames.add(LIMIT_NAME_NA);
        }
        if (!tmp.mGenesys_LimitNames.contains(LIMIT_NAME_NA)) {
            tmp.mGenesys_LimitNames.add(LIMIT_NAME_NA);
        }
        // 计数与名称列表保持一致，避免数量与列表长度不一致导致越界
        tmp.mCount = tmp.mLimitNames.size();
        tmp.mGenesys_Count = tmp.mGenesys_LimitNames.size();
        mSnapshot = new Snapshot(tmp);
        return (assetOk || localOk) && packOk && looseOk;
    }

    /** A：直读 APK assets 的内置 lflist.conf */
    private boolean loadMainLimitFromAssets() {
        try {
            return loadFile(DeckUtil.openAssetStream(MultiLangData.assetLflistConfPath()));
        } catch (IOException | RuntimeException assetFailed) {
            LogUtil.w("LimitManager", "assets 内置禁限卡表不可读: " + assetFailed.getMessage());
            return false;
        }
    }

    /** RS：资源目录下的 lflist.conf */
    private boolean loadMainLimitFromLocal() {
        return loadFile(new File(AppsSettings.get().getResourcePath(), Constants.CORE_LIMIT_PATH));
    }

    /** EZ：expansions 下卡包内名字含 lflist 且以 .conf 结尾的文件（按文件名升序，靠后名包后加载覆盖） */
    private boolean loadExpansionLimitArchives() {
        boolean result = true;
        File[] archives = AppsSettings.get().getExpansionFiles();
        if (archives == null) return true;
        for (File file : archives) {
            ZipFile zipFile = null;
            try {
                zipFile = new ZipFile(file.getAbsoluteFile(), "GBK");
                Enumeration<ZipEntry> entries = zipFile.getEntries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.isDirectory() && entry.getName().contains("lflist") && entry.getName().endsWith(".conf")) {
                        result &= loadFile(zipFile.getInputStream(entry));
                    }
                }
            } catch (IOException e) {
                LogUtil.e("LimitManager", "读取压缩包失败", e);
                result = false;
            } finally {
                IOUtils.closeZip(zipFile);
            }
        }
        return result;
    }

    /** ES：expansions 根目录下文件名含 lflist 且以 .conf 结尾的散文件 */
    private boolean loadExpansionLimitLooseFiles() {
        boolean result = true;
        for (File file : sortedExpansionFiles()) {
            if (file.isFile() && file.getName().contains("lflist") && file.getName().endsWith(".conf")) {
                result &= loadFile(file);
            }
        }
        return result;
    }

    /** expansions 根目录文件按名称升序，保证同名覆盖顺序稳定（靠后名优先） */
    private File[] sortedExpansionFiles() {
        File[] files = AppsSettings.get().getExpansionsPath().listFiles();
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return files;
    }

    /**
     * 从输入流加载配置文件数据，主要运用于读取压缩包的禁卡表
     *
     * @param inputStream 配置文件的输入流
     * @return 加载成功返回true
     */
    public boolean loadFile(InputStream inputStream) {

        InputStreamReader in = null;
        try {
            in = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
            BufferedReader reader = new BufferedReader(in);
            String line = null;
            String name = null;
            LimitList tmp = null;

            // 逐行读取配置文件内容
            while ((line = reader.readLine()) != null) {
                // 跳过注释行
                if (line.startsWith("#")) {
                    continue;
                }

                // 处理新的限制列表定义
                if (line.startsWith("!")) {
                    name = line.substring(1);
                    tmp = new LimitList(name);
                    if (name.toLowerCase().contains("genesys")) {
                        mGenesys_LimitLists.put(name, tmp);
                        if (!mGenesys_LimitNames.contains(name)) mGenesys_LimitNames.add(name);
                    } else {
                        mLimitLists.put(name, tmp);
                        if (!mLimitNames.contains(name)) mLimitNames.add(name);
                    }
                } else if (line.startsWith("$")) {
                    // 去掉$前缀并按空格分割
                    String[] words = line.substring(1).trim().split("[\t| ]+");
                    if (words[0].equals("genesys")) {//查询到genesys上限分值前缀识别文本
                        Integer creditLimit = toNumber(words[1]);  // 提取上限值（通常为100）并转换为整数
                        // 将creditType和creditLimit存储到LimitList对象中
                        if (tmp != null) {
                            tmp.addCreditLimit(creditLimit);
                        }
                    } else if (words[0].equals("__extra_score__") && words.length >= 2) {//GeneSys主卡组超40张后每张卡的积分上限加成（小数）
                        Double extraScore = toDouble(words[1]);
                        if (tmp != null && extraScore != null) {
                            tmp.addExtraScore(extraScore);
                        }
                    }
                } else if (tmp != null) {
                    // 解析限制项配置
                    String[] words = line.trim().split("[\t| ]+");
                    if (words.length >= 2) {
                        if (words[1].equals("$genesys")) {
                            tmp.addCredits(toNumber(words[0]), toNumber(words[2]));//保存genesys行的卡牌id和点数
                        } else {
                            int id = toNumber(words[0]);
                            int count = toNumber(words[1]);
                            // 根据count值添加不同类型的限制
                            switch (count) {
                                case 0:
                                    tmp.addForbidden(id);
                                    break;
                                case 1:
                                    tmp.addLimit(id);
                                    break;
                                case 2:
                                    tmp.addSemiLimit(id);
                                    break;
                            }
                        }
                    }

                }
            }
        } catch (Exception e) {
            Log.e("kk", "limit", e);
        } finally {
            IOUtils.close(inputStream);
            IOUtils.close(in);
        }

        // 更新限制列表计数
        mCount = mLimitLists.size();
        mGenesys_Count = mGenesys_LimitLists.size();
        mSnapshot = new Snapshot(this);
        return true;
    }


    /**
     * 解析限制卡配置文件lflist.conf的内容
     *
     * @param file
     * @return
     */
    public boolean loadFile(File file) {
        if (file.isDirectory() || !file.exists()) {
            return false;
        }
        InputStreamReader in = null;
        FileInputStream inputStream = null;
        try {
            inputStream = new FileInputStream(file);
            in = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
            BufferedReader reader = new BufferedReader(in);
            String line = null;
            String name = null;
            LimitList tmp = null;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("!")) {
                    name = line.substring(1);
                    tmp = new LimitList(name);
                    if (name.toLowerCase().contains("genesys")) {
                        mGenesys_LimitLists.put(name, tmp);
                        if (!mGenesys_LimitNames.contains(name)) mGenesys_LimitNames.add(name);
                    } else {
                        mLimitLists.put(name, tmp);
                        if (!mLimitNames.contains(name)) mLimitNames.add(name);
                    }
                } else if (line.startsWith("$")) {
                    // 去掉$前缀并按空格分割
                    String[] words = line.substring(1).trim().split("[\t| ]+");
                    if (words[0].equals("genesys")) {//查询到genesys上限分值前缀识别文本
                        Integer creditLimit = toNumber(words[1]);  // 提取上限值（通常为100）并转换为整数
                        // 将creditType和creditLimit存储到LimitList对象中
                        if (tmp != null) {
                            tmp.addCreditLimit(creditLimit);
                        }
                    } else if (words[0].equals("__extra_score__") && words.length >= 2) {//GeneSys主卡组超40张后每张卡的积分上限加成（小数）
                        Double extraScore = toDouble(words[1]);
                        if (tmp != null && extraScore != null) {
                            tmp.addExtraScore(extraScore);
                        }
                    }
                } else if (tmp != null) {
                    String[] words = line.trim().split("[\t| ]+");
                    if (words.length >= 2) {
                        if (words[1].equals("$genesys")) {
                            tmp.addCredits(toNumber(words[0]), toNumber(words[2]));//保存genesys行的卡牌id和点数
                        } else {
                            int id = toNumber(words[0]);
                            int count = toNumber(words[1]);
                            // 根据count值添加不同类型的限制
                            switch (count) {
                                case 0:
                                    tmp.addForbidden(id);
                                    break;
                                case 1:
                                    tmp.addLimit(id);
                                    break;
                                case 2:
                                    tmp.addSemiLimit(id);
                                    break;
                            }
                        }
                    }

                }
            }
        } catch (Exception e) {
            Log.e("kk", "limit", e);
        } finally {
            IOUtils.close(inputStream);
            IOUtils.close(in);
        }
        mCount = mLimitLists.size();
        mGenesys_Count = mGenesys_LimitLists.size();
        mSnapshot = new Snapshot(this);
        return true;
    }

    private int toNumber(String str) {
        int i = 0;
        try {
            if (str.startsWith("0x")) {
                i = Integer.parseInt(str.replace("0x", ""), 0x10);
            } else {
                i = Integer.parseInt(str);
            }
        } catch (Exception e) {

        }
        return i;
    }

    /**
     * 将字符串解析为double，解析失败返回null。
     * 用于解析"$__extra_score__ 0.3334"这类小数值。
     */
    private Double toDouble(String str) {
        try {
            return Double.parseDouble(str.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
