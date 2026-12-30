package cn.garymb.ygomobile.ui.dialogs.duel;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.SparseIntArray;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.ImeDialogLift;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.data.CardSet;

/**
 * 宣言卡片对话框（移植 gframe wANCard，game.cpp L916-927）：
 * 输入框变更即刷新可宣言列表（event_handler.cpp EDITBOX_ANCARD → UpdateDeclarableList，
 * client_field.cpp L1500-1541），列表按 declare_opcodes 经 is_declarable 过滤
 * （client_field.cpp L1358-1499）；点击列表项展示卡信息（LISTBOX_ANCARD → ShowCardInfo）；
 * 确定发送卡号（BUTTON_ANCARD_OK → SetResponseI(ancard[sel])，event_handler.cpp L486-493）。
 */
public class AnnounceCardDialog {

    private static final int DIALOG_WIDTH_DP = 300;
    /** common.h：TYPE_TOKEN 0x4000（Java 侧 CardType.Token 同值） */
    private static final int TYPE_TOKEN = 0x4000;

    // common.h L387-399 宣言过滤操作码
    private static final int OPCODE_ADD = 0x40000000;
    private static final int OPCODE_SUB = 0x40000001;
    private static final int OPCODE_MUL = 0x40000002;
    private static final int OPCODE_DIV = 0x40000003;
    private static final int OPCODE_AND = 0x40000004;
    private static final int OPCODE_OR = 0x40000005;
    private static final int OPCODE_NEG = 0x40000006;
    private static final int OPCODE_NOT = 0x40000007;
    private static final int OPCODE_ISCODE = 0x40000100;
    private static final int OPCODE_ISSETCARD = 0x40000101;
    private static final int OPCODE_ISTYPE = 0x40000102;
    private static final int OPCODE_ISRACE = 0x40000103;
    private static final int OPCODE_ISATTRIBUTE = 0x40000104;

    /** card_data.h L17-23：双名卡/规则卡 second_code 映射（只判断键存在性） */
    private static final SparseIntArray SECOND_CODE = new SparseIntArray();

    static {
        SECOND_CODE.put(78734254, 17955766);  // CARD_MARINE_DOLPHIN
        SECOND_CODE.put(13857930, 17732278);  // CARD_TWINKLE_MOSS
        SECOND_CODE.put(1784686, 10000050);   // CARD_TIMAEUS
        SECOND_CODE.put(11082056, 10000060);  // CARD_CRITIAS
        SECOND_CODE.put(46232525, 10000070);  // CARD_HERMOS
    }

    public interface OnCardDeclaredListener {
        void onCardDeclared(int code);
    }

    public interface OnDismissListener {
        void onDismiss();
    }

    /** 当前正在显示的宣言卡片弹窗（去重用），由静态工厂 showAnnounceCardDialog 维护 */
    private static AnnounceCardDialog current;

    /**
     * MSG_ANNOUNCE_CARD 静态工厂（供 ShowDialogUtil.showAnnounceCardDialog 委托调用）：
     * duelclient.cpp L4034-4050 count(1)+count×opcode(4)，opcodes 供 is_declarable 过滤；
     * 确定发送卡号，缺省标题 564。
     */
    public static void showAnnounceCardDialog(YGOProActivity activity, ByteBuffer data) {
        if (data == null || data.remaining() < 1) return;
        int count = data.get() & 0xFF;
        List<Integer> opcodes = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            opcodes.add(data.getInt());
        }
        if (current != null) current.dismiss();
        AnnounceCardDialog dialog = new AnnounceCardDialog(activity);
        current = dialog;
        dialog.apart = activity.getEngine().isSingleMode;
        dialog.setTitle(selectTitleText(activity, 564, "宣言卡片"))
                .setOpcodes(opcodes)
                .setOnCardDeclaredListener(code -> activity.getEngine().sendDeclaredCard(code))
                .setOnDismissListener(() -> current = null);
        dialog.show();
    }

    /**
     * 决斗结束 / 退出对战 / 撤回瞬间关闭可能残留的宣言卡片弹窗（由 ShowDialogUtil 调用）：
     * dismiss() 内部置 closingIntentionally 走正常关闭路径，不会被误关重弹逻辑重新弹出；
     * 同时显式置 current=null，使重弹排队期的 current!=this 判定生效，彻底不再复活。
     *
     * @return 本次是否真的关闭了一个在显弹窗（撤回路径据此判断需不需按询问快照重建）
     */
    public static boolean dismissCurrent() {
        if (current == null) return false;
        current.dismiss();
        current = null;
        return true;
    }

    /**
     * 选择类标题：优先用 selectHint，消费后清零（链式访问，不导入 game 类）。
     */
    private static String selectTitleText(YGOProActivity activity, int defIndex, String defText) {
        int hint = 0;
        if (activity.getEngine() != null && activity.getEngine().getField() != null) {
            hint = activity.getEngine().getField().selectHint;
            activity.getEngine().getField().selectHint = 0;
        }
        return DataManager.get().getStringManager()
                .getSystemString(hint > 0 ? hint : defIndex, defText);
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** 公共字符串管理器：初始化后可供整个类调用（对齐 CardDetailPanel.mStringManager 惯例） */
    public final StringManager mStringManager = DataManager.get().getStringManager();

    private PopupWindow popupWindow;
    private DraggablePopupHelper draggableHelper;
    /** 对话框面板（包装层内的内容视图）：点击自身搜索框拽起键盘时由 {@link ImeDialogLift} 上移 */
    private View contentRoot;

    private String title = "宣言卡片";
    private List<Integer> opcodes = new ArrayList<>();
    private final List<Card> results = new ArrayList<>();
    private int selectedIndex = -1;

    private TextView tvTitle;
    private EditText etInput;
    private ListView lvCards;
    private Button btnOk;
    private final NameAdapter adapter = new NameAdapter();

    private OnCardDeclaredListener listener;
    private OnDismissListener dismissListener;
    /** 本次 dismiss 是否由主动关闭（点确定/新宣言替换）触发：返回键/屏幕边缘手势
     *  导致的误关（系统 PopupDecorView 对 BACK 无条件 dismiss，内容层拦不到，见
     *  DraggablePopupHelper#ignoreBackKey 结论）需保留搜索文字重新弹出，以免决斗卡住 */
    private boolean closingIntentionally;

    public AnnounceCardDialog(Context context) {
        this.context = context;
    }

    public AnnounceCardDialog setTitle(String title) {
        this.title = title;
        return this;
    }

    /** MSG_ANNOUNCE_CARD 下发的 declare_opcodes（duelclient.cpp L4037-4039） */
    public AnnounceCardDialog setOpcodes(List<Integer> opcodeList) {
        this.opcodes = opcodeList != null ? opcodeList : new ArrayList<>();
        return this;
    }

    public AnnounceCardDialog setOnCardDeclaredListener(OnCardDeclaredListener l) {
        this.listener = l;
        return this;
    }

    public AnnounceCardDialog setOnDismissListener(OnDismissListener l) {
        this.dismissListener = l;
        return this;
    }

    private void build() {
        View root = LayoutInflater.from(context).inflate(R.layout.dialog_announce_card, null);
        contentRoot = root;
        tvTitle = root.findViewById(R.id.tv_ancard_title);
        etInput = root.findViewById(R.id.et_ancard_input);
        lvCards = root.findViewById(R.id.lv_ancard);
        btnOk = root.findViewById(R.id.btn_ancard_ok);

        tvTitle.setText(title);
        btnOk.setText(mStringManager.getSystemString(1211, "确定"));
        btnOk.setEnabled(false);

        etInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateList(s == null ? "" : s.toString());
            }
        });

        lvCards.setAdapter(adapter);
        lvCards.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= results.size()) return;
            selectedIndex = position;
            adapter.notifyDataSetChanged();
            btnOk.setEnabled(true);
            showCardInfo(results.get(position));
        });

        btnOk.setOnClickListener(v -> {
            if (selectedIndex < 0 || selectedIndex >= results.size()) return;
            playButtonSound();
            Card chosen = results.get(selectedIndex);
            int code = chosen.Code;
            // 宣言回执落日志：残局「宣言后未加卡」类反馈可据此区分是应答未发（无本行）
            // 还是引擎后续处理未生效（有本行但无移动）
            Log.i("AnnounceCard", "declared code=" + code + " name=" + chosen.Name);
            // 对齐 event_handler.cpp BUTTON_ANCARD_OK L486-493：先 SetResponseI 再 HideElement，
            // 应答先于关窗离场，避免关窗触发的一连串 UI 收尾把应答吞在状态切换里
            if (listener != null) listener.onCardDeclared(code);
            dismiss();
        });

        popupWindow = new PopupWindow(root, dp(DIALOG_WIDTH_DP),
                ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(true);
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);
        // 输入法弹出时让本弹窗窗口被压缩、内容随之上移，露出搜索框 et_ancard_input 与结果以便正常输入
        // （ADJUST_NOTHING 会把键盘压在全屏弹窗后面，看不见键盘、无法输入，用户反馈）；键盘收起后由
        // DragFrameLayout.onSizeChanged 按区域重新解算 topMargin 定位，使 dialog 回到原位、不再滞留屏外。
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setOnDismissListener(() -> {
            if (closingIntentionally) {
                // 主动关闭（点确定 / 静态工厂替换）：正常回调外部监听并复位标志
                closingIntentionally = false;
                if (dismissListener != null) dismissListener.onDismiss();
                return;
            }
            // 非主动关闭 = 返回键/边缘手势误关（用户规格：不响应，宣言必须完成）：
            // 保留搜索文字重新弹出；Activity 正在销毁时不再重弹，回调外部监听收尾
            if (context instanceof android.app.Activity) {
                android.app.Activity act = (android.app.Activity) context;
                if (act.isFinishing() || act.isDestroyed()) {
                    if (dismissListener != null) dismissListener.onDismiss();
                    return;
                }
            }
            final String keepText = etInput != null ? etInput.getText().toString() : "";
            handler.post(() -> {
                // 重弹排队期间已被新的宣言弹窗替换（静态工厂重新赋值 current）：不再重弹
                if (current != this) return;
                show(null);
                // show() 重新 build() 后 etInput 已指向新视图：回填误关前的搜索文字，
                // TextWatcher 会自动按文字重新过滤可宣言列表
                if (etInput != null && !keepText.isEmpty()) {
                    etInput.setText(keepText);
                    etInput.setSelection(keepText.length());
                }
            });
        });

        draggableHelper = new DraggablePopupHelper(context, "announce_card");
        draggableHelper.setupDraggablePopup(popupWindow, root,
                dp(DIALOG_WIDTH_DP), ViewGroup.LayoutParams.WRAP_CONTENT);
        // 收缩模式：点内容左上角「▼」把手缩为与聊天输入框同高的底部横条，确认场地后点横条恢复
        DraggablePopupHelper.enableCollapse(popupWindow, tvTitle, title);
    }

    /**
     * 移植 ClientField::UpdateDeclarableList（client_field.cpp L1500-1541）：
     * 输入可解析为卡号且可宣言 → 单项结果；否则按 卡名包含 或 系列名匹配（GetSetCodes）
     * 遍历全卡库过滤，完全匹配/上次使用的卡置顶。空输入列出全部可宣言卡（CardNameContains 空串恒真）。
     */
    private void updateList(String input) {
        results.clear();
        selectedIndex = -1;
        btnOk.setEnabled(false);

        CardManager cardManager = DataManager.get().getCardManager();
        String pname = input == null ? "" : input.trim();
        int tryCode = parseVal(pname);
        if (tryCode > 0) {
            Card cd = cardManager.getAllCards().get(tryCode);
            if (cd != null && !apart && isPreReleaseTwin(cd)) {
                cd = cardManager.getAllCards().get(cd.Alias);
            }
            if (cd != null && isDeclarable(cd)) {
                results.add(cd);
                // 单结果自动选中：输入卡号后直接点「确定」即可完成宣言（确定键未选卡时禁用，
                // 玩家以为已完成而实际卡在询问，即「宣言后无卡加入、连锁图标残留」的一种成因）
                selectedIndex = 0;
                btnOk.setEnabled(true);
                adapter.notifyDataSetChanged();
                return;
            }
        }

        String lower = pname.toLowerCase(Locale.US);
        List<Long> setCodes = matchingSetCodes(lower);
        android.util.SparseArray<Card> all = cardManager.getAllCards();
        for (int i = 0; i < all.size(); i++) {
            Card cd = all.valueAt(i);
            if (isAlias(cd)) continue;
            boolean hit = matches(cd, lower, setCodes);
            for (Card twin : twinsOf(cd)) {
                hit |= matches(twin, lower, setCodes);
            }
            if (hit && isDeclarable(cd)) {
                if ((cd.Name != null && cd.Name.equals(pname)) || cd.Code == tryCode) {
                    results.add(0, cd);
                } else {
                    results.add(cd);
                }
            }
        }
        // 过滤后只剩一条：自动选中，与卡号单项分支同口径
        if (results.size() == 1) {
            selectedIndex = 0;
            btnOk.setEnabled(true);
        }
        adapter.notifyDataSetChanged();
    }

    /** 卡名包含输入文本，或属于名称包含它的系列 */
    private static boolean matches(Card cd, String lower, List<Long> setCodes) {
        if (lower.isEmpty() || cd.containsName(lower)) return true;
        for (long sc : setCodes) {
            if (cardHasSetCode(cd, sc)) return true;
        }
        return false;
    }

    /** 正式卡 -> 卡库中它的先行卡：两者是同一张卡，列表中只显示正式卡，服务器按先行卡的卡号或系列询问时也列出它 */
    private Map<Integer, List<Card>> twins;

    /** 残局：脚本里写的可能是任一个卡号，本机引擎视为两张卡，故两个都列出，由玩家选 */
    private boolean apart;

    /** 不列出的同名卡 */
    private boolean isAlias(Card cd) {
        return cd.Alias != 0 && !(apart && isPreReleaseTwin(cd));
    }

    private List<Card> twinsOf(Card cd) {
        if (apart) return Collections.emptyList();
        if (twins == null) {
            twins = new HashMap<>();
            android.util.SparseArray<Card> all = DataManager.get().getCardManager().getAllCards();
            for (int code : PreReleaseCodes.get().both().keySet()) {
                Card twin = all.get(code);
                if (twin != null && isPreReleaseTwin(twin)) {
                    twins.computeIfAbsent(twin.Alias, k -> new ArrayList<>()).add(twin);
                }
            }
        }
        List<Card> result = twins.get(cd.Code);
        return result == null ? Collections.emptyList() : result;
    }

    /** 该先行卡的正式卡也在卡库中，被视为它的同名卡（见 {@link PreReleaseCodes#nameCards}） */
    private static boolean isPreReleaseTwin(Card cd) {
        return cd.Alias != 0 && PreReleaseCodes.get().officialHere(cd.Code) == cd.Alias;
    }

    /** 对齐 BufferIO::GetVal：十进制或 0x 前缀十六进制转卡号，失败返回 0 */
    private static int parseVal(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return (int) Long.parseLong(s.substring(2), 16);
            }
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 对齐 DataManager::GetSetCodes：系列名包含输入文本的所有系列代码 */
    private List<Long> matchingSetCodes(String lower) {
        List<Long> codes = new ArrayList<>();
        if (lower.isEmpty()) return codes;
        for (CardSet set : mStringManager.getCardSets()) {
            String name = set.getName();
            if (name != null && name.toLowerCase(Locale.US).contains(lower)) {
                codes.add(set.getCode());
            }
        }
        return codes;
    }

    /**
     * 移植 is_declarable（client_field.cpp L1358-1499）：操作码栈求值，
     * 结果必须为单个非零值；TOKEN 卡（Java 侧无 rule_code 字段，仅判 TOKEN）
     * 须出现在 second_code 映射中才可宣言。
     */
    private boolean isDeclarable(Card cd) {
        if (isAlias(cd)) return false;
        if (fitsOpcodes(cd)) return true;
        for (Card twin : twinsOf(cd)) {
            if (fitsOpcodes(twin)) return true;
        }
        return false;
    }

    private boolean fitsOpcodes(Card cd) {
        Deque<Integer> stack = new ArrayDeque<>();
        for (int op : opcodes) {
            switch (op) {
                case OPCODE_ADD: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(lhs + rhs);
                    }
                    break;
                }
                case OPCODE_SUB: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(lhs - rhs);
                    }
                    break;
                }
                case OPCODE_MUL: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(lhs * rhs);
                    }
                    break;
                }
                case OPCODE_DIV: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(rhs != 0 ? lhs / rhs : 0);
                    }
                    break;
                }
                case OPCODE_AND: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(lhs != 0 && rhs != 0 ? 1 : 0);
                    }
                    break;
                }
                case OPCODE_OR: {
                    if (stack.size() >= 2) {
                        int rhs = stack.pop();
                        int lhs = stack.pop();
                        stack.push(lhs != 0 || rhs != 0 ? 1 : 0);
                    }
                    break;
                }
                case OPCODE_NEG: {
                    if (stack.size() >= 1) {
                        stack.push(-stack.pop());
                    }
                    break;
                }
                case OPCODE_NOT: {
                    if (stack.size() >= 1) {
                        stack.push(stack.pop() == 0 ? 1 : 0);
                    }
                    break;
                }
                case OPCODE_ISCODE: {
                    if (stack.size() >= 1) {
                        int code = stack.pop();
                        stack.push(cd.Code == code ? 1 : 0);
                    }
                    break;
                }
                case OPCODE_ISSETCARD: {
                    if (stack.size() >= 1) {
                        long setCode = stack.pop() & 0xffffffffL;
                        stack.push(cardHasSetCode(cd, setCode) ? 1 : 0);
                    }
                    break;
                }
                case OPCODE_ISTYPE: {
                    if (stack.size() >= 1) {
                        int val = stack.pop();
                        stack.push((int) (cd.Type & val));
                    }
                    break;
                }
                case OPCODE_ISRACE: {
                    if (stack.size() >= 1) {
                        int race = stack.pop();
                        stack.push((int) (cd.Race & race));
                    }
                    break;
                }
                case OPCODE_ISATTRIBUTE: {
                    if (stack.size() >= 1) {
                        int attribute = stack.pop();
                        stack.push((int) (cd.Attribute & attribute));
                    }
                    break;
                }
                default: {
                    stack.push(op);
                    break;
                }
            }
        }
        Integer top = stack.peek();
        if (stack.size() != 1 || top == null || top == 0) return false;
        if (SECOND_CODE.indexOfKey(cd.Code) < 0 && (cd.Type & TYPE_TOKEN) != 0) {
            return false;
        }
        return true;
    }

    /** 对齐 card_data.h check_setcode：跳过为 0 的系列槽位 */
    private static boolean cardHasSetCode(Card card, long value) {
        long settype = value & 0x0fffL;
        long setsubtype = value & 0xf000L;
        for (long x : card.getSetCode()) {
            if (x == 0) continue;
            if ((x & 0x0fffL) == settype && (x & setsubtype) == setsubtype) {
                return true;
            }
        }
        return false;
    }

    /** 对齐 LISTBOX_ANCARD（event_handler.cpp L1022-1028）：选中项展示卡信息 */
    private void showCardInfo(Card card) {
        if (context instanceof YGOProActivity) {
            ((YGOProActivity) context).getCardDetailPanel().showCard(card);
        }
    }

    /** 弹窗出现提示音（对齐 C++ Game::PopupElement → SoundManager::PlayDialogSound：wANCard → QUESTION） */
    private void playQuestionSound() {
        if (context instanceof YGOProActivity) {
            SoundManager sm = ((YGOProActivity) context).getSoundManager();
            if (sm != null) sm.playSoundEffect(SoundManager.SFX.QUESTION);
        }
    }

    private void playButtonSound() {
        if (context instanceof YGOProActivity) {
            SoundManager sm = ((YGOProActivity) context).getSoundManager();
            if (sm != null) sm.playSoundEffect(SoundManager.SFX.BUTTON);
        }
    }

    private int dp(int value) {
        return (int) context.getResources().getDisplayMetrics().density * value;
    }

    private class NameAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return results.size();
        }

        @Override
        public Card getItem(int position) {
            return results.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv;
            if (convertView == null) {
                tv = new TextView(context);
                tv.setTextSize(12);
                tv.setSingleLine(true);
                tv.setPadding(dp(8), dp(4), dp(8), dp(4));
            } else {
                tv = (TextView) convertView;
            }
            tv.setText(results.get(position).Name);
            if (position == selectedIndex) {
                tv.setBackgroundResource(R.color.ygopro_line_color);
                tv.setTextColor(ContextCompat.getColor(context, R.color.colorNavy));
            } else {
                tv.setBackgroundResource(android.R.color.transparent);
                tv.setTextColor(Color.WHITE);
            }
            return tv;
        }
    }

    public void show() {
        show(null);
    }

    public void show(View anchorView) {
        build();
        if (popupWindow == null) return;
        Runnable showAction = () -> {
            if (popupWindow == null || popupWindow.isShowing()) return;
            View anchor = anchorView;
            if (anchor == null && context instanceof android.app.Activity) {
                android.app.Activity act = (android.app.Activity) context;
                if (!act.isFinishing() && !act.isDestroyed()) {
                    anchor = act.getWindow().getDecorView();
                }
            }
            if (anchor == null || anchor.getWindowToken() == null) return;
            // 对齐 duelclient.cpp：弹窗前先执行一次 UpdateDeclarableList（空输入列出全部可宣言卡）
            updateList(etInput.getText().toString());
            // 竖屏：弹窗居中到 layout_game_right（下方 2/3 决斗场区域）而非整屏（用户规格）
            DraggablePopupHelper.centerPopupInRegion(popupWindow,
                    context instanceof YGOProActivity
                            ? ((YGOProActivity) context).findViewById(R.id.layout_game_right) : null);
            try {
                if (draggableHelper != null) {
                    draggableHelper.showPopup(popupWindow, anchor);
                } else {
                    popupWindow.showAtLocation(anchor, Gravity.CENTER, 0, 0);
                }
                // 输入法抬升只由本弹窗自己的搜索框驱动（ImeDialogLift）：含输入框的弹窗不再
                // 登记 ImePopupAdjuster——那套的「收缩窗口 + 内容贴底 + 必要时重建窗口」与
                // 本工具按键盘几何上移叠加会把弹窗停在底部、窗口重建与关闭竞争还会残留窗口，
                // 且窗口收缩会把搜索框压成 0 高（用户反馈）
                ImeDialogLift.attach(popupWindow, contentRoot);
                playQuestionSound();   // 宣言窗弹出响 question 音（对齐 PlayDialogSound）
            } catch (Exception e) {
                // Token expired or window already showing
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showAction.run();
        } else {
            handler.post(showAction);
        }
    }

    public void dismiss() {
        if (popupWindow != null && popupWindow.isShowing()) {
            try {
                // 主动关闭：置标志让 OnDismissListener 走正常回调而非误关重弹
                closingIntentionally = true;
                popupWindow.dismiss();
            } catch (Exception e) {
                closingIntentionally = false;
            }
        }
    }

    public boolean isShowing() {
        return popupWindow != null && popupWindow.isShowing();
    }
}