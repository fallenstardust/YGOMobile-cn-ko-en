package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.core.view.ScrollingView;
import androidx.core.widget.NestedScrollView;

import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.game.chat.ChatInputUI;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;
import cn.garymb.ygomobile.lite.R;

import static cn.garymb.ygomobile.utils.DraggablePopupHelperBase.DragFrameLayout;
import static cn.garymb.ygomobile.utils.DraggablePopupHelper.*;

/**
 * 弹窗全窗口包装层的具体实现叶子类（{@link DragFrameLayoutBase} 的下游）。
 *
 * <p>持有滚动/按压子视图判定、拖拽平移处理与限幅，以及重写的
 * {@code dispatchTouchEvent}（跨窗口触摸转发、点击置顶与拖拽抢占的统一入口）。
 * 运行时实际实例为声明在 {@link DraggablePopupHelperBase} 中的壳类型
 * {@code DragFrameLayout}（本类的子类），行为与原嵌套类完全一致。</p>
 */
class DragFrameLayoutImpl extends DragFrameLayoutBase {
        DragFrameLayoutImpl(Context context, SharedPreferences prefs, String dialogId) {
            super(context, prefs, dialogId);
        }

        /** 本次手势的按下点落在同窗 overlay 面板外（暗区）：整个手势只作拦截、不起拖 */
        private boolean dragBlockedForGesture;

        /**
         * 触点是否落在任一可见已布局子视图（对话框内容 / 收缩横条 / 收缩把手）内，
         * 隐藏中的不计；子视图尚未布局（宽高为 0）时视为不在内，避免误吞事件
         */
        protected boolean isTouchInsideContent(float x, float y) {
            for (int i = 0; i < getChildCount(); i++) {
                if (isTouchInView(getChildAt(i), x, y)) return true;
            }
            return false;
        }

        /**
         * 触点是否落在指定子视图的可见区域内（包装层本地坐标）。
         * <p>
         * 命中面必须与绘制面一致：拖拽平移施加在子视图 translation 上，旋转重排还会给内容设
         * 绕 pivot 的 scaleX/scaleY（见 {@code DragFrameLayoutBase#relayoutForOrientation}）。
         * 只按 getLeft()+宽高 判定会让命中面比绘制面大一圈，点在内容边缘外的场上/邻卡被误判成
         * 「在弹窗内容内」而吞掉，表现为点击偏移（用户反馈）。
         */
        protected static boolean isTouchInView(View child, float x, float y) {
            if (child == null || child.getVisibility() != VISIBLE) return false;
            if (child.getWidth() <= 0 || child.getHeight() <= 0) return false;
            float[] r = visualRectInParent(child);
            return x >= r[0] && x < r[2] && y >= r[1] && y < r[3];
        }

        /** 子视图在父容器坐标系中的可视矩形 {left, top, right, bottom}（含平移与绕 pivot 的缩放） */
        protected static float[] visualRectInParent(View child) {
            float sx = child.getScaleX();
            float sy = child.getScaleY();
            float left = child.getLeft() + child.getTranslationX() + child.getPivotX() * (1f - sx);
            float top = child.getTop() + child.getTranslationY() + child.getPivotY() * (1f - sy);
            return new float[]{left, top, left + child.getWidth() * sx, top + child.getHeight() * sy};
        }

        /**
         * 子视图的屏幕可视矩形 {left, top, right, bottom}（不可见/未布局/零缩放返回 null）。
         * 左上角取 {@link View#getLocationOnScreen(int[])}（布局基准，已含祖先与自身 scale），
         * 尺寸按自身 scale 折算，使判定面与绘制面逐像素一致。
         */
        protected static float[] visualRectOnScreen(View child) {
            if (child == null || child.getVisibility() != VISIBLE) return null;
            int w = child.getWidth();
            int h = child.getHeight();
            if (w <= 0 || h <= 0) return null;
            float sx = child.getScaleX();
            float sy = child.getScaleY();
            if (sx <= 0f || sy <= 0f) return null;
            int[] loc = new int[2];
            child.getLocationOnScreen(loc);
            return new float[]{loc[0], loc[1], loc[0] + w * sx, loc[1] + h * sy};
        }

        /** 触点是否落在收缩横条/把手上：自行消费（普通子视图点击），不参与拖拽 */
        protected boolean isTouchOnCollapseWidget(float x, float y) {
            return isTouchInView(collapseBar, x, y) || isTouchInView(collapseHandle, x, y);
        }

        /** 触点是否落在钉底子视图（等待弹窗的大厅聊天行）上：输入/点击照常，不参与拖拽 */
        protected boolean isTouchOnPinnedChild(float x, float y) {
            return pinnedChild != null && isTouchInView(pinnedChild, x, y);
        }

        /**
         * 本层内容区是否覆盖该屏幕点（跨弹窗归属判定用；含收缩横条/把手区域）。
         * <p>
         * 与 {@link #visualRectOnScreen} 同一基准（getLocationOnScreen + 布局推导的源点），
         * 不再拿 getRawX() 与布局基准的值比较：raw 属输入系统基准，弹窗窗口被移动/收缩/
         * 重建后两者会错开一个固定量（用户反馈的点击偏移）。
         */
        protected boolean containsScreenPoint(float screenX, float screenY) {
            if (!isAttachedToWindow() || getChildCount() == 0) return false;
            for (int i = 0; i < getChildCount(); i++) {
                float[] r = visualRectOnScreen(getChildAt(i));
                if (r == null) continue;
                if (screenX >= r[0] && screenX < r[2] && screenY >= r[1] && screenY < r[3]) {
                    return true;
                }
            }
            return false;
        }

        /** 由最上层往下查找触点所属的弹窗层（屏幕点），都不命中返回 null */
        protected static DragFrameLayout findTopLayerAt(float screenX, float screenY) {
            for (int i = ACTIVE_LAYERS.size() - 1; i >= 0; i--) {
                DragFrameLayout layer = ACTIVE_LAYERS.get(i);
                if (layer != null && layer.containsScreenPoint(screenX, screenY)) return layer;
            }
            return null;
        }

        /**
         * 触点是否落在 Activity 视图树的聊天输入框上（屏幕坐标判定）：决斗中显示的对话框
         * 底边可能压到输入框上沿，此时按「触点在本层内容区」由本层吞掉事件，玩家就点不到
         * 输入框、无法唤起输入法（用户规格：显示 dialog 时也要能点输入框抬键盘与输入法）。
         * 命中时本层放弃这次手势，原样交给 Activity 视图树。
         * <p>
         * 入参须为「本层布局坐标 + 本层窗口原点」推导出的屏幕点，不得直接传 getRawX()：
         * raw 属输入系统基准，窗口被移动/收缩/重建后与布局基准会错开一个固定量。
         */
        protected boolean isTouchOnChatInput(float screenX, float screenY) {
            Activity act = resolveActivity(getContext());
            if (act == null) return false;
            View chat = act.findViewById(R.id.et_chat_input);
            if (chat == null || !chat.isShown() || chat.getWidth() <= 0 || chat.getHeight() <= 0) {
                return false;
            }
            int[] loc = new int[2];
            chat.getLocationOnScreen(loc);
            return screenX >= loc[0] && screenX < loc[0] + chat.getWidth()
                    && screenY >= loc[1] && screenY < loc[1] + chat.getHeight();
        }

        /**
         * 目标是否为本层自身或本层的祖先（父窗包装层 / 祖先弹窗层）。本层若以「父窗同窗 overlay」
         * 呈现（{@link DraggablePopupHelper#createDraggableOverlay}），
         * 其铺满父窗的容器正是祖先包装层的子视图：把触摸转发给祖先会被祖先重新派发回本层，
         * 形成 overlay ⇄ 父窗包装层的无限转发递归，最终以 StackOverflow 被
         * {@link #forwardEventTo} 的 catch(Throwable) 吞掉——主线程白烧 CPU、整层点不动
         * （表现为 ANR）。命中时一律不转发，由本层自行消化。
         */
        protected boolean isForwardingCycle(View target) {
            if (target == null) return false;
            if (target == this) return true;
            for (ViewParent p = getParent(); p != null; p = p.getParent()) {
                if (p == target) return true;
            }
            return false;
        }

        /**
         * 判定本次手势的转发目标：
         * 0) 触点在本层内容区 → null（自身处理，按钮点击/拖拽照旧）；弹窗底部的是/否、
         *    确定、翻页滑块与卡片列表底排常与底部聊天输入框矩形重叠，故内容优先于输入框；
         * 1) 触点在 Activity 的聊天输入框上（且在内容区之外）→ Activity decor（弹窗压住
         *    输入框的非内容区域时点击仍直达输入框）；
         * 2) 触点在其他弹窗层内容区 → 该层（跨窗口转发，抬手后置顶）；
         * 3) 都不命中 → Activity decorView（决斗场、手卡、侧边六按钮等树内下层 UI 继续响应）
         * <p>转发目标落在本层自身或祖先（{@link #isForwardingCycle}）时一律不转发：那会被
         * 目标层重新派发回本层形成环路，改为本层消化。
         */
        protected View resolveGestureTarget(MotionEvent ev) {
            // 屏幕点一律由「本层布局坐标 + 本层窗口原点」推导，不再使用 getRawX()/getRawY()：
            // raw 属输入系统基准，窗口被移动/收缩/重建（最小化、输入法抬升、复用重显、旋转）后
            // 与布局基准会错开一个固定量，据此判定归属会把点按整体判到旁边的卡/格（用户反馈）
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            float screenX = ev.getX() + loc[0];
            float screenY = ev.getY() + loc[1];
            // 命中优先级：先弹窗内容（本层→其他在显弹窗层），后聊天输入框。旧顺序先判输入框，
            // 重叠区的点击被转给 decorView 命中输入框：一次普通点击变成“点输入框”而唤起输入法，
            // 弹窗元素自己却收不到点击（用户反馈：点击卡片列表/滑块/是/否/确定会拉起输入法）。
            // 落点在任一弹窗内容内一律归弹窗，并按用户规格（点弹窗元素=点输入框之外）强制让
            // 输入框失焦收键盘，避免残留焦点造成后续“点空白也弹键盘”的错位
            if (isTouchInsideContent(ev.getX(), ev.getY())) {
                ChatInputUI.clearChatInputFocus(resolveActivity(getContext()));
                return null;
            }
            DragFrameLayout layer = findTopLayerAt(screenX, screenY);
            if (layer == this) {
                // 屏幕基准命中本层而局部基准未命中（缩放/平移残余误差）：仍归本层处理
                ChatInputUI.clearChatInputFocus(resolveActivity(getContext()));
                return null;
            }
            if (isForwardingCycle(layer)) {
                // 命中本层所在的父窗包装层：本层的全屏容器是它的子视图，向它转发会被它重新
                // 派发回本层（overlay ⇄ 父窗包装层的转发环），故面板外触摸归本层消化
                ChatInputUI.clearChatInputFocus(resolveActivity(getContext()));
                return null;
            }
            if (layer != null) {
                // 下层弹窗元素优先于底部的聊天输入框（两层重叠且压在输入框行时同理）
                ChatInputUI.clearChatInputFocus(resolveActivity(getContext()));
                return layer;
            }
            // 不在任何弹窗内容内：转发目标若同样绕回本层（跨窗 overlay 的 passThroughTarget
            // 就是父窗包装层），不得转发，改为本层消化
            View passTarget = isForwardingCycle(passThroughTarget) ? null : passThroughTarget;
            // 落在聊天输入框上时转给 Activity 树（点击直达输入框抬键盘），否则让持有焦点的
            // 输入框失焦并收起输入法（本层接管的按下事件不经 Activity.dispatchTouchEvent，
            // 需在此补同一判定）
            if (isTouchOnChatInput(screenX, screenY)) return passTarget;
            ChatInputUI.clearFocusIfTouchedOutside(resolveActivity(getContext()), screenX, screenY);
            return passTarget;
        }

        /**
         * 把事件按屏幕坐标换算后转发给目标视图（下层弹窗包装层或 Activity decorView），
         * 使弹窗显示期间决斗场卡片、手卡公开面板的卡片、阶段按钮等仍可响应点击与拖动
         */
        protected void forwardEventTo(View target, MotionEvent ev) {
            if (target == null || !target.isAttachedToWindow()) return;
            // 源点由「本层布局坐标 + 本层屏幕原点」推导，不再用 getRawX()/getRawY()；
            // 目标端同样用布局 API 取屏幕原点，两端同基准。旧写法直接拿 raw 减目标的
            // getLocationOnScreen()：弹窗窗口被移动/收缩/重建后 raw 基与布局基会错开一个
            // 固定量，转发出去的点击就整体平移到旁边的格/手牌（用户反馈）
            int[] srcLoc = new int[2];
            getLocationOnScreen(srcLoc);
            int[] dstLoc = new int[2];
            target.getLocationOnScreen(dstLoc);
            float x = ev.getX() + srcLoc[0] - dstLoc[0];
            float y = ev.getY() + srcLoc[1] - dstLoc[1];
            forwardedX = x;
            forwardedY = y;
            MotionEvent copy = MotionEvent.obtain(ev);
            boolean isLayer = target instanceof DragFrameLayout;
            if (isLayer) ((DragFrameLayout) target).receivingForwarded = true;
            try {
                copy.setLocation(x, y);
                target.dispatchTouchEvent(copy);
            } catch (Throwable ignored) {
                // 目标窗口已销毁时忽略，不影响本弹窗交互
            } finally {
                if (isLayer) ((DragFrameLayout) target).receivingForwarded = false;
                copy.recycle();
            }
        }

        /**
         * 手势被中途打断（手指未抬起时弹窗关闭或重排）时向转发目标补发 ACTION_CANCEL，
         * 避免目标视图树残留未结束的按下状态，导致后续点击卡顿或事件错乱
         */
        protected void cancelForwardedGesture() {
            if (gestureTarget == null) return;
            View target = gestureTarget;
            gestureTarget = null;
            long downTime = forwardedDownTime;
            forwardedDownTime = 0;
            if (!target.isAttachedToWindow() || downTime == 0) return;
            MotionEvent cancel = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL, forwardedX, forwardedY, 0);
            try {
                target.dispatchTouchEvent(cancel);
            } catch (Throwable ignored) {
                // 目标已销毁时忽略
            } finally {
                cancel.recycle();
            }
        }

        /** 被点中的下层弹窗在抬手后提到最上层（post 到本次派发结束，避免派发中改窗口树） */
        protected void bringLayerToFront(View target) {
            if (!(target instanceof DragFrameLayout)) return;
            final DragFrameLayout layer = (DragFrameLayout) target;
            if (ACTIVE_LAYERS.isEmpty()
                    || ACTIVE_LAYERS.get(ACTIVE_LAYERS.size() - 1) == layer) return;
            layer.post(layer::bringHostPopupToFront);
        }

        /**
         * 把本弹窗所在窗口重排到同类型窗口的最上层：只对 PopupWindow 的 decor（PopupDecorView）
         * 做无动画的 removeViewImmediate + addView，不走 PopupWindow.dismiss，避免误触发各对话框
         * OnDismissListener 的业务清理；包装层实例与拖拽位移原样保留，位置与内容状态不丢失。
         * <p>Dialog 宿主（{@link DialogWindowHost} 承载的大厅父窗）不走本路径：它本身就是整个
         * 父窗，窗内还挂着同窗 overlay 子窗（如 P2 选卡组窗），拆掉再挂会让整棵树连同子窗一起
         * 脱离/重入窗口，焦点、输入法目标与 surface 全部重建，重则界面长时间无响应。
         */
        protected void bringHostPopupToFront() {
            PopupHost host = hostPopup;
            if (host == null || !host.isShowing() || !isAttachedToWindow()) return;
            // Dialog 宿主不做重建式置顶（窗口级重建代价见方法注释）
            if (host.isDialogHost()) return;
            View decor = getRootView();
            if (decor == this) return;
            ViewGroup.LayoutParams raw = decor.getLayoutParams();
            if (!(raw instanceof WindowManager.LayoutParams)) return;
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) raw;
            WindowManager wm = (WindowManager) getContext()
                    .getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            int animations = lp.windowAnimations;
            try {
                // 动画属性先置 0：抑制重排时的退场/入场动画，避免弹窗闪烁
                lp.windowAnimations = 0;
                wm.updateViewLayout(decor, lp);
                wm.removeViewImmediate(decor);
                wm.addView(decor, lp);
            } catch (Throwable ignored) {
                // 窗口状态异常时放弃置顶，弹窗自身仍可继续交互
                return;
            }
            // 恢复动画属性，保证之后 dismiss 仍有退场动画
            lp.windowAnimations = animations;
            try {
                wm.updateViewLayout(decor, lp);
            } catch (Throwable ignored) {
            }
        }

        protected boolean isTouchOnScrollableView(float x, float y) {
            if (getChildCount() == 0) return false;
            View contentView = getChildAt(0);
            if (contentView.getVisibility() != VISIBLE) return false;
            if (!(contentView instanceof ViewGroup)) return false;
            // 命中坐标以子视图「可视位置」为准（布局位+平移+绕 pivot 的缩放）：拖拽平移施加在子视图
            // translation 上（层自身不动），旋转重排还会给内容设 scaleX/scaleY；Android 真实派发按
            // 变换后矩阵命中子视图，预判定不计这两项会把滑块/列表的按下误判成非滚动区而抢去拖 dialog，
            // 也会把触点算到相邻子视图上（用户反馈的点击偏移）
            float sx = contentView.getScaleX();
            float sy = contentView.getScaleY();
            if (sx <= 0f || sy <= 0f) return false;
            float left = contentView.getLeft() + contentView.getTranslationX()
                    + contentView.getPivotX() * (1f - sx);
            float top = contentView.getTop() + contentView.getTranslationY()
                    + contentView.getPivotY() * (1f - sy);
            float cx = (x - left) / sx + contentView.getScrollX();
            float cy = (y - top) / sy + contentView.getScrollY();
            if (cx < 0 || cy < 0 || cx >= contentView.getWidth() || cy >= contentView.getHeight())
                return false;
            return findScrollableChild((ViewGroup) contentView, cx, cy) != null;
        }
        protected View findScrollableChild(ViewGroup parent, float x, float y) {
            for (int i = parent.getChildCount() - 1; i >= 0; i--) {
                View child = parent.getChildAt(i);
                if (!child.isShown()) continue;

                // 子视图同样按「布局位 + 平移 + 绕 pivot 缩放」把触点换算到它自己的坐标系，
                // 与 Android 真实派发（矩阵求逆）同口径，缩放态下不会命中相邻子视图
                float sx = child.getScaleX();
                float sy = child.getScaleY();
                if (sx <= 0f || sy <= 0f) continue;
                float left = child.getLeft() + child.getTranslationX()
                        + child.getPivotX() * (1f - sx);
                float top = child.getTop() + child.getTranslationY()
                        + child.getPivotY() * (1f - sy);
                float cx = (x - left) / sx + child.getScrollX();
                float cy = (y - top) / sy + child.getScrollY();

                if (cx < 0 || cy < 0 || cx >= child.getWidth() || cy >= child.getHeight()) {
                    continue;
                }

                if (child instanceof ListView) {
                    ListView lv = (ListView) child;
                    int pos = lv.pointToPosition((int) cx, (int) cy);
                    if (pos != ListView.INVALID_POSITION) {
                        return child;
                    }
                } else if (isScrollableView(child)) {
                    return child;
                }

                if (child instanceof ViewGroup) {
                    View found = findScrollableChild((ViewGroup) child, cx, cy);
                    if (found != null) return found;
                }
            }
            return null;
        }

        protected static boolean isScrollableView(View v) {
            return v instanceof AbsListView
                    || v instanceof ScrollView
                    || v instanceof HorizontalScrollView
                    || v instanceof NestedScrollView
                    || v instanceof ScrollingView
                    || v instanceof SeekBar;
        }

        /**
         * 内容子树中是否有「正在按压跟踪」的可滚动视图（滑块/列表）：预判定因缩放、
         * 旋转重排等残余坐标误差漏判时，子视图实际已接住 DOWN 并在跟踪（Android 真实
         * 派发按变换后矩阵命中），此刻绝不允许拖拽再抢走手势——否则选卡/卡片确认弹窗
         * 拖完一次横向滑块后再次按住滑块会变成拖动 dialog（用户反馈）。
         */
        protected boolean hasPressedScrollableChild() {
            return getChildCount() > 0 && findPressedScrollable(getChildAt(0));
        }

        protected static boolean findPressedScrollable(View v) {
            if (!v.isShown()) return false;
            if (isScrollableView(v) && v.isPressed()) return true;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0, n = g.getChildCount(); i < n; i++) {
                    if (findPressedScrollable(g.getChildAt(i))) return true;
                }
            }
            return false;
        }

        protected void handleDrag(MotionEvent ev) {
            // 挂着同窗 overlay 子窗时不拖本层：手势归子窗（否则父窗抢拖并给子窗补 CANCEL）
            if (!dragEnabled || overlayChildShown) return;
            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    // 同窗 overlay 的面板外区域是全屏拦截层（暗区）：按在这里的手势只作拦截，
                    // 不起拖——与 PopupWindow 路径「面板外触摸转发出去、不进拖拽」的操作体验一致
                    //（P2 选卡组、玩家等待的选卡组与 /ai 人机列表同此口径）
                    dragBlockedForGesture = overlayLayer
                            && !isTouchInsideContent(ev.getX(), ev.getY());
                    // 拖拽增量一律用本层局部坐标（基准恒一致）：只取差值，与屏幕基准无关
                    downX = ev.getX();
                    downY = ev.getY();
                    // 以当前拖拽平移量为起点，子视图随手指相对位移移动（层自身不平移）
                    startDragTX = dragTX;
                    startDragTY = dragTY;
                    dragging = false;
                    break;

                case MotionEvent.ACTION_MOVE:
                    if (dragBlockedForGesture) break;
                    if (!dragging) {
                        // 阈值可覆写：默认 8px 在高密度屏上小于手指按下的天然抖动，会把普通点击
                        // 误判为拖动并给子视图补发 CANCEL（同窗 overlay 里表现为拖一次后
                        // 分类/卡组/确定全部点不动，用户反馈）
                        float threshold = dragThresholdPx > 0f ? dragThresholdPx : DRAG_THRESHOLD;
                        if (Math.abs(ev.getX() - downX) >= threshold
                                || Math.abs(ev.getY() - downY) >= threshold) {
                            dragging = true;
                            performHapticFeedback(
                                    android.view.HapticFeedbackConstants.LONG_PRESS);
                        }
                    }
                    if (dragging) {
                        float[] clamped = clampLayerTranslation(
                                startDragTX + (ev.getX() - downX),
                                startDragTY + (ev.getY() - downY));
                        dragTX = clamped[0];
                        dragTY = clamped[1];
                        applyDragOffsetToChildren();
                    }
                    break;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragBlockedForGesture) {
                        // 本次手势起始于面板外：一直未起拖，抬手只复位状态
                        dragBlockedForGesture = false;
                        dragging = false;
                        break;
                    }
                    if (dragging) {
                        // 区域锚定弹窗不持久化拖拽偏移：下次显示/旋转都按区域重算定位，
                        // 旧方向的绝对屏幕坐标重放到新方向会把内容推到屏外；另经
                        // setDragPersistPosition(false) 的层（右上角锚定的决斗记录等）同样只留
                        // 会话内平移，全屏包装窗口不吃 showAtLocation 绝对偏移回放
                        if (centerRegionId == View.NO_ID && dragPersistsPosition) {
                            int[] finalLoc = new int[2];
                            getLocationOnScreen(finalLoc);
                            prefs.edit()
                                    .putInt(dialogId + PREF_X, finalLoc[0] + (int) dragTX)
                                    .putInt(dialogId + PREF_Y, finalLoc[1] + (int) dragTY)
                                    .apply();
                        }
                    }
                    dragging = false;
                    break;
            }
        }

        /**
         * 限定拖拽平移幅度：保证对话框内容至少保留 {@code keep} 像素在屏内。拖拽偏移一旦
         * 把内容移到屏外将无法再与其交互（询问窗丢失即死锁），因此不允许拖到不可恢复的位置。
         * 平移施加在各子视图上（层自身铺满窗口不移动），几何解算以内容子视图布局位为基准。
         */
        protected float[] clampLayerTranslation(float tx, float ty) {
            if (getChildCount() == 0 || getWidth() <= 0 || getHeight() <= 0) {
                return new float[]{tx, ty};
            }
            View content = getChildAt(0);
            if (content.getVisibility() != VISIBLE || content.getWidth() <= 0
                    || content.getHeight() <= 0) {
                return new float[]{tx, ty};
            }
            int keep = dp(getContext(), 32);
            float w = content.getWidth() * content.getScaleX();
            float h = content.getHeight() * content.getScaleY();
            float visLeft = content.getLeft() + (content.getWidth() - w) / 2f;
            float visTop = content.getTop() + (content.getHeight() - h) / 2f;
            float minTx = keep - (visLeft + w);
            float maxTx = getWidth() - keep - visLeft;
            float minTy = keep - (visTop + h);
            float maxTy = getHeight() - keep - visTop;
            return new float[]{
                    Math.max(minTx, Math.min(maxTx, tx)),
                    Math.max(minTy, Math.min(maxTy, ty))};
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            final int action = ev.getActionMasked();
            // 卡片选中态与状态气泡的取消观察（用户规格：点弹窗自身的按钮/其它弹窗/其它按钮
            // 都要取消被选中的卡）：本层接管的手势不经 Activity.dispatchTouchEvent，故在此
            // 双挂同一登记/结算——登记为「落在决斗场之外」候选，手势落定时若决斗场并未接住
            // 本次按下即取消选中（收起金色呼吸外框、手卡降回常规高度并收起气泡）；长按按住
            // 浏览产生的选中同样可被取消，但手指还按在场上时让位（例外在 onOutsideGestureUp 内）
            if (action == MotionEvent.ACTION_DOWN) {
                GameFieldController.onOutsideGestureDown();
            } else {
                GameFieldController.onOutsideGestureUp(resolveActivity(getContext()), action);
            }
            if (action == MotionEvent.ACTION_DOWN) {
                if (gestureTarget != null) {
                    // 极端情况下上一手势未收到 UP/CANCEL：先结束它再重新判定
                    cancelForwardedGesture();
                }
                // 转发进来的事件不再做归属判定，直接按本层内容处理（可点击、可拖动）
                gestureTarget = receivingForwarded ? null : resolveGestureTarget(ev);
                if (gestureTarget != null) {
                    forwardedDownTime = ev.getDownTime();
                    forwardEventTo(gestureTarget, ev);
                    // 必须消费 DOWN：窗口不消费按下事件时系统不再派发本手势后续事件，
                    // 目标将收不到 UP（点击不生效），状态位卡死还会让本弹窗按钮与拖拽失效
                    return true;
                }
            } else if (gestureTarget != null) {
                View target = gestureTarget;
                boolean ending = action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL;
                // 先复位再转发：目标可能在 UP 回调中关闭本弹窗，避免重复补发 CANCEL
                if (ending) {
                    gestureTarget = null;
                    forwardedDownTime = 0;
                }
                forwardEventTo(target, ev);
                if (action == MotionEvent.ACTION_UP) {
                    bringLayerToFront(target);
                }
                return true;
            }

            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    touchOnCollapseWidget = isTouchOnCollapseWidget(ev.getX(), ev.getY());
                    if (touchOnCollapseWidget) {
                        // 收缩横条/把手上的触点只作普通子视图点击：禁用拖拽避免移动整个包装层
                        childConsumedDown = false;
                        return super.dispatchTouchEvent(ev);
                    }
                    // 钉底子视图（等待弹窗的大厅聊天行）：只作普通子视图点击/输入，不参与拖拽，
                    // 否则在输入框上滑动选字会把面板拖走、聊天行离开窗口底缘
                    touchOnPinnedChild = isTouchOnPinnedChild(ev.getX(), ev.getY());
                    if (touchOnPinnedChild) {
                        childConsumedDown = false;
                        return super.dispatchTouchEvent(ev);
                    }
                    touchOnScrollable = isTouchOnScrollableView(ev.getX(), ev.getY());
                    if (touchOnScrollable) {
                        childConsumedDown = false;
                        return super.dispatchTouchEvent(ev);
                    }
                    // 手势独占子视图（卡片图）：按住滑动归子视图（跳卡切换详情），不得被拖窗抢占
                    // ——否则滑动超过拖窗阈值就会抢走手势并给子视图补发 CANCEL，ACTION_MOVE 丢失。
                    // 判定点用布局推导的屏幕点（与卡的 getLocationOnScreen 同基准），不用 raw
                    int[] winLoc = new int[2];
                    getLocationOnScreen(winLoc);
                    touchOnExclusiveChild = DraggablePopupHelper.isTouchOnGestureExclusiveView(
                            ev.getX() + winLoc[0], ev.getY() + winLoc[1]);
                    if (touchOnExclusiveChild) {
                        childConsumedDown = false;
                        return super.dispatchTouchEvent(ev);
                    }
                    handleDrag(ev);
                    boolean result = super.dispatchTouchEvent(ev);
                    childConsumedDown = result;
                    return result || true;

                case MotionEvent.ACTION_MOVE:
                    if (!touchOnScrollable && !touchOnCollapseWidget && !touchOnExclusiveChild
                            && !touchOnPinnedChild && hasPressedScrollableChild()) {
                        // DOWN 时预判定漏了、但可滚动子视图（滑块/列表）实际已接住并在跟踪：
                        // 改判为滚动手势交回子视图，禁止起拖 dialog
                        touchOnScrollable = true;
                        return super.dispatchTouchEvent(ev);
                    }
                    if (!touchOnScrollable && !touchOnCollapseWidget && !touchOnExclusiveChild
                            && !touchOnPinnedChild) {
                        handleDrag(ev);
                        if (dragging) {
                            if (childConsumedDown) {
                                MotionEvent cancel = MotionEvent.obtain(ev);
                                cancel.setAction(MotionEvent.ACTION_CANCEL);
                                super.dispatchTouchEvent(cancel);
                                cancel.recycle();
                            }
                            return true;
                        }
                    }
                    return super.dispatchTouchEvent(ev);

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!touchOnScrollable && !touchOnCollapseWidget && !touchOnExclusiveChild
                            && !touchOnPinnedChild) {
                        handleDrag(ev);
                    }
                    boolean upResult = super.dispatchTouchEvent(ev);
                    dragging = false;
                    touchOnScrollable = false;
                    touchOnCollapseWidget = false;
                    touchOnExclusiveChild = false;
                    touchOnPinnedChild = false;
                    childConsumedDown = false;
                    return childConsumedDown ? upResult : (upResult || true);
            }
            return super.dispatchTouchEvent(ev);
        }
}

