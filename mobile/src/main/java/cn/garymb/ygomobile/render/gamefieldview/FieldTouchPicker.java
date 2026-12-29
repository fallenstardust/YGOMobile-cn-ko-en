package cn.garymb.ygomobile.render.gamefieldview;
import cn.garymb.ygomobile.render.field.FieldGeometry;

import android.opengl.Matrix;

import java.util.List;

import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;

/**
 * 触摸拾取（射线反投影，GameFieldView「触摸拾取」分栏）。
 * <p>
 * 手势识别（GestureDetector）已迁移至 GameFieldViewController，其识别出手势后经门面
 * {@code dispatchTap}/{@code dispatchHoldStart}/{@code dispatchHoldMove}/{@code resetHoldBrowse}
 * （另有 {@code dispatchLongPressEnd}）回调本类完成拾取与业务回调分发，拾取逻辑与旧 Canvas 版一致。
 * 绘制做了 X 镜像：命中点须镜像还原到真实场地坐标
 * 后再与卡数据比较。射线反投影用 {@link FieldCamera#pickInvVPSnapshot()} 的视逆投影快照，
 * 手卡 billboard 命中：与卡片所在屏幕平行平面精确求交后投到 right/up 轴得局部 uv（与绘制同源）；
 * 阶段按钮命中优先转发达 {@link PhaseButtonRenderer}。
 */
final class FieldTouchPicker {

    private final GameFieldView view;

    // === 按住浏览（长按成立后手指不抬起，移到别的卡片上逐卡切换卡片详情）===
    // 本次长按是否进入浏览态：起点落在卡片或卡片以外的区域都登记（用户规格：按住非卡片
    // 区域滑动，滑过哪张卡就显示哪张卡详情）；抬手、重新按下、第二指落下时复位。
    private boolean holdBrowseActive;
    // 本次按住中最近一次下发过详情、并已接管选中链（{@link #applyCardSelection}）的卡三元组；
    // holdPlayer < 0 表示按住后尚未滑到任何卡片。
    // 只记三元组而不记 ClientCard：堆叠区顶卡的 sequence 随张数变化，逐次重新拾取才不会锁死旧卡。
    private int holdPlayer = -1;
    private int holdLocation = -1;
    private int holdSequence = -1;

    FieldTouchPicker(GameFieldView view) {
        this.view = view;
    }

    /**
     * 点按手势统一入口：先试场内阶段按钮命中，再走高亮选区 / 卡片拾取
     */
    void handleTap(float x, float y) {
        GameFieldView.OnCardClickListener listener = view.cardClickListener;
        // 场内阶段按钮命中优先（当前阶段按钮也吞掉点击）；属于卡片以外的点击，
        // 同样通知宿主收起状态悬浮标签
        if (view.phase.handlePhaseButtonTap(x, y)) {
            if (listener != null) listener.onFieldBlankClick(x, y);
            return;
        }
        GameField f = view.field;
        if (listener == null || f == null) return;
        float[] ray = buildRay(x, y);
        if (ray == null) return;

        try {
            // 高亮选区优先（与 Canvas 版 handleTap 语义一致）
            int mask = view.highlightFieldMask;
            if (mask != 0) {
                float[] g = new float[2];
                if (planeHit(ray, 0.02f, g)) {
                    // 绘制做了 X 镜像，命中点镜像还原后才能与真实 zone 坐标比较
                    g[0] = FieldGeometry.mirrorX(g[0]);
                    for (int p = 0; p < 2; p++) {
                        for (int loc : new int[]{0x04, 0x08}) {
                            int max = (loc == 0x04) ? GameField.MAX_MONSTER_ZONE : GameField.MAX_SPELL_ZONE;
                            for (int i = 0; i < max; i++) {
                                if (!FieldGeometry.zoneContains(p, loc, i, g[0], g[1])) continue;
                                int bit = FieldGeometry.zoneBitPos(p, loc, i);
                                if (bit >= 0 && (mask & (1 << bit)) != 0) {
                                    // 选中被点格子：该格随之显示 selfield 高亮（drawing.cpp 悬停块）
                                    view.setSelectedCard(p, loc, i);
                                    view.applyShowMarks(null);
                                    listener.onZoneClick(p, loc, i, x, y);
                                    return;
                                }
                            }
                        }
                    }
                }
            }

            int[] hit = hitCard(ray, f);
            if (hit != null) {
                // 点击卡片 = 桌面悬停语义：选中链整组跟随（外框/手卡抬升/展示格 overlay/对象图标）
                applyCardSelection(f, hit[0], hit[1], hit[2]);
                listener.onCardClick(hit[0], hit[1], hit[2], x, y);
            } else if (hitContiAct(ray, f)) {
                // gframe event_handler.cpp POSITION_HINT（L2583-2586 悬停 / L1386-1393 点击 ShowMenu）：
                // 点击场地中央 conti_act（待效果结算）堆叠，弹出「效果处理」命令菜单；
                // 优先级在卡片拾取之后、空格子拾取之前（与 gframe 卡 hover 优先于 hint 区一致）
                listener.onContiActClick(x, y);
            } else {
                // 空格子拾取：命中场上格时仍置选中区，使 selfield/连接箭头随点击显示；
                // 未命中卡片：通知宿主收起状态悬浮标签
                applyZoneSelection(pickFieldZone(ray, f));
                listener.onFieldBlankClick(x, y);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 按住浏览入口：ACTION_DOWN 即调用（用户规格：不再等长按超时，按住不松开立刻触发），
     * 与 {@link #handleHoldMove} 配合“按下/滑过哪张卡就出哪张卡详情”。
     * <p>
     * 命中卡片时刷新详情与状态气泡（不弹菜单、不发应答），并把该卡登记为按住浏览的起点，
     * 后续手指在同一手势内移动由 {@link #handleHoldMove} 逐卡切换；命中卡片同时走与点击
     * 完全同一条选中链 {@link #applyCardSelection}：金色呼吸外框、手卡抬升、SetShowMark
     * 对象图标与展示格 overlay（selfield + 连接区域箭头）全部改随按住格，所见与点击该卡一致。
     * 区别仅在于本入口不发 {@code onCardClick}：短按抬起仍由点按拾取处理点击；长按（超过
     * 系统阈值）或拖动的抬手不产生点击（见 {@code GameFieldViewController}）。
     * <p>
     * 起点落在卡片以外的区域（场上空格/场外/阶段按钮）同样登记按住浏览（用户规格：按住非卡片
     * 区域滑动，滑过哪张卡就显示哪张卡详情），但起点本身不发 {@code onFieldLongPress}；落在场上
     * 空格时该格按点按口径接管（{@link #applyZoneSelection}：清掉卡片选中态并把 selfield 铺在该格），
     * 也不发 {@code onFieldBlankClick}（详情与气泡保持现状）；落在场外/阶段按钮等非场上格时
     * 不动任何选中态。
     */
    void handleHoldStart(float x, float y) {
        GameFieldView.OnCardClickListener listener = view.cardClickListener;
        GameField f = view.field;
        if (listener == null || f == null) return;
        float[] ray = buildRay(x, y);
        if (ray == null) return;
        try {
            holdBrowseActive = true;
            int[] hit = hitCard(ray, f);
            if (hit != null) {
                holdPlayer = hit[0];
                holdLocation = hit[1];
                holdSequence = hit[2];
                applyCardSelection(f, hit[0], hit[1], hit[2]);
                listener.onFieldLongPress(hit[0], hit[1], hit[2], x, y);
                return;
            }
            // 长按落在空格：与点击同口径接管该格选中；非场上格（场外/阶段按钮）则不改动选中
            int[] zone = pickFieldZone(ray, f);
            if (zone != null) applyZoneSelection(zone);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 按住浏览：按下后手指不抬起、滑过另一张卡片时，按新命中卡再次下发
     * {@link GameFieldView.OnCardClickListener#onFieldLongPress} 刷新卡片详情，并把选中链
     *（{@link #applyCardSelection}）改随新卡。按下点落在卡片以外的区域同样进入浏览
     *（见 {@link #handleHoldStart}），与卡片起点完全同规格——不触发点按回调、不弹命令菜单，
     * 选卡会话中也不会发出应答；卡片详情与状态气泡由宿主同步切换
     *（见 {@code GameFieldController#onFieldLongPress}）。
     * <p>去抖/护栏：①详情回调只在换卡时下发，避免逐事件重跑详情绑定
     *（含关键词可查的全卡表扫描）拖慢 UI 线程；②移到空白处保持上一张卡详情不变；③选中链则
     * 逐次重申（幂等且代价低），使其它窗口上的并发触摸偶尔抹掉选中态后手指一动即恢复。
     * <p>手卡抬高是悬停语义（用户规格）：滑过哪张手卡哪张抬高，手指离开该卡即回落原位
     *（清选中链）；离开判定用该卡未抬高的基准四边形，与进入悬停时的命中区一致，避免卡抬升后
     * 命中框上移、手指停在卡下缘时抬起/回落反复抖动。场上卡选中外框则保持到换卡或点其它位置。
     */
    void handleHoldMove(float x, float y) {
        if (!holdBrowseActive) return;
        GameFieldView.OnCardClickListener listener = view.cardClickListener;
        GameField f = view.field;
        if (listener == null || f == null) return;
        float[] ray = buildRay(x, y);
        if (ray == null) return;
        try {
            int[] hit = hitCard(ray, f);
            if (hit == null) {
                // 移到卡片以外：详情保持；手卡回落原位，场上卡外框重申
                if (holdPlayer >= 0) {
                    if (holdLocation == 0x02 && !holdsHandCardAtBaseline(ray, f)) {
                        applyZoneSelection(null);
                    } else {
                        applyCardSelection(f, holdPlayer, holdLocation, holdSequence);
                    }
                }
                return;
            }
            boolean changed = hit[0] != holdPlayer || hit[1] != holdLocation
                    || hit[2] != holdSequence;
            if (changed) {
                holdPlayer = hit[0];
                holdLocation = hit[1];
                holdSequence = hit[2];
            }
            applyCardSelection(f, hit[0], hit[1], hit[2]);
            if (changed) {
                listener.onFieldLongPress(hit[0], hit[1], hit[2], x, y);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 悬停中的手卡回落判定：手指是否仍在该卡未抬高时的基准四边形内。与
     * {@link #hitCard} 的手卡命中同一套 billboard 求交，只是把抬升量固定为 0——手卡翘起后
     * 命中框整体上移，若直接按当前抬升量判定，手指停在卡下缘会被误判为已离开而回落，
     * 下一事件又命中原位重新抬起，形成抖动；以基准四边形判定使进入/离开是同一区域。
     */
    private boolean holdsHandCardAtBaseline(float[] ray, GameField f) {
        ClientCard c;
        try {
            c = f.getCard(holdPlayer, holdLocation, holdSequence);
        } catch (Throwable e) {
            return false;
        }
        if (c == null) return false;
        return handCardHit(c, ray, view.cam.mCamRot, 0f);
    }

    /**
     * 卡片选中链（点按拾取与长按按住浏览共用同一实现）：置选中三元组（金色呼吸外框、手卡抬升
     * 与展示格 selfield/连接箭头的源，见 {@code FieldCardRenderer#isSelectedCard} 与
     * {@code SelectionOutlineRenderer#drawSelFieldOverlay}）并联动装备/永续对象/连锁对象三种图标
     *（SetShowMark）。只改视图侧视觉，不发出任何监听回调，故不会被选卡会话当作应答。
     */
    private void applyCardSelection(GameField f, int player, int location, int sequence) {
        view.setSelectedCard(player, location, sequence);
        try {
            view.applyShowMarks(f.getCard(player, location, sequence));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 场上空格子的选中接管（点按与长按共用同一实现）：命中格时把选中三元组落到该格，使其按
     * drawing.cpp 悬停块铺上 selfield（格上无卡，故不会出连接箭头），未命中（场外/堆叠区）则
     * 按点按口径清空选中态；两种情形都解除卡片的 SetShowMark 对象图标联动，同时也就清掉了
     * 卡片选中态（金色外框与手卡抬升）。不调任何监听回调，因此不会触发选卡应答或命令菜单。
     */
    private void applyZoneSelection(int[] zone) {
        if (zone != null) {
            view.setSelectedCard(zone[0], zone[1], zone[2]);
        } else {
            view.clearSelection();
        }
        view.applyShowMarks(null);
    }

    /**
     * 是否有手指正在按住浏览（按下即开启、尚未抬手/取消；起点命中卡片或卡片以外区域均可）：
     * 供外部点击取消选中的归属判定
     *（{@code GameFieldController#onOutsideGestureUp}）识别——手指还按在场上时选中链归决斗场所有
     */
    boolean isHoldBrowseActive() {
        return holdBrowseActive;
    }

    /**
     * 复位按住浏览登记（新按下 / 抬手、事件取消）：下次按下重新登记，
     * 避免上一手势的浏览态与三元组让新手势的移动误切换详情。只清按住登记而不清选中态：
     * 按住查看过哪张卡（或接管过哪个空格），抬手后该卡/该格就与点击过它一样保持选中，直到点了其它位置
     */
    void resetHoldBrowse() {
        holdBrowseActive = false;
        holdPlayer = -1;
        holdLocation = -1;
        holdSequence = -1;
    }

    /**
     * 长按结束入口：由控制器在 ACTION_UP/CANCEL 时调用，转发给业务方隐藏状态标签
     */
    void dispatchLongPressEnd() {
        GameFieldView.OnCardClickListener listener = view.cardClickListener;
        if (listener != null) {
            listener.onFieldLongPressEnd();
        }
    }

    /**
     * 长按气泡标签锚定用：把指定卡在屏幕上绘制的实际四边形投影为包围盒，
     * 返回 {centerX, topY, bottomY}（相对视图左上角，像素）；相机未就绪 / 取卡失败返回 null。
     * 复用与 drawCard 同一套卡片姿态（含手卡 billboard、对方卡 180° 翻转），
     * projectWorldPoint 已线程安全，可在 UI 线程调用。
     */
    float[] getCardScreenBounds(int player, int location, int sequence) {
        GameField f = view.field;
        if (f == null) return null;
        ClientCard c;
        try {
            c = f.getCard(player, location, sequence);
        } catch (Throwable e) {
            c = null;
        }
        if (c == null) return null;
        float[] model = new float[16];
        buildCardModelForPicking(c, model);
        float[][] corners = {
                {-0.5f, -0.5f}, {0.5f, -0.5f}, {-0.5f, 0.5f}, {0.5f, 0.5f},
        };
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (float[] k : corners) {
            float wx = model[0] * k[0] + model[4] * k[1] + model[12];
            float wy = model[1] * k[0] + model[5] * k[1] + model[13];
            float wz = model[2] * k[0] + model[6] * k[1] + model[14];
            float[] s = view.projectWorldPoint(wx, wy, wz);
            if (s == null) return null;
            if (s[0] < minX) minX = s[0];
            if (s[0] > maxX) maxX = s[0];
            if (s[1] < minY) minY = s[1];
            if (s[1] > maxY) maxY = s[1];
        }
        return new float[]{(minX + maxX) / 2f, minY, maxY};
    }

    /**
     * buildCardModel 的 UI 线程安全副本：不复用 GL 线程 scratch（mModelTmp），
     * 并在 camLock 下取 mCamRot 快照，供 getCardScreenBounds 复现卡片绘制姿态。
     */
    private void buildCardModelForPicking(ClientCard c, float[] out) {
        Matrix.setIdentityM(out, 0);
        if (c.location == 0x02 && !c.handEnter3D) {
            float[] cam = new float[16];
            synchronized (view.cam.camLock) {
                System.arraycopy(view.cam.mCamRot, 0, cam, 0, 16);
            }
            Matrix.translateM(out, 0, FieldGeometry.mirrorX(c.curX),
                    view.handY(c) + cam[5] * view.handLift(c), c.curZ + view.handLiftZ(c));
            float[] tmp = new float[16];
            Matrix.multiplyMM(tmp, 0, out, 0, cam, 0);
            System.arraycopy(tmp, 0, out, 0, 16);
            // 与 FieldCardRenderer 手卡 billboard 同步：绕卡片法线 180°（mCamRot·Rz(π)）
            Matrix.rotateM(out, 0, 180f, 0f, 0f, 1f);
            float hs = c.scaleAnim ? c.curScale : view.handScale(c);
            Matrix.scaleM(out, 0, FieldGeometry.CARD_W * hs, FieldGeometry.CARD_H * hs, 1f);
        } else {
            Matrix.translateM(out, 0, FieldGeometry.mirrorX(c.curX), c.curY, c.curZ);
            Matrix.rotateM(out, 0, (float) Math.toDegrees(-c.curRotY), 0f, 1f, 0f);
            Matrix.rotateM(out, 0, (float) Math.toDegrees(c.curRotX), 1f, 0f, 0f);
            Matrix.rotateM(out, 0, (float) Math.toDegrees(-c.curRotZ), 0f, 0f, 1f);
            float cs = c.scaleAnim ? c.curScale : 1f;
            Matrix.scaleM(out, 0, FieldGeometry.CARD_W * cs, FieldGeometry.CARD_H * cs, 1f);
        }
    }

    private float[] buildRay(float sx, float sy) {
        float[] inv = view.cam.pickInvVPSnapshot();
        int w = view.viewW;
        int h = view.viewH;
        float nx = 2f * sx / w - 1f;
        float ny = 1f - 2f * sy / h;
        float[] p0 = unproject(inv, nx, ny, -1f);
        float[] p1 = unproject(inv, nx, ny, 1f);
        if (p0 == null || p1 == null) return null;
        float dx = p1[0] - p0[0], dy = p1[1] - p0[1], dz = p1[2] - p0[2];
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6f) return null;
        return new float[]{p0[0], p0[1], p0[2], dx / len, dy / len, dz / len};
    }

    private static float[] unproject(float[] inv, float nx, float ny, float nz) {
        float[] v = {nx, ny, nz, 1f};
        float[] o = new float[4];
        Matrix.multiplyMV(o, 0, inv, 0, v, 0);
        if (Math.abs(o[3]) < 1e-6f) return null;
        return new float[]{o[0] / o[3], o[1] / o[3], o[2] / o[3]};
    }

    private static boolean planeHit(float[] ray, float zPlane, float[] out) {
        if (Math.abs(ray[5]) < 1e-6f) return false;
        float t = (zPlane - ray[2]) / ray[5];
        if (t < 0) return false;
        out[0] = ray[0] + ray[3] * t;
        out[1] = ray[1] + ray[4] * t;
        return true;
    }

    /**
     * 命中顺序与 Canvas 版一致：每方 怪兽/魔陷区 → 手牌 → 堆叠区
     */
    private int[] hitCard(float[] ray, GameField f) {
        try {
            float[] g = new float[2];
            boolean gOk = planeHit(ray, 0.02f, g);
            // 绘制做了 X 镜像：命中点镜像还原到真实场地坐标后再与卡数据比较
            if (gOk) g[0] = FieldGeometry.mirrorX(g[0]);

            float[] cam = view.cam.mCamRot;
            for (int p = 0; p < 2; p++) {
                if (gOk) {
                    for (int loc : new int[]{0x04, 0x08}) {
                        int max = (loc == 0x04) ? GameField.MAX_MONSTER_ZONE : GameField.MAX_SPELL_ZONE;
                        for (int i = 0; i < max; i++) {
                            if (FieldGeometry.zoneContains(p, loc, i, g[0], g[1]) && f.getCard(p, loc, i) != null) {
                                return new int[]{p, loc, i};
                            }
                        }
                    }
                }
                // 手卡 billboard 命中：与卡片所在屏幕平行平面（法线=相机后向轴 cam[8..10]）求交，
                // 再投到 right/up 轴得局部 uv。旧实现用固定 y 平面求交再比 (x,z)±0.45/0.75：
                // 在竖屏 90° 正俯视下手卡平面趋于水平，任意屏幕纵深的射线都穿过该平面，
                // 命中区与视觉卡框严重错位（点不中卡、误中邻卡）——改为精确平面求交后
                // 命中区与绘制四边形（buildCardModel：同中心/同轴向/同 CARD_W×CARD_H，我方手卡另乘 handScale）逐像素一致
                List<ClientCard> hand = f.players[p].hand;
                for (int i = hand.size() - 1; i >= 0; i--) {
                    ClientCard c;
                    try {
                        c = hand.get(i);
                    } catch (Throwable e) {
                        continue;
                    }
                    if (c == null) continue;
                    if (handCardHit(c, ray, cam, view.handLift(c))) {
                        return new int[]{p, 0x02, i};
                    }
                }
                if (gOk) {
                    for (int loc : new int[]{0x01, 0x40, 0x10, 0x20}) {
                        float[] c = FieldGeometry.pileCenter(p, loc);
                        if (c == null) continue;
                        if (Math.abs(g[0] - c[0]) <= FieldGeometry.PILE_W / 2f && Math.abs(g[1] - c[1]) <= FieldGeometry.PILE_H / 2f) {
                            int count = f.getCardCount(p, loc);
                            if (count > 0) return new int[]{p, loc, count - 1};
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 中央 conti_act（待效果结算）堆叠命中：矩形与 {@link FieldBoardRenderer#drawContiGrid}
     * 同源——中心 (FIELD_CENTER_X, 0)、宽 0.9 × 高 0.9×254/177。卡堆在绘制空间直接以
     * FIELD_CENTER_X 平移绘制（不经 mirrorX），故命中在绘制空间直接比较，不做镜像还原；
     * z 平面取卡堆中上层（0.05），保证在堆叠厚度范围内射线能稳定求交。
     */
    private boolean hitContiAct(float[] ray, GameField f) {
        if (!f.contiAct || f.contiCards == null || f.contiCards.isEmpty()) return false;
        float[] g = new float[2];
        if (!planeHit(ray, 0.05f, g)) return false;
        return Math.abs(g[0] - FieldGeometry.FIELD_CENTER_X) <= 0.45f
                && Math.abs(g[1]) <= 0.45f * 254f / 177f;
    }

    /**
     * 拾取命中的场上格（MZONE/SZONE）：对位 drawing.cpp DrawBackGround 悬停块给
     * hovered_location/hovered_sequence 赋值的条件（MR<4 排除额外怪兽区 seq>4、
     * MR>=4 排除灵摆区 seq>5）；无命中返回 null
     */
    private int[] pickFieldZone(float[] ray, GameField f) {
        float[] g = new float[2];
        if (!planeHit(ray, 0.02f, g)) return null;
        // 绘制做了 X 镜像，命中点镜像还原后才能与真实 zone 坐标比较
        g[0] = FieldGeometry.mirrorX(g[0]);
        boolean mr4 = f.dInfo.duelRule >= 4;
        for (int p = 0; p < 2; p++) {
            for (int loc : new int[]{0x04, 0x08}) {
                int max = (loc == 0x04) ? GameField.MAX_MONSTER_ZONE : GameField.MAX_SPELL_ZONE;
                for (int i = 0; i < max; i++) {
                    if (!mr4 && loc == 0x04 && i > 4) continue;
                    if (mr4 && loc == 0x08 && i > 5) continue;
                    if (FieldGeometry.zoneContains(p, loc, i, g[0], g[1])) return new int[]{p, loc, i};
                }
            }
        }
        return null;
    }

    /**
     * 手卡 billboard 命中：与卡片所在屏幕平行平面（法线=相机后向轴 cam[8..10]）求交，
     * 再投到 right/up 轴得局部 uv（与绘制同源，lift 为抬升量）。命中返回 true。
     */
    private boolean handCardHit(ClientCard c, float[] ray, float[] cam, float lift) {
        // 卡中心（绘制空间，与 buildCardModel 同源：X 镜像、抬高沿相机 up 轴）
        float cx = FieldGeometry.mirrorX(c.curX);
        float cy = view.handY(c) + cam[5] * lift;
        float cz = c.curZ + cam[6] * lift;
        float nx = cam[8], ny = cam[9], nz = cam[10];
        float denom = nx * ray[3] + ny * ray[4] + nz * ray[5];
        if (Math.abs(denom) < 1e-6f) return false;
        float t = (nx * (cx - ray[0]) + ny * (cy - ray[1]) + nz * (cz - ray[2])) / denom;
        if (t < 0) return false;
        float dx = ray[0] + ray[3] * t - cx;
        float dy = ray[1] + ray[4] * t - cy;
        float dz = ray[2] + ray[5] * t - cz;
        // right 轴 cam[0..2] / up 轴 cam[4..6]（billboard 正交归一）：局部坐标归一到 ±0.5
        // 我方手卡竖屏按横屏同尺寸放大（handScale），分母同步乘倍率使命中框不缩水
        float hs = view.handScale(c);
        float u = (dx * cam[0] + dy * cam[1] + dz * cam[2]) / (FieldGeometry.CARD_W * hs);
        float v = (dx * cam[4] + dy * cam[5] + dz * cam[6]) / (FieldGeometry.CARD_H * hs);
        return Math.abs(u) <= 0.53f && Math.abs(v) <= 0.53f;
    }

    private static boolean planeHitY(float[] ray, float yPlane, float[] outXZ) {
        if (Math.abs(ray[4]) < 1e-6f) return false;
        float t = (yPlane - ray[1]) / ray[4];
        if (t < 0) return false;
        outXZ[0] = ray[0] + ray[3] * t;
        outXZ[1] = ray[2] + ray[5] * t;
        return true;
    }
}
