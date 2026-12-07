package cn.garymb.ygomobile.game.chat;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameTopInfoManager;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.EditorInfo;

import android.view.View;
import android.widget.EditText;


import androidx.annotation.Nullable;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGOUtil;


/**
 * 聊天输入框 UI 管理类
 * 负责管理聊天输入框的初始化、显示/隐藏、焦点控制和发送消息等功能
 */
public class ChatInputUI {
    private final Context context;
    private final GameEngine engine;
    
    private EditText etChatInput;
    /** 停用聊天后的检索态：输入框就地转为卡片关键词检索（背景下横线与文字阴影、发送走检索） */
    private boolean searchMode;
    /** 聊天态 XML 文字色快照：检索态按所在背景明暗改色后，切回聊天态据此还原 */
    private ColorStateList defaultTextColor;
    /** 对比取样等待几何就绪的延后帧数 */
    private int contrastRetry;
    /** 取样延后上限：超过则维持 XML 观感（浅蓝下划线 + 白字），不再逐帧重试 */
    private static final int CONTRAST_RETRY_MAX = 10;
    /** 浅/深背景判定阈值（Rec.601 加权亮度 ×1000）：不低于它取黑色下划线与黑色文字 */
    private static final int LIGHT_BACKDROP_LUMINANCE = 140 * 1000;
    /** 当前 HUD 等比缩放系数（与 gameTopInfo 同源，见 GameTopInfoManager.applyTopInfoSize） */
    private float hudScaleFactor = 1f;

    /**
     * 聊天输入框输入法显隐监听：输入法把输入框抬高时通知外部让位，收起时恢复。
     * 大厅（PlayerWaitingDialog）与决斗（是/否询问、宣言、猜拳、位置选择等各 dialog）
     * 都需要——覆盖式的 PopupWindow 与抬高后的输入框/键盘会互相遮挡，Android 12+ 的
     * FLAG_ALT_FOCUSABLE_IM 分层在实机无效，故一律由本监听驱动
     * {@link cn.garymb.ygomobile.utils.ImePopupAdjuster} 把在显弹窗抬到输入框上方。
     */
    public interface ImeVisibilityListener {
        void onImeShown();

        void onImeHidden();
    }

    @Nullable
    private ImeVisibilityListener imeVisibilityListener;
    /** 是否处于大厅等待聊天模式：仅用于输入框点击/焦点行为的大厅特例，不再门控输入法看门狗 */
    private boolean lobbyChatActive = false;
    /** 上一次判定的输入法可见态，去抖避免逐帧回调重复触发 */
    private boolean lastImeVisible = false;
    @Nullable
    private android.view.ViewTreeObserver.OnGlobalLayoutListener imeLayoutListener;
    
    /**
     * 监听器接口：用于处理发送消息事件
     */
    public interface OnChatMessageListener {
        void onSendChatMessage(String message);
    }

    /**
     * 关键词检索监听：停用聊天后输入框就地转为卡片检索框，输入法点发送时把查询词交由外部
     * 按卡组编辑同源的规则检索，并用关键词卡片列表弹窗显示命中卡
     */
    public interface OnKeywordSearchListener {
        void onKeywordSearch(String keywords);
    }
    
    @Nullable
    private OnChatMessageListener chatMessageListener;
    @Nullable
    private OnKeywordSearchListener keywordSearchListener;
    
    public ChatInputUI(Context context, GameEngine engine) {
        this.context = context;
        this.engine = engine;
    }
    
    /**
     * 绑定聊天输入框视图
     * @param chatInput 聊天输入框 EditText 实例
     */
    public void bindChatInput(EditText chatInput) {
        this.etChatInput = chatInput;
        if (etChatInput != null) {
            // 聊天态文字色快照：检索态按背景明暗改色后据此还原 XML 观感，须在首次贴样式前取
            defaultTextColor = etChatInput.getTextColors();
        }
        setupChatInput();
        applySearchStyle();
        applyChatInputScale(hudScaleFactor);
        // 输入法看门狗常驻：大厅与决斗期间抬键盘都要联动在显弹窗（登记由各 dialog 完成）。
        // 旋转重建后 etChatInput 换新实例，重挂到新视图根并把去抖状态复位，
        // 使「旋转时键盘尚未收起」的场景在下一次布局回调重新判定并驱动弹窗回中央
        lastImeVisible = false;
        attachImeWatcher();
    }

    /**
     * 接入 gameTopInfo 的 HUD 缩放体系：输入框字号与左右边距跟血条面板按同一系数
     * 随 layout_game_right 实测尺寸等比缩放（修复平板高分辨率下固定 dp 显得极细、难点）；
     * 高度不随系数走（见 {@link #applyChatInputScale}）
     */
    public void bindHudScale(GameTopInfoManager topInfoManager) {
        if (topInfoManager == null) return;
        hudScaleFactor = topInfoManager.getHudScaleFactor();
        applyChatInputScale(hudScaleFactor);
        topInfoManager.addHudScaleObserver(f -> {
            hudScaleFactor = f;
            applyChatInputScale(f);
        });
    }

    /** 按 HUD 系数只缩放输入框字号与左右内边距：基准与 XML 一致（字号 9sp、左右边距 6dp），
     *  手机上系数≈1 保持原样，上限 3 倍防平板过度放大，下限强为 1（不随全面屏的 HUD 内缩变小）。
     *  高度一律不在此写：横竖屏底部行都按 XML 固定 30dp（与同行 6 按钮同基准），本方法若按系数
     *  重写高度就会把固定高乘到最大 90dp，重新造出「输入框异常大」；且系数>1 时输入框会比按钮高
     *  且不贴底。若让它跟着 relief 缩字则白变小而回收不了纵向净空（下锚线不变），故内缩只作用于
     *  血条面板与提示行边距；竖屏不参与缩放（系数强为 1） */
    private void applyChatInputScale(float f) {
        if (etChatInput == null) return;
        float scale = isPortrait() ? 1f : Math.max(1f, Math.min(3f, f));
        etChatInput.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f * scale);
        float density = context.getResources().getDisplayMetrics().density;
        int pad = Math.round(6f * scale * density);
        etChatInput.setPadding(pad, 0, pad, 0);
    }

    /** 当前是否竖屏（竖屏底部行为「6 按钮 + 输入框」同一行，高度以按钮为基准不随屏缩放） */
    private boolean isPortrait() {
        return context.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;
    }
    
    /**
     * 设置聊天消息发送监听器
     */
    public void setOnChatMessageListener(@Nullable OnChatMessageListener listener) {
        this.chatMessageListener = listener;
    }

    /**
     * 设置关键词检索监听器（停用聊天后的检索态发送入口）
     */
    public void setOnKeywordSearchListener(@Nullable OnKeywordSearchListener listener) {
        this.keywordSearchListener = listener;
    }

    /**
     * 注册输入法显隐监听（由 YGOProActivity 接线到 {@link cn.garymb.ygomobile.utils.ImePopupAdjuster}）。
     */
    public void setImeVisibilityListener(@Nullable ImeVisibilityListener listener) {
        this.imeVisibilityListener = listener;
    }
    
    /**
     * 初始化聊天输入框的编辑器操作监听器
     */
    private void setupChatInput() {
        if (etChatInput == null) return;
        
        etChatInput.setOnEditorActionListener((v, actionId, event) -> {
            // 聊天态动作键为「发送」、检索态为「搜索」（见 applySearchStyle），两者同走发送入口；
            // 实体回车与完成(DONE)键一并保留原有响应路径
            boolean isSend = actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN);
            
            if (isSend) {
                sendChatMessage();
                v.clearFocus();
                
                v.postDelayed(() -> {
                    InputMethodManager imm = (InputMethodManager) 
                            context.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
                    }
                }, 100);
                
                return true;
            }
            return false;
        });

        // 点击/按下输入框显式唤起输入法（大厅与决斗常驻，用户规格：决斗中显示 dialog 时也要能
        // 抬键盘）：覆盖式 PopupWindow（决斗中的是/否询问、宣言、选卡等各 dialog 与大厅
        // LanModeDialog）盖住输入框时，触摸由弹窗包装层转发进 Activity 视图树，不走 ViewRootImpl
        // 的原生触摸链路，「点到文本框自动弹键盘」的系统行为不会被触发，默认点击链路无法唤起
        // 输入法；故在回调中 post 延迟显式请求焦点并 showSoftInput，确保窗口焦点转移到 Activity
        // 并触发 IME。requestFocus 的返回值不参与判断：本就在同一时刻由用户点击发起，
        // 焦点已存在时返回 false，仍须照常唤起键盘（否则要点两次才出键盘）。
        etChatInput.setOnClickListener(v -> v.post(() -> showKeyboard(v)));
        // 按下也请求一次（与点击回调双保险）：对话框内容压住输入框上沿时，转发进来的 DOWN/UP
        // 未必配成一次 click（抬手时本层可能被置顶、手势被拆断），只挂点击监听会表现为
        // 「点了没键盘」；返回 false 不消费事件，点击、光标与焦点链路一律照旧。
        etChatInput.setOnTouchListener((v, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                v.post(() -> showKeyboard(v));
            }
            return false;
        });
    }

    /**
     * 显式唤起输入法：先按隐式请求（用户主动操作的常规语义），未获准则以强制标志重试一次——
     * 触摸经弹窗层转发时系统不一定把它认作「用户显式请求」，隐式请求会被拒（表现为键盘不弹、
     * 弹窗也不抬升）。重复调用无害：键盘已在显示时 showSoftInput 为空操作，不会被收起。
     */
    private void showKeyboard(View v) {
        if (v == null) return;
        InputMethodManager imm = (InputMethodManager)
                context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        try {
            v.requestFocus();
            if (!imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)) {
                imm.showSoftInput(v, InputMethodManager.SHOW_FORCED);
            }
        } catch (Exception e) {
            android.util.Log.e("ChatInputUI", "Chat input show IME error: " + e.getMessage(), e);
        }
    }

    /**
     * 按下点不在聊天输入框范围内时取消其焦点（用户规格：点输入框以外的任意区域即失焦、
     * 停止光标闪动）：输入框持有焦点时先 clearFocus，再在输入法仍显示时一并收起。
     * <p>
     * 需要主动失焦的原因：Android 只在被点视图自身可获焦时才转移焦点，决斗场 GL 视图、
     * 聊天列表、卡片详情等不可获焦的区域被点击后输入框一直保有焦点，形成「输入法已隐藏
     * 但焦点仍在输入框」的错位，实机上表现为再次点击输入框唤不起输入法。
     * <p>
     * 触摸经弹窗包装层（{@code DragFrameLayout}）转发时不走 Activity.dispatchTouchEvent，
     * 故两个派发点都调用本方法：Activity 派发点（未被弹窗接管的普通触摸）与弹窗层的按下
     * 归属判定处（触点不在本层聊天输入框上时）。
     */
    public static void clearFocusIfTouchedOutside(Activity act, float screenX, float screenY) {
        if (act == null) return;
        // 按下点不在决斗行输入框上时取消焦点并收起输入法
        clearFocusIfOutside(act, act.findViewById(R.id.et_chat_input), screenX, screenY);
    }

    private static void clearFocusIfOutside(Activity act, View chat, float screenX, float screenY) {
        if (chat == null || !chat.hasFocus()) return;
        if (!chat.isShown()) {
            // 行已隐藏（退出大厅/进决斗）：焦点与键盘一并收尾
            chat.clearFocus();
            return;
        }
        int[] loc = new int[2];
        chat.getLocationOnScreen(loc);
        if (screenX >= loc[0] && screenX < loc[0] + chat.getWidth()
                && screenY >= loc[1] && screenY < loc[1] + chat.getHeight()) {
            return; // 触点就在输入框上：保持焦点，交由点击链路唤起输入法
        }
        chat.clearFocus();
        InputMethodManager imm = (InputMethodManager)
                act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && chat.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(chat.getWindowToken(), 0);
        }
    }

    /**
     * 强制取消聊天输入框焦点并收起输入法（不看触点是否落在输入框矩形内）：
     * 供弹窗包装层在「触点同时落在弹窗内容与聊天输入框矩形重叠区」时使用——重叠区的
     * 按下归弹窗元素（见 {@code DragFrameLayoutImpl#resolveGestureTarget}），而按用户
     * 规格点弹窗元素等同点输入框之外，仍须让输入框失焦、停止光标并收起输入法，否则
     * 残留焦点会让下一次点输入框之外的区域出现“键盘莫名弹起”的错位。
     */
    public static void clearChatInputFocus(Activity act) {
        if (act == null) return;
        // 弹窗元素：决斗行输入框失焦收键盘（大厅聊天行在等待弹窗自己的窗口里，
        // 点面板空白处由弹窗自身收键盘，见 PlayerWaitingDialogMid#attachPwChatRow）
        clearFocusAndHideIme(act, act.findViewById(R.id.et_chat_input));
    }

    private static void clearFocusAndHideIme(Activity act, View chat) {
        if (chat == null || !chat.hasFocus()) return;
        chat.clearFocus();
        InputMethodManager imm = (InputMethodManager)
                act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && chat.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(chat.getWindowToken(), 0);
        }
    }
    
    /**
     * 发送聊天消息；检索态下把输入内容当关键词交由外部弹关键词卡片列表
     */
    private void sendChatMessage() {
        if (etChatInput == null) return;
        
        String message = etChatInput.getText().toString().trim();
        if (message.isEmpty()) return;

        if (searchMode) {
            // 检索态：不报通讯，查询词保留在输入框内便于改词重查
            if (keywordSearchListener != null) {
                keywordSearchListener.onKeywordSearch(message);
            }
            return;
        }
        
        // 通过监听器回调发送消息
        if (chatMessageListener != null) {
            chatMessageListener.onSendChatMessage(message);
        } else if (engine != null && engine.getClient() != null) {
            engine.sendChat(message);
        }
        
        etChatInput.setText("");
    }
    
    /**
     * 进入大厅聊天 UI 模式（player waiting 界面）
     */
    public void enterLobbyChatUI() {
        if (etChatInput == null) return;

        // 重新绑定发送监听与点击唤起输入法监听，避免 UI 模式切换导致监听失效
        setupChatInput();

        etChatInput.setVisibility(View.VISIBLE);
        etChatInput.setFocusable(true);
        etChatInput.setFocusableInTouchMode(true);
        etChatInput.setClickable(true);
        etChatInput.clearFocus();

        // 进入大厅等待界面时不自动抢焦点、不自动弹出输入法：
        // 由玩家自行点击输入框触发 setupChatInput 里的点击监听唤起 IME

        // 启用输入法显隐看门狗：点输入框抬起键盘时通知外部把在显弹窗抬到输入框上方
        lobbyChatActive = true;
        lastImeVisible = false;
        attachImeWatcher();
    }

    /**
     * 挂载逐帧布局监听，按可视区高度差判定输入法显隐（Activity 为 adjustResize，
     * 键盘弹起时 getWindowVisibleDisplayFrame 底边上移）。仅在状态翻转时回调一次，去抖。
     * 大厅与决斗期间常驻：任何模式下抬高键盘都可能与在显弹窗互相遮挡。
     */
    private void attachImeWatcher() {
        if (etChatInput == null) return;
        final View root = etChatInput.getRootView();
        if (root == null) return;
        if (imeLayoutListener != null) {
            android.view.ViewTreeObserver vto = root.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnGlobalLayoutListener(imeLayoutListener);
        }
        imeLayoutListener = () -> {
            boolean visible = isImeVisible();
            if (visible != lastImeVisible) {
                lastImeVisible = visible;
                if (imeVisibilityListener != null) {
                    if (visible) imeVisibilityListener.onImeShown();
                    else imeVisibilityListener.onImeHidden();
                }
            }
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(imeLayoutListener);
    }

    /** 卸载输入法显隐看门狗（视图根随视图树销毁时不再触发，重绑经 {@link #bindChatInput} 重挂） */
    private void detachImeWatcher() {
        if (etChatInput == null) return;
        View root = etChatInput.getRootView();
        if (root == null) return;
        if (imeLayoutListener != null) {
            android.view.ViewTreeObserver vto = root.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnGlobalLayoutListener(imeLayoutListener);
        }
        imeLayoutListener = null;
    }

    /** 依据可视区高度差判定输入法是否可见：被键盘侵占高度超过屏高 15% 视为弹起 */
    private boolean isImeVisible() {
        if (etChatInput == null) return false;
        View root = etChatInput.getRootView();
        if (root == null) return false;
        int total = root.getHeight();
        if (total <= 0) return false;
        android.graphics.Rect r = new android.graphics.Rect();
        root.getWindowVisibleDisplayFrame(r);
        int imeHeight = total - r.bottom;
        return imeHeight > total * 0.15f;
    }
    
    /**
     * 退出大厅聊天 UI 模式
     */
    public void exitLobbyChatUI() {
        if (etChatInput == null) return;
        
        // 重新绑定发送监听与点击唤起输入法监听（确保状态正确）
        setupChatInput();

        // 退出大厅前若键盘仍弹起，补发一次“已隐藏”让外部把弹窗还原到区域中央
        if (lobbyChatActive && lastImeVisible && imeVisibilityListener != null) {
            imeVisibilityListener.onImeHidden();
        }
        lobbyChatActive = false;
        lastImeVisible = false;
        // 输入法看门狗不随退出大厅卸载：决斗期间的抬键盘同样要联动在显弹窗（用户规格）
        // 点击唤起输入法的监听也不随退出大厅清除：决斗中显示 dialog（是/否询问、宣言等）时
        // 触摸被弹窗层转发，默认点击链路同样唤不起键盘，必须常驻显式唤起（用户规格）

        // 隐藏输入法并释放焦点
        etChatInput.clearFocus();
        
        android.view.inputmethod.InputMethodManager imm = 
                (android.view.inputmethod.InputMethodManager) 
                context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etChatInput.getWindowToken(), 0);
        }
    }
    
    /**
     * 切换输入框的「停用聊天 → 卡片关键词检索」形态（由 YGOProActivity.updateChatUIVisibility
     * 按停用聊天设置与场景集中核算后下发）。每次调用都重贴一次背景，使旋转重建后
     * {@link #bindChatInput} 换新视图实例也能按当前形态复原。
     */
    public void setSearchMode(boolean search) {
        boolean wasSearch = searchMode;
        searchMode = search;
        // 回到聊天态时清掉遗留的检索词，避免把关键词当聊天内容误发；
        // 仅在检索→聊天的真实翻转时清，避免旋转/场景刷新误掉正在输入的聊天草稿
        if (wasSearch && !search && etChatInput != null) {
            etChatInput.setText("");
        }
        applySearchStyle();
    }

    /**
     * 按当前形态贴底与动作键（聊天态四周描边 + 发送、检索态只留下横线 + 搜索）。
     * 不动字号/边距/高度（尺寸只经 {@link #applyChatInputScale} 与 XML 决定），也不改
     * inputType（仍是 text 单行），中文合成与空格输入不受影响。
     */
    private void applySearchStyle() {
        if (etChatInput == null) return;
        // 换背景会带出档案自带内边距（聊天底衬四周 1dp、检索下横线无），先记后还，
        // 使两态只差在底衬外观，切换时输入框尺寸与文字位置不跳动（用户规格）
        int pl = etChatInput.getPaddingLeft();
        int pt = etChatInput.getPaddingTop();
        int pr = etChatInput.getPaddingRight();
        int pb = etChatInput.getPaddingBottom();
        etChatInput.setBackgroundResource(searchMode
                ? R.drawable.ygopro_search_underline : R.drawable.ygopro_base_background);
        etChatInput.setPadding(pl, pt, pr, pb);
        // 检索态只有下横线、无底衬，白字压在浅色场地贴图上会看不清，靠文字阴影描出边缘
        // （用户规格：不加背景色，仅用阴影）；聊天态四周描边本身是深色底，阴影半径归 0 保持原观感
        etChatInput.setShadowLayer(searchMode ? 2f : 0f, 1f, 1f, YGOUtil.c(R.color.black));
        if (searchMode) {
            // 下划线与文字按输入框所在位置的实际背景取反色（用户规格）：本方法可能在布局前被调，取色延后
            refreshSearchContrast();
        } else {
            // 聊天态四周描边自带深色底衬：清掉检索态留下的 tint 并还原 XML 文字色
            etChatInput.setBackgroundTintList(null);
            if (defaultTextColor != null) etChatInput.setTextColor(defaultTextColor);
        }
        etChatInput.setImeOptions(searchMode
                ? EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                : EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        // imeOptions 变更对已连接的输入法不会自动生效，持焦时补一次 restartInput 重报键名
        if (etChatInput.hasFocus()) {
            InputMethodManager imm = (InputMethodManager)
                    context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.restartInput(etChatInput);
        }
    }

    /**
     * 外部入口（形态切换、换肤、旋转重贴背景）：延到下一帧再按输入框所在位置的实际背景取色，
     * 保证刚换上的背景 drawable 已完成 bounds 解算
     */
    public void refreshSearchContrast() {
        if (etChatInput == null) return;
        etChatInput.post(this::applySearchContrast);
    }

    /**
     * 检索态按输入框所在位置的实际背景明暗取反色（用户规格：浅色背景=黑色下划线+黑色文字，
     * 深色背景=白色下划线+白色文字）；ygopro_search_underline 只有一条实色横线，背景 tint 即改其色
     */
    private void applySearchContrast() {
        if (etChatInput == null || !searchMode) {
            contrastRetry = 0;
            return;
        }
        if (etChatInput.getWidth() <= 0 || etChatInput.getHeight() <= 0) {
            // bindChatInput 早于首次布局：延后重试；始终取不到几何则维持 XML 观感
            if (contrastRetry++ < CONTRAST_RETRY_MAX) {
                etChatInput.post(this::applySearchContrast);
                return;
            }
            contrastRetry = 0;
            etChatInput.setBackgroundTintList(null);
            if (defaultTextColor != null) etChatInput.setTextColor(defaultTextColor);
            return;
        }
        contrastRetry = 0;
        int color = isBackdropLight(etChatInput) ? Color.BLACK : Color.WHITE;
        etChatInput.setBackgroundTintList(ColorStateList.valueOf(color));
        etChatInput.setTextColor(color);
    }

    /**
     * 沿祖先链（直到承载窗口背景的 DecorView）把各级背景按屏幕位置绘进一张与 target 等大的探针位图，
     * 抽样求平均亮度判定浅/深：决斗场底行所在横带由 FieldCamera 内缩留空、GL 曲面在此透明，
     * 透出的是窗口/区域背景贴图，故以视图树背景为准（GL 已绘内容不参与取样）
     */
    private static boolean isBackdropLight(View target) {
        int w = target.getWidth();
        int h = target.getHeight();
        Bitmap probe;
        try {
            probe = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return false; // 取不到探针位图时按深色底处理（白字白线，即原观感）
        }
        // 自顶向下绘，与屏幕上的叠放次序一致；末位是 target 自身，其底衬正是被判定对象，跳过
        int depth = 0;
        for (View v = target; v != null; v = parentOf(v)) depth++;
        View[] chain = new View[depth];
        int idx = depth - 1;
        for (View v = target; v != null; v = parentOf(v)) chain[idx--] = v;
        int[] self = new int[2];
        int[] loc = new int[2];
        target.getLocationInWindow(self);
        Canvas canvas = new Canvas(probe);
        for (int i = 0; i < depth - 1; i++) {
            Drawable bg = chain[i].getBackground();
            if (bg == null) continue;
            chain[i].getLocationInWindow(loc);
            int save = canvas.save();
            canvas.translate(loc[0] - self[0], loc[1] - self[1]);
            bg.draw(canvas);
            canvas.restoreToCount(save);
        }
        long sum = 0;
        int n = 0;
        int stepX = Math.max(1, w / 24);
        int stepY = Math.max(1, h / 12);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = probe.getPixel(x, y);
                sum += (long) (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114)
                        * Color.alpha(c) / 255;
                n++;
            }
        }
        probe.recycle();
        return n > 0 && sum / n >= LIGHT_BACKDROP_LUMINANCE;
    }

    /** 父视图：沿 ViewParent 上溯到 DecorView 为止，非 View 的父层返回 null */
    private static View parentOf(View v) {
        return v.getParent() instanceof View ? (View) v.getParent() : null;
    }

    /**
     * 切换聊天输入框的工作形态
     * 停用状态 → 启用：恢复聊天态（四周描边背景、发送走聊天）
     * 启用状态 → 停用：转卡片检索态并清空已显示的聊天消息（可见性交集中核算）
     */
    public void toggleChatInput(boolean enable, Runnable onClearChatMessages) {
        if (etChatInput == null) return;
        
        AppsSettings settings = AppsSettings.get();
        android.view.inputmethod.InputMethodManager imm = 
                (android.view.inputmethod.InputMethodManager) 
                context.getSystemService(Context.INPUT_METHOD_SERVICE);
        
        if (enable) {
            // 启用聊天
            settings.saveIntSettings("chkDisableChatting", 0);
            etChatInput.clearFocus();
            etChatInput.setVisibility(View.VISIBLE);
        } else {
            // 停用聊天
            settings.saveIntSettings("chkDisableChatting", 1);
            if (imm != null && etChatInput.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(etChatInput.getWindowToken(), 0);
            }
            etChatInput.clearFocus();
            // 停用聊天不再在此隐藏输入框：输入框就地转为卡片关键词检索框（检索态与可见性
            // 统一由 YGOProActivity.updateChatUIVisibility 按抑制场景核算，隐藏一律用 INVISIBLE
            // 以保持竖屏底部 weight 布局的占位稳定）

            if (onClearChatMessages != null) {
                onClearChatMessages.run();
            }
        }
    }
    
    /**
     * 聊天是否启用：以持久化的 chkDisableChatting 为唯一依据（图标、检索态、可见性核算同源）。
     * 不再用运行时标志：重启后设置已是「停用」而标志停在默认 true，第一次点开关会被算成「再次停用」，
     * 表现为点「开启聊天」反而把输入框藏掉（用户反馈）
     */
    public boolean isChatEnabled() {
        return AppsSettings.get().getIntSettings("chkDisableChatting", 0) != 1;
    }
    
    /**
     * 获取聊天输入框文本
     */
    @Nullable
    public String getChatText() {
        return etChatInput != null ? etChatInput.getText().toString() : null;
    }
    
    /**
     * 设置聊天输入框文本
     */
    public void setChatText(CharSequence text) {
        if (etChatInput != null) {
            etChatInput.setText(text);
        }
    }
    
    /**
     * 清空聊天输入框内容
     */
    public void clearChatInput() {
        if (etChatInput != null) {
            etChatInput.setText("");
            etChatInput.clearFocus();
        }
    }
    
    /**
     * 获取聊天输入框视图
     */
    @Nullable
    public EditText getChatInputView() {
        return etChatInput;
    }
    
    /**
     * 设置聊天输入框可见性
     */
    public void setVisibility(int visibility) {
        if (etChatInput != null) {
            etChatInput.setVisibility(visibility);
        }
    }
    
    /**
     * 显示聊天输入框
     */
    public void show() {
        if (etChatInput != null) {
            etChatInput.setVisibility(View.VISIBLE);
        }
    }
    
    /**
     * 隐藏聊天输入框（用 INVISIBLE 保持竖屏底部 weight 布局占位稳定，不塌陷）
     */
    public void hide() {
        if (etChatInput != null) {
            etChatInput.setVisibility(View.INVISIBLE);
        }
    }
    
    /**
     * 销毁资源
     */
    public void destroy() {
        lobbyChatActive = false;
        detachImeWatcher();
        etChatInput = null;
        chatMessageListener = null;
        keywordSearchListener = null;
    }
}