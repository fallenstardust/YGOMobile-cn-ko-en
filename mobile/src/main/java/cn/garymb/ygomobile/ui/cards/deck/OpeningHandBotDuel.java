package cn.garymb.ygomobile.ui.cards.deck;

import android.app.Activity;
import android.view.Gravity;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.BotUtil;
import ocgcore.data.Card;

/**
 * 模拟起手 → 人机测试的卡组侧工具：改序（把当前 5/6 张移到主卡组最开头）、
 * 悠悠人机命令行解析，以及“实验室：新游戏UI”开关的前置询问。
 */
public final class OpeningHandBotDuel {
    /** 用户规格指定的人机：悠悠（bot.conf 里的沙包 AI，锁剪刀时手牌/卡组由本地提供） */
    private static final String YOUYOU_NAME = "悠悠";
    /** bot.conf 里查不到时退回的固定命令行（Deck=MokeyMokey 为 WindBot 内置悠悠卡组） */
    private static final String YOUYOU_FALLBACK_COMMAND = "Name=悠悠 Deck=MokeyMokey Dialog=mokey.zh-CN";
    /** 对齐 menu_handler.cpp BUTTON_BOT_START：AI 只出剪刀 = 给 WindBot 追加 Hand=1 */
    private static final String ONLY_SCISSORS_ARG = " Hand=1";

    private OpeningHandBotDuel() {
    }

    /**
     * 取悠悠的人机命令行：优先读当前资源目录 bot.conf 的同名条目（跟随语言包），
     * 查不到（如非简中资源包没有该条目）时退回固定命令行。
     */
    public static String findYouyouBotCommand() {
        File conf = new File(AppsSettings.get().getResourcePath(), Constants.CORE_BOT_CONF_PATH);
        for (BotUtil.BotInfo bot : BotUtil.parseBotConfig(conf)) {
            if (YOUYOU_NAME.equals(bot.name) || YOUYOU_NAME.equals(bot.displayName)) {
                if (bot.command != null && !bot.command.isEmpty()) {
                    return withOnlyScissors(bot.command);
                }
            }
        }
        return withOnlyScissors(YOUYOU_FALLBACK_COMMAND);
    }

    /** 追加“AI 只出剪刀”参数（已带则不重复），使猜拳必胜、玩家可自选先后攻 */
    private static String withOnlyScissors(String command) {
        return command.contains("Hand=1") ? command : command + ONLY_SCISSORS_ARG;
    }

    /**
     * 把 picked 按展示顺序移动到主卡组最开头（保持组内顺序，其余卡片相对顺序不变）。
     *
     * <p>按卡号占位匹配而不是按对象移除：同一张卡的多张复制在内存里可能共用同一个
     * Card 实例，直接 remove 会把两张一起摘掉；这里用 used 位逐个占用原始下标。</p>
     */
    public static void moveSelectedToTop(DeckInfo state, List<Card> picked) {
        if (state == null || picked == null || picked.isEmpty()) return;
        List<Card> main = state.getMainCards();
        if (main.isEmpty()) return;
        boolean[] used = new boolean[main.size()];
        List<Integer> hitIndices = new ArrayList<>(picked.size());
        for (Card card : picked) {
            if (card == null) continue;
            for (int i = 0; i < main.size(); i++) {
                Card current = main.get(i);
                if (!used[i] && current != null && current.Code == card.Code) {
                    used[i] = true;
                    hitIndices.add(i);
                    break;
                }
            }
        }
        if (hitIndices.isEmpty()) return;
        List<Card> reordered = new ArrayList<>(main.size());
        for (int index : hitIndices) {
            reordered.add(main.get(index));
        }
        for (int i = 0; i < main.size(); i++) {
            if (!used[i]) {
                reordered.add(main.get(i));
            }
        }
        state.setMainCards(reordered);
    }

    /**
     * 人机测试只在新游戏UI（实验室：新游戏UI）下可用：未开启时先问一句，
     * 用户点“开启”则写回开关并继续 onReady，取消则什么都不做。
     */
    public static void ensureNativeGameUi(Activity activity, Runnable onReady) {
        if (AppsSettings.get().isNativeGameMode()) {
            onReady.run();
            return;
        }
        DialogPlus dialog = new DialogPlus(activity);
        dialog.setTitle(R.string.question);
        dialog.setMessage(R.string.opening_hand_enable_new_ui);
        dialog.setMessageGravity(Gravity.CENTER_HORIZONTAL);
        dialog.setLeftButtonText(R.string.enable);
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setLeftButtonListener((dlg, which) -> {
            dlg.dismiss();
            AppsSettings.get().setNativeGameMode(true);
            onReady.run();
        });
        dialog.setRightButtonListener((dlg, which) -> dlg.dismiss());
        dialog.show();
    }
}
