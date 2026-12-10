package cn.garymb.ygomobile.render.field;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;

import android.graphics.Bitmap;
import android.opengl.Matrix;

import java.util.List;

import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;

/**
 * 场地底板 / 区域槽 / 总攻击力 bar / 区域发动提示 / conti 隐形格子绘制（GameFieldView「绘制」分栏前半）。
 * 逐行对齐 gframe drawing.cpp（DrawBackGround / DrawMisc / vTotalAtk* / DrawSelectionLine 无关），
 * 复用门面底层绘制原语与 {@link FieldTextureManager} 纹理缓存、{@link FieldCamera} 视投影矩阵。
 */
public final class FieldBoardRenderer {

    private final GameFieldView view;

    // 总攻击力 bar 底图纹理键（矩形布局单一真值见 FieldGeometry.totalAtkRect）：需避开 -1/-2/-3（FieldTextureManager 的 cover/cover2/unknown 基础纹理键），
    // 原用 -3 与 unknown.jpg 撞同一纹理缓存，总攻击力条先上传就会使场上 unknown 卡被画成 totalAtk.png（反向则底图变 unknown.jpg），故改用未占用的 -6
    private static final long TOTAL_ATK_KEY = -6L;
    // 区域发动 / conti_act 旋转提示图标（materials: act.png），对齐 drawing.cpp DrawMisc 的 tAct + act_rot
    private static final long ACT_TEX_KEY = -4L;
    // HINT_ZONE 玫红标注格下方的半透明无效徽记（materials: negated.png，tNegated）：与卡面无效角标共用纹理管理器的同一键，避免同一 png 上传两张纹理
    private static final long NEGATED_TEX_KEY = FieldTextureManager.NEGATED_TEX_KEY;
    // conti_cards 隐形格子最多堆叠显示层数（对齐 drawing.cpp 中部场地空隙的可视堆叠）
    private static final int MAX_CONTI_LAYERS = 5;

    public FieldBoardRenderer(GameFieldView view) {
        this.view = view;
    }

    /**
     * 场地底板：对齐 gframe drawing.cpp L326/L369 ——
     * rule=(duel_rule>=4)?1:0 选 field3/field2（大师规则/大师规则2/大师规则3 同用 rule0 的 field2）；
     * 显示场地魔法卡时改用 field-transparent 版。
     * 底板矩形取 materials.cpp vField（-1..9 × -4..4）经 fx 映射，与格子/卡片同仿射，网格完美重叠。
     * 其余区域保持透明，透出窗口背景。
     */
    public void drawFieldBoard(GameField f) {
        int rule = (f.dInfo.duelRule >= 4) ? 1 : 0;
        // 显示场地背景开关（设置 chkDrawFieldSpell，对齐 gframe gameConf.draw_field_spell）：
        // 关闭时不取场地魔法卡码——既不画背景图，底板也回退为非透明版（与 C++ drawField=false 分支同语义）
        int code1 = view.showFieldSpell ? fieldSpellCode(f, 0) : 0;
        int code2 = view.showFieldSpell ? fieldSpellCode(f, 1) : 0;
        boolean transparent = code1 > 0 || code2 > 0;
        // 场地魔法背景图先于底板绘制（z=-0.01 底板之下），对齐 drawing.cpp DrawBackGround；
        // 矩形范围按需求限制在双方怪兽/魔陷主体区的包围盒内，不外溢到整块 gamefield
        if (transparent) drawFieldSpellArt(code1, code2, rule == 1);
        int tex = view.tex.obtainFieldTexture(rule, transparent);
        // 底板矩形 = materials.cpp vField（-1..9 × -4..4）经 fx 同仿射，零外扩：
        // field2/field3 贴图烘焙的网格线世界位置与 GameFieldGeometry 格子中心严格重合
        // （旧 boardMargin=0.25 把贴图四边外拉伸，网格线整体外移 → 卡片/槽与底图错位）
        final float boardMargin = 0f;
        float w = (FieldGeometry.FIELD_X_MAX - FieldGeometry.FIELD_X_MIN) + boardMargin * 2f;
        float h = (FieldGeometry.FIELD_Y_MAX - FieldGeometry.FIELD_Y_MIN) + boardMargin * 2f;
        float cx = FieldGeometry.mirrorX((FieldGeometry.FIELD_X_MIN + FieldGeometry.FIELD_X_MAX) / 2f);
        if (tex > 0) {
            Matrix.setIdentityM(view.mModel, 0);
            Matrix.translateM(view.mModel, 0, cx, 0f, 0f);
            Matrix.scaleM(view.mModel, 0, w, h, 1f);
            view.quad.drawQuadTex(view.mModel, tex, 1f);
        } else {
            // 贴图加载完成前的回退底色：半透明底色，不遮挡窗口背景
            view.quad.drawFlatQuad(cx, 0f, 0f, w, h, 0.05f, 0.09f, 0.16f, 0.55f);
        }
    }

    /**
     * gframe DrawBackGround 语义：取该方场地魔法区(szone seq5)正面场地卡 code，无则 0
     */
    private static int fieldSpellCode(GameField f, int player) {
        try {
            List<ClientCard> sz = f.players[player].spellZone;
            if (sz.size() > 5) {
                ClientCard c = sz.get(5);
                if (c != null && c.isFaceUp() && c.code != 0) return c.code;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * 双方「怪兽区 + 魔法陷阱区」主体格的 raw 坐标包围盒 {xMin, xMax, yMin, yMax}：
     * 怪兽区 seq0-4（MR4 含额外怪兽区 seq5/6）+ 魔陷区 seq0-4，
     * 不含场地区 seq5（PILE 宽格、贴近场地两侧边缘）与 MR3 额外灵摆格 seq6/7 ——
     * 场地魔法背景图宽度因此限制在双方怪兽/魔陷区的宽度内，不再铺满整块 gamefield
     */
    private static float[] mainZoneBounds(boolean mr4) {
        float xMin = Float.MAX_VALUE, xMax = -Float.MAX_VALUE;
        float yMin = Float.MAX_VALUE, yMax = -Float.MAX_VALUE;
        int mzoneMax = mr4 ? 6 : 4;
        for (int p = 0; p < 2; p++) {
            for (int s = 0; s <= mzoneMax; s++) {
                float[] r = GameField.getZoneRect(p, 0x04, s);
                if (r == null) continue;
                xMin = Math.min(xMin, r[0] - r[2] / 2f);
                xMax = Math.max(xMax, r[0] + r[2] / 2f);
                yMin = Math.min(yMin, r[1] - r[3] / 2f);
                yMax = Math.max(yMax, r[1] + r[3] / 2f);
            }
            for (int s = 0; s <= 4; s++) {
                float[] r = GameField.getZoneRect(p, 0x08, s);
                if (r == null) continue;
                xMin = Math.min(xMin, r[0] - r[2] / 2f);
                xMax = Math.max(xMax, r[0] + r[2] / 2f);
                yMin = Math.min(yMin, r[1] - r[3] / 2f);
                yMax = Math.max(yMax, r[1] + r[3] / 2f);
            }
        }
        if (xMin > xMax) return null;
        return new float[]{xMin, xMax, yMin, yMax};
    }

    /**
     * 场地魔法背景图（image_manager.cpp GetTextureField + materials.cpp vFieldSpell*）：
     * 单方/双方同码 → 整幅 vFieldSpell；双方异码 → 各画半幅（图上半给我方 +y 侧、下半给
     * 对方 −y 侧，v=1 对应 +y）；矩形取 {@link #mainZoneBounds} 双方怪兽/魔陷主体区包围盒
     */
    private void drawFieldSpellArt(int code1, int code2, boolean mr4) {
        float[] b = mainZoneBounds(mr4);
        if (b == null) return;
        float w = b[1] - b[0];
        float cx = FieldGeometry.mirrorX((b[0] + b[1]) / 2f);
        if (code1 > 0 && code2 > 0 && code1 != code2) {
            float midY = (b[2] + b[3]) / 2f;
            drawFieldSpellRect(view.tex.obtainFieldSpellTexture(code1),
                    midY, b[3], 1f, 0f, 1f, 0.5f, 0.5f, cx, w);
            drawFieldSpellRect(view.tex.obtainFieldSpellTexture(code2),
                    b[2], midY, 1f, 1f, -1f, 0.5f, -0.5f, cx, w);
        } else {
            drawFieldSpellRect(view.tex.obtainFieldSpellTexture(code1 > 0 ? code1 : code2),
                    b[2], b[3], 1f, 0f, 1f, 0f, 1f, cx, w);
        }
    }

    private void drawFieldSpellRect(int tex, float yMin, float yMax, float flipU,
                                    float offU, float scU, float offV, float scV,
                                    float cx, float w) {
        if (tex <= 0) return;
        Matrix.setIdentityM(view.mModel, 0);
        Matrix.translateM(view.mModel, 0, cx, (yMin + yMax) / 2f, -0.01f);
        Matrix.scaleM(view.mModel, 0, w, yMax - yMin, 1f);
        view.quad.drawQuadTexUV(view.mModel, tex, 1f, flipU, 0f, offU, offV, scU, scV);
    }

    /**
     * 青色脉冲空格子槽：布局按 duel_rule 分流（对齐 drawing.cpp DrawBackGround L458-460 的
     * 规则过滤：MR<4 怪兽区仅 seq0-4、魔法陷阱区含左右额外格 seq6/7；MR≥4 怪兽区 7 格、
     * 魔法陷阱区仅 seq0-5），与 field2/field3 底板贴图印刷的格子对齐；
     * duelRule 已在 STOC_JOIN_GAME（猜拳前）经 GameField.setDuelRule 写入，见 EngineCallbackDelegate#onJoinGame
     */
    public void drawZoneSlots(GameField f) {
        float pulse = 0.10f + 0.08f * (float) Math.sin(view.animTimeMs * 0.002);
        boolean mr4 = f.dInfo.duelRule >= 4;
        for (int p = 0; p < 2; p++) {
            for (int i = 0; i < (mr4 ? 7 : 5); i++) {
                float[] c = FieldGeometry.zoneCenter(p, 0x04, i);
                drawZoneSlot(f, p, 0x04, i, c[0], c[1],
                        FieldGeometry.ZONE_W, FieldGeometry.ZONE_H, pulse);
            }
            for (int i = 0; i <= 5; i++) {
                float[] c = FieldGeometry.zoneCenter(p, 0x08, i);
                // 场地区（seq5）为与墓地一致的竖格（PILE_W×PILE_H，materials.cpp 0.8×1.2），
                // 主魔陷格 0-4 保持方格
                float zw = (i == 5) ? FieldGeometry.PILE_W : FieldGeometry.ZONE_W;
                float zh = (i == 5) ? FieldGeometry.PILE_H : FieldGeometry.ZONE_H;
                drawZoneSlot(f, p, 0x08, i, c[0], c[1], zw, zh, pulse);
            }
            if (!mr4) {
                // MR<4：field2 底板额外魔法陷阱格（侧列中格 seq6 / 右列中格 seq7），
                // materials.cpp 均为 0.8×1.2 竖格
                for (int i = 6; i <= 7; i++) {
                    float[] c = FieldGeometry.zoneCenter(p, 0x08, i);
                    drawZoneSlot(f, p, 0x08, i, c[0], c[1],
                            FieldGeometry.PILE_W, FieldGeometry.PILE_H, pulse);
                }
            }
            for (int loc : new int[]{0x01, 0x10, 0x20, 0x40}) {
                float[] c = FieldGeometry.pileCenter(p, loc);
                if (c == null) continue;
                view.quad.drawFlatQuad(FieldGeometry.mirrorX(c[0]), c[1], 0.004f,
                        FieldGeometry.PILE_W, FieldGeometry.PILE_H, 0f, 0.78f, 0.94f, pulse);
            }
        }
    }

    /**
     * 单格呼吸槽：该格处于 HINT_ZONE 纵列标注集（hintZoneMask，无限泡影类脚本
     * 效果处理成功时 Duel.Hint(HINT_ZONE) 宣告的同纵列两张魔陷格）时，呼吸颜色由
     * 常态青色变为同透明度的玫红色（仅换色，不加强振幅、不另叠加层，格上有卡时
     * 仅卡四周露出玫红脉冲环，不遮挡卡面）；仍画在卡面之下 z=0.004，
     * 视觉作用是「格子」而非卡片本身
     */
    private void drawZoneSlot(GameField f, int p, int loc, int seq,
                              float cx, float cy, float zw, float zh, float pulse) {
        if (f.isZoneColumnMarked(p, loc, seq)) {
            // 标注格下方叠加半透明 negated 徽记（透明度 50%）：z=0.002 低于格槽(0.004)
            // 且先于格槽绘制，透过玫红呼吸色层可见，永不遮挡卡面（卡 z≥0.01 后绘）；
            // hintZoneMask 于 MSG_NEW_TURN 清除时随标注一同消失
            int neg = obtainNegatedTexture();
            if (neg > 0) {
                float isz = Math.min(zw, zh) * 0.6f;
                Matrix.setIdentityM(view.mModel, 0);
                Matrix.translateM(view.mModel, 0, FieldGeometry.mirrorX(cx), cy, 0.002f);
                Matrix.scaleM(view.mModel, 0, isz, isz, 1f);
                view.quad.drawQuadTex(view.mModel, neg, 0.5f);
            }
            view.quad.drawFlatQuad(FieldGeometry.mirrorX(cx), cy, 0.004f, zw, zh,
                    0.95f, 0.20f, 0.55f, pulse);
        } else {
            view.quad.drawFlatQuad(FieldGeometry.mirrorX(cx), cy, 0.004f, zw, zh,
                    0f, 0.78f, 0.94f, pulse);
        }
    }

    /**
     * 不可用格子对角交叉线（对齐 drawing.cpp L424-455 「disabled field」分支：mBackLine 材质下
     * 对 dField.disabled_field 逐位画两条白色 draw3DLine 对角线 v[0]↔v[3]、v[1]↔v[2]）。
     * 位布局同 duelclient.cpp MSG_FIELD_DISABLED：p0 mzone bits0-6、p0 szone bits8-15、
     * p1 mzone bits16-22、p1 szone bits24-31；MSG_SWAP 时高低 16 位已由 GameFieldCards.swapField 换位。
     * z=0.006：高于格子槽(0.004)/底板、低于 SZONE 卡(0.01)，被放下的卡自然盖住。
     */
    public void drawDisabledZones(GameField f) {
        if (f == null || f.disabledField == 0) return;
        long mask = f.disabledField;
        for (int p = 0; p < 2; p++) {
            int base = p == 0 ? 0 : 16;
            int mzoneMax = (f.dInfo.duelRule >= 4) ? 7 : 5;
            for (int i = 0; i < mzoneMax; i++) {
                if ((mask & (1L << (base + i))) != 0) drawZoneCross(p, 0x04, i);
            }
            for (int i = 0; i < 8; i++) {
                if ((mask & (1L << (base + 8 + i))) != 0) drawZoneCross(p, 0x08, i);
            }
        }
    }

    /** 单格两条对角线：四角 (±w/2, ±h/2)，角序与 C++ v[i][0..3] 一致（mirrorX 不改变对角拓扑） */
    private void drawZoneCross(int player, int loc, int seq) {
        float[] r = GameField.getZoneRect(player, loc, seq);
        if (r == null) return;
        float cx = FieldGeometry.mirrorX(r[0]), cy = r[1];
        float hw = r[2] / 2f, hh = r[3] / 2f;
        drawDiag(cx - hw, cy - hh, cx + hw, cy + hh);
        drawDiag(cx - hw, cy + hh, cx + hw, cy - hh);
    }

    /** 世界 XY 平面内一条粗对角线 quad：平移到中点 → 绕 Z 旋转对齐 → 缩放至长×线宽 */
    private void drawDiag(float x0, float y0, float x1, float y1) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1e-4f) return;
        float thick = len * 0.045f;
        Matrix.setIdentityM(view.mModel, 0);
        Matrix.translateM(view.mModel, 0, (x0 + x1) / 2f, (y0 + y1) / 2f, 0.006f);
        Matrix.rotateM(view.mModel, 0, (float) Math.toDegrees(Math.atan2(dy, dx)), 0f, 0f, 1f);
        Matrix.scaleM(view.mModel, 0, len, thick, 1f);
        view.quad.drawQuadColor(view.mModel, 1f, 1f, 1f, 0.85f);
    }

    private static float[] totalAtkRect(int p, boolean mr4) {
        return FieldGeometry.totalAtkRect(p, mr4);
    }

    /**
     * 总攻击力 bar：duel_rule>=4 用 vTotalAtkme/op 原版矩形；rule<4 用 MR3 中央空档带上/下两端的
     * 重定位矩形（见 {@link FieldGeometry#totalAtkRect}，各自贴住本方怪兽行、不压怪兽格）；
     * raw x 经 fx 映射、y 直用，绘制空间再做 X 镜像，贴 totalAtk.png，仅 total_attack>0 时绘制。
     */
    public void drawTotalAttackBars(GameField f) {
        if (f == null) return;
        boolean mr4 = f.dInfo.duelRule >= 4;
        int tex = obtainTotalAtkTexture();
        for (int p = 0; p < 2; p++) {
            if (f.dInfo.totalAttack[p] <= 0) continue;
            float[] rc = totalAtkRect(p, mr4);
            float x0 = FieldGeometry.fx(rc[0]), x1 = FieldGeometry.fx(rc[2]);
            float cxw = (x0 + x1) / 2f;
            float cyw = (rc[1] + rc[3]) / 2f;
            float w = Math.abs(x1 - x0), h = Math.abs(rc[3] - rc[1]);
            Matrix.setIdentityM(view.mModel, 0);
            Matrix.translateM(view.mModel, 0, FieldGeometry.mirrorX(cxw), cyw, 0.006f);
            Matrix.scaleM(view.mModel, 0, w, h, 1f);
            if (tex > 0) view.quad.drawQuadTex(view.mModel, tex, 1f);
            else view.quad.drawQuadColor(view.mModel, 0.85f, 0.62f, 0.12f, 0.80f);
        }
    }

    private int obtainTotalAtkTexture() {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(TOTAL_ATK_KEY);
        if (id != null) return id;
        if (!tex.beginRequest(TOTAL_ATK_KEY)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getTotalAtkTexture();
                    if (src != null && !src.isRecycled()) b = src.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(TOTAL_ATK_KEY, b, true));
                else tex.cancelRequest(TOTAL_ATK_KEY);
            });
        } catch (Throwable t) {
            tex.cancelRequest(TOTAL_ATK_KEY);
        }
        return -1;
    }

    /** 旋转图标自旋角度（度）：单一真值见 {@link FieldGeometry#actSpinDegrees(long)} */
    private float actSpinDegrees() {
        return FieldGeometry.actSpinDegrees(view.animTimeMs);
    }

    /**
     * 我方墓地/除外/卡组/额外在有可发动/可特召项（graveAct/removeAct/deckAct/extraAct 置位）时，
     * 在该堆叠格正上方绘制一个旋转的 act 图标（对齐 drawing.cpp deck_act/grave_act/remove_act/extra_act
     * 分支在 vFieldDeck/Grave/Remove/Extra 中心上方绘制旋转 vActivate）。
     * 灵摆召唤可用（pzoneAct）时另在左灵摆刻度魔陷格（MR4=seq0，否则 seq6）上方绘制同款旋转
     * act 图标（对齐 drawing.cpp pzone_act 分支 L838-847：vFieldSzone 中心绘旋转 vActivate）。
     * z 层阶梯：背景 field3 z=0 → selfield/link marker 0.01 → 卡上图标层
     * （SZONE 卡 0.01+0.03=0.04，MZONE 卡 0.02+0.03=0.05）→ act/conti_act 提示 0.06 置顶。
     */
    public void drawZoneActHints(GameField f) {
        if (f == null) return;
        boolean any = false;
        for (int p = 0; p < 2; p++) {
            if (f.deckAct[p] || f.graveAct[p] || f.removeAct[p] || f.extraAct[p]
                    || f.pzoneAct[p]) {
                any = true;
                break;
            }
        }
        if (!any) return;
        int tex = obtainActTexture();
        if (tex <= 0) return;
        float spin = actSpinDegrees();
        float sz = FieldGeometry.ZONE_W;
        int leftSeq = f.dInfo.duelRule >= 4 ? 0 : 6;
        for (int p = 0; p < 2; p++) {
            drawActIconOverPile(tex, f, p, 0x01, f.deckAct[p], sz, spin);
            drawActIconOverPile(tex, f, p, 0x10, f.graveAct[p], sz, spin);
            drawActIconOverPile(tex, f, p, 0x20, f.removeAct[p], sz, spin);
            drawActIconOverPile(tex, f, p, 0x40, f.extraAct[p], sz, spin);
            if (f.pzoneAct[p]) {
                float[] c = FieldGeometry.zoneCenter(p, 0x08, leftSeq);
                // 0.06：高于 selfield(0.01) 与卡上图标层(≤0.05)，act 提示置顶
                if (c != null) drawActIconAt(tex, FieldGeometry.mirrorX(c[0]), c[1], 0.06f, sz, spin);
            }
        }
    }

    private void drawActIconOverPile(int tex, GameField f, int p, int loc, boolean on, float sz, float spin) {
        if (!on) return;
        float[] c = FieldGeometry.pileCenter(p, loc);
        if (c == null) return;
        // act 图标抬到「最高层之上一层」：本渲染器每张卡按线性 curZ(0.01+0.01×seq，见
        // GameFieldGeometry/drawPile) 堆叠，堆顶 z = 0.01×张数，图标再抬一张厚度 0.01，
        // 与卡片堆顶部保持同阶（对齐 client_field.cpp GetChainLocation 的 pile.size()×0.01 + 抬升）。
        int cnt = Math.max(1, f.getCardCount(p, loc));
        float z = 0.01f * (cnt + 1);
        drawActIconAt(tex, FieldGeometry.mirrorX(c[0]), c[1], z, sz, spin);
    }

    /** 在场地上方绘制一枚绕场地法线（世界 Z）自旋的 act 图标（平铺于场地平面、朝向相机） */
    private void drawActIconAt(int tex, float cx, float cy, float z, float sz, float spin) {
        Matrix.setIdentityM(view.mModel, 0);
        Matrix.translateM(view.mModel, 0, cx, cy, z);
        Matrix.rotateM(view.mModel, 0, spin, 0f, 0f, 1f);
        Matrix.scaleM(view.mModel, 0, sz, sz, 1f);
        view.quad.drawQuadTex(view.mModel, tex, 0.92f);
    }

    /**
     * 战斗阶段按钮（PHASE_NEXT，锚定场地中心 (FIELD_CENTER_X,0)）所在场地中部空隙处，
     * 绘制一个「隐形格子」——堆叠显示 conti_cards（通讯中回合结束仍需效果结算的卡），
     * 并在其上方绘制旋转 act 图标（对齐 drawing.cpp conti_act 分支：vFieldContiAct 中心堆叠卡面 + 旋转 vActivate）。
     */
    public void drawContiGrid(GameField f) {
        if (f == null || !f.contiAct) return;
        List<ClientCard> cards = f.contiCards;
        if (cards == null || cards.isEmpty()) return;
        float cx = FieldGeometry.FIELD_CENTER_X;
        float cy = 0f;
        float cardW = 0.9f;
        float cardH = 0.9f * 254f / 177f;
        int n = 0;
        for (int i = 0, s = cards.size(); i < s && n < MAX_CONTI_LAYERS; i++) {
            ClientCard c;
            try {
                c = cards.get(i);
            } catch (Throwable e) {
                continue;
            }
            if (c == null) continue;
            int code = c.code != 0 ? c.code : c.chain_code;
            float z = 0.03f + 0.01f * n;
            Matrix.setIdentityM(view.mModel, 0);
            Matrix.translateM(view.mModel, 0, cx, cy, z);
            Matrix.scaleM(view.mModel, 0, cardW, cardH, 1f);
            if (code > 0) {
                int ct = view.tex.obtainTexture(code, 0, 0);
                if (ct > 0) view.quad.drawQuadTex(view.mModel, ct, 1f);
                else view.quad.drawQuadColor(view.mModel, 0.35f, 0.35f, 0.40f, 1f);
            } else {
                int cover = view.tex.obtainCover(false);
                if (cover > 0) view.quad.drawQuadTex(view.mModel, cover, 1f);
            }
            n++;
        }
        int tex = obtainActTexture();
        if (tex > 0) {
            float spin = actSpinDegrees();
            // conti_act 置顶：不低于图标/自选场层阶梯（selfield 0.01、图标≤0.05）+0.01，
            // 且在 conti 卡堆（0.03+0.01n）之上一层
            float actZ = Math.max(0.06f, 0.03f + 0.01f * n + 0.03f);
            drawActIconAt(tex, cx, cy, actZ, cardW, spin);
        }
    }

    /** act 提示图标纹理（act.png）：仿 obtainTotalAtkTexture，首次请求异步上传，未就绪返回 -1 */
    private int obtainActTexture() {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(ACT_TEX_KEY);
        if (id != null) return id;
        if (!tex.beginRequest(ACT_TEX_KEY)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getActTexture();
                    if (src != null && !src.isRecycled()) b = src.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(ACT_TEX_KEY, b, true));
                else tex.cancelRequest(ACT_TEX_KEY);
            });
        } catch (Throwable t) {
            tex.cancelRequest(ACT_TEX_KEY);
        }
        return -1;
    }

    /** negated 无效徽记纹理（negated.png）：与 obtainActTexture 同一异步上传模式，未就绪返回 -1 */
    private int obtainNegatedTexture() {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(NEGATED_TEX_KEY);
        if (id != null) return id;
        if (!tex.beginRequest(NEGATED_TEX_KEY)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getNegatedTexture();
                    if (src != null && !src.isRecycled()) b = src.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(NEGATED_TEX_KEY, b, true));
                else tex.cancelRequest(NEGATED_TEX_KEY);
            });
        } catch (Throwable t) {
            tex.cancelRequest(NEGATED_TEX_KEY);
        }
        return -1;
    }
}
