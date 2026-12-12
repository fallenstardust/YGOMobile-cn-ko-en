package cn.garymb.ygomobile.ui.cards.deck;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.data.Card;

/**
 * 模拟起手弹窗：从卡组编辑页当前卡组的主卡组随机抽 5 张，在 DialogPlus 上一行横向展示；
 * 最右侧卡片之后再接一条分隔线与“第六张”槽位（未翻开时显示当前卡背并居中提示
 * “后攻抽1张卡”，点开后从主卡组剩余卡片随机换上一张并隐藏文字）。
 *
 * <p>五张起手任意一张、以及翻开后的第六张都可点击，由调用方弹卡片详情。
 * 底部两键：重抽（重新随机五张并重置第六张）与人机测试（把当前 5/6 张交给调用方
 * 以移到主卡组最开头并开一局人机对战）。</p>
 */
public class DeckOpeningHandDialog {
    /** 弹窗事件回调：卡片详情与“人机测试”都交给宿主页面处理（详情弹窗、改序落盘、开战） */
    public interface Listener {
        /**
         * 点击某一张可见卡（0..4 为起手五张，5 为已翻开的第六张）
         *
         * @param visibleCards 当前可见卡列表（翻开的第六张追加在末尾）
         * @param position     被点卡片在 visibleCards 中的下标
         */
        void onShowCardDetail(List<Card> visibleCards, int position);

        /** 点“人机测试”：pickedCards 按展示顺序排列，含已翻开的第六张（若有） */
        void onBotTest(List<Card> pickedCards);
    }

    /** 起手张数（与决斗开局初始手卡数一致） */
    private static final int HAND_SIZE = 5;
    /** 卡片标准比例 177:254，槽位高度按宽度换算 */
    private static final int CARD_ASPECT_W = 177;
    private static final int CARD_ASPECT_H = 254;

    private final Context context;
    private final ImageLoader imageLoader;
    private final Listener listener;
    /** 是否展示“人机测试”键：卡组编辑页为真；对局内卡组编辑器（DeckEditorManager）为假（对局已在进行） */
    private final boolean botTestEnabled;
    /** 打开弹窗时的主卡组快照：重抽与第六张都只在这份快照里随机 */
    private final List<Card> mainDeck;
    private final Random random = new Random();

    private final List<Card> hand = new ArrayList<>(HAND_SIZE);
    private final List<Integer> handIndices = new ArrayList<>(HAND_SIZE);
    private final List<ImageView> handViews = new ArrayList<>(HAND_SIZE);

    private DialogPlus dialog;
    private LinearLayout row;
    private View divider;
    private FrameLayout drawSlot;
    private ImageView drawImage;
    private TextView drawHint;
    /** 已翻开的第六张，未翻开为 null */
    private Card drawCard;

    private int cardW;
    private int cardH;
    /** 上一条已按之回填高度的实测卡宽：宽变（旋转/不同屏幕）时才重算，避免高度回写触发循环 */
    private int lastMeasuredCardWidth = -1;

    public DeckOpeningHandDialog(Context context, List<Card> mainDeck, ImageLoader imageLoader, Listener listener) {
        this(context, mainDeck, imageLoader, listener, true);
    }

    /**
     * @param botTestEnabled 是否展示“人机测试”键：对局内的卡组编辑器已经有一局在进行，
     *                       传 false 时只保留“重抽”（与卡组编辑页共用同一套卡面/改序预览）
     */
    public DeckOpeningHandDialog(Context context, List<Card> mainDeck, ImageLoader imageLoader,
                                 Listener listener, boolean botTestEnabled) {
        this.context = context;
        this.mainDeck = new ArrayList<>(mainDeck);
        this.imageLoader = imageLoader;
        this.listener = listener;
        this.botTestEnabled = botTestEnabled;
    }

    public boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    public void dismiss() {
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    /** 主卡组不足 5 张时只提示不弹窗（返回 false） */
    public boolean show() {
        if (mainDeck.size() < HAND_SIZE) {
            YGOUtil.show(R.string.opening_hand_too_few);
            return false;
        }
        dialog = new DialogPlus(context);
        dialog.setCanceledOnTouchOutside(true);
        // 用 setView 整体接管内容：标题/关闭键与卡片行、底部两键同在一个圆角卡片里，
        // 自排版比往 DialogPlus 共用标题栏/按钮栏上挂图标更直接可控
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_opening_hand, null);
        dialog.setView(content);
        row = content.findViewById(R.id.ll_opening_hand_cards);
        View close = content.findViewById(R.id.btn_opening_hand_close);
        if (close != null) {
            close.setOnClickListener(v -> dialog.dismiss());
        }
        createSlots();
        bindButtons(content);
        redraw();
        dialog.show();
        widenWindow();
        // 卡片宽度一律交给行内权重等分（框架保证六张含首/尾两张都不会超出右边界），
        // 本处只在布局完成后按“实际测量到的第一张卡宽”回填高度，保证 177:254 原始纵横比。
        // 不能再用“计算出的行宽”反推卡宽：行宽与弹窗内容区（含背景/内边距）一旦差几像素，
        // 居中的整行就会两头对称超出，表现为第一张与第六张被裁切。
        row.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncCardSize());
        row.post(this::syncCardSize);
        return true;
    }

    /**
     * 按实际测量到的卡宽回填高度：高度 = 宽 × 254/177。
     * 宽度始终是权重分配（0dp + weight=1），六张（含第六张槽位）在任意行宽下等分且不溢出；
     * 高度仅依赖实测宽度，因此宽高比严格为卡面原始比例。
     */
    private void syncCardSize() {
        if (handViews.isEmpty()) return;
        int width = handViews.get(0).getWidth();
        if (width <= 0 || width == lastMeasuredCardWidth) return;
        lastMeasuredCardWidth = width;
        int height = Math.round(width * CARD_ASPECT_H / (float) CARD_ASPECT_W);
        cardW = width;
        cardH = height;
        for (ImageView cardView : handViews) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) cardView.getLayoutParams();
            lp.width = 0;
            lp.weight = 1f;
            lp.height = height;
            cardView.setLayoutParams(lp);
        }
        if (divider != null && divider.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) divider.getLayoutParams();
            dlp.height = height;
            divider.setLayoutParams(dlp);
        }
        if (drawSlot != null && drawSlot.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) drawSlot.getLayoutParams();
            slp.width = 0;
            slp.weight = 1f;
            slp.height = height;
            drawSlot.setLayoutParams(slp);
        }
        if (drawCard == null) {
            loadCardBack();
        }
    }

    private void createSlots() {
        int gap = dp(2);
        for (int i = 0; i < HAND_SIZE; i++) {
            final int position = i;
            ImageView cardView = new ImageView(context);
            // FIT_CENTER：槽位宽高已按 177:254 设置，标准卡图恰好铺满；
            // 非标准尺寸的图源也不会被拉伸，始终保留自身纵横比
            cardView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cardView.setOnClickListener(v -> openDetail(position));
            // 初始占位尺寸；真实宽高由 fitCardSize 按卡面比例与行总宽精确回填
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1f);
            lp.setMarginStart(gap);
            lp.setMarginEnd(gap);
            row.addView(cardView, lp);
            handViews.add(cardView);
        }
        // 最右侧卡片之后的分隔线
        divider = new View(context);
        divider.setBackgroundColor(ContextCompat.getColor(context, R.color.holo_blue_light));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(2), dp(64));
        dlp.setMarginStart(gap);
        dlp.setMarginEnd(gap);
        row.addView(divider, dlp);

        // 第六张槽位：未翻开时贴当前卡背 + 居中文字，点开即换卡并隐藏文字
        drawSlot = new FrameLayout(context);
        drawSlot.setOnClickListener(v -> {
            if (drawCard == null) {
                revealDrawCard();
            } else {
                openDetail(HAND_SIZE);
            }
        });
        drawImage = new ImageView(context);
        // FIT_CENTER：卡背（200×290）与槽位（177×254）比例差极小，居中完整显示不裁切；
        // 翻开后的卡图与槽位同比例，同样能完整铺满
        drawImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        drawSlot.addView(drawImage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        drawHint = new TextView(context);
        drawHint.setText(R.string.opening_hand_draw_one);
        drawHint.setTextColor(Color.WHITE);
        // 8sp + 小内边距：槽位宽只有 45dp 上下，10sp 的“后攻抽1张卡”会贴边甚至被挤成多行
        drawHint.setTextSize(8f);
        drawHint.setGravity(Gravity.CENTER);
        drawHint.setShadowLayer(2f, 1f, 1f, Color.BLACK);
        drawHint.setBackgroundResource(R.drawable.button_radius_black_transparents);
        drawHint.setPadding(dp(3), dp(2), dp(3), dp(2));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        drawSlot.addView(drawHint, hlp);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(64), 1f);
        slp.setMarginStart(gap);
        slp.setMarginEnd(gap);
        row.addView(drawSlot, slp);
    }

    /** 底部两键：左“重抽”右“人机测试”，各带前置图标（图标尺寸固定，避免矢量固有尺寸撑满按钮） */
    private void bindButtons(View content) {
        Button redrawButton = content.findViewById(R.id.btn_opening_hand_redraw);
        Button botTestButton = content.findViewById(R.id.btn_opening_hand_bot);
        setButtonIcon(redrawButton, R.drawable.ic_refresh);
        if (redrawButton != null) {
            redrawButton.setOnClickListener(v -> redraw());
        }
        if (botTestButton == null) {
            return;
        }
        if (!botTestEnabled) {
            // 对局内编辑器：已有一局在进行，不提供“人机测试”；重抽键自然居中
            botTestButton.setVisibility(View.GONE);
            return;
        }
        setButtonIcon(botTestButton, R.drawable.bot);
        botTestButton.setOnClickListener(v -> {
            if (listener == null) return;
            List<Card> picked = new ArrayList<>(hand);
            if (drawCard != null) {
                picked.add(drawCard);
            }
            // 不在这里 dismiss：调用方还要做“实验室开关/卡组可写/资源检查”等门控，
            // 被拦下时保持弹窗原样，用户可继续重抽
            listener.onBotTest(picked);
        });
    }

    private void setButtonIcon(Button button, int iconRes) {
        if (button == null) return;
        Drawable icon = ContextCompat.getDrawable(context, iconRes);
        if (icon == null) return;
        // 14dp 图标 + 3dp 间隔：比“0dp+weight 占半行”时的 16dp 方案更紧凑，文案仍完整
        int size = dp(14);
        icon.setBounds(0, 0, size, size);
        button.setCompoundDrawables(icon, null, null, null);
        button.setCompoundDrawablePadding(dp(3));
        button.setGravity(Gravity.CENTER);
    }

    /** 弹窗窗口宽度：竖屏取屏宽的 88%（六张一行放得下），平板等宽屏上限 380dp */
    private void widenWindow() {
        Window window = dialog.getWindow();
        if (window == null) return;
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int width = Math.min((int) (screenWidth * 0.88f), dp(380));
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 重新随机五张起手，并把第六张槽位重置为卡背 + “后攻抽1张卡” */
    private void redraw() {
        hand.clear();
        handIndices.clear();
        List<Integer> indices = new ArrayList<>(mainDeck.size());
        for (int i = 0; i < mainDeck.size(); i++) {
            indices.add(i);
        }
        Collections.shuffle(indices, random);
        for (int i = 0; i < HAND_SIZE; i++) {
            int index = indices.get(i);
            handIndices.add(index);
            hand.add(mainDeck.get(index));
        }
        for (int i = 0; i < HAND_SIZE; i++) {
            imageLoader.bindImage(handViews.get(i), hand.get(i), ImageLoader.Type.small);
        }
        resetDrawSlot();
    }

    private void resetDrawSlot() {
        drawCard = null;
        drawImage.setImageDrawable(null);
        drawImage.setBackgroundColor(ContextCompat.getColor(context, R.color.cover_fallback_self));
        drawHint.setVisibility(View.VISIBLE);
        loadCardBack();
    }

    /** 贴当前使用的卡背（textures/cover.jpg，与决斗场内 tCover[0] 同源） */
    private void loadCardBack() {
        if (drawImage == null) return;
        File cover = new File(AppsSettings.get().getCoreSkinPath(), Constants.CORE_SKIN_COVER);
        if (!cover.exists()) return;
        int width = cardW > 0 ? cardW : dp(58);
        int height = cardH > 0 ? cardH : dp(84);
        AppsSettings.get().setImage(cover.getAbsolutePath(), width, height, drawImage);
    }

    /** 从主卡组里未进入起手的卡片中随机抽一张替换卡背，并隐藏“后攻抽1张卡” */
    private void revealDrawCard() {
        List<Integer> candidates = new ArrayList<>(mainDeck.size());
        for (int i = 0; i < mainDeck.size(); i++) {
            if (!handIndices.contains(i)) {
                candidates.add(i);
            }
        }
        if (candidates.isEmpty()) return;
        drawCard = mainDeck.get(candidates.get(random.nextInt(candidates.size())));
        drawImage.setBackgroundColor(Color.TRANSPARENT);
        imageLoader.bindImage(drawImage, drawCard, ImageLoader.Type.small);
        drawHint.setVisibility(View.GONE);
    }

    private void openDetail(int position) {
        if (listener == null) return;
        List<Card> visible = new ArrayList<>(hand);
        if (drawCard != null) {
            visible.add(drawCard);
        }
        if (position < 0 || position >= visible.size()) return;
        listener.onShowCardDetail(visible, position);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
