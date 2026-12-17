package cn.garymb.ygomobile.utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;

/** 人机卡组工具：按 bot.conf 显示名与房间禁卡表筛选 APK assets 内 data/windbot/Decks 的人机卡组，供大厅 /ai 列表与主机端召唤共用。 */
public final class AiDeckUtil {

    /** 人机卡组选项：displayName 为 bot.conf 感叹号行的人机名；deckName 为 bot.conf 的 Deck 原名（/ai 命令参数），空串表示“随机-不指定”。 */
    public static final class AiDeckOption {
        public final String displayName;
        public final String deckName;

        public AiDeckOption(String displayName, String deckName) {
            this.displayName = displayName;
            this.deckName = deckName;
        }
    }

    private static final String AI_DECK_PREFIX = "AI_";
    /** 卡组名尾部罗马数字归一表（Rank V ↔ Rank5、Level VIII ↔ Level8），与 Decks 文件名对齐。 */
    private static final String[][] ROMAN_NUMERALS = {
            {"viii", "8"}, {"vii", "7"}, {"iii", "3"}, {"ii", "2"},
            {"iv", "4"}, {"vi", "6"}, {"v", "5"}, {"i", "1"}
    };
    private static final Random RANDOM = new Random();

    private AiDeckUtil() {
    }

    /** 列举 assets 人机卡组目录下在 bot.conf 有感叹号人机名、且符合禁卡表的人机卡组（按显示名排序；无显示名的卡组不返回）。 */
    public static List<AiDeckOption> loadNamedCompliantDecks(File botConf, LimitList limitList) {
        List<AiDeckOption> result = new ArrayList<>();
        for (BotUtil.BotInfo bot : loadNamedCompliantBots(botConf, limitList)) {
            // 命令参数用 bot.conf 的 Deck 原名（如 Level VIII、Blue-Eyes），在线服务器按 bots.json 的 deck 字段匹配
            result.add(new AiDeckOption(bot.displayName, BotUtil.getCommandParam(bot.command, "Deck")));
        }
        return result;
    }

    /** 随机挑一个“有 bot.conf 人机名且符合禁卡表”的人机条目（主机端处理纯 /ai 用）；无可用返回 null。 */
    public static BotUtil.BotInfo pickRandomBot(File botConf, LimitList limitList) {
        List<BotUtil.BotInfo> bots = loadNamedCompliantBots(botConf, limitList);
        if (bots.isEmpty()) return null;
        return bots.get(RANDOM.nextInt(bots.size()));
    }

    /**
     * 解析 /ai 参数对应的人机条目（只考虑带 Deck= 的真实执行器条目）：
     * ① Deck 原名精确匹配（Level VIII）；② 显示名精确匹配（谜之剑士LV4-L8）；
     * ③ 昵称 Name= 精确匹配（谜之剑士LV4，多条命中时随机取一）；
     * ④ 兼容旧卡组文件名：规范化后比较（Level8→Level VIII、BlueEyes→Blue-Eyes 等）。
     * SELECT_DECKFILE 条目（如 P2-自选卡组）必须由上层选择卡组，聊天命令不提供卡组，必须排除。
     * 未命中返回 null，调用方不得再把未命中的参数直接当 Deck 传给 WindBot（会随机选执行器）。
     */
    public static BotUtil.BotInfo resolveBot(File botConf, String query) {
        if (query == null || query.isEmpty() || botConf == null || !botConf.isFile()) return null;
        List<BotUtil.BotInfo> bots = new ArrayList<>();
        for (BotUtil.BotInfo bot : BotUtil.parseBotConfig(botConf)) {
            String deck = BotUtil.getCommandParam(bot.command, "Deck");
            if (deck != null && !deck.isEmpty() && !bot.supportsDeckSelection) bots.add(bot);
        }
        // ① Deck 原名
        for (BotUtil.BotInfo bot : bots) {
            if (query.equals(BotUtil.getCommandParam(bot.command, "Deck"))) return bot;
        }
        // ② 显示名
        for (BotUtil.BotInfo bot : bots) {
            if (query.equals(bot.displayName)) return bot;
        }
        // ③ 昵称：可能命中多条（如 谜之剑士LV4 对应 5 条），随机取一
        List<BotUtil.BotInfo> matched = new ArrayList<>();
        for (BotUtil.BotInfo bot : bots) {
            if (query.equals(BotUtil.getCommandParam(bot.command, "Name"))) matched.add(bot);
        }
        // ④ 兼容旧卡组文件名：规范化去符号/大小写/罗马数字后匹配 Deck
        if (matched.isEmpty()) {
            String key = normalizeDeckKey(query);
            if (!key.isEmpty()) {
                for (BotUtil.BotInfo bot : bots) {
                    if (key.equals(normalizeDeckKey(BotUtil.getCommandParam(bot.command, "Deck")))) {
                        matched.add(bot);
                    }
                }
            }
        }
        return matched.isEmpty() ? null : matched.get(RANDOM.nextInt(matched.size()));
    }

    /** 按 lflist 哈希反查禁限表（常规表优先、其次 Genesys 表）；0/未收录/空表返回 null（无禁限）。 */
    public static LimitList resolveLimitList(int lflist) {
        if (lflist == 0) return null;
        LimitManager lm = DataManager.get().getLimitManager();
        if (lm == null) return null;
        String name = lm.getLimitNameByHash(lflist);
        LimitList list = name != null ? lm.getLimit(name) : null;
        if (list == null) {
            name = lm.getGenesysLimitNameByHash(lflist);
            list = name != null ? lm.getGenesysLimit(name) : null;
        }
        if (list != null && list.getCodeList().isEmpty()) return null;
        return list;
    }

    /** 列举 assets 人机卡组目录下在 bot.conf 有感叹号人机名、且符合禁卡表的人机条目（按显示名排序）。 */
    private static List<BotUtil.BotInfo> loadNamedCompliantBots(File botConf, LimitList limitList) {
        List<BotUtil.BotInfo> result = new ArrayList<>();
        Map<String, BotUtil.BotInfo> botsByDeckKey = loadBotsByDeckKey(botConf);
        for (String ydkPath : listAssetYdkPaths()) {
            String deckName = toDeckName(ydkPath);
            if (deckName.isEmpty()) continue;
            BotUtil.BotInfo bot = botsByDeckKey.get(normalizeDeckKey(deckName));
            // 用户要求：bot.conf 中没有感叹号人机名的对应卡组不加入列表
            if (bot == null || bot.displayName == null || bot.displayName.isEmpty()) continue;
            if (limitList != null && !isDeckCompliant(ydkPath, limitList)) continue;
            result.add(bot);
        }
        result.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.displayName, b.displayName));
        return result;
    }

    /** 当前人机卡组在 assets 内的全部 ydk 虚拟路径（data/windbot/Decks 目录）。 */
    private static List<String> listAssetYdkPaths() {
        List<String> paths = new ArrayList<>();
        String virtualDir = AppsSettings.get().getAiDeckDir();
        if (!DeckUtil.isAssetVirtualPath(virtualDir)) {
            return paths;
        }
        String assetDir = DeckUtil.assetPathOf(virtualDir);
        String sep = assetDir.endsWith("/") ? "" : "/";
        for (String name : DeckUtil.listAssetYdkFileNames(virtualDir)) {
            paths.add(DeckUtil.assetVirtualPath(assetDir + sep + name));
        }
        return paths;
    }

    /** 从运行时 bot.conf（随资料语言复制）建立“规范化 Deck 名 → 人机条目”映射。 */
    private static Map<String, BotUtil.BotInfo> loadBotsByDeckKey(File botConf) {
        Map<String, BotUtil.BotInfo> bots = new HashMap<>();
        if (botConf == null || !botConf.isFile()) return bots;
        for (BotUtil.BotInfo bot : BotUtil.parseBotConfig(botConf)) {
            String deckName = BotUtil.getCommandParam(bot.command, "Deck");
            if (deckName == null || deckName.isEmpty()
                    || bot.supportsDeckSelection
                    || bot.displayName == null || bot.displayName.isEmpty()) continue;
            String key = normalizeDeckKey(deckName);
            if (!key.isEmpty() && !bots.containsKey(key)) {
                bots.put(key, bot);
            }
        }
        return bots;
    }

    /** 卡组名规范化：去非字母数字并小写，尾部罗马数字转阿拉伯数字（Rank V→rank5、Level VIII→level8）。 */
    private static String normalizeDeckKey(String name) {
        String key = name.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-z]", "");
        for (String[] roman : ROMAN_NUMERALS) {
            String token = roman[0];
            if (key.endsWith(token) && key.length() > token.length()
                    && Character.isLetter(key.charAt(key.length() - token.length() - 1))) {
                key = key.substring(0, key.length() - token.length()) + roman[1];
                break;
            }
        }
        return key;
    }

    /** ydk 文件名去掉扩展名与 AI_ 前缀，得到卡组文件基名。 */
    private static String toDeckName(String ydkPath) {
        String fileName = DeckUtil.ydkFileName(ydkPath);
        String baseName = fileName.toLowerCase(Locale.ROOT).endsWith(Constants.YDK_FILE_EX)
                ? fileName.substring(0, fileName.length() - Constants.YDK_FILE_EX.length()) : fileName;
        return baseName.startsWith(AI_DECK_PREFIX) ? baseName.substring(AI_DECK_PREFIX.length()) : baseName;
    }

    /** 卡组是否满足禁卡表：按主/额外/副卡组合并计数，逐卡检查禁/限/准限张数（人机 ydk 直读 assets）。 */
    private static boolean isDeckCompliant(String ydkPath, LimitList limitList) {
        CardManager cardManager = DataManager.get().getCardManager();
        // 卡数据尚未就绪时不作为不符合禁卡表的依据
        if (cardManager == null) return true;
        Map<Integer, Integer> counts = new HashMap<>();
        InputStream inputStream = null;
        try {
            inputStream = DeckUtil.openYdk(ydkPath);
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
                int code;
                try {
                    code = Integer.parseInt(line);
                } catch (NumberFormatException e) {
                    continue;
                }
                Card card = cardManager.getCard(code);
                // 卡数据未收录时不作为不符合禁卡表的依据
                if (card == null || card.Code == 0) continue;
                int count = counts.merge(card.getGameCode(), 1, Integer::sum);
                if (count > maxAllowed(card, limitList)) return false;
            }
        } catch (Exception e) {
            return false;
        } finally {
            IOUtils.close(inputStream);
        }
        return true;
    }

    private static int maxAllowed(Card card, LimitList limitList) {
        if (limitList.check(card, LimitType.Forbidden)) return 0;
        if (limitList.check(card, LimitType.Limit)) return 1;
        if (limitList.check(card, LimitType.SemiLimit)) return 2;
        return Constants.CARD_MAX_COUNT;
    }
}
