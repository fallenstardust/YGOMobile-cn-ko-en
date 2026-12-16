package cn.garymb.ygomobile.utils;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import ocgcore.MultiLangData;

/**
 * 人机对战工具类
 * 负责解析 bot.conf 配置文件
 */
public class BotUtil {
    private static final String TAG = "BotUtil";

    /**
     * 人机信息数据类
     */
    public static class BotInfo {
        public String displayName;              // 显示名称（!后面的内容）
        public String name;                     // AI内部名称
        public String command;                  // 命令字符串
        public String description;              // 描述
        public String flags;                    // 标志
        public int aiLevel;                     // AI等级
        public boolean supportsDeckSelection;   // 是否支持选择卡组
        // 各 master rule 支持位（对齐 game.h BotInfo 与 game.cpp RefreshBot L1966-1973）：
        // bot.conf 行尾标志 SUPPORT_MASTER_RULE_3 / SUPPORT_NEW_MASTER_RULE / SUPPORT_MASTER_RULE_2020
        public boolean supportsMasterRule3;
        public boolean supportsNewMasterRule;
        public boolean supportsMasterRule2020;

        /**
         * 该人机是否支持指定 duel_rule（协议 HostInfo.duel_rule，1..5）。
         * bot.conf 只声明 3/4/5 三档的 SUPPORT_* 位，大师规则(1)与大师规则2(2) 无人可玩，
         * 因此一律返回 false；人机页的规则下拉也据此只给 3/4/5（对齐桌面 cbBotRule 三档）。
         */
        public boolean supportsDuelRule(int duelRule) {
            switch (duelRule) {
                case 3:
                    return supportsMasterRule3;
                case 4:
                    return supportsNewMasterRule;
                case 5:
                    return supportsMasterRule2020;
                default:
                    return false;
            }
        }

        @Override
        public String toString() {
            return displayName != null ? displayName : (name != null ? name : "Unknown");
        }
    }

    /**
     * 从 bot.conf 命令行取参数值：Key=Value，值可为单引号包裹的含空格文本
     * （如 Name='Mystic Swordsman LV4'）；未找到返回 null。
     */
    public static String getCommandParam(String command, String key) {
        if (command == null || key == null || key.isEmpty()) return null;
        Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(key) + "=('([^']*)'|(\\S+))")
                .matcher(command);
        if (!matcher.find()) return null;
        return matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
    }

    /**
     * 解析 bot.conf 配置文件
     *
     * @param configFile bot.conf 文件
     * @return AI列表
     */
    public static List<BotInfo> parseBotConfig(File configFile) {
        if (configFile == null || !configFile.exists()) {
            Log.w(TAG, "Bot config file not found: " + (configFile != null ? configFile.getAbsolutePath() : "null"));
            return new ArrayList<>();
        }
        try (BufferedReader reader = new BufferedReader(new FileReader(configFile))) {
            return parseBotConfig(reader);
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse bot config", e);
            return new ArrayList<>();
        }
    }

    /** assets 中当前资料语言 bot.conf 的路径（"data/conf/bot.conf" 或 "en/data/conf/bot.conf"） */
    public static String assetBotConfPath() {
        return MultiLangData.assetPrefixForMain() + Constants.ASSETS_PATH
                + "conf/" + Constants.CORE_BOT_CONF_PATH;
    }

    /**
     * 从 assets 读取当前资料语言的 bot.conf（用户规格：新游戏UI 的 bot.conf 直接读 assets，
     * 不依赖 files/ygocore/bot.conf）；assets 读不到时回退本地文件。
     */
    public static List<BotInfo> parseBotConfigFromAssets() {
        App app = App.get();
        if (app != null) {
            try (InputStream in = app.getAssets().open(assetBotConfPath());
                 BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                return parseBotConfig(reader);
            } catch (Throwable e) {
                Log.w(TAG, "Failed to read asset bot.conf, fallback local", e);
            }
        }
        return parseBotConfig(new File(AppsSettings.get().getResourcePath(), Constants.CORE_BOT_CONF_PATH));
    }

    /**
     * assets 的 bot.conf 物化到缓存后的文件（供需要 File 的既有工具：人机卡组禁卡表筛选、
     * WindBot 初始化等）；物化失败回退本地 files/ygocore/bot.conf。
     */
    public static File getAssetBotConfFile() {
        App app = App.get();
        if (app != null) {
            File out = new File(app.getCacheDir(), "bot_asset.conf");
            try {
                MultiLangData.copyAssetToFile(app, assetBotConfPath(), out);
                return out;
            } catch (Throwable e) {
                Log.w(TAG, "materialize asset bot.conf failed, fallback local", e);
            }
        }
        return new File(AppsSettings.get().getResourcePath(), Constants.CORE_BOT_CONF_PATH);
    }

    /** bot.conf 行解析（本地 File 与 assets 流两条入口共用） */
    private static List<BotInfo> parseBotConfig(BufferedReader reader) {
        List<BotInfo> botList = new ArrayList<>();
        try {
            String line;
            BotInfo currentBot = null;

            while ((line = reader.readLine()) != null) {
                line = line.trim();

                // 跳过空行和注释
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }

                // AI名称行
                if (line.startsWith("!")) {
                    if (currentBot != null) {
                        botList.add(currentBot);
                    }
                    currentBot = new BotInfo();
                    currentBot.displayName = line.substring(1).trim();
                    continue;
                }

                if (currentBot == null) continue;

                // 命令行（包含=的行）
                if (line.contains("=")) {
                    currentBot.command = line;
                    // 尝试从命令中提取 name（统一走 getCommandParam，支持单引号包裹的含空格昵称）
                    String name = getCommandParam(line, "Name");
                    if (name != null) {
                        currentBot.name = name;
                    }
                    continue;
                }

                // 描述行
                if (currentBot.description == null || currentBot.description.isEmpty()) {
                    currentBot.description = line;
                    continue;
                }

                // 标志行
                if (line.contains("SUPPORT_") || line.contains("SELECT_DECKFILE") ||
                        line.contains("AI_LV")) {
                    currentBot.flags = line;
                    currentBot.supportsDeckSelection = line.contains("SELECT_DECKFILE");
                    // master rule 支持位：与 game.cpp RefreshBot 的 strstr 判定同口径
                    currentBot.supportsMasterRule3 = line.contains("SUPPORT_MASTER_RULE_3");
                    currentBot.supportsNewMasterRule = line.contains("SUPPORT_NEW_MASTER_RULE");
                    currentBot.supportsMasterRule2020 = line.contains("SUPPORT_MASTER_RULE_2020");

                    // 提取AI等级
                    if (line.contains("AI_LV1")) currentBot.aiLevel = 1;
                    else if (line.contains("AI_LV2")) currentBot.aiLevel = 2;
                    else if (line.contains("AI_LV3")) currentBot.aiLevel = 3;
                    else if (line.contains("AI_LV4")) currentBot.aiLevel = 4;
                    else if (line.contains("AI_WILD")) currentBot.aiLevel = 5;
                    else if (line.contains("AI_ANTI_META")) currentBot.aiLevel = 6;
                }
            }

            // 添加最后一个AI
            if (currentBot != null) {
                botList.add(currentBot);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse bot config", e);
        }

        Log.i(TAG, "Loaded " + botList.size() + " bots from config");
        return botList;
    }
}