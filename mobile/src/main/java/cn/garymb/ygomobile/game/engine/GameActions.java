package cn.garymb.ygomobile.game.engine;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.ServerCodes;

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
        engine.client.sendResponse(responseData);
        // 应答确实发出去了：从此刻起服务端应当要么把下一条询问挂给本席位、要么回一条 MSG_WAITING。
        // 两者都没到的看门狗会请服务端重发（询问丢失自愈，见 GameEngine#notifyResponseSent）
        engine.notifyResponseSent();
    }

    public void sendTimeConfirm() {
        engine.client.sendTimeConfirm();
    }

    public int getSelfType() {
        return engine.client.selfType;
    }
}
