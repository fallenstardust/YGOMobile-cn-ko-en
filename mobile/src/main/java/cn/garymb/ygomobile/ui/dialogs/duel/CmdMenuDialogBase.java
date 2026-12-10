package cn.garymb.ygomobile.ui.dialogs.duel;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.data.Card;
import ocgcore.enums.CardType;

/**
 * Card command menu, base layer of the split inheritance chain
 * (CmdMenuDialogBase <- CmdMenuDialog). Owns the system-string index
 * constants and shared popup state, the cmdFlag-driven menu builders,
 * the pile / view / activate card-list dialogs, the option dialogs and
 * the protocol response encoders. The original constructor body lives
 * here under the base name so every final field keeps its finality.
 */
abstract class CmdMenuDialogBase {

    protected static final int MENU_WIDTH_DP = 120;

    /** 命令上下文（与 GameFieldController.CMD_CONTEXT_* 保持同值） */
    public static final int CMD_CONTEXT_IDLE = 1;
    public static final int CMD_CONTEXT_BATTLE = 2;
    public static final int CMD_CONTEXT_CHAIN = 3;

    /** 系统字符串索引（对应 strings.conf #actions 段，与 gframe wCmdMenu 按钮文本一致） */
    protected static final int SYS_ACTIVATE = 1150;    // 发动
    protected static final int SYS_SUMMON = 1151;      // 召唤
    protected static final int SYS_SPSUMMON = 1152;    // 特殊召唤
    protected static final int SYS_SET = 1153;         // 盖放
    protected static final int SYS_FLIP = 1154;        // 反转召唤
    protected static final int SYS_TO_DEFENSE = 1155;  // 守备表示
    protected static final int SYS_TO_ATTACK = 1156;   // 攻击表示
    protected static final int SYS_ATTACK = 1157;      // 攻击
    protected static final int SYS_SET_MONSTER = 1159; // 怪兽卡设置到魔陷区
    protected static final int SYS_RESET = 1162;       // 表示重置(Reset Effect)
    protected static final int SYS_OPERATION = 1161;   // 效果处理（gframe btnOperation，game.cpp L979）
    protected static final int SYS_SHOW_LIST = 1158;   // 查看列表（对齐 game.cpp btnShowList）
    protected static final int SYS_SELECT_OPTION = 555;// 请选择一项
    protected static final int SYS_SELECT_MONSTER = 509;// 选择怪兽（对齐 event_handler.cpp BUTTON_CMD_SPSUMMON list_command 标题）

    /** client_field.h EDESC_*：duelclient.cpp L2120-2121 连锁项 flag 分流 */
    protected static final int EDESC_OPERATION = 0x1;  // 继续（不弹发动菜单）
    protected static final int EDESC_RESET = 0x2;      // 表示重置（走 btnReset）

    /** 「查看列表」入口：文字取系统字符串 1158（对齐 gframe game.cpp btnShowList），
     *  排列在发动/特殊召唤下方（对齐 event_handler.cpp ShowMenu 中 btnShowList 的固定槽位） */
    protected String viewListText() {
        return sysString(SYS_SHOW_LIST, "查看列表");
    }

    // 位置卡片列表的三种模式（查看 / 发动 / 特殊召唤）
    protected static final int MODE_VIEW = 0;
    protected static final int MODE_ACTIVATE = 1;
    protected static final int MODE_SPSUMMON = 2;
    protected static final int LOC_MZONE = 0x04;
    protected static final int LOC_OVERLAY = 0x80;
    /** 手卡（ocgcore LOCATION_HAND）：手卡灵摆怪兽「发动」确认闸门按此区域判定 */
    protected static final int LOC_HAND = 0x02;

    /**
     * 「灵摆刻度放置」效果的系统字符串索引：脚本 procedure.lua 的 Auxiliary.EnablePendulumAttribute
     * 为手卡灵摆怪兽注册的放置效果固定 SetDescription(1160)（strings.conf「在灵摆区域发动」）。
     * 通讯报文只带 desc、不带效果类型，故只能按这个 desc 把手卡灵摆怪兽的刻度放置项与怪兽效果项分开。
     */
    protected static final int SYS_PENDULUM_PLACE = 1160;

    protected final YGOProActivity activity;
    protected final PopupWindow popupWindow;
    protected final View contentView;
    protected final LinearLayout layoutItems;
    /** 本次 dismiss 是否由菜单项动作触发：点菜单项关闭不收起状态标签，
     *  点菜单以外位置关闭则联动隐藏（视同「点击卡片以外的位置」） */
    protected boolean dismissedByAction;
    /** 单卡命令菜单（非堆叠/超量入口）：按 card.cmdFlag 逐条构建可执行命令 */
    protected void buildCardCommandMenu(ClientCard card, GameEngine engine, int cmdContext,
                                      List<String> options, List<Runnable> actions) {
        int flag = card.cmdFlag;
        boolean idlePhase = (cmdContext == CMD_CONTEXT_IDLE);

        String activateText = sysString(SYS_ACTIVATE);

        // 卡片有多个可发动效果时也只生成一个「发动」按钮，按钮文字仅取系统字符串 1150，
        // 不再拼接该卡的脚本提示文字；点击后用 OptionDialog 列出各效果文字供选择。
        // 对齐 event_handler.cpp BUTTON_CMD_ACTIVATE L501-538：
        //   flag & EDESC_OPERATION → continue（由「继续/放弃」链路处理）
        //   select_options.size()==1 时直接应答，否则 command_card = menu_card; ShowSelectOption()
        List<GameEngine.CmdCardInfo> activateList = new ArrayList<>();
        if ((flag & GameEngine.COMMAND_ACTIVATE) != 0) {
            for (GameEngine.CmdCardInfo info : engine.activatableCards) {
                if (info.card != card) continue;
                if ((info.flag & EDESC_OPERATION) != 0) continue;
                if ((info.flag & EDESC_RESET) != 0) continue;
                activateList.add(info);
            }
        }
        if (!activateList.isEmpty()) {
            // 用户规格「单独灵摆刻度发动按钮」：开关开启时，手卡灵摆怪兽的刻度放置单独成一个按钮，
            // 与怪兽效果互不干扰——两者都能发动时各占一个按钮，不再借 OptionDialog 二选一。
            // 拆分依据只有 desc（见 SYS_PENDULUM_PLACE）；未开开关或非手卡灵摆怪兽时保持原有单按钮行为
            List<GameEngine.CmdCardInfo> pendulumList = new ArrayList<>();
            List<GameEngine.CmdCardInfo> monsterList = activateList;
            if (isPendulumButtonEnabled() && isHandPendulumActivate(card, cmdContext)) {
                monsterList = new ArrayList<>();
                for (GameEngine.CmdCardInfo info : activateList) {
                    if (isPendulumPlaceEntry(info)) {
                        pendulumList.add(info);
                    } else {
                        monsterList.add(info);
                    }
                }
            }
            if (!pendulumList.isEmpty()) {
                // 刻度放置：点一下直接宣告（经 showActivateOptions 走单条即发应答的路径，
                // 决斗设置「召唤、盖放、灵摆发动前询问」开启时仍先弹确认）
                options.add(activity.getString(R.string.cmd_pendulum_activate));
                final List<GameEngine.CmdCardInfo> pendulumChosen = pendulumList;
                actions.add(() -> showActivateOptions(cmdContext, pendulumChosen));
            }
            if (!monsterList.isEmpty()) {
                // 刻度放置按钮同时在场时把「发动」改称「怪兽效果发动」以示区别，否则沿用「发动」
                options.add(pendulumList.isEmpty() ? activateText
                        : activity.getString(R.string.cmd_activate_monster_effect));
                final List<GameEngine.CmdCardInfo> chosen = monsterList;
                actions.add(() -> showActivateOptions(cmdContext, chosen));
            }
        }

        // duelclient.cpp L2121 / event_handler.cpp BUTTON_CMD_RESET L501-538：
        // EDESC_RESET 项只由「表示重置」处理，Java 无 COMMAND_RESET 标记，故单独收集，避免无处可点导致通讯卡住
        List<GameEngine.CmdCardInfo> resetList = new ArrayList<>();
        if ((flag & GameEngine.COMMAND_ACTIVATE) != 0) {
            for (GameEngine.CmdCardInfo info : engine.activatableCards) {
                if (info.card != card) continue;
                if ((info.flag & EDESC_RESET) == 0) continue;
                resetList.add(info);
            }
        }
        if (!resetList.isEmpty()) {
            options.add(sysString(SYS_RESET, "表示重置"));
            final List<GameEngine.CmdCardInfo> chosen = resetList;
            actions.add(() -> showActivateOptions(cmdContext, chosen));
        }

        if ((flag & GameEngine.COMMAND_ATTACK) != 0) {
            int idx = findCmdIndex(engine.attackableCards, card);
            if (idx >= 0) {
                options.add(sysString(SYS_ATTACK));
                final int attackIdx = idx;
                // 点击「攻击宣言」瞬间即把攻击者写入 selectAttacking：覆盖「CMD 应答 → 玩家选攻击对象 →
                // 服务端下发 MSG_ATTACK」这段时间窗口，让 CardOverlayRenderer 立刻抑制该卡上的
                // attack.png 浮动箭头（对齐用户反馈：绿色攻击弧动画出现时 attack 箭头须同步隐藏）。
                // MSG_ATTACK 到达后由 DuelEventHandler.onAttack 无缝接续，转入 arcAttacker 后清零。
                final ClientCard atkCard = card;
                actions.add(() -> {
                    engine.field.selectAttacking = atkCard;
                    activity.sendResponseInt((attackIdx << 16) + 1);
                });
            }
        }

        if (idlePhase) {
            if ((flag & GameEngine.COMMAND_SUMMON) != 0) {
                int idx = findCmdIndex(engine.summonableCards, card);
                if (idx >= 0) {
                    options.add(sysString(SYS_SUMMON));
                    final int summonIdx = idx;
                    // 应答编码 summonIdx<<16。上级召唤（当前等级 >4）点下去先进入解放选卡，
                    // 那一步本就可中断，不再二次询问；4 星及以下的召唤一击即终态，才过确认闸门
                    actions.add(() -> {
                        if (needsTribute(card)) {
                            activity.sendResponseInt(summonIdx << 16);
                        } else {
                            confirmAndSend(R.string.ask_cmd_summon_confirm, card, summonIdx << 16);
                        }
                    });
                }
            }

            if ((flag & GameEngine.COMMAND_SPSUMMON) != 0) {
                int idx = findCmdIndex(engine.spsummonableCards, card);
                if (idx >= 0) {
                    options.add(sysString(SYS_SPSUMMON));
                    final int spIdx = idx;
                    actions.add(() -> activity.sendResponseInt((spIdx << 16) + 1));
                }
            }

            if ((flag & GameEngine.COMMAND_REPOS) != 0) {
                int idx = findCmdIndex(engine.reposableCards, card);
                if (idx >= 0) {
                    int stringId;
                    if ((card.position & 0xA) != 0) {
                        stringId = SYS_FLIP;
                    } else if (card.isAttack()) {
                        stringId = SYS_TO_DEFENSE;
                    } else {
                        stringId = SYS_TO_ATTACK;
                    }
                    options.add(sysString(stringId));
                    final int reposIdx = idx;
                    actions.add(() -> activity.sendResponseInt((reposIdx << 16) + 2));
                }
            }

            if ((flag & GameEngine.COMMAND_MSET) != 0) {
                int idx = findCmdIndex(engine.msetableCards, card);
                if (idx >= 0) {
                    options.add(sysString(SYS_SET));
                    final int msetIdx = idx;
                    // 怪兽盖放：应答 (msetableCards索引<<16)+3 一击即终态，一律过确认闸门
                    actions.add(() -> confirmAndSend(R.string.ask_cmd_set_confirm, card, (msetIdx << 16) + 3));
                }
            }

            if ((flag & GameEngine.COMMAND_SSET) != 0) {
                int idx = findCmdIndex(engine.ssetableCards, card);
                if (idx >= 0) {
                    boolean isMonster = (card.type & CardType.Monster.getId()) != 0;
                    options.add(sysString(isMonster ? SYS_SET_MONSTER : SYS_SET));
                    final int ssetIdx = idx;
                    // 只速攻魔法的盖过确认闸门：速攻盖下去当回合还能再发动，误盖直接亏一次节奏；
                    // 普通魔法/陷阱盖放与「怪兽盖到魔陷区」按用户口径不加询问。
                    // 编码不变，仍 (ssetableCards索引<<16)+4
                    final boolean quickPlay = (card.type & CardType.QuickPlay.getId()) != 0;
                    actions.add(() -> {
                        if (quickPlay) {
                            confirmAndSend(R.string.ask_cmd_set_confirm, card, (ssetIdx << 16) + 4);
                        } else {
                            activity.sendResponseInt((ssetIdx << 16) + 4);
                        }
                    });
                }
            }
        }
    }
    /**
     * 主阶段命令的确认闸门（对应决斗设置「主阶段命令前询问」，键 chkAskIdleCmd）。
     * 覆盖范围：非上级召唤的通常召唤、怪兽盖放、速攻魔法盖放、手卡灵摆怪兽发动——这几条都是
     * 点一下就向 MSG_SELECT_IDLECMD 发出终态应答、没有任何可中断中间步骤的动作，触屏误触代价
     * 远高于鼠标，故统一先问一句。
     * <p>「是」执行 onConfirm，「否」与关窗一律不做任何应答——通讯仍停在 IDLECMD，玩家可改选
     * 别的命令或直接切阶段（与 gframe 点「否」只收询问窗一致）。
     * <p>不复刻 PC ask_mset 的待发应答全局变量：那份 {@code current_mset_param} 从不清零，
     * 之后任何一次在 IDLECMD 下点「是」都会把旧命令的应答重发一遍；这里用闭包捕获，一次性且不可复用。
     */
    protected void confirmIdleCommand(int messageResId, ClientCard card, Runnable onConfirm) {
        AppsSettings settings = AppsSettings.get();
        // 主键缺省时继承老键 chkAskMSet（该开关由「仅盖放」拓宽而来），与设置页的读法保持一致
        if (settings.getIntSettings("chkAskIdleCmd", settings.getIntSettings("chkAskMSet", 0)) != 1) {
            onConfirm.run();
            return;
        }
        int code = card != null ? card.code : 0;
        String cardName = code > 0 ? DataManager.get().getName(code) : "";
        String confirm = activity.getString(messageResId, cardName);
        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        if (code > 0) {
            //卡名按类型着色并在左侧带出卡图（与是/否询问窗其它入口一致）
            dialog.setMessageWithCardName(confirm, code, cardName).setCardCode(code);
        } else {
            dialog.setMessage(confirm);
        }
        dialog.asYesNo()
                .setSwapButtonPositions(settings.getIntSettings("swapButtonPositions", 0) == 1)
                .setPositiveButton(v -> onConfirm.run())
                .setNegativeButton(v -> {
                    // 否：不发任何应答，等玩家在本阶段另做操作
                })
                .setCenterInView(activity.findViewById(R.id.layout_game_right))
                .show();
    }

    /** 确认闸门 + 直接发出 IDLECMD 应答（召唤 / 盖放两条一次性命令用） */
    protected void confirmAndSend(int messageResId, ClientCard card, int responseParam) {
        confirmIdleCommand(messageResId, card, () -> activity.sendResponseInt(responseParam));
    }

    /**
     * 堆叠区 / 超量怪兽入口的「位置命令」菜单。
     * 发动 / 特殊召唤 → 列出该位置对应可操作卡片，单击即向通讯发送对应响应进入下一步；
     * 「查看列表」统一排列在发动/特殊召唤下方，列出该位置全部卡片。
     * <p>非堆叠区（场上持超量素材的怪兽）不走整堆聚合口径：那里每条命令都属于被点的同一张卡，
     * 必须与无素材卡共用 {@link #buildCardCommandMenu}（发动 / 表示重置 / 攻击 / 召唤 / 特殊召唤 /
     * <b>变更表示形式</b> / 盖放），之后追加「查看列表」入口。对齐 event_handler.cpp L1344-1348 的
     * {@code command_flag = clicked_card->cmdFlag; if(clicked_card->overlayed.size())
     * command_flag |= COMMAND_LIST;}——桌面版两者是并列的按钮槽，谁也不顶掉谁。
     * 修复：持素材且本回合可变更表示形式的超量怪兽，点下去只有「查看列表」而不出
     * 「攻击表示 / 守备表示 / 反转召唤」按钮（旧写法把带素材的卡整体改走本菜单，
     * 而本菜单从未收集 {@code COMMAND_REPOS}，旧补丁只补了「攻击」，同样漏了表示形式）。
     */
    protected void buildPositionMenu(ClientCard card, GameEngine engine, int cmdContext,
                                   List<String> options, List<Runnable> actions) {
        if (!isPileLocation(card.location)) {
            buildCardCommandMenu(card, engine, cmdContext, options, actions);
            if (!card.overlayed.isEmpty()) {
                options.add(viewListText());
                actions.add(() -> showViewList(card, engine));
            }
            return;
        }

        List<GameEngine.CmdCardInfo> actList = matchCmdCards(engine.activatableCards, card);
        if (actList.isEmpty()) {
            // 整堆聚合兜底：主判据要求可发动项与点击卡的控制者/区域一致；若活卡对象的控制者
            // 字段与点击侧不一致（占位卡重建、视角翻转等），整堆会失配而菜单只剩「查看列表」——
            // 桌面版对堆叠区一律按整堆 cmdFlag 聚合（event_handler.cpp L1375-1384），任一张
            // 可发动就出「发动」，故此处改按「堆内有带 COMMAND_ACTIVATE 的卡」+ 同区域关联回取
            actList = matchPileAggregate(engine.activatableCards, engine.getField(), card);
        }
        if (!actList.isEmpty()) {
            if (isPileLocation(card.location)) {
                // 堆叠区（墓地/除外/卡组/额外）点「发动」：始终先弹该区所有可发动卡片的列表，
                // 单击某张卡后再按该卡可发动效果数分流（单效果直接应答、多效果弹 OptionDialog 选效果），
                // 对齐 gframe event_handler.cpp BUTTON_CMD_ACTIVATE 的 list_command 分支（L539-585）
                // → ShowSelectCard 选卡 → BUTTON_CARD_*（list_command==COMMAND_ACTIVATE）选效果。
                options.add(sysString(SYS_ACTIVATE));
                final List<GameEngine.CmdCardInfo> infos = actList;
                actions.add(() -> showPileActivateList(card, cmdContext, infos));
            } else if (allSameCard(actList)) {
                // 场上单张卡（如带素材的超量怪兽）的多个可发动效果：用 OptionDialog 列出各效果脚本提示文字，
                // 而不是用 CardDisplayDialog 显示多张相同卡图（视觉上无法区分发动的是哪个效果）。
                final List<GameEngine.CmdCardInfo> chosen = filterActivatable(actList);
                if (!chosen.isEmpty()) {
                    options.add(sysString(SYS_ACTIVATE));
                    actions.add(() -> showActivateOptions(cmdContext, chosen));
                }
            } else {
                options.add(sysString(SYS_ACTIVATE));
                final List<GameEngine.CmdCardInfo> infos = actList;
                actions.add(() -> showCmdList(card, engine, cmdContext, infos, MODE_ACTIVATE));
            }
        }

        final List<GameEngine.CmdCardInfo> spList = matchCmdCards(engine.spsummonableCards, card);
        if (!spList.isEmpty()) {
            options.add(sysString(SYS_SPSUMMON));
            // 对齐 event_handler.cpp BUTTON_CMD_SPSUMMON 的 list_command 分支（L628-665）：
            // 堆叠区（卡组/墓地/除外/额外）点「特殊召唤」始终以「选择怪兽」列表弹窗
            // 列出该区所有可特殊召唤的卡供玩家逐个点选，即使只有一张也要展示列表，
            // 不能走 allSameCard→showOptionListForMode 的直接应答捷径（否则点特殊召唤无任何列表出现）。
            final List<GameEngine.CmdCardInfo> chosen = spList;
            actions.add(() -> showCmdList(card, engine, cmdContext, chosen, MODE_SPSUMMON));
        }

        // 堆叠区的「查看列表」固定收尾于命令之后
        options.add(viewListText());
        actions.add(() -> showViewList(card, engine));
    }
    /** 堆叠区「发动」的整堆聚合兜底（对齐 event_handler.cpp L1375-1384：点击额外/墓地/除外等
     *  堆叠区时把整堆每张卡的 cmdFlag 聚合，任一张可发动就出「发动」）。
     *  <p>与 {@link #matchCmdCards} 的区别：后者要求可发动记录与点击卡的控制者一致；本方法只按
     *  区域关联，且先用「堆内确有 COMMAND_ACTIVATE 标记」作闸门，覆盖控制者字段不一致或活卡
     *  对象被重建后整堆失配、菜单只剩「查看列表」的情形（残局对方额外卡组的表侧卡发动即此）。
     */
    protected static List<GameEngine.CmdCardInfo> matchPileAggregate(List<GameEngine.CmdCardInfo> src,
                                                                    GameField field, ClientCard pileCard) {
        List<GameEngine.CmdCardInfo> out = new ArrayList<>();
        if (src == null || field == null || pileCard == null) return out;
        boolean anyActivatable = false;
        List<ClientCard> list = field.players[pileCard.controler & 1].getLocationList(pileCard.location);
        if (list != null) {
            for (ClientCard c : list) {
                if (c != null && (c.cmdFlag & GameEngine.COMMAND_ACTIVATE) != 0) {
                    anyActivatable = true;
                    break;
                }
            }
        }
        if (!anyActivatable) return out;
        for (GameEngine.CmdCardInfo info : src) {
            ClientCard c = info.card;
            if (c == null || c.location != pileCard.location) continue;
            out.add(info);
        }
        return out;
    }
    /** 是否列表中全部命令项都属于同一张卡（多则同卡多效果，少则堆叠区不同卡） */
    protected static boolean allSameCard(List<GameEngine.CmdCardInfo> infos) {
        if (infos.size() <= 1) return true;
        ClientCard c0 = infos.get(0).card;
        for (GameEngine.CmdCardInfo info : infos) {
            if (info.card != c0) return false;
        }
        return true;
    }

    /** 过滤掉 EDESC_OPERATION / EDESC_RESET 项（与 buildCardCommandMenu 发动收集口径一致） */
    protected static List<GameEngine.CmdCardInfo> filterActivatable(List<GameEngine.CmdCardInfo> src) {
        List<GameEngine.CmdCardInfo> out = new ArrayList<>();
        for (GameEngine.CmdCardInfo info : src) {
            if ((info.flag & EDESC_OPERATION) != 0) continue;
            if ((info.flag & EDESC_RESET) != 0) continue;
            out.add(info);
        }
        return out;
    }

    /** 过滤出与被点位置匹配的命令卡：超量怪兽按格序列匹配，堆叠区匹配整堆（controler+location） */
    protected static List<GameEngine.CmdCardInfo> matchCmdCards(List<GameEngine.CmdCardInfo> src,
                                                              ClientCard card) {
        List<GameEngine.CmdCardInfo> out = new ArrayList<>();
        if (src == null) return out;
        boolean mzone = (card.location == LOC_MZONE);
        for (GameEngine.CmdCardInfo info : src) {
            ClientCard c = info.card;
            if (c == null) continue;
            if (c.controler != card.controler || c.location != card.location) continue;
            if (mzone && c.sequence != card.sequence) continue;
            out.add(info);
        }
        return out;
    }
    /** 查看列表：超量怪兽 → 其素材；堆叠区 → 该区全部卡片。
     *  回放态卡组/额外直接从录像头部（ReplayReader 解出的双方全部卡片 code）构造列表，
     *  不依赖实况 ClientCard 是否已回填；墓地/除外等动态区实况卡码为 0（里侧移动）时用
     *  前卡码 chain_code 兜底。实时决斗/观战不受影响（getReplayZoneCodes 非回放态返回 null）。 */
    protected void showViewList(ClientCard card, GameEngine engine) {
        GameField field = engine.getField();
        List<CardDisplayDialog.CardItem> items = new ArrayList<>();
        String title;
        final GameEngine eng = engine;
        final int obsCtrl = card.controler;
        final int obsLoc = card.location;
        final boolean obsIsXyz = (card.location == LOC_MZONE && !card.overlayed.isEmpty());
        final int obsHostSeq = obsIsXyz ? card.sequence : -1;
        if (obsIsXyz) {
            for (int i = 0; i < card.overlayed.size(); i++) {
                ClientCard m = card.overlayed.get(i);
                if (m == null) continue;
                items.add(new CardDisplayDialog.CardItem(m.code, card.controler, LOC_OVERLAY, card.sequence, i));
            }
            title = sidePrefix(card.controler) + "超量素材";
        } else if (field != null) {
            List<Integer> auth = eng.getReplayZoneCodes(obsCtrl, obsLoc);
            if (auth != null && !auth.isEmpty()) {
                for (int i = 0; i < auth.size(); i++) {
                    Integer code = auth.get(i);
                    items.add(new CardDisplayDialog.CardItem(code == null ? 0 : code,
                            obsCtrl, obsLoc, i, 0));
                }
            } else {
                List<ClientCard> list = field.players[card.controler].getLocationList(card.location);
                if (list != null) {
                    for (ClientCard c : list) {
                        if (c == null) continue;
                        // 回放态里侧移动实况卡码可为 0：用前卡码 chain_code 兜底；实况不兜底保持原行为
                        int code = c.code != 0 ? c.code : (eng.replayMode ? c.chain_code : 0);
                        // 除外区里侧表示的卡携带半部呼吸卡背标记（见 CardDisplayDialog.markFacedown）
                        items.add(new CardDisplayDialog.CardItem(code, card.controler, card.location, c.sequence, 0,
                                card.location == 0x20 && !c.isFaceUp()));
                    }
                }
            }
            title = sidePrefix(card.controler) + pileName(card.location);
        } else {
            title = viewListText();
        }
        final GameField liveField = field;
        CardDisplayDialog.CardItemSupplier supplier = null;
        // 超量素材判定收紧为「在怪兽区且确实带着素材」：旧写法只要 location==MZONE 就走素材分支，
        // 于无素材的普通怪兽会列出一张不存在的「超量素材」空表；现在这类卡落到下面的整区列表，
        // 使「等待行动中」态点场上任意卡都能列得出它所在区域（见 CmdMenuDialog 的等待态收口）。
        // 实时刷新供体对所有区域都给：两个分支（素材/整区）各自取数，旧写法只给堆叠四区与素材卡，
        // 手卡/魔陷区列表不会随通讯刷新。
        if (liveField != null) {
            supplier = () -> {
                List<CardDisplayDialog.CardItem> fresh = new ArrayList<>();
                if (obsIsXyz) {
                    ClientCard host = liveField.getCard(obsCtrl & 1, LOC_MZONE, obsHostSeq);
                    if (host != null) {
                        for (int i = 0; i < host.overlayed.size(); i++) {
                            ClientCard m = host.overlayed.get(i);
                            if (m == null) continue;
                            fresh.add(new CardDisplayDialog.CardItem(m.code, obsCtrl, LOC_OVERLAY, obsHostSeq, i));
                        }
                    }
                } else {
                    List<Integer> auth = eng.getReplayZoneCodes(obsCtrl, obsLoc);
                    if (auth != null && !auth.isEmpty()) {
                        for (int i = 0; i < auth.size(); i++) {
                            Integer code = auth.get(i);
                            fresh.add(new CardDisplayDialog.CardItem(code == null ? 0 : code,
                                    obsCtrl, obsLoc, i, 0));
                        }
                        return fresh;
                    }
                    List<ClientCard> list = liveField.players[obsCtrl & 1].getLocationList(obsLoc);
                    if (list != null) {
                        for (ClientCard c : list) {
                            if (c == null) continue;
                            int code = c.code != 0 ? c.code : (eng.replayMode ? c.chain_code : 0);
                            // 与初始 items 同源：除外区里侧卡实时刷新时保持呼吸卡背标记
                            fresh.add(new CardDisplayDialog.CardItem(code, obsCtrl, obsLoc, c.sequence, 0,
                                    obsLoc == 0x20 && !c.isFaceUp()));
                        }
                    }
                }
                return fresh;
            };
        }
        showCardListDialog(title, items, null, MODE_VIEW, 0, engine, supplier);
    }
    /** 回放态点击堆叠区：不经命令菜单，直接弹该区卡片正面列表（含实时刷新），
     *  与菜单内「查看」共用实现（card.controler / card.location 均为视角侧口径） */
    public void showPileViewList(ClientCard card, GameEngine engine) {
        showViewList(card, engine);
    }
    /** 堆叠区判断：卡组 0x01 / 墓地 0x10 / 除外 0x20 / 额外 0x40（与 GameFieldController.onCardClick isPile 同口径） */
    protected static boolean isPileLocation(int location) {
        return location == 0x01 || location == 0x10 || location == 0x20 || location == 0x40;
    }
    /** 发动 / 特殊召唤列表：单击对应卡片即向通讯发送响应 */
    protected void showCmdList(ClientCard card, GameEngine engine, int cmdContext,
                             List<GameEngine.CmdCardInfo> infos, int mode) {
        // 按卡去重保序：gframe sort+unique 语义，同一卡多条命令只展示一次
        Map<ClientCard, List<GameEngine.CmdCardInfo>> byCard =
                new LinkedHashMap<>();
        for (GameEngine.CmdCardInfo info : infos) {
            if (info.card == null) continue;
            List<GameEngine.CmdCardInfo> list = byCard.get(info.card);
            if (list == null) {
                list = new ArrayList<>();
                byCard.put(info.card, list);
            }
            list.add(info);
        }
        List<CardDisplayDialog.CardItem> items = new ArrayList<>();
        final List<List<GameEngine.CmdCardInfo>> cardIndices = new ArrayList<>();
        for (Map.Entry<ClientCard, List<GameEngine.CmdCardInfo>> e : byCard.entrySet()) {
            ClientCard c = e.getKey();
            int code = c.code;
            // 优先使用第一条记录的 code（如从额外卡组特殊召唤时由引擎指定码值）
            for (GameEngine.CmdCardInfo info : e.getValue()) {
                if (info.code != 0) { code = info.code; break; }
            }
            int loc = c.location;
            int seq = c.sequence;
            items.add(new CardDisplayDialog.CardItem(code, card.controler, loc, seq, 0));
            cardIndices.add(e.getValue());
        }
        if (items.isEmpty()) return;
        // 特殊召唤列表标题对齐 gframe「选择怪兽」(509)；发动列表沿用「发动」(1150)
        String title = (mode == MODE_SPSUMMON)
                ? sysString(SYS_SELECT_MONSTER, "选择怪兽") : sysString(SYS_ACTIVATE);
        showCmdListDialog(title, items, cardIndices, mode, cmdContext, engine);
    }
    /**
     * 堆叠区「发动」列表：弹出该区所有可发动卡片（按卡去重），单击某张卡后按该卡可发动效果数分流——
     * 单效果直接应答、多效果弹 OptionDialog 列出各效果脚本提示文字供选择。
     * 对齐 gframe event_handler.cpp BUTTON_CMD_ACTIVATE 的 list_command 分支
     *（ShowSelectCard 列卡 → BUTTON_CARD_* 选卡 → 单效果 SetResponseI / 多效果 ShowSelectOption）。
     */
    protected void showPileActivateList(ClientCard card, int cmdContext,
                                       List<GameEngine.CmdCardInfo> infos) {
        Map<ClientCard, List<GameEngine.CmdCardInfo>> byCard =
                new LinkedHashMap<>();
        for (GameEngine.CmdCardInfo info : infos) {
            if (info.card == null) continue;
            List<GameEngine.CmdCardInfo> list = byCard.get(info.card);
            if (list == null) {
                list = new ArrayList<>();
                byCard.put(info.card, list);
            }
            list.add(info);
        }
        List<CardDisplayDialog.CardItem> items = new ArrayList<>();
        final List<List<GameEngine.CmdCardInfo>> cardEffects = new ArrayList<>();
        for (Map.Entry<ClientCard, List<GameEngine.CmdCardInfo>> e : byCard.entrySet()) {
            ClientCard c = e.getKey();
            int code = c.code;
            for (GameEngine.CmdCardInfo info : e.getValue()) {
                if (info.code != 0) { code = info.code; break; }
            }
            items.add(new CardDisplayDialog.CardItem(code, card.controler, c.location, c.sequence, 0));
            cardEffects.add(filterActivatable(e.getValue()));
        }
        if (items.isEmpty()) return;
        ImageLoader loader = activity.getImageLoader();
        CardDetailPanel panel = activity.getCardDetailPanel();
        final CardDisplayDialog dialog = new CardDisplayDialog(activity, loader);
        if (panel != null) panel.setCardDisplayDialog(dialog);
        dialog.setTitle(sysString(SYS_ACTIVATE))
                .setCards(items)
                .setLocalPlayer(0)
                .setControlerProtocolSide(false)
                .setCardClickListener(item -> {
                    int pos = items.indexOf(item);
                    dialog.dismiss();
                    if (pos < 0 || pos >= cardEffects.size()) return;
                    List<GameEngine.CmdCardInfo> effects = cardEffects.get(pos);
                    if (effects.size() == 1) {
                        sendCmdResponse(MODE_ACTIVATE, cmdContext, effects.get(0).index);
                    } else if (effects.size() > 1) {
                        showActivateOptions(cmdContext, effects);
                    }
                })
                .setOnDismissListener(() -> {
                    if (panel != null) panel.setCardDisplayDialog(null);
                });
        dialog.show();
    }
    /**
     * 效果处理选卡列表（对齐 gframe BUTTON_CMD_ACTIVATE case POSITION_HINT L567-584：
     * selectable_cards = conti_cards 去重 → ShowSelectCard(is_continuous)，列表标题取 1161）：
     * 单击某张卡 → 在 engine.activatableCards 中收集该卡的 EDESC_OPERATION 项
     *（对应 L822-832：list_command==COMMAND_OPERATION 时仅保留 OPERATION 项），
     * 单效果直接应答、多效果弹 OptionDialog 选效果，应答编码按上下文分流（L833-841，
     * 复用 {@link #sendCmdResponse}：idle=(idx<<16)+5 / battle=idx<<16 / chain=idx）。
     */
    protected void showContiOperationList(GameEngine engine, int cmdContext) {
        GameField field = engine.getField();
        if (field == null) return;
        // 去重保序（gframe sort+unique：同一卡的多个待处理效果在列表中只占一张卡位）
        List<ClientCard> uniq = new ArrayList<>();
        for (ClientCard c : field.contiCards) {
            if (c != null && !uniq.contains(c)) uniq.add(c);
        }
        List<CardDisplayDialog.CardItem> items = new ArrayList<>();
        for (ClientCard c : uniq) {
            int code = c.code != 0 ? c.code : c.chain_code;
            items.add(new CardDisplayDialog.CardItem(code, c.controler, c.location, c.sequence, 0));
        }
        if (items.isEmpty()) return;
        ImageLoader loader = activity.getImageLoader();
        CardDetailPanel panel = activity.getCardDetailPanel();
        final CardDisplayDialog dialog = new CardDisplayDialog(activity, loader);
        if (panel != null) panel.setCardDisplayDialog(dialog);
        dialog.setTitle(sysString(SYS_OPERATION, "效果处理"))
                .setCards(items)
                .setLocalPlayer(0)
                .setControlerProtocolSide(false)
                .setCardClickListener(item -> {
                    int pos = items.indexOf(item);
                    dialog.dismiss();
                    if (pos < 0 || pos >= uniq.size()) return;
                    ClientCard card = uniq.get(pos);
                    List<GameEngine.CmdCardInfo> ops = new ArrayList<>();
                    for (GameEngine.CmdCardInfo info : engine.activatableCards) {
                        if (info.card == card && (info.flag & EDESC_OPERATION) != 0) ops.add(info);
                    }
                    if (ops.size() == 1) {
                        sendCmdResponse(MODE_ACTIVATE, cmdContext, ops.get(0).index);
                    } else if (ops.size() > 1) {
                        showActivateOptions(cmdContext, ops);
                    }
                })
                .setOnDismissListener(() -> {
                    if (panel != null) panel.setCardDisplayDialog(null);
                });
        dialog.show();
    }
    /**
     * 发动：单条直接应答，多条弹 OptionDialog 列出各效果脚本提示文字
     *（对齐 client_field.cpp ShowSelectOption + event_handler.cpp BUTTON_OPTION → SetResponseSelectedOption）。
     * <p>手卡灵摆怪兽的刻度放置项在这里先过确认闸门：单效果时本方法会一路直发应答，
     * 玩家点一下就已完成宣告并把怪兽压进灵摆区，没有任何可中断的中间步骤。
     * 开了「单独灵摆刻度发动按钮」后闸门只盖「灵摆区域发动」按钮（列表里含放置项），
     * 「怪兽效果发动」不带放置项、直接按效果数分流。
     */
    protected void showActivateOptions(int cmdContext, List<GameEngine.CmdCardInfo> infos) {
        ClientCard card = (infos == null || infos.isEmpty()) ? null : infos.get(0).card;
        // 确认闸门只针对刻度放置本身：单独按钮模式下怪兽效果按钮送进来的是滤掉放置项的列表，
        // 不应再被「在灵摆区域发动？」拦住；未拆分的旧路径两者同列，仍按整卡询问一次
        if (isHandPendulumActivate(card, cmdContext) && containsPendulumPlace(infos)) {
            confirmIdleCommand(R.string.ask_cmd_pendulum_confirm, card,
                    () -> showOptionListForMode(cmdContext, infos, MODE_ACTIVATE));
            return;
        }
        showOptionListForMode(cmdContext, infos, MODE_ACTIVATE);
    }

    /** 决斗设置「单独灵摆刻度发动按钮」（键 chkPendulumActivateBtn）是否开启 */
    protected static boolean isPendulumButtonEnabled() {
        return AppsSettings.get().getIntSettings("chkPendulumActivateBtn", 0) == 1;
    }

    /** 该条可发动记录是否为脚本注册的「灵摆刻度放置」项（desc 恒取系统字符串 1160） */
    protected static boolean isPendulumPlaceEntry(GameEngine.CmdCardInfo info) {
        return info != null && info.desc == SYS_PENDULUM_PLACE;
    }

    /** 这批可发动记录里是否含「灵摆刻度放置」项 */
    protected static boolean containsPendulumPlace(List<GameEngine.CmdCardInfo> infos) {
        if (infos == null) return false;
        for (GameEngine.CmdCardInfo info : infos) {
            if (isPendulumPlaceEntry(info)) return true;
        }
        return false;
    }

    /**
     * 手卡灵摆怪兽的「发动」：仅主阶段、卡在手卡、同时具有 怪兽+灵摆 类型才算。
     * 灵摆效果是起动效果（咒速1），只可能在 MSG_SELECT_IDLECMD 下出现；连锁上下文一律不拦，
     * 以免「否」之后把玩家挡在连锁选择之外（连锁窗口的取消另有「取消操作」链路负责）。
     */
    protected static boolean isHandPendulumActivate(ClientCard card, int cmdContext) {
        if (card == null || cmdContext != CMD_CONTEXT_IDLE) return false;
        if (card.location != LOC_HAND) return false;
        return (card.type & CardType.Monster.getId()) != 0
                && (card.type & CardType.Pendulum.getId()) != 0;
    }

    /**
     * 通常召唤是否需要解放（判定「上级召唤」）：取当前等级（受等级变动效果影响，与核心结算同源），
     * 手卡未回填等级时回退卡表打印等级；两者都取不到（0）时按需要解放处理——宁可少问一次，
     * 也不给上级召唤套上双窗。
     * <p>已知局限：场上存在「解放不要」类适用效果（如王虎）时，高等级怪兽的通常召唤在这里仍被
     * 当作上级召唤而不询问；客户端拿不到核心的召唤费用，无法进一步校正。
     */
    protected static boolean needsTribute(ClientCard card) {
        if (card == null) return true;
        int lv = card.level & 0xff;
        if (lv == 0) {
            Card cdb = DataManager.get().getCardManager().getCard(card.code);
            lv = cdb == null ? 0 : cdb.getStar() & 0xff;
        }
        return lv <= 0 || lv > 4;
    }

    /**
     * 单卡多命令（发动 / 特殊召唤）选择：仅 1 项直接应答，多项弹 OptionDialog 列出各效果
     * 脚本提示文字供选择；应答编码统一走 sendCmdResponse(mode, …)（与单卡菜单一致）。
     */
    protected void showOptionListForMode(int cmdContext, List<GameEngine.CmdCardInfo> infos, int mode) {
        if (infos == null || infos.isEmpty()) return;
        if (infos.size() == 1) {
            sendCmdResponse(mode, cmdContext, infos.get(0).index);
            return;
        }
        String fallback = sysString(mode == MODE_SPSUMMON ? SYS_SPSUMMON : SYS_ACTIVATE);
        List<String> texts = new ArrayList<>();
        for (GameEngine.CmdCardInfo info : infos) {
            texts.add(info.desc > 0 ? DataManager.get().getDesc(info.desc, fallback) : fallback);
        }
        final List<GameEngine.CmdCardInfo> targets = infos;
        new OptionDialog(activity)
                .setTitle(sysString(SYS_SELECT_OPTION, "请选择一项"))
                .setOptions(texts)
                .setOnOptionSelectedListener(index -> {
                    if (index >= 0 && index < targets.size()) {
                        sendCmdResponse(mode, cmdContext, targets.get(index).index);
                    }
                })
                .show();
    }
    /**
     * 构建并弹出 CardDisplayDialog：单击 → 命令模式发送响应；
     * 按下即在 CardDetailPanel 显示详情、按住悬浮显示通讯状态标签（由 CardDisplayDialog 内部接管）。
     */
    protected void showCardListDialog(String title, List<CardDisplayDialog.CardItem> items,
                                    List<Integer> indices, int mode, int cmdContext, GameEngine engine) {
        showCardListDialog(title, items, indices, mode, cmdContext, engine, null);
    }

    protected void showCardListDialog(String title, List<CardDisplayDialog.CardItem> items,
                                    List<Integer> indices, int mode, int cmdContext, GameEngine engine,
                                    CardDisplayDialog.CardItemSupplier liveSupplier) {
        if (items == null || items.isEmpty()) return;
        ImageLoader loader = activity.getImageLoader();
        CardDetailPanel panel = activity.getCardDetailPanel();
        final CardDisplayDialog dialog = new CardDisplayDialog(activity, loader);
        if (panel != null) panel.setCardDisplayDialog(dialog);
        dialog.setTitle(title)
                .setCards(items)
                .setLocalPlayer(0)   // item.controler 已是视角侧（0=我方）
                .setControlerProtocolSide(false)
                .setCardClickListener(item -> {
                    if (mode == MODE_VIEW) {
                        activity.showCardInfoPanel(clientCardFromItem(item));
                    } else {
                        int pos = items.indexOf(item);
                        if (pos >= 0 && indices != null && pos < indices.size()) {
                            sendCmdResponse(mode, cmdContext, indices.get(pos));
                        }
                        dialog.dismiss();
                    }
                })
                .setOnDismissListener(() -> {
                    if (panel != null) panel.setCardDisplayDialog(null);
                });
        if (liveSupplier != null) dialog.observeLive(liveSupplier);
        dialog.show();
    }
    /**
     * 按卡去重后的特殊召唤/发动列表：一张卡对应多条命令时，点击后按多效果选项分流
     */
    protected void showCmdListDialog(String title, List<CardDisplayDialog.CardItem> items,
                                   List<List<GameEngine.CmdCardInfo>> cardInfos, int mode, int cmdContext, GameEngine engine) {
        if (items == null || items.isEmpty()) return;
        ImageLoader loader = activity.getImageLoader();
        CardDetailPanel panel = activity.getCardDetailPanel();
        final CardDisplayDialog dialog = new CardDisplayDialog(activity, loader);
        if (panel != null) panel.setCardDisplayDialog(dialog);
        // C++ 的 BUTTON_CMD_SPSUMMON 列表（event_handler.cpp L628-665）只按区域顺序 push、没有再 sort，
        // 与查看（L763）/发动（L583）列表不同：特殊召唤列表保持入参顺序
        //（额外卡组即卡组内实际排列，如 link1/link2… 再到融合等其他类型）
        if (mode == MODE_SPSUMMON) dialog.setUseClientCardSort(false);
        dialog.setTitle(title)
                .setCards(items)
                .setLocalPlayer(0)
                .setControlerProtocolSide(false)
                .setCardClickListener(item -> {
                    if (mode == MODE_VIEW) {
                        activity.showCardInfoPanel(clientCardFromItem(item));
                    } else {
                        int pos = items.indexOf(item);
                        if (pos >= 0 && cardInfos != null && pos < cardInfos.size()) {
                            List<GameEngine.CmdCardInfo> infos = cardInfos.get(pos);
                            // 特殊召唤：同一怪兽若有多种特殊召唤方式，核心的 idlecmd 段会把同一张卡按每个
                            // EFFECT_SPSUMMON_PROC 多次入列（ocgcore processor.cpp L2185-2191），但该段每条记录
                            // 都不带 desc（CommandDataParser 写死 0）。应答索引只决定「召唤哪张卡」，真正的召唤
                            // 方式由核心在收到应答后另发 MSG_SELECT_OPTION，携带各方式 description（脚本 cdb 提示
                            // 文字或 strings.conf 系统字符串），交 OptionDialog 用 DataManager.getDesc 解析成不同文本。
                            // 故此处一律取该卡首条记录直接应答，绝不能用 desc 恒为 0 的本段记录弹客户端 OptionDialog
                            //（那样会显示多个文本相同的「特殊召唤」按钮，玩家无法区分）。对齐 event_handler.cpp
                            // BUTTON_CARD COMMAND_SPSUMMON 分支 L809-817：while(spsummonable_cards[index]!=card) index++;
                            // SetResponseI((index<<16)+1)。
                            if (mode == MODE_SPSUMMON) {
                                sendCmdResponse(mode, cmdContext, infos.get(0).index);
                            } else if (infos.size() == 1) {
                                sendCmdResponse(mode, cmdContext, infos.get(0).index);
                            } else if (infos.size() > 1) {
                                showOptionListForMode(cmdContext, infos, mode);
                            }
                        }
                        dialog.dismiss();
                    }
                })
                .setOnDismissListener(() -> {
                    if (panel != null) panel.setCardDisplayDialog(null);
                });
        dialog.show();
    }
    /** 发送命令响应：特召=(idx<<16)+1；发动按上下文 idle=(idx<<16)+5 / battle=idx<<16 / chain 走连锁收尾 */
    protected void sendCmdResponse(int mode, int cmdContext, int idx) {
        if (mode == MODE_SPSUMMON) {
            activity.sendResponseInt((idx << 16) + 1);
        } else if (cmdContext == CMD_CONTEXT_CHAIN) {
            activity.getDialogUtil().activateChainOption(idx);
        } else if (cmdContext == CMD_CONTEXT_BATTLE) {
            activity.sendResponseInt(idx << 16);
        } else {
            activity.sendResponseInt((idx << 16) + 5);
        }
    }

    protected ClientCard clientCardFromItem(CardDisplayDialog.CardItem item) {
        ClientCard c = new ClientCard();
        c.code = item.code & 0x7fffffff;
        c.controler = item.controler;
        c.location = item.location;
        c.sequence = item.sequence;
        c.position = 0x1;
        return c;
    }
    /** 标题标注是哪一方（card.controler 已是视角侧，0=我方）：文字走系统字符串 102/103 */
    protected static String sidePrefix(int controler) {
        return controler == 0 ? sysString(102, "我方") : sysString(103, "对方");
    }

    /** 区域名称（走系统字符串 1000~1006，与 gframe STRING_LOCATION 一致）：堆叠四区之外也补上手卡/
     *  怪兽区/魔陷区，「等待行动中」态下点这些区的卡也只给「查看列表」（见 CmdMenuDialog），
     *  标题不能退化成「我方卡片」 */
    protected static String pileName(int location) {
        switch (location) {
            case 0x01: return sysString(1000, "卡组");
            case 0x02: return sysString(1001, "手卡");
            case 0x04: return sysString(1002, "怪兽区");
            case 0x08: return sysString(1003, "魔法陷阱区");
            case 0x10: return sysString(1004, "墓地");
            case 0x20: return sysString(1005, "除外");
            case 0x40: return sysString(1006, "额外卡组");
            default: return "卡片";
        }
    }

    protected static int findCmdIndex(List<GameEngine.CmdCardInfo> list, ClientCard card) {
        for (GameEngine.CmdCardInfo info : list) {
            if (info.card == card) return info.index;
        }
        return -1;
    }

    protected static String sysString(int index) {
        return DataManager.get().getStringManager().getSystemString(index, "");
    }

    protected static String sysString(int index, String def) {
        return DataManager.get().getStringManager().getSystemString(index, def);
    }

    protected Button createItemButton(String text) {
        Button btn = new Button(activity);
        btn.setText(text);
        btn.setTextColor(YGOUtil.c(R.color.white));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setAllCaps(false);
        btn.setBackgroundResource(R.drawable.button3_bg);
        btn.setMinHeight(dp(28));
        btn.setPadding(dp(6), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(2);
        btn.setLayoutParams(lp);
        return btn;
    }

    protected int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density);
    }

    protected CmdMenuDialogBase(YGOProActivity activity) {
        this.activity = activity;
        contentView = LayoutInflater.from(activity).inflate(R.layout.popup_window_cmd_menu, null);
        layoutItems = contentView.findViewById(R.id.layout_cmd_menu_items);

        popupWindow = new PopupWindow(contentView, dp(MENU_WIDTH_DP),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        // 用户规格：所有 dialog 不响应返回键/返回手势。焦点型 PopupWindow 的返回键由系统
        // PopupDecorView 无条件 dismiss（内容层拦不到），故菜单窗口不接收按键，只保留
        // 「点击菜单外关闭」（outsideTouchable 的 FLAG_WATCH_OUTSIDE_TOUCH 与获焦性无关）
        popupWindow.setFocusable(false);
        popupWindow.setOutsideTouchable(true);
        // 命令菜单不走 DraggablePopupHelper 全屏包装，单独应用同一 Android 12+ 键盘分层
        // 修复（用户规格：聊天输入框与输入法显示在所有弹窗前面）：菜单窗口压到键盘之下，
        // 菜单弹出期间点底部聊天输入框时键盘仍可盖在菜单之上并正常敲击
        DraggablePopupHelper.applyImeLayeringFix(popupWindow);
        // 卡片选中态取消观察（用户规格：点卡片以外的任意位置即取消选中）：命令菜单不走
        // DraggablePopupHelper 全屏包装，其自身按钮的手势既不经 Activity 派发点也不经包装层，
        // 故在此挂同一登记/结算；仅观察不改派发（一律返回 false），菜单项点击照旧生效
        popupWindow.setTouchInterceptor((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                GameFieldController.onOutsideGestureDown();
            } else {
                GameFieldController.onOutsideGestureUp(activity, ev.getActionMasked());
            }
            return false;
        });
        // 菜单隐藏后恢复决斗场阶段按钮；非菜单项触发的关闭同时收起卡片状态标签
        popupWindow.setOnDismissListener(() -> {
            activity.notifyGameDialogHidden(this);
            if (!dismissedByAction) {
                GameFieldController ctl = activity.getFieldCtl();
                if (ctl != null) ctl.hideFieldStatusTip();
            }
        });
    }
}
