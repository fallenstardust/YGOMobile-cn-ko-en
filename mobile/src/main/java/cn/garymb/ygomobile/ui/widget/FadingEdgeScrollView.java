package cn.garymb.ygomobile.ui.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.widget.ScrollView;

/**
 * 带上下边缘文字虚化渐变的 ScrollView（用户规格：卡详效果文本滚动时上/下边缘文字虚化
 * 渐隐，滚到最顶取消上边缘渐变、滚到最底取消下边缘渐变）。
 * <p>
 * 改用 Android 原生 vertical fading edge 机制实现（不再自绘 saveLayer/DST_IN 蒙版）：
 * 系统在 {@code View.onDrawScrollBars} 里按总滚动量/当前 scrollY 自行判断上下边缘是否
 * 需要渐隐并在视口边缘叠加渐隐渐变，滚到顶/底时对应渐隐自动不画；滚动时随 View 重绘
 * 实时更新，天然不会出现“滚入视口的文本被蒙版整段遮透明”的问题。
 * <p>
 * 渐隐颜色由重写 {@link #getSolidColor()} 提供（系统 ScrollabilityCache 取它作渐隐色）：
 * 取半透明黑，在卡详暗色面板与弹窗红色底上均表现为边缘文字渐暗淡出。
 */
public class FadingEdgeScrollView extends ScrollView {

    /** 上下渐隐渐变长度（dp） */
    private static final float FADE_LENGTH_DP = 14f;
    /** 渐隐色：半透明黑（边缘文字渐暗淡出） */
    private static final int FADE_COLOR = 0xCC000000;

    public FadingEdgeScrollView(Context context) {
        this(context, null);
    }

    public FadingEdgeScrollView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FadingEdgeScrollView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        // 开启竖向 fading edge 并设定渐隐长度：
        // 未滚到顶时系统画上边缘渐变、未滚到底时画下边缘渐变，到顶/到底自动取消
        setVerticalFadingEdgeEnabled(true);
        setFadingEdgeLength(Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                FADE_LENGTH_DP, getResources().getDisplayMetrics())));
    }

    /** 系统 ScrollabilityCache 以 View 的 solid color 作为 fading edge 的渐隐色 */
    @Override
    public int getSolidColor() {
        return FADE_COLOR;
    }
}
