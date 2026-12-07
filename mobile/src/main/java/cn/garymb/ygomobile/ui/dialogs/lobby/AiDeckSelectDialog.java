package cn.garymb.ygomobile.ui.dialogs.lobby;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.utils.AiDeckUtil;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.OverlayHost;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.SafeToast;

/** 大厅 “/ai” 人机卡组选择弹窗：首项为“随机-不指定”，其余显示 bot.conf 人机名；确定后回调卡组名（空串表示随机）。 */
class AiDeckSelectDialog {

    interface OnDeckSelectedListener {
        void onDeckSelected(String deckName);
    }

    private static final int DIALOG_WIDTH_DP = 240;
    private static final int DIALOG_HEIGHT_DP = 300;
    /** 拖拽位置记忆的 dialog id（overlay 路径不写不读，仅 PopupWindow 回退路径用） */
    private static final String DIALOG_ID = "ai_deck_select_dialog";

    private final Context context;
    private PopupWindow popupWindow;
    private DraggablePopupHelper draggableHelper;
    /** 同窗 overlay 宿主与容器（非空 = 正以父窗最顶层子视图呈现，不占用独立窗口） */
    private OverlayHost overlayHost;
    private View overlayContainer;
    private SimpleListAdapter adapter;
    private Button btnOk;
    /** 传入的原始顺序（已按禁卡表过滤），重排始终以此为基准，取消收藏即回原位 */
    private final List<AiDeckUtil.AiDeckOption> baseOptions = new ArrayList<>();
    /** 当前显示顺序：收藏项置顶，收藏项与其余项各自保持传入的原始顺序 */
    private final List<AiDeckUtil.AiDeckOption> options = new ArrayList<>();
    private OnDeckSelectedListener listener;
    /** 当前选中条目：重排后按对象找回新下标，避免选中位置漂移 */
    private AiDeckUtil.AiDeckOption selectedOption;

    AiDeckSelectDialog(Context context) {
        this.context = context;
    }

    void setOnDeckSelectedListener(OnDeckSelectedListener listener) {
        this.listener = listener;
    }

    void show(View anchorView, List<AiDeckUtil.AiDeckOption> deckOptions, String banlistName) {
        showInternal(anchorView, null, deckOptions, banlistName);
    }

    /**
     * 以父窗同窗 overlay 显示（父窗为 {@link OverlayHost}，如玩家等待界面自带的铺满整屏 PopupWindow）：
     * 与父窗同窗、挂成其包装层最后一个子视图，故恒在父窗面板与聊天行之上；全屏容器吃掉面板外
     * 触摸（显示期间父窗控件不可点），仍可按住拖动，每次打开回默认居中（拖拽位置不跨次记忆）。
     * <p>父窗未在显/包装层不可用时内部退回独立 PopupWindow 路径（无需再调 {@link #show}）。
     */
    void showAsOverlay(OverlayHost host, View anchorView, List<AiDeckUtil.AiDeckOption> deckOptions,
                       String banlistName) {
        showInternal(anchorView, host, deckOptions, banlistName);
    }

    private void showInternal(View anchorView, OverlayHost host,
                              List<AiDeckUtil.AiDeckOption> deckOptions, String banlistName) {
        View contentView = prepareContentView(deckOptions, banlistName);

        float density = context.getResources().getDisplayMetrics().density;
        int width = (int) (DIALOG_WIDTH_DP * density);
        int height = (int) (DIALOG_HEIGHT_DP * density);

        if (host != null) {
            // 同窗 overlay：拖拽层（限宽/居中/可拖，位置不跨次记忆）+ 全屏容器（吃掉面板外触摸）
            View dragLayer = new DraggablePopupHelper(context, DIALOG_ID)
                    .createDraggableOverlay(contentView, width, height, host.getWrapper());
            FrameLayout box = new FrameLayout(context);
            box.setClickable(true);
            box.setFocusable(true);
            box.addView(dragLayer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (host.addOverlayChild(box, ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START)) {
                overlayHost = host;
                overlayContainer = box;
                return;
            }
            // 父窗包装层不可用：把内容从拖拽层拆下退回 PopupWindow（弹窗内容不能有父视图）
            if (contentView.getParent() instanceof ViewGroup) {
                ((ViewGroup) contentView.getParent()).removeView(contentView);
            }
        }

        popupWindow = new PopupWindow(contentView, width, height, true);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);

        draggableHelper = new DraggablePopupHelper(context, DIALOG_ID);
        draggableHelper.setupDraggablePopup(popupWindow, contentView, width, height);
        draggableHelper.showPopup(popupWindow, anchorView, Gravity.CENTER, 0, 0);
    }

    /** 构建选择窗内容：每次显示都重建全新视图，并按当前收藏记录重排列表 */
    private View prepareContentView(List<AiDeckUtil.AiDeckOption> deckOptions, String banlistName) {
        dismiss();
        baseOptions.clear();
        if (deckOptions != null) baseOptions.addAll(deckOptions);
        selectedOption = null;

        View contentView = LayoutInflater.from(context).inflate(R.layout.popup_window_ai_deck_select, null);
        TextView tvTitle = contentView.findViewById(R.id.tv_ai_deck_title);
        // 标题按房间禁卡表动态显示：符合<卡表名>的人机列表（N/A 表示无禁限）
        tvTitle.setText(context.getString(R.string.ai_deck_select_title,
                banlistName == null ? "N/A" : banlistName));
        ListView listView = contentView.findViewById(R.id.lv_ai_deck_list);
        btnOk = contentView.findViewById(R.id.btn_ai_deck_ok);

        // 条目左侧收藏星标：与“人机模式”列表共用同一份收藏记录，收藏项置顶；
        // 须在首次布局前启用，避免列表复用池里混用两种条目布局
        adapter = new SimpleListAdapter(context);
        adapter.setFavoriteNames(SharedPreferenceUtil.getFavoriteBotNames());
        adapter.setOnFavoriteClickListener((name, position) -> toggleFavorite(name));
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= options.size()) return;
            selectedOption = options.get(position);
            adapter.setSelectedPosition(position);
            btnOk.setEnabled(true);
        });
        btnOk.setEnabled(false);
        btnOk.setOnClickListener(v -> {
            if (selectedOption == null) return;
            String deckName = selectedOption.deckName;
            dismiss();
            if (listener != null) listener.onDeckSelected(deckName);
        });
        contentView.findViewById(R.id.btn_ai_deck_cancel).setOnClickListener(v -> dismiss());
        refreshList();
        return contentView;
    }

    void dismiss() {
        if (overlayHost != null && overlayContainer != null) {
            overlayHost.removeOverlayChild(overlayContainer);
        }
        overlayHost = null;
        overlayContainer = null;
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
        popupWindow = null;
    }

    /**
     * 收藏项置顶重建显示顺序：先收藏项、后其余，两组各自保持传入的原始顺序；
     * 取消收藏后条目自然回到它在原列表中的位置。
     */
    private void rebuildDisplayOptions() {
        Set<String> favorites = SharedPreferenceUtil.getFavoriteBotNames();
        options.clear();
        for (AiDeckUtil.AiDeckOption option : baseOptions) {
            if (favorites.contains(option.displayName)) options.add(option);
        }
        for (AiDeckUtil.AiDeckOption option : baseOptions) {
            if (!favorites.contains(option.displayName)) options.add(option);
        }
    }

    /** 按当前显示顺序刷新条目与星标态；选中项跟随条目对象，重排后仍保持选中 */
    private void refreshList() {
        rebuildDisplayOptions();
        List<String> displayNames = new ArrayList<>(options.size());
        for (AiDeckUtil.AiDeckOption option : options) displayNames.add(option.displayName);
        int selected = selectedOption == null ? -1 : options.indexOf(selectedOption);
        adapter.setDisplayState(displayNames, null, selected, null);
        if (btnOk != null) btnOk.setEnabled(selected >= 0);
    }

    /** 点星切换收藏（落 SharedPreference），重排列表并保持当前选中项；
     *  与人机模式列表同一口径用 toast 告知去向 */
    private void toggleFavorite(String name) {
        boolean favorite = !SharedPreferenceUtil.getFavoriteBotNames().contains(name);
        SharedPreferenceUtil.setBotFavorite(name, favorite);
        adapter.setFavoriteNames(SharedPreferenceUtil.getFavoriteBotNames());
        refreshList();
        // 收藏重排会把条目移出当前视口（收藏置顶 / 取消后回原位），不同时提示的话用户会
        // 以为刚操作的人机“不见了”；文案与 SingleModeDialog 人机列表保持一致
        SafeToast.show(context, context.getString(
                        favorite ? R.string.bot_favorite_added : R.string.bot_favorite_removed, name),
                Toast.LENGTH_SHORT);
    }
}
