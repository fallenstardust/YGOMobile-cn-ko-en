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
import android.util.TypedValue;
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
import ocgcore.DataManager;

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
        // 双方血条点击 → 玩家信息气泡（initViews 可随旋转重入，每次重绑）
        setupLpBarTips();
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

    // === 血条点击的玩家信息气泡（用户新规格，对齐 event_handler.cpp L1750-1781 悬停玩家区的 stTip） ===

    /** 气泡自收时长（毫秒）：触屏没有「鼠标移开」这一事件，改为一段时间自收 */
    private static final long LP_TIP_AUTO_DISMISS_MS = 6000L;
    /** 在屏的玩家信息气泡（非模态、不拦截触控，一段时间自收） */
    private PopupWindow lpTipWindow;
    /** 气泡正文（供回合轮转/提示增减后就地刷新文本，不重开窗口不打断阅读） */
    private TextView lpTipView;
    /** 本气泡锚定的一侧（0=我方 1=对方，-1=无）：再点同一条即收起，换点另一条即替换 */
    private int lpTipSide = -1;
    private final Runnable lpTipAutoHide = this::hideLpTip;

    /**
     * 挂双方血条的点击：点我方/对方血条 → 在该条旁贴一条信息气泡，列出该队昵称、
     * tag 模式的队友昵称与「先攻/后攻」（与 gframe 把鼠标移到玩家区看 stTip 同一用途）。
     * 绑在血条框容器上：其中的卡图/数字本身不可点，触点会自然上交给父级，不影响原先
     * 任何一处血条刷新逻辑。
     */
    private void setupLpBarTips() {
        if (layoutPlayerBarBox != null) {
            layoutPlayerBarBox.setClickable(true);
            layoutPlayerBarBox.setOnClickListener(v -> onLpBarClick(0));
        }
        if (layoutOpponentBarBox != null) {
            layoutOpponentBarBox.setClickable(true);
            layoutOpponentBarBox.setOnClickListener(v -> onLpBarClick(1));
        }
    }

    /** 点血条：同一条再点即收起（玩家看完不需要手动关），否则按该侧现算文本并弹气泡 */
    private void onLpBarClick(int side) {
        if (lpTipSide == side) {
            hideLpTip();
            return;
        }
        int[] rect = getLpBarRectInWindow(side);
        String text = buildPlayerTip(side);
        if (rect == null || text == null || text.isEmpty()) {
            hideLpTip();
            return;
        }
        showLpTip(rect, text, side);
    }

    /**
     * 组装一侧的信息气泡文本（对齐 event_handler.cpp 悬停玩家区那一段）：首位就是此刻血条上显示的
     * 那个人并在后面标「行动中」，tag 模式另一位队友排在下一行（用户新规格：随行动者自动切换置顶，
     * 与 gframe 按 {@code dInfo.tag_player} 把名字换成 hostname_tag/clientname_tag 同一真值）；
     * 再逐个列玩家级持续提示，末行给「先攻/后攻」（系统串 100/101）。
     * <p>与 C++ 的唯一差别：C++ 只在第 1 回合显示先后攻，本端常驻——点血条就是来查这件事，
     * 第 2 回合后按原样什么都不说。昵称一律经 {@link #nickDisplayName} 走「隐藏昵称」开关。
     */
    private String buildPlayerTip(int side) {
        GameEngine engine = activity.getEngine();
        if (engine == null || side < 0 || side >= engine.playerInfos.length) return null;
        GameEngine.PlayerInfo info = engine.playerInfos[side];
        boolean tag = engine.field != null && engine.field.isTag;
        boolean mateActing = tag && side < engine.tagPlayer.length && engine.tagPlayer[side];
        String acting = activity.getString(R.string.lp_tip_acting);
        // 置顶的那位直接取 displayName(side)：它就是血条上此刻显示的名字（tag 下队友在打时返回
        // nameTag），两边永远同步；取不到再回退主位名/默认名
        String top = engine.displayName(side);
        if (top == null || top.isEmpty()) {
            top = info.name != null && !info.name.isEmpty() ? info.name
                    : (side == 0 ? Constants.PlayerName : "Opponent");
        }
        StringBuilder sb = new StringBuilder();
        sb.append(nickDisplayName(top));
        // tag 模式首位就是在场行动的那位（非 tag 只有一个人在打，不必标）
        if (tag) sb.append(' ').append(acting);
        // 另一位：队友在打时是主位名，否则就是队友名。主位名缺失（solo 等未绑座位名的会话）
        // 或两人重名时不重复成行
        String other = mateActing ? info.name : info.nameTag;
        if (tag && other != null && !other.isEmpty() && !other.equals(top)) {
            sb.append("\n*").append(activity.getString(R.string.lp_tip_teammate, nickDisplayName(other)));
        }
        // 玩家级持续提示（对齐 C++ 同一段：先逐个列 player_desc_hints 的 desc 原文，再补先后攻）：
        // 这类提示挂在玩家身上而不是某张卡上（如「珍珠的加护」那类给玩家加持续状态的效果），
        // 引擎由 MSG_PLAYER_HINT 下发，本端现已按 desc id 计数记进 GameField.playerDescHints
        GameField field = engine.field;
        if (field != null) {
            for (Integer hintId : field.playerHintIds(side)) {
                String desc = descText(hintId == null ? 0 : hintId);
                if (desc.isEmpty()) continue;
                sb.append("\n*").append(desc);
            }
        }
        // 先攻判据取 isDuelFirst（= 本视角下方那侧是否先攻，MSG_START 的 playerType 已含服务端
        // TPResult 的换边结果，观战切视角后随视角翻转，两侧标签不会说反）
        boolean firstForSide = side == 0 ? engine.isDuelFirst() : !engine.isDuelFirst();
        sb.append("\n*").append(systemString(firstForSide ? 100 : 101,
                firstForSide ? "先攻" : "后攻"));
        return sb.toString();
    }

    /** 取 gframe 系统串（卡表/strings.conf 未就绪时回退传入的中文兜底） */
    private static String systemString(int index, String def) {
        try {
            return DataManager.get().getStringManager().getSystemString(index, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 取 desc 文本（cdb texts.str，玩家级提示的 value 就是它）；取不到返回空串 */
    private static String descText(int id) {
        try {
            String s = DataManager.get().getDesc(id, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 弹气泡：挂在 decor 的全窗层上（与场上卡片气泡同一套做法），X 对齐血条左缘，
     * Y 按「往场地那侧放」——我方血条在屏幕下半、气泡贴其上方，对方血条在顶部、贴其下方；
     * 超出屏幕时翻到另一侧再夹边，绝不跑出可视区。
     */
    private void showLpTip(int[] rect, String text, int side) {
        hideLpTip();
        android.view.Window window = activity.getWindow();
        View decor = window != null ? window.getDecorView() : null;
        if (decor == null || decor.getWindowToken() == null) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int margin = (int) (4 * density + 0.5f);
        int gap = (int) (6 * density + 0.5f);
        TextView tv = new TextView(activity);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        tv.setBackgroundResource(R.drawable.card_status_tip_bg);
        int pad = (int) (6 * density + 0.5f);
        tv.setPadding(pad, pad, pad, pad);
        int maxW = Math.max(pad * 4, decor.getWidth() - 2 * margin);
        tv.setMaxWidth(maxW);
        tv.setText(text);
        tv.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int tw = tv.getMeasuredWidth();
        int th = tv.getMeasuredHeight();
        int x = rect[0];
        int y = side == 0 ? rect[1] - th - gap : rect[1] + rect[3] + gap;
        if (y < margin) y = rect[1] + rect[3] + gap;      // 我方条上方放不下→改贴条下方
        int maxX = Math.max(margin, decor.getWidth() - tw - margin);
        if (x > maxX) x = maxX;
        if (x < margin) x = margin;
        int maxY = Math.max(margin, decor.getHeight() - th - margin);
        if (y > maxY) y = maxY;
        PopupWindow w = new PopupWindow(tv, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, false);
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        // 纯展示层（与场上卡片气泡同一口径）：不抢焦点也不拦截触控，事件穿透到下层决斗场——
        // 做成 outsideTouchable 会吞掉点外面的那一下，连带把「点卡片以外取消选中」的观察逻辑一并挡掉；
        // 收口靠 6s 自收与再点同一条血条
        w.setFocusable(false);
        w.setOutsideTouchable(false);
        w.setTouchable(false);
        try {
            w.showAtLocation(decor, Gravity.TOP | Gravity.START, x, y);
        } catch (Exception ignored) {
            // 窗口 token 失效（Activity 正在销毁/旋转重建）：本次放弃，下一次点血条再试
            return;
        }
        lpTipWindow = w;
        lpTipView = tv;
        lpTipSide = side;
        mainHandler.removeCallbacks(lpTipAutoHide);
        mainHandler.postDelayed(lpTipAutoHide, LP_TIP_AUTO_DISMISS_MS);
    }

    /**
     * 在屏气泡的文本同步刷新（由 {@link #updateTurn} 在回合轮转时调用）：tag 模式轮到队友行动时
     * 血条上显示的名字会换人，气泡得跟着把那位置顶并标「行动中」，否则会出现「血条是 A、气泡置顶还是 B」
     * 的错位。文本未变不写，避免每次阶段切换都重下布局。
     */
    private void refreshLpTip() {
        int side = lpTipSide;
        TextView tv = lpTipView;
        if (side < 0 || tv == null || lpTipWindow == null || !lpTipWindow.isShowing()) return;
        String text = buildPlayerTip(side);
        if (text != null && !text.isEmpty() && !text.contentEquals(tv.getText())) {
            tv.setText(text);
        }
    }

    /** 收掉血条气泡并撤下自收定时器（hide/reset/换侧/再点同一条均经此） */
    private void hideLpTip() {
        mainHandler.removeCallbacks(lpTipAutoHide);
        lpTipSide = -1;
        lpTipView = null;
        PopupWindow w = lpTipWindow;
        lpTipWindow = null;
        if (w == null) return;
        try {
            if (w.isShowing()) w.dismiss();
        } catch (Exception ignored) {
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
        // tag 模式的行动位就在本消息里翻转（MSG_NEW_TURN），在屏的血条气泡同步换人
        refreshLpTip();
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
        // 血条信息气泡与 LP 气泡同属顶部区的 PopupWindow 层：计时/血条收口时一并收起，不留残影
        hideLpTip();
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
