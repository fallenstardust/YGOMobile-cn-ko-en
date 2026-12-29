package cn.garymb.ygomobile.render.card;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.render.field.FieldGeometry;
import cn.garymb.ygomobile.render.field.FieldTextureManager;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.render.field.GLQuadBatch;
import cn.garymb.ygomobile.render.field.TextureLoader;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.opengl.GLES30;
import android.opengl.Matrix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.utils.YGOUtil;

/**
 * 场上卡片状态叠加图标 / 连锁图标 / 攻击宣言绿色弧形流动动画（GameFieldView「场上卡片状态图标」分栏）。
 * <p>
 * 逐行对齐 gframe drawing.cpp（DrawCard 状态图标 L653-719、DrawMisc 连锁 L883-902、攻击弧
 * GenArrow + attack_sv 流动窗口），materials.cpp vSymbol/vNegate/vPScale/vChainNum。独占攻击弧
 * 3D 逐顶点色程序与动态 VAO/VBO（{@link #initArrow()} 由门面 onSurfaceCreated 调用），
 * 复用门面底层绘制原语与 {@link FieldTextureManager} 纹理缓存。
 */
public final class CardOverlayRenderer {

    private final GameFieldView view;

    // === 场上卡片状态图标 / 连锁图标（materials.cpp vSymbol/vNegate/vPScale + drawing.cpp DrawCard/DrawMisc）===
    // 键域必须避开 fieldTexKey(-10..-13) 与 scale(-200..)，否则 number 等图标会误取场地底板纹理
    private static final long EQUIP_TEX_KEY = -50L;
    private static final long TARGET_TEX_KEY = -51L;
    private static final long CHAIN_TARGET_TEX_KEY = -52L;
    // 无效徽记与场地标注格底（FieldBoardRenderer）为同一张 negated.png：共用纹理管理器发布的同一键（-5），-53 作废不得再给其他贴图取用
    private static final long NEGATED_TEX_KEY = FieldTextureManager.NEGATED_TEX_KEY;
    private static final long CHAIN_TEX_KEY = -54L;
    private static final long CHAIN_NUM_TEX_KEY = -55L;
    private static final long ATTACK_TEX_KEY = -56L;
    private static final int IC_EQUIP = 0, IC_TARGET = 1, IC_CHAIN_TARGET = 2, IC_NEGATED = 3, IC_CHAIN = 4, IC_ATTACK = 5;
    // tAttack 攻击可宣言标记（drawing.cpp L685-693）：atkdy=sin(atkframe)，atkframe+=0.1/帧@60fps≈6rad/s；
    // 相对卡片(0.7×1.0)沿场地纵轴偏移 (atkdy/4+0.35)*卡高，指向敌方一侧，对方半场绕法线转 180°
    private static final float ATTACK_BOB_RAD_PER_MS = 0.006f;
    private static final float ATTACK_OFF_BASE = 0.35f;
    // 战斗宣言阶段窗口（ocgcoreenums.DuelPhase）：BATTLE_START=0x08、BATTLE_STEP=0x10，
    // 即回合玩家在造成伤害前可宣言攻击的阶段，用于对方可攻击怪兽的近似判定
    private static final int BATTLE_DECLARE_MASK = 0x08 | 0x10;
    // ocgcore common.h：STATUS_DISABLED=0x1 STATUS_FORBIDDEN=0x4000000 LOCATION_ONFIELD=0xc POS_FACEUP=0x5
    private static final int STATUS_DISABLED = 0x0001;
    private static final int STATUS_FORBIDDEN = 0x4000000;
    private static final int LOCATION_ONFIELD = 0x0c;
    private static final int POS_FACEUP = 0x5;
    // number.png 连锁序号精灵 5 列网格单元（对齐 materials.cpp vChainNum 0.19375×0.2421875）
    private static final float CHAIN_NUM_U_CELL = 0.19375f;
    private static final float CHAIN_NUM_V_CELL = 0.2421875f;
    // vSymbol(0.7×0.7)=满卡宽×0.7卡高；vNegate(0.5×0.5)相对卡片 0.714 宽×0.5 高、中心略偏下
    private static final float SYMBOL_H_FRAC = 0.7f;
    private static final float NEGATE_W_FRAC = 0.5f / 0.7f;
    private static final float NEGATE_H_FRAC = 0.5f;
    private static final float NEGATE_Y_OFF_FRAC = -0.03f;
    // z 层阶梯：卡片 curZ → 灵摆刻度图 +0.02 → 状态图标 +0.03（刻度+0.01）
    // → 攻击箭头 +0.04，逐层不共面防条栅
    private static final float SCALE_Z_OFF = 0.02f;
    private static final float ICON_Z_OFF = 0.03f;
    /** CardType.Pendulum 位（ocgcore.enums.CardType.Pendulum = 0x1000000） */
    private static final int TYPE_PENDULUM = 0x1000000;
    // 怪兽卡类型位（ocgcore common.h TYPE_MONSTER）：攻击箭头近似判断只允许作用于怪兽
    private static final int TYPE_MONSTER = 0x1;

    // === 可发动/召唤/特殊召唤卡片角位呼吸绿点（CmdMenuDialog「发动」/「召唤」/「特殊召唤」按钮的可视化提示）===
    // 判据与 CmdMenuDialog.buildCardCommandMenu 一致：cmdFlag 含 COMMAND_ACTIVATE（发动，
    // 由 CommandDataParser 在真实入列 activatableCards 时置位）或 COMMAND_SPSUMMON（特殊召唤，
    // 仅 idle 阶段且入列 spsummonableCards 时置位）；手卡另纳入 COMMAND_SUMMON（通常召唤）。
    // 绿点置于卡片角位顶点，alpha 随时间正弦呼吸。cmdFlag 仅下发给当前可操作的本地玩家，
    // 故不会在对方卡上误显。
    private static final int COMMAND_ACTIVATE_OR_SPSUMMON =
            GameEngine.COMMAND_ACTIVATE | GameEngine.COMMAND_SPSUMMON;
    // 手卡额外纳入 COMMAND_SUMMON：手卡点击可出现「召唤」按钮（idle 通常召唤，
    // CommandDataParser 对 summonableCards 置位）时也显示绿点，与「特殊召唤」一致。
    private static final int HAND_DOT_MASK =
            GameEngine.COMMAND_ACTIVATE | GameEngine.COMMAND_SPSUMMON | GameEngine.COMMAND_SUMMON;
    // 怪兽区额外纳入 COMMAND_REPOS（反转召唤）：里侧守备表示的怪兽点击可出 CmdMenuDialog 的
    // 「反转召唤」按钮（CmdMenuDialogBase 以 COMMAND_REPOS 收集 SYS_FLIP）时，在其右上顶点显示
    // 与手卡同款的呼吸点；反转召唤非「发动」（不含 COMMAND_ACTIVATE 位），按颜色规则走蓝色。
    private static final int MONSTER_DOT_MASK =
            GameEngine.COMMAND_ACTIVATE | GameEngine.COMMAND_SPSUMMON | GameEngine.COMMAND_REPOS;
    // 绿点尺寸：小圆点（程序化生成的圆点纹理），直径为固定世界尺寸，圆心正落在
    // 卡片自身朝向的右上角直角点上（局部坐标 (0.5,0.5)），比旧版内缩的方块更靠右上角。
    private static final long ACT_DOT_TEX_KEY = -57L;
    // 颜色细致区分（用户规格）：菜单含「发动」按钮（cmdFlag 置 COMMAND_ACTIVATE）→ 绿点；
    // 不含发动但仍有其他命令按钮（召唤/特殊召唤）→ 蓝点，两套圆点纹理按位选贴图
    private static final long ACT_DOT_TEX_KEY_BLUE = -58L;
    // 直径由旧 0.055f 适度增大，使手卡/场上/灵摆卡的可发动提示更醒目。
    private static final float ACT_DOT_DIAM = 0.1f;
    private static final float ACT_DOT_LIFT = 0.02f;
    private static final float ACT_DOT_BREATH_RAD_PER_MS = 0.006f;
    // 色值取荧光色资源（colors.xml）：绿点 neon_green 荧光绿、蓝点 neon_blue 荧光蓝，
    // 高饱和亮色在手卡/场图上对比度最高（用户规格：最醒目的荧光蓝/荧光绿）
    private static final int ACT_DOT_COLOR = YGOUtil.c(R.color.neon_green);
    private static final int ACT_DOT_COLOR_BLUE = YGOUtil.c(R.color.neon_blue);

    // === 攻击宣言绿色弧形流动动画（materials.cpp GenArrow + drawing.cpp L1504-1513）===
    // 逐顶点 3D 位置 + RGBA 颜色，用透视 mVP 绘制一条从攻击者越过目标、拱起于场地上方的绿带，
    // 颜色 alpha 随流动窗口沿弧滑动（对齐 attack_sv 窗口，C++ 基绿 0xc000ff00）。
    private static final String VS_ARROW =
            "#version 300 es\n" +
                    "layout(location=0) in vec3 aPos;\n" +
                    "layout(location=1) in vec4 aColor;\n" +
                    "uniform mat4 uMVP;\n" +
                    "out vec4 vColor;\n" +
                    "void main(){ vColor=aColor; gl_Position=uMVP*vec4(aPos,1.0); }\n";

    private static final String FS_ARROW =
            "#version 300 es\n" +
                    "precision mediump float;\n" +
                    "in vec4 vColor;\n" +
                    "out vec4 fragColor;\n" +
                    "void main(){ fragColor=vColor; }\n";

    // GenArrow 共 40 顶点（i=0..18 两侧绿带 + 36/37 箭头翼 + 38/39 箭头尖），stride=3+4=7 float
    private static final int ARROW_MAX_VERTS = 40;
    private static final int ARROW_STRIDE_FLOATS = 7;
    private static final long ATTACK_ARC_MS = 620L;   // 对齐 WaitFrameSignal(40)≈667ms，按要求略缩短以加快整体演出
    // drawing.cpp L1510：每帧仅绘制 12 个顶点（6 对绿带）的滑动窗口；此处把窗口起点按展示时长
    // 连续推进（消除 C++ attack_sv 每帧+4 离散跳档的掉帧观感），沿弧循环跳跃 ARROW_JUMP_TIMES 次。
    // 跳跃次数由 3 增至 5、展示时长由 900 缩至 620：箭头沿弧流速约为原 3/900 的 2.4 倍（5/620）。
    private static final int ARROW_WINDOW_VERTS = 12;
    private static final int ARROW_JUMP_TIMES = 5;
    private static final float ARROW_COLOR_A = 0xc0 / 255f; // materials.cpp GenArrow 0xc000ff00 alpha

    // 攻击弧 3D 逐顶点色程序 / 动态 VAO-VBO / 顶点暂存缓冲（仅 GL 线程访问）
    private int arrowProg, arrowLocMVP;
    private int arrowVao, arrowVbo;
    private FloatBuffer arrowBuf;
    // 攻击弧显示期间需隐藏的 tAttack(attack.png) 浮动箭头：即当前弧线起点攻击者
    private ClientCard hideAttackCard;
    /** 已选定为当前攻击目标的对方怪兽：攻击弧展示期内不再在其卡上绘制 attack 浮动箭头 */
    private ClientCard hideAttackTarget;
    /**
     * 攻击弧正在展示的整段期间：场上所有卡上的 attack.png 浮动箭头一并隐藏（用户规格）。
     * C++ 里这份抑制不是逐卡做的：宣言攻击的应答一发出，{@code DuelClient::SendResponse} 就对
     * MSG_SELECT_BATTLECMD 调 {@code ClearCommandFlag()}（duelclient.cpp L4511-4515），所有卡的
     * COMMAND_ATTACK 同时清零，故绿色拱形箭头播放期间没有任何卡还带着上下晃动的攻击贴图。
     * 本端 cmdFlag 由后续询问才重设，这里在渲染层按同一观感整段抑制，避免弧线与其他仍可攻击怪兽
     * 的浮动箭头同屏并存（用户反馈「视觉上和 C++ 不一致」的直接来源）。
     */
    private boolean hideAllAttackIcons;

    // 可发动绿点专用矩阵 scratch：buildCardModel 内部会占用 view.mModelTmp 作手卡 billboard 临时量，
    // 不能把 mModelTmp 同时作为其 out，故本处用独立数组避免 multiplyMM 结果/源同数组的未定义行为。
    private final float[] dotModel = new float[16];

    public CardOverlayRenderer(GameFieldView view) {
        this.view = view;
    }

    /**
     * 攻击弧 3D 逐顶点色程序与动态 VAO/VBO（每帧 glBufferSubData 更新顶点）：由门面 onSurfaceCreated 调用。
     */
    public void initArrow() {
        arrowProg = GLQuadBatch.createProgram(VS_ARROW, FS_ARROW);
        arrowLocMVP = GLES30.glGetUniformLocation(arrowProg, "uMVP");
        int[] avaos = new int[1], avbos = new int[1];
        GLES30.glGenVertexArrays(1, avaos, 0);
        arrowVao = avaos[0];
        GLES30.glGenBuffers(1, avbos, 0);
        arrowVbo = avbos[0];
        arrowBuf = ByteBuffer.allocateDirect(ARROW_MAX_VERTS * ARROW_STRIDE_FLOATS * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        GLES30.glBindVertexArray(arrowVao);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, arrowVbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, ARROW_MAX_VERTS * ARROW_STRIDE_FLOATS * 4,
                null, GLES30.GL_DYNAMIC_DRAW);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, ARROW_STRIDE_FLOATS * 4, 0);
        GLES30.glEnableVertexAttribArray(1);
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, ARROW_STRIDE_FLOATS * 4, 3 * 4);
        GLES30.glBindVertexArray(0);
    }

    /**
     * 场上卡片正上方的状态叠加图标（对齐 drawing.cpp DrawCard L653-719）。
     * 装备/对象/连锁对象/效果无效按 C++ 严格 else-if 优先级。灵摆刻度：MR4 由
     * {@link #drawPendulumScaleOverlay} 叠加 tLScale/tRScale 宝石贴图（对齐 drawing.cpp
     * vPScale 整卡足迹），并由 {@link FieldHudRenderer} 在卡片顶角绘制刻度数字（两者共存）；
     * MR3 额外灵摆区 seq6/7 已在纹理侧烘焙刻度保持原样。
     * 仅遍历怪兽区/魔陷区（场上卡）。
     */
    public void drawFieldCardOverlays(GameField f) {
        if (f == null) return;
        // 攻击宣言弧线显示期间隐藏攻击者的 attack.png 浮动箭头（对齐 C++：
        // MSG_ATTACK 时 attacker 的 cmdFlag 已随询问结束清空，弧线期间不再绘制 tAttack）；
        // 同理，已被选定为攻击目标的怪兽（arcTarget）卡上也不再显示攻击箭头
        hideAttackCard = null;
        hideAttackTarget = null;
        hideAllAttackIcons = false;
        if (f.arcAttacker != null) {
            long el = view.animTimeMs - f.arcStartMs;
            // 与 drawAttackArc 同源：小负值视为窗口内（竞态首帧仍抑制 attack.png，避免闪一帧浮动箭头）
            if (el <= ATTACK_ARC_MS) {
                hideAttackCard = f.arcAttacker;
                hideAttackTarget = f.arcTarget;
                // 弧线一开播就整段抑制所有卡的 attack.png（对齐 C++ 应答时 ClearCommandFlag 的效果）
                hideAllAttackIcons = true;
            }
        } else if (f.arcAttacker == null && f.selectAttacking != null) {
            /** 战斗阶段点击「攻击宣言」选中的怪兽：cmdFlag 已清空但尚未进入 arcAttacker，
             *   此时应立即隐藏其 attack.png 浮动箭头，避免玩家误以为可继续宣言多次攻击（用户反馈）。 */
            hideAttackCard = f.selectAttacking;
        }
        /** 关键修复：已选定为攻击目标的对方怪兽（arcTarget），无论弧是否启动，都应立即隐藏
         *   其 attack.png 浮动箭头——箭头只应标记攻击者，不应出现在目标卡上（用户反馈核心点）。 */
        if (f.arcTarget != null) {
            hideAttackTarget = f.arcTarget;
        }
        boolean mr4 = f.dInfo.duelRule >= 4;
        // 对方战斗阶段（攻击宣言窗口 BATTLE_START/BATTLE_STEP）：服务端不会把对方的 battle cmd
        // 下发到本地（其 SELECT_BATTLE_CMD 只发给操作方），故对方怪兽 cmdFlag 恒为 0、无法走常规
        // COMMAND_ATTACK 分支。此处以「对方回合 + 战斗宣言阶段 + 表侧攻击表示」近似判断其可攻击怪兽，
        // 补绘与我方一致的 attack.png 浮动箭头。
        // Do not show attack.png floating arrow on opponent's monsters during their battle phase;
        // the green attack arc (drawAttackArc) already communicates attack actions clearly.
        boolean oppAttackHint = false;
        for (int p = 0; p < 2; p++) {
            overlayCardList(f.players[p].monsterZone, mr4, oppAttackHint);
            // 魔陷区卡一律不套用战斗阶段近似提示：攻击箭头只标记可宣言攻击的怪兽，
            // 修复「对方战斗阶段连场上非怪兽卡也显示 attack 贴图动画」
            overlayCardList(f.players[p].spellZone, mr4, false);
        }
    }

    /**
     * 可发动 / 特殊召唤卡片右上角的呼吸提示点：遍历双方手卡与场上（怪兽区/魔陷区），
     * 对 cmdFlag 含 COMMAND_ACTIVATE|COMMAND_SPSUMMON（手卡另纳入 COMMAND_SUMMON，
     * 即点击会弹 CmdMenuDialog 按钮）的卡片，在其屏幕右上顶点直角点上绘一枚随时间呼吸的
     * 小圆点（灵摆带屏幕右侧卡除外）；颜色按菜单内容区分：含「发动」按钮→绿，
     * 仅召唤/特殊召唤等其他按钮→蓝。
     */
    public void drawActivatableDots(GameField f) {
        if (f == null) return;
        // 呼吸 alpha：0.55 + 0.45*sin(t)，animTimeMs 为毫秒时间戳，以 double 计相位避免 float 丢精度
        float dy = (float) Math.sin((double) view.animTimeMs * ACT_DOT_BREATH_RAD_PER_MS);
        float alpha = 0.55f + 0.45f * dy;
        boolean mr4 = f.dInfo.duelRule >= 4;
        // EFFECT_YN 询问中的卡（用户规格：诱发效果被询问是否发动时角位也显示呼吸绿点）：
        // 不依赖 cmdFlag（询问窗展示时置入、应答/dismiss 清除），同批同相位呼吸
        ClientCard ynAsking = f.effectYnAsking;
        for (int p = 0; p < 2; p++) {
            activatableDotList(f.players[p].hand, alpha, false, mr4, HAND_DOT_MASK, ynAsking);
            activatableDotList(f.players[p].monsterZone, alpha, false, mr4, MONSTER_DOT_MASK, ynAsking);
            activatableDotList(f.players[p].spellZone, alpha, true, mr4, COMMAND_ACTIVATE_OR_SPSUMMON, ynAsking);
        }
    }

    private void activatableDotList(List<ClientCard> list, float alpha,
                                    boolean spellZone, boolean mr4, int mask,
                                    ClientCard ynAsking) {
        if (list == null) return;
        try {
            for (int i = 0, n = list.size(); i < n; i++) {
                ClientCard c;
                try {
                    c = list.get(i);
                } catch (Throwable e) {
                    continue;
                }
                if (c == null || c.is_moving) continue;
                boolean ynDot = ynAsking != null && c == ynAsking;
                if (!ynDot && (c.cmdFlag & mask) == 0) continue;
                drawActivatableDot(c, alpha, spellZone, mr4, ynDot);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 单卡角位呼吸提示点（含「发动」→绿纹理，否则蓝纹理）：复用 buildCardModel 得到卡片姿态（含手卡 billboard），
     *  把一枚小圆点纹理的圆心平移到卡片矩形的角位顶点上：手卡贴屏幕左上顶点，
     *  场上卡默认贴屏幕右上顶点；灵摆魔陷带屏幕右侧的卡为例外（刻度文字占右上顶点），绿点改贴左上顶点。
     *  卡片局部空间非等比（CARD_W×CARD_H），按 1/CARD_W、1/CARD_H 反向缩放 x/y 使屏幕上呈正圆；
     *  抬升沿世界 +z（相机恒在上方）而非卡片局部 +z，保证盖放/竖立卡不被卡面遮挡。 */
    private void drawActivatableDot(ClientCard c, float alpha,
                                    boolean spellZone, boolean mr4, boolean forceActivate) {
        // 颜色按菜单内容细致区分（用户规格）：cmdFlag 含 COMMAND_ACTIVATE 时点击菜单必出
        // 「发动」（buildCardCommandMenu 以该位收集 activateList），绿点；不含发动而有
        // 「召唤/特殊召唤」等其他按钮时蓝点；EFFECT_YN 询问卡不经 cmdFlag（forceActivate）恒绿
        boolean hasActivate = forceActivate || (c.cmdFlag & GameEngine.COMMAND_ACTIVATE) != 0;
        int tex = obtainActivatableDotTexture(hasActivate);
        if (tex <= 0) return;
        final float[] m = dotModel;
        view.card.buildCardModel(c, m);
        // 屏幕右上角：绘制空间经 mirrorX 后 +x=屏幕左、−y=屏幕上（+y 靠相机），故取
        // 世界 y 最小（屏幕顶）的角、其中世界 x 最小（屏幕右）者为屏幕右上顶点；
        // 需同时计入绕 Z 旋转（对方 180°、守备 ±90°）与绕 X 翻面（盖放卡 cos(rotX)<0
        // 时局部 y 在世界 y 上取反），否则同一局部角会落到屏幕左下/右下。
        // 灵摆带例外：魔陷区表侧灵摆卡且卡片中心落在屏幕右侧（mirrorX(curX)<中轴），
        // 右上顶点让位给刻度文字，绿点改贴左上顶点（屏幕顶角中取世界 x 最大）。
        boolean pendulumRight = false;
        if (spellZone && c.location == 0x08 && (c.type & TYPE_PENDULUM) != 0 && c.isFaceUp()) {
            boolean strip = mr4 ? (c.sequence == 0 || c.sequence == 4)
                    : (c.sequence == 6 || c.sequence == 7);
            pendulumRight = strip && FieldGeometry.mirrorX(c.curX) < FieldGeometry.FIELD_CENTER_X;
        }
        // 手卡（location 0x02）走相机 billboard、不进下面的四角搜罗，直接用局部角点：
        // 新 billboard 矩阵（mCamRot·Rz(π)）局部 +x=屏幕左、+y=屏幕下，故 (+0.5,-0.5) 为
        // 屏幕左上顶点（手卡绿点按要求贴左上角）。
        // 场上卡 cornerX 初值仅作占位，实际由下方按旋转解算出屏幕右上/左上顶点。
        float cornerX = 0.5f, cornerY = (c.location == 0x02) ? -0.5f : 0.5f;
        if (c.location != 0x02) {
            float a = -c.curRotZ; // buildCardModel 实际绕 Z 旋转角为 -curRotZ
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            float cx = (float) Math.cos(c.curRotX); // 绕 X 翻面：盖放时局部 y 在世界 y 上取反
            float bestX = Float.POSITIVE_INFINITY, bestY = Float.POSITIVE_INFINITY;
            for (int q = 0; q < 4; q++) {
                float lx = ((q & 1) == 0 ? -0.5f : 0.5f) * FieldGeometry.CARD_W;
                float ly = ((q & 2) == 0 ? -0.5f : 0.5f) * FieldGeometry.CARD_H;
                float lyw = ly * cx;
                float wx = ca * lx - sa * lyw;
                float wy = sa * lx + ca * lyw;
                boolean better = wy < bestY - 1e-6f
                        || (Math.abs(wy - bestY) <= 1e-6f
                        && (pendulumRight ? wx > bestX : wx < bestX));
                if (better) {
                    bestX = wx;
                    bestY = wy;
                    cornerX = lx / FieldGeometry.CARD_W;
                    cornerY = ly / FieldGeometry.CARD_H;
                }
            }
        }
        float sx = ACT_DOT_DIAM / FieldGeometry.CARD_W;
        float sy = ACT_DOT_DIAM / FieldGeometry.CARD_H;
        Matrix.translateM(m, 0, cornerX, cornerY, 0f);
        Matrix.scaleM(m, 0, sx, sy, 1f);
        m[14] += ACT_DOT_LIFT; // 平移分量已含卡片姿态，直接沿世界 +z 抬升恒朝向相机一侧
        view.quad.drawQuadTex(m, tex, alpha);
    }

    private void overlayCardList(List<ClientCard> list, boolean mr4, boolean oppAttackHint) {
        if (list == null) return;
        try {
            for (int i = 0, n = list.size(); i < n; i++) {
                ClientCard c;
                try {
                    c = list.get(i);
                } catch (Throwable e) {
                    continue;
                }
                if (c == null) continue;
                overlayCardStatus(c, mr4, oppAttackHint);
            }
        } catch (Throwable ignored) {
        }
    }

    private void overlayCardStatus(ClientCard c, boolean mr4, boolean oppAttackHint) {
        if (c.is_moving) return;
        // z 层：装备/对象/连锁对象/无效图标在灵摆刻度图（lscale，curZ+0.02）上再高 0.01f
        if (c.is_showequip) {
            drawFieldIcon(c, obtainIconTexture(EQUIP_TEX_KEY, IC_EQUIP), 1f, SYMBOL_H_FRAC, 0f, ICON_Z_OFF);
        } else if (c.is_showtarget) {
            drawFieldIcon(c, obtainIconTexture(TARGET_TEX_KEY, IC_TARGET), 1f, SYMBOL_H_FRAC, 0f, ICON_Z_OFF);
        } else if (c.is_showchaintarget) {
            drawFieldIcon(c, obtainIconTexture(CHAIN_TARGET_TEX_KEY, IC_CHAIN_TARGET), 1f, SYMBOL_H_FRAC, 0f, ICON_Z_OFF);
        } else if ((c.status & (STATUS_DISABLED | STATUS_FORBIDDEN)) != 0
                && (c.location & LOCATION_ONFIELD) != 0 && (c.position & POS_FACEUP) != 0) {
            drawFieldIcon(c, obtainIconTexture(NEGATED_TEX_KEY, IC_NEGATED),
                    NEGATE_W_FRAC, NEGATE_H_FRAC, NEGATE_Y_OFF_FRAC * FieldGeometry.CARD_H, ICON_Z_OFF);
        }
        // 灵摆刻度贴图：MR4 在灵摆区（seq0 左 / seq4 右）表侧灵摆卡上叠加 tLScale/tRScale
        // 宝石贴图（对齐 drawing.cpp L695-719 vPScale：整卡足迹、仅平移到卡中心不随卡旋转）；
        // 与 FieldHudRenderer 绘制的卡片顶角刻度数字共存。MR3 额外灵摆区 seq6/7 已在纹理侧
        // 烘焙刻度（compositePendulum），此处不重复叠加。
        drawPendulumScaleOverlay(c, mr4);
        // 可攻击宣言的怪兽：在其上方绘制上下浮动的 tAttack 箭头（对齐 drawing.cpp L685-693）；
        // 攻击弧线显示期间整段抑制本贴图（见 {@link #hideAllAttackIcons}），攻击语义只留滑动的绿色箭头动画；
        // 弧线未启而仅为攻击者/目标抑制的两张卡仍按 hideAttackCard/hideAttackTarget 单独排除。
        // 我方：cmdFlag 含 COMMAND_ATTACK（由 battle cmd 精确置位）；
        // 对方：战斗宣言阶段的表侧攻击表示怪兽，近似判断（收不到对方 battle cmd）；
        // 必须叠加 TYPE_MONSTER 门槛，否则魔陷区盖卡揭开后 position 同为攻击表示会误显示箭头。
        boolean showAttack = !hideAllAttackIcons
                && ((c.cmdFlag & GameEngine.COMMAND_ATTACK) != 0
                || (oppAttackHint && (c.type & TYPE_MONSTER) != 0
                    && c.controler == 1 && c.isFaceUp() && c.isAttack()));
        if (showAttack && c != hideAttackCard && c != hideAttackTarget) {
            drawAttackIcon(c);
        }
    }

    /**
     * 场上可攻击怪兽的 tAttack 动画箭头：沿场地纵轴朝敌方一侧上下浮动，对方半场绕法线转 180°，
     * 尺寸与装备/对象图标一致（vSymbol 0.7×0.7）。对齐 drawing.cpp DrawCard 攻击命令标记分支。
     */
    private void drawAttackIcon(ClientCard c) {
        int tex = obtainIconTexture(ATTACK_TEX_KEY, IC_ATTACK);
        if (tex <= 0) return;
        // animTimeMs 为绝对毫秒时间戳，须以 double 计算相位，否则 float 在 ~1e10 量级丢精度导致抖动
        float dy = (float) Math.sin((double) view.animTimeMs * ATTACK_BOB_RAD_PER_MS);
        float mag = (dy / 4f + ATTACK_OFF_BASE) * FieldGeometry.CARD_H;
        float yOff = (c.controler == 0 ? -1f : 1f) * mag;
        float rotDeg = c.controler == 0 ? 0f : 180f;
        Matrix.setIdentityM(view.mModel, 0);
        Matrix.translateM(view.mModel, 0, FieldGeometry.mirrorX(c.curX), c.curY + yOff, c.curZ + ICON_Z_OFF + 0.01f);
        if (rotDeg != 0f) Matrix.rotateM(view.mModel, 0, rotDeg, 0f, 0f, 1f);
        Matrix.scaleM(view.mModel, 0, FieldGeometry.CARD_W, FieldGeometry.CARD_H * SYMBOL_H_FRAC, 1f);
        view.quad.drawQuadTex(view.mModel, tex, 1f);
    }

    private static int clampScale(int s) {
        return Math.max(0, Math.min(13, s));
    }

    /**
     * MR4 灵摆区卡片的 tLScale/tRScale 宝石贴图叠加（对齐 drawing.cpp L695-719）。
     * <p>
     * 门控 isPSEnabled = {@link cn.garymb.ygomobile.AppsSettings#isPendulumScale()}；仅魔陷区
     * （location 0x08）表侧灵摆卡、非装备卡。C++ 用 vPScale（[-0.35,-0.5]~[0.35,0.5]=整卡足迹）
     * 仅平移到 pcard->curPos（不随卡片旋转）绘制，宝石在贴图内落于对应角——故走 drawFieldIcon
     * 的 wFrac/hFrac=1 全卡足迹、zOff=SCALE_Z_OFF 无旋转路径。MR3（duel_rule&lt;4）额外灵摆区
     * seq6/7 的刻度已由 FieldTextureManager.compositePendulum 烘焙进卡图，这里直接跳过避免重影。
     */
    private void drawPendulumScaleOverlay(ClientCard c, boolean mr4) {
        if ((c.type & TYPE_PENDULUM) == 0) return;
        if (c.location != 0x08) return;                        // LOCATION_SZONE
        if (!c.isFaceUp() || c.equipTarget != null) return;    // 对齐 drawing.cpp 表侧 & !equipTarget
        boolean gate;
        try {
            gate = AppsSettings.get().isPendulumScale();
        } catch (Throwable e) {
            gate = false;
        }
        if (!gate) return;
        if (!mr4) return;                                      // MR3 seq6/7 已烘焙进卡图
        boolean left;
        int value;
        if (c.sequence == 0) {
            left = true;
            value = clampScale(c.lScale);
        } else if (c.sequence == 4) {
            left = false;
            value = clampScale(c.rScale);
        } else {
            return;
        }
        int tex = obtainScaleIcon(left, value);
        if (tex <= 0) return;
        drawFieldIcon(c, tex, 1f, 1f, 0f, SCALE_Z_OFF);
    }

    /** 卡片正上方绘一枚世界坐标正立（不随卡片旋转）的叠加图标，尺寸按卡片足迹分数换算；
     *  zOff 区分层：灵摆刻度图 SCALE_Z_OFF，状态/无效图标 ICON_Z_OFF（=刻度+0.01，不共面） */
    private void drawFieldIcon(ClientCard c, int tex, float wFrac, float hFrac, float yOff, float zOff) {
        if (tex <= 0) return;
        Matrix.setIdentityM(view.mModel, 0);
        Matrix.translateM(view.mModel, 0, FieldGeometry.mirrorX(c.curX), c.curY + yOff, c.curZ + zOff);
        Matrix.scaleM(view.mModel, 0, FieldGeometry.CARD_W * wFrac, FieldGeometry.CARD_H * hFrac, 1f);
        view.quad.drawQuadTex(view.mModel, tex, 1f);
    }

    /**
     * 连锁进行中的 chain 动画 + number 序号，绘制在连锁源卡片（含手卡）上方
     * （对齐 drawing.cpp DrawMisc L883-902）。世界空间绘制：图标/序号平铺于场地平面
     * （vSymbol/vChainNum 为 XY 平面四边形），chain 图标绕世界 Z 轴自旋（act_rot），
     * number 序号不自旋，与 conti_act、灵摆刻度贴图一致，随相机俯仰呈斜向透视（平行于卡片）。
     * 图标位置取 ChainInfo 的位置快照（MSG_CHAINED 时捕捉）：发动卡后续离开原位（入墓/回手等）
     * 时图标不跟随移动，停留在原地直到连锁消失（符合游戏王规则）。
     * 遍历 chains，遇 solved break。
     */
    public void drawChainIcons(GameField f) {
        if (f == null) return;
        List<GameField.ChainInfo> chains = f.chains;
        if (chains == null || chains.isEmpty()) return;
        // 对齐 drawing.cpp L878：仅当连锁数 > 1，或勾选「只有连锁1也显示连锁动画」(draw_single_chain) 时才显示
        try {
            if (chains.size() <= 1
                    && AppsSettings.get().getIntSettings("draw_single_chain", 0) != 1)
                return;
        } catch (Throwable ignored) {
        }
        int chainTex = obtainIconTexture(CHAIN_TEX_KEY, IC_CHAIN);
        int numTex = obtainChainNumberTexture();
        if (chainTex <= 0 && numTex <= 0) return;
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        float spin = FieldGeometry.actSpinDegrees(view.animTimeMs);
        int n;
        try {
            n = chains.size();
        } catch (Throwable e) {
            n = 0;
        }
        for (int i = 0; i < n; i++) {
            GameField.ChainInfo ch;
            try {
                ch = chains.get(i);
            } catch (Throwable e) {
                continue;
            }
            if (ch == null) continue;
            if (ch.solved) break;
            // 图标位置：正常已由 onChained 按 C++ GetChainLocation 捕捉锚点（手卡固定于魔陷区后中央、
            // 场上/堆叠取区域中心，带堆叠偏移），此后不再跟随卡片；故这里不再无条件取卡片对象——
            // 手卡发动并离场后卡片对象已飞向墓地/除外，若据其坐标定位会把连锁数字带到落堆处。
            // 仅当锚点尚未捕捉（onChained 时链卡为 null 的罕见情形）时兜底反推：
            // 有锚点区域（手卡/场上/堆叠）脱离卡片对象，卡离场图标仍固定；无锚点（超量素材等）才取卡片坐标，
            // 卡片已被回收则跳过。
            if (!ch.iconPosCaptured) {
                float[] anchor = f.getChainLocation(ch.controler, ch.location, ch.sequence);
                if (anchor != null) {
                    ch.iconX = anchor[0];
                    ch.iconY = anchor[1];
                    ch.iconZ = anchor[2];
                    ch.iconPosCaptured = true;
                } else {
                    ClientCard card = ch.chainCard;
                    if (card == null) {
                        try {
                            card = f.getCard(ch.controler, ch.location, ch.sequence);
                        } catch (Throwable e) {
                            card = null;
                        }
                    }
                    if (card == null) continue;
                    ch.iconX = card.curX;
                    ch.iconY = card.curY;
                    ch.iconZ = card.curZ;
                    ch.iconPosCaptured = true;
                }
            }
            float cx = FieldGeometry.mirrorX(ch.iconX);
            float cy = ch.iconY;
            float cz = ch.iconZ + 0.05f;
            // chain 图标：vSymbol 0.7×0.7（=CARD_W 见方），绕场地法线（世界 Z）自旋
            if (chainTex > 0) {
                Matrix.setIdentityM(view.mModel, 0);
                Matrix.translateM(view.mModel, 0, cx, cy, cz);
                Matrix.rotateM(view.mModel, 0, spin, 0f, 0f, 1f);
                Matrix.scaleM(view.mModel, 0, FieldGeometry.CARD_W, FieldGeometry.CARD_W, 1f);
                view.quad.drawQuadTex(view.mModel, chainTex, 0.92f);
            }
            // number 序号：vChainNum 0.7×0.7 按 it.setScale(0.6) → 0.42 见方，取 number.png 5 列网格子矩形，不自旋
            if (numTex > 0) {
                float numSz = FieldGeometry.CARD_W * 0.6f;
                float offU = CHAIN_NUM_U_CELL * (i % 5);
                float offV = CHAIN_NUM_V_CELL * (i / 5);
                Matrix.setIdentityM(view.mModel, 0);
                Matrix.translateM(view.mModel, 0, cx, cy, cz + 0.01f);
                Matrix.scaleM(view.mModel, 0, numSz, numSz, 1f);
                view.quad.drawQuadTexUV(view.mModel, numTex, 1f, 1f, 0f, offU, offV, CHAIN_NUM_U_CELL, CHAIN_NUM_V_CELL);
            }
        }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
    }

    /**
     * 攻击宣言绿色弧形流动动画（materials.cpp GenArrow L243-258 +
     * drawing.cpp L1504-1513 attack_sv 窗口流动 + duelclient.cpp MSG_ATTACK L3817-3866 锚点/旋转解算）。
     * 从攻击者到目标构建一条在场地上方拱起（中点最高）的弧形绿带，逐顶点 alpha 随流动窗口
     * 从攻击者向目标滑动（对应 C++ attack_sv 0→28），显示约 0.6s 后自动清除。关深度测试置顶。
     */
    public void drawAttackArc(GameField f) {
        if (f == null || arrowProg == 0 || arrowBuf == null) return;
        ClientCard atk = f.arcAttacker;
        if (atk == null) return;
        long elapsed = view.animTimeMs - f.arcStartMs;
        if (elapsed > ATTACK_ARC_MS) {
            f.arcAttacker = null;
            f.arcTarget = null;
            return;
        }
        // 跨线程时钟竞态：arcStartMs 由网络线程 onAttack 写入，而本帧 animTimeMs 是 GL 线程在
        // onDrawFrame 起始处抓取的快照；当本帧快照早于 arcStartMs 时 elapsed 为小负值。旧实现此
        // 处一并把 arcAttacker 归零，导致这次攻击的绿色弧被永久清除（是否触发取决于消息与帧的
        // 时序运气，表现为某些攻击/某些格子的弧随机不显示）。负值按 0 进度继续绘制，仅真正超时才清弧。
        if (elapsed < 0) elapsed = 0;
        // 攻击弧显示期间：攻击者的 tAttack(attack.png) 浮动箭头必须立即隐藏，不再在此补绘。
        // 用户反馈核心点：绿色箭头动画（攻击弧）出现时 attack 攻击箭头应同步消失，
        // 避免攻击者卡上同时出现「弧形绿箭头 + 上下浮动的 attack.png」两重攻击标记。
        // 旧实现为对方攻击手 cmdFlag 恒为 0 补绘，现已改为攻击者由 CMD_MENU 点击
        // 「攻击宣言」的瞬间写入 selectAttacking（见 CmdMenuDialog），overlayCardStatus
        // 已经据 hideAttackCard 抑制常规绘制，无需在此处重绘。
        // （旧代码：try { drawAttackIcon(atk); } catch (Throwable ignored) {}）
        // 弧线端点（渲染空间，X 已镜像）。有目标取目标卡当前坐标；直接攻击落到
        // 被攻击方一侧的固定点（duelclient.cpp L3850-3853：xd=场地中心 3.95，yd=ca==0?-3.5:3.5）。
        // 两端点均随攻击者 curX/curY 变化，故箭头角度天然随格子与目标实时改变。
        float ax = FieldGeometry.mirrorX(atk.curX), ay = atk.curY;
        float dx, dy;
        if (f.arcTarget != null) {
            dx = FieldGeometry.mirrorX(f.arcTarget.curX);
            dy = f.arcTarget.curY;
        } else {
            dx = FieldGeometry.mirrorX(FieldGeometry.FIELD_CENTER_X);
            dy = (atk.controler == 0) ? -3.5f : 3.5f;
        }
        float vx = ax - dx, vy = ay - dy;
        float len = (float) Math.sqrt(vx * vx + vy * vy);
        // 端点退化或非有限坐标（NaN/Inf，!(len>=1e-3) 同时覆盖二者）时绝不清弧：卡片可能恰处于
        // 落位动画首帧、坐标尚未收敛，跳过当帧绘制留待后续帧补绘；若在此清弧会把单帧退化误判为
        // 整条弧失效，同样造成随机丢弧。
        if (!(len >= 1e-3f)) {
            return;
        }
        float sy = len * 0.5f;
        // 局部坐标轴：+Y=目标→攻击者（对应 C++ 局部 Y），X=带宽（场地平面内垂直），Z=拱起（世界 +Z）
        float uYx = vx / len, uYy = vy / len;
        float uXx = -uYy, uXy = uYx;
        float mx = (ax + dx) * 0.5f, my = (ay + dy) * 0.5f;

        // 构建与 materials.cpp GenArrow 完全一致的 40 顶点带体（顶点序 0..39），
        // 逐帧用滑动窗口只绘其中 12 个顶点，形成亮绿箭头沿弧跳跃的效果。
        arrowBuf.position(0);
        for (int i = 0; i < 18; i++) {   // 带体 18 对 = 顶点 0..35，ay=1.0..-0.7
            float ayf = 1.0f - 0.1f * i;
            float along = ayf * sy;
            float arch = 2.0f * (1.0f - ayf * ayf);   // C++ -2*(ay*ay-1)，中点最高 2.0
            float ccx = mx + uYx * along, ccy = my + uYy * along;
            putArrow(ccx + uXx * 0.1f, ccy + uXy * 0.1f, arch, 0f, 1f, 0f);
            putArrow(ccx - uXx * 0.1f, ccy - uXy * 0.1f, arch, 0f, 1f, 0f);
        }
        // 箭头翼（顶点 36/37）：i=17 处加宽到 0.2，沿轴/拱高各 -0.01（C++ vArrow[36]/[37]）
        float alongW = -0.7f * sy, archW = 2.0f * (1.0f - 0.49f) - 0.01f;
        float ccxW = mx + uYx * alongW, ccyW = my + uYy * alongW;
        putArrow(ccxW + uXx * 0.2f, ccyW + uXy * 0.2f, archW, 0.5f, 1f, 0.5f);
        putArrow(ccxW - uXx * 0.2f, ccyW - uXy * 0.2f, archW, 0.5f, 1f, 0.5f);
        // 箭头尖（顶点 38/39）：目标脚下，白色（C++ vArrow[38]/[39]=0xc0ffffff）
        putArrow(dx, dy, 0.02f, 1f, 1f, 1f);
        putArrow(dx, dy, 0.02f, 1f, 1f, 1f);

        // 滑动窗口起点连续推进（去掉 C++ attack_sv 每帧+4 的离散跳档以消除掉帧观感），
        // 展示期内沿弧循环跳跃 ARROW_JUMP_TIMES 次；sv∈[0, 40-12]=[0,28]
        double loop = (elapsed / (double) ATTACK_ARC_MS) * ARROW_JUMP_TIMES;
        double phase = loop - Math.floor(loop);              // [0,1)
        int maxSv = ARROW_MAX_VERTS - ARROW_WINDOW_VERTS;    // 28
        int sv = (int) (phase * (maxSv + 1));
        if (sv > maxSv) sv = maxSv;

        GLES30.glUseProgram(arrowProg);
        GLES30.glUniformMatrix4fv(arrowLocMVP, 1, false, view.cam.mVP, 0);
        arrowBuf.position(0);
        GLES30.glBindVertexArray(arrowVao);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, arrowVbo);
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, ARROW_MAX_VERTS * ARROW_STRIDE_FLOATS * 4, arrowBuf);
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, sv, ARROW_WINDOW_VERTS);
        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glBindVertexArray(0);
    }

    /** 写入一个箭头顶点：位置（渲染空间）+ RGB + 恒定 alpha 0.75（对齐 GenArrow 0xc000ff00） */
    private void putArrow(float x, float y, float z, float r, float g, float b) {
        arrowBuf.put(x).put(y).put(z).put(r).put(g).put(b).put(ARROW_COLOR_A);
    }

    /** 场上状态/连锁图标纹理：首次异步上传，未就绪返回 -1 */
    private int obtainIconTexture(long key, final int which) {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(key);
        if (id != null) return id;
        if (!tex.beginRequest(key)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    TextureLoader tl = TextureLoader.get();
                    Bitmap src;
                    switch (which) {
                        case IC_TARGET:
                            src = tl.getTargetTexture();
                            break;
                        case IC_CHAIN_TARGET:
                            src = tl.getChainTargetTexture();
                            break;
                        case IC_NEGATED:
                            src = tl.getNegatedTexture();
                            break;
                        case IC_CHAIN:
                            src = tl.getChainTexture();
                            break;
                        case IC_ATTACK:
                            src = tl.getAttackTexture();
                            break;
                        case IC_EQUIP:
                        default:
                            src = tl.getEquipTexture();
                            break;
                    }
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

    /**
     * 卡片角位呼吸提示点的圆点纹理：程序化绘一张带镖齿的实心圆（透明背景）异步上传，
     * 绿/蓝两套独立键（纯 RGB 烘入位图，呼吸 alpha 经 drawQuadTex 的 tint 控制）；
     * green=菜单含「发动」，否则取蓝纹理。
     */
    private int obtainActivatableDotTexture(boolean green) {
        final long key = green ? ACT_DOT_TEX_KEY : ACT_DOT_TEX_KEY_BLUE;
        final int color = green ? ACT_DOT_COLOR : ACT_DOT_COLOR_BLUE;
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(key);
        if (id != null) return id;
        if (!tex.beginRequest(key)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = makeCircleBitmap(64, color);
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(key, b, true));
                else tex.cancelRequest(key);
            });
        } catch (Throwable t) {
            tex.cancelRequest(key);
        }
        return -1;
    }

    /** 生成 size×size 的 ARGB 实心圆位图（圆外透明、ANTI_ALIAS 镖齿），失败返回 null */
    private static Bitmap makeCircleBitmap(int size, int color) {
        try {
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            float r = size / 2f;
            cv.drawCircle(r, r, r * 0.92f, p);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** number.png 连锁序号整图纹理（5 列网格，按 UV 子矩形取样） */
    private int obtainChainNumberTexture() {
        FieldTextureManager tex = view.tex;
        Integer id = tex.texCache().get(CHAIN_NUM_TEX_KEY);
        if (id != null) return id;
        if (!tex.beginRequest(CHAIN_NUM_TEX_KEY)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getNumberTexture();
                    if (src != null && !src.isRecycled()) b = src.copy(Bitmap.Config.ARGB_8888, false);
                } catch (Throwable ignored) {
                }
                if (b != null) tex.offerUpload(new FieldTextureManager.PendingUpload(CHAIN_NUM_TEX_KEY, b, true));
                else tex.cancelRequest(CHAIN_NUM_TEX_KEY);
            });
        } catch (Throwable t) {
            tex.cancelRequest(CHAIN_NUM_TEX_KEY);
        }
        return -1;
    }

    /** 灵摆刻度图片纹理（extra/lscale_X.png|rscale_X.png），按 (left,value) 独立键异步上传 */
    private int obtainScaleIcon(final boolean left, final int value) {
        FieldTextureManager tex = view.tex;
        long key = -200L - (left ? value : value + 100);
        Integer id = tex.texCache().get(key);
        if (id != null) return id;
        if (!tex.beginRequest(key)) return -1;
        try {
            tex.texExecutor().execute(() -> {
                Bitmap b = null;
                try {
                    Bitmap src = TextureLoader.get().getScaleTexture(left, value);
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
