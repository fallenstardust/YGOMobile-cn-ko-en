package cn.garymb.ygomobile.render.card;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.Animation;
import android.view.animation.LinearInterpolator;
import android.view.animation.RotateAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.field.TextureLoader;

/**
 * 列表卡片的连锁/对象角标（用户规格）：CardSelectDialog / CardDisplayDialog 里查看场上、墓地、
 * 除外区、卡组中的卡时，把原本只能长按进 cardtip 才能读到的通讯信息（「在连锁%d发动」/
 * 「被连锁%d的[%s]选择为对象」，见 {@link CardStatusTipHelper#buildStatusText}）直接以贴图形式
 * 摊在卡面角上：
 * <ul>
 * <li>左下角 = 连锁贴图（chain.png，与场上 {@code CardOverlayRenderer.drawChainIcons} 同款
 * number.png 序号，自旋周期同 {@code FieldGeometry.actSpinDegrees} 的 5240ms/圈）；该连锁开始
 * 处理（ChainInfo.solved 置位，duelclient.cpp MSG_CHAIN_SOLVING 闪烁终态）或整段连锁结束
 * （chains.clear）时即时移除；</li>
 * <li>右下角 = 连锁对象贴图（chaintarget.png，场上 is_showchaintarget 同款）底上居中嵌一枚
 * 发动链卡的缩小卡图，直观回答「被哪张卡取为对象」。</li>
 * </ul>
 * 判据与 cardtip 文字完全同源：逐条遍历 field.chains，遇 solved 即停（对齐 drawing.cpp L879-881
 * 的 break），链卡按 ClientCard 引用等值命中（resolveLiveCard 解析出的场上实时卡）。
 * <p>实例由弹窗在 build() 时创建并登记（同一引擎消息可能拉起多个弹窗），dismiss 时
 * {@link #release()} 摘除；连锁事件到达时引擎侧调 {@link #refreshAllVisible()}，全部在显示
 * 的弹窗按各自注册的刷新钩子重绑所有槽位（钩子内自行解析槽位→实时卡再回 {@link #bindSlot}）。
 */
public final class CardChainBadgeHelper {

    /** 自旋一圈时长：对齐 FieldGeometry.actSpinDegrees（0.02 rad/帧@60fps → 2π/0.02≈314帧≈5240ms） */
    private static final long SPIN_DURATION_MS = 5240L;
    /** 角标边长相对卡宽：场上 vSymbol 为 0.7 倍卡宽，列表卡面小得多，收小到 0.4 避免糊住卡图主体 */
    private static final float BADGE_SIZE_RATIO = 0.40f;
    /** 连锁序号相对连锁贴图：对齐 drawing.cpp L893 it.setScale(0.6f) */
    private static final float NUM_SCALE = 0.60f;
    /** 链卡小图相对对象贴图边长：嵌在贴图中央，留边使对象贴图为可见底框 */
    private static final float MINI_RATIO = 0.60f;
    /** 单角最多并排角标数（同卡被多链指到/同卡多段发动的极端连锁），超出截断 */
    private static final int MAX_BADGES_PER_CORNER = 3;
    /** 角标与卡角的内边距（dp） */
    private static final int BADGE_EDGE_DP = 2;
    /** 同角多枚角标的叠压比例（用户规格）：被多张卡取对象时横排逐枚铺开，
     *  后一枚压住前一枚的 1/3 宽（marginStart=-size/3，与询问窗卡图堆栈同式，
     *  LinearLayout 子视图序天然使后追加者盖在上层） */
    private static final float BADGE_OVERLAP_FRACTION = 1f / 3f;
    /** 场上连锁贴图绘制 alpha（对齐 drawChainIcons 的 0.92f） */
    private static final float CHAIN_ALPHA = 0.92f;

    // number.png 网格单元 UV（对齐 materials.cpp vChainNum 0.19375×0.2421875，5 列）：
    // 单元 i（0 起）即连锁 i+1 的数字，与 drawChainIcons 的取格完全同式
    private static final float CHAIN_NUM_U_CELL = 0.19375f;
    private static final float CHAIN_NUM_V_CELL = 0.2421875f;
    private static final int CHAIN_NUM_COLS = 5;

    /** 已登记的弹窗助手（主线程增删；refreshAllVisible 可能来自引擎线程， iterate 走快照） */
    private static final ArrayList<CardChainBadgeHelper> INSTANCES = new ArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // 皮肤贴图静态缓存（TextureLoader 常驻缓存的引用，不复制不回收）
    private static Bitmap sChainTex;
    private static Bitmap sChainTargetTex;
    /** chaintarget.png 按不透明包围盒裁剪后的缓存：原图 34×34 仅 (4,2)-(30,28) 不透明，
     *  四周透明边使同框显示时比几乎满幅的 chain.png 小一圈（用户反馈），裁掉后实体铺满角标框，
     *  可见高度与连锁旋转图形一致 */
    private static Bitmap sChainTargetCropped;
    /** number.png 单元格裁剪缓存：key = 连锁序（0 起 = 连锁号-1） */
    private static final Map<Integer, Bitmap> sNumberCells = new ConcurrentHashMap<>();

    /** 与 CardStatusTipHelper.MAX_SLOTS 同值：两弹窗槽位均为 5，留公共上限防越界 */
    private static final int MAX_SLOTS = 16;

    private final Context context;
    private final ImageLoader imageLoader;
    private final float density;

    private final FrameLayout[] wrappers = new FrameLayout[MAX_SLOTS];
    /** 左下角连锁角标横排（左对齐、贴卡底） */
    private final LinearLayout[] chainBoxes = new LinearLayout[MAX_SLOTS];
    /** 右下角对象角标横排（右对齐、贴卡底） */
    private final LinearLayout[] targetBoxes = new LinearLayout[MAX_SLOTS];
    /** 上次绑定的场与实时卡：布局完成后的补绑复用同一参数 */
    private final GameField[] boundFields = new GameField[MAX_SLOTS];
    private final ClientCard[] boundCards = new ClientCard[MAX_SLOTS];
    /** 首绑时包装层尚未完成布局（宽 0），已排一次布局后补绑，防叠投 */
    private final boolean[] rebindPending = new boolean[MAX_SLOTS];

    /** 弹窗注册的整列刷新钩子（主线程）：连锁事件到达时经 refreshAllVisible 回调 */
    private Runnable allRefresher;
    private boolean released;

    public CardChainBadgeHelper(Context context, ImageLoader imageLoader) {
        this.context = context;
        this.imageLoader = imageLoader;
        this.density = context.getResources().getDisplayMetrics().density;
        synchronized (INSTANCES) {
            INSTANCES.add(this);
        }
    }

    /** 注册整列刷新钩子（弹窗在其中逐槽解析实时卡并回 bindSlot） */
    public void setAllRefresher(Runnable refresher) {
        this.allRefresher = refresher;
    }

    /**
     * 连锁状态变化（MSG_CHAINED / MSG_BECOME_TARGET / MSG_CHAIN_SOLVING / MSG_CHAIN_END 等）
     * 时由引擎侧调用：可跨线程，内部转主线程逐个刷新仍在登记的弹窗
     */
    public static void refreshAllVisible() {
        MAIN.post(() -> {
            ArrayList<CardChainBadgeHelper> snapshot;
            synchronized (INSTANCES) {
                snapshot = new ArrayList<>(INSTANCES);
            }
            for (CardChainBadgeHelper h : snapshot) {
                if (h.released || h.allRefresher == null) continue;
                h.allRefresher.run();
            }
        });
    }

    /**
     * 把槽位卡图包进 FrameLayout 并在其上挂两个角标容器，返回包装层。
     * 弹窗把 {@code CardStatusTipHelper.attach} 的锚改传包装层，按下动画（下沉/缩放/变暗）
     * 才能带着角标一起走；角标本身不可点，触摸仍按原路径落卡图。
     * 重复调用（弹窗 rebuild）返回既有包装层。
     */
    public View attachSlot(int slot, ImageView iv) {
        if (iv == null || slot < 0 || slot >= MAX_SLOTS) return iv;
        if (wrappers[slot] != null && wrappers[slot].getChildAt(0) == iv) {
            return wrappers[slot];
        }
        ViewParent parent = iv.getParent();
        if (!(parent instanceof ViewGroup)) return iv;
        ViewGroup vg = (ViewGroup) parent;
        int index = vg.indexOfChild(iv);
        if (index < 0) return iv;
        ViewGroup.LayoutParams old = iv.getLayoutParams();
        int topMargin = 0;
        if (old instanceof ViewGroup.MarginLayoutParams) {
            topMargin = ((ViewGroup.MarginLayoutParams) old).topMargin;
        }
        FrameLayout wrap = new FrameLayout(context);
        // 宽随槽（槽宽已被弹窗钉成卡宽），高 wrap 跟卡图：applySlotSizes 之后仍只改
        // iv 自身的 FrameLayout.LayoutParams 宽高，包装层自然跟随
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = topMargin;
        wrap.setLayoutParams(wlp);
        vg.removeViewAt(index);
        vg.addView(wrap, index);
        iv.setLayoutParams(new FrameLayout.LayoutParams(
                old != null ? old.width : ViewGroup.LayoutParams.MATCH_PARENT,
                old != null ? old.height : ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(iv);

        LinearLayout chainBox = new LinearLayout(context);
        chainBox.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        int edge = dp(BADGE_EDGE_DP);
        clp.leftMargin = edge;
        clp.bottomMargin = edge;
        chainBox.setLayoutParams(clp);
        chainBox.setVisibility(View.GONE);
        wrap.addView(chainBox);

        LinearLayout targetBox = new LinearLayout(context);
        targetBox.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        tlp.rightMargin = edge;
        // 用户规格：对象贴图底边与列表中卡图底边齐平（不像左侧连锁框那样留内边距）
        tlp.bottomMargin = 0;
        targetBox.setLayoutParams(tlp);
        targetBox.setVisibility(View.GONE);
        wrap.addView(targetBox);

        wrappers[slot] = wrap;
        chainBoxes[slot] = chainBox;
        targetBoxes[slot] = targetBox;
        return wrap;
    }

    /** 弹窗逐槽刷新时绑定：liveCard 为该槽解析出的场上实时卡（null = 无对应在场卡，清角标） */
    public void bindSlot(int slot, GameField field, ClientCard liveCard) {
        if (slot < 0 || slot >= MAX_SLOTS || released || chainBoxes[slot] == null) return;
        boundFields[slot] = field;
        boundCards[slot] = liveCard;
        // 新的显式绑定重置补绑旗：本轮若仍未测量至多再 post 一次，不会自行循环
        rebindPending[slot] = false;
        doBind(slot);
    }

    /** 槽位隐藏/无卡（空槽 GONE）时清角标并停自旋动画 */
    public void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_SLOTS) return;
        boundFields[slot] = null;
        boundCards[slot] = null;
        if (chainBoxes[slot] != null) {
            resetBox(chainBoxes[slot]);
            resetBox(targetBoxes[slot]);
        }
    }

    /** 弹窗 dismiss（含决斗退出统一收口）：清全部角标、取消登记；钩子与视图随后整体弃用 */
    public void release() {
        if (released) return;
        released = true;
        allRefresher = null;
        for (int i = 0; i < MAX_SLOTS; i++) {
            clearSlot(i);
            wrappers[i] = null;
        }
        synchronized (INSTANCES) {
            INSTANCES.remove(this);
        }
    }

    private void doBind(int slot) {
        LinearLayout chainBox = chainBoxes[slot];
        LinearLayout targetBox = targetBoxes[slot];
        FrameLayout wrap = wrappers[slot];
        if (chainBox == null || wrap == null) return;
        resetBox(chainBox);
        resetBox(targetBox);
        GameField field = boundFields[slot];
        ClientCard card = boundCards[slot];
        if (field == null || field.chains == null || field.chains.isEmpty() || card == null) {
            return;
        }
        int cardW = wrap.getWidth();
        if (cardW <= 0) cardW = wrap.getMeasuredWidth();
        if (cardW <= 0) {
            // build 阶段（show 前）尚未测量：布局完成后补绑一次（每次显式 bind 至多一次，
            // 槽位始终不可见时不循环叠投），按真实卡宽出角标
            if (!rebindPending[slot]) {
                rebindPending[slot] = true;
                wrap.post(() -> doBind(slot));
            }
            return;
        }
        rebindPending[slot] = false;
        int size = Math.max(dp(18), Math.round(cardW * BADGE_SIZE_RATIO));
        // 逐链比对（cardtip 文字同源），遇 solved 即停：该链处理起、其序号起的全部角标即时消失
        int chainCount = 0;
        int targetCount = 0;
        for (int i = 0; i < field.chains.size(); i++) {
            GameField.ChainInfo ch = field.chains.get(i);
            if (ch == null) continue;
            if (ch.solved) break;
            if (card == ch.chainCard && chainCount < MAX_BADGES_PER_CORNER) {
                chainBox.addView(makeChainBadge(i, size, chainCount));
                chainCount++;
            }
            if (ch.chainCard != null && ch.targets != null
                    && ch.targets.contains(card) && targetCount < MAX_BADGES_PER_CORNER) {
                targetBox.addView(makeTargetBadge(ch, size, targetCount));
                targetCount++;
            }
        }
        chainBox.setVisibility(chainCount > 0 ? View.VISIBLE : View.GONE);
        targetBox.setVisibility(targetCount > 0 ? View.VISIBLE : View.GONE);
    }

    /** 左下角连锁角标：chain.png 底（无限自旋）+ number.png 序号（居中不自旋，同场上分工） */
    private View makeChainBadge(int chainIndex, int size, int order) {
        FrameLayout badge = new FrameLayout(context);
        badge.setLayoutParams(boxBadgeLp(size, order));
        badge.setClickable(false);
        badge.setLongClickable(false);
        Bitmap chain = obtainChainTex();
        if (chain != null && !chain.isRecycled()) {
            ImageView icon = new ImageView(context);
            icon.setImageBitmap(chain);
            icon.setScaleType(ImageView.ScaleType.FIT_XY);
            icon.setAlpha(CHAIN_ALPHA);
            icon.setClickable(false);
            badge.addView(icon, new FrameLayout.LayoutParams(size, size));
            // 多层弹窗点击置顶走 removeViewImmediate+addView 重建窗口
            //（DragFrameLayoutImpl.bringHostPopupToFront），子视图 detach 时框架会清掉
            // 正在跑的 Animation，重挂后不自愈——不重启则角标冻在最后一帧（用户反馈）：
            // 每次附加到窗口都重起自旋，覆盖首次绑定与后续置顶/重建
            icon.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    startSpin(v);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                }
            });
            startSpin(icon);
        }
        Bitmap cell = obtainNumberCell(chainIndex);
        if (cell != null && !cell.isRecycled()) {
            ImageView num = new ImageView(context);
            num.setImageBitmap(cell);
            num.setScaleType(ImageView.ScaleType.FIT_CENTER);
            num.setClickable(false);
            int ns = Math.round(size * NUM_SCALE);
            badge.addView(num, new FrameLayout.LayoutParams(ns, ns, Gravity.CENTER));
        }
        if (badge.getChildCount() == 0) {
            // 皮肤缺 chain.png/number.png 时退化为序号文字，保证连锁信息不丢
            android.widget.TextView tv = new android.widget.TextView(context);
            tv.setText(String.valueOf(chainIndex + 1));
            tv.setTextColor(0xffffff00);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f);
            badge.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
        }
        return badge;
    }

    /** 起/续连锁贴图自旋：周期对齐场上 actSpinDegrees 的 5240ms/圈，绕自身中心匀速无限转 */
    private static void startSpin(View v) {
        RotateAnimation spin = new RotateAnimation(0f, 360f,
                Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f);
        spin.setDuration(SPIN_DURATION_MS);
        spin.setInterpolator(new LinearInterpolator());
        spin.setRepeatCount(Animation.INFINITE);
        spin.setRepeatMode(Animation.RESTART);
        v.startAnimation(spin);
    }

    /** 右下角对象角标：chaintarget.png 底 + 链卡（效果发动方）小卡图居中 */
    private View makeTargetBadge(GameField.ChainInfo ch, int size, int order) {
        FrameLayout badge = new FrameLayout(context);
        badge.setLayoutParams(boxBadgeLp(size, order));
        badge.setClickable(false);
        badge.setLongClickable(false);
        Bitmap bg = obtainChainTargetTex();
        if (bg != null && !bg.isRecycled()) {
            ImageView icon = new ImageView(context);
            icon.setImageBitmap(bg);
            icon.setScaleType(ImageView.ScaleType.FIT_XY);
            icon.setClickable(false);
            badge.addView(icon, new FrameLayout.LayoutParams(size, size));
        }
        // 链卡卡码：实时卡 displayCode 优先（含翻开揭示），0 码（未公开/取不到对象实例）退链记录的 code
        int code = ch.chainCard != null ? ch.chainCard.displayCode() : 0;
        if (code == 0) code = ch.code & 0x7fffffff;
        if (code != 0 && imageLoader != null) {
            ImageView mini = new ImageView(context);
            mini.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mini.setClickable(false);
            int ms = Math.round(size * MINI_RATIO);
            badge.addView(mini, new FrameLayout.LayoutParams(ms, ms, Gravity.CENTER));
            try {
                imageLoader.bindImage(mini, code, ImageLoader.Type.small);
            } catch (Throwable t) {
                mini.setImageResource(R.drawable.unknown);
            }
        }
        return badge;
    }

    /** 角标在横排容器内的布局参数：同角多枚时按链序横排，每枚相对前一枚回退
     *  1/3 宽叠压（首枚贴边；三枚总宽 = size×(1+2×2/3) ≈ 0.93 卡宽，不铺满卡底） */
    private LinearLayout.LayoutParams boxBadgeLp(int size, int order) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        if (order > 0) lp.leftMargin = -Math.round(size * BADGE_OVERLAP_FRACTION);
        return lp;
    }

    /** 清空角标容器：递归停掉子视图动画（chain 自旋），再移除并隐藏 */
    private void resetBox(ViewGroup box) {
        if (box == null) return;
        for (int i = 0; i < box.getChildCount(); i++) {
            clearAnimRecursive(box.getChildAt(i));
        }
        box.removeAllViews();
        box.setVisibility(View.GONE);
    }

    private void clearAnimRecursive(View v) {
        v.clearAnimation();
        v.animate().cancel();
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                clearAnimRecursive(vg.getChildAt(i));
            }
        }
    }

    private static Bitmap obtainChainTex() {
        if (sChainTex == null || sChainTex.isRecycled()) {
            try {
                sChainTex = TextureLoader.get().getChainTexture();
            } catch (Throwable t) {
                return null;
            }
        }
        return sChainTex;
    }

    private static Bitmap obtainChainTargetTex() {
        if (sChainTargetCropped != null && !sChainTargetCropped.isRecycled()) {
            return sChainTargetCropped;
        }
        if (sChainTargetTex == null || sChainTargetTex.isRecycled()) {
            try {
                sChainTargetTex = TextureLoader.get().getChainTargetTexture();
            } catch (Throwable t) {
                return null;
            }
        }
        Bitmap src = sChainTargetTex;
        if (src == null || src.isRecycled()) return null;
        // 扫描 alpha 求不透明包围盒（34×34 小图，逐像素一次性成本），命中即裁剪缓存；
        // 皮肤替换后若整幅不透明则盒等于原图，裁剪为恒等不改变观感
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int[] px = new int[w * h];
            src.getPixels(px, 0, w, 0, 0, w, h);
            int minX = w, minY = h, maxX = -1, maxY = -1;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    if ((px[row + x] >>> 24) <= 10) continue;
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
            int cw = maxX - minX + 1;
            int chh = maxY - minY + 1;
            if (minX < 0 || cw <= 0 || chh <= 0) return null;
            if (minX == 0 && minY == 0 && cw == w && chh == h) {
                sChainTargetCropped = src; // 本就满幅，不另裁
            } else {
                sChainTargetCropped = Bitmap.createBitmap(src, minX, minY, cw, chh);
            }
        } catch (Throwable t) {
            return src; // 裁剪失败退回原图，角标仍可用
        }
        return sChainTargetCropped;
    }

    /** number.png 第 index 格（5 列网格，UV 与 drawChainIcons 同源）裁剪位图，缺图/越界返回 null */
    private static Bitmap obtainNumberCell(int index) {
        if (index < 0) return null;
        Bitmap cell = sNumberCells.get(index);
        if (cell != null && !cell.isRecycled()) return cell;
        Bitmap number;
        try {
            number = TextureLoader.get().getNumberTexture();
        } catch (Throwable t) {
            return null;
        }
        if (number == null || number.isRecycled()) return null;
        int w = number.getWidth();
        int h = number.getHeight();
        int cw = Math.round(w * CHAIN_NUM_U_CELL);
        int chh = Math.round(h * CHAIN_NUM_V_CELL);
        if (cw <= 0 || chh <= 0) return null;
        int col = index % CHAIN_NUM_COLS;
        int row = index / CHAIN_NUM_COLS;
        int x = Math.round(w * CHAIN_NUM_U_CELL * col);
        int y = Math.round(h * CHAIN_NUM_V_CELL * row);
        if (x + cw > w || y + chh > h) return null;
        try {
            cell = Bitmap.createBitmap(number, x, y, cw, chh);
        } catch (Throwable t) {
            return null;
        }
        sNumberCells.put(index, cell);
        return cell;
    }

    private int dp(int v) {
        return (int) (v * density + 0.5f);
    }
}
