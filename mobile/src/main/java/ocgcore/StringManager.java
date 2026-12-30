package ocgcore;

import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;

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
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.StringUtils;
import ocgcore.data.CardSet;
import ocgcore.enums.CardAttribute;
import ocgcore.enums.CardCategory;
import ocgcore.enums.CardOt;
import ocgcore.enums.CardRace;
import ocgcore.enums.CardType;
import ocgcore.enums.LimitType;

public class StringManager implements Closeable {
    private static final String PRE_SYSTEM = "!system";
    private static final String PRE_SETNAME = "!setname";
    /** strings.conf "#counters" 段（对齐 data_manager.cpp ReadStringConfLine 的 "!counter %x %240[^\n]"） */
    private static final String PRE_COUNTER = "!counter";
    /** strings.conf "!victory %x" 段（对齐 data_manager.cpp ReadStringConfLine 的 _victoryStrings） */
    private static final String PRE_VICTORY = "!victory";
    // volatile 引用：load 在临时实例完整构建后一次性替换，旧容器发布后不再原地修改
    private volatile SparseArray<String> mSystem = new SparseArray<>();
    private volatile SparseArray<String> mCounter = new SparseArray<>();
    private volatile SparseArray<String> mVictory = new SparseArray<>();
    private volatile List<CardSet> mCardSets = new ArrayList<>();

    public StringManager() {

    }

    @Override
    public void close() {
        mSystem = new SparseArray<>();
        mCounter = new SparseArray<>();
        mVictory = new SparseArray<>();
        mCardSets = new ArrayList<>();
    }

    /**
     * 统一优先级：ES(expansions 散 strings.conf) > EZ(expansions 卡包内 strings conf)
     * > RS(资源目录 strings.conf) > A(assets 内置)。
     * 逐条 put 后写覆盖，因此按 低→高 顺序调用各来源；调整优先级只需调整下面的调用顺序。
     */
    public synchronized boolean load() {
        StringManager tmp = new StringManager();
        boolean assetOk = tmp.loadMainFromAssets();          // A
        boolean localOk = tmp.loadMainFromLocal();           // RS
        boolean packOk = true;
        boolean expansionOk = true;
        if (AppsSettings.get().isReadExpansions()) {
            packOk = tmp.loadExpansionsArchivesStrings();    // EZ
            expansionOk = tmp.loadExpansionsLooseStrings();  // ES
        }
        mSystem = tmp.mSystem;
        mCounter = tmp.mCounter;
        mVictory = tmp.mVictory;
        mCardSets = tmp.mCardSets;
        return (assetOk || localOk) && packOk && expansionOk;
    }

    /** A：assets 里当前资料语言的 strings.conf */
    private boolean loadMainFromAssets() {
        try {
            App app = App.get();
            if (app == null) return false;
            String assetPath = MultiLangData.assetPrefixForMain() + Constants.ASSETS_PATH
                    + "conf/" + Constants.CORE_STRING_PATH;
            InputStream in = app.getAssets().open(assetPath);
            return loadFile(in);
        } catch (Throwable e) {
            Log.w("StringManager", "load asset strings.conf failed", e);
            return false;
        }
    }

    /** RS：资源目录下的 strings.conf */
    private boolean loadMainFromLocal() {
        File stringFile = new File(AppsSettings.get().getResourcePath(), Constants.CORE_STRING_PATH);
        return loadFile(stringFile.getAbsolutePath());
    }

    /** EZ：expansions 下卡包内名字含 string 的 conf（按文件名升序，靠后名包后加载覆盖） */
    private boolean loadExpansionsArchivesStrings() {
        boolean result = true;
        File[] files = AppsSettings.get().getExpansionFiles();
        if (files == null) return true;
        for (File file : files) {
            ZipFile zipFile = null;
            try {
                zipFile = new ZipFile(file.getAbsoluteFile(), "GBK");
                Enumeration<ZipEntry> entries = zipFile.getEntries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.isDirectory() && entry.getName().contains("string") && entry.getName().endsWith(".conf")) {
                        result &= loadFile(zipFile.getInputStream(entry));
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
                result = false;
            } finally {
                IOUtils.closeZip(zipFile);
            }
        }
        return result;
    }

    /** ES：expansions 根目录的 strings.conf */
    private boolean loadExpansionsLooseStrings() {
        File stringFile = new File(AppsSettings.get().getExpansionsPath(), Constants.CORE_STRING_PATH);
        return loadFile(stringFile.getAbsolutePath());
    }

    public boolean loadFile(InputStream inputStream) {

        InputStreamReader in = null;
        try {
            in = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
            BufferedReader reader = new BufferedReader(in);
            String line;
            while ((line = reader.readLine()) != null) {
                parseConfLine(line);
            }
        } catch (Exception e) {

        } finally {
            IOUtils.close(inputStream);
            IOUtils.close(in);
        }
        Collections.sort(mCardSets, CardSet.NAME_ASC);
        return true;
    }

    public boolean loadFile(String path) {
        if (path == null || path.length() == 0) {
            return false;
        }
        File file = new File(path);
        if (file.isDirectory() || !file.exists()) {
            return false;
        }
        InputStreamReader in = null;
        FileInputStream inputStream = null;
        try {
            inputStream = new FileInputStream(file);
            in = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
            BufferedReader reader = new BufferedReader(in);
            String line;
            while ((line = reader.readLine()) != null) {
                parseConfLine(line);
            }
        } catch (Exception e) {

        } finally {
            IOUtils.close(inputStream);
            IOUtils.close(in);
        }
        Collections.sort(mCardSets, CardSet.NAME_ASC);
        return true;
    }

    /**
     * 解析 strings.conf 单行，支持 !system / !setname / !counter 三种前缀
     * （原先只认前两种，"!counter 0x1 魔力指示物" 被整段跳过，导致 GetCounterName 无数据）
     */
    private void parseConfLine(String line) {
        if (line.startsWith("#") || (!line.startsWith(PRE_SYSTEM) && !line.startsWith(PRE_SETNAME)
                && !line.startsWith(PRE_COUNTER) && !line.startsWith(PRE_VICTORY))) {
            return;
        }
        // 最多切分为3段，保留文本中的空格（韩/英/日等非中文语言的文本包含空格）
        String[] words = line.split("[\t ]+", 3);
        if (words.length < 3) {
            return;
        }
        // 文本只取第一个制表符之前的部分（制表符后为日文注释等内容），名字内部空格保留
        String text = words[2];
        int tabIndex = text.indexOf('\t');
        if (tabIndex >= 0) {
            text = text.substring(0, tabIndex);
        }
        text = text.trim();
        int id = (int) toNumber(words[1]);
        if (PRE_SETNAME.equals(words[0])) {
            CardSet cardSet = new CardSet(id, text);
            int i = mCardSets.indexOf(cardSet);
            if (i >= 0) {
                mCardSets.get(i).setName(cardSet.getName());
            } else {
                mCardSets.add(cardSet);
            }
        } else if (PRE_COUNTER.equals(words[0])) {
            mCounter.put(id, text);
        } else if (PRE_VICTORY.equals(words[0])) {
            mVictory.put(id, text);
        } else {
            mSystem.put(id, text);
        }
    }

    public SparseArray<String> getSystem() {
        return mSystem;
    }

    public List<CardSet> getCardSets() {
        List<CardSet> cardSets = mCardSets;
        return new ArrayList<>(cardSets);
    }

    public String getSetName(long key) {
        //方法入口保存局部引用，避免 indexOf 与 get 之间后台重载替换列表导致越界
        List<CardSet> cardSets = mCardSets;
        CardSet cardSet = new CardSet(key, null);
        int i = cardSets.indexOf(cardSet);
        if (i >= 0) {
            return cardSets.get(i).getName();
        }
        return String.format("0x%x", key);
    }

    public long getSetCode(String key, boolean fuzzy) {
        List<CardSet> cardSets = mCardSets;
        for (int i = 0; i < cardSets.size(); i++) {
            CardSet cardSet = cardSets.get(i);
            String[] setNames = cardSet.getName().split("\\|");
            if (fuzzy) {
                if (setNames[0].contains(key)) {
                    return cardSet.getCode();
                }
            } else {
                if (setNames[0].equalsIgnoreCase(key)) {
                    return cardSet.getCode();
                }
            }

        }
        return 0;
    }

    /**
     * @param index 索引
     * @param def   默认值
     */
    public String getSystemString(Integer index, String def) {
        if (index <= 0) {
            return def;
        }
        try {
            SparseArray<String> system = mSystem;
            String str = system.get(index);
            if (TextUtils.isEmpty(str)) {
                return def;
            }
            return StringUtils.toDBC(str);
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * 指示物名，对齐 data_manager.cpp DataManager::GetCounterName。
     * counter_type 的 0x1000 位表示"公开指示物"，conf 未必逐条列出，未命中时回退低 12 位再查一次。
     */
    public String getCounterName(int code, String def) {
        try {
            SparseArray<String> counter = mCounter;
            String str = counter.get(code);
            if (TextUtils.isEmpty(str) && (code & 0x1000) != 0) {
                str = counter.get(code & 0xfff);
            }
            if (TextUtils.isEmpty(str)) {
                return def;
            }
            return StringUtils.toDBC(str);
        } catch (Exception e) {
            return def;
        }
    }

    /**
     * 胜利原因文本，对齐 data_manager.cpp DataManager::GetVictoryString（strings.conf "!victory %x" 段）。
     * MSG_WIN 的 reason 字节即为 code：0x0 投降、0x1 LP 归零、0x2 无卡可抽、0x3 超时、0x4 断线，
     * 0x10 起为各类效果胜利（Exodia / 终局倒计时 / 威尼米纳加 等）。
     */
    public String getVictoryString(int code, String def) {
        try {
            SparseArray<String> victory = mVictory;
            String str = victory.get(code);
            if (TextUtils.isEmpty(str)) {
                return def;
            }
            return StringUtils.toDBC(str);
        } catch (Exception e) {
            return def;
        }
    }

    public String getLimitString(long id) {
        LimitType value = LimitType.valueOf(id);
        if (value == null) {
            return String.valueOf(id);
        }
        return getSystemString(value.getLanguageIndex(), value.name());
    }

    public String getTypeString(long id) {
        CardType value = CardType.valueOf(id);
        if (value == null) {
            return String.valueOf(id);
        }
        return getSystemString(value.getLanguageIndex(), value.name());
    }

    /**
     * 属性码是位域（ocgcore common.h ATTRIBUTE_*：地0x1 水0x2 炎0x4 风0x8 光0x10 暗0x20 神0x40，
     * ATTRIBUTES_COUNT=7），双属性卡（混沌士兵类）与被效果追加属性的卡，通讯里下发的就是多比特合值；
     * {@link CardAttribute#valueOf(long)} 按整值匹配必然落空，旧写法于是直接把合值的十进制数字
     * 当文字显示（用户反馈的「只显示了数字」）。现按 data_manager.cpp FormatAttribute 的口径逐位展开。
     */
    public String getAttributeString(long id) {
        CardAttribute value = CardAttribute.valueOf(id);
        if (value != null) {
            return getSystemString(value.getLanguageIndex(), value.name());
        }
        String flags = joinFlagStrings(id, STRING_ID_ATTRIBUTE, ATTRIBUTES_COUNT);
        return flags != null ? flags : String.valueOf(id);
    }

    /**
     * 种族码同为位域（RACE_*，共 RACES_COUNT=26 位，系统串 1020+i）：被效果改变/附加种族的卡
     * 下发多比特合值，旧写法 valueOf 失配后直接回显 {@code 0x…} 原值（与属性同型问题），现按
     * data_manager.cpp FormatRace 逐位展开并以 '|' 连接。
     */
    public String getRaceString(long id) {
        CardRace value = CardRace.valueOf(id);
        if (value != null) {
            return getSystemString(value.getLanguageIndex(), value.name());
        }
        String flags = joinFlagStrings(id, STRING_ID_RACE, RACES_COUNT);
        return flags != null ? flags : String.format("0x%x", id);
    }

    /** ocgcore strings.conf 系统串分段：属性 1010..1016（7 位）、种族 1020..1045（26 位），
     *  与 data_manager.h 的 STRING_ID_ATTRIBUTE / STRING_ID_RACE 及 common.h 的
     *  ATTRIBUTES_COUNT / RACES_COUNT 同值；CardAttribute/CardRace 枚举的 lang_index 已是同一偏移 */
    private static final int STRING_ID_ATTRIBUTE = 1010;
    private static final int ATTRIBUTES_COUNT = 7;
    private static final int STRING_ID_RACE = 1020;
    private static final int RACES_COUNT = 26;

    /**
     * 位域逐位展开（对齐 data_manager.cpp FormatAttribute/FormatRace）：第 i 位命中即接
     * {@code baseId + i} 系统串，多段以 '|' 连接；一个都没命中返回 null，由调用方按原口径
     * 回显数值（不返回空串，免得调用方的判空口径分叉把属性行整行抹掉）。
     */
    private String joinFlagStrings(long bits, int baseId, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if ((bits & (0x1L << i)) == 0) continue;
            if (sb.length() > 0) sb.append('|');
            sb.append(getSystemString(baseId + i, ""));
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    /**
     * 根据OT值获取对应的字符串表示
     *
     * @param ot   OT值，用于标识卡片类型
     * @param full 是否返回完整的OT字符串组合，如果为true则返回所有匹配的OT类型的组合字符串；如果为false则返回单个OT类型的字符串
     * @return 对应的字符串表示，如果无法找到对应类型则返回OT值的字符串形式
     */
    public String getOtString(int ot, boolean full) {
        // 当不需要完整模式或OT值为0时，直接返回单个OT类型的字符串表示
        if (!full || ot == 0) {
            CardOt value = CardOt.valueOf(ot);
            if (value == null) {
                return String.valueOf(ot);
            }
            return getSystemString(value.getLanguageIndex(), value.name());
        }

        // 构建完整模式下的OT类型组合字符串
        StringBuilder stringBuilder = new StringBuilder();
        boolean first = true;
        for (CardOt _ot : CardOt.values()) {
            if (_ot.getId() == CardOt.NO_EXCLUSIVE.getId())
                continue;
            if ((_ot.getId() & ot) != 0) {
                if (first) {
                    first = false;
                } else {
                    stringBuilder.append("|");
                }
                stringBuilder.append(getSystemString(_ot.getLanguageIndex(), _ot.name()));
            }
        }
        return stringBuilder.toString();
    }

    public String getCategoryString(long id) {
        CardCategory value = CardCategory.valueOf(id);
        if (value == null) {
            return String.valueOf(id);
        }
        return getSystemString(value.getLanguageIndex(), value.name());
    }

    private long toNumber(String str) {
        long i = 0;
        try {
            if (str.startsWith("0x")) {
                i = Long.parseLong(str.replace("0x", ""), 0x10);
            } else {
                i = Long.parseLong(str);
            }
        } catch (Exception e) {

        }
        return i;
    }
}
