package cn.garymb.ygomobile.render.gamefieldview;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;

/**
 * 决斗场容器控制器：驱动 GameFieldView 的 Canvas 3D 渲染，
 * 负责场地/区域/场上卡/堆叠区/双方手卡的绘制，以及选中/高亮/连锁的接口转发。
 * <p>
 * 监听统一收口：GameFieldView 的所有监听（卡片/区域点击与长按、阶段按钮、相机变化）
 * 均以本控制器自身实现注册，手势识别（GestureDetector）也由本控制器持有；
 * 长按成立后的手指移动（按住浏览逐卡切换卡片详情）同样在本处的 OnTouchListener 中驱动。
 * 业务方（GameFieldController 等）注册委托回调，全部回调调用经此中转。
 */
public class GameFieldViewController
        implements GameFieldView.OnCardClickListener, GameFieldView.OnPhaseButtonListener {

    private final GameFieldView fieldView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private GameField field;
    private GestureDetector gestureDetector;

    // === 监听委托：业务方在此注册，控制器的监听实现方法统一调用 ===
    private GameFieldView.OnCardClickListener cardClickDelegate;
    private GameFieldView.OnPhaseButtonListener phaseButtonDelegate;
    private Runnable cameraChangedDelegate;

    /**
     * 本次手势的长按已成立（按住浏览中）：后续的 ACTION_MOVE 交给视图做逐卡切换详情。
     * <p>抬手/取消不复位，只在下一次 ACTION_DOWN 复位：长按成立后同一手势的抬手可能被
     * GestureDetector 再补一个 onSingleTapUp（部分厂商 ROM 行为），那个回调在本标志复位前
     * 就会到达，若在抬手处清掉它，抬手点会重新走 handleTap——弹出命令菜单、在选卡会话里发出应答，
     * 违反“长按只查看、不把卡片选作应答对象”的用户规格（选中链的视觉跟随不在此列，
     * 长按命中时已由视图侧接管；见 {@link #onSingleTapUpForHold()}）。
     */
    private boolean detailHoldActive;

    /**
     * 相机变化内部代理：只向视图注册一次，触发时转发给可随时替换的业务委托
     */
    private final Runnable cameraChangedProxy = new Runnable() {
        @Override
        public void run() {
            Runnable r = cameraChangedDelegate;
            if (r != null) r.run();
        }
    };

    public GameFieldViewController(Activity activity) {
        fieldView = activity.findViewById(R.id.game_field_view);
        if (fieldView != null) {
            // 本控制器作为视图唯一监听者：全部回调调用经此中转
            fieldView.setCardClickListener(this);
            fieldView.setPhaseButtonListener(this);
            fieldView.setOnCameraChangedListener(cameraChangedProxy);
            setupGestureHandling(activity);
        }
    }

    /**
     * 手势识别（原 GameFieldView 内部匿名监听）迁移至此：
     * 点按/长按在本控制器识别，再回调视图拾取入口（dispatchTap/dispatchLongPress）；
     * 长按成立后的同手势移动走 {@link GameFieldView#dispatchLongPressMove} 实现按住逐卡切换卡片详情
     */
    private void setupGestureHandling(Activity activity) {
        gestureDetector = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                // 阶段按钮按下反馈：场内绘制无视图状态，由本处下发按下/抬起（button3_bg 语义）
                fieldView.dispatchPhaseButtonPressStart(e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                // 本次手势长按已成立：抬手不再走点按拾取（不弹命令菜单、不发应答；
                // 选中链已由长按改随按住卡，无需再拾取一次）
                if (onSingleTapUpForHold()) return true;
                fieldView.dispatchTap(e.getX(), e.getY());
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                // 起点命中卡片时视图已把卡片详情、状态气泡与整条选中链（外框/手卡抬升/
                // SetShowMark/展示格 overlay）都改随该卡（见 FieldTouchPicker#handleLongPress），
                // 此后按住移动逐卡跟随；起点落在卡片以外的区域（场上空格/场外）同样登记
                // 按住浏览——滑过哪张卡就出哪张卡详情，空格起点该格仍按点按口径接管
                //（清卡片选中态并铺 selfield）
                fieldView.dispatchLongPress(e.getX(), e.getY());
                detailHoldActive = true;
            }
        });
        fieldView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                // 本手势由决斗场自己接住：选中态的置位/清空交给 handleTap 的拾取结果，
                // 外部派发点（Activity / 弹窗包装层）手势落定时不再补取消（用户规格：只有
                // 点到卡片以外的其它 UI 才取消选中），也避免点手卡时先降后升的抬升抖动
                GameFieldController.notifyFieldViewDown();
                detailHoldActive = false;
                fieldView.resetLongPressHold();
            } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                // 第二指落下即结束按住浏览：多指手势不再逐卡切换详情与选中跟随（已置的选中保留）
                detailHoldActive = false;
                fieldView.resetLongPressHold();
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (detailHoldActive) {
                    // 按住浏览：换卡则切详情，同一张卡也只重申选中链跟随
                    fieldView.dispatchLongPressMove(event.getX(), event.getY());
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                fieldView.dispatchPhaseButtonPressEnd();
                // 本次按住浏览结束（detailHoldActive 留到下次按下，拦住抬手补发的 onSingleTapUp）。
                // 只清按住登记而不清选中：长按看过的卡与点过它一样保持选中，直到点了其它位置
                //（外部手势取消的归属判定见 GameFieldController#onOutsideGestureUp）
                fieldView.resetLongPressHold();
            }
            return gestureDetector.onTouchEvent(event);
        });
    }

    /**
     * 抬手点按拦截：长按已成立（本次手势处于按住浏览）时返回 true，调用方不再派发点按拾取。
     * 只在长按成立的手势中拦住这一次抬手，不干扰随后的正常点击：长按自己已把选中链改随
     * 按住卡，再走一次点按拾取只会多弹一次命令菜单/选卡应答（正是要避开的）。
     */
    private boolean onSingleTapUpForHold() {
        return detailHoldActive;
    }

    public void init(GameField field, ImageLoader imageLoader, GameFieldView.OnCardClickListener listener) {
        this.field = field;
        this.cardClickDelegate = listener;
        if (fieldView == null) return;
        fieldView.setField(field);
        fieldView.setImageLoader(imageLoader);
        if (field != null) {
            field.refreshAllCards();
        }
        fieldView.startAnimationLoop();
        fieldView.invalidate();
    }

    public void show() {
        if (field != null) {
            field.refreshAllCards();
        }
        if (fieldView != null) {
            fieldView.setVisibility(View.VISIBLE);
            fieldView.invalidate();
        }
    }

    public void hide() {
        if (fieldView != null) {
            fieldView.setVisibility(View.GONE);
        }
    }

    public void invalidate() {
        if (fieldView != null) {
            fieldView.invalidate();
        }
    }

    public void highlightField(int mask) {
        if (fieldView != null) {
            fieldView.setHighlightFieldMask(mask);
        }
    }

    public void clearHighlight() {
        if (fieldView != null) {
            fieldView.setHighlightFieldMask(0);
            fieldView.clearSelection();
        }
    }

    public void selectCard(int controler, int location, int sequence) {
        if (fieldView != null) {
            fieldView.setSelectedCard(controler, location, sequence);
        }
    }

    public void clearSelection() {
        if (fieldView != null) {
            fieldView.clearSelection();
        }
    }

    public void selectCardWithAutoClear(int controler, int location, int sequence, long clearDelayMs) {
        if (fieldView == null) return;
        fieldView.setSelectedCard(controler, location, sequence);
        mainHandler.postDelayed(() -> {
            if (fieldView != null) {
                fieldView.clearSelection();
            }
        }, clearDelayMs);
    }

    public GameFieldView getView() {
        return fieldView;
    }

    /** 场地中轴锚点屏幕坐标（阶段按钮行定位用），相机未就绪返回 null */
    public float[] projectFieldMidline() {
        return fieldView != null ? fieldView.projectFieldMidline() : null;
    }

    /** 顶部内缩像素：传入 gameTopInfo 实测高度，令对方手卡不遮挡顶部信息条（问题1） */
    public void setTopInsetPx(float px) {
        if (fieldView != null) fieldView.setTopInsetPx(px);
    }

    /** 底部内缩像素：传入聊天输入框顶边距视图底边的高度，横屏作为纵向下锚线（决斗场整体下移） */
    public void setBottomInsetPx(float px) {
        if (fieldView != null) fieldView.setBottomInsetPx(px);
    }

    /** 对方手卡屏幕上缘 y（像素）：供聊天/中央提示锚定在其正上方（问题1） */
    public float getOpponentHandTopScreenY() {
        return fieldView != null ? fieldView.getOpponentHandTopScreenY() : 0f;
    }

    // ==================== 监听注册（业务方使用） ====================

    /**
     * 注册卡片/区域点击与长按委托（视图监听已由本控制器实现，此处仅换委托）
     */
    public void setOnCardClickListener(GameFieldView.OnCardClickListener listener) {
        cardClickDelegate = listener;
    }

    /**
     * 注册相机重建委托（视图侧由 cameraChangedProxy 常驻，委托可随时替换）
     */
    public void setOnCameraChangedListener(Runnable listener) {
        cameraChangedDelegate = listener;
    }

    /**
     * 注册阶段按钮点击委托（视图监听已由本控制器实现，此处仅换委托）
     */
    public void setPhaseButtonListener(GameFieldView.OnPhaseButtonListener listener) {
        phaseButtonDelegate = listener;
    }

    // ==================== GameFieldView.OnCardClickListener（统一转发委托） ====================

    @Override
    public void onCardClick(int player, int location, int sequence, float tapX, float tapY) {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onCardClick(player, location, sequence, tapX, tapY);
    }

    @Override
    public void onZoneClick(int player, int location, int sequence, float tapX, float tapY) {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onZoneClick(player, location, sequence, tapX, tapY);
    }

    @Override
    public void onFieldBlankClick(float tapX, float tapY) {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onFieldBlankClick(tapX, tapY);
    }

    @Override
    public void onFieldLongPress(int player, int location, int sequence, float x, float y) {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onFieldLongPress(player, location, sequence, x, y);
    }

    @Override
    public void onFieldLongPressEnd() {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onFieldLongPressEnd();
    }

    @Override
    public void onContiActClick(float tapX, float tapY) {
        GameFieldView.OnCardClickListener l = cardClickDelegate;
        if (l != null) l.onContiActClick(tapX, tapY);
    }

    // ==================== GameFieldView.OnPhaseButtonListener（统一转发委托） ====================

    @Override
    public void onPhaseNextClicked() {
        GameFieldView.OnPhaseButtonListener l = phaseButtonDelegate;
        if (l != null) l.onPhaseNextClicked();
    }

    @Override
    public void onPhaseEpClicked() {
        GameFieldView.OnPhaseButtonListener l = phaseButtonDelegate;
        if (l != null) l.onPhaseEpClicked();
    }

    /** 场内阶段按钮显示状态全量下发（当前阶段/下一阶段/结束阶段） */
    public void setPhaseDisplay(boolean currentVisible, String currentLabel,
                                String nextLabel, boolean epVisible) {
        if (fieldView != null) {
            fieldView.setPhaseDisplay(currentVisible, currentLabel, nextLabel, epVisible);
        }
    }

    /** 模态对话框显示期间禁用三个阶段按钮（不可点击 + 变暗），隐藏后恢复 */
    public void setPhaseButtonsEnabled(boolean enabled) {
        if (fieldView != null) {
            fieldView.setPhaseButtonsEnabled(enabled);
        }
    }
}