package cn.garymb.ygomobile.game.engine;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.EffectActivatableHints;
import cn.garymb.ygomobile.game.gamefield.EffectActivationLedger;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import ocgcore.DataManager;
import ocgcore.enums.CardLocation;

/** 网络对局消息的 UI 处理实现（自 GameMessageParser 拆出，对齐 gframe duelclient.cpp ClientAnalyze）：场地事件类 handler 由 DuelEventHandler 转发至此，共享状态经 engine 访问。 */
public class MessageUIHandler {
    // 保持拆分前日志标识，便于与旧版日志比对
    private static final String TAG = "GameMsgParser";

    private final GameEngine engine;

    /** 网络对局 UI 消息处理构造（GameEngine 装配） */
    public MessageUIHandler(GameEngine engine) {
        this.engine = engine;
    }

    public void onRetry() {
        if (engine.replayMode) return; // 回放：应答已录制在文件里，重放缓存消息无意义
        Log.w(TAG, "Retry message received");
        if (engine.gameActions.redeclareAfterRetry()) return;
        // 对齐 duelclient.cpp L1320-1404：无效应答后服务端只回 MSG_RETRY 不重发原 SELECT，重放缓存上一条消息重建选择 UI 供重新应答（否则选择弹窗永久丢失、对局冻结）；桌面端不显示提示栏文本
        engine.replayLastGameMsg();
    }

    public void onHint(int type, int player, int data) {
        // 诊断：所有 MSG_HINT 落盘一条（旧版 constant.lua 无 HINT_ZONE 时 Duel.Hint 经 lua_tointeger(nil)=0 降级 type=0，此处可见真实 type 以定位脚本包问题）
        Log.i(TAG, "hint type=" + type + " player=" + player
                + " data=0x" + Integer.toHexString(data));
        String hintText = "";
        switch (type) {
            // HINT_EVENT（对齐 duelclient.cpp L1445-1447）：静默写入 event_string=GetDesc(data)，不弹提示
            case 1:
                engine.field.eventString = DataManager.get().getDesc(data, "");
                return;
            // HINT_MESSAGE（duelclient.cpp L1449-1456）：文本为 GetDesc(data)，取自 strings.conf 上提示栏
            case 2:
                hintText = DataManager.get().getDesc(data, "");
                break;
            case 3:
                // HINT_SELECTMSG：保存下一条选择对话框标题的 sys 索引，消费语义同 gframe select_hint（L1458-1461）
                engine.field.selectHint = data;
                return;
            // HINT_OPSELECTED（对齐 duelclient.cpp L1463-1472）：记「已选择」日志 + 居中 AC 文本动画
            case 4:
                recordChosenChainEffect(data);
                showActionMessage(DuelLogDialog.addOpSelectedLog(data));
                return;
            // HINT_EFFECT（duelclient.cpp L1473-1478）：showcardcode=data、showcarddif=0、showcard=1，
            // 卡片大图揭幕动画（WaitFrameSignal(30) 由统一动画屏障经 animHoldUntilMs 承担）
            case 5:
                showCardHint(data);
                return;
            // HINT_RACE（对齐 duelclient.cpp L1480-1490）：宣告种族记日志 + 居中 AC 文本动画
            case 6:
                showActionMessage(DuelLogDialog.addSelectedRaceLog(data));
                return;
            // HINT_ATTRIB（对齐 duelclient.cpp L1491-1501）：宣告属性记日志 + 居中 AC 文本动画
            case 7:
                showActionMessage(DuelLogDialog.addSelectedAttributeLog(data));
                return;
            // HINT_CODE（对齐 duelclient.cpp L1502-1511）：宣言卡名记日志（sys1511「玩家宣言了」），携带卡代码供点击查看 + 居中 AC 文本动画
            case 8: {
                String acText = DuelLogDialog.formatDeclared(DataManager.get().getName(data));
                DuelLogDialog.addLog(acText, data);
                showActionMessage(acText);
                return;
            }
            // HINT_NUMBER（对齐 duelclient.cpp L1512-1521）：宣告数字记日志（sys1512「玩家选择了」）+ 居中 AC 文本动画
            case 9: {
                String acText = DuelLogDialog.sysFormat(1512, "已选择数字：%d", data);
                DuelLogDialog.addLog(acText);
                // C++ 本分支不播任何音效（旧实现额外响一声 NEGATE，会把「宣告数字」听成「效果被无效」）
                showActionMessage(acText);
                return;
            }
            // HINT_CARD（duelclient.cpp L1522-1527）：与 HINT_EFFECT 同口径触发 showcard=1 卡片大图
            case 10:
                showCardHint(data);
                return;
            // HINT_ZONE（duelclient.cpp L1529-1572）：Duel.Hint(HINT_ZONE,tp,mask) 宣告区域，掩码按 LocalPlayer 交换两半后仅展开 SZONE 位为同纵列魔陷格玫红呼吸标注至下个 NEW_TURN，MZ 位封锁类在 applyHintZone 内跳过（白X同纵列魔陷格不得误显泡影提示）；case 0 为旧版 constant.lua 无 HINT_ZONE 时 lua_tointeger 降级 type=0 的兼容分支（引擎的位置回报已分流到新 HINT 12，不再经过本分支）
            case 0:
            case 11: {
                int zones = data;
                Log.i(TAG, "HINT_ZONE player=" + player + " raw=0x" + Integer.toHexString(zones)
                        + " local=" + engine.localPlayer(player));
                if (engine.localPlayer(player) == 1)
                    zones = (zones >>> 16) | (zones << 16);
                // duelclient.cpp L1529-1568 逐位日志段：共享额外格两侧重复声明先去重
                // （5↔6 互补位清一保本侧），再按位拼「我方/对方+区域名(序号)」记 sys1510；
                // 只影响日志文本，不改 applyHintZone 入参的既有标注行为
                int logZones = zones & ~(((zones & 0x20) << 17) | ((zones & 0x40) << 15));
                logHintZones(logZones);
                engine.field.applyHintZone(zones);
                engine.mainHandler.post(() -> {
                    if (engine.listener != null) engine.listener.onFieldChanged();
                });
                return;
            }
            // HINT_OPPO_SELECT_PLACE（ocgcore common.h 12，operations.cpp move_to_field step1）：
            // 对手以 EFFECT_OPPO_SELECT_SPSUMMON_ZONE 代选特召位置后的选中格回报，恰为单一位。
            // 桌面端按「区域宣告」高亮 40 帧（duelclient.cpp 与 HINT_ZONE 同块）且不持久；
            // 本端只走瞬时高亮——不可落 applyHintZone：回报的 SZ 位与无限泡影类标注同形，
            // 并入会把单格位置误展开为整回合的玫红呼吸标注
            case 12: {
                int zones = data;
                if (engine.localPlayer(player) == 1)
                    zones = (zones >>> 16) | (zones << 16);
                engine.field.flashZones(zones, 40L * 17L); // 40 帧，与 duelclient.cpp WaitFrameSignal(40) 同长
                engine.mainHandler.post(() -> {
                    if (engine.listener != null) engine.listener.onFieldChanged();
                });
                return;
            }
            // 其余 HINT（未知类型）：不弹调试文本
            default:
                Log.d(TAG, "Unhandled hint type=" + type + " data=" + data);
                return;
        }
        final String finalHint = hintText;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onHintMessage(finalHint);
        });
    }

    /**
     * 「卡的发动的同时选定要发动的效果」补记已发动账本（用户反馈：两颗心灵 24749710 发动同时选
     * ①/②，发动后卡详对应序号段既不打勾也不置灰）：ocgcore {@code add_chain} 先发 MSG_CHAINING
     *（携的是「卡的发动」effect 的 description，脚本多为 0）才在 case 3/5 问玩家挑哪个效果，
     * 然后把本链的 triggering_effect 换成被选效果继续结算——服务端不会再重发一次 CHAINING，
     * 本端只能从紧随其后的这条 HINT_OPSELECTED（值即被选效果的 description，processor.cpp
     * L4279-4282 / L4363-4368）拿到它。
     * <p>两条入口（同一段落幂等不重行）：
     * ①{@link #recordChosenChainEffect} 挂在 {@code HINT_OPSELECTED} 上，只在 cteffect 分支
     *（{@code ChainInfo.simChoicePending}，由本链 MSG_SELECT_EFFECTYN(94) 置位）生效——
     * 这是<b>唯一能知道对手选了哪一段</b>的渠道（该回报双方广播）；
     * ②{@link #recordChosenEffectByClick} 由 {@code OptionDialog} 在本端玩家点下候选项的当下
     * 直接传入被点项：脚本自己调 {@code Duel.SelectOption} 供选的那一类（鬼计惰天使、
     * 磁石战士 电磁地神等）核心不发任何回报，只能靠自己的点击记账。
     * <p>不覆盖的情形（宁缺不错）：本链发动报文已指向某效果段落
     *（{@code ChainInfo.descHasParagraph}，如 无限泡影 的 Stringid(id,0)）时不再补记，避开
     * 代价替代（11/12/66）与「从手卡/盖放回合发动」许可标记（实测用 Stringid(id,1)）同轴串；
     * 候选只有一项时核心不发选项窗、回报又只写系统串 65，本端无从知道是哪一段。
     * <p>同步把 {@code currentChain.desc} 改写为被选效果，使后续 {@code markApplied} /
     * {@code markVoided} / {@code markPledgeNegated}（均取 {@code ChainInfo.desc} 算 offset）
     * 命中同一段落；发动区域沿用 MSG_CHAINING 的手卡/盖放痕迹推断口径。
     * <p>补记同时摘除本卡码的可发动登记（{@link EffectActivatableHints#removeCode}）：该段已由
     * 「此刻可发动」变成「已发动」，两份状态叠在同一段上时卡详只该出打勾与置灰。
     */
    public void recordChosenChainEffect(int descRaw) {
        GameField.ChainInfo chain = engine.field.currentChain;
        if (chain == null || chain.code <= 0 || !chain.simChoicePending) return;
        applyChosenChainEffect(chain, descRaw, "hint");
    }

    /** 本端在选项窗里点定的一项就是本链实际发动的效果（不依赖核心回报） */
    public void recordChosenEffectByClick(int descRaw) {
        GameField.ChainInfo chain = engine.field.currentChain;
        if (chain == null || chain.code <= 0) return;
        applyChosenChainEffect(chain, descRaw, "click");
    }

    /** 两条入口共用的补记实现（src 只用于日志区分来源） */
    private void applyChosenChainEffect(GameField.ChainInfo chain, int descRaw, String src) {
        if (engine.suppressLedgerRecord) return;
        if (!EffectActivatableHints.belongsTo(chain.code, descRaw)) {
            // 候选只有一项时 ocgcore 不发 MSG_SELECT_OPTION，case 4 还把本条回报写成固定系统串
            // 65「使用效果」（processor.cpp L4282 的 `select_options.size() > 1 ? … : 65`）——
            // 此时本端只知道「发动同时确实带上了一个效果」但无从得知是哪一段，不猜、只落盘
            if (descRaw == 65) {
                Log.i(TAG, "simultaneous cteffect activated but core reported sys65"
                        + " (single candidate): paragraph unknown, code=" + chain.code);
            }
            return;
        }
        if (chain.descHasParagraph) {
            Log.d(EffectActivatableHints.MARK_TAG, "use-skip(" + src + ") code=" + chain.code
                    + " 本链发动报文已指向效果段落 desc=0x" + Integer.toHexString(chain.desc));
            return;
        }
        int actLoc = chain.location & 0x7f;
        ClientCard card = chain.chainCard;
        if (card != null) {
            if (card.actFromHand) actLoc = CardLocation.Hand.value();
            else if (card.actFromSet) actLoc = CardLocation.SpellZone.value();
        }
        Log.d(EffectActivatableHints.MARK_TAG, "use-choose(" + src + ") code=" + chain.code
                + " desc=0x" + Integer.toHexString(descRaw));
        EffectActivationLedger.record(chain.code, descRaw, chain.controler,
                engine.field.turnCount, actLoc);
        chain.desc = descRaw;
        EffectActivatableHints.removeCode(chain.code);
        CardDetailPanel.refreshCardDetailMarks(chain.code);
    }

    /**
     * HINT_EFFECT(5)/HINT_CARD(10)：与 C++ 同口径（duelclient.cpp L1473-1478 / L1522-1527）触发
     * showcard=1 的卡片大图揭幕动画（SpecEffectOverlay.showActivate），并持 30 帧定时屏障对齐
     * WaitFrameSignal(30)；回放快进重排期间丢弃。
     */
    private void showCardHint(int code) {
        if (code <= 0 || engine.replaySkip) return;
        final int cardCode = code;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onCardHintAnimation(cardCode);
        });
        engine.animHoldUntilMs = Math.max(engine.animHoldUntilMs,
                System.currentTimeMillis() + 30L * 17L);
    }

    /** MSG_HINT 居中消息文本动画（duelclient.cpp L1463-1521：SetStaticText+PopupElement+WaitFrameSignal(40)）：网络线程调用，经 UI 层 SpecEffectOverlay 于右侧中央以 12sp 小字展示，并设约 40 帧动画屏障使 isAnyAnimationBusy 在持有期内恒真以串行插入后续消息。 */
    void showActionMessage(String text) {
        if (text == null || text.isEmpty()) return;
        if (engine.replaySkip) return; // 回放快进：丢弃居中消息文本，不占用动画屏障
        final String acText = text;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onActionMessage(acText);
        });
        engine.animHoldUntilMs = Math.max(engine.animHoldUntilMs,
                System.currentTimeMillis() + 40L * 17L);
    }

    /**
     * HINT_ZONE 逐位区域宣告日志（对齐 duelclient.cpp L1536-1568 的 filter 扫位循环）：每个命中位
     * 拼「我方(102)/对方(103) + 怪兽区(1002)/额外怪兽区(1081)/魔法陷阱区(1003)/场地区(1008)/
     * 灵摆区(1009) + (序号)」记 sys1510「玩家选择了：[%ls]」；只记日志，桌面版本分支不弹 AC 文本
     */
    private void logHintZones(int zones) {
        ocgcore.StringManager sm = DataManager.get().getStringManager();
        for (int filter = 1; filter != 0; filter <<= 1) {
            int s = filter & zones;
            if (s == 0) continue;
            StringBuilder str = new StringBuilder();
            if ((s & 0xffff) != 0) {
                str.append(sm.getSystemString(102, "我方"));
            } else if ((s & 0xffff0000) != 0) {
                str.append(sm.getSystemString(103, "对方"));
                s >>>= 16;
            }
            if ((s & 0x1f) != 0) {
                str.append(sm.getSystemString(1002, "怪兽区"));
            } else if ((s & 0x60) != 0) {
                str.append(sm.getSystemString(1081, "额外怪兽区"));
            } else if ((s & 0xff00) != 0) {
                s >>>= 8;
                if ((s & 0x1f) != 0) {
                    str.append(sm.getSystemString(1003, "魔法陷阱区"));
                } else if ((s & 0x20) != 0) {
                    str.append(sm.getSystemString(1008, "场地区"));
                } else if ((s & 0xc0) != 0) {
                    str.append(sm.getSystemString(1009, "灵摆区"));
                }
            }
            int seq = 1;
            for (int i = 1; i < 0x100; i <<= 1) {
                if ((s & i) != 0) break;
                ++seq;
            }
            str.append('(').append(seq).append(')');
            DuelLogDialog.addLog(DuelLogDialog.formatSelected(str.toString()));
        }
    }

    public void onWaiting() {
        if (engine.replayMode) return; // 回放：无真实等待方，启动等待轮换提示会悬挂
        Log.d(TAG, "Waiting...");
        // 对齐 duelclient.cpp L1610-1616 + game.cpp L1624-1633：waitFrame=0，显示"等待行动中..."并轮换
        engine.hintManager.startWaitHint();
    }

    public void onStart(int playerType, int duelRule, int lp0, int lp1, int deck0, int extra0, int deck1, int extra1) {
        // duelclient.cpp MSG_START L1621-1626：开局「Duel Start」阶段文字（case 101 showcardcode=11、
        // showcarddif=30=40 帧，WaitFrameSignal(40)）；回放快进重排期间丢弃，正常回放/观战照常显示
        if (!engine.replaySkip) {
            if (engine.listener != null) engine.listener.onDuelStartAnimation();
            engine.animHoldUntilMs = Math.max(engine.animHoldUntilMs,
                    System.currentTimeMillis() + 40L * 17L);
        }
        engine.field.clear();
        engine.inDuel = true;
        engine.siding = false;
        engine.field.setDuelRule(duelRule);
        // 回放视角恒以录制者为参照（ReplayPlayer.startSession 置恒等映射/切换翻转），不得由 MSG_START 先攻方重新推断，否则 undo/重放重投本消息会把用户已切视角静默翻回
        if (!engine.replayMode) {
            // 观战席位叠加其自身「切换视角」选择（GameEngine.spectatorViewSwapped）：观战端队列
            // 常存积压，不叠加则本条 MSG_START 落地时会把刚手动翻过的视角静默还原，观战就是
            // 「点切换没反应」（用户实测）；对战玩家不叠加，视角恒为自己那一侧
            engine.applyDuelFirstFromPlayerType(playerType);
            // 同步服务端 TPResult 对 dp->type 的阵营重映射：以 duelIsFirst 与自身 lobby team bit
            // 的异或推断交换与否，供聊天同阵营归位在后续窗口中可取。
            // lobby 侧：“我方队”对应 duelStarted=true 之前 seat-index 语义中 selfType 所在侧；
            // game 侧：先手方=game team 0（bit 0），后手方=game team 1（bit 0x1 或 0x2）。
            boolean isTag = engine.gameMode == 2 && engine.field.isTag;
            int selfBoundary = isTag ? 2 : 1;
            int selfType = engine.getSelfType();
            if (selfType < 4) {
                boolean selfIsHostTeam = selfType < selfBoundary;
                engine.tpSwapped = (engine.duelIsFirst != selfIsHostTeam);
            } else if ((playerType & 0xF0) != 0) {
                // 观战方 MSG_START 的 playertype 高位直接携带交换信息：0x10=未交换、0x11=已交换。
                engine.tpSwapped = (playerType & 1) != 0;
            }
            // 视角在这里被重新推断，昵称必须同步重绑：观战手动「切换视角」只翻 duelIsFirst 与
            // playerInfos 的左右名字（performSpectatorSwap），而 match 局间的本帧会把视角还原到
            // 默认边——整场第一局的 STOC_DUEL_START 确实会发给观战（在那里绑一次），但 side 局进
            // 下一局时它不重发（那份包只随换备卡发给提交方，观战只收 WAITING_SIDE），于是旧实现里
            // 只有场面跟着还原、名字仍停在上一局的交换态，表现为「名字与卡组/场面反了」，
            // 投降与胜负结算读到的也是错位名字（用户反馈）。
            // bindViewNames 按座位重算是幂等的：对战席位收到过 STOC_DUEL_START 再算一次同值；
            // 残局/回放在方法内自行短路，不干扰各自 runner 按视角直写的名字。
            engine.bindViewNames();
            // 按座位绑的是默认边，观战者已切换过视角则左右名字再对调一次，否则新一局
            // 只有场面按交换后的视角落位、昵称却跳回默认边（即「名字与卡组/场面反了」）
            engine.applySpectatorViewNames();
        }
        // tag_player 初始化（duelclient.cpp L1644-1649：isTag 非先动队首回合由队友先打），后续由 MSG_NEW_TURN 逐回合翻转
        if (engine.field.isTag) {
            engine.tagPlayer[0] = false;
            engine.tagPlayer[1] = false;
            if (engine.duelIsFirst) {
                engine.tagPlayer[1] = true;
            } else {
                engine.tagPlayer[0] = true;
            }
        }
        int p0 = engine.localPlayer(0);
        int p1 = engine.localPlayer(1);
        engine.playerInfos[p0].lp = lp0;
        engine.playerInfos[p1].lp = lp1;
        engine.playerInfos[p0].startLp = lp0;
        engine.playerInfos[p1].startLp = lp1;
        engine.field.players[p0].lp = lp0;
        engine.field.players[p1].lp = lp1;
        engine.field.dInfo.startLp = Math.max(lp0, lp1);
        engine.field.dInfo.lp[p0] = lp0;
        engine.field.dInfo.lp[p1] = lp1;
        // ClientField::Initial（duelclient.cpp L1644-1652）：帧内 deckc/extrac 直接用，为双方卡组/
        // 额外创建全部 ClientCard（背面朝下、带堆叠高度）。张数恒以帧内值为准，不做估算回退：
        // 服务端把帧内张数留 0 时就同样不建堆叠。观战席位也不补建手卡——开局发牌属隐私，
        // 引擎不给观战下发手卡的 MSG_MOVE，桌面 gframe 同样不显示双方手卡。
        // 本次建堆的张数同时进了 GameField 的自愈留存：之后若被切界面清过场，按它回填。
        engine.field.initial(p0, deck0, extra0, 0);
        engine.field.initial(p1, deck1, extra1, 0);
        // 回放（含带消息流录像 MSG_START）不切 DUELING 状态：该状态会经 EngineCallbackDelegate 弹底部行动区，回放左侧面板只应显示录像控制条
        if (!engine.replayMode) {
            engine.setState(GameEngine.GameState.DUELING);
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) {
                engine.listener.onFieldChanged();
                engine.listener.onPlayerInfoUpdated(0);
                engine.listener.onPlayerInfoUpdated(1);
            }
        });
    }

    public void onWin(int player, int reason) {
        // 回放结算由 ReplayPlayer 的 MSG_WIN → listener.onReplayFinished 路径负责，不走现网比分累计与结算弹窗
        if (engine.replayMode) return;
        // 场景 BGM 胜负切换统一由 UI 层集中决策（game.cpp Game::playBGM）：经 onDuelResult → YGOProActivity 处理，此处不切歌
        engine.currentMatch++;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onDuelResult(player, reason);
        });
    }

    public void onUpdateData(int player, int location, ByteBuffer data) {
        engine.dataParser.parseUpdateData(engine.localPlayer(player), location, data);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    public void onUpdateCard(int player, int location, int sequence, ByteBuffer data) {
        engine.dataParser.parseUpdateCard(engine.localPlayer(player), location, sequence, data);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    public void onRequestDeck(int player) {
        if (engine.replayMode) return; // 回放：卡组公开由消息流自身保证，不进入 DECK_SELECT 状态
        engine.setState(GameEngine.GameState.DECK_SELECT);
    }

    public void onSelectBattleCmd(ByteBuffer data) {
        if (engine.replayMode) return; // 回放：SELECT 询问已录制应答，不弹选择窗不发提示
        engine.field.pendulumSelectPending = false; // 进入战斗指令 = 灵摆召唤流程已结束/取消
        engine.dataParser.parseBattleCmd(data);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(10, null);
        });
    }

    public void onSelectIdleCmd(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.field.pendulumSelectPending = false; // 回到待机指令 = 灵摆召唤流程已结束/取消
        engine.dataParser.parseIdleCmd(data);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(11, null);
        });
    }

    public void onSelectEffectYn(ByteBuffer data) {
        noteSimultaneousChoice(data);
        if (engine.replayMode) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(12, data);
        });
    }

    /**
     * 记下「卡的发动的同时挑选要发动的效果」的询问（用户反馈：与发动附带效果的永续陷阱，
     * 卡详①②段既不可发动呼吸、发动后也不打勾）：ocgcore {@code add_chain} 的 cteffect 分支在
     * 链已挂上之后才问玩家挑哪个效果（processor.cpp L4239-4248），候选效果的 description 不进
     * 命令/连锁选项，只在随后的 MSG_SELECT_OPTION（多于一项时）与 HINT_OPSELECTED 里出现；
     * 而本条 MSG_SELECT_EFFECTYN 携的 desc 是固定系统串 94「是否现在使用这张卡的效果？」。
     * <p>把「本链走过 cteffect 分支」记在当前链上，供 {@code OptionDialog} 登记候选段落与
     * {@link #recordChosenChainEffect} 补记账本时作门槛：同样会弹选项窗的
     * {@code required_handorset_effects} 分支（从手卡/盖放回合发动的许可标记效果）候选串与效果
     * 序号同轴，不加区分即会把没发动过的段落标成已发动（实测 无限泡影 10045474、
     * 拮抗胜负 15693423 等脚本给 TRAP_ACT_IN_HAND 标记设的正是 Stringid(id,1)）。
     * <p>报文双方广播（只发给被询问者的只有应答权，不影响登记），对方卡的补记同样需要本标志；
     * 只在派发链上读不消费，用 duplicate 保持原缓冲位置交给 UI 层弹窗。
     */
    private void noteSimultaneousChoice(ByteBuffer data) {
        if (data == null) return;
        try {
            ByteBuffer dup = data.duplicate();
            dup.order(ByteOrder.LITTLE_ENDIAN);
            if (dup.remaining() < 13) return;
            dup.get(); // selecting_player（询问对象，双方都会收到本条）
            int code = dup.getInt();
            dup.position(dup.position() + 4); // info_location: c l s flag
            int desc = dup.getInt();
            if (desc != 94) return;
            GameField.ChainInfo chain = engine.field.currentChain;
            if (chain != null && chain.code == code) chain.simChoicePending = true;
        } catch (Exception ignored) {
            // 报文不完整/被旧服务端遮蔽：不记标志即不补记，宁缺不错
        }
    }

    public void onSelectYesNo(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(13, data);
        });
    }

    public void onSelectOption(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(14, data);
        });
    }

    public void onSelectCard(ByteBuffer data) {
        if (engine.replayMode) return;
        // duelclient.cpp L1958-1978：panelmode（候选含非场上区卡/手牌拥挤）时文案进弹窗标题，仅非 panelmode 由 stHintMsg 显示"提示(min-max)"
        if (!engine.hintManager.selectCardPanelMode(data, 4, 1)) {
            String hint = engine.hintManager.selectRangeHint(data, 560, "选择卡片");
            if (hint != null) engine.hintManager.postDuelHint(hint);
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(15, data);
        });
    }

    public void onSelectChain(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.field.pendulumSelectPending = false; // 连锁窗口 = 灵摆放置询问已结束/取消
        // 提示栏 stHintMsg（550/556）不在消息入口写：duelclient.cpp L2140-2166 先执行自动放弃/自动连锁
        // 分支（返回前不设 stHintMsg，此时 count==0 或已被忽略的连锁询问由 ChainSelectController 直接
        // 应答 -1），只有真正进入连锁选择界面才显示，故由 ChainSelectController 在自动决策之后写入
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(16, data);
        });
    }

    public void onSelectPlace(int player, int count, int fieldMask) {
        if (engine.replayMode) return;
        // 选格属于发动流程的中途询问：只收命令态，不动可发动段落登记（否则从手卡发动魔陷
        // 时，玩家点下「发动」→选魔陷区这一步就把刚发动那张卡的呼吸抹掉了）
        engine.clearCommandFlags(true);
        engine.selectFieldPlayer = player;
        engine.selectFieldCount = count;
        engine.selectFieldMask = ~fieldMask;
        // fieldMask 低 16 位=选择方半场，仅选择方与我不同半场时交换高低 16 位使低位恒为我方；用 localPlayer 判断（player&1 取边以兼容 tag）
        if (engine.localPlayer(player & 1) == 1) {
            engine.selectFieldMask = (engine.selectFieldMask >>> 16) | (engine.selectFieldMask << 16);
        }
        // 对齐 duelclient.cpp L2199-2208：MSG_SELECT_PLACE 提示 sys569「请选择[%ls]的位置」（select_hint 此时是卡号）/ sys560
        if (engine.field.selectHint > 0) {
            engine.hintManager.postDuelHint(DataManager.get().formatSystemString(569, "请选择[%s]的位置",
                    DataManager.get().getName(engine.field.selectHint)));
        } else {
            engine.hintManager.postDuelHint(engine.hintManager.sysString(560, "请选择放置位置"));
        }
        engine.field.selectHint = 0;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(18, null);
        });
    }

    public void onSelectPosition(int player, int code, int positions) {
        if (engine.replayMode) return; // 单一形式时的自动应答分支也必须拦截，否则会向服务器发 Response
        positions &= 0x0F;
        // duelclient.cpp L2275-2278：仅一种表示形式可选时直接以该形式应答，不弹窗
        if (positions == 0x1 || positions == 0x2 || positions == 0x4 || positions == 0x8) {
            ByteBuffer resp = ByteBuffer.allocate(4);
            resp.order(ByteOrder.LITTLE_ENDIAN);
            resp.putInt(positions);
            // 经 engine.sendResponse 统一路由：残局态转 singleRunner.submitResponse 喂引擎，直连 client.sendResponse 会掉应答致单一姿态永久悬挂
            engine.sendResponse(resp.array());
            return;
        }
        // 打包 code(4) + positions(4) 传给 UI 层：用于显示卡图与按位掩码显示形式按钮
        ByteBuffer data = ByteBuffer.allocate(8);
        data.order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(code);
        data.putInt(positions);
        data.flip();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(19, data);
        });
    }

    public void onSelectTribute(ByteBuffer data) {
        if (engine.replayMode) return;
        // 对齐 duelclient.cpp L2330-2335：stHintMsg 显示"提示(min-max)"（hint 优先 selectHint，默认 531）
        String hint = engine.hintManager.selectRangeHint(data, 531, "解放选择");
        if (hint != null) engine.hintManager.postDuelHint(hint);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(20, data);
        });
    }

    public void onSortChain(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(21, data);
        });
    }

    public void onSelectCounter(ByteBuffer data) {
        if (engine.replayMode) return;
        // 对齐 duelclient.cpp MSG_SELECT_COUNTER L2345-2371：本消息不走弹窗，而是把候选卡标成
        // 场上可选（黄色行进虚线由 SelectionOutlineRenderer 统一承担），由玩家在场上直接点卡取除指示物
        applyCounterCandidates(data);
        // 对齐 duelclient.cpp L2362-2365：stHintMsg 显示 GetSysString(204)（移除 N 个指示物）
        String hint = engine.hintManager.counterHint(data);
        if (hint != null) engine.hintManager.postDuelHint(hint);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(22, data);
        });
    }

    /**
     * MSG_SELECT_COUNTER 候选登记（对齐 duelclient.cpp L2345-2364）：读 player(1) counter_type(u16)
     * counter_count(u16) count(1) + count×[code(4) ctrl(1) loc(1) seq(1) counter(u16)]，按消息顺序把
     * 候选卡入 {@code field.selectableCards}（应答数组的编码顺序即此顺序），并把该卡当前指示物数同时写入
     * {@code opParam} 高 16 位（初始值，取满后据此算差值）与低 16 位（点击逐次递减）。
     * 用 duplicate 解析不推进原缓冲（提示文案与 UI 侧仍需同一份数据）。
     */
    private void applyCounterCandidates(ByteBuffer data) {
        GameField field = engine.field;
        field.selectableCards.clear();
        field.selectCounterCount = 0;
        field.selectCounterType = 0;
        if (data == null || data.remaining() < 6) return;
        try {
            ByteBuffer dup = data.duplicate();
            dup.order(ByteOrder.LITTLE_ENDIAN);
            dup.get(); // selecting_player（对齐 C++ 读入即弃）
            field.selectCounterType = dup.getShort() & 0xFFFF;
            field.selectCounterCount = dup.getShort() & 0xFFFF;
            int count = dup.get() & 0xFF;
            for (int i = 0; i < count && dup.remaining() >= 9; i++) {
                dup.getInt(); // code（C++ 读入即弃，卡码由场地既有数据提供）
                int c = engine.localPlayer(dup.get() & 1);
                int l = dup.get() & 0xFF;
                int s = dup.get() & 0xFF;
                int counter = dup.getShort() & 0xFFFF;
                ClientCard pcard = field.getCard(c, l, s);
                if (pcard == null) continue;
                field.selectableCards.add(pcard);
                pcard.opParam = (counter << 16) | counter;
                pcard.is_selectable = true;
            }
        } catch (Exception ignored) {
        }
    }

    public void onSelectSum(ByteBuffer data) {
        if (engine.replayMode) return;
        // client_field.cpp L1092-1118 ShowSelectSum：提示文案 "hint(当前值/目标值)" 由选择会话建立时展示，此处不预先显示裸标题（C++ 无此行为）
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(23, data);
        });
    }

    public void onSelectDisfield(int player, int count, int fieldMask) {
        if (engine.replayMode) return;
        // 禁用区域与选格同类：不抹可发动段落登记（见 onSelectPlace）
        engine.clearCommandFlags(true);
        engine.selectFieldPlayer = player;
        engine.selectFieldCount = count;
        engine.selectFieldMask = ~fieldMask;
        if (engine.localPlayer(player & 1) == 1) {
            engine.selectFieldMask = (engine.selectFieldMask >>> 16) | (engine.selectFieldMask << 16);
        }
        // 对齐 duelclient.cpp L2205-2210：MSG_SELECT_DISFIELD 提示 GetDesc(select_hint ?: 570)
        int hint = engine.field.selectHint > 0 ? engine.field.selectHint : 570;
        engine.hintManager.postDuelHint(DataManager.get().getDesc(hint, "请选择要禁用的区域"));
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(24, null);
        });
    }

    public void onSortCard(ByteBuffer data) {
        if (engine.replayMode) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(25, data);
        });
    }

    public void onSelectUnselectCard(ByteBuffer data) {
        if (engine.replayMode) return;
        // 问题②：检测本消息是否为灵摆召唤的手卡选怪兽阶段，置起 pendulumSelectPending 门控后续闪动动画
        detectPendulumSelect(data);
        // duelclient.cpp L2022-2069：panelmode 遍历两批候选（头为 player/finishable/cancelable/min/max），仅非 panelmode 显示提示栏
        if (!engine.hintManager.selectCardPanelMode(data, 5, 2)) {
            String hint = engine.hintManager.selectRangeHint(data, 560, "选择卡片", 3);
            if (hint != null) engine.hintManager.postDuelHint(hint);
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(26, data);
        });
    }

    /**
     * 检测本次 MSG_SELECT_UNSELECT_CARD 是否为灵摆召唤的"从手卡选怪兽"阶段
     *（对齐 ocgcore operations.cpp PROC_G L3011-3093 的 UNSELECT_CARD→SELECT_PLACE 序列）：
     * 候选卡含 LOCATION_HAND 且选择方两侧灵摆区有卡时置 pendulumSelectPending=true，
     * 后续 MSG_SELECT_PLACE 据此门控灵摆闪动预演。
     */
    private void detectPendulumSelect(ByteBuffer data) {
        GameField field = engine.field;
        field.pendulumSelectPending = false;
        if (data == null || data.remaining() < 6) return;
        try {
            ByteBuffer dup = data.duplicate();
            dup.order(ByteOrder.LITTLE_ENDIAN);
            int selectingPlayer = engine.localPlayer(dup.get() & 1); // player
            dup.get(); // finishable
            dup.get(); // cancelable
            dup.get(); // min
            dup.get(); // max
            int count1 = dup.get() & 0xFF;
            boolean hasHand = false;
            for (int i = 0; i < count1 && dup.remaining() >= 8; i++) {
                dup.getInt(); // code
                int ctrl = engine.localPlayer(dup.get() & 1);
                int loc = dup.get() & 0xFF;
                dup.get(); // seq
                dup.get(); // subseq
                if ((loc & 0x02) != 0 && ctrl == selectingPlayer) {
                    hasHand = true;
                }
            }
            if (!hasHand) return;
            // 检查两侧灵摆区是否有卡（MR4: szone 0/4，旧规则: szone 6/7）
            int duelRule = field.dInfo.duelRule;
            int leftSeq = duelRule >= 4 ? 0 : 6;
            int rightSeq = duelRule >= 4 ? 4 : 7;
            if (selectingPlayer < 0 || selectingPlayer > 1) return;
            GameField.PlayerField pf = field.players[selectingPlayer];
            if (pf == null) return;
            ClientCard left = pf.spellZone.size() > leftSeq ? pf.spellZone.get(leftSeq) : null;
            ClientCard right = pf.spellZone.size() > rightSeq ? pf.spellZone.get(rightSeq) : null;
            if (left != null && left.code != 0 && right != null && right.code != 0) {
                field.pendulumSelectPending = true;
            }
        } catch (Exception ignored) {
        }
    }
}
