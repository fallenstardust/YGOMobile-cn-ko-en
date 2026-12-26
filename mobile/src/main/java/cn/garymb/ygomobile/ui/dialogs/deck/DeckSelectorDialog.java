package cn.garymb.ygomobile.ui.dialogs.deck;
import cn.garymb.ygomobile.ui.dialogs.common.EditTextDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckSquareApiUtil;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.DeckSelectorUtil;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DialogWindowHost;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.DialogScale;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.OverlayHost;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.StringManager;

/**
 * Public entry of the split inheritance chain (DeckSelectorDialogBase <- this).
 * Keeps the original class name and public API: popup assembly (show),
 * category/deck operations and window lifecycle methods.
 */
public class DeckSelectorDialog extends DeckSelectorDialogBase {

    /** 多席位选择的席位标记（如 {"②","④"}）；null/空 = 普通单选模式 */
    private String[] seatMarks;
    /** 逐席位已选卡组（与 seatMarks 同序，空串 = 未选）；用于预填与撤销 */
    private final List<String> seatDeckPaths = new ArrayList<>();
    private final List<String> seatDeckNames = new ArrayList<>();
    private final List<String> seatDeckCategories = new ArrayList<>();

    /**
     * 子窗关闭回调（任何路径的收起都会走，包括选完、取消与父窗主动收起）：
     * 供父窗收尾（如 {@code SingleModeDialog} 据此置空 {@code botDeckSelectorDialog} 引用）。
     * <p>Overlay 模式下由 {@link #popupWindowDismissOrCloseOverlay()} 直接回调；PopupWindow 模式
     * 下由弹窗自身的 OnDismissListener 发出，两种呈现方式对调用方语义一致。
     */
    private Runnable onDismissCallback;

    /**
     * 同窗 overlay 宿主：非空表示本窗以「父窗窗口内的最顶层子视图」呈现（而非 PopupWindow）。
     * 父窗是 {@link DialogWindowHost} 的独立 Dialog 窗或玩家等待界面那类铺满整屏的 PopupWindow 时，
     * 子窗若另开窗口会被父窗整层盖住（看不见也点不动）；改为加在父窗包装层的最后一个子 view，
     * 上层关系由 FrameLayout 子序保证（后加者绘制在上、最先命中触摸），并由全屏容器拦住
     * 面板外触摸（显示期间父窗控件不可点）。
     */
    private OverlayHost overlayHost;
    /** overlay 容器（铺满父窗、吃掉子窗外的触摸），仅 {@link #overlayHost} 非空时有值 */
    private View overlayContainer;

    public DeckSelectorDialog(Context context) {
        super(context);
    }

    /**
     * 进入多席位选择模式（人机 TAG 的 P2 占多个席位时使用）：按 seatMarks 顺序逐席指定卡组，
     * 每点一个卡组即分配给下一个未指定席位；分类/卡组列表条目末尾会显示已分配的席位号。
     *
     * @param marks          按席位顺序的标记（如 {"②","④"}）
     * @param deckPaths      预填的逐席位卡组路径（可为 null 或空串，表示该席位尚未指定）
     * @param deckNames      预填的逐席位卡组名
     * @param categoryNames  预填的逐席位分类名
     */
    public void setSeatSelection(String[] marks, String[] deckPaths, String[] deckNames,
                                 String[] categoryNames) {
        this.seatMarks = marks;
        seatDeckPaths.clear();
        seatDeckNames.clear();
        seatDeckCategories.clear();
        if (marks == null) return;
        for (int i = 0; i < marks.length; i++) {
            seatDeckPaths.add(deckPaths != null && i < deckPaths.length && deckPaths[i] != null ? deckPaths[i] : "");
            seatDeckNames.add(deckNames != null && i < deckNames.length && deckNames[i] != null ? deckNames[i] : "");
            seatDeckCategories.add(categoryNames != null && i < categoryNames.length && categoryNames[i] != null ? categoryNames[i] : "");
        }
    }

    /** 是否多席位选择模式 */
    private boolean isSeatSelection() {
        return seatMarks != null && seatMarks.length > 0;
    }

    /** 下一个待指定席位（= 已指定个数）；无待指定席位时返回席位总数 */
    private int nextSeat() {
        for (int i = 0; i < seatDeckPaths.size(); i++) {
            String p = seatDeckPaths.get(i);
            if (p == null || p.isEmpty()) return i;
        }
        return seatDeckPaths.size();
    }

    public void setOnDeckSelectedListener(OnDeckSelectedListener listener) {
        this.listener = listener;
    }

    /**
     * 设置是否显示"卡包展示"分类（路径ygocore/pack）。
     * 卡组编辑器调用时设为true；玩家等待界面保持默认false不显示。
     */
    public void setIncludePackCategory(boolean include) {
        this.includePackCategory = include;
    }

    public void setDisableOperationButtons(boolean disable) {
        this.disableOperationButtons = disable;
    }

    /** 注册子窗关闭回调（需在 {@link #show(View)} 前调用，show 时一并挂到弹窗上） */
    public void setOnDismissCallback(Runnable callback) {
        this.onDismissCallback = callback;
    }

    public void show(View anchorView) {
        showInternal(anchorView, null);
    }

    /**
     * 以父窗同窗 overlay 显示：父窗为 {@link OverlayHost}（{@link DialogWindowHost} 承载的大厅
     * Dialog 窗，或玩家等待界面那类铺满整屏的 PopupWindow）。
     * <p>本模式下父窗保持可见且在下一层（用户规格：不要为了子窗而隐掉父窗）；本窗作为父窗窗口
     * 内的最顶层子视图恒在最上方，全屏容器吃掉面板外触摸（显示期间父窗控件与聊天行都点不到），
     * 仍可按住拖动，且每次打开回默认居中（拖拽位置不跨次记忆）。
     * <p>限制：{@link #doNewCategory()} 等分类/卡组操作弹出的 EditTextDialog/YesOrNoDialog 仍是
     * PopupWindow（挂 Activity DecorView），会被父窗整层盖住，故调用方须同时传
     * {@code setDisableOperationButtons(true)}——SingleModeDialog 的 P2 选卡组与 PlayerWaitingDialog
     * 的卡组选择都走本路径，均已禁用那排按钮。
     * <p>父窗未在显/包装层不可用时，本方法内部自动退回 {@link #show(View)} 的 PopupWindow 路径。
     *
     * @return 恒为 true（展示已由本方法处理，调用方无需再调 {@link #show(View)}）
     */
    public boolean showAsOverlay(OverlayHost host) {
        return showInternal(null, host);
    }

    private boolean showInternal(View anchorView, OverlayHost host) {
        float density = context.getResources().getDisplayMetrics().density;

        String uncatLocalName = context.getString(R.string.category_Uncategorized);
        String uncatAiName = context.getString(R.string.category_windbot_deck);

        localDeckDirPath = AppsSettings.get().getDeckDir();
        aiDeckDirPath = AppsSettings.get().getAiDeckDir();

        buildCategoryData(uncatLocalName, uncatAiName);

        View contentView = LayoutInflater.from(context).inflate(R.layout.popup_window_deck_selector, null);

        lvCategories = contentView.findViewById(R.id.lv_categories);
        lvDecks = contentView.findViewById(R.id.lv_decks);
        Button btnConfirm = contentView.findViewById(R.id.btn_confirm_deck);
        Button btnNewCategory = contentView.findViewById(R.id.btn_new_category);
        btnRenameCategory = contentView.findViewById(R.id.btn_rename_category);
        btnDeleteCategory = contentView.findViewById(R.id.btn_delete_category);
        btnNewDeck = contentView.findViewById(R.id.btn_new_deck);
        btnRenameDeck = contentView.findViewById(R.id.btn_rename_deck);
        btnDeleteDeck = contentView.findViewById(R.id.btn_delete_deck);
        btnMoveToCategory = contentView.findViewById(R.id.btn_move_to_category);
        Button btnCopyToCategory = contentView.findViewById(R.id.btn_copy_to_category);

        operationButtons.clear();
        operationButtons.add(btnNewCategory);
        operationButtons.add(btnRenameCategory);
        operationButtons.add(btnDeleteCategory);
        operationButtons.add(btnNewDeck);
        operationButtons.add(btnRenameDeck);
        operationButtons.add(btnDeleteDeck);
        operationButtons.add(btnMoveToCategory);
        operationButtons.add(btnCopyToCategory);

        categoryAdapter = new CategoryListAdapter(context, displayCategories);
        lvCategories.setAdapter(categoryAdapter);

        restoreLastSelection(lvCategories);
        applyCategoryMarks(categoryAdapter);
        if (isSeatSelection()) {
            // 多席位：不作单选中高亮（席位归属看条目尾部标记），并把预填的席位标记刷上去
            selectedDeckPos[0] = -1;
            if (currentDeckAdapter != null) currentDeckAdapter.setSelectedPosition(-1);
            refreshSeatMarks();
        }

        lvCategories.setOnItemClickListener((parent, view, position, id) -> {
            selectedCategoryPos[0] = position;
            categoryAdapter.setSelectedPosition(position);
            updateDeckList();
            DeckSelectorUtil.DeckCategory category = displayCategories.get(position);
            if (!category.deckList.isEmpty()) {
                selectedDeckPos[0] = 0;
                DeckSelectorUtil.DeckItem deck = category.deckList.get(0);
                selectedDeckPath[0] = deck.deckPath;
                selectedDeckName[0] = deck.deckName;
                // 多席位下不默认选中首个卡组，也不触发即时加载回调（席位由玩家逐一点选）
                if (!isSeatSelection()) {
                    if (currentDeckAdapter != null) currentDeckAdapter.setSelectedPosition(0);
                    if (listener != null) {
                        String categoryName = position < displayCategoryNames.size()
                                ? displayCategoryNames.get(position) : "";
                        listener.onDeckItemClicked(deck.deckPath, deck.deckName, categoryName);
                    }
                }
            } else {
                selectedDeckPos[0] = -1;
                selectedDeckPath[0] = "";
                selectedDeckName[0] = "";
            }
            updateButtonStates();
        });

        lvDecks.setOnItemClickListener((parent, view, position, id) -> {
            if (selectedCategoryPos[0] < 0 || selectedCategoryPos[0] >= displayCategories.size()) {
                return;
            }
            DeckSelectorUtil.DeckCategory category = displayCategories.get(selectedCategoryPos[0]);
            if (position < 0 || position >= category.deckList.size()) {
                return;
            }
            DeckSelectorUtil.DeckItem deck = category.deckList.get(position);
            String categoryName = selectedCategoryPos[0] < displayCategoryNames.size()
                    ? displayCategoryNames.get(selectedCategoryPos[0]) : "";
            if (isSeatSelection()) {
                handleSeatDeckClick(deck, categoryName);
                return;
            }
            selectedDeckPos[0] = position;
            if (currentDeckAdapter != null) {
                currentDeckAdapter.setSelectedPosition(position);
            }
            selectedDeckPath[0] = deck.deckPath;
            selectedDeckName[0] = deck.deckName;
            //点击即加载：通知调用方立即加载该卡组
            if (listener != null) {
                listener.onDeckItemClicked(deck.deckPath, deck.deckName, categoryName);
            }
        });

        btnConfirm.setOnClickListener(v -> {
            if (isSeatSelection()) {
                if (nextSeat() < seatDeckPaths.size()) {
                    // 仍有席位未指定卡组：沿用单选的提示方式，不关窗以便继续点选
                    YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
                    return;
                }
                popupWindowDismissOrCloseOverlay();
                if (listener != null) {
                    listener.onSeatDecksSelected(new ArrayList<>(seatDeckPaths),
                            new ArrayList<>(seatDeckNames), new ArrayList<>(seatDeckCategories));
                }
                return;
            }
            if (selectedDeckPath[0].isEmpty()) {
                YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
                return;
            }
            String categoryName = "";
            if (selectedCategoryPos[0] >= 0 && selectedCategoryPos[0] < displayCategoryNames.size()) {
                categoryName = displayCategoryNames.get(selectedCategoryPos[0]);
            }
            popupWindowDismissOrCloseOverlay();
            if (listener != null) {
                listener.onDeckSelected(selectedDeckPath[0], selectedDeckName[0], categoryName);
            }
        });

        btnNewCategory.setOnClickListener(v -> doNewCategory());
        btnRenameCategory.setOnClickListener(v -> doRenameCategory());
        btnDeleteCategory.setOnClickListener(v -> doDeleteCategory());
        btnNewDeck.setOnClickListener(v -> doCreateDeck());
        btnRenameDeck.setOnClickListener(v -> doRenameDeck());
        btnDeleteDeck.setOnClickListener(v -> doDeleteDeck());
        btnMoveToCategory.setOnClickListener(v -> doMoveToCategory());
        btnCopyToCategory.setOnClickListener(v -> doCopyToCategory());

        int popupWidth = (int) (Constants.DIALOG_POPUP_WIDTH_DP * density * 0.7);
        int popupHeight = (int) (Constants.DIALOG_POPUP_HEIGHT_DP * density);
        
        // 横屏时，根据 Activity 的实际宽度的 2/3 来限制弹窗宽度；竖屏保持正方形样式
        final android.app.Activity act = context instanceof android.app.Activity
                ? (android.app.Activity) context : null;
        if (act != null && act.getWindow() != null && act.getWindow().getAttributes() != null) {
            DisplayMetrics screen = new DisplayMetrics();
            act.getWindowManager().getDefaultDisplay().getRealMetrics(screen);
            // 判断横屏还是竖屏
            boolean isLandscape = screen.widthPixels >= screen.heightPixels;
            if (isLandscape) {
                // 横屏：宽度取屏幕宽度的 2/3
                int maxWidth = (int) (screen.widthPixels * 0.66f);
                int[] fitted = DraggablePopupHelper.fitSizeToScreen(context, popupWidth, popupHeight);
                if (fitted[0] > maxWidth) {
                    // 按比例缩小高度
                    float ratio = (float) maxWidth / fitted[0];
                    fitted[0] = maxWidth;
                    fitted[1] = (int) (fitted[1] * ratio);
                }
                popupWidth = fitted[0];
                popupHeight = fitted[1];
            }
            // 竖屏：保持原有设计尺寸不变（已适配正方形）
        }
        // 同窗 overlay 路径：父窗正在以 Dialog 宿主显示时，本窗作为父窗窗口内的最顶层子视图弹出。
        // 不再先隐藏父窗（用户规格）：父窗保持可见且在下一层，选完卡组回到父窗时不会闪一下。
        // 拖拽层由 createDraggableOverlay 提供：与 PopupWindow 路径同源的限宽解算（旧写法直接用
        // 未限宽的 popupWidth，竖屏/窄屏上面板比屏还宽，右侧整排按钮落在屏外）+ 可拖；
        // 拖拽位置只在本次显示内有效，关闭后重开一律回默认居中（不跨次记忆）
        //（旧写法只塞了个普通 FrameLayout，根本没有拖拽层，所以一次拖动都不响应）。
        if (host != null) {
            draggableHelper = new DraggablePopupHelper(context, "deck_selector_dialog");
            View dragLayer = draggableHelper.createDraggableOverlay(
                    contentView, popupWidth, popupHeight, host.getWrapper());
            // 不再加 PopupWindow 路径那个 +100dp/-20dp 偏移：那是给“弹窗窗口相对屏幕中心”用的
            // 窗口级偏移，搬到 overlay 里就成了面板 margin，等于把“居中”故意推偏（用户反馈的
            // 选卡组窗不居中）。overlay 直接取父窗真中心，旋转时由 overlay 层重排自动回中。
            // 外层容器铺满父窗并 clickable：落在面板外的触摸先进本层；拖拽层登记的
            // passThroughTarget 虽是父窗包装层，但它与本层构成父子转发环（会重新派发回本层），
            // 故由 DragFrameLayoutImpl#isForwardingCycle 判环后改由本层消化（不会绕过父窗打到 Activity）
            FrameLayout box = new FrameLayout(context);
            box.setClickable(true);
            box.setFocusable(true);
            box.addView(dragLayer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (host.addOverlayChild(box, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START)) {
                overlayHost = host;
                overlayContainer = box;
                if (disableOperationButtons) {
                    setOperationButtonsEnabled(false);
                }
                return true;
            }
            // 父窗未在显/包装层不可用：拆下内容退回原本的 PopupWindow 路径
            if (contentView.getParent() instanceof ViewGroup) {
                ((ViewGroup) contentView.getParent()).removeView(contentView);
            }
            draggableHelper = null;
        }
        popupWindow = new PopupWindow(contentView, popupWidth, popupHeight, true);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setTouchInterceptor((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) return true;
            return false;
        });
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);

        draggableHelper = new DraggablePopupHelper(context, "deck_selector_dialog");
        draggableHelper.setupDraggablePopup(popupWindow, contentView, popupWidth, popupHeight);
        // 关闭回调必须在 showPopup 之后、dismiss 之前挂上：setupDraggablePopup 内部不占用 dismiss 监听
        if (onDismissCallback != null) {
            popupWindow.setOnDismissListener(() -> {
                if (onDismissCallback != null) onDismissCallback.run();
            });
        }
        draggableHelper.showPopup(popupWindow, anchorView, Gravity.CENTER, (int) (100 * density), (int) (-20 * density));

        if (disableOperationButtons) {
            setOperationButtonsEnabled(false);
        }
        return true;
    }

    /**
     * 关闭本窗：overlay 模式下从父窗包装层摘除容器（无 PopupWindow 可 dismiss），否则走弹窗
     * dismiss。两条路径都走一遍 {@link #notifyClosed()}，使 {@link #setOnDismissCallback} 的调用方
     * 在两种呈现方式下拿到同样的回调。
     */
    private void popupWindowDismissOrCloseOverlay() {
        if (overlayHost != null && overlayContainer != null) {
            overlayHost.removeOverlayChild(overlayContainer);
            overlayContainer = null;
            notifyClosed();
            return;
        }
        // PopupWindow 路径：dismiss 会触发其 OnDismissListener，回调在那里统一发出，不在此重复
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
    }

    private void notifyClosed() {
        if (onDismissCallback != null) onDismissCallback.run();
    }

    public void dismiss() {
        popupWindowDismissOrCloseOverlay();
    }

    /**
     * 多席位模式下的卡组点击：依次分配给下一个未指定席位；再点一次「最后一个已分配」的卡组即撤销它；
     * 已全部分配后再点新卡组 = 清空重选（从首个席位重新开始），便于整组换卡组。
     */
    private void handleSeatDeckClick(DeckSelectorUtil.DeckItem deck, String categoryName) {
        int next = nextSeat();
        if (next > 0 && deck.deckPath.equals(seatDeckPaths.get(next - 1))) {
            // 再点刚分配的那一个 = 撤销该席位
            setSeatDeck(next - 1, "", "", "");
        } else if (next < seatDeckPaths.size()) {
            setSeatDeck(next, deck.deckPath, deck.deckName, categoryName);
        } else {
            // 所有席位都已指定：清空后从首个席位重新分配
            for (int i = 0; i < seatDeckPaths.size(); i++) {
                setSeatDeck(i, "", "", "");
            }
            setSeatDeck(0, deck.deckPath, deck.deckName, categoryName);
        }
        // 多席位下不作单选中高亮：席位归属统一看条目尾部标记
        selectedDeckPos[0] = -1;
        if (currentDeckAdapter != null) {
            currentDeckAdapter.setSelectedPosition(-1);
        }
        refreshSeatMarks();
    }

    private void setSeatDeck(int seat, String path, String name, String category) {
        if (seat < 0 || seat >= seatDeckPaths.size()) return;
        seatDeckPaths.set(seat, path);
        seatDeckNames.set(seat, name);
        seatDeckCategories.set(seat, category);
    }

    /** 刷新分类与当前分类卡组列表的席位标记（如「闪刀姬 ②④」） */
    private void refreshSeatMarks() {
        if (!isSeatSelection()) return;
        applyCategoryMarks(categoryAdapter);
        if (selectedCategoryPos[0] >= 0 && selectedCategoryPos[0] < displayCategories.size()) {
            applyDeckMarks(currentDeckAdapter, displayCategories.get(selectedCategoryPos[0]));
        }
    }

    @Override
    protected void applyCategoryMarks(CategoryListAdapter adapter) {
        if (adapter == null || !isSeatSelection()) return;
        List<String> marks = new ArrayList<>(displayCategories.size());
        for (DeckSelectorUtil.DeckCategory category : displayCategories) {
            StringBuilder sb = new StringBuilder();
            for (int s = 0; s < seatDeckPaths.size(); s++) {
                if (categoryContains(category, seatDeckPaths.get(s))) {
                    sb.append(seatMarks[s]);
                }
            }
            marks.add(sb.toString());
        }
        adapter.setMarks(marks);
    }

    @Override
    protected void applyDeckMarks(DeckListAdapter adapter, DeckSelectorUtil.DeckCategory category) {
        if (adapter == null || category == null || !isSeatSelection()) return;
        List<String> marks = new ArrayList<>(category.deckList.size());
        for (DeckSelectorUtil.DeckItem deck : category.deckList) {
            StringBuilder sb = new StringBuilder();
            for (int s = 0; s < seatDeckPaths.size(); s++) {
                String path = seatDeckPaths.get(s);
                if (!path.isEmpty() && path.equals(deck.deckPath)) {
                    sb.append(seatMarks[s]);
                }
            }
            marks.add(sb.toString());
        }
        adapter.setMarks(marks);
    }

    private static boolean categoryContains(DeckSelectorUtil.DeckCategory category, String deckPath) {
        if (deckPath == null || deckPath.isEmpty()) return false;
        for (DeckSelectorUtil.DeckItem deck : category.deckList) {
            if (deckPath.equals(deck.deckPath)) return true;
        }
        return false;
    }

    /** 当前是否正在显示：供调用方实现"再次点击收起"的切换式交互（两种呈现方式同口径） */
    public boolean isShowing() {
        if (overlayContainer != null) {
            return overlayContainer.getParent() != null;
        }
        return popupWindow != null && popupWindow.isShowing();
    }

    // ==================== 分类操作 ====================

    protected void doNewCategory() {
        Activity activity = getActivity();
        if (activity == null) return;

        EditTextDialog dialog = new EditTextDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1469, "请输入分类名:"))
                .setPositiveButtonText(mStringManager.getSystemString(1302, "确定"))
                .setNegativeButtonText(mStringManager.getSystemString(1212, "取消"))
                .setOnInputActionListener(new EditTextDialog.OnInputActionListener() {
                    @Override
                    public boolean onConfirm(String name) {
                        if (name.isEmpty()) {
                            YGOUtil.show(Gravity.CENTER, "请输入分类名称");
                            return false;
                        }
                        for (CategoryInfo ci : catInfos) {
                            if (ci.category.categoryName.equals(name)) {
                                YGOUtil.show(Gravity.CENTER, "分类已存在");
                                return false;
                            }
                        }
                        File folder = new File(localDeckDirPath, name);
                        if (folder.mkdirs()) {
                            YGOUtil.show(Gravity.CENTER, "创建成功");
                            reloadAndRefresh();
                            return true;
                        }
                        YGOUtil.show(Gravity.CENTER, "创建失败");
                        return false;
                    }

                    @Override
                    public void onCancel() {
                        // 取消新建分类：无后续动作
                    }
                });
        dialog.show();
    }

    protected void doRenameCategory() {
        Activity activity = getActivity();
        if (activity == null) return;
        CategoryInfo ci = getSelectedCategoryInfo();
        if (ci == null) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个分类");
            return;
        }
        if (ci.isSystem) {
            YGOUtil.show(Gravity.CENTER, "系统分类不可重命名");
            return;
        }

        EditTextDialog dialog = new EditTextDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1469, "请输入分类名:"))
                .setText(ci.category.categoryName)
                .setPositiveButtonText(mStringManager.getSystemString(1302, "确定"))
                .setNegativeButtonText(mStringManager.getSystemString(1212, "取消"))
                .setOnInputActionListener(new EditTextDialog.OnInputActionListener() {
                    @Override
                    public boolean onConfirm(String newName) {
                        if (newName.isEmpty()) {
                            YGOUtil.show(Gravity.CENTER, "请输入新名称");
                            return false;
                        }
                        File oldDir = new File(ci.baseDirPath, ci.category.categoryName);
                        File newDir = new File(ci.baseDirPath, newName);
                        if (newDir.exists()) {
                            YGOUtil.show(Gravity.CENTER, "目标分类已存在");
                            return false;
                        }
                        if (!oldDir.renameTo(newDir)) {
                            YGOUtil.show(Gravity.CENTER, "重命名失败");
                            return false;
                        }
                        YGOUtil.show(Gravity.CENTER, "重命名成功");
                        //分类重命名会改变其下所有卡组的 deckType：按 ydk 内 deckId 逐条覆盖云端同 id 记录
                        List<File> movedYdks = listYdkFilesRecursive(newDir);
                        String newDirPath = newDir.getAbsolutePath();
                        String oldDirPath = oldDir.getAbsolutePath();
                        List<String> oldPaths = new ArrayList<>(movedYdks.size());
                        for (File ydk : movedYdks) {
                            //改名前的路径 = 旧分类目录 + 该 ydk 在新分类目录下的相对位置
                            oldPaths.add(oldDirPath + ydk.getAbsolutePath().substring(newDirPath.length()));
                        }
                        syncUploadDecks(movedYdks, oldPaths, ci.category.categoryName, newName);
                        reloadAndRefresh();
                        int newCatIndex = displayCategoryNames.indexOf(newName);
                        if (newCatIndex >= 0) {
                            selectCategoryAndFirstDeck(newCatIndex);
                        }
                        return true;
                    }

                    @Override
                    public void onCancel() {
                        // 取消重命名分类：无后续动作
                    }
                });
        dialog.show();
    }

    protected void doDeleteCategory() {
        Activity activity = getActivity();
        if (activity == null) return;
        CategoryInfo ci = getSelectedCategoryInfo();
        if (ci == null) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个分类");
            return;
        }
        if (ci.isSystem) {
            YGOUtil.show(Gravity.CENTER, "系统分类不可删除");
            return;
        }

        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1470, "确实要删除此分类和分类下全部卡组吗？"));
        dialog.setMessage(ci.category.categoryName);
        dialog.setMessageBackgroundColor(YGOUtil.c(R.color.colorNavy));
        dialog.setMessageGravity(Gravity.CENTER);
        dialog.setType(YesOrNoDialog.TYPE_YES_NO);
        dialog.setPositiveButtonText(mStringManager.getSystemString(1308, "删除"));
        dialog.setNegativeButtonText(mStringManager.getSystemString(1212, "取消"));
        dialog.setPositiveButton(v -> {
            File dir = new File(ci.baseDirPath, ci.category.categoryName);
            //分类删除会连带删除其下所有卡组，需先同步删除云端对应记录（必须在删除磁盘文件前构造 DeckFile），
            //并顺带清扫该分类下本地没有 ydk 的云端残留记录，否则下次同步会把目录连卡组一起下载回来
            syncDeleteCategoryFromCloud(listYdkFilesRecursive(dir), ci.category.categoryName);
            if (deleteFolderRecursive(dir)) {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1338, "删除成功"));
                reloadAndRefresh();
                selectUncategorizedCategory();
            } else {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1476, "删除失败"));
            }
        });
        dialog.show();
    }

    // ==================== 卡组操作 ====================

    protected void doCreateDeck() {
        Activity activity = getActivity();
        if (activity == null) return;
        CategoryInfo ci = getSelectedCategoryInfo();
        EditTextDialog dialog = new EditTextDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1471, "请输入卡组名:"))
                .setPositiveButtonText(mStringManager.getSystemString(1302, "确定"))
                .setNegativeButtonText(mStringManager.getSystemString(1212, "取消"))
                .setOnInputActionListener(new EditTextDialog.OnInputActionListener() {
                    @Override
                    public boolean onConfirm(String name) {
                        if (name.isEmpty()) {
                            YGOUtil.show(Gravity.CENTER, "请输入卡组名称");
                            return false;
                        }
                        String dirPath = ci.isSystem ? ci.baseDirPath : ci.baseDirPath + "/" + ci.category.categoryName;
                        File deckFile = new File(dirPath, name + ".ydk");
                        try {
                            if (deckFile.getParentFile() != null) deckFile.getParentFile().mkdirs();
                            if (!deckFile.createNewFile()) {
                                YGOUtil.show(Gravity.CENTER, "创建失败");
                                return false;
                            }
                            try (FileOutputStream fos = new FileOutputStream(deckFile)) {
                                fos.write("#created by YGOMobile\n#main\n#extra\n!side\n".getBytes());
                            }
                            YGOUtil.show(Gravity.CENTER, "创建成功");
                            String ydkFileName = deckFile.getName();
                            String catName = ci.category.categoryName;
                            //新建卡组：向云端申请新的 deckId 后上传（萌卡账号已登录时）
                            syncUploadSingleDeck(deckFile, null, true);
                            reloadAndRefresh();
                            selectCategoryAndDeck(catName, ydkFileName);
                            return true;
                        } catch (IOException e) {
                            YGOUtil.show(Gravity.CENTER, "创建失败: " + e.getMessage());
                            return false;
                        }
                    }

                    @Override
                    public void onCancel() {
                        // 取消新建卡组：无后续动作
                    }
                });
        dialog.show();
    }

    protected void doRenameDeck() {
        Activity activity = getActivity();
        if (activity == null) return;
        if (selectedDeckPath[0].isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
            return;
        }

        EditTextDialog dialog = new EditTextDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1471, "请输入卡组名:"))
                .setText(selectedDeckName[0])
                .setPositiveButtonText(mStringManager.getSystemString(1302, "确定"))
                .setNegativeButtonText(mStringManager.getSystemString(1212, "取消"))
                .setOnInputActionListener(new EditTextDialog.OnInputActionListener() {
                    @Override
                    public boolean onConfirm(String newName) {
                        if (newName.isEmpty()) {
                            YGOUtil.show(Gravity.CENTER, "请输入新名称");
                            return false;
                        }
                        File oldFile = new File(selectedDeckPath[0]);
                        //旧路径要在 renameTo 之前留下：ydk 里的 deckId 不随文件名变化，
                        //靠它才能在云端命中改名前的那一条记录
                        String oldDeckPath = oldFile.getAbsolutePath();
                        File newFile = new File(oldFile.getParent(), newName + ".ydk");
                        if (newFile.exists()) {
                            YGOUtil.show(Gravity.CENTER, "目标卡组已存在");
                            return false;
                        }
                        if (!oldFile.renameTo(newFile)) {
                            YGOUtil.show(Gravity.CENTER, "重命名失败");
                            return false;
                        }
                        YGOUtil.show(Gravity.CENTER, "重命名成功");
                        CategoryInfo ci = getSelectedCategoryInfo();
                        String catName = ci != null ? ci.category.categoryName : "";
                        String ydkFileName = newFile.getName();
                        //重命名不改变 ydk 中已有的 deckId，沿用该 deckId 覆盖上传以更新云端的卡组名
                        syncUploadSingleDeck(newFile, oldDeckPath, false);
                        reloadAndRefresh();
                        selectCategoryAndDeck(catName, ydkFileName);
                        return true;
                    }

                    @Override
                    public void onCancel() {
                        // 取消重命名卡组：无后续动作
                    }
                });
        dialog.show();
    }

    protected void doDeleteDeck() {
        Activity activity = getActivity();
        if (activity == null) return;
        if (selectedDeckPath[0].isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
            return;
        }

        CategoryInfo ci = getSelectedCategoryInfo();
        String catName = ci != null ? ci.category.categoryName : "";
        boolean isUncategorized = ci != null && ci.sortPriority <= 2;

        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1337, "是否删除这个卡组？"));
        dialog.setMessage(isUncategorized ? selectedDeckName[0] : catName + "|" + selectedDeckName[0]);
        dialog.setMessageBackgroundColor(YGOUtil.c(R.color.colorNavy));
        dialog.setMessageGravity(Gravity.CENTER);
        dialog.setType(YesOrNoDialog.TYPE_YES_NO);
        dialog.setPositiveButtonText(mStringManager.getSystemString(1308, "删除"));
        dialog.setNegativeButtonText(mStringManager.getSystemString(1212, "取消"));
        dialog.setPositiveButton(v -> {
            File file = new File(selectedDeckPath[0]);
            int savedCatPos = selectedCategoryPos[0];
            //先同步删除云端卡组（必须在 ydk 从磁盘删除前构造 DeckFile 以读取其中 deckId）
            syncDeleteDeckFromCloud(file);
            if (file.delete()) {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1338, "删除成功"));
                reloadAndRefresh();
                selectCategoryAndFirstDeck(savedCatPos);
            } else {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1476, "删除失败"));
            }
        });
        dialog.show();
    }

    protected void doMoveToCategory() {
        Activity activity = getActivity();
        if (activity == null) return;
        if (selectedDeckPath[0].isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
            return;
        }

        List<String> otherNames = new ArrayList<>();
        List<CategoryInfo> otherInfos = new ArrayList<>();
        for (int i = 0; i < catInfos.size(); i++) {
            //目标分类限定在玩家自己的卡组目录里（卡包、人机及其子分类不能当目的地，
            //否则 ydk 一旦进入这些目录就脱离在线备份范围）
            if (i != selectedCategoryPos[0] && catInfos.get(i).sortPriority > 1
                    && !isCategoryReadonly(catInfos.get(i))) {
                otherNames.add(displayCategoryNames.get(i));
                otherInfos.add(catInfos.get(i));
            }
        }
        if (otherNames.isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "没有其他分类");
            return;
        }

        SimpleListAdapter adapter = new SimpleListAdapter(context);
        adapter.set(otherNames);

        ListView listView = new ListView(context);
        listView.setBackgroundColor(YGOUtil.c(R.color.FallGreen));
        listView.setDivider(new android.graphics.drawable.ColorDrawable(YGOUtil.c(R.color.deck_list_divider)));
        listView.setDividerHeight(1);
        listView.setAdapter(adapter);

        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1472, "请选择要移动到的分类:"));
        dialog.setType(YesOrNoDialog.TYPE_YES_NO);
        dialog.setNegativeButtonText(mStringManager.getSystemString(1212, "取消"));
        dialog.setContentView(listView);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            CategoryInfo target = otherInfos.get(pos);
            String targetDir = target.isSystem ? target.baseDirPath
                    : target.baseDirPath + "/" + target.category.categoryName;
            File src = new File(selectedDeckPath[0]);
            String ydkFileName = src.getName();
            String targetCatName = target.category.categoryName;
            String oldDeckPath = src.getAbsolutePath();
            File dest = new File(targetDir, ydkFileName);
            if (dest.exists()) {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1475, "已存在同名卡组"));
                return;
            }
            new File(targetDir).mkdirs();
            if (src.renameTo(dest)) {
                YGOUtil.show(Gravity.CENTER, "移动成功");
                //移动不改变 ydk 中已有的 deckId，只是 deckType（所属分类）发生变化，沿用该 deckId 覆盖上传
                syncUploadSingleDeck(dest, oldDeckPath, false);
                dialog.dismiss();
                reloadAndRefresh();
                selectCategoryAndDeck(targetCatName, ydkFileName);
            } else {
                YGOUtil.show(Gravity.CENTER, "移动失败");
            }
        });
        dialog.show();
    }

    protected void doCopyToCategory() {
        Activity activity = getActivity();
        if (activity == null) return;
        if (selectedDeckPath[0].isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "请先选择一个卡组");
            return;
        }

        List<String> otherNames = new ArrayList<>();
        List<CategoryInfo> otherInfos = new ArrayList<>();
        for (int i = 0; i < catInfos.size(); i++) {
            //目标分类限定在玩家自己的卡组目录里（卡包、人机及其子分类不能当目的地，
            //否则 ydk 一旦进入这些目录就脱离在线备份范围）
            if (i != selectedCategoryPos[0] && catInfos.get(i).sortPriority > 1
                    && !isCategoryReadonly(catInfos.get(i))) {
                otherNames.add(displayCategoryNames.get(i));
                otherInfos.add(catInfos.get(i));
            }
        }
        if (otherNames.isEmpty()) {
            YGOUtil.show(Gravity.CENTER, "没有其他分类");
            return;
        }

        SimpleListAdapter adapter = new SimpleListAdapter(context);
        adapter.set(otherNames);

        ListView listView = new ListView(context);
        listView.setBackgroundColor(YGOUtil.c(R.color.FallGreen));
        listView.setDivider(new android.graphics.drawable.ColorDrawable(YGOUtil.c(R.color.deck_list_divider)));
        listView.setDividerHeight(1);
        listView.setAdapter(adapter);

        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        dialog.setTitle(mStringManager.getSystemString(1473, "请选择要复制到的分类:"));
        dialog.setType(YesOrNoDialog.TYPE_YES_NO);
        dialog.setNegativeButtonText(mStringManager.getSystemString(1212, "取消"));
        dialog.setContentView(listView);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            CategoryInfo target = otherInfos.get(pos);
            String targetDir = target.isSystem ? target.baseDirPath
                    : target.baseDirPath + "/" + target.category.categoryName;
            File src = new File(selectedDeckPath[0]);
            String ydkFileName = src.getName();
            String targetCatName = target.category.categoryName;
            File dest = new File(targetDir, ydkFileName);
            if (dest.exists()) {
                YGOUtil.show(Gravity.CENTER, mStringManager.getSystemString(1475, "已存在同名卡组"));
                return;
            }
            new File(targetDir).mkdirs();
            if (copyFile(src, dest)) {
                YGOUtil.show(Gravity.CENTER, "复制成功");
                //复制得到的卡组是全新的卡组：向云端申请新的 deckId 后上传（会覆盖副本 ydk
                //中从源卡组直接复制过来的旧 deckId）
                syncUploadSingleDeck(dest, null, true);
                dialog.dismiss();
                reloadAndRefresh();
                selectCategoryAndDeck(targetCatName, ydkFileName);
            } else {
                YGOUtil.show(Gravity.CENTER, "复制失败");
            }
        });
        dialog.show();
    }
}
