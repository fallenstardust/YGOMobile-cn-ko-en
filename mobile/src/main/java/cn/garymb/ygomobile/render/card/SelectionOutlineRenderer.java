package cn.garymb.ygomobile.render.card;
import cn.garymb.ygomobile.render.field.FieldGeometry;
import cn.garymb.ygomobile.render.field.FieldTextureManager;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.render.field.TextureLoader;

import android.graphics.Bitmap;
import android.opengl.GLES30;
import android.opengl.Matrix;

import java.util.List;

import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;

/**
 * 可选格子高亮虚线 / 卡片选择轮廓蚂蚁线（GameFieldView「可选格子高亮」「卡片选择轮廓」分栏）。
 * <p>
 * 逐行对齐 gframe drawing.cpp DrawSelectionLine + game.cpp linePattern/stippleMask（16bit
 * 0x0f0f 蚂蚁线）：四角投影到屏幕取像素边长，沿周长走像素，亮段换算回世界/卡片局部空间画粗线段，
 * patternCursor 跨边累积、phase 随时间推进 → 行进蚂蚁线。复用门面底层绘制原语、
 * {@link FieldCardRenderer#buildCardModel}（与卡片绘制共用姿态）、{@link FieldGeometry} 几何。
 */
public final class SelectionOutlineRenderer {

    private final GameFieldView view;

    // === 可选格子高亮：环绕格子的虚线行进动画（drawing.cpp DrawSelectionLine + game.cpp linePattern/stippleMask）===
    private static final int STIPPLE_MASK = 0x0f0f;
    /** 蚂蚁线屏幕像素线宽：按需求在原 2.5px 基础上适度加粗（两处用法共用此真值） */
    private static final float OUTLINE_PX = 3.5f;
    /**
     * 蚂蚁线一个 16px 图案循环的毫秒周期（16px ÷ 48px/s ≈ 333ms，对齐 C++ 每帧左旋一次
     * stippleMask 的观感）。animTimeMs 是 ~1.7e12 量级的绝对时间戳，必须先取模再转 float：
     * 否则 phase ≈ 8.5e10 远超 float 精确整数域，(int) 转换饱和为 Integer.MAX_VALUE，
     * 图案位恒取 bit15=0 → 整条蚂蚁线不可见（问题1根因）
     */
    private static final long MARCH_LOOP_MS = 333L;

    /** 蚂蚁线行进相位 [0,16)：等效 C++ stippleMask 每帧左旋，亮段沿边序方向移动 */
    private float marchPhase() {
        return (view.animTimeMs % MARCH_LOOP_MS) / (float) MARCH_LOOP_MS * 16f;
    }

    // === 卡片选择轮廓：黄色蚂蚁线（对齐 drawing.cpp DrawSelectionLine + DrawCard L638-643）===
    private final float[] mOutlineModel = new float[16];
    private final float[] mOutlineTmp = new float[16];
    private final float[] mDashLocal = new float[16];
    private final float[] mDashWorld = new float[16];

    // === 点击格子 selfield / 连接箭头点亮（drawing.cpp DrawSelField + DrawLinkedZones）===
    /** 纹理键：避开 FieldTextureManager 已占用的 -1/-10/-50..-56/-200/-1e9 负键域 */
    private static final long SELFIELD_TEX_KEY = -60L;
    private static final long LINK_MARKER_TEX_BASE = -70L;
    /**
     * z 层：场地板/格子槽在下，selfield/link marker 在背景图 field3 上高 0.01f；
     * 绘制时关深度测试、先于卡片段，卡片（SZONE 0.01/MZONE 0.02）后绘自然盖在其上，
     * 与 SZONE 卡同 z 也不会条栅（不写深度）
     */
    private static final float SEL_FIELD_Z = 0.01f;
    /** 连接标记位（drawing.h LINK_MARKER_*）：箭头贴图编号 = 最低置位 + 1 */
    private static final int LM_BOTTOM_LEFT = 0x001;
    private static final int LM_BOTTOM = 0x002;
    private static final int LM_BOTTOM_RIGHT = 0x004;
    private static final int LM_LEFT = 0x008;
    private static final int LM_RIGHT = 0x020;
    private static final int LM_TOP_LEFT = 0x040;
    private static final int LM_TOP = 0x080;
    private static final int LM_TOP_RIGHT = 0x100;
    private final float[] mSelModel = new float[16];

    public SelectionOutlineRenderer(GameFieldView view) {
        this.view = view;
    }

    public void drawHighlights() {
        float phase = marchPhase();
        int mask = view.highlightFieldMask;
        if (mask != 0) {
            for (int p = 0; p < 2; p++) {
                float r = p == 0 ? 0f : 1f;
                float g = p == 0 ? 1f : 0f;
                float b = p == 0 ? 1f : 0f;
                drawZoneMaskBits(mask, p, phase, r, g, b);
            }
        }
        // HINT_OPPO_SELECT_PLACE 位置回报：40 帧橙色行进框标出对手代选的格子（桌面端
        // selectable_field 高亮 40 帧，duelclient.cpp 与 HINT_ZONE 同块），到期即不再绘制。
        // 独立于 highlightFieldMask 通道：不参与 FieldTouchPicker 的选格命中优先级，
        // 也不会被选格会话的 clearHighlight 误清
        GameField f = view.field;
        if (f != null && f.flashZoneMask != 0 && System.currentTimeMillis() < f.flashZoneUntilMs) {
            for (int p = 0; p < 2; p++) {
                drawZoneMaskBits(f.flashZoneMask, p, phase, 1f, 0.6f, 0f);
            }
        }
    }

    /** 单座位掩码的格子行进框，位布局同 FieldGeometry.zoneBitPos（p=本地视角座位） */
    private void drawZoneMaskBits(int mask, int p, float phase, float r, float g, float b) {
        for (int i = 0; i < 7; i++) {
            if ((mask & (1 << FieldGeometry.zoneBitPos(p, 0x04, i))) != 0)
                drawZoneMarching(p, 0x04, i, phase, r, g, b);
        }
        for (int i = 0; i < 8; i++) {
            int bit = FieldGeometry.zoneBitPos(p, 0x08, i);
            if (bit >= 0 && (mask & (1 << bit)) != 0)
                drawZoneMarching(p, 0x08, i, phase, r, g, b);
        }
    }

    /**
     * 单格虚线行进框：四角投影到屏幕取像素边长，按 16bit stipple(0x0f0f) 沿周长走像素，
     * “亮”段换算回世界坐标画粗线段；patternCursor 跨边累积、相位随时间后移图案索引
     * （index = cursor - phase，等效 C++ mask 左旋）→ 亮段沿边序方向行进。
     * 边序与 C++ DrawSelectionLine edgeStart{0,1,3,2}/edgeEnd{1,3,2,0} 完全一致：
     * 本工程绘制虽经 {@link FieldGeometry#mirrorX} 翻转 X，但相机为 RH 且架在我方侧，
     * 屏幕手性与 C++（LH 相机）一致（屏幕右 = +raw），故按 C++ 原边序即为屏幕顺时针
     */
    private void drawZoneMarching(int player, int loc, int seq, float phase,
                                  float r, float g, float b) {
        float[] rect = GameField.getZoneRect(player, loc, seq);
        if (rect == null) return;
        float cx = FieldGeometry.mirrorX(rect[0]), cy = rect[1];
        float hw = rect[2] / 2f, hh = rect[3] / 2f;
        float x0 = cx - hw, x1 = cx + hw, y0 = cy - hh, y1 = cy + hh;
        // 角点：绘制空间经 mirrorX 且相机 RH（屏幕右 = -drawX = +raw），q0=屏幕右上、q1=左上、
        // q2=右下、q3=左下；顺时针路径：上边左→右(1→0)、右边上→下(0→2)、下边右→左(2→3)、左边下→上(3→1)
        float[] qx = {x0, x1, x0, x1};
        float[] qy = {y0, y0, y1, y1};
        int[] es = {1, 0, 2, 3};
        int[] ee = {0, 2, 3, 1};
        float[] sx = new float[4], sy = new float[4];
        for (int i = 0; i < 4; i++) {
            float[] s = view.projectWorldPoint(qx[i], qy[i], 0.03f);
            if (s == null) return;
            sx[i] = s[0];
            sy[i] = s[1];
        }
        float patternCursor = 0f;
        for (int i = 0; i < 4; i++) {
            int a = es[i], d = ee[i];
            float worldLen = (float) Math.hypot(qx[d] - qx[a], qy[d] - qy[a]);
            float screenLen = (float) Math.hypot(sx[d] - sx[a], sy[d] - sy[a]);
            if (screenLen < 1f || worldLen < 1e-4f) continue;
            float thick = OUTLINE_PX * worldLen / screenLen;
            float c = 0f;
            while (c < screenLen) {
                boolean on = ((STIPPLE_MASK >> ((int) (patternCursor + c - phase) & 0xf)) & 1) != 0;
                float runEnd = c + 1f;
                while (runEnd < screenLen
                        && ((((STIPPLE_MASK >> ((int) (patternCursor + runEnd - phase) & 0xf)) & 1) != 0) == on)) {
                    runEnd += 1f;
                }
                if (runEnd > screenLen) runEnd = screenLen;
                if (on) {
                    float t0 = c / screenLen, t1 = runEnd / screenLen;
                    drawDash(qx[a] + (qx[d] - qx[a]) * t0, qy[a] + (qy[d] - qy[a]) * t0,
                            qx[a] + (qx[d] - qx[a]) * t1, qy[a] + (qy[d] - qy[a]) * t1,
                            thick, r, g, b);
                }
                c = runEnd;
            }
            patternCursor = (patternCursor + screenLen) % 16f;
        }
    }

    /** 单段虚线：边在世界空间轴对齐，水平边给厚度作高、垂直边给厚度作宽 */
    private void drawDash(float x0, float y0, float x1, float y1, float thick,
                          float r, float g, float b) {
        float w = Math.abs(x1 - x0);
        float h = Math.abs(y1 - y0);
        if (h < 1e-4f) {
            h = thick;
        } else {
            w = thick;
        }
        view.quad.drawFlatQuad((x0 + x1) / 2f, (y0 + y1) / 2f, 0.03f, w, h, r, g, b, 0.95f);
    }

    /**
     * 为每张 is_selectable 的卡片绘制黄色蚂蚁线轮廓（取代原金色脉冲外框），未选中为虚线行进、
     * 已选中为实线（对齐 gframe stipple=!is_selected）。覆盖两个来源：
     * · selectableCards —— 场上/手牌直接选择与会话框（CardSelectDialog）候选同步标记；
     * · activatableCards —— 连锁询问（MSG_SELECT_CHAIN“是否发动”）的可发动卡，
     * 含手卡/场上/墓地/卡组/额外堆叠（ChainSelectController 已标 is_selectable）
     */
    public void drawCardSelectOutlines(GameField f) {
        float phase = marchPhase();
        drawSelectOutlineList(f.selectableCards, phase, null);
        drawSelectOutlineList(f.activatableCards, phase, f.selectableCards);
        // 揭示展示（入手手卡）与灵摆刻度预演的卡以行进蚂蚁线高亮，
        // 不走 is_selectable 会话门控（与真实可选卡解耦），恒为虚线行进
        drawRevealOutlineList(f.revealHighlightCards, phase);
    }

    private void drawRevealOutlineList(List<ClientCard> list, float phase) {
        if (list == null) return;
        for (int i = 0, n = list.size(); i < n; i++) {
            ClientCard c;
            try {
                c = list.get(i);
            } catch (Throwable e) {
                continue;
            }
            if (c == null || c.curAlpha <= 2f) continue;
            try {
                drawCardMarchingOutline(c, false, phase);
            } catch (Throwable ignored) {
            }
        }
    }

    private void drawSelectOutlineList(List<ClientCard> list, float phase,
                                       List<ClientCard> skip) {
        if (list == null) return;
        for (int i = 0, n = list.size(); i < n; i++) {
            ClientCard c;
            try {
                c = list.get(i);
            } catch (Throwable e) {
                continue;
            }
            if (c == null || !c.is_selectable) continue;
            if (skip != null && skip.contains(c)) continue;
            if (c.curAlpha <= 2f) continue;
            try {
                drawCardMarchingOutline(c, c.is_selected, phase);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 单卡轮廓蚂蚁线：构建卡片模型矩阵，四角投影到屏幕取像素边长，按 16bit stipple(0x0f0f)
     * 沿周长走像素；亮段在卡片局部空间构建细矩形经卡片矩阵变换绘制（兼容手卡 billboard/守备旋转）。
     * 线宽按局部 x/y 轴的世界缩放换算，保证屏幕像素宽度恒定
     */
    private void drawCardMarchingOutline(ClientCard c, boolean solid, float phase) {
        view.card.buildCardModel(c, mOutlineModel);
        float sx = (float) Math.sqrt(mOutlineModel[0] * mOutlineModel[0]
                + mOutlineModel[1] * mOutlineModel[1] + mOutlineModel[2] * mOutlineModel[2]);
        float sy = (float) Math.sqrt(mOutlineModel[4] * mOutlineModel[4]
                + mOutlineModel[5] * mOutlineModel[5] + mOutlineModel[6] * mOutlineModel[6]);
        if (sx < 1e-5f || sy < 1e-5f) return;
        // 轮廓线始终抬到朝向相机的一侧，否则盖放卡（背面朝相机）的轮廓会被卡背遮住
        float outZ = view.card.isFrontFacing(mOutlineModel) ? 0.002f : -0.002f;
        float[] lx = {-0.5f, 0.5f, -0.5f, 0.5f};
        float[] ly = {-0.5f, -0.5f, 0.5f, 0.5f};
        // 与格子行进框同理：局部 -y=屏幕上、局部 +x=屏幕左，c0=右上 c1=左上 c2=右下 c3=左下，
        // 亮段沿 上→右→下→左 路径前移 = 屏幕顺时针
        int[] es = {1, 0, 2, 3};
        int[] ee = {0, 2, 3, 1};
        float[] px = new float[4], py = new float[4];
        float[] v = new float[4];
        for (int i = 0; i < 4; i++) {
            v[0] = lx[i]; v[1] = ly[i]; v[2] = 0f; v[3] = 1f;
            Matrix.multiplyMV(mOutlineTmp, 0, mOutlineModel, 0, v, 0);
            float[] s = view.projectWorldPoint(mOutlineTmp[0], mOutlineTmp[1], mOutlineTmp[2]);
            if (s == null) return;
            px[i] = s[0]; py[i] = s[1];
        }
        float patternCursor = 0f;
        for (int i = 0; i < 4; i++) {
            int a = es[i], d = ee[i];
            float screenLen = (float) Math.hypot(px[d] - px[a], py[d] - py[a]);
            if (screenLen < 1f) continue;
            float dlx = lx[d] - lx[a], dly = ly[d] - ly[a];
            boolean horizontal = Math.abs(dlx) >= Math.abs(dly);
            float alongScale = horizontal ? sx : sy;
            float perpScale = horizontal ? sy : sx;
            float thickLocal = OUTLINE_PX * alongScale / (perpScale * screenLen);
            float ang = (float) Math.toDegrees(Math.atan2(dly, dlx));
            float cursor = 0f;
            while (cursor < screenLen) {
                boolean on = solid
                        || ((STIPPLE_MASK >> ((int) (patternCursor + cursor - phase) & 0xf)) & 1) != 0;
                float runEnd = cursor + 1f;
                if (!solid) {
                    while (runEnd < screenLen
                            && ((((STIPPLE_MASK >> ((int) (patternCursor + runEnd - phase) & 0xf)) & 1) != 0) == on)) {
                        runEnd += 1f;
                    }
                } else {
                    runEnd = screenLen;
                }
                if (runEnd > screenLen) runEnd = screenLen;
                if (on) {
                    float t0 = cursor / screenLen, t1 = runEnd / screenLen;
                    float cx2 = lx[a] + dlx * (t0 + t1) * 0.5f;
                    float cy2 = ly[a] + dly * (t0 + t1) * 0.5f;
                    float segLen = (t1 - t0);
                    Matrix.setIdentityM(mDashLocal, 0);
                    Matrix.translateM(mDashLocal, 0, cx2, cy2, outZ);
                    Matrix.rotateM(mDashLocal, 0, ang, 0f, 0f, 1f);
                    Matrix.scaleM(mDashLocal, 0, segLen, thickLocal, 1f);
                    Matrix.multiplyMM(mDashWorld, 0, mOutlineModel, 0, mDashLocal, 0);
                    view.quad.drawQuadColor(mDashWorld, 1f, 1f, 0f, 0.95f);
                }
                cursor = runEnd;
            }
            patternCursor = (patternCursor + screenLen) % 16f;
        }
    }

    // ==================== 展示格 selfield / 连接怪兽箭头点亮 ====================

    /**
     * drawing.cpp L457-470（_IRR_ANDROID_PLATFORM_）：当前展示（移动端语义=点击，对位桌面悬停
     * hovered_*）的场上格子非 0/手牌/摆区时：若格上为连接怪兽先顺势画其箭头指向的双方格子
     * （DrawLinkedZones），再画 selfield.png（DrawSelField）。
     * MR&lt;4 排除额外怪兽区 seq&gt;4、MR&gt;=4 排除灵摆区 seq&gt;5，与 C++ 条件逐条对齐。
     * <p>
     * 长按按住浏览不需本处特殊处理：拾取到卡片时已走与点击同一条选中链
     *（{@code FieldTouchPicker#applyCardSelection}）改写 selected_* 三元组，故 selfield 与连接区域
     * 箭头与点击该卡逐像素一致。
     */
    public void drawSelFieldOverlay(GameField f) {
        int[] zone = view.selectedFieldZone();
        if (zone == null) return;
        final int player = zone[0], loc = zone[1], seq = zone[2];
        boolean mr4 = f.dInfo.duelRule >= 4;
        if (!mr4 && loc == 0x04 && seq > 4) return;
        if (mr4 && loc == 0x08 && seq > 5) return;
        // 背景图 +0.01f 层：关深度测试绘制（不读写深度），避免与 SZONE 卡/超量素材共面条栅；
        // 本方法先于 drawFieldCards 调用，后绘卡片自然覆盖其上
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        try {
            ClientCard pc = null;
            try {
                pc = f.getCard(player, loc, seq);
            } catch (Throwable ignored) {
            }
            if (loc == 0x04 && pc != null && pc.isLink()) {
                drawLinkedZones(f, pc);
            }
            int texId = obtainSelFieldTexture();
            float[] rect = GameField.getZoneRect(player, loc, seq);
            // drawing.cpp L468：悬停 selfield 固定 reverse=false（不旋转）、spin=false
            if (texId > 0 && rect != null) drawSelFieldQuad(rect, player, texId, false);
        } finally {
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        }
    }

    /**
     * drawing.cpp DrawLinkedZones L493-541：按 link_marker 位映射到目标格子 + 箭头贴图编号
     * （tSelFieldLinkArrows[dir]，dir=位序号+1）。前场格（seq<5）横向/斜向指相邻格与额外格；
     * 额外格（seq>=5）按 swap 指向前场两侧及对方前场（双方场上所连接区域）。
     * reverse=控制者为对手（player==1），与 C++ 一致对所有箭头沿用同一 reverse。
     */
    private void drawLinkedZones(GameField f, ClientCard pc) {
        int mark = pc.link_marker;
        if (mark == 0) return;
        final int player = pc.controler & 1;
        final int seq = pc.sequence;
        final boolean reverse = player == 1;
        if (seq < 5) {
            if ((mark & LM_LEFT) != 0 && seq > 0) drawLinkArrow(player, seq - 1, 4, reverse);
            if ((mark & LM_RIGHT) != 0 && seq < 4) drawLinkArrow(player, seq + 1, 6, reverse);
            if (f.dInfo.duelRule >= 4) {
                if ((mark & LM_TOP_RIGHT) != 0 && seq == 0) drawLinkArrow(player, 5, 9, reverse);
                if ((mark & LM_TOP) != 0 && seq == 1) drawLinkArrow(player, 5, 8, reverse);
                if ((mark & LM_TOP_LEFT) != 0 && seq == 2) drawLinkArrow(player, 5, 7, reverse);
                if ((mark & LM_TOP_RIGHT) != 0 && seq == 2) drawLinkArrow(player, 6, 9, reverse);
                if ((mark & LM_TOP) != 0 && seq == 3) drawLinkArrow(player, 6, 8, reverse);
                if ((mark & LM_TOP_LEFT) != 0 && seq == 4) drawLinkArrow(player, 6, 7, reverse);
            }
        } else {
            int swap = (seq == 5) ? 0 : 2;
            if ((mark & LM_BOTTOM_LEFT) != 0) drawLinkArrow(player, 0 + swap, 1, reverse);
            if ((mark & LM_BOTTOM) != 0) drawLinkArrow(player, 1 + swap, 2, reverse);
            if ((mark & LM_BOTTOM_RIGHT) != 0) drawLinkArrow(player, 2 + swap, 3, reverse);
            if ((mark & LM_TOP_LEFT) != 0) drawLinkArrow(1 - player, 4 - swap, 7, reverse);
            if ((mark & LM_TOP) != 0) drawLinkArrow(1 - player, 3 - swap, 8, reverse);
            if ((mark & LM_TOP_RIGHT) != 0) drawLinkArrow(1 - player, 2 - swap, 9, reverse);
        }
    }

    private void drawLinkArrow(int player, int seq, int dir, boolean reverse) {
        int texId = obtainLinkMarkerTexture(dir);
        if (texId <= 0) return;
        float[] rect = GameField.getZoneRect(player, 0x04, seq);
        if (rect == null) return;
        drawSelFieldQuad(rect, player, texId, reverse);
    }

    /**
     * drawing.cpp DrawSelField L473-491：中心落链位、t.Z 层、player==1 时绕 Z 转 180°
     * （reverse）。C++ vSelField 为固定 1×1 四边形，此处按格子尺寸 rect[2]×rect[3] 绘制，
     * 与本移植版自绘格子完美对齐
     */
    private void drawSelFieldQuad(float[] rect, int player, int texId, boolean reverse) {
        Matrix.setIdentityM(mSelModel, 0);
        Matrix.translateM(mSelModel, 0, FieldGeometry.mirrorX(rect[0]), rect[1], SEL_FIELD_Z);
        if (reverse) Matrix.rotateM(mSelModel, 0, 180f, 0f, 0f, 1f);
        Matrix.scaleM(mSelModel, 0, rect[2], rect[3], 1f);
        view.quad.drawQuadTex(mSelModel, texId, 1f);
    }

    /** selfield.png / link_marker_on_N.png 整图纹理：首次异步上传，未就绪返回 -1 */
    private int obtainSelFieldTexture() {
        return obtainSelTexture(SELFIELD_TEX_KEY, "selfield.png");
    }

    private int obtainLinkMarkerTexture(int dir) {
        return obtainSelTexture(LINK_MARKER_TEX_BASE - dir, "link_marker_on_" + dir + ".png");
    }

    private int obtainSelTexture(final long key, final String name) {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(key);
        if (id != null) return id;
        if (!tex.beginRequest(key)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getTexture(name);
                    if (src != null && !src.isRecycled()) b = src.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(key, b, true));
                else tex.cancelRequest(key);
            });
        } catch (Throwable t) {
            tex.cancelRequest(key);
        }
        return -1;
    }
}
