package cn.garymb.ygomobile.game.gamefield;
import cn.garymb.ygomobile.game.replay.ReplayPosSnap;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import ocgcore.enums.CardPosition;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.utils.YGOUtil;


/**
 * Base layer of the split inheritance chain (GameFieldMotionBase <- GameFieldMotion):
 * owns the field handle, the LP animation state machine, the time / card-count
 * display refreshers, the per-frame card animation engine and the move / bounce
 * primitives. The replay reverse-tween and the deck-shake / hand-shuffle / reveal
 * starters live in the leaf class.
 */
abstract class GameFieldMotionBase {

    protected final GameField field;
    private float lpTickAcc;
    private long lpLastTickNs;


    /**
     * Constructor body anchor kept verbatim so the final field is
     * assigned exactly once from the leaf forwarding constructor.
     */
    protected GameFieldMotionBase(GameField field) {
        this.field = field;
    }

    /**
     * 触发 LP 变化动画（duelclient.cpp MSG_DAMAGE/RECOVER/LPUPDATE/PAY_LPCOST）
     * @param showText true=伤害/回复/支付基本分（先 30 帧浮字再扣减，对齐 MSG_DAMAGE L3583-3585、
     *                 MSG_RECOVER L3612-3614、MSG_PAY_LPCOST L3764-3766 的 lpcstring + WaitFrameSignal(30)+(11)）；
     *                 false=LPUPDATE（无浮字，置 lpframe=10 后直接逐帧过渡，对齐 MSG_LPUPDATE L3666-3667）
     */
    public void startLpChange(int player, int finalLp, int color, String text, boolean showText) {
        if (field.instantPlace) {
            // 回放快进重排：LP 直接到位，不播浮字/扣血动画（闸门不阻塞）
            field.dInfo.lp[player] = finalLp;
            field.lpPending = false;
            field.lpcstring = "";
            lpTickAcc = 0f;
            lpLastTickNs = 0L;
            return;
        }
        field.lpplayer = player;
        field.lpFinal = finalLp;
        field.lpd = (field.dInfo.lp[player] - finalLp) / 10;
        if (showText && text != null) {
            field.lpccolor = color;
            field.lpcstring = text;
            field.lpDelay = 30;
            field.lpframe = 0;
        } else {
            field.lpccolor = 0;
            field.lpcstring = "";
            field.lpDelay = 0;
            field.lpframe = 10;
        }
        field.lpPending = true;
        lpTickAcc = 0f;
        lpLastTickNs = System.nanoTime();
    }

    // 限时/卡数/攻击力对比色：原 0xFFRRGGBB 硬编码集中到 colors.xml（R.color.*），
    // 本类每帧刷新故缓存为类级常量，避免逐帧重复查资源
    protected static final int TIME_GREEN = YGOUtil.c(R.color.pure_green);
    protected static final int TIME_YELLOW = YGOUtil.c(R.color.yellow);
    protected static final int TIME_ORANGE = YGOUtil.c(R.color.timer_orange);
    protected static final int TIME_RED = YGOUtil.c(R.color.pure_red);
    protected static final int TIME_WHITE = YGOUtil.c(R.color.white);
    protected static final int COUNT_AHEAD = TIME_YELLOW;
    protected static final int COUNT_BEHIND = YGOUtil.c(R.color.alert_red_orange);
    protected static final int COUNT_EQUAL = TIME_WHITE;

    /**
     * LP 状态机心跳（由主线程 16ms ticker 调用，等价 DrawMisc L974-979 的推进）：
     * 按距上次心跳的真实流逝时间与动画倍率累积帧数，而非每次心跳固定走 1 帧——
     * 旧写法在主线程繁忙导致 postDelayed(16ms) 实际间隔 25~40ms 时，30+10 帧的扣血动画
     * 会被拖成 1~1.5 秒，lpPending 迟迟不清把统一动画闸门一并拖慢；加速模式下也不缩短。
     * 改为时间驱动后标准 1x 严格按 40 帧（约 667ms）墙钟完成，偶发心跳延迟在下一拍补回。
     */
    public void updateLpAnimation() {
        if (!field.lpPending) {
            lpTickAcc = 0f;
            lpLastTickNs = 0L;
            return;
        }
        long now = System.nanoTime();
        float dtSec = lpLastTickNs == 0L ? (1f / 60f) : (now - lpLastTickNs) / 1e9f;
        lpLastTickNs = now;
        if (dtSec < 0f) dtSec = 0f;
        if (dtSec > 0.1f) dtSec = 0.1f;
        lpTickAcc += dtSec * 60f * Math.max(0.25f, field.speedMultiplier);
        if (lpTickAcc > 16f) lpTickAcc = 16f;
        int guard = 0;
        while (field.lpPending && lpTickAcc >= 1f && guard++ < 16) {
            lpTickAcc -= 1f;
            stepLpOneFrame();
        }
    }

    /** LP 状态机单帧推进（浮字 30 帧 → 扣减 10 帧） */
    private void stepLpOneFrame() {
        if (field.lpDelay > 0) {
            field.lpDelay--;
            if (field.lpDelay == 0) field.lpframe = 10;
            return;
        }
        if (field.lpframe > 0) {
            field.dInfo.lp[field.lpplayer] -= field.lpd;
            int a = (field.lpccolor >>> 24) - 0x19;
            if (a < 0) a = 0;
            field.lpccolor = (a << 24) | (field.lpccolor & 0x00FFFFFF);
            field.lpframe--;
        }
        if (field.lpframe <= 0) {
            field.dInfo.lp[field.lpplayer] = field.lpFinal;
            field.lpcstring = "";
            field.lpPending = false;
        }
    }

    public boolean isLpAnimating() {
        return field.lpPending;
    }

    /** Game::RefreshTimeDisplay 忠实移植（game.cpp L1679-1695） */
    public void refreshTimeDisplay() {
        for (int i = 0; i < 2; i++) {
            if (field.dInfo.timeLeft[i] > 0 && field.dInfo.timeLimit > 0) {
                if (field.dInfo.timeLeft[i] >= field.dInfo.timeLimit / 2)
                    field.dInfo.timeColor[i] = TIME_GREEN;
                else if (field.dInfo.timeLeft[i] >= field.dInfo.timeLimit / 3)
                    field.dInfo.timeColor[i] = TIME_YELLOW;
                else if (field.dInfo.timeLeft[i] >= field.dInfo.timeLimit / 6)
                    field.dInfo.timeColor[i] = TIME_ORANGE;
                else
                    field.dInfo.timeColor[i] = TIME_RED;
            } else {
                field.dInfo.timeColor[i] = TIME_WHITE;
            }
        }
    }

    public void resetTimeTick() {
        field.lastTimeTickMs = 0;
    }

    /** 本地每秒倒计时（game.cpp 主循环 L1659-1664，STOC_TIME_LIMIT 到达时被resetTimeTick 校正） */
    public void tickTime(long nowMs) {
        if (field.dInfo.timeLimit <= 0 || field.dInfo.timePlayer < 0 || field.dInfo.timePlayer > 1) return;
        if (field.lastTimeTickMs == 0) {
            field.lastTimeTickMs = nowMs;
            return;
        }
        boolean changed = false;
        while (nowMs - field.lastTimeTickMs >= 1000) {
            field.lastTimeTickMs += 1000;
            if (field.dInfo.timeLeft[field.dInfo.timePlayer] > 0) {
                field.dInfo.timeLeft[field.dInfo.timePlayer]--;
                changed = true;
            }
        }
        if (changed) refreshTimeDisplay();
    }

    /** ClientField::RefreshCardCountDisplay 忠实移植（client_field.cpp L1583-1624） */
    public void refreshCardCountDisplay() {
        for (int p = 0; p < 2; p++) {
            int count = 0;
            int total = 0;
            for (ClientCard c : field.players[p].hand) {
                if (c != null) count++;
            }
            for (ClientCard c : field.players[p].monsterZone) {
                if (c != null) {
                    count++;
                    if (c.position == CardPosition.FaceUpAttack.value() && c.attack > 0)
                        total += c.attack;
                }
            }
            for (ClientCard c : field.players[p].spellZone) {
                if (c != null) count++;
            }
            field.dInfo.cardCount[p] = count;
            field.dInfo.totalAttack[p] = total;
        }
        if (field.dInfo.cardCount[0] > field.dInfo.cardCount[1]) {
            field.dInfo.cardCountColor[0] = TIME_YELLOW;
            field.dInfo.cardCountColor[1] = COUNT_BEHIND;
        } else if (field.dInfo.cardCount[1] > field.dInfo.cardCount[0]) {
            field.dInfo.cardCountColor[1] = TIME_YELLOW;
            field.dInfo.cardCountColor[0] = COUNT_BEHIND;
        } else {
            field.dInfo.cardCountColor[0] = TIME_WHITE;
            field.dInfo.cardCountColor[1] = TIME_WHITE;
        }
        if (field.dInfo.totalAttack[0] > field.dInfo.totalAttack[1]) {
            field.dInfo.totalAttackColor[0] = TIME_YELLOW;
            field.dInfo.totalAttackColor[1] = COUNT_BEHIND;
        } else if (field.dInfo.totalAttack[1] > field.dInfo.totalAttack[0]) {
            field.dInfo.totalAttackColor[1] = TIME_YELLOW;
            field.dInfo.totalAttackColor[0] = COUNT_BEHIND;
        } else {
            field.dInfo.totalAttackColor[0] = TIME_WHITE;
            field.dInfo.totalAttackColor[1] = TIME_WHITE;
        }
    }

    public void updateCardAnimation(int frame) {
        synchronized (field.animLock) {
            updateCardAnimationLocked();
        }
    }

    private void updateCardAnimationLocked() {
        // 渲染循环心跳（GL 线程每帧只到这里一次，见 GameFieldView.onDrawFrame）：回放投喂侧据此区分
        // 「动画真在推进但队列长」与「渲染缺位、aniFrame 永不递减」两种情形，见 GameField.animBeatMs
        field.animBeatMs = System.currentTimeMillis();
        for (int p = 0; p < 2; p++) {
            updateListAnimation(field.players[p].deck);
            updateListAnimation(field.players[p].hand);
            updateListAnimation(field.players[p].monsterZone);
            updateListAnimation(field.players[p].spellZone);
            updateListAnimation(field.players[p].grave);
            updateListAnimation(field.players[p].removed);
            updateListAnimation(field.players[p].extra);
        }
        // 手卡翻面进度逐帧推进：与 aniFrame 关键帧解耦（手卡渲染走 billboard，翻面只能是
        // handFlipT 驱动的挤压 + 换面），故本推进不受 aniFrame>0 限制，每帧都跑
        updateHandFlip(field.players[0].hand);
        updateHandFlip(field.players[1].hand);
        updateListAnimation(field.overlayCards);
        // 淡出卡已脱离区域列表（duelclient.cpp MSG_MOVE cl==0：FadeCard 播完才
        // RemoveCard+DestroyCard），单独驱动并在动画结束后从暂存列表移除
        updateListAnimation(field.fadingCards);
        for (int i = field.fadingCards.size() - 1; i >= 0; i--) {
            try {
                ClientCard c = field.fadingCards.get(i);
                if (c == null || c.aniFrame <= 0f)
                    field.fadingCards.remove(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 场地是否仍有卡片动画在播放（对齐 gframe draw loop 中 aniFrame>0 的移动/淡入淡出卡片）：
     * 遍历与 updateCardAnimation 完全相同的区域列表，任一 ClientCard 的 aniFrame>0 即视为动画进行中。
     * 供 GameEngine 统一动画屏障判断「GameFieldView 卡片移动是否播完」，实现与特效/弹窗相同的串行序列。
     * 说明：aniFrame 由 GL 渲染线程逐帧递减，本方法在主线程读取，属良性数据竞争
     * （最坏多等一个轮询周期即 8ms），无需加锁以免与渲染线程争用。
     */
    public boolean isAnimating() {
        try {
            for (int p = 0; p < 2; p++) {
                if (isListAnimating(field.players[p].deck)
                        || isListAnimating(field.players[p].hand)
                        || isListAnimating(field.players[p].monsterZone)
                        || isListAnimating(field.players[p].spellZone)
                        || isListAnimating(field.players[p].grave)
                        || isListAnimating(field.players[p].removed)
                        || isListAnimating(field.players[p].extra)) {
                    return true;
                }
            }
            return isListAnimating(field.overlayCards) || isListAnimating(field.fadingCards);
        } catch (Throwable ignored) {
            return false;
        }
    }

    protected void updateListAnimation(List<ClientCard> list) {
        if (list == null) return;
        // 索引式遍历 + 单卡隔离：GL 线程与主线程并发读写 ArrayList（增删卡）时，foreach
        // 会抛 ConcurrentModificationException，被 GameFieldView 整段 catch 吞掉后本帧
        // 全部卡片的动画推进都被跳过（整帧冻结）；改为逐索引取卡、单卡异常独立丢弃，
        // 最坏只漏一张卡的这一帧。
        final int n = list.size();
        for (int i = 0; i < n; i++) {
            ClientCard pcard;
            try {
                pcard = list.get(i);
            } catch (Throwable ignored) {
                continue;
            }
            if (pcard == null) continue;
            try {
                updateOneCardAnimation(pcard);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 单卡动画推进（等效 drawing.cpp Game::DrawCard）：先按本帧时间步长推进 aniFrame，
     * 再用推进后的已过帧数插值——与 C++「curPos += dPos; aniFrame--」同序，首帧即前进
     * step/total，末帧精确到达终点；旧实现先按剩余帧求值（比 C++ 慢一帧）再扣减并在同帧
     * snap，既跳过了最后一个插值位，又因 aniFrame 为 int 在 dt*60 非整数时被截断
     * （120Hz 下每帧增速 2 倍且只剩 10 个离散位置、60Hz 帧间隔略超 16.67ms 时一帧掉 2 帧）。
     * 全部常规移动/淡入淡出均为 60fps 帧单位上的纯线性插值（MoveCard/FadeCard），无缓动。
     */
    protected void updateOneCardAnimation(ClientCard pcard) {
        // 抬跳动画用独立计数器，不占 aniFrame：循环门控放宽到两者之一进行中
        if (pcard.aniFrame <= 0f && !pcard.is_bounce) return;
        float speed = field.animationSpeed;
        if (!(speed > 0f)) speed = 1f;
        float step = speed;
        // 启动延迟：对齐 C++ 素材先飞、本体/后续卡 WaitFrameSignal 后再动的串行时序；
        // 延迟期内 aniFrame 不扣减。浮点递减并把越过 0 的余量结转到本帧动画推进。
        if (pcard.animDelayFrame > 0f) {
            pcard.animDelayFrame -= step;
            if (pcard.animDelayFrame > 0f) return;
            step = -pcard.animDelayFrame;
            pcard.animDelayFrame = 0f;
        }
        boolean frameAnimated = pcard.aniFrame > 0f;
        float total = Math.max(1, pcard.animTotalFrame);
        float elapsed = 0f;
        float t = 0f;
        if (frameAnimated) {
            // 先推进本帧时钟（纯浮点，绝不截断为整帧）：剩 0 时 elapsed=total → t=1
            pcard.aniFrame -= step;
            if (pcard.aniFrame < 0f) pcard.aniFrame = 0f;
            elapsed = total - pcard.aniFrame;
            if (elapsed < 0f) elapsed = 0f;
            else if (elapsed > total) elapsed = total;
            t = elapsed / total;
            // 卡组抖动（duelclient.cpp MSG_SHUFFLE_DECK L2637-2650）：5 轮 ×(3 帧随机位移抖开
            // + 3 帧回位)，三角波用连续 elapsed 计算，任意刷新率下平滑往返且轮末精确回基线
            if (pcard.is_deck_shake) {
                int round = Math.min(4, (int) (elapsed / 6f));
                float local = elapsed - round * 6f;
                if (local < 0f) local = 0f;
                else if (local > 6f) local = 6f;
                float u = local < 3f ? local / 3f : (6f - local) / 3f;
                pcard.curX = pcard.animToX + pcard.deckShakeDx[round] * u;
            }
            // 洗手卡（duelclient.cpp MSG_SHUFFLE_HAND L2662-2699）：初始停顿 5 帧 →
            // 向中线 X=3.9 聚拢 5 帧 → 停留(主线程换入新卡面) → 回新布局 5 帧，共 26 帧。
            // 分段界限按连续 elapsed 浮点计算，与 C++ 每帧等速位移一致（无整帧量化）。
            if (pcard.is_hand_shuffle) {
                final float gatherStart = 5f;
                final float holdStart = 10f;
                final float returnStart = total - 5f;
                float curv;
                if (elapsed <= gatherStart) curv = 0f;
                else if (elapsed <= holdStart) curv = (elapsed - gatherStart) / 5f;
                else if (elapsed <= returnStart) curv = 1f;
                else curv = 1f - (elapsed - returnStart) / 5f;
                if (curv < 0f) curv = 0f;
                else if (curv > 1f) curv = 1f;
                pcard.curX = pcard.hsToX + (pcard.hsGatherX - pcard.hsToX) * curv;
                pcard.curY = pcard.hsToY;
                pcard.curZ = pcard.hsToZ;
                pcard.curRotX = pcard.hsToRotX;
                pcard.curRotY = pcard.hsToRotY;
            }
            // 线性插值：严格对齐 drawing.cpp DrawCard 的 curPos += dPos / curRot += dRot
            // （dPos=(target-cur)/frame）——gframe 卡片移动/淡入淡出均为每帧等速线性累加，无缓动。
            if (pcard.is_moving && !pcard.is_deck_shake && !pcard.is_hand_shuffle) {
                if (pcard.animJitterX != 0f) {
                    // 同区重排抖动（duelclient.cpp MSG_MOVE L3022-3030）：前 5 帧每帧恒定横移
                    // dPos=animJitterX（±0.3，方向随控制方）且 Y/Z/旋转保持原位，
                    // 后段从偏移终点线性回到目标位（MoveCard）
                    if (elapsed <= 5f) {
                        pcard.curX = pcard.animFromX + pcard.animJitterX * elapsed;
                        pcard.curY = pcard.animFromY;
                        pcard.curZ = pcard.animFromZ;
                        pcard.curRotX = pcard.animFromRotX;
                        pcard.curRotY = pcard.animFromRotY;
                        pcard.curRotZ = pcard.animFromRotZ;
                    } else {
                        float e = Math.min(1f, Math.max(0f, (elapsed - 5f) / Math.max(1f, total - 5f)));
                        float jx = pcard.animFromX + pcard.animJitterX * 5f;
                        pcard.curX = jx + (pcard.animToX - jx) * e;
                        pcard.curY = pcard.animFromY + (pcard.animToY - pcard.animFromY) * e;
                        pcard.curZ = pcard.animFromZ + (pcard.animToZ - pcard.animFromZ) * e;
                        pcard.curRotX = pcard.animFromRotX + (pcard.animToRotX - pcard.animFromRotX) * e;
                        pcard.curRotY = pcard.animFromRotY + (pcard.animToRotY - pcard.animFromRotY) * e;
                        pcard.curRotZ = pcard.animFromRotZ + (pcard.animToRotZ - pcard.animFromRotZ) * e;
                    }
                } else {
                    pcard.curX = pcard.animFromX + (pcard.animToX - pcard.animFromX) * t;
                    pcard.curY = pcard.animFromY + (pcard.animToY - pcard.animFromY) * t;
                    pcard.curZ = pcard.animFromZ + (pcard.animToZ - pcard.animFromZ) * t;
                    pcard.curRotX = pcard.animFromRotX + (pcard.animToRotX - pcard.animFromRotX) * t;
                    pcard.curRotY = pcard.animFromRotY + (pcard.animToRotY - pcard.animFromRotY) * t;
                    pcard.curRotZ = pcard.animFromRotZ + (pcard.animToRotZ - pcard.animFromRotZ) * t;
                }
            }
            if (pcard.is_fading) {
                pcard.curAlpha = pcard.animFromAlpha
                        + (pcard.animToAlpha - pcard.animFromAlpha) * t;
            }
            if (pcard.scaleAnim) {
                pcard.curScale = pcard.animFromScale
                        + (pcard.animToScale - pcard.animFromScale) * t;
            }
        }
        // 发动效果抬跳（用户规格：明显抬高后落回原高度的短暂小动画，幅度见 BOUNCE_LIFT_Z）：
        // 独立于 aniFrame 的正弦半周期叠加在 bounceBaseZ 上，先推进再求值，峰值居中、两端
        // 精确回基准；必须放在 is_moving 写 curZ 之后，同帧以「基准+抬高」覆盖插值结果。
        if (pcard.is_bounce) {
            if (step > 0f) pcard.bounceFrame -= step;
            if (pcard.bounceFrame <= 0f) {
                pcard.bounceFrame = 0f;
                pcard.is_bounce = false;
                pcard.curZ = pcard.bounceBaseZ;
                pcard.bounceGlow = 0f;
            } else {
                float bt = pcard.bounceTotal > 0
                        ? 1f - pcard.bounceFrame / (float) pcard.bounceTotal : 1f;
                if (bt < 0f) bt = 0f;
                else if (bt > 1f) bt = 1f;
                float lift = (float) Math.sin(Math.PI * bt);
                pcard.curZ = pcard.bounceBaseZ + BOUNCE_LIFT_Z * lift;
                pcard.bounceGlow = lift;
            }
        }
        if (frameAnimated && pcard.aniFrame <= 0f) {
            pcard.aniFrame = 0f;
            if (pcard.is_moving) {
                pcard.curX = pcard.animToX;
                pcard.curY = pcard.animToY;
                pcard.curZ = pcard.animToZ;
                pcard.curRotX = pcard.animToRotX;
                pcard.curRotY = pcard.animToRotY;
                pcard.curRotZ = pcard.animToRotZ;
            }
            if (pcard.is_fading) {
                pcard.curAlpha = pcard.animToAlpha;
            }
            if (pcard.scaleAnim) {
                pcard.curScale = pcard.animToScale;
                pcard.scaleAnim = false;
            }
            pcard.is_moving = false;
            pcard.is_fading = false;
            pcard.animJitterX = 0f;
            if (pcard.is_deck_shake) {
                // 抖动结束精确回基线（防大步长跳过 u=0 帧）
                pcard.is_deck_shake = false;
                pcard.curX = pcard.animToX;
                pcard.curY = pcard.animToY;
                pcard.curZ = pcard.animToZ;
            }
            if (pcard.is_hand_shuffle) {
                // 洗手卡结束：精确落回新布局（聚拢段未走 is_moving，此处统一 snap）
                pcard.is_hand_shuffle = false;
                pcard.curX = pcard.hsToX;
                pcard.curY = pcard.hsToY;
                pcard.curZ = pcard.hsToZ;
                pcard.curRotX = pcard.hsToRotX;
                pcard.curRotY = pcard.hsToRotY;
            }
            // 入手飞行落定：3D 分支画在手卡视觉坐标（Y=几何位-shift），手卡分支画在
            // curY-shift；切换分支前把 curY 补回 shift，两分支在同一屏幕位置无缝交接。
            if (pcard.handEnter3D) {
                if (pcard.location == 0x02 && pcard.controler == 0) {
                    pcard.curY += GameField.sSelfHandShift;
                }
                pcard.handEnter3D = false;
            }
            pcard.chain_code = 0;
        }
    }

    protected static boolean isListAnimating(List<ClientCard> list) {
        if (list == null) return false;
        final int n = list.size();
        for (int i = 0; i < n; i++) {
            ClientCard pcard;
            try {
                pcard = list.get(i);
            } catch (Throwable ignored) {
                continue;
            }
            if (pcard != null && pcard.aniFrame > 0f) return true;
        }
        return false;
    }

    /**
     * 全场卡片一次性落定对齐（观战跳到当前 / 回放快进的收尾门面）：所有卡吸附到
     * 目标布局并退出**全部**瞬态动画：移动/淡入淡出/卡组抖动/洗手卡聚拢/顶卡揭示/
     * 冻结待码（停在卡组顶坐标等卡码的入手卡）/翻面进度中途态一并清零到位，
     * 淡出幽灵卡（fadingCards）与入手蚂蚁线高亮整体清空——否则解冻/恢复逐帧后
     * 这些残留动画会继续上屏，造成「卡牌倾斜残留手卡上方」「手牌从卡组坐标飞入」
     * 的误导观感。同步清零 chain_code 与常规动画收尾（updateCardAnimation
     * aniFrame 归零分支）、快进落位（moveCardAnimated instantPlace 分支）保持同一语义：
     * chain_code 只服务飞行途中继续绘旧卡面，落定即失效；不在此兜底则残留瞬时码仍会被
     * displayCode() 回退读到，导致点击详情串卡。
     */
    public void refreshAllCards() {
        synchronized (field.animLock) {
            refreshAllCardsLocked();
        }
    }

    private void refreshAllCardsLocked() {
        for (int p = 0; p < 2; p++) {
            for (ClientCard c : field.players[p].deck) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].hand) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].monsterZone) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].spellZone) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].grave) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].removed) {
                if (c != null) settleCard(c);
            }
            for (ClientCard c : field.players[p].extra) {
                if (c != null) settleCard(c);
            }
        }
        for (ClientCard c : field.overlayCards) {
            if (c != null) settleCard(c);
        }
        // 淡出暂存卡（已脱离区域列表的离场幽灵）与入手揭示蚂蚁线：落定收尾一并清空，
        // 否则解冻后残影继续淡出/被单独驱动，在上一步落点画面上留下多余卡影
        field.fadingCards.clear();
        field.revealHighlightCards.clear();
    }

    /** 单卡落定：吸附权威几何并退出全部瞬态动画标记（refreshAllCards 的统一执行体） */
    protected void settleCard(ClientCard c) {
        synchronized (field.animLock) {
            settleCardLocked(c);
        }
    }

    private void settleCardLocked(ClientCard c) {
        setCardPos(c);
        c.is_moving = false;
        c.chain_code = 0;
        c.aniFrame = 0;
        c.animDelayFrame = 0;
        c.animJitterX = 0f;
        c.scaleAnim = false;
        c.curScale = 1f;
        c.animFromScale = 1f;
        c.animToScale = 1f;
        c.handEnter3D = false;
        c.is_fading = false;
        c.is_deck_shake = false;
        c.is_hand_shuffle = false;
        // 抬跳与落定同步收尾：吸附权威几何后清标记并把被拾高的 Z 拉回基准（setCardPos 已写回），
        // 发光强度一并归零，避免观战/快进落定时边缘发光残留
        c.is_bounce = false;
        c.bounceGlow = 0f;
        c.top_reveal = false;
        // 冻结待码的入手卡（客机遮蔽入手停在卡组顶坐标）强制落位入手，
        // 其 350ms 超时兜底回调以 pendingFaceupAdd==false 为首行早退，不再迟到拽动手牌
        c.pendingFaceupAdd = false;
        c.revealHeld = false;
        c.curAlpha = 255f;
        // 手卡翻面进度吸附到卡码决定的终态：残留中途进度会在解冻后继续翻面，
        // 看起来像手牌重新从卡组抽出/盖回
        if (c.location == 0x02)
            c.handFlipT = c.code != 0 ? 1f : 0f;
    }

    void setCardPos(ClientCard pcard) {
        float[] loc = field.getCardLocation(pcard);
        pcard.curX = loc[0];
        pcard.curY = loc[1];
        pcard.curZ = loc[2];
        pcard.curRotX = loc[3];
        pcard.curRotY = loc[4];
        pcard.curRotZ = loc[5];
        // 首次进入手牌的卡在此吸附翻面终态（addCard 的手卡分支不调 setCardPos，故主要
        // 服务回放 / initial 等直接落位路径）；已参与翻面的卡不在此抢进度，否则会把
        // startHandReveal 刚置 0 的卡背起手姿态直接抹成正面
        if (pcard.location == 0x02 && pcard.handFlipT < 0f)
            pcard.handFlipT = pcard.code != 0 ? 1f : 0f;
    }

    public void moveCardAnimated(ClientCard pcard, int frame) {
        moveCardAnimated(pcard, frame, 0, 0f);
    }

    public void moveCardAnimated(ClientCard pcard, int frame, int delay) {
        moveCardAnimated(pcard, frame, delay, 0f);
    }

    /**
     * delay 帧后启动的 frame 帧移动动画（对齐 duelclient.cpp MSG_MOVE L3032-3046：
     * 素材 MoveCard(10)+WaitFrameSignal(10) 后本体才 MoveCard(10)）。
     * jitterX 非 0 时为同区重排滑出滑回（L3025-3033：±0.3/帧滑 5 帧再 MoveCard(5) 回位），
     * 必须在 is_moving/aniFrame 曝光给渲染线程之前原子设置：旧实现先启动动画后补
     * animJitterX，渲染线程可能抢先以 jitter=0 线性收敛，滑出被吞。
     */
    public void moveCardAnimated(ClientCard pcard, int frame, int delay, float jitterX) {
        synchronized (field.animLock) {
            moveCardTo(pcard, frame, delay, jitterX, false, false);
        }
    }

    /** 手卡→其他区域：起点取手卡 billboard 真实屏幕位置/朝向/倍率，平滑过渡到场地 3D 姿态 */
    public void moveCardFromHand(ClientCard pcard, int frame) {
        synchronized (field.animLock) {
            moveCardTo(pcard, frame, 0, 0f, true, false);
        }
    }

    /** 其他区域→手卡（抽卡/检索入手）：3D 姿态飞行并旋转/缩放到手卡 billboard，落定切换零跳变 */
    public void moveCardEnterHand(ClientCard pcard, int frame) {
        synchronized (field.animLock) {
            moveCardTo(pcard, frame, 0, 0f, false, true);
        }
    }

    /**
     * 移动动画统一入口。常规移动与 C++ MoveCard 同构（线性插值 pos/rot）；
     * 额外处理两类跨渲染分支的过渡，消除视觉跳变：
     * <ul>
     *   <li>{@code fromHandVisual}：手卡离手时起点取手卡分支的真实绘制变换（billboard 平移
     *       含 selfHandShift/选中抬升、旋转取手卡 billboard 的场地等价欧拉角、尺寸取手卡倍率），
     *       首帧与手卡最后一帧逐像素连续；</li>
     *   <li>{@code enterFlight}（{@code toHandVisual} 或仍处上一段入手飞行的卡）：先用场地 3D
     *       分支飞行、旋转/缩放到手卡 billboard 的等价姿态，落定当帧补回 Y 偏移并切回手卡分支。</li>
     * </ul>
     */
    private void moveCardTo(ClientCard pcard, int frame, int delay, float jitterX,
                            boolean fromHandVisual, boolean toHandVisual) {
        if (pcard == null || frame <= 0) return;
        if (field.instantPlace) {
            // 回放快进重排：直接落位不产生 aniFrame，动画闸门天然不阻塞
            setCardPos(pcard);
            pcard.is_moving = false;
            pcard.aniFrame = 0;
            pcard.animDelayFrame = 0;
            pcard.animJitterX = 0f;
            pcard.scaleAnim = false;
            pcard.curScale = 1f;
            pcard.animFromScale = 1f;
            pcard.animToScale = 1f;
            pcard.handEnter3D = false;
            pcard.is_hand_shuffle = false;
            pcard.is_deck_shake = false;
            if (pcard.location != 0) {
                pcard.is_fading = false;
                pcard.curAlpha = 255f;
                pcard.animFromAlpha = 255f;
                pcard.animToAlpha = 255f;
            }
            // 与常规动画收尾（updateOneCardAnimation 中 aniFrame 归零分支 pcard.chain_code=0，
            // 对齐 drawing.cpp DrawCard L604）保持同一落定语义：chain_code 只是飞行途中
            // （is_moving）继续绘旧卡面的瞬时备份，卡片落定即失效。快进落位不产生 aniFrame，
            // 若不在此清零，本对象先前一次飞行经 setCode(0) 备份进 chain_code 的卡码会残留到
            // 落定卡上；观战跳到当前后排空多条 msg、同一对象可能先后承载不同卡，残留的
            // chain_code 遂成为「别的卡片」的卡码，使落定的里侧卡 displayCode() 取到错码 →
            // 点击详情显示成另一张卡（呼吸卡图同现 unknown）。真正公开码始终存于 code，
            // 由 updateQuery 的 isRevealedFieldFaceDown 保护不被遮蔽洗零，清 chain_code 不伤它。
            pcard.chain_code = 0;
            return;
        }
        float[] loc = field.getCardLocation(pcard);
        // 目标几何无效（location 不属于任何已知区域分支，getCardLocation 返回全 0）：
        // 不能飞向世界原点（画面上落在侧列/对方除外区一带后消失），保持当前位置不动
        //（对齐 C++ GetCardLocation 对未处理分支不改 curPos 的语义）
        if (loc[0] == 0f && loc[1] == 0f && loc[2] == 0f && pcard.location != 0) {
            return;
        }
        // 飞行起点兜底（对齐 C++ MoveCard 从 curPos 起飞的语义）：新对象/异常路径的卡从未定位过
        // （cur 全 0）时若直接起飞，会从世界原点——画面上恰好落在对方除外/侧列一带——飞向目标，
        // 出现「卡片错误移动到对方除外区附近然后消失」的假飞行。此时先把起点吸附到它当前所在区。
        if (pcard.curX == 0f && pcard.curY == 0f && pcard.curZ == 0f
                && pcard.location != 0) {
            setCardPos(pcard);
        }

        // 移动与淡入淡出/洗牌抖动共用 aniFrame/animTotalFrame：跨区移动若不归一旧标记，
        // ① 遗留的淡出到 5（animToAlpha=5）会在本次移动收尾被吸附进 curAlpha 并清掉 is_fading，
        //    使卡精确落在目标格（可点击弹菜单）却永久停在 alpha≈0.02 的近全透明态；
        // ② 残留的 is_hand_shuffle 会抑制 is_moving 插值，并在收尾用旧 hsTo* 覆盖本次目标格落点。
        // 活动区卡（location!=0）统一恢复不透明并退出旧淡变；fadingCards 中的离场残影（location==0）
        // 不在此复位，继续按原透明度淡出直至被回收。
        pcard.is_hand_shuffle = false;
        pcard.is_deck_shake = false;
        if (pcard.location != 0) {
            pcard.is_fading = false;
            pcard.curAlpha = 255f;
            pcard.animFromAlpha = 255f;
            pcard.animToAlpha = 255f;
        }

        pcard.animJitterX = jitterX;
        pcard.animDelayFrame = Math.max(0, delay);

        final boolean wasHandEnter3D = pcard.handEnter3D;
        final boolean toHand = (pcard.location & 0x7f) == 0x02;
        // 入手飞行：显式入场，或卡片仍处上一段入手飞行中（开局逐张抽卡每张都会重排全部手卡，
        // 上一张仍在飞入的卡会再次进入本方法，此时以当前 3D 视觉坐标为起点续飞）。
        final boolean enterFlight = toHand && (toHandVisual || wasHandEnter3D);

        float fromX = pcard.curX;
        float fromY = pcard.curY;
        float fromZ = pcard.curZ;
        float fromRotX = pcard.curRotX;
        float fromRotY = pcard.curRotY;
        float fromRotZ = pcard.curRotZ;
        float fromScale = 1f;
        float toScale = 1f;
        boolean useScaleAnim = false;

        if (enterFlight) {
            pcard.handEnter3D = true;
            float shift = pcard.controler == 0 ? GameField.sSelfHandShift : 0f;
            // 3D 飞行期目标为「手卡视觉坐标」（手卡分支绘制在 curY - selfHandShift），
            // 落定当帧再把手卡几何坐标补回；目标旋转取手卡 billboard 的场地等价欧拉角。
            loc[1] = loc[1] - shift;
            loc[3] = GameField.sHandBillboardRotX;
            loc[4] = GameField.sHandBillboardRotY;
            loc[5] = GameField.sHandBillboardRotZ;
            fromScale = pcard.scaleAnim ? pcard.curScale : 1f;
            toScale = pcard.controler == 0 ? GameField.sSelfHandScale : 1f;
            useScaleAnim = true;
        } else if (fromHandVisual && !wasHandEnter3D) {
            // 手卡离手：起点还原手卡分支的真实绘制变换。手卡在屏幕上绘制于
            // (curX, curY - selfHandShift + camUpY*lift, curZ + camUpZ*lift)，朝向为
            // billboard 等价欧拉角，尺寸为手卡倍率；从这里起步再线性插值到场地目标。
            float shift = pcard.controler == 0 ? GameField.sSelfHandShift : 0f;
            float lift = GameField.HAND_VISUAL_LIFT * pcard.handLiftAnim;
            fromY = pcard.curY - shift + GameField.sHandUpY * lift;
            fromZ = pcard.curZ + GameField.sHandUpZ * lift;
            fromRotX = GameField.sHandBillboardRotX;
            fromRotY = GameField.sHandBillboardRotY;
            fromRotZ = GameField.sHandBillboardRotZ;
            fromScale = pcard.controler == 0 ? GameField.sSelfHandScale : 1f;
            toScale = 1f;
            useScaleAnim = true;
            pcard.handEnter3D = false;
        } else {
            // 常规移动（场地↔场地/堆叠、手卡内部让位等）：沿用当前视觉坐标；若上一段入手
            // 飞行尚未落定就改道去场地，当前 cur* 即 3D 分支的真实视觉坐标，直接用
            fromScale = pcard.scaleAnim ? pcard.curScale : 1f;
            toScale = 1f;
            useScaleAnim = pcard.scaleAnim || Math.abs(fromScale - toScale) > 1e-4f;
            pcard.handEnter3D = false;
        }

        pcard.scaleAnim = useScaleAnim;
        pcard.curScale = fromScale;
        pcard.animFromScale = fromScale;
        pcard.animToScale = toScale;

        pcard.animFromX = fromX;
        pcard.animFromY = fromY;
        pcard.animFromZ = fromZ;
        pcard.animToX = loc[0];
        pcard.animToY = loc[1];
        pcard.animToZ = loc[2];

        pcard.animFromRotX = fromRotX;
        pcard.animFromRotY = fromRotY;
        pcard.animFromRotZ = fromRotZ;
        pcard.animToRotX = normalizeAngleTarget(fromRotX, loc[3]);
        pcard.animToRotY = normalizeAngleTarget(fromRotY, loc[4]);
        pcard.animToRotZ = normalizeAngleTarget(fromRotZ, loc[5]);

        pcard.animTotalFrame = frame;
        pcard.is_moving = true;
        pcard.aniFrame = frame;
    }

    /** 将目标角度归一化到起点 ±π 内，保证旋转走最短路径 */
    protected static float normalizeAngleTarget(float from, float to) {
        float diff = (to - from) % (float) (Math.PI * 2);
        if (diff > Math.PI) diff -= (float) (Math.PI * 2);
        if (diff < -Math.PI) diff += (float) (Math.PI * 2);
        return from + diff;
    }

    // === 发动效果抬跳小动画（用户规格） ===

    /**
     * 抬跳抬高高度：curZ 即卡片「抬高高度」轴（revealTopCardOut 用 loc[2]+0.06 抬高使揭示卡
     * 凸出即同轴佐证）。原值 0.05→0.15 后用户仍反馈不够明显，进一步提到 0.3（约卡宽三分之二，
     * 抬到最高点在画面上明显脱开卡格浮起），抬起/落回更易辨识。
     */
    public static final float BOUNCE_LIFT_Z = 0.3f;
    /** 抬跳总帧数（约 18 帧 ≈ 0.3 秒：正弦半周期拾起再落回，短暂不干扰后续操作） */
    protected static final int BOUNCE_FRAMES = 18;

    /**
     * 发动效果抬跳：卡片矩形抬高 {@link #BOUNCE_LIFT_Z} 高度并落回原高度的短暂小动画，
     * 同时围绕该卡矩形边缘的外发光随抬高一起亮一下（强度曲线 bounceGlow 与抬高量同步，见
     * updateListAnimation 抬跳段；颜色随卡种，渲染层 FieldCardRenderer 处理），供玩家视觉确认怪兽区/额外怪兽区/魔陷区是哪张卡在
     * 发动效果（触发点：DuelEventHandler.onChaining 按 location & (0x04|0x08) 判定）。
     * 独立计数器不占 aniFrame→不持统一动画闸门；可与翻面/移动动画并行（仅叠加 Z）；
     * 卡组抖动/洗手卡的关键帧轨迹整帧写 curZ，不参与以免被覆盖。
     */
    public void bounceCard(ClientCard pcard) {
        if (pcard == null || field.instantPlace) return;
        synchronized (field.animLock) {
            if (pcard.is_deck_shake || pcard.is_hand_shuffle) return;
            if (pcard.is_bounce) {
                // 动画途中再次发动：以原基准重新起跳，不重采基准（此刻 curZ 带拾高量）
                pcard.bounceFrame = pcard.bounceTotal;
                return;
            }
            // 基准取移动终态高度（飞行途中发动）或当前高度；场上卡两种情形 Z 都等于权威位
            pcard.bounceBaseZ = pcard.is_moving ? pcard.animToZ : pcard.curZ;
            pcard.bounceTotal = BOUNCE_FRAMES;
            pcard.bounceFrame = BOUNCE_FRAMES;
            pcard.is_bounce = true;
        }
    }

    /** 未消费快照中按 (code, owner) 匹配、位置距离最近的一条；无匹配返回 null（就地标记消费） */
    protected static ReplayPosSnap nearestSnap(List<ReplayPosSnap> snaps, boolean[] consumed,
                                             int code, int owner, float x, float y, float z) {
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < snaps.size(); i++) {
            if (consumed[i]) continue;
            ReplayPosSnap s = snaps.get(i);
            if (s.code != code || s.owner != owner) continue;
            float d = dist(s.x, s.y, s.z, x, y, z);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        if (best < 0) return null;
        consumed[best] = true;
        return snaps.get(best);
    }

    protected static float dist(float x1, float y1, float z1, float x2, float y2, float z2) {
        float dx = x1 - x2, dy = y1 - y2, dz = z1 - z2;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 两角度的最小夹角差（归一化到 [0, π]） */
    protected static float angleDelta(float a, float b) {
        float d = (a - b) % (float) (Math.PI * 2);
        if (d > Math.PI) d -= (float) (Math.PI * 2);
        if (d < -Math.PI) d += (float) (Math.PI * 2);
        return Math.abs(d);
    }

    /**
     * 逐帧推进一侧手卡的翻面进度：目标恒由卡码决定（code!=0 → 正面，否则卡背），以
     * 0.2/帧的恒定速率靠拢（5 帧翻完，对应 duelclient.cpp MSG_SHUFFLE_HAND L2672 的
     * dRot 步进 1.322/5 与 π/5）；handFlipT<0 为尚未参与翻面，首帧直接吸附目标值，
     * 因而正常抽卡 / 开局握手牌不会多出一次翻面动画。
     */
    protected void updateHandFlip(List<ClientCard> hand) {
        if (hand == null) return;
        float step = 0.2f * field.animationSpeed;
        final int n = hand.size();
        for (int i = 0; i < n; i++) {
            ClientCard pcard;
            try {
                pcard = hand.get(i);
            } catch (Throwable ignored) {
                continue;
            }
            if (pcard == null) continue;
            try {
                float target = pcard.code != 0 ? 1f : 0f;
                if (pcard.handFlipT < 0f) {
                    pcard.handFlipT = target;
                    continue;
                }
                if (pcard.handFlipT < target) {
                    pcard.handFlipT = Math.min(target, pcard.handFlipT + step);
                } else if (pcard.handFlipT > target) {
                    pcard.handFlipT = Math.max(target, pcard.handFlipT - step);
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
