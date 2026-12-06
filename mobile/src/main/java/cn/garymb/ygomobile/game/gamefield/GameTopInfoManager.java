package cn.garymb.ygomobile.game.gamefield;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.game.engine.GameEngine;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.function.Consumer;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.utils.YGOUtil;

/**
 * layout_top_info 顶部玩家信息条统一管理类（供 YGOProActivity 调用）。
 * 集中初始化 layout_top_info 相关布局，功能对照 drawing.cpp::DrawMisc()：
 * - 双方头像（drawing.cpp L992-994 tAvatar）
 * - 玩家名称（drawing.cpp L1031-1050 hostname/clientname），LP 以血条呈现（tLPBar）
 * - 回合计数 + 当前回合方面板高亮（drawing.cpp L996-1003 LPBarFrame 彩色/灰色、L1052-1057 回合数字）
 * - 手卡数/总卡数与颜色规则（drawing.cpp L1014-1025 str_card_count + card_count_color，
 *   颜色逻辑复用 GameField.refreshCardCountDisplay() 的忠实移植）
 * - 决斗倒计时与颜色分档（drawing.cpp L1005-1012 str_time_left + time_color，
 *   分档规则与 game.cpp RefreshTimeDisplay 一致）
 */
public class GameTopInfoManager extends GameTopInfoManagerBase {

    /**
     * Constructor (public entry of the split chain; the assignment lives
     * in the base layer).
     */
    public GameTopInfoManager(YGOProActivity activity, Handler mainHandler) {
        super(activity, mainHandler);
        // 引擎派发线程在发动登记/回合轮转/开局胜负/撤回回退/换视角后只能拿到静态入口
        //（同 CardDetailPanel.refreshCardDetailMarks 的约定）：经最新实例回到主线程刷徽标
        sLive = this;
    }

    /** 当前活动的顶部信息条实例（旋转重建/重进决斗时由新构造覆盖） */
    private static GameTopInfoManager sLive;

    /**
     * 持续适用中效果徽标的统一刷新入口（引擎派发线程与主线程均可调）：重新解算两侧条目并切徽标
     * 闪动。调用点与卡详已发动标记完全同源（MSG_CHAINING 登记 / MSG_NEW_TURN / MSG_START / MSG_WIN /
     * 撤回回退 / 视角互换），叠加召唤成功（*SUMMONED，召唤誓约不入连锁只能跟召唤事件走）与
     * 链无效（MSG_CHAIN_NEGATED / MSG_CHAIN_DISABLED），
     * 保证两处对「哪些效果还在适用」的口径不会分叉。
     * <p>合批：一次事件可能连投多次请求，remove+post 只留最后一次真跑（与
     * {@link ApplyingEffectsPopup#show} 的条目指纹短路同一目的，避免重复重解与重复刷窗）。
     */
    public static void refreshApplyingEffects() {
        GameTopInfoManager m = sLive;
        if (m == null) return;
        m.mainHandler.removeCallbacks(m.applyingRefreshTask);
        m.mainHandler.post(m.applyingRefreshTask);
    }

    /** {@link #refreshApplyingEffects()} 的实体（持有固定对象引用才能被 removeCallbacks 命中） */
    private final Runnable applyingRefreshTask = this::refreshApplyingEffectsNow;

    /**
     * 主线程解算并落地：两侧条目缓存→徽标闪动→已展开的下拉列表同步。列表是两侧同展的两份面板，
     * 故只要任一侧还有条目就原地刷新两份（条目为空的那侧自己收掉它的窗口），两侧都空才整体收起。
     */
    private void refreshApplyingEffectsNow() {
        // 引擎权威来源（用户新规格）：解算前按各侧场上卡的 descHints（CHINT_DESC_ADD/REMOVE 维护）
        // 采一份在场持续效果快照，连同两本账本一并交给解算器——黑点子效果只有引擎上报的 offset 能定位
        // 到具体哪条在适用，纯文本无从区分；引擎未上报时该来源为空，行为回退到既有账本解算。
        // 同时采一份该侧场上「效果被无效」的卡码（用户规律 6/7：『…召唤成功的回合』『…特殊召唤（成功）
        // 过的回合』属在场上适用的效果，卡被无效期间不列，无效解除后下一次解算自行恢复）
        GameField field = activity.getEngine() != null ? activity.getEngine().getField() : null;
        applyingMe = ContinuousEffectApplier.forSide(0, field != null ? field.collectApplyingHints(0) : null,
                field != null ? field.collectNegatedCodes(0) : null);
        applyingOpp = ContinuousEffectApplier.forSide(1, field != null ? field.collectApplyingHints(1) : null,
                field != null ? field.collectNegatedCodes(1) : null);
        setApplyingPrompt(0, !applyingMe.isEmpty());
        setApplyingPrompt(1, !applyingOpp.isEmpty());
        if (applyingPopup == null || !applyingPopup.isShowing()) return;
        // 用户新规格：两侧列表同时展开，只要有一侧还有条目就原地刷新两份面板；两侧都空才整体收起
        if (applyingMe.isEmpty() && applyingOpp.isEmpty()) {
            applyingPopup.dismiss();
            return;
        }
        openApplyingPopup();
    }

    /**
     * 徽标点击：展开态下再点任一侧徽标即两侧一并收起；否则同时展开我方与对方两份列表
     *（用户新规格：点我方或对方头像下的感叹号都把双方列表一起显示，但各自贴本侧血条下方、
     * 各自带本侧标题，不混排进被点击侧的单一列表）。两侧都无条目时先重算一次再判。
     */
    private void onApplyingBadgeClick() {
        if (applyingPopup != null && applyingPopup.isShowing()) {
            applyingPopup.dismiss();
            return;
        }
        if (applyingMe.isEmpty() && applyingOpp.isEmpty()) {
            // 解算缓存为空（如进决斗前首次点击）：先重算一次再判，避免徽标在而列表空
            refreshApplyingEffectsNow();
            if (applyingMe.isEmpty() && applyingOpp.isEmpty()) return;
        }
        openApplyingPopup();
    }

    /** 同时展开双方列表（我方贴我方血条面板、对方贴对方血条面板，均锚 layout_top_info 下缘；
     *  已在展示的一侧只原地刷新行，条目为空的一侧不建窗口） */
    private void openApplyingPopup() {
        if (applyingPopup == null) {
            applyingPopup = new ApplyingEffectsPopup(activity, activity.getImageLoader());
            // 行点击→卡详面板（用户新规格）：列表只给时长语子句，完整效果文本与已打勾的
            // 序号段落回卡详看（与点场上卡/点询问窗卡图同一展示态路径）；本行那句文本
            // 一并带上，由卡详给对应描述铺半透明灰底（用户新规格）
            applyingPopup.setOnCardClick(this::showApplyingEffectCardDetail);
        }
        applyingPopup.show(layoutTopInfo, layoutPlayerPanel, layoutOpponentPanel,
                applyingMe, applyingOpp, hudScaleFactor);
    }

    /**
     * 列表行点击→在 carddetailpanel 展示该卡详情与已标记的序号效果文本（用户新规格），
     * 并把本行展示的时长语子句与段落序一并交给卡详，给对应描述铺半透明灰底（用户新规格）：
     * 账本只记 卡码×半场×段落序，不带坐标，故按卡码合成携带归属半场的临时 ClientCard
     * （同 CardSelectController.showCardInfoFromItem / YesOrNoDialog.bindCardDetailClick 口径）：
     * 走 ClientCard 路径才能让 binder 按 displayedSide 取账本标记（我方绿勾/对方红勾）
     * 与可发动呼吸条目；改传 Card 则按双方合并展示（side=-1）并丢掉半场归属。
     */
    private void showApplyingEffectCardDetail(int code, int side, String clause, int clauseOffset) {
        if (code <= 0) return;
        CardDetailPanel panel = activity.getCardDetailPanel();
        if (panel == null) return;
        ClientCard cc = new ClientCard();
        cc.code = code & 0x7fffffff;
        // side 已是本地索引（0=我方），binder 直接据此定 displayedSide，不再经 localPlayer 换算
        cc.controler = side == 1 ? 1 : 0;
        // 账本不带区域坐标：location/sequence 置 0 即可，详情面板全按卡表原值渲染，
        // 且 showCard(ClientCard) 不读这两个字段（仅 displayCode/controler 参与绑定）
        cc.location = 0;
        cc.sequence = 0;
        cc.position = 0x1;
        panel.showApplyingEffectCard(cc, clause, clauseOffset);
    }

    /** 统一初始化 layout_top_info 全部视图（由 YGOProActivity.initViews 调用） */
    public void initViews() {
        layoutGameRight = activity.findViewById(R.id.layout_game_right);
        layoutTopInfo = activity.findViewById(R.id.layout_top_info);
        layoutPlayerPanel = activity.findViewById(R.id.layout_player_panel);
        layoutOpponentPanel = activity.findViewById(R.id.layout_opponent_panel);
        layoutPlayerInfoCol = activity.findViewById(R.id.layout_player_info_col);
        layoutOpponentInfoCol = activity.findViewById(R.id.layout_opponent_info_col);
        ivPlayerAvatar = activity.findViewById(R.id.iv_player_avatar);
        ivOpponentAvatar = activity.findViewById(R.id.iv_opponent_avatar);
        layoutPlayerAvatarBox = activity.findViewById(R.id.layout_player_avatar_box);
        layoutOpponentAvatarBox = activity.findViewById(R.id.layout_opponent_avatar_box);
        layoutPlayerBarBox = activity.findViewById(R.id.layout_player_bar_box);
        layoutOpponentBarBox = activity.findViewById(R.id.layout_opponent_bar_box);
        ivPlayerAvatarFrame = activity.findViewById(R.id.iv_player_avatar_frame);
        ivPlayerBarFrame = activity.findViewById(R.id.iv_player_bar_frame);
        ivOpponentAvatarFrame = activity.findViewById(R.id.iv_opponent_avatar_frame);
        ivOpponentBarFrame = activity.findViewById(R.id.iv_opponent_bar_frame);
        ivPlayerLpBar = activity.findViewById(R.id.iv_player_lp_bar);
        ivPlayerLpBarLayer = activity.findViewById(R.id.iv_player_lp_bar_layer);
        ivOpponentLpBar = activity.findViewById(R.id.iv_opponent_lp_bar);
        ivOpponentLpBarLayer = activity.findViewById(R.id.iv_opponent_lp_bar_layer);
        tvPlayerName = activity.findViewById(R.id.tv_player_name);
        tvPlayerTime = activity.findViewById(R.id.tv_player_time);
        tvPlayerCardCount = activity.findViewById(R.id.tv_player_card_count);
        tvOpponentName = activity.findViewById(R.id.tv_opponent_name);
        tvOpponentTime = activity.findViewById(R.id.tv_opponent_time);
        tvOpponentCardCount = activity.findViewById(R.id.tv_opponent_card_count);
        tvPlayerLpNumber = activity.findViewById(R.id.tv_player_lp_number);
        tvOpponentLpNumber = activity.findViewById(R.id.tv_opponent_lp_number);
        tvTurnCounter = activity.findViewById(R.id.tv_turn_counter);
        ivUndo = activity.findViewById(R.id.iv_undo);
        if (ivUndo != null) {
            // 点击即请求回退本方最近一个动作（服务端按锚点整段回退并重挂该动作前的询问）
            ivUndo.setOnClickListener(v -> activity.requestUndo());
        }
        ivPlayerCardBack = activity.findViewById(R.id.iv_player_card_back);
        ivOpponentCardBack = activity.findViewById(R.id.iv_opponent_card_back);
        ivPlayerApplying = activity.findViewById(R.id.iv_player_applying);
        ivOpponentApplying = activity.findViewById(R.id.iv_opponent_applying);
        // 徽标点击同时展开两侧持续适用中效果列表（initViews 可随旋转重建重入，故需重新挂监听）
        if (ivPlayerApplying != null) ivPlayerApplying.setOnClickListener(v -> onApplyingBadgeClick());
        if (ivOpponentApplying != null) ivOpponentApplying.setOnClickListener(v -> onApplyingBadgeClick());
        // 重绑视图树后旧实例的呼吸动画会按字段引用驱动新视图（旋转重建场景）：先整体收口，
        // 再由 prepareForDisplay 的 refreshApplyingEffects 按当前账本重新点亮
        resetApplyingHints();
        applyingMe = Collections.emptyList();
        applyingOpp = Collections.emptyList();

        setupAvatarImages();
        setupCardBackImages();
        applyTopInfoSize();
        // 在显的两侧列表重贴：本窗为 adjustResize，点聊天输入框抬键盘会压缩窗口、weight 布局的
        // 血条面板随之升降，而两侧列表是独立 PopupWindow、不随窗口重排，不重贴就停在键盘弹起前的
        // 旧位置（用户反馈：列表没跟着血条框一起抬高）。showPanel 内部按位置比对，只在真变了时
        // 下发 update，条目/缩放未变时不重建行也不打断玩家滚动。
        final View.OnLayoutChangeListener applyingReanchor = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (applyingPopup != null && applyingPopup.isShowing()) openApplyingPopup();
        };
        if (layoutTopInfo != null) layoutTopInfo.addOnLayoutChangeListener(applyingReanchor);
        // layout_game_right 尺寸变化（旋转/分屏/平板高分辨率）时重新等比缩放 gameTopInfo
        if (layoutGameRight != null) {
            layoutGameRight.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int w = r - l, hgt = b - t;
                int ow = or - ol, oh = ob - ot;
                if ((w != ow || hgt != oh) && w > 0 && hgt > 0) {
                    applyTopInfoSize();
                    //尺寸变化同样带动面板底缘移动，列表按新几何重贴（HUD 系数变了则连带重排行）
                    if (applyingPopup != null && applyingPopup.isShowing()) openApplyingPopup();
                }
            });
        }
        reset();
    }

    public float getHudScaleFactor() {
        return hudScaleFactor;
    }

    /** 注册 HUD 缩放系数变化监听；当前值由调用方自行 getHudScaleFactor 取用 */
    public void addHudScaleObserver(Consumer<Float> observer) {
        if (observer != null) hudScaleObservers.add(observer);
    }

    /** 恢复对局开始前的初始显示 */
    public void reset() {
        stopTimer();
        stopUndoPulse();
        // 新一局/重进决斗：上一局的链路状态不得带入（服务端宽限期内的指示属于上一场会话）
        clearLinkStates();
        // 新一局/重进决斗：上一局的持续适用条目不再成立，徽标与下拉列表一并收口
        resetApplyingHints();
        ContinuousEffectApplier.clearCache();
        // 卡码→段落模型缓存同步收口：卡包热更/切换语言后按 Card.Desc 引用自动失效，
        // 这里再于新一局/重进决斗清一次，防长期驻留
        EffectParagraphLookup.clearCache();
        setPlayerDisplay(0, Constants.PlayerName, DEFAULT_LP_TEXT);
        setPlayerDisplay(1, "Opponent", DEFAULT_LP_TEXT);
        setTurnText(DEFAULT_TURN_TEXT);
        if (tvPlayerTime != null) tvPlayerTime.setVisibility(View.GONE);
        if (tvOpponentTime != null) tvOpponentTime.setVisibility(View.GONE);
        // 猜拳前回合方未定：双方 lpbarf 均灰色、名字均为默认白色，
        // 待 MSG_NEW_TURN/MSG_NEW_PHASE 到来后由 updateTurn 切到真实回合方
        applyTurnHighlight(TURN_PLAYER_NONE);
        updateLpBar(DEFAULT_MAX_LP, DEFAULT_MAX_LP, ivPlayerLpBar, ivPlayerLpBarLayer, Gravity.START);
        updateLpBar(DEFAULT_MAX_LP, DEFAULT_MAX_LP, ivOpponentLpBar, ivOpponentLpBarLayer, Gravity.END);
    }

    public void show() {
        if (layoutTopInfo != null) layoutTopInfo.setVisibility(View.VISIBLE);
    }

    /**
     * layout_game_right 显示时第一时间的初始化（猜拳前可见的初始状态）：
     * - 头像：从 TextureLoader 加载 me.jpg / opponent.jpg（此时 init() 已完成）
     * - 玩家名称：优先通讯下发的 playerInfos（STOC_PLAYER_ENTER），缺省回退默认名
     * - 房间血量设定：以房间初始 LP（STOC_JOIN_GAME）渲染双方满血条与数字
     */
    public void prepareForDisplay() {
        show();
        setupAvatarImages();
        setupCardBackImages();
        reset();
        GameEngine engine = activity.getEngine();
        int startLp = engine != null ? engine.getGameStartLp() : 0;
        if (startLp <= 0) startLp = DEFAULT_MAX_LP;
        String myName = Constants.PlayerName;
        String oppName = "Opponent";
        if (engine != null) {
            // 统一取视角绑定显示名（对战方 STOC_DUEL_START bindViewNames、回放/残局由各自 runner
            // 按视角写入，观战同样可得，修复观战进入时无玩家名称）；
            // tag 模式当前行动者为队友时自动切队友名（对齐 drawing.cpp L1036-1049）
            String en = engine.displayName(0);
            if (en != null && !en.isEmpty()) myName = en;
            en = engine.displayName(1);
            if (en != null && !en.isEmpty()) oppName = en;
        }
        setPlayerDisplay(0, myName, String.valueOf(startLp));
        setPlayerDisplay(1, oppName, String.valueOf(startLp));
        updateLpBar(startLp, startLp, ivPlayerLpBar, ivPlayerLpBarLayer, Gravity.START);
        updateLpBar(startLp, startLp, ivOpponentLpBar, ivOpponentLpBarLayer, Gravity.END);
        // 进决斗 UI 即按当前账本点亮持续适用中效果徽标（旋转/回前台后不等到下一次发动才亮）
        refreshApplyingEffects();
    }

    public void hide() {
        stopTimer();
        stopUndoPulse();
        resetApplyingHints();
        // 离场/退出决斗 UI：重连指示一并收回，不得残留到下一局
        clearLinkStates();
        if (layoutTopInfo != null) layoutTopInfo.setVisibility(View.GONE);
    }

    // === 断线重连指示（用户规格：该侧头像上转圈 + 半透黑底）===
    /** 我方/对方头像框上的重连叠层（懒建，不进 XML：横竖屏两套布局同一 id，代码建一次两处生效） */
    private View linkMaskSelf;
    private View linkMaskPeer;

    /**
     * 某侧席位的链路状态（side：0=我方含 tag 队友、1=对方）：重连期间在该侧头像框上叠
     * 半透黑底 + 转圈，接回/放弃即解除。
     * <p>图层：叠层是头像框（普通 View）的子视图，与头像同在 HUD 带内——GameFieldView 虽为
     * setZOrderOnTop(true)，但相机已按 topInset 让场地内容避开这条带，此处 GL 像素全透明，
     * 普通 View 照旧可见（头像/昵称/血条同为本带内容），无需另起 PopupWindow。
     */
    public void setLinkState(int side, boolean lost) {
        View box = side == 0 ? layoutPlayerAvatarBox : layoutOpponentAvatarBox;
        if (box == null) return;
        View mask = ensureLinkMask(box, side);
        if (mask == null) return;
        mask.setVisibility(lost ? View.VISIBLE : View.GONE);
    }

    /**
     * 懒建并挂载某一侧的重连叠层。头像框本身就是 FrameLayout（头像 + 头像框 + 持续适用徽标），
     * 叠层加在最后即绘制在它们之上；旋转重建后 box 是新实例，按 parent 归属判定重建。
     */
    private View ensureLinkMask(View box, int side) {
        View existing = side == 0 ? linkMaskSelf : linkMaskPeer;
        if (existing != null && existing.getParent() == box) return existing;
        if (existing != null && existing.getParent() instanceof ViewGroup) {
            ((ViewGroup) existing.getParent()).removeView(existing);
        }
        FrameLayout mask = new FrameLayout(activity);
        mask.setBackgroundColor(0x99000000);        // 半透黑底（用户规格）
        ProgressBar ring = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleSmall);
        ring.setIndeterminate(true);
        mask.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        mask.setVisibility(View.GONE);
        // 头像框字段按 View 声明（与其他 top_info 视图一致），这里回到 ViewGroup 加子视图
        if (box instanceof ViewGroup) {
            ((ViewGroup) box).addView(mask, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (side == 0) linkMaskSelf = mask;
        else linkMaskPeer = mask;
        return mask;
    }

    /** 解除两侧重连指示（新一局准备/离场）：头像不留残影。 */
    public void clearLinkStates() {
        if (linkMaskSelf != null) linkMaskSelf.setVisibility(View.GONE);
        if (linkMaskPeer != null) linkMaskPeer.setVisibility(View.GONE);
    }

    /** 我方 LP 血条实测宽度（聊天消息最大宽度基准，对齐 drawing.cpp 玩家聊天 maxwidth） */
    public int getPlayerLpBarWidth() {
        return ivPlayerLpBar != null ? ivPlayerLpBar.getWidth() : 0;
    }

    /** 对方 LP 血条实测宽度（聊天消息最大宽度基准） */
    public int getOpponentLpBarWidth() {
        return ivOpponentLpBar != null ? ivOpponentLpBar.getWidth() : 0;
    }

    /**
     * 我方 LP 血条在窗口中的顶边坐标与高度（系统/观战弹幕带带顶锚点：带挂在血条底边，
     * 由 SpecEffectOverlay 的 PopupWindow 承载、在 GL 曲面之上，GameFieldView 为
     * setZOrderOnTop(true) 的 GLSurfaceView，普通 View 会被场地纹理遮挡）。
     * 以委托方式暴露，避免 GameFieldController 直接访问私有视图字段。
     * @return int[]{血条顶边窗口 Y 坐标, 血条高度(px)}；血条尚未布局完成时返回 null
     */
    public int[] getLpBarPositionAndHeight() {
        if (ivPlayerLpBar == null || ivPlayerLpBar.getHeight() <= 0) return null;
        int[] loc = new int[2];
        ivPlayerLpBar.getLocationInWindow(loc);
        return new int[]{loc[1], ivPlayerLpBar.getHeight()};
    }

    /**
     * 指定侧 LP 血条的窗口坐标矩形：int[]{left, top, width, height}，未布局时返回 null。
     * 玩家聊天行容器（SpecEffectOverlay.obtainChatRowLayer）以（left, 血条底边, 血条宽）
     * 定位到该侧血条正下方：我方（含 tag 队友）消息列在我方血条下、对方消息列在对方血条下，
     * 从上到下追加显示（对齐 gframe 分侧聊天，非横向弹幕滚动）。
     */
    public int[] getLpBarRectInWindow(int player) {
        ImageView bar = player == 0 ? ivPlayerLpBar : ivOpponentLpBar;
        if (bar == null || bar.getWidth() <= 0 || bar.getHeight() <= 0) return null;
        int[] loc = new int[2];
        bar.getLocationInWindow(loc);
        return new int[]{loc[0], loc[1], bar.getWidth(), bar.getHeight()};
    }

    // === 玩家名称 / LP（drawing.cpp L1027-1050） ===

    /**
     * 两侧最近一次写入的原始昵称（下标 0=我方、1=对方）：席位名框里存的是按设置遮蔽后的
     * 展示文本，开关切换时需拿原名重算，否则关掉开关后名字停在 ******** 上不恢复。
     */
    private final String[] seatRawNames = new String[2];

    /** 对齐 gframe chkHidePlayerName：勾选隐藏昵称时决斗内名字以 ******** 显示 */
    private static String nickDisplayName(String name) {
        return AppsSettings.get().getIntSettings("chkHideNickName", 0) == 1 ? "********" : name;
    }

    /** 隐藏玩家昵称开关切换后即时重渲染两侧昵称（由 {@code GameSettingsApplier.apply} 调用） */
    public void refreshPlayerNames() {
        if (tvPlayerName != null && seatRawNames[0] != null) {
            tvPlayerName.setText(nickDisplayName(seatRawNames[0]));
        }
        if (tvOpponentName != null && seatRawNames[1] != null) {
            tvOpponentName.setText(nickDisplayName(seatRawNames[1]));
        }
    }

    public void setPlayerDisplay(int player, String name, String lpText) {
        int slot = player == 0 ? 0 : 1;
        seatRawNames[slot] = name;
        String displayName = nickDisplayName(name);
        if (player == 0) {
            if (tvPlayerName != null) tvPlayerName.setText(displayName);
        } else {
            if (tvOpponentName != null) tvOpponentName.setText(displayName);
        }
        // LP 数字显示（兼容录像模式传入的 "LP: 8000" 前缀格式）
        if (lpText != null) {
            String num = lpText.startsWith("LP: ") ? lpText.substring(4) : lpText;
            setLpNumberText(player, num);
        }
    }

    // === 回合计数与当前回合方高亮（drawing.cpp L996-1003、L1052-1057） ===

    public void setTurnText(String text) {
        if (tvTurnCounter != null) tvTurnCounter.setText(text);
    }

    // === 局域网撤回提示（回合数下方 ic_undo：闪动发光 = 当前有可整段回退的动作） ===

    /**
     * 按服务端下发的可撤回状态切换撤回图标（STOC_UNDO_STATE）：
     * <p>available=true：点亮回合数下方的 ic_undo 并循环播放「变亮放大 → 变暗缩小」的呼吸动画，
     * {@code @drawable/undo_glow} 的光晕底随之明暗，表示本方上一个行动宣言（召唤 / 反转召唤 /
     * 特殊召唤 / 盖卡 / 发动效果 / 攻击宣言 / 切换阶段）已全部处理完毕、可整段撤回重做；
     * <p>available=false：停止动画并隐藏（不可撤回时不留可点击的空图标）。
     * <p>已处于闪动状态时重复调用不重启动画，避免每步应答都让呼吸相位归零。
     */
    public void setUndoPrompt(boolean available) {
        if (ivUndo == null) return;
        if (!available) {
            stopUndoPulse();
            return;
        }
        if (undoPulse != null && undoPulse.isRunning()) return;
        ivUndo.setVisibility(View.VISIBLE);
        undoPulse = ValueAnimator.ofFloat(0f, 1f);
        undoPulse.setDuration(UNDO_PULSE_HALF_MS);
        undoPulse.setRepeatCount(ValueAnimator.INFINITE);
        undoPulse.setRepeatMode(ValueAnimator.REVERSE);
        undoPulse.setInterpolator(new AccelerateDecelerateInterpolator());
        undoPulse.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                float p = (float) a.getAnimatedValue();
                ivUndo.setAlpha(0.35f + 0.65f * p);
                float s = 0.9f + 0.2f * p;
                ivUndo.setScaleX(s);
                ivUndo.setScaleY(s);
            }
        });
        undoPulse.start();
    }

    /**
     * 更新回合数并切换回合方视觉高亮（LPBarFrame 彩色/灰色 + 玩家名字文字色）
     * @param turn     当前回合数
     * @param isMyTurn 本地视角：是否为我方回合
     */
    public void updateTurn(int turn, boolean isMyTurn) {
        // 与 syncTurnCounter 共用同一个 0 态口径：MSG_RELOAD_FIELD 不带回合数，非撤回触发的 reload
        // 会把 turnCount 留在 0（只有撤回重同步分支才回填），此时写“0”会顶出一个「第0回合」，
        // 与新一局开局的同 0 态一样落回默认值
        setTurnText(turn > 0 ? String.valueOf(turn) : DEFAULT_TURN_TEXT);
        applyTurnHighlight(isMyTurn ? TURN_PLAYER_ME : TURN_PLAYER_OPP);
    }

    /**
     * 回合数随场面变更直接重取（观战防漏刷）：原先只有 MSG_NEW_TURN / MSG_NEW_PHASE 两条回调会写
     * {@code tv_turn_counter}，观战端整条消息链被动画闸门一段段持住时，这两条链路只要有一次没走到
     * UI，数字就会长时间停在上一处写下的值上（用户反馈的「好几个回合都是第一回合」）。
     * 本方法在任何一次场面变更后按 {@code field.turnCount} 重取一次，使显示恒与屏幕上真正呈现的局面同源；
     * 文本未变时不写，避免每帧重绘。
     * <p>turnCount 为 0（新一局 field.clear() 之后、首个 MSG_NEW_TURN 之前：猜拳、开牌、建堆叠）
     * 时显式落回 {@link #DEFAULT_TURN_TEXT}：不能“不写”——match 局间不会重走 prepareForDisplay/reset，
     * 否则顶部会一直挂着上一局的回合数（如第 1 局打到 12 回合，第 2 局开局到首个 NEW_TURN 之间
     * 就显示 12）；也不写“0”，避免「第0回合」。回合方高亮仍由 {@link #updateTurn} 负责。</p>
     */
    public void syncTurnCounter(GameField field) {
        if (tvTurnCounter == null || field == null) {
            return;
        }
        final String text = field.turnCount > 0 ? String.valueOf(field.turnCount) : DEFAULT_TURN_TEXT;
        if (!text.contentEquals(tvTurnCounter.getText())) {
            tvTurnCounter.setText(text);
        }
    }

    // === LP 血条与 LPBarFrame（drawing.cpp L936-973、L996-1003） ===

    /**
     * 根据场上数据刷新双方血条与 LP 数字（数据源为显示值 dInfo.lp，TAG 战上限减半）：
     * 无动画进行中 → 显示值直接对齐通讯真实 LP（players[].lp）后一次性刷新；
     * 有动画进行中 → 启动 16ms 心跳驱动 GameField.updateLpAnimation()，
     * 血条长度与数字随 dInfo.lp 每帧过渡（对齐 drawing.cpp L975-981 strLP 推进）
     */
    public void updateLpBars(GameField field) {
        if (field == null) return;
        mainHandler.removeCallbacks(lpBarTicker);
        pendingLpField = null;
        if (!field.isLpAnimating()) {
            field.dInfo.lp[0] = field.players[0].lp;
            field.dInfo.lp[1] = field.players[1].lp;
            refreshLpDisplay(field);
        } else {
            refreshLpDisplay(field);
            pendingLpField = field;
            mainHandler.postDelayed(lpBarTicker, LP_ANIM_TICK_MS);
        }
    }

    // === 手卡数/总卡数（drawing.cpp L1014-1025，颜色规则见 GameField.refreshCardCountDisplay） ===

    public void updateCardCountDisplay(GameField field) {
        if (field == null) return;
        field.refreshCardCountDisplay();
        if (tvPlayerCardCount != null) {
            tvPlayerCardCount.setText(String.valueOf(field.dInfo.cardCount[0]));
            tvPlayerCardCount.setTextColor(field.dInfo.cardCountColor[0]);
        }
        if (tvOpponentCardCount != null) {
            tvOpponentCardCount.setText(String.valueOf(field.dInfo.cardCount[1]));
            tvOpponentCardCount.setTextColor(field.dInfo.cardCountColor[1]);
        }
    }

    // === 决斗倒计时（drawing.cpp L1005-1012，颜色分档同 RefreshTimeDisplay） ===

    public void onTimeLimitUpdate(int player, int leftTime, int engineTimeLimit) {
        if (duelTimeLimit <= 0) {
            duelTimeLimit = Math.max(engineTimeLimit, leftTime);
        }
        duelTimePlayer = player;
        duelTimeLeft[player] = leftTime;
        mainHandler.removeCallbacks(duelTimeTicker);
        mainHandler.postDelayed(duelTimeTicker, 1000);
        updateTimeDisplay();
    }

    public void stopTimer() {
        mainHandler.removeCallbacks(duelTimeTicker);
        mainHandler.removeCallbacks(lpBarTicker);
        pendingLpField = null;
        duelTimePlayer = -1;
        // LP 动画心跳停止后不再有 refreshLpDisplay 驱动，显式隐藏浮字并关闭浮字层 PopupWindow，
        // 避免残留与窗口泄漏（reset/hide/onDestroy 均经此）
        if (tvPlayerLpFloat != null) tvPlayerLpFloat.setVisibility(View.GONE);
        if (tvOpponentLpFloat != null) tvOpponentLpFloat.setVisibility(View.GONE);
        dismissFloatWindow();
        // 同属 PopupWindow 层的持续适用效果列表一并收起，徽标呼吸动画停掉
        resetApplyingHints();
    }
}
