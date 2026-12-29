package cn.garymb.ygomobile.game.engine;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.utils.CardCodes;
import cn.garymb.ygomobile.utils.DeclaredCard;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.ServerCodes;
import ocgcore.enums.GameMessage;

/**
 * === Game Actions ===
 * 自 GameEngine 拆分而来：对局内主动操作——猜拳/先攻选择/卡组上报/应答/时间确认。
 */
public class GameActions {

    private final GameEngine engine;

    public GameActions(GameEngine engine) {
        this.engine = engine;
    }

    public void sendHandResult(int result) {
        engine.client.sendHandResult(result);
    }

    public void sendTPResult(boolean chooseFirst) {
        engine.client.sendTPResult(chooseFirst);
    }

    private static final String PREF_SERVER_CARD_CODES = "server_card_codes";
    /** 服务器认识的卡号（先行号/正式号），见 {@link ServerCodes} */
    private ServerCodes serverCodes;
    /** 最近提交的卡组，卡号为玩家卡组里的原样 */
    private List<Integer> deckMain, deckExtra, deckSide;

    private synchronized void sendDeck(List<Integer> main, List<Integer> extra, List<Integer> side) {
        if (serverCodes == null) {
            serverCodes = new ServerCodes(PreReleaseCodes.get(), AppsSettings.get().getSettings(PREF_SERVER_CARD_CODES));
        }
        serverCodes.begin(engine.connection.serverAddress(), System.currentTimeMillis() / 1000);
        saveServerCodes();
        deckMain = new ArrayList<>(main);
        deckExtra = new ArrayList<>(extra);
        deckSide = new ArrayList<>(side);
        engine.client.sendUpdateDeck(serverCodes.toSend(deckMain), serverCodes.toSend(deckExtra), serverCodes.toSend(deckSide));
    }

    /** 重启应用后回到对局时，发出的卡组须与服务器保存的一致；下次提交卡组也用得上 */
    private void saveServerCodes() {
        AppsSettings.get().saveSettings(PREF_SERVER_CARD_CODES, serverCodes.toString());
    }

    /**
     * 服务器不认识卡组中的 code 而拒绝了卡组：有同一张卡的另一个卡号可换时，换号重发并重新准备。
     *
     * @return 是否已重发；否则照常提示玩家
     */
    public synchronized boolean resendRefusedDeck(int code) {
        // 单人双开的几份卡组共用一条连接，且主机就是本机，卡库相同
        if (deckMain == null || serverCodes == null || engine.soloMode) {
            return false;
        }
        boolean again = serverCodes.refused(code);
        saveServerCodes();
        if (!again) {
            return false;
        }
        Log.i("GameActions", "server does not know " + code + ": deck sent again with the card's other code");
        engine.client.sendUpdateDeck(serverCodes.toSend(deckMain), serverCodes.toSend(deckExtra), serverCodes.toSend(deckSide));
        engine.client.sendReady();
        return true;
    }

    /** 宣言卡名时发出的卡号，每局一份，见 {@link DeclaredCard} */
    private DeclaredCard declaredCard;

    private synchronized DeclaredCard declared() {
        if (declaredCard == null) {
            declaredCard = new DeclaredCard(PreReleaseCodes.get(), this::serverTookDeclared);
        }
        return declaredCard;
    }

    private synchronized void serverTookDeclared(int refused, int taken) {
        if (engine.isSingleMode || serverCodes == null || deckMain == null) {
            return;
        }
        List<Integer> deck = new ArrayList<>(deckMain);
        deck.addAll(deckExtra);
        deck.addAll(deckSide);
        serverCodes.declared(refused, taken, deck);
        saveServerCodes();
    }

    /** 该服务器是否拒绝过这张卡（或同卡包的卡）的先行号 */
    private synchronized boolean serverTakesOfficial(int code) {
        if (serverCodes == null) {
            return false;
        }
        CardCodes cards = PreReleaseCodes.get();
        List<Integer> codes = cards.here(code);
        List<Integer> sent = serverCodes.toSend(codes);
        for (int i = 0; i < codes.size(); i++) {
            if (cards.isTemporary(codes.get(i)) && !cards.isTemporary(sent.get(i))) {
                return true;
            }
        }
        return false;
    }

    /** 玩家宣言了这张卡 */
    public void sendDeclaredCard(int code) {
        // 残局在本机引擎中进行，卡库就是本机的
        sendDeclaredCode(declared().toSend(code, engine.isSingleMode || serverTakesOfficial(code)));
    }

    private void sendDeclaredCode(int code) {
        ByteBuffer buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(code);
        engine.sendResponse(buf.array());
    }

    private boolean redeclare(int code) {
        if (code == 0) {
            return false;
        }
        Log.i("GameActions", "the declared card was refused: it goes out as " + code);
        // 重发的询问带来的标题没有弹窗来用
        engine.field.selectHint = 0;
        int now = declared().whenServerListens(code, !engine.isSingleMode && engine.field.dInfo.timeLimit > 0);
        if (now != 0) {
            sendDeclaredCode(now);
        }
        return true;
    }

    /** 收到 MSG_RETRY。返回 true 时已改发宣言卡片的另一个卡号，不必让玩家重选 */
    boolean redeclareAfterRetry() {
        return redeclare(declared().refused());
    }

    /** 收到宣言卡片的询问，返回值同上 */
    boolean redeclareAsked(byte[] question) {
        return redeclare(declared().asked(question));
    }

    /** 收到服务器自己的聊天提示 */
    public void onServerNotice() {
        declared().notice();
    }

    /** 收到对局消息，在派发之前 */
    void onDuelMessage(int msgType) {
        if (msgType == GameMessage.Retry.value() || msgType == GameMessage.Hint.value()
                || msgType == GameMessage.AnnounceCard.value()) {
            // srvpro 重发询问前会先重发它的提示
            return;
        }
        declared().clear();
        if (msgType == GameMessage.Start.value()) {
            // 新的一局，可能在另一台服务器上
            synchronized (this) {
                declaredCard = null;
            }
        }
    }

    public void sendDeckUpdate(List<Integer> main, List<Integer> extra, List<Integer> side) {
        sendDeck(main, extra, side);
        // 预读本方卡组全部卡图（TextureLoader 后台解码 + LRU 缓存、内部去重），
        // 对局开始后我方抽卡/召唤直接带图，消除灰色占位闪现
        try {
            TextureLoader tl = TextureLoader.get();
            for (List<Integer> deck : new List[]{main, extra, side}) {
                if (deck == null) continue;
                for (Integer code : deck) {
                    if (code != null && code > 0) tl.getCardBitmap(code & 0xFFFFFFFFL);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public void sendResponse(byte[] responseData) {
        // 投降已进入结算（确认投降后服务端已按投降判负）：同样一律不发。旧写法只拦撤回屏障，
        // 确认投降后玩家抢点尚未收口的旧询问窗（或自动连锁的延迟应答）仍会把一条作废的应答
        // 打进已结束的对局，表现为“YOU LOSE 弹了但投降失效、不退出对局”
        if (engine.isSurrenderSettling()) {
            Log.w("GameActions", "response dropped: surrender already sent, len="
                    + (responseData == null ? 0 : responseData.length));
            return;
        }
        // 撤回后的应答代次屏障：被撤销询问的迟到应答（弹窗关闭前的点击、未取消的自动应答、
        // 按旧命令列表编码的指令）一律不发。服务端已把待应答席位转到回退后的新局面，错拍应答
        // 轻则被引擎判为非法引发 MSG_RETRY 风暴（表现为通讯中断），重则旧列表里的合法指令凭空
        // 推进新局面（表现为直接跳到下个回合）；新询问到达后本出口自动恢复放行
        if (engine.isResponseBlocked()) {
            Log.w("GameActions", "response dropped by undo barrier, len="
                    + (responseData == null ? 0 : responseData.length));
            return;
        }
        // 对齐 duelclient.cpp DuelClient::SendResponse L4503-4520：对主阶/战斗指令的任何应答
        // 离场瞬间即收起下一阶段(BP/M2)、结束阶段(EP)与洗切按钮，连锁/效果处理期间不再显示，
        // 直至下一条指令通讯重新点亮；按钮显隐属 UI，经 listener 回调由界面侧按当前询问类型处理；
        // 被屏障丢弃的应答未真正离场，不触发收起
        if (engine.listener != null) engine.listener.onResponseSent();
        // 残局：无网络，应答经引擎泵线程喂回本地决斗引擎（对齐 SingleMode::SetResponse）
        if (engine.isSingleMode) {
            Log.i("GameActions", "response -> single mode, len="
                    + (responseData == null ? 0 : responseData.length));
            engine.singleRunner.submitResponse(responseData);
            return;
        }
        declared().answering();
        engine.client.sendResponse(responseData);
        // 应答确实发出去了：从此刻起服务端应当要么把下一条询问挂给本席位、要么回一条 MSG_WAITING。
        // 两者都没到的看门狗会请服务端重发（询问丢失自愈，见 GameEngine#notifyResponseSent）
        engine.notifyResponseSent();
    }

    public void sendTimeConfirm() {
        engine.client.sendTimeConfirm();
        int code = declared().timerConfirmed();
        if (code != 0) {
            sendDeclaredCode(code);
        }
    }

    public int getSelfType() {
        return engine.client.selfType;
    }
}
