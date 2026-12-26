package cn.garymb.ygomobile.game.chat;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.render.spec.SpecEffectOverlay;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.PlayerWaitingDialog;

/**
 * 聊天/弹幕/大厅/表情协作类（由 GameFieldController 按 // === 分栏拆分而来）：
 * 决斗内分侧玩家聊天、系统/观战消息弹幕、player waiting 大厅聊天模式、表情气泡。
 * 通过包级私有直连门面 GameFieldController 的共享状态（engine/topInfoManager/
 * mainHandler/layoutChatMessages/tvChatMessage1/2/layoutDanmaku）。
 * 对齐 gframe game.cpp AddChatMsg + drawing.cpp DrawChatMsg/DrawEmoticon。
 */
/**
 * Public entry of the split inheritance chain (FieldChatBoardBase <- this).
 * Keeps the original class name and public API: chat routing (appendChat),
 * lobby chat mode, side-chat rebuild/swap/rotation, touch observation and
 * lifecycle clearing.
 */
public class FieldChatBoard extends FieldChatBoardBase {

    public FieldChatBoard(GameFieldController ctl) {
        super(ctl);
    }

    // === 聊天消息（对齐 gframe game.cpp AddChatMsg + drawing.cpp DrawChatMsg） ===

    /** 观战发言去重窗口（毫秒）：部分服务端会把同一条观战发言重复广播，客户端只保留第一条 */
    private static final long OBSERVER_CHAT_DEDUP_MS = 2000L;

    /** 最近收到的观战发言（发送编号 + 文本 + 到达时刻），用于短时窗去重 */
    private static final class ObserverChatMark {
        final int type;
        final String text;
        final long at;

        ObserverChatMark(int type, String text, long at) {
            this.type = type;
            this.text = text;
            this.at = at;
        }
    }

    private final LinkedList<ObserverChatMark> recentObserverChats = new LinkedList<>();

    public void appendChat(int playerType, String message) {
        if (message == null) message = "";
        // 仅对观战发言（11-19）做短时窗去重：部分服务端会把同一条观战发言重复广播，
        // 只保留服务端下发的第一条。普通玩家/人机/系统消息不做客户端全局去重：
        // 正常玩家两秒内连续发送相同文本必须照常显示；局域网人机的重复播报在服务端
        // 广播源头（每连接单次投递、/ai 入座排他窗）解决。
        if (playerType >= 11 && playerType <= 19 && isDuplicateObserverChat(playerType, message)) {
            android.util.Log.d("ChatRoute", "appendChat drop duplicate observer chat: type=" + playerType);
            return;
        }
        // 消息记录·聊天tab（用户规格：始终记录全部到达的聊天，独立于下方显示屏蔽门控；表情码
        // 按原文入表）。回放模式的逐帧重现不再记录：录像聊天在打开时已经 preloadReplayChat
        // 一次性全量预载，避免重复入表
        if (ctl.engine == null || !ctl.engine.replayMode)
            DuelLogDialog.addChat(playerType, message, formatChatLogLine(playerType, message));
        AppsSettings settings = AppsSettings.get();
        // 严格对齐 gframe duelclient.cpp STOC_CHAT 对 chat_player_type 的门控分组：
        // · 0-3 决斗座位、8 系统消息与 9 脚本错误受 chkIgnore1（本端 chkDisableChatting）管辖；
        // · 11-19 观战编号不受任何屏蔽开关管辖（原样透传，弹幕用观战配色）；
        // · 其余全部非玩家类型（4-7/10/20+，含内置服务端的观战 type=7）受 chkIgnore2
        //   （本端 chkMuteSpectators）管辖，通过门控后归一为 10，显示为隐藏名「[********]: 」。
        // 历史缺陷修复点①：旧实现在决斗态先用 chkDisableChatting 丢弃“全部”消息，
        // 系统/观战消息被一并吞掉；②：观战发言 type=7 既不落 11-19 判定区间，也无归一
        // 分支，颜色与前缀都不对；③：服务端从不下发 8/9/10，故这些分支永不触发
        //（现由 GameRoom.broadcastSystemChat / broadcastErrorChat 按事件点生产 type=8/9）。
        boolean ignorePlayerOrSystem = settings.getIntSettings("chkDisableChatting", 0) == 1;
        boolean ignoreSpectator = settings.getIntSettings("chkMuteSpectators", 0) == 1;
        int showType = playerType;
        if (playerType < 4) {
            if (ignorePlayerOrSystem) return;
        } else if (playerType == 8 || playerType == 9) {
            if (ignorePlayerOrSystem) {
                android.util.Log.d("ChatRoute", "appendChat drop: type=" + playerType
                        + " blocked by chkDisableChatting");
                return;
            }
        } else if (playerType >= 11 && playerType <= 19) {
            // 观战编号：原样透传，由 showChatDanmaku 按 DANMAKU_OBS_COLORS 着色
        } else {
            // 观战者本机不受「屏蔽观战」管辖：自己就在观战席，服务端下发的观战发言
            //（含第三方服务器以观战座 type=7 中继的口径）必须能看到，否则自己的发言
            // 永远无回显；该开关只对非观战席位（对局玩家）生效，避免观战刷屏。
            boolean viewerIsSpectator = ctl.engine != null && ctl.engine.isSpectator();
            if (ignoreSpectator && !viewerIsSpectator) {
                android.util.Log.d("ChatRoute", "appendChat drop: type=" + playerType
                        + " blocked by chkMuteSpectators (归一10路径)");
                return;
            }
            showType = 10;                        // 对齐 gframe：归一为隐藏名桶
        }
        // 大厅（player waiting）模式：全部消息——玩家(0-3)与系统/脚本错误/隐藏名/
        // 观战(8/9/10/11-19，含归一后的 7)——一律进 lobbyChatContainer 静态纵列，
        // 严格对齐 drawing.cpp DrawChatMsg 的 !dInfo.isStarted 分支：等待界面下所有
        // chatType 都在 wHostPrepare 位置逐行静态绘制，只有 isStarted 且 chatType>=4
        // 才走 offsetX 横向弹幕（且其带顶 y=10 贴玩家信息区，对应本端血条下方锚定，
        // 绝不得锚屏幕正中——决斗态正中区域被特效大图/弹窗层覆盖，弹幕穿了会“看不见”）。
        if (lobbyChatMode) {
            appendLobbyChat(showType, message);
            return;
        }
        // 决斗尚未开始（连接中/等待界面未弹出）：非玩家消息不进弹幕，缓存待
        // enterLobbyChatMode 回灌静态列表；玩家消息(0-3)维持原路径不受影响。
        // 观战/回放不按此门缓存：两者都常在中途才接入（观战只收快照、回放不置开局帧），
        // 引擎状态可能整场滞后为假，按它缓存会让弹幕永远不进屏（该缓存只在进大厅时回灌，
        // 决斗中不会回灌，退出大厅时还被整段丢弃）。
        boolean directField = ctl.engine != null
                && (ctl.engine.replayMode || ctl.engine.isSpectator());
        if (playerType >= 4 && !directField && !duelUiStarted()) {
            pendingLobbyMsgs.addLast(new PendingLobbyMsg(showType, message));
            while (pendingLobbyMsgs.size() > MAX_LOBBY_CHAT_LINES) {
                pendingLobbyMsgs.removeFirst();
            }
            return;
        }
        if (playerType >= 0 && playerType < 4) {
            // 玩家消息（座位号：0/1 我方队首+tag，2/3 对方队首+tag）：
            // 表情编码不走文字行，在发送方头像下方显示图片气泡（对齐 gframe DrawEmoticon）
            if (isEmoticonCode(message)) {
                showEmoteBubble(playerType, message);
                return;
            }
            // 发言中内嵌 &xxx 表情码（如对方发“好的&laugh”）：提取出码转表情气泡，
            // 剩余文字照常入聊天行；剥离后无剩余文本则只显示气泡不显示空行
            StringBuilder textSb = new StringBuilder();
            List<String> embeddedCodes = extractEmbeddedEmoticonCodes(message, textSb);
            if (!embeddedCodes.isEmpty()) {
                for (String code : embeddedCodes) showEmoteBubble(playerType, code);
                message = textSb.toString().trim();
                if (message.isEmpty()) return;
            }
            // 我方（含我方 tag 同伴）→ 左血条下；对方（含对方 tag）→ 右血条下。
            // 先按 gframe ChatLocalPlayer 把发送方决斗序号转为命名槽位 chatType（0=左队首、
            // 1=右队首、2=左队友、3=右队友），然后侧位与昵称都从这一个真值取：侧位 =
            // chatType 的 bit0（对齐 game.cpp AddChatMsg 的 player==0||2 归左侧），前缀 =
            // chatNameByLocalType(chatType) 按同一侧读 playerInfos。旧写法侧位另走一套
            // duelIsFirst+inDuel/selfType 判定，两条链在观战席位上不同步，就是“切视角后名字已
            // 换边而聊天仍在原侧”的根因（现统一由 chatLocalType 随视角翻转）。
            int chatType = chatLocalType(playerType);
            boolean selfSide = isChatOurTeam(playerType);
            appendSideChat(selfSide, chatType, playerType, message);
        } else {
            // 系统/脚本错误/观战消息：门控与归一已在方法开头按 gframe 分组完成，此处只渲染
            showChatDanmaku(showType, message);
        }
    }

    /**
     * 观战发言短时窗去重：同一发送编号 + 相同文本在 {@link #OBSERVER_CHAT_DEDUP_MS} 内
     * 只接受第一条（服务端重复广播时弹幕不再出两条）。
     */
    private boolean isDuplicateObserverChat(int playerType, String message) {
        long now = System.currentTimeMillis();
        while (!recentObserverChats.isEmpty()
                && now - recentObserverChats.peekFirst().at > OBSERVER_CHAT_DEDUP_MS) {
            recentObserverChats.removeFirst();
        }
        for (ObserverChatMark mark : recentObserverChats) {
            if (mark.type == playerType && mark.text.equals(message)) {
                return true;
            }
        }
        recentObserverChats.addLast(new ObserverChatMark(playerType, message, now));
        while (recentObserverChats.size() > 16) {
            recentObserverChats.removeFirst();
        }
        return false;
    }

    /**
     * 本地引擎脚本日志上屏（errorlog，对齐 gframe game.cpp Game::AddDebugMsg 的 enable_log&1
     * 分支：直接 {@code AddChatMsg(msg, 9)}，绕过 STOC_CHAT 的门控）：以「[Script Error]」显示，
     * 不受「停用聊天/屏蔽观战」开关影响——脚本错误属于本地诊断信息，被设置项吞掉会让报错
     * 彻底消失。大厅态进静态列表、决斗态进弹幕、决斗未开始则随其它非玩家消息缓存待回灌。
     */
    public void appendScriptLog(String message) {
        if (message == null || message.isEmpty()) return;
        // 消息记录·聊天tab 同步入表（回放态不重复记录，与 appendChat 同口径）
        if (ctl.engine == null || !ctl.engine.replayMode)
            DuelLogDialog.addChat(9, message, formatChatLogLine(9, message));
        if (lobbyChatMode) {
            appendLobbyChat(9, message);
            return;
        }
        if (!duelUiStarted()) {
            pendingLobbyMsgs.addLast(new PendingLobbyMsg(9, message));
            while (pendingLobbyMsgs.size() > MAX_LOBBY_CHAT_LINES) {
                pendingLobbyMsgs.removeFirst();
            }
            return;
        }
        showChatDanmaku(9, message);
    }
    /**
     * 我方/对方侧玩家聊天（含同队 tag 队友）：对局玩家聊天不是弹幕——在发送方
     * LP 血条正下方自上而下逐行显示（我方队→我方血条下、对方队→对方血条下，
     * 横竖屏同规格），最多 MAX_CHAT_LINES 行、超出移除最上方最旧一条（等效上滚）。
     * 容器由 SpecEffectOverlay 的 PopupWindow 承载（在 GL 曲面之上；tv_chat_message_1/2
     * 是普通 View，会被 setZOrderOnTop(true) 的 GameFieldView 整层遮挡，历史根因），
     * 颜色对齐 drawing.cpp chatColor[0..3]（玩家消息白色），昵称前缀由 {@link #sideChatText} 按
     * 当前隐藏昵称设置拼好。
     * 仅系统/观战消息在 showChatDanmaku 中以弹幕形式横向滚动。
     *
     * @param chatType 发送方命名槽位（{@code chatLocalType} 结果，0-3），开关切换时据此重算前缀
     * @param playerType 发送方原始 chat_player_type（0-3），视角切换时据此按新视角重新分侧
     */
    protected void appendSideChat(boolean selfSide, int chatType, int playerType, String message) {
        // 发送时固定真名：之后隐藏昵称开关重算、视角切换重排都只读这个串，不再回查任何
        // 会随时间变化的名字源（开局帧前后的座位绑定、切视角后的槽位归属）
        String senderName = chatNameByLocalType(chatType);
        TimedLine entry = new TimedLine(chatType, playerType, senderName, message,
                chatNickPrefix(senderName) + ": " + message, System.currentTimeMillis());
        LinkedList<TimedLine> lines = selfSide ? myChatLines : opChatLines;
        lines.addLast(entry);
        while (lines.size() > MAX_CHAT_LINES) {
            lines.removeFirst();
        }
        LinkedList<TimedLine> pending = selfSide ? myChatPending : opChatPending;
        pending.addLast(entry);
        while (pending.size() > MAX_CHAT_LINES) {
            pending.removeFirst();
        }
        rebuildSideChatLayer(selfSide, 0);
        // 启动/维持按时间从最早行自动清除的轮询（对齐 drawing.cpp chatTiming 逐帧倒计时清除）
        scheduleChatExpire();
    }
    /** 重建指定侧聊天行容器：把 pending 消息自上而下追加到该侧血条正下方；
     *  血条尚未布局时经 mainHandler 延后重试（上限同弹幕），重试用尽/容器不可用
     *  则回退为弹幕带显示，不丢消息 */
    protected void rebuildSideChatLayer(boolean selfSide, int retries) {
        SpecEffectOverlay overlay = ctl.activity.obtainSpecOverlay();
        if (overlay == null) {
            flushSideChatPendingToDanmaku(selfSide);
            return;
        }
        int[] bar = ctl.topInfoManager != null
                ? ctl.topInfoManager.getLpBarRectInWindow(selfSide ? 0 : 1) : null;
        if (bar == null || bar[2] <= 0 || bar[3] <= 0) {
            if (retries < DANMAKU_MAX_LAYOUT_RETRIES) {
                final int next = retries + 1;
                ctl.mainHandler.post(() -> rebuildSideChatLayer(selfSide, next));
            } else {
                flushSideChatPendingToDanmaku(selfSide);
            }
            return;
        }
        LinearLayout layer = overlay.obtainChatRowLayer(
                selfSide, bar[0], bar[1] + bar[3], bar[2]);
        if (layer == null) {
            flushSideChatPendingToDanmaku(selfSide);
            return;
        }
        LinkedList<TimedLine> pending = selfSide ? myChatPending : opChatPending;
        if (pending.isEmpty()) return;
        for (TimedLine entry : pending) {
            layer.addView(createChatRowView(entry));
        }
        pending.clear();
        // 在屏不超 MAX_CHAT_LINES 行：超出时最上方最旧一条消失（等效上滚）
        while (layer.getChildCount() > MAX_CHAT_LINES) {
            layer.removeViewAt(0);
        }
    }
    /**
     * 切换视角（观战/录像 ReplaySwap）时把双方聊天行按新视角重新分侧。
     * <p>
     * 旧实现直接对调两侧列表（“翻转一次 = 交换两侧”的对称假设）：只要有一次历史与视角
     * 不同步（交换调用落空、交换时血条尚未布局被丢弃、手动与自动翻转交错等），旧消息就会
     * 留在原侧，而后续新消息已按新视角分边——连续切换后两侧都会出现同一玩家的消息，
     * 双方血条下的聊天信息彻底混乱（用户反馈）。
     * <p>
     * 现改为幂等重算：两侧历史取并集按到达顺序重排，逐条按发送者 {@code playerType} 用当前
     * 视角的 {@link #isChatOurTeam(int)} 重新归位。无论此前交换偏了几次，下一次都用
     * {@code duelIsFirst} 真值重算，不会累积错位；昵称前缀已随行固定，不受影响。
     */
    public void swapChatSides() {
        List<TimedLine> all = new ArrayList<>(myChatLines.size() + opChatLines.size());
        all.addAll(myChatLines);
        all.addAll(opChatLines);
        // 稳定排序保留同一毫秒内的到达先后（Collections.sort 为稳定排序）
        Collections.sort(all, (a, b) -> Long.compare(a.addedAt, b.addedAt));
        myChatLines.clear();
        opChatLines.clear();
        for (TimedLine line : all) {
            (isChatOurTeam(line.playerType) ? myChatLines : opChatLines).add(line);
        }
        while (myChatLines.size() > MAX_CHAT_LINES) myChatLines.removeFirst();
        while (opChatLines.size() > MAX_CHAT_LINES) opChatLines.removeFirst();
        // pending 与 lines 同源：随后整列重挂走 lines 全量渲染，清空防重复补挂
        myChatPending.clear();
        opChatPending.clear();
        relayoutSideChatRows(true, 0);
        relayoutSideChatRows(false, 0);
    }
    /**
     * 屏幕旋转（rebindAfterRotation 复用同一实例）后回灌双方聊天：覆盖层/回退层旧视图随旋转销毁，
     * 撤销本类持有的弹幕视图引用与暂存（不丢 myChatLines/opChatLines 聊天历史），
     * 再把保存的双方聊天行整列重挂到新覆盖层，避免横竖屏切换后聊天记录丢失（用户反馈）。
     */
    public void retainAcrossRotation() {
        cancelPendingLongPress();
        danmakuHeld = false;   // 旋转清场：撤销按住减速态，避免残留标志使新弹幕错速
        for (TextView tv : danmakuViews) {
            tv.animate().cancel();
        }
        danmakuViews.clear();
        danmakuQueue.clear();
        danmakuGroupRunning = false;
        danmakuGroupEnterPending = 0;
        danmakuPumpGeneration++;
        myChatPending.clear();
        opChatPending.clear();
        // 大厅聊天容器挂在旧 layout_danmaku 上，重建后失效：置空待下次 enterLobbyChatMode 重建
        lobbyChatContainer = null;
        if (!lobbyChatMode) {
            relayoutSideChatRows(true, 0);
            relayoutSideChatRows(false, 0);
        }
    }
    // === player waiting 大厅聊天模式 ===

    /**
     * 进入大厅聊天模式：全部消息在 layout_danmaku 中按
     * 从上往下、旧到新的静态列表显示（每条一个 TextView、半透明黑底），
     * 最多 10 条，超出移除最上方最旧的一条；系统/观战消息(8/9/10/11-19)与玩家消息
     * 同列表渲染（对齐 drawing.cpp !dInfo.isStarted 的全类型静态纵列），不再走
     * 会被 PlayerWaitingDialog 盖住的 drawspec 弹幕带；
     * 等待界面弹出前先行到达的系统消息（加入房间广播）在此按序回灌；
     * 决斗内分侧聊天（tv_chat_message_1/2）与弹幕滚动在此期间停用
     */
    public void enterLobbyChatMode() {
        lobbyChatMode = true;
        clearDanmaku();
        // 聊天/提示容器用 INVISIBLE 而非 GONE：GONE 会让整行退出布局而改变相机上锚线（HUD
        // 视觉底边），决斗场取景随之重解；大厅聊天不显示此列内容，保留占位不影响任何观感
        if (ctl.layoutChatMessages != null)
            ctl.layoutChatMessages.setVisibility(View.INVISIBLE);
        if (ctl.layoutDanmaku == null) return;
        if (lobbyChatContainer == null) {
            lobbyChatContainer = new LinearLayout(ctl.activity);
            lobbyChatContainer.setOrientation(LinearLayout.VERTICAL);
            float density = ctl.activity.getResources().getDisplayMetrics().density;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START);
            lp.leftMargin = (int) (8 * density);
            lp.rightMargin = (int) (8 * density);
            ctl.layoutDanmaku.addView(lobbyChatContainer, lp);
        }
        lobbyChatContainer.removeAllViews();
        ctl.layoutDanmaku.setVisibility(View.VISIBLE);
        // 回灌等待界面就绪前先行到达的系统/观战消息（旧→新，appendLobbyChat 内部
        // 仍有超 10 条裁剪）；容器就绪才清空，未就绪（layoutDanmaku==null 早退）则保留
        if (lobbyChatContainer != null) {
            while (!pendingLobbyMsgs.isEmpty()) {
                PendingLobbyMsg p = pendingLobbyMsgs.removeFirst();
                appendLobbyChat(p.type, p.text);
            }
        }
    }

    /** 决斗开始：退出大厅聊天模式，恢复决斗内玩家分侧聊天 + 系统/观战弹幕；
     *  未回灌完的缓存随大厅界面一并作废，防止残留到下一次建连串会话 */
    public void exitLobbyChatMode() {
        if (!lobbyChatMode) return;
        lobbyChatMode = false;
        pendingLobbyMsgs.clear();
        if (lobbyChatContainer != null) lobbyChatContainer.removeAllViews();
        clearDanmaku();
    }

    /** 大厅聊天列表追加：旧→新从上往下排列，每条独立半透明黑底；超过 10 条移除最上方旧消息；颜色对齐 drawing.cpp chatColor */
    protected void appendLobbyChat(int playerType, String message) {
        if (lobbyChatContainer == null) return;
        if (message == null) message = "";
        // 玩家(0-3)表情在等待界面对应席位名右对齐处显示气泡（用户规格：player waiting 可
        // 发表情，气泡跟随席位）：纯表情码直接转气泡；内嵌 &xxx 表情码提取转气泡、
        // 剩余文字照常入大厅列表；剥离后无剩余文字则只显示气泡不显空行
        if (playerType >= 0 && playerType < 4) {
            PlayerWaitingDialog dlg = ctl.activity.getPlayerWaitingDialog();
            if (isEmoticonCode(message)) {
                if (dlg != null) dlg.showSeatEmote(playerType, message);
                return;
            }
            StringBuilder emoteSb = new StringBuilder();
            List<String> embeddedCodes = extractEmbeddedEmoticonCodes(message, emoteSb);
            if (!embeddedCodes.isEmpty()) {
                if (dlg != null) {
                    for (String code : embeddedCodes) dlg.showSeatEmote(playerType, code);
                }
                message = emoteSb.toString().trim();
                if (message.isEmpty()) return;
            }
        }
        String text;
        int color;
        if (playerType >= 0 && playerType < 4) {
            // 玩家消息：昵称: 内容（颜色对齐 chatColor[0..3] 白色）；开启隐藏昵称时前缀走 [********]
            text = lobbyPlayerChatText(playerType, message);
            color = YGOUtil.c(R.color.white);
        } else if (playerType == 8) {
            text = "[System]: " + message;
            color = YGOUtil.c(R.color.chat_color_lavender);                       // chatColor[8]
        } else if (playerType == 9) {
            text = "[Script Error]: " + message;
            color = YGOUtil.c(R.color.chat_color_red);                       // chatColor[9]
        } else if (playerType == 10) {
            text = "[********]: " + message;
            color = YGOUtil.c(R.color.chat_color_red);                       // chatColor[10]
        } else {
            // 观战者 11-19（无前缀）与其他未知类型
            text = message;
            color = (playerType >= 11 && playerType <= 19)
                    ? DANMAKU_OBS_COLORS[playerType - 11] : YGOUtil.c(R.color.white);
        }
        TextView tv = new TextView(ctl.activity);
        tv.setText(text);
        // 登记本行的类型与原文：隐藏昵称开关切换时据此重算前缀（见 refreshLobbyChatNames），
        // 否则已显示的聊天行会一直挂着切换前的真名/遮蔽名
        tv.setTag(new PendingLobbyMsg(playerType, message));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);  // 与 tv_chat_message 统一 9sp
        tv.setTextColor(color);
        tv.setBackgroundColor(CHAT_BG_COLOR);               // 对齐 drawing.cpp draw2DRectangle 0xa0000000
        tv.setShadowLayer(1f, 1f, 1f, YGOUtil.c(R.color.black));
        float density = ctl.activity.getResources().getDisplayMetrics().density;
        int hPadding = (int) (3 * density);
        tv.setPadding(hPadding, 0, hPadding, 0);
        // 等待界面（PlayerWaitingDialog 显示中）聊天/系统消息长按复制：大厅聊天行挂在
        // Activity 树的 layout_danmaku 上（排在 GameFieldView 之后，逆序派发优先命中），
        // 而等待弹窗对内容区以外的触摸经 DragFrameLayout 透传回 decorView 时不走
        // Activity.dispatchTouchEvent，决斗内的全局长按观察者收不到事件；改用视图自身的
        // 系统长按判定（透传手势同样投递到 decorView 子树），命中即复制该行并 Toast
        // 提示，与决斗内聊天行/弹幕长按复制同规格
        tv.setLongClickable(true);
        tv.setOnLongClickListener(v -> {
            copyChatText(((TextView) v).getText().toString());
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = (int) (2 * density);          // 每条之间留间隙，黑底不连成整块
        lobbyChatContainer.addView(tv, lp);
        // 超过 10 条：移除最上方最旧的一条
        while (lobbyChatContainer.getChildCount() > MAX_LOBBY_CHAT_LINES) {
            lobbyChatContainer.removeViewAt(0);
        }
    }
    /**
     * 决斗内双方聊天行文本：「昵称: 内容」，开启隐藏昵称时前缀取 [********]
     * （对齐 gframe AddChatMsg 把玩家 0-3 归一为隐藏名桶 10，行色/分边仍按发送方）。
     */
    protected String sideChatText(int chatType, String message) {
        return chatNickPrefix(chatNameByLocalType(chatType)) + ": " + message;
    }

    /**
     * 隐藏玩家昵称开关切换后重算双方聊天行的前缀并整列重挂：两侧在屏行与尚未落容器的
     * 暂存行是同一批 TimedLine 对象，逐个改写 text 后 relayoutSideChatRows 会按新文本重建视图。
     * 大厅聊天模式（分侧行不展示）或两侧均无在屏行时无需重建容器，只重算文本即可。
     */
    protected void refreshSideChatNames() {
        for (TimedLine line : myChatLines) retextLine(line);
        for (TimedLine line : opChatLines) retextLine(line);
        for (TimedLine line : myChatPending) retextLine(line);
        for (TimedLine line : opChatPending) retextLine(line);
        if (lobbyChatMode || (myChatLines.isEmpty() && opChatLines.isEmpty())) return;
        relayoutSideChatRows(true, 0);
        relayoutSideChatRows(false, 0);
    }

    /** 按当前设置重算单行的展示文本：仅前缀由玩家昵称拼成的行（chatType 0-3）参与。
     *  前缀一律用发送时固定的真名（senderName），不按 chatType 重查：历史行不该被之后的
     *  视角切换、换备重绑改写（切视角后再开关隐藏昵称即串名） */
    protected void retextLine(TimedLine line) {
        if (line == null || line.chatType < 0 || line.chatType > 3) return;
        line.text = chatNickPrefix(line.senderName) + ": " + line.message;
    }

    /** 大厅玩家(0-3)聊天行文本：对齐 gframe game.cpp AddChatMsg L2295——勾选隐藏玩家昵称时
     *  玩家类型归一为 10（隐藏名桶），前缀取 [********]；颜色仍按发送方座位（chatColor[0..3]）。
     */
    protected String lobbyPlayerChatText(int playerType, String message) {
        return chatNickPrefix(chatNickname(playerType)) + ": " + message;
    }

    /**
     * 隐藏玩家昵称开关的统一重渲染入口（由 {@code GameSettingsApplier.apply} 经
     * {@code GameFieldController.refreshChatNicknames} 调用）：三处聊天文本同时按新设置切换，
     * 不依赖下一条消息到达——大厅聊天列表、决斗内双方聊天行、消息记录·聊天tab。
     */
    public void refreshChatNicknameDisplay() {
        refreshLobbyChatNames();
        refreshSideChatNames();
        DuelLogDialog.refreshChatLines(this::formatChatLogLine);
    }

    /**
     * 即时重渲染大厅聊天列表的玩家前缀：只重写玩家行（0-3），系统/脚本错误/观战行的
     * 前缀与本设置无关。
     */
    protected void refreshLobbyChatNames() {
        if (lobbyChatContainer == null) return;
        for (int i = 0; i < lobbyChatContainer.getChildCount(); i++) {
            View child = lobbyChatContainer.getChildAt(i);
            if (!(child instanceof TextView) || !(child.getTag() instanceof PendingLobbyMsg)) continue;
            PendingLobbyMsg line = (PendingLobbyMsg) child.getTag();
            if (line.type < 0 || line.type >= 4) continue;
            ((TextView) child).setText(lobbyPlayerChatText(line.type, line.text));
        }
    }

    // === 决斗内聊天行/弹幕长按观察（覆盖层事件穿透，触摸由 Activity 派发后命中文字） ===

    /**
     * 由 {@code YGOProActivity.dispatchTouchEvent} 转发的全局触摸观察（不消费事件，普通点按仍穿透到
     * 下层决斗场）：
     * · 按住血条下方聊天行 → 复制该行文本（静态不滚动，无需减速）；
     * · 按住横向弹幕 → 复制该条文本，并把全部弹幕减速至当前速度的一半，松开（ACTION_UP/CANCEL）恢复原速。
     * 起点命中判定在长按超时（ViewConfiguration 长按时长）且未超 slop 移动时成立。
     */
    public void onFieldTouch(MotionEvent e) {
        initTouchConfig();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downWinX = e.getX();
                downWinY = e.getY();
                final float x = downWinX, y = downWinY;
                cancelPendingLongPress();
                pendingLongPress = () -> onLongPressHit(x, y);
                ctl.mainHandler.postDelayed(pendingLongPress, longPressTimeoutMs);
                return;
            }
            case MotionEvent.ACTION_MOVE: {
                // 长按成立前移动超 slop 视为滑动/正常操作，取消长按；成立后（已 held）保持到松开
                if (pendingLongPress != null) {
                    float dx = e.getX() - downWinX;
                    float dy = e.getY() - downWinY;
                    if (dx * dx + dy * dy > touchSlopPx * touchSlopPx) {
                        cancelPendingLongPress();
                    }
                }
                return;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                cancelPendingLongPress();
                if (danmakuHeld) setDanmakuHeld(false);   // 松开恢复原速
                return;
            }
            default:
        }
    }
    /**
     * 聊天tab行格式化（与 appendLobbyChat 的前缀/取名口径同源）：
     * 玩家(0-3)→「昵称: 内容」（昵称经 chatLocalType/chatNameByLocalType 按先攻视角取值，
     * 实况与回放预载同源；开启隐藏玩家昵称时前缀同样取 [********]）；8→[System]；
     * 9→[Script Error]；观战 11-19 无前缀（对齐大厅列表，观战昵称服务端不下发）；
     * 其余（4-7/10/20+ 含归一前的隐藏名路径）→[********]。
     * 与显示屏蔽开关（禁用聊天/屏蔽观战）无关，记录始终全量保留。
     */
    protected String formatChatLogLine(int playerType, String message) {
        if (message == null) message = "";
        if (playerType >= 0 && playerType < 4)
            return chatNickPrefix(chatNameByLocalType(chatLocalType(playerType))) + ": " + message;
        if (playerType == 8) return "[System]: " + message;
        if (playerType == 9) return "[Script Error]: " + message;
        if (playerType >= 11 && playerType <= 19) return message;
        return "[********]: " + message;
    }

    /**
     * 录像聊天预载（用户规格：打开录像即全部可见）：一次性把聊天时间线内全部 0xF1 帧体
     * 按帧序（即时间序）解析格式化后灌入消息记录·聊天tab，无需播放到对应时间点；先清旧表
     * 防重复点播叠加。在引擎主线程调用（EngineCallbackDelegate 转发），此时 replayMode 与
     * playerInfos 昵称已由 ReplayPlayer.load 的 startSession 先行写好，取名与实况同源。
     */
    public void preloadReplayChat(List<byte[]> bodies) {
        DuelLogDialog.clearChats();
        if (bodies == null) return;
        for (byte[] body : bodies) {
            if (body == null || body.length < 2) continue;
            int playerType = body[0] & 0xFF;
            String text = new String(body, 1, body.length - 1,
                    StandardCharsets.UTF_8);
            if (text.isEmpty()) continue;
            DuelLogDialog.addChat(playerType, text, formatChatLogLine(playerType, text));
        }
    }

    /** 隐藏聊天消息文本（对齐 gframe BUTTON_CHATTING 切换关闭时的 ClearChatMsg：清空聊天显示） */
    public void clearChatMessages() {
        myChatLines.clear();
        opChatLines.clear();
        recentObserverChats.clear();
        clearDanmaku();   // clearChatMessages() 末尾：停止聊天时清空弹幕
        if (ctl.tvChatMessage1 != null) {
            ctl.tvChatMessage1.setText("");
            ctl.tvChatMessage1.setVisibility(View.GONE);
        }
        if (ctl.tvChatMessage2 != null) {
            ctl.tvChatMessage2.setText("");
            ctl.tvChatMessage2.setVisibility(View.GONE);
        }
    }
    protected boolean isEmoticonCode(String message) {
        if (message == null || message.isEmpty()) return false;
        for (String code : TextureLoader.EMOTICON_KEYS) {
            if (code.equals(message)) return true;
        }
        return false;
    }

    /**
     * 扫描文本中内嵌的表情码（EMOTICON_KEYS 表内 & 前缀码，同一位置最长匹配），
     * 命中的码返回、非码文本原样拼入 remaining；无命中时返回空列表。
     */
    protected List<String> extractEmbeddedEmoticonCodes(String text, StringBuilder remaining) {
        List<String> codes = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '&') {
                String matched = null;
                for (String code : TextureLoader.EMOTICON_KEYS) {
                    if (text.startsWith(code, i)
                            && (matched == null || code.length() > matched.length())) {
                        matched = code;
                    }
                }
                if (matched != null) {
                    codes.add(matched);
                    i += matched.length();
                    continue;
                }
            }
            remaining.append(c);
            i++;
        }
        return codes;
    }

    /** 将表情图片气泡显示到发送方头像下方，并刷新自动隐藏计时 */
    protected void showEmoteBubble(int playerType, String code) {
        if (ctl.engine == null) return;
        // 与文字聊天同一个判定（isChatOurTeam 已收口到 chatLocalType 的槽位 bit0）：
        // 保证“我方与队友表情固定左侧头像、对手及对手队友表情固定右侧头像”，并随观战
        // 「切换视角」一同换边，不会出现在名字已换边而气泡还在原侧的情形。
        boolean selfSide = isChatOurTeam(playerType);
        ImageView bubble = selfSide ? ivPlayerEmoteBubble : ivOpponentEmoteBubble;
        if (bubble == null) return;
        Bitmap bmp = TextureLoader.get().getEmoticon(code);
        if (bmp == null || bmp.isRecycled()) return;
        bubble.setImageBitmap(bmp);
        bubble.setVisibility(View.VISIBLE);
        Runnable hide = selfSide ? hidePlayerEmoteBubble : hideOpponentEmoteBubble;
        ctl.mainHandler.removeCallbacks(hide);
        ctl.mainHandler.postDelayed(hide, EMOTE_BUBBLE_DURATION_MS);
    }

    /** 清场（GameFieldController.hide）：清空双方聊天记录、进行中的弹幕、大厅聊天与表情气泡 */
    public void resetOnHide() {
        myChatLines.clear();
        opChatLines.clear();
        clearDanmaku();
        // 清场时兜底退出大厅聊天模式（下次 showPlayerWaiting 会重新进入）
        lobbyChatMode = false;
        if (lobbyChatContainer != null) lobbyChatContainer.removeAllViews();
        // 清场时隐藏表情气泡并撤销延时隐藏任务
        if (ivPlayerEmoteBubble != null) ivPlayerEmoteBubble.setVisibility(View.GONE);
        if (ivOpponentEmoteBubble != null) ivOpponentEmoteBubble.setVisibility(View.GONE);
        ctl.mainHandler.removeCallbacks(hidePlayerEmoteBubble);
        ctl.mainHandler.removeCallbacks(hideOpponentEmoteBubble);
    }
}
