package cn.garymb.ygomobile.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 设计尺寸等比缩放容器：子视图恒按 XML 里写的设计尺寸测量，可用宽度不足时把整块内容等比缩到可用宽度再绘制，
 * 使内部按固定 dp 排布的贴图与文字在任何屏幕显示大小下都不会被单独挤压错位；宽度够用时缩放为 1，原样左对齐。
 * 按单子视图使用：子视图不吃 margin，统一贴左上角。
 */
public class UniformScaleLayout extends FrameLayout {

    /** 当前缩放系数，1 表示按设计尺寸原样绘制 */
    private float mScale = 1f;

    public UniformScaleLayout(Context context) {
        this(context, null);
    }

    public UniformScaleLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public UniformScaleLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final int widthMode = View.MeasureSpec.getMode(widthMeasureSpec);
        final int availableWidth = View.MeasureSpec.getSize(widthMeasureSpec);
        int designWidth = 0;
        int designHeight = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int childWidth = child.getLayoutParams().width;
            int childHeight = child.getLayoutParams().height;
            // 设计尺寸用 EXACTLY：wrap_content 在这里会被可用宽度带跑，正是要避免的挤压来源
            int childWidthSpec = childWidth >= 0
                    ? View.MeasureSpec.makeMeasureSpec(childWidth, View.MeasureSpec.EXACTLY)
                    : View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.AT_MOST);
            int childHeightSpec = childHeight >= 0
                    ? View.MeasureSpec.makeMeasureSpec(childHeight, View.MeasureSpec.EXACTLY)
                    : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            child.measure(childWidthSpec, childHeightSpec);
            designWidth = Math.max(designWidth, child.getMeasuredWidth());
            designHeight = Math.max(designHeight, child.getMeasuredHeight());
        }
        mScale = (widthMode != View.MeasureSpec.UNSPECIFIED && designWidth > availableWidth && availableWidth > 0)
                ? availableWidth / (float) designWidth : 1f;
        setMeasuredDimension(
                resolveSize(Math.round(designWidth * mScale), widthMeasureSpec),
                resolveSize(Math.round(designHeight * mScale), heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            // 子视图始终按设计尺寸摆放，缩放只作用在绘制阶段，以左上角为基准整体等比，贴图与文字不会互相错位
            child.layout(0, 0, child.getMeasuredWidth(), child.getMeasuredHeight());
            child.setPivotX(0f);
            child.setPivotY(0f);
            child.setScaleX(mScale);
            child.setScaleY(mScale);
        }
    }
}
