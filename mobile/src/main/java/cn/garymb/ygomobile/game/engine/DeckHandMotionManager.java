package cn.garymb.ygomobile.game.engine;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameField;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import ocgcore.DataManager;
import ocgcore.enums.CardLocation;

/**
 * === 卡组 / 手卡堆动画（对齐 gframe duelclient.cpp 的 CONFIRM_DECKTOP / CONFIRM_CARDS /
 * SHUFFLE_DECK / SHUFFLE_HAND 分支）===
 * 自 DuelEventHandler 拆分而来，与 {@link SummonAnimationManager} 同构：由 DuelEventHandler
 * 的消息回调转发实现。因联机对局、观战与录像回放都走 GameEngine 的同一条实况管线，
 * 回放的洗牌/换手卡/确认卡组顶动画与实况完全同源（旧的 ReplayEngine 自建设卡动画不再存在）。
 *
 * <p>统一动画闸门：本类动画一律用 {@code engine.field.moveCardAnimated/startDeckShake/
 * startHandShuffle} 驱动，并以 {@code engine.animHoldUntilMs} 持闸时长（回放快进
 * {@code field.instantPlace} 置位时改为同步落位、不持闸），故回放正常播放与观战节奏一致。
 *
 * <p>全部方法在消息派发线程（主线程）调用。
 */
public class DeckHandMotionManager {

    // 保持拆分前日志标识，便于与旧版日志比对
    private static final String TAG = "GameEngine";

    private final GameEngine engine;

    public DeckHandMotionManager(GameEngine engine) {
        this.engine = engine;
    }

    /** 区域列表内容被就地重排（洗切/反转/互换）后通知 UI 刷帧：与实况同一 onFieldChanged 入口 */
    public void postFieldChanged() {
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    // ==== MSG_CONFIRM_DECKTOP / MSG_CONFIRM_CARDS ====

    public void applyConfirmDecktop(int player, int count, ByteBuffer data) {
        Log.d(TAG, "ConfirmDecktop: player=" + player + " count=" + count);
        final int p = engine.localPlayer(player);
        final int deckLoc = CardLocation.Deck.value();
        // 对齐 duelclient.cpp MSG_CONFIRM_DECKTOP L2456-2463：非回放快进时播 reveal 音效 + 记日志
        if (!engine.replaySkip)
            engine.soundManager.playSoundEffect(SoundManager.SFX.REVEAL);
        DuelLogDialog.addLog(DuelLogDialog.sysFormat(207, "翻开卡组上方%d张卡：", count));

        // L2452-2458：第一段循环——读 count 个卡码并写回卡组顶对应卡（rbegin+i → 顶部第 i 张，
        // 本端以 getCardCount-1-i 取顶卡）。旧实现只读码记日志、不 SetCode、无任何翻面动画，
        // 故「翻开卡组顶部卡片」只见日志不见卡面。
        final int top = engine.field.getCardCount(p, deckLoc) - 1;
        final ClientCard[] revealed = new ClientCard[count];
        for (int i = 0; i < count && data.remaining() >= 7; i++) {
            int code = data.getInt() & 0x7fffffff;
            data.position(data.position() + 3);
            ClientCard c = engine.field.getCard(p, deckLoc, top - i);
            revealed[i] = c;
            if (c != null && code != 0) {
                c.setCode(code);
                // 卡组顶公开翻开属双方可见信息：纯单人隐藏对方信息时回合切换不遗忘
                c.publicKnown = true;
            }
            DuelLogDialog.addLog("*[" + DataManager.get().getName(code) + "]", code);
        }
        // L2464-2481：第二段逐张翻开揭示动画（滑出堆叠→旋转到面朝相机亮出卡面→停留→转回盖回）。
        // 对方卡组：揭示结束后遗忘临时公开的卡码，卡组查看列表不得持续亮出这些卡（见 forgetRevealedDeckCode）
        if (count > 0 && !engine.replaySkip) {
            scheduleTopReveal(revealed, (p == 1) ? 0.15f : -0.15f, count, p == 1 && !engine.replayMode);
        }
        postFieldChanged();
    }

    /** 翻开额外卡组顶卡（对齐 duelclient.cpp MSG_CONFIRM_EXTRATOP L2484-2519，与卡组顶同类揭示动画）：
     *  此前该消息在 GameMessageParser 无 case、完全未处理，翻开额外顶卡既无动画也无揭示音效。 */
    public void applyConfirmExtratop(int player, int count, ByteBuffer data) {
        Log.d(TAG, "ConfirmExtratop: player=" + player + " count=" + count);
        final int p = engine.localPlayer(player);
        final int extraLoc = CardLocation.Extra.value();
        if (!engine.replaySkip)
            engine.soundManager.playSoundEffect(SoundManager.SFX.REVEAL);
        DuelLogDialog.addLog(DuelLogDialog.sysFormat(207, "翻开卡组上方%d张卡：", count));
        final int top = engine.field.getCardCount(p, extraLoc) - 1;
        final ClientCard[] revealed = new ClientCard[count];
        for (int i = 0; i < count && data.remaining() >= 7; i++) {
            int code = data.getInt() & 0x7fffffff;
            data.position(data.position() + 3);
            ClientCard c = engine.field.getCard(p, extraLoc, top - i);
            revealed[i] = c;
            if (c != null && code != 0) {
                c.setCode(code);
                // 额外卡组顶公开翻开属双方可见信息：纯单人隐藏对方信息时回合切换不遗忘
                c.publicKnown = true;
            }
            DuelLogDialog.addLog("*[" + DataManager.get().getName(code) + "]", code);
        }
        // L2502-2518：额外顶卡翻开揭示，与卡组顶同一套逐张动画（shift 随席位）；
        // 对方额外卡组同样在揭示结束后遗忘临时卡码（查看列表不得持续公开）
        if (count > 0 && !engine.replaySkip) {
            scheduleTopReveal(revealed, (p == 1) ? 0.15f : -0.15f, count, p == 1 && !engine.replayMode);
        }
        postFieldChanged();
    }

    /**
     * 卡组 / 额外顶卡逐张翻开揭示动画的串行调度（对齐 duelclient.cpp MSG_CONFIRM_DECKTOP/
     * MSG_CONFIRM_EXTRATOP 逐张 WaitFrameSignal 的时序）：第 i 张在 i*step 帧后滑出翻开（5 帧），
     * 停留 holdFrames 帧后 5 帧转回原位盖回卡背，再清除揭示态；count>5 时停留缩短（同 C++
     * count>5?12:45）。整段以 {@code animHoldUntilMs} 持统一动画闸门，令后续消息串行等待揭示播完。
     * 回放快进（instantPlace）下 revealTopCardOut/moveCardAnimated 自动同步落位、不排程不持闸。
     * @param forgetAfter 揭示结束是否遗忘临时公开的卡码（对方卡组/额外，非回放）
     */
    private void scheduleTopReveal(ClientCard[] revealed, float shift, int count, boolean forgetAfter) {
        if (engine.field.instantPlace) {
            // 快进重排：只同步落位（卡码已写回），不排程翻开动画、不持闸
            for (ClientCard c : revealed) {
                if (c == null) continue;
                engine.field.revealTopCardOut(c, 0f, 1);
                if (forgetAfter) forgetRevealedDeckCode(c);
            }
            return;
        }
        final long holdFrames = count > 5 ? 12 : 45;
        final long stepMs = (holdFrames + 6) * 17L;
        long lastEndMs = 0L;
        for (int i = 0; i < revealed.length; i++) {
            final ClientCard c = revealed[i];
            if (c == null) continue;
            final long base = i * stepMs;
            // 以下三段演出排程均走会话代次入口（GameEngine::postDelayedOnSession）：它们直接改写
            // GameField 卡片态，而区域列表对象跨会话复用，旧会话排下的揭示/盖回调度不得逃逸
            // 到下一场（退出回放马上点播下一个录像即会命中）
            engine.postDelayedOnSession(base, () -> {
                engine.field.revealTopCardOut(c, shift, 5);
                if (engine.listener != null) engine.listener.onFieldChanged();
            });
            engine.postDelayedOnSession(base + holdFrames * 17L, () -> {
                engine.field.moveCardAnimated(c, 5);
                if (engine.listener != null) engine.listener.onFieldChanged();
            });
            engine.postDelayedOnSession(base + (holdFrames + 6) * 17L, () -> {
                c.top_reveal = false;
                // 揭示只是临时亮出：翻回卡背盖回原位后即遗忘对方卡码
                if (forgetAfter) forgetRevealedDeckCode(c);
                if (engine.listener != null) engine.listener.onFieldChanged();
            });
            lastEndMs = base + (holdFrames + 6) * 17L;
        }
        engine.animHoldUntilMs = System.currentTimeMillis() + lastEndMs + 50L;
    }

    /**
     * 顶卡揭示结束后遗忘临时公开的卡码（用户规格，对齐 C++ 的查看行为）：确认效果只是短暂
     * 亮出卡面，不是持续公开——不清掉的话，随后点击对方卡组的「查看」列表会按卡码亮出这些卡的
     * 卡图，等于告诉我方它们回到卡组后的位置，违反规则。必须连同 chain_code 一起清：只走
     * setCode(0) 会把旧码备份进 chain_code，{@code displayCode()} 与列表回退仍能读到真实身份。
     * 卡组翻转态（天变地异）下本就正面朝上的顶卡、表侧额外卡不清（身份在桌面持续公开）；
     * 我方卡组不清（本方牌组内容本就已知）；回放全量视角由调用方排除。
     */
    private void forgetRevealedDeckCode(ClientCard c) {
        if (c == null) return;
        c.top_reveal = false;
        if (c.location == CardLocation.Deck.value()
                && engine.field.deckReversed != c.is_reversed) return; // 翻转卡组中正面朝上
        if (c.location == CardLocation.Extra.value() && c.isFaceUp()) return;
        c.code = 0;
        c.chain_code = 0;
        c.publicKnown = false;
    }

    /**
     * 场上里侧卡「翻开确认→停留→盖回」整批动画（对齐 duelclient.cpp MSG_CONFIRM_CARDS
     * field_confirm 分支 L2571-2608）：Wait(5) 后逐卡启动 5 帧原地翻开（revealFieldCard，
     * 对应 C++ dRot=π/5 + is_moving）并在停留段置 is_highlighting（C++ L2579），持闸 90 帧
     *（C++ L2602 实况 WaitFrameSignal(90)）后整批 MoveCard(5) 转回里侧落位盖回卡背并取消
     * 高亮，末尾清除 top_reveal。整段以 {@code animHoldUntilMs} 持统一动画闸门，令后续消息
     * 串行等待确认播完（等价 C++ 屏障）。回放快进（replaySkip，同 C++ isReplaySkiping 开头
     * 直接 return）与快进落位（instantPlace）下不排程、不持闸。
     */
    private void scheduleFieldConfirmReveal(List<ClientCard> cards) {
        // 回放快进（同 C++ isReplaySkiping 在本消息开头直接 return 不播）与即时落位：不排程、不持闸
        if (engine.replaySkip || engine.field.instantPlace) return;
        final long holdFrames = 90L;
        final long flipStart = 5L * 17L;                    // C++ L2572 WaitFrameSignal(5)
        final long coverStart = flipStart + 5L * 17L + holdFrames * 17L; // 翻开 5 帧 + 停留
        final long endMs = coverStart + 5L * 17L;           // 盖回 5 帧
        // 停留段高亮自 flipStart 起算，到 coverStart 盖回那一步收口，中间恰为 5+90 帧
        final long highlightFrames = 5L + holdFrames;
        engine.postDelayedOnSession(flipStart, () -> {
            for (ClientCard c : cards) {
                if (c == null || c.location == 0) continue;
                engine.field.revealFieldCard(c, 5);
                // C++ L2579：停留段高亮框。登记进 DuelEventHandler 的可取消表（新局/转屏
                // 可由 cancelPendingHighlights 撤下残留定时器），到期时刻与下方盖回同帧
                engine.duelEvents.lightCard(c, highlightFrames);
            }
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        engine.postDelayedOnSession(coverStart, () -> {
            for (ClientCard c : cards) {
                if (c == null || c.location == 0) continue;
                engine.field.moveCardAnimated(c, 5);        // C++ L2605：转回里侧落位盖回
                // C++ L2606：取消高亮。收口仍以本步为准（与盖回同批、时序不变），
                // cancelHighlight 同时撤掉那个同帧到期的兜底任务
                engine.duelEvents.cancelHighlight(c);
            }
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        engine.postDelayedOnSession(endMs, () -> {
            for (ClientCard c : cards) c.top_reveal = false;
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        // 取 max 不缩短既有更长持闸（紧随的 MSG_SHUFFLE_SET_CARD 等短持闸消息会覆盖本字段）
        engine.animHoldUntilMs = Math.max(engine.animHoldUntilMs,
                System.currentTimeMillis() + endMs + 50L);
    }

    public void applyConfirmCards(int player, int skipPanel, int count, ByteBuffer data) {
        // 对齐 duelclient.cpp MSG_CONFIRM_CARDS L2527-2532：非回放快进时播 reveal 音效 + 记日志
        if (!engine.replaySkip)
            engine.soundManager.playSoundEffect(SoundManager.SFX.REVEAL);
        DuelLogDialog.addLog(DuelLogDialog.sysFormat(208, "确认%d张卡：", count));

        int start = data.position();
        int panelCount = 0; // 面板确认卡数（loc&0x41，对齐 duelclient.cpp L2546-2566 与 CardSelectController 过滤）
        // 场上确认卡（对齐 C++ L2527 field_confirm：非卡组/额外的 loc，含手卡/坟地等，但翻开动画
        // 仅对场上里侧卡触发，同 C++ L2581/2591 的 POS_FACEUP 跳过）
        final List<ClientCard> fieldConfirm = new ArrayList<>();
        // 卡组/额外（l & 0x41）整条确认只有单卡（count==1）时：C++ L2549-2561 不弹面板，
        // 而是像 DECKTOP 揭示一样把那张卡从堆叠里滑出翻开、停留 45 帧再盖回（用户规格：
        // 先让双方看见翻开的卡面再弹选择窗）。多卡时走确认面板，不在此动画
        ClientCard pileSingle = null;
        float pileSingleShift = -0.15f;
        boolean pileSingleForget = false;
        for (int i = 0; i < count && data.remaining() >= 7; i++) {
            int code = data.getInt() & 0x7fffffff;
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            if ((loc & 0x41) != 0) panelCount++;
            DuelLogDialog.addLog("*[" + DataManager.get().getName(code) + "]", code);
            // 对齐 duelclient.cpp MSG_CONFIRM_CARDS L2542-2544：确认消息自带真实卡码，必须
            // 写回卡对象。客机加入遮蔽型外部服务器时「卡组→手卡」的 MSG_MOVE 卡码为 0，
            // 真实卡码只由本消息（入手后公开确认，loc=手卡，服务器向双方转发）送达；旧实现
            // 只记日志不写码，对方手卡因缺码不翻面，随后 MSG_SHUFFLE_HAND 直接洗切盖回卡背
            int lp = engine.localPlayer(ctrl);
            ClientCard pcard = engine.field.getCard(lp, loc, seq);
            if (pcard != null && code != 0) {
                boolean newlyKnown = pcard.code == 0;
                pcard.setCode(code);
                // 本消息属公开确认（本内置服务端已将非卡组确认广播给全部席位）：标记为规则上公开，
                // 纯单人隐藏对方信息时回合切换不遗忘（卡组顶确认仅发本人，不在此列）
                if ((loc & CardLocation.Deck.value()) == 0) pcard.publicKnown = true;
                // 首次经确认拿到卡码的手卡补翻面揭示（对齐 C++ L2577-2578 手卡高亮展示）；
                // 卡码已在 MSG_MOVE 路径已知（公开区来源入手）时揭示窗口已开，
                // 不重复播放，本机作为主机的既有观感保持不变
                if (newlyKnown && loc == CardLocation.Hand.value() && !engine.field.instantPlace) {
                    applyMoveToHandReveal(lp, pcard);
                } else if ((loc & CardLocation.Onfield.value()) != 0
                        && (pcard.position & GameField.POS_FACEDOWN) != 0) {
                    // 盖放到场上的里侧卡（来自卡组/墓地/除外/额外，确认消息把真实卡码送达本区）：
                    // 收集后统一播「原地翻开确认→停留→盖回」动画（对齐 C++ L2571-2608）
                    fieldConfirm.add(pcard);
                }
                // 卡组/额外（l & 0x41）的确认属临时公开（C++ L2549-2566）：
                // 单卡（count==1）登记翻开动画，动画收尾时遗忘对方卡码；
                // 多卡走确认面板（面板条目自带通讯卡码，不依赖卡对象身份），此处立即遗忘——
                // 否则事后点击卡组/额外的查看列表会按卡码持续亮出这些卡，暴露其回到卡组后的位置
                if ((loc & 0x41) != 0) {
                    if (count == 1) {
                        pileSingle = pcard;
                        // C++ L2550-2552：shift 恒 -0.15，唯我方额外卡组（c==0 && l==0x40）取 +0.15
                        pileSingleShift = (lp == 0 && (loc & 0x7f) == 0x40) ? 0.15f : -0.15f;
                        pileSingleForget = lp == 1 && !engine.replayMode;
                    } else if (lp == 1 && !engine.replayMode) {
                        forgetRevealedDeckCode(pcard);
                    }
                }
            }
        }
        // 卡组/额外单卡确认：滑出翻开→停留 45 帧→盖回（同 C++ L2549-2561 逐帧时序）。
        // 排程同时置统一动画闸门，后续「回到卡组最上面/最下面」的选项窗将等揭示播完才对话
        if (pileSingle != null && !engine.replaySkip) {
            scheduleTopReveal(new ClientCard[]{pileSingle}, pileSingleShift, 1, pileSingleForget);
        }
        // 场上里侧确认动画：整批同时翻开、持闸停留、同时盖回（C++ 对 field_confirm 即整批同起同落）
        if (!fieldConfirm.isEmpty()) {
            scheduleFieldConfirmReveal(fieldConfirm);
        }
        // 日志读取后回退缓冲位置，供下方确认面板复用条目数据
        data.position(start);
        // 前置 1 字节 skipPanel 转发 UI（duelclient.cpp L2607：skip_panel 时不弹面板）
        ByteBuffer packed = ByteBuffer.allocate(1 + data.remaining()).order(ByteOrder.LITTLE_ENDIAN);
        packed.put((byte) skipPanel);
        packed.put(data);
        packed.flip();
        // 对齐 duelclient.cpp L2610-2620：将弹确认面板（!skip_panel && panel_confirm 非空、且整条确认
        // 非单卡、且非观战/非快进）时，在派发链上同步持有消息闸门，使 drainPendingMsgs 处理完本条
        // MSG_CONFIRM_CARDS 后立即断链，后续 msg 挂起直到对话框确认释放（C++ actionSignal.Wait() 的
        // Java 等价）。C++ 只在 count!=1 时把卡组/额外卡放进 panel_confirm（count==1 走单卡翻卡动画），
        // 故面板判据是 count>1 && panelCount>0；判定与 CardSelectController.showConfirmCardsDialog
        // 的显示条件一致；弹不出时由其释放。
        if (skipPanel == 0 && count > 1 && panelCount > 0
                && !engine.replaySkip && !engine.replayMode && !engine.isSpectator()) {
            engine.holdMsgGateForDialog();
        }
        engine.mainHandler.post(() -> {
            // duelclient.cpp L2563-2564：录像（isReplay）时面板确认卡根本不进 panel_confirm，
            // 永远不弹确认面板，直接跳过此确认环节继续播放（不持闸、不等点确定）；
            // 回放快进重排同样不叠加确认面板（落点后无需回补）
            if (engine.replayMode || engine.replaySkip) {
                engine.releaseMsgGateForDialog(); // 不会弹：释放上方可能已同步持有的闸门，避免永久挂起
                return;
            }
            if (engine.listener != null) {
                engine.listener.onSelectRequired(27, packed);
            } else {
                engine.releaseMsgGateForDialog(); // 无监听可弹窗：释放上方同步持有的闸门
            }
        });
    }

    // ==== MSG_SHUFFLE_DECK / MSG_SHUFFLE_HAND ====

    public void applyShuffleDeck(ByteBuffer data) {
        // duelclient.cpp MSG_SHUFFLE_DECK L2620-2657：卡组不足 2 张直接返回（无声无动画）
        final int p = engine.localPlayer(data.get() & 1);
        final List<ClientCard> deck = engine.field.players[p].deck;
        // 不足 2 张直接返回：定长列表的 size() 是容量，判据必须取实际张数
        if (engine.field.getCardCount(p, CardLocation.Deck.value()) < 2) return;
        final boolean rev = engine.field.deckReversed;
        if (rev) {
            // L2626-2631：先置 deck_reversed=false 使正向排布为新落点，逐张 10 帧移过去，
            // WaitFrameSignal(10)（is_moving 占住闸门 10 帧）
            engine.field.deckReversed = false;
            for (ClientCard c : deck) {
                if (c != null) engine.field.moveCardAnimated(c, 10);
            }
        }
        // L2633-2636：抖动前逐张清卡码与 is_reversed（卡组以背面呈现）；5 轮抖动延迟到
        // 正向排布到位后启动（30 帧单动画，期间 aniFrame>0 持续占住统一动画闸门）
        final long preDelay = rev ? 170L : 0L;
        Runnable shuffleWork = () -> {
            for (ClientCard c : deck) {
                if (c != null) {
                    c.setCode(0);
                    c.is_reversed = false;
                }
            }
            engine.soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE); // L2638
            for (ClientCard c : deck) {
                if (c != null) engine.field.startDeckShake(c);
            }
            // L2651-2655：抖完 5 轮后恢复倒转标记并 10 帧移回倒转排布（延迟 30 帧接在抖动后）
            if (rev) {
                engine.field.deckReversed = true;
                for (ClientCard c : deck) {
                    if (c != null) engine.field.moveCardAnimated(c, 10, 30);
                }
            }
        };
        if (engine.field.instantPlace) {
            // 回放快进重排（即时落位）：不持闸，整段直接同步执行
            shuffleWork.run();
        } else {
            // 统一闸门必须在派发本条 MSG_SHUFFLE_DECK 时就同步持有、覆盖「正向排布→抖动→
            // 倒转排布」整段并留余量。C++ 靠 WaitFrameSignal 把整段洗牌同步阻塞在消息线程上，
            // 紧随其后的 MSG_DECK_TOP（field.cpp L996-1007：翻转态下洗牌后重新揭示新顶卡）要等
            // 洗牌彻底结束才处理；旧实现把持闸写在延迟的 shuffleWork 里，闸门会在正向排布结束、
            // shuffleWork 尚未运行（deck_reversed 仍为临时 false）时先放开，使 MSG_DECK_TOP 抢先写
            // 顶卡卡码、随即又被 shuffleWork 的 setCode(0) 抹掉——即天变地异洗牌后顶卡变暗、
            // 直到下次抽卡重新揭示的泄露式缺陷
            engine.animHoldUntilMs = System.currentTimeMillis()
                    + preDelay + 30L * 17L + (rev ? 10L * 17L : 0L) + 150L;
            // 会话代次排程：shuffleWork 按引用持有 players[p].deck 这一列表实例（跨会话复用），
            // 旧会话的洗牌调度若逃逸到下一场，会把新会话刚建好的整叠卡组卡码全清成背面
            engine.postDelayedOnSession(preDelay, shuffleWork);
        }
        postFieldChanged();
    }

    /**
     * 天变地异等「整个卡组翻转」效果（对齐 duelclient.cpp MSG_REVERSE_DECK L2782-2791）。
     * <p>卡组卡的朝向在本端不是 position 字段（ocgcore 无里/外侧概念，翻转后 position 仍是里侧），
     * 而由 {@code GameFieldGeometry} 的 DECK 分支按 {@code back = (deckReversed == is_reversed)}
     * 决定 rotY（同 client_field.cpp L826-851）。故本消息必须先把 {@code field.deckReversed} 取反，
     * 再把双方卡组逐张 {@code moveCardAnimated(c, 10)}：落点与 rotY 随之翻转，形成整叠卡组
     * 10 帧翻面动画（此前实现只 postFieldChanged、既不翻转标记也无动画，即用户反馈的
     * 「天变地异没有翻转动画」）。
     * <p>C++ 在回放快进下只翻标记不播动画；本端 {@code moveCardAnimated} 在 {@code instantPlace}
     * 时内部同步落位、不产生 aniFrame，语义等价，故只需按同一闸门决定是否持闸。
     * 本消息无载荷、无音效（同 C++）。
     */
    public void applyReverseDeck() {
        engine.field.deckReversed = !engine.field.deckReversed;
        for (int p = 0; p < 2; p++) {
            final List<ClientCard> deck = engine.field.players[p].deck;
            for (ClientCard c : deck) {
                if (c != null) engine.field.moveCardAnimated(c, 10);
            }
        }
        // 10 帧整叠翻面期间持统一动画闸门，令后续消息串行等待（快进落位时不持闸）
        if (!engine.field.instantPlace) {
            engine.animHoldUntilMs = System.currentTimeMillis() + 10L * 17L + 100L;
        }
        postFieldChanged();
    }

    /**
     * 卡组顶卡下发（对齐 duelclient.cpp MSG_DECK_TOP L2792-2804）：引擎在卡组翻转后为双方各发一条
     * 本消息，携顶卡卡码（bit31 = 该卡在翻转后仍应朝下，即 position 为 POS_FACEUP_DEFENSE）。
     * 此前实现丢弃 seq、且 handler 只 postFieldChanged 不写卡码，导致卡组翻成正面朝上后
     * 最上方那张卡既无卡图（code==0 走卡背兜底）、点击也看不了详情（卡详面板对 code&lt;=0 只显示默认）。
     * seq 自卡组顶往下计数，本端以 {@code getCardCount-1-seq} 定位（同 applyConfirmDecktop）。
     */
    public void applyDeckTop(int player, int seq, int code) {
        final int p = engine.localPlayer(player);
        final int deckLoc = CardLocation.Deck.value();
        final int top = engine.field.getCardCount(p, deckLoc) - 1;
        ClientCard c = engine.field.getCard(p, deckLoc, top - seq);
        if (c == null) return;
        c.setCode(code & 0x7fffffff);
        // 卡组顶公开揭示（天变地异翻转后下发的顶卡卡码）：双方可见，回合切换不遗忘
        c.publicKnown = true;
        boolean rev = (code & 0x80000000) != 0;
        if (c.is_reversed != rev) {
            // 该卡相对整叠朝向需要反着摆（翻转卡组中仍朝下的一张）：置 is_reversed 并 5 帧翻过去
            c.is_reversed = rev;
            engine.field.moveCardAnimated(c, 5);
            if (!engine.field.instantPlace) {
                engine.animHoldUntilMs = System.currentTimeMillis() + 5L * 17L + 50L;
            }
        }
        postFieldChanged();
    }

    public void applyShuffleHand(ByteBuffer data) {
        // duelclient.cpp MSG_SHUFFLE_HAND L2659-2701：服务端已按洗后顺序重排并重发全部手卡，
        // 此刻列表已是新布局；动画为 聚拢→停留→换面→回新布局 的单条关键帧动画。
        // 本方法是洗切手卡动画的**唯一入口**：效果入手只揭示不洗切（见 applyMoveToHandReveal），
        // 洗切一律等引擎为「非抽卡入手」发出的 MSG_SHUFFLE_HAND 播放一次，避免重复洗切。
        final int p = engine.localPlayer(data.get() & 1);
        final int count = data.get() & 0xFF;
        final List<ClientCard> hand = engine.field.players[p].hand;
        // 洗切接管该侧手牌：入手的揭示蚂蚁线到此为止
        engine.field.revealHighlightCards.clear();
        // 读取新卡面（L2689-2692 在聚拢停留段才 SetCode），停留段后延迟换入，
        // 避免对手视角背面卡在聚拢前因 code 非 0 而提前亮出正面
        final int[] newCodes = new int[count];
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            newCodes[i] = data.getInt();
        }
        if (engine.field.instantPlace) {
            // 回放快进重排：不播聚拢/翻面动画，同步换入洗后新卡面（延迟换面会逃逸到排空后）
            int sidx = 0;
            for (ClientCard c : hand) {
                if (c == null) continue;
                if (sidx < count) setHandCode(c, newCodes[sidx] & 0x7fffffff);
                c.clearDescHints();
                sidx++;
            }
            postFieldChanged();
            return;
        }
        if (count > 1) {
            engine.soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE); // L2663-2664
        }
        // 对齐 C++ L2669-2681：对方手卡先进行一次整体翻面（聚拢 + 卡背朝外）。
        // 翻面由 updateHandFlip 依换入后的卡码自动推进；聚拢由下方 startHandShuffle 的关键帧统一驱动。
        // 旧实现在此直接置 is_moving/aniFrame 却未设 animFrom/animTo，旧端点（多为 0）会把
        // 手卡错误地抽向世界原点（画面上落在侧列/对方除外区一带）后再飞回——即用户反馈的假飞行。
        int maxTotal = 0;
        for (ClientCard c : hand) {
            if (c == null) continue;
            // 洗切接管：仍处于冻结待码的入手卡（确认码未到达）释放冻结，随洗切动画
            // 从卡组坐标归位到手牌，不致卡在卡组顶
            if (c.pendingFaceupAdd) {
                c.pendingFaceupAdd = false;
                c.revealHeld = false;
            }
            engine.field.startHandShuffle(c);
            maxTotal = Math.max(maxTotal, c.animTotalFrame);
        }
        if (maxTotal > 0) {
            // 停留段末（回位前 1 帧，对应 C++ gather+Wait(11) 后的 SetCode）主线程换入新卡面；
            // 对方手卡在遮蔽视图里卡码为 0，换面后 handFlipT 自动从正面翻回卡背（洗切的盖回段）
            final long revealDelay = (maxTotal - 6L) * 17L;
            // 会话代次排程：本调度按引用持有 players[p].hand 列表实例并携旧消息的 newCodes[]，
            // 逃逸到下一场会把新录像刚入手的手卡换成上一个录像的卡面
            engine.postDelayedOnSession(revealDelay, () -> {
                int idx = 0;
                for (ClientCard c : hand) {
                    if (c == null) continue;
                    if (idx < count) setHandCode(c, newCodes[idx] & 0x7fffffff);
                    c.clearDescHints(); // L2691：desc_hints.clear()
                    idx++;
                }
                if (engine.listener != null) engine.listener.onFieldChanged();
            });
            // 统一动画闸门持有时长 = 整段关键帧动画 + 回位尾帧余量
            engine.animHoldUntilMs = System.currentTimeMillis() + (maxTotal + 5L) * 17L;
        } else if (count > 0) {
            // 手卡列表为空（无卡可动画）：直接换面，保持与旧实现一致的同步语义
            int idx = 0;
            for (ClientCard c : hand) {
                if (c == null) continue;
                if (idx < count) setHandCode(c, newCodes[idx] & 0x7fffffff);
                c.clearDescHints();
                idx++;
            }
        }
        postFieldChanged();
    }

    /** 洗切额外卡组（对齐 duelclient.cpp MSG_SHUFFLE_EXTRA L2705-2733）：此前该消息在
     *  GameMessageParser 无 case、完全未处理，洗切额外卡组既无抖动动画也无 shuffle 音效。
     *  仅里侧（非表侧）额外卡参与抖动与换码；不足 2 张直接返回（同 C++ L2708，无声无动画）。 */
    public void applyShuffleExtra(int player, int count, ByteBuffer data) {
        final int p = engine.localPlayer(player);
        final List<ClientCard> extra = engine.field.players[p].extra;
        // 收集里侧额外卡（对齐 C++ !(position & POS_FACEUP)）
        final List<ClientCard> facedowns = new ArrayList<>();
        for (ClientCard c : extra) {
            if (c != null && (c.position & GameField.POS_FACEUP) == 0) facedowns.add(c);
        }
        if (facedowns.size() < 2) return;
        // L2710-2712：非回放快进、count>1 时播 shuffle 音效
        if (!engine.replaySkip && count > 1)
            engine.soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE);
        // L2713-2727：5 轮抖动（复用 startDeckShake 的 30 帧单动画，仅里侧卡；instantPlace 下其内部同步落位）
        for (ClientCard c : facedowns) engine.field.startDeckShake(c);
        if (!engine.field.instantPlace) {
            engine.animHoldUntilMs = System.currentTimeMillis() + 30L * 17L + 100L;
        }
        // L2729-2731：抖后逐张写入洗后卡码（里侧卡以背面呈现，换码不露正面）
        for (ClientCard c : facedowns) {
            if (data.remaining() >= 4) c.setCode(data.getInt() & 0x7fffffff);
        }
        postFieldChanged();
    }

    /** 洗切换面写码：回放遮蔽保护态、或入手揭示持闸窗口内的对方手卡，洗后码为遮蔽零时
     *  不用零码盖掉已揭示的真实卡码（实况遮蔽语义不变，窗口结束自动恢复）。
     *  <p>真正写入遮蔽零码时（走到 setCode(0)）连同 chain_code 一并清零：setCode(0) 会把此前
     *  MSG_CONFIRM_CARDS 揭示过的真实卡码备份进 chain_code，使 {@code displayCode()} 在洗切遮蔽后
     *  仍返回该码——点击背面手卡因此能看到详情与 tip。gframe 手卡直接取 code（duelclient.cpp
     *  MSG_SHUFFLE_HAND L2690 SetCode + L2691 desc_hints.clear），遮蔽即 code=0、无任何身份信息，
     *  chain_code 从不参与手卡展示；故此处遗忘揭示身份，直到该卡被正面放到场上才重新亮码。
     *  早退分支（遮蔽保护 / 持闸窗口）不动，保持已揭示卡面不受影响。 */
    private static void setHandCode(ClientCard c, int newCode) {
        if (newCode == 0 && (GameField.preserveMaskedHandCode || c.revealHeld) && c.code != 0) return;
        c.setCode(newCode);
        if (newCode == 0) c.chain_code = 0;
    }

    /**
     * 卡片从公开区（墓地 / 除外区 / 场上等）经效果加入手卡（引擎对此类移动发 MSG_MOVE 而非
     * MSG_DRAW）：把入手的卡亮出到手牌并施加行进蚂蚁线高亮；<b>对方</b>卡额外做「卡背→正面」
     * 翻面以供确认（仅当本端收到的这条 MSG_MOVE 带真实卡码时成立：公开来源、回放/单人全量视角；
     * 主机侧对私有入手一律遮蔽卡码 single_duel.cpp L969-971，此时卡码只可能由 MSG_CONFIRM_CARDS
     * 补足，无确认则卡保持背面，不得翻面），
     * <b>己方</b>卡本就正面、不翻给对方看，只高亮展示。
     *
     * <p>洗切不在这里合成：引擎随后会为「非抽卡入手」发出 MSG_SHUFFLE_HAND，由
     * {@link #applyShuffleHand} 唯一播放一次。旧实现在此对整列手卡补放一次 startHandShuffle、
     * 尾段又整列 moveCardAnimated，与引擎的洗切叠加造成「确认动画之后洗切手卡播多次」。
     *
     * <p>不逐张持闸也能工作：统一动画屏障（GameEngine.drainPendingMsgs）在任一消息产生动画后
     * 即关闭并 break，所以连续的 MSG_MOVE 天然串行，无需旧版的 50ms 去抖批次。
     * <p>
     * 本路径不播任何音效：duelclient.cpp 的 MSG_MOVE 只在除外/破坏时出声，非抽卡入手无声；
     * 确认卡类的 reveal 音效统一由 MSG_CONFIRM_DECKTOP / MSG_CONFIRM_EXTRATOP / MSG_CONFIRM_CARDS
     * 入口发（旧实现在这里额外响一声 REVEAL，与本端自家「翻面确认」观感绑在一起而与桌面版不一致）。
     */
    public void applyMoveToHandReveal(int localPlayer, ClientCard arrivingCard) {
        if (arrivingCard == null || engine.field.instantPlace) return;
        // 冻结待码释放：本卡自 MSG_MOVE 起停在卡组顶坐标等码，现卡码已由
        // MSG_CONFIRM_CARDS 写入——直接以正面从卡组位飞入手卡（翻面进度置满，不走
        // 卡背翻开），消除「背面入手→翻开」两步观感
        boolean faceupEntry = arrivingCard.pendingFaceupAdd;
        if (faceupEntry) {
            arrivingCard.pendingFaceupAdd = false;
            if (arrivingCard.code != 0) arrivingCard.handFlipT = 1f;
            engine.field.moveCardAnimated(arrivingCard, 10);
        }
        // 揭示持闸窗口开启：窗口内本卡免疫遮蔽零码刷新（见 ClientCard.revealHeld），
        // 确保无论服务端是否解除 MSG_MOVE→HAND 遮蔽，已拿到的卡码都能支撑完整翻面确认
        arrivingCard.revealHeld = true;
        // localPlayer 已由调用方经 engine.localPlayer 转为本地视角索引：1 即对方席位
        // 公开手卡模式（录像/纯单人）不做「卡背起手→翻正」：两侧手卡本就持续公开、卡码已在手，
        // 效果抽卡（卡组→手卡走本 MSG_MOVE 分支）应直接正面飞入，与通常抽卡（MSG_DRAW）及 C++ 同构
        //（用户规格）；正常决斗/观战仍保留对方侧翻正确认不变
        final boolean publicHand = engine.revealsBothHands();
        final boolean flip = localPlayer == 1 && !publicHand;
        if (publicHand && !faceupEntry) {
            // 复用卡组顶旧对象时 handFlipT 可能残留上次作为手卡/洗切被置的 0f，若不吸附终态，
            // updateHandFlip 会把它 0→1 逐帧翻正，正是「先里侧抽入再翻到正面」的来源
            arrivingCard.handFlipT = arrivingCard.code != 0 ? 1f : 0f;
        }
        if (!engine.field.revealHighlightCards.contains(arrivingCard)) {
            engine.field.revealHighlightCards.add(arrivingCard);
        }
        // 揭示只把对方卡的翻面进度归零（卡背起手），5 帧内由 updateHandFlip 依卡码翻到正面；
        // 正面飞入（faceupEntry）的卡全程保持正面，不再归零翻面；
        // 不打断卡片飞入手牌的 is_moving 动画，于是观感为「飞进来 + 边落位边翻开」
        engine.field.startHandReveal(arrivingCard, flip && !faceupEntry);

        // （已移除旧实现在此“向中心聚拢”的假移动：它只置 is_moving/aniFrame 而不设 animFrom/animTo，
        //   遗留端点会把卡从错误坐标起飞；聚拢语义由上方飞入手牌动画 + 下方持闸展示承担）
        // 揭示持闸：飞入 10 帧 + 亮出展示 14 帧（对齐 C++ 翻面后 WaitFrameSignal 的停留段）。
        // 持闸期间后续消息（含引擎的 MSG_SHUFFLE_HAND）不放行，洗切紧接在揭示之后播一次
        final long hold = 24L * 17L;
        engine.animHoldUntilMs = System.currentTimeMillis() + hold;
        final ClientCard card = arrivingCard;
        engine.postDelayedOnSession(hold, () -> {
            // 展示结束：解除持闸保护，手卡遮蔽语义恢复正常；清除行进蚂蚁线，
            // 否则 revealHighlightCards 不清空 → 蚂蚁线一直跟着该卡
            //（会话已切换时本任务不执行：卡对象已随场作废，revealHighlightCards 也已清空）
            card.revealHeld = false;
            engine.field.revealHighlightCards.remove(card);
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        postFieldChanged();
    }

    /**
     * 盖放卡洗牌（对齐 duelclient.cpp MSG_SHUFFLE_SET_CARD L2805-2857）。载荷首字节是
     * <b>区域</b>（LOCATION_MZONE=0x04 / LOCATION_SZONE=0x08，不是玩家索引！旧实现把它当 player
     * 用，整条消息只重绘了一次，既没洗牌也没音效），后接 count(1) + 前段 count×[c l s ss]
     *（洗牌前各卡所在格）+ 后段 count×[c l s ss]（洗牌后目标格）。
     * <p>
     * 三段动作同 C++：① 逐张 {@code SetCode(0)}（洗过之后盖放卡身份不再公开）并向中场聚拢 10 帧；
     * ② 停留至第 20 帧（L2835 {@code WaitFrameSignal(20)} 含聚拢的 10 帧）；③ 按后段做两格互换后响
     * shuffle，并把本体与各自超量素材 {@code MoveCard(10)} 回到交换后的新格（L2851-2856）。
     * <p>
     * 与 C++ 的唯一差异是时序实现：C++ 阻塞消息线程，本端结构交换必须在派发时同步做完（后续消息
     * 按新格号解读场地），动画则用两段排程复现同样的「聚拢—停留—回位」观感并整段持闸。
     * <p>
     * 因此视觉处理放在结构交换之后：正常态起聚拢（聚拢目标 X=3.95 与格号无关，换个位置对可见结果
     * 无差异）；快进/重算态（{@code instantPlace} 与 {@code replaySkip} 同路）按交换后的新格号一次性
     * 落位，并把被换走的 partner 一并落位——旧写法在交换前用旧 sequence 定位、partner 完全不管，
     * 只能靠上游收尾的 {@code refreshAllCards()} 抹平。
     */
    public void applyShuffleSetCard(int zone, int count, ByteBuffer data) {
        if (data == null || count <= 0) return;
        int loc = (zone & CardLocation.MonsterZone.value()) != 0
                ? CardLocation.MonsterZone.value() : CardLocation.SpellZone.value();
        List<ClientCard> mc = new ArrayList<>();
        // 前段（L2817-2832）：取卡并洗成不公开卡码（聚拢动画推到结构交换后再起，见下方）
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            int c = engine.localPlayer(data.get() & 1);
            data.get(); // l（与 lst[c][s] 取卡等价，本端按 loc+seq 定卡）
            int s = data.get() & 0xFF;
            data.get(); // ss
            ClientCard card = engine.field.getCard(c, loc, s);
            mc.add(card);
            if (card == null) continue;
            card.setCode(0);
            card.is_hovered = false;
        }
        // 后段（L2837-2850）：mc[i] 与新格两格互换，序号 ps 取交换前本卡自己的 sequence
        List<ClientCard> partners = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            int c = engine.localPlayer(data.get() & 1);
            int l = data.get() & 0xFF;
            int s = data.get() & 0xFF;
            data.get(); // ss
            ClientCard card = i < mc.size() ? mc.get(i) : null;
            if (card == null || l <= 0) continue; // C++ 的 if (l > 0) 门
            List<ClientCard> list = engine.field.players[c].getLocationList(loc);
            if (list == null || s >= list.size()) continue;
            int ps = card.sequence;
            if (ps < 0 || ps >= list.size()) continue;
            ClientCard swp = list.get(s);
            list.set(ps, swp);
            list.set(s, card);
            card.sequence = s;
            card.controler = c;
            card.location = loc;
            if (swp != null) {
                swp.sequence = ps;
                // gframe 只对 mc[i] 做 MoveCard，忘了动被换到 ps 的对手牌（于是它旧位置卡在那儿、
                // 逻辑格位已变）；本端把互换对手牌一并飞回新格，保证看到的格位就是真实格位
                if (!partners.contains(swp)) partners.add(swp);
            }
        }
        // 结构交换完后才决定视觉：正常态起中场聚拢，快进/重算态（instantPlace 与 replaySkip 同路）
        // 按新格号直接落位（moveCardAnimated 在 instantPlace 下等价 setCardPos 并同步清 chain_code，
        // replaySkip 但未置 instantPlace 时则 1 帧归位，不会把卡留在场地中线），
        // 并兼顾被换到 ps 的 partner（本端比 gframe 多管这一块，否则它像素位置与逻辑格位不一致）
        final boolean skipAnim = engine.field.instantPlace || engine.replaySkip;
        for (ClientCard card : mc) {
            if (card == null) continue;
            if (skipAnim) engine.field.moveCardAnimated(card, 1);
            else engine.field.startSetCardGather(card);
        }
        if (skipAnim) {
            for (ClientCard partner : partners) engine.field.moveCardAnimated(partner, 1);
        }
        postFieldChanged();
        if (skipAnim) return; // 快进/重算只落数据与卡码（同 C++ 的 isReplay && isReplaySkiping 分支）
        // ③ 停留段结束才回位并出声（C++ 把 SHUFFLE 音效放在第二段 WaitFrameSignal 之后，
        //   与卡片飞回新格同步；上一提交暂放在此之前的写法不是桌面版时序）
        final List<ClientCard> moving = mc;
        final List<ClientCard> swapped = partners;
        // 会话代次排程：停留段末尾的回位与 shuffle 音效同样不得跨过会话切换执行，否则
        // 退出上一个录像后下一段开头会凭空响一声洗牌、并把已作废的卡往新场格坐标飞
        engine.postDelayedOnSession(20L * 17L, () -> {
            engine.soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE);
            for (ClientCard card : moving) {
                if (card == null) continue;
                engine.field.moveCardAnimated(card, 10);
                engine.field.moveOverlayMaterials(card, 10);
            }
            for (ClientCard card : swapped) {
                engine.field.moveCardAnimated(card, 10);
                engine.field.moveOverlayMaterials(card, 10);
            }
            postFieldChanged();
        });
        // 整段持闸：聚拢 10 + 停留 10 + 回位 10 + 尾帧，等价 C++ 的 20+11 帧阻塞。
        // 取 max 不覆盖更长的 MSG_CONFIRM_CARDS 揭示持闸，否则 527ms 后闸门提前放开时
        // 魔陷确认卡仍停在揭示位，后续 MSG_MOVE 会与 1700ms 的迟到回位任务交错。
        engine.animHoldUntilMs = Math.max(engine.animHoldUntilMs,
                System.currentTimeMillis() + 31L * 17L);
    }
}
