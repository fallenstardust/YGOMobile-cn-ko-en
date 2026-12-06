package cn.garymb.ygomobile.render.field;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.loader.ImageLoader;

public class TextureLoader {
    private static final String TAG = "TextureLoader";
    private static final int CACHE_SIZE = 32 * 1024 * 1024;
    private static final int CARD_DECODE_MAX_W = 256;
    // 卡面标准比例 177:254，解码后偏离超过 2% 时中心裁剪矫正，防止非标准图源拉伸扭曲
    private static final float CARD_ASPECT = 177f / 254f;

    private static TextureLoader instance;
    private final LruCache<String, Bitmap> bitmapCache;
    private final Map<String, Bitmap> permanentCache = new ConcurrentHashMap<>();
    private String textureBasePath;

    private final ExecutorService cardDecodeExecutor = Executors.newSingleThreadExecutor();
    private final Set<Long> pendingCards = ConcurrentHashMap.newKeySet();
    private volatile Runnable onCardLoadedListener;

    /** 表情图集裁剪缓存，对齐 ImageManager::emoticons */
    private final Map<String, Bitmap> emoticonCache = new ConcurrentHashMap<>();

    /** 表情键名与 4x4 图集网格顺序，对齐 image_manager.cpp emoticonRects / emoticonCodes（公开供 EmotionDialog 复用） */
    public static final String[] EMOTICON_KEYS = {
            "&laugh", "&ridiculous", "&stick_tongue", "&reluctant",
            "&sweat", "&confused", "&surprised", "&bawl",
            "&angry", "&rage", "&sneaky", "&obedient",
            "&good", "&cool", "&despise", "&shy"
    };

    public static TextureLoader get() {
        if (instance == null) {
            synchronized (TextureLoader.class) {
                if (instance == null) {
                    instance = new TextureLoader();
                }
            }
        }
        return instance;
    }

    private TextureLoader() {
        bitmapCache = new LruCache<String, Bitmap>(CACHE_SIZE) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return bitmap.getByteCount();
            }
        };
    }

    public void init() {
        textureBasePath = AppsSettings.get().getResourcePath() + "/" + Constants.CORE_SKIN_PATH;
        preloadPermanentTextures();
        preloadEmoticons();
    }

    /**
     * 与 image_manager.cpp ImageManager::Initial 加载清单对齐：
     * 场地绘制素材 / LP条/ 手牌背景 / 图标 / 连接标记 / 灵摆刻度 / extra 功能图标
     */
    private void preloadPermanentTextures() {
        String[] permanentTextures = {
                // 场地与背景 (tField / tFieldTransparent / tBackGround*)
                "field2.png", "field3.png",
                "field-transparent2.png", "field-transparent3.png",
                "bg.jpg", "bg_menu.jpg", "bg_deck.jpg",
                // 卡背与未知卡图 (tCover / tUnknown)
                "cover.jpg", "cover2.jpg",
                "unknown.jpg",
                // lp3.png 为纯色无 alpha（RGB_565 即可）
                "lp3.png",
                // 禁限/OT/卡片类型图标 (tLim/tOT/tCardType)
                "icon_lim.png", "ot.png", "cardtype.png",
                // 手牌背景 (tHand[0..2])
                "f1.jpg", "f2.jpg", "f3.jpg",
                // 攻击合计/计时 (tTotalAtk/tClock)
                "totalAtk.png", "tiktok.png",
                // 头像 (tAvatar)
                "me.jpg", "opponent.jpg",
        };
        for (String name : permanentTextures) {
            Bitmap bmp = loadBitmapFromFile(name);
            if (bmp != null) {
                permanentCache.put(name, bmp);
            }
        }
        // lpf/lpbarf 为边框贴图，act/attack/chain/negated/number/equip/target/chaintarget/mask
        // 为场上状态叠加图标，selfield（可选区域高亮框）与 link_marker_on_*（连接箭头点亮）
        // 均为透明叠加贴图，含透明通道，必须按 ARGB_8888 解码（RGB_565 会丢 alpha → 黑底方块）
        String[] alphaTextures = { "lpf.png", "lpbarf.png",
                "act.png", "attack.png", "chain.png", "negated.png",
                "number.png", "equip.png", "target.png", "chaintarget.png", "mask.png",
                "selfield.png",
                "link_marker_on_1.png", "link_marker_on_2.png",
                "link_marker_on_3.png", "link_marker_on_4.png",
                "link_marker_on_6.png", "link_marker_on_7.png",
                "link_marker_on_8.png", "link_marker_on_9.png" };
        for (String name : alphaTextures) {
            Bitmap bmp = loadBitmapFromFile(name, Bitmap.Config.ARGB_8888);
            if (bmp != null) {
                permanentCache.put(name, bmp);
            }
        }
        // extra 功能图标 (tSettings/tLogs/tMute/tPlay/tTalk/tOneX/tDoubleX/tShut/tClose/tEmoticon/tGSC)
        // 均含 alpha 通道，必须按 ARGB_8888 解码（RGB_565 透明区域会变黑底）
        String[] extraIcons = {
                "extra/tsettings.png", "extra/tlogs.png", "extra/tmute.png",
                "extra/tplay.png", "extra/ttalk.png", "extra/tonex.png",
                "extra/tdoublex.png", "extra/tshut.png", "extra/tclose.png",
                "extra/temoticon.png", "extra/gsc.png"
        };
        for (String name : extraIcons) {
            Bitmap bmp = loadBitmapFromFile(name, Bitmap.Config.ARGB_8888);
            if (bmp != null) {
                permanentCache.put(name, bmp);
            }
        }
        // 灵摆刻度 (tLScale/tRScale[0..13])，含透明通道，必须 ARGB_8888
        for (int i = 0; i < 14; i++) {
            String l = "extra/lscale_" + i + ".png";
            String r = "extra/rscale_" + i + ".png";
            Bitmap lb = loadBitmapFromFile(l, Bitmap.Config.ARGB_8888);
            if (lb != null) permanentCache.put(l, lb);
            Bitmap rb = loadBitmapFromFile(r, Bitmap.Config.ARGB_8888);
            if (rb != null) permanentCache.put(r, rb);
        }
    }

    /**
     * 裁剪 extra/emoticons.png 4x4 表情图集，对齐 ImageManager 中
     * emoticonRects 的裁剪逻辑（每格为图集的 1/4 宽 x 1/4 高）
     */
    private void preloadEmoticons() {
        Bitmap sheet = loadBitmapFromFile("extra/emoticons.png");
        if (sheet == null) return;
        int cellW = sheet.getWidth() / 4;
        int cellH = sheet.getHeight() / 4;
        if (cellW <= 0 || cellH <= 0) return;
        for (int i = 0; i < EMOTICON_KEYS.length; i++) {
            int col = i % 4;
            int row = i / 4;
            try {
                Bitmap cell = Bitmap.createBitmap(sheet, col * cellW, row * cellH, cellW, cellH);
                emoticonCache.put(EMOTICON_KEYS[i], cell);
            } catch (Exception e) {
                Log.e(TAG, "crop emoticon failed: " + EMOTICON_KEYS[i], e);
            }
        }
    }

    public Bitmap getTexture(String name) {
        Bitmap bmp = permanentCache.get(name);
        if (bmp != null) return bmp;

        bmp = bitmapCache.get(name);
        if (bmp != null) return bmp;

        bmp = loadBitmapFromFile(name);
        if (bmp != null) {
            bitmapCache.put(name, bmp);
        }
        return bmp;
    }

    public Bitmap getFieldTexture(boolean transparent) {
        if (transparent) {
            Bitmap bmp = getTexture("field-transparent2.png");
            if (bmp == null) bmp = getTexture("field-transparent3.png");
            return bmp;
        } else {
            Bitmap bmp = getTexture("field2.png");
            if (bmp == null) bmp = getTexture("field3.png");
            return bmp;
        }
    }

    /**
     * 对齐 gframe drawing.cpp L326/L369：rule=(duel_rule>=4)?1:0，
     * rule=1→field3/field-transparent3，rule=0→field2/field-transparent2，缺失时回退另一版本。
     * 与桌面同口径：大师规则/大师规则2/大师规则3 共用 rule0（field2）一套布局与底图。
     * transparent 版含 alpha 通道，必须按 ARGB_8888 解码（getTexture 默认 RGB_565 会丢透明通道）。
     */
    public Bitmap getFieldTexture(int rule, boolean transparent) {
        String first, second;
        if (transparent) {
            first = rule >= 1 ? "field-transparent3.png" : "field-transparent2.png";
            second = rule >= 1 ? "field-transparent2.png" : "field-transparent3.png";
        } else {
            first = rule >= 1 ? "field3.png" : "field2.png";
            second = rule >= 1 ? "field2.png" : "field3.png";
        }
        Bitmap bmp = getFieldBitmapArgb(first);
        if (bmp == null) bmp = getFieldBitmapArgb(second);
        return bmp;
    }

    /**
     * 场地魔法背景图（image_manager.cpp GetTextureField）：expansions/pics/field → pics/field，
     * png 优先 jpg 兜底；可能含透明通道，按 ARGB_8888 解码
     */
    public Bitmap getFieldSpellBitmap(int code) {
        if (code <= 0) return null;
        String key = "fieldspell_" + code;
        Bitmap cached = bitmapCache.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        byte[] data;
        try {
            data = ImageLoader.findFieldImageData(code);
        } catch (Throwable t) {
            return null;
        }
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp != null) bitmapCache.put(key, bmp);
            return bmp;
        } catch (Throwable t) {
            Log.e(TAG, "decode field spell failed: " + code, t);
            return null;
        }
    }

    private Bitmap getFieldBitmapArgb(String name) {
        return getBitmapArgb(name);
    }

    /** ARGB_8888 解码缓存：rowBytes=width*4 恒对齐，杜绝 RGB_565 奇数宽行填充造成的斜向错切 */
    private Bitmap getBitmapArgb(String name) {
        Bitmap bmp = bitmapCache.get(name);
        if (bmp != null) return bmp;
        bmp = loadBitmapFromFile(name, Bitmap.Config.ARGB_8888);
        if (bmp != null) bitmapCache.put(name, bmp);
        return bmp;
    }

    public Bitmap getBackgroundTexture(String type) {
        switch (type) {
            case "menu":
                return getTexture("bg_menu.jpg");
            case "deck":
                return getTexture("bg_deck.jpg");
            default:
                return getTexture("bg.jpg");
        }
    }

    public Bitmap getCardCover() {
        return getBitmapArgb("cover.jpg");
    }

    /**
     * 对齐 ImageManager::tCover[0/1]：己方 cover.jpg，对方 cover2.jpg，缺失时回退 cover.jpg。
     * 卡背为177奇数宽，RGB_565行对齐填充会导致GL上传斜向错切，故按 ARGB_8888 解码。
     */
    public Bitmap getCardCover(boolean opponent) {
        if (opponent) {
            Bitmap bmp = getBitmapArgb("cover2.jpg");
            if (bmp != null) return bmp;
        }
        return getBitmapArgb("cover.jpg");
    }

    public Bitmap getUnknownCard() {
        return getBitmapArgb("unknown.jpg");
    }

    public Bitmap getAvatar(boolean isMe) {
        return getTexture(isMe ? "me.jpg" : "opponent.jpg");
    }

    public Bitmap getLinkMarker(int direction) {
        return getTexture("link_marker_on_" + direction + ".png");
    }

    public Bitmap getScaleTexture(boolean isLeft, int value) {
        if (value < 0 || value > 13) return null;
        String name = "extra/" + (isLeft ? "lscale_" : "rscale_") + value + ".png";
        Bitmap bmp = permanentCache.get(name);
        if (bmp != null) return bmp;
        bmp = bitmapCache.get(name);
        if (bmp != null) return bmp;
        bmp = loadBitmapFromFile(name, Bitmap.Config.ARGB_8888);
        if (bmp != null) bitmapCache.put(name, bmp);
        return bmp;
    }

    public Bitmap getExtraTexture(String name) {
        return getTexture("extra/" + name);
    }

    // === 与 image_manager.cpp 字段一一对应的语义化 getter，供 GameFieldView 绘制取用 ===

    /** tAct：可发动效果指示 */
    public Bitmap getActTexture() {
        return getTexture("act.png");
    }

    /** tAttack：攻击指示箭头 */
    public Bitmap getAttackTexture() {
        return getTexture("attack.png");
    }

    /** tChain：连锁标记 */
    public Bitmap getChainTexture() {
        return getTexture("chain.png");
    }

    /** tNegated：效果无效标记 */
    public Bitmap getNegatedTexture() {
        return getTexture("negated.png");
    }

    /** tNumber：连锁序号数字条 */
    public Bitmap getNumberTexture() {
        return getTexture("number.png");
    }

    /** tEquip：装备指示 */
    public Bitmap getEquipTexture() {
        return getTexture("equip.png");
    }

    /** tTarget：对象指示 */
    public Bitmap getTargetTexture() {
        return getTexture("target.png");
    }

    /** tChainTarget：连锁对象指示 */
    public Bitmap getChainTargetTexture() {
        return getTexture("chaintarget.png");
    }

    /** tMask：遮罩 */
    public Bitmap getMaskTexture() {
        return getTexture("mask.png");
    }

    /** tTotalAtk（image_manager.cpp L47 textures/totalAtk.png）：总攻击力 bar，含透明通道按 ARGB 解码 */
    public Bitmap getTotalAtkTexture() {
        return getBitmapArgb("totalAtk.png");
    }

    // === LP 血条颜色行 / 边框行（对齐 drawing.cpp L946-971 与 L998-1002）===

    /** lp3.png 纵向均分 5 行纯色（对齐 drawing.cpp bgColorPos/fgColorPos % 5） */
    private static final int LP_BAR_COLOR_ROWS = 5;
    /** lpbarf.png 纵向均分 4 行边框：我方彩/灰、对方彩/灰（对齐 drawing.cpp L998-1002） */
    private static final int LP_FRAME_ROWS = 4;
    /** lp3.png 行裁剪缓存：血条每次刷新都会取行，缓存避免重复 createBitmap */
    private final Map<Integer, Bitmap> lpBarRowCache = new ConcurrentHashMap<>();
    /** lpbarf.png 行裁剪缓存：回合切换时取行 */
    private final Map<Integer, Bitmap> lpFrameRowCache = new ConcurrentHashMap<>();
    /**
     * lpbarf.png 单行（305×70）中头像框占比：头像框为行首（我方）/行尾（对方）的方形镂空框，
     * 经像素分析其宽度为 64/305（我方 x∈[0,64)，对方 x∈[241,305)），血条框为其余 241/305。
     * 拆分后头像框按头像尺寸单独适配（不再随整面板横向拉伸变形），血条框自由拉伸。
     */
    private static final float LP_AVATAR_FRAME_FRAC = 64f / 305f;
    /** 头像框裁剪缓存：key = row*2 + (avatarOnLeft?0:1) */
    private final Map<Integer, Bitmap> lpAvatarFrameCache = new ConcurrentHashMap<>();
    /** 血条框裁剪缓存：key = row*2 + (avatarOnLeft?0:1) */
    private final Map<Integer, Bitmap> lpBarFrameCache = new ConcurrentHashMap<>();

    /**
     * lp3.png 的第 colorRow 行颜色条（对齐 drawing.cpp L946-971：source recti(0, row*60, 60, (row+1)*60)）。
     * lp3.png 纵向均分 5 行纯色、横向平铺填充血条；纯色无 alpha，直接取 RGB_565 预加载缓存裁剪。
     * colorRow 负数归零、超界按 5 取模（对齐 C++ 的 (layerCount±) % 5）。
     */
    public Bitmap getLpBarColorRow(int colorRow) {
        if (colorRow < 0) colorRow = 0;
        colorRow %= LP_BAR_COLOR_ROWS;
        Bitmap cached = lpBarRowCache.get(colorRow);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap row = cropRow(getTexture("lp3.png"), colorRow, LP_BAR_COLOR_ROWS);
        if (row != null) lpBarRowCache.put(colorRow, row);
        return row;
    }

    /**
     * lpbarf.png 的第 row 行边框（对齐 drawing.cpp L998-1002）：
     * 0=我方回合彩色左框 recti(0,0,305,70)、1=我方非回合灰框 recti(0,70,305,140)、
     * 2=对方回合彩色右框 recti(0,140,305,210)、3=对方非回合灰框 recti(0,210,305,280)。
     * 边框含透明通道，取 ARGB_8888 预加载缓存裁剪；越界钳制到 [0,3]。
     */
    public Bitmap getLpBarFrameRow(int row) {
        if (row < 0) row = 0;
        if (row >= LP_FRAME_ROWS) row = LP_FRAME_ROWS - 1;
        Bitmap cached = lpFrameRowCache.get(row);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap r = cropRow(getTexture("lpbarf.png"), row, LP_FRAME_ROWS);
        if (r != null) lpFrameRowCache.put(row, r);
        return r;
    }

    /**
     * lpbarf.png 第 row 行的「头像框」部分（方形镂空框）：我方（avatarOnLeft=true）取行首
     * x∈[0, 305×64/305)，对方取行尾 x∈(305-64, 305]。裁剪后单独按头像尺寸适配，避免整框横向拉伸。
     */
    public Bitmap getLpBarAvatarFrame(int row, boolean avatarOnLeft) {
        row = clampFrameRow(row);
        int key = row * 2 + (avatarOnLeft ? 0 : 1);
        Bitmap cached = lpAvatarFrameCache.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap r = cropFrameX(row, avatarOnLeft, true);
        if (r != null) lpAvatarFrameCache.put(key, r);
        return r;
    }

    /**
     * lpbarf.png 第 row 行的「血条框」部分（可自由拉伸的中段）：我方取 x∈[64, 305)，对方取 x∈(0, 241]。
     */
    public Bitmap getLpBarBarFrame(int row, boolean avatarOnLeft) {
        row = clampFrameRow(row);
        int key = row * 2 + (avatarOnLeft ? 0 : 1);
        Bitmap cached = lpBarFrameCache.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap r = cropFrameX(row, avatarOnLeft, false);
        if (r != null) lpBarFrameCache.put(key, r);
        return r;
    }

    private int clampFrameRow(int row) {
        if (row < 0) return 0;
        if (row >= LP_FRAME_ROWS) return LP_FRAME_ROWS - 1;
        return row;
    }

    /**
     * 从 lpbarf.png 第 row 行按横向区域裁剪：avatar=true 取头像框方块、false 取血条框中段；
     * avatarOnLeft 决定头像框位于行首（我方）还是行尾（对方）。按 64/305 比例切分，兼容非 305 宽图源。
     */
    private Bitmap cropFrameX(int row, boolean avatarOnLeft, boolean avatar) {
        Bitmap sheet = getTexture("lpbarf.png");
        if (sheet == null || sheet.isRecycled()) return null;
        int w = sheet.getWidth();
        int h = sheet.getHeight();
        int rowH = h / LP_FRAME_ROWS;
        if (w <= 0 || rowH <= 0) return null;
        int top = row * rowH;
        int bottom = (row == LP_FRAME_ROWS - 1) ? h : top + rowH;
        int block = Math.round(w * LP_AVATAR_FRAME_FRAC); // 头像框宽（≈64）
        if (block <= 0 || block >= w) block = Math.min(64, w - 1);
        int left, right;
        if (avatarOnLeft) {
            left = avatar ? 0 : block;
            right = avatar ? block : w;
        } else {
            left = avatar ? w - block : 0;
            right = avatar ? w : w - block;
        }
        int cw = right - left;
        int ch = bottom - top;
        if (cw <= 0 || ch <= 0) return null;
        try {
            return Bitmap.createBitmap(sheet, left, top, cw, ch);
        } catch (Exception e) {
            Log.e(TAG, "cropFrameX failed: row=" + row + " left=" + avatarOnLeft + " avatar=" + avatar, e);
            return null;
        }
    }

    /** 将 sheet 纵向均分为 rows 份取第 index 份（末行吃掉除不尽的余数；越界/失败返回 null） */
    private Bitmap cropRow(Bitmap sheet, int index, int rows) {
        if (sheet == null || sheet.isRecycled()) return null;
        int w = sheet.getWidth();
        int h = sheet.getHeight();
        if (w <= 0 || h <= 0 || rows <= 0 || index < 0 || index >= rows) return null;
        int rowH = h / rows;
        if (rowH <= 0) return null;
        int top = index * rowH;
        int bottom = (index == rows - 1) ? h : top + rowH;
        if (bottom <= top || bottom > h) return null;
        try {
            return Bitmap.createBitmap(sheet, 0, top, w, bottom - top);
        } catch (Exception e) {
            Log.e(TAG, "cropRow failed: index=" + index + " rows=" + rows, e);
            return null;
        }
    }

    /** tSelField：可选区域高亮 */
    public Bitmap getSelFieldTexture() {
        return getTexture("selfield.png");
    }

    /** tClock：计时 */
    public Bitmap getClockTexture() {
        return getTexture("tiktok.png");
    }

    /** tGSC */
    public Bitmap getGscTexture() {
        return getTexture("extra/gsc.png");
    }

    /** tSettings：设置按钮图标 */
    public Bitmap getSettingsTexture() {
        return getTexture("extra/tsettings.png");
    }

    /** tLogs：决斗日志按钮图标 */
    public Bitmap getLogsTexture() {
        return getTexture("extra/tlogs.png");
    }

    /** tMute / tPlay：声音静音/开启图标 */
    public Bitmap getMuteTexture() {
        return getTexture("extra/tmute.png");
    }

    public Bitmap getPlayTexture() {
        return getTexture("extra/tplay.png");
    }

    /** tTalk：聊天按钮图标 */
    public Bitmap getTalkTexture() {
        return getTexture("extra/ttalk.png");
    }

    /** tShut：停用聊天图标 */
    public Bitmap getShutTexture() {
        return getTexture("extra/tshut.png");
    }

    /** tOneX：决斗速度 1x 图标 */
    public Bitmap getOneXTexture() {
        return getTexture("extra/tonex.png");
    }

    /** tDoubleX：决斗速度 2x 图标（对齐 gframe imgQuickAnimation 快速动画状态） */
    public Bitmap getDoubleXTexture() {
        return getTexture("extra/tdoublex.png");
    }

    /** tEmoticon：表情入口按钮图标 */
    public Bitmap getEmoticonTexture() {
        return getTexture("extra/temoticon.png");
    }

    /** emoticons：按键名取裁剪后的表情，如 "&laugh"、"&angry" */
    public Bitmap getEmoticon(String key) {
        return emoticonCache.get(key);
    }

    private Bitmap loadBitmapFromFile(String relativePath) {
        return loadBitmapFromFile(relativePath, Bitmap.Config.RGB_565);
    }

    private Bitmap loadBitmapFromFile(String relativePath, Bitmap.Config config) {
        File file = new File(textureBasePath, relativePath);
        if (file.exists()) {
            FileInputStream fis = null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = config;
                fis = new FileInputStream(file);
                return BitmapFactory.decodeStream(fis, null, opts);
            } catch (Exception e) {
                Log.e(TAG, "Failed to load texture: " + file.getAbsolutePath(), e);
            } finally {
                if (fis != null) {
                    try { fis.close(); } catch (IOException e) { /* ignore */ }
                }
            }
        }
        return null;
    }

    /** 卡图解码完成后的回调（用于视图postInvalidate 重绘） */
    public void setOnCardLoadedListener(Runnable listener) {
        this.onCardLoadedListener = listener;
    }

    /**
     * 按卡码取卡图。命中缓存立即返回；未命中则异步解码，完成后触发回调重绘。
     * 数据源与 ImageLoader.bindImage 完全同源（findCardImageData 全源查找），
     * 解码配置对齐 Glide 默认 ARGB_8888，手卡/场上卡共用同一 256px 降采样，尺寸一致。
     */
    public Bitmap getCardBitmap(long code) {
        if (code <= 0) return null;
        String key = "card_" + code;
        Bitmap cached = bitmapCache.get(key);
        if (cached != null) return cached;
        if (pendingCards.add(code)) {
            cardDecodeExecutor.execute(() -> {
                try {
                    Bitmap bmp = decodeCardBitmap(code);
                    if (bmp != null) {
                        bitmapCache.put(key, bmp);
                        Runnable cb = onCardLoadedListener;
                        if (cb != null) cb.run();
                    }
                } finally {
                    pendingCards.remove(code);
                }
            });
        }
        return null;
    }

    /**
     * 同步取卡图（仅供纹理工作线程调用）：缓存未命中时直接在当前线程做全源查找+解码，
     * 一次调用即给出确定答案——返回 null 就说明确实没有这张卡的图源。
     * <p>
     * 与 {@link #getCardBitmap} 的区别：后者未命中只是把解码排进另一个线程并返回 null，
     * 调用方无法区分「还没解完」和「根本没有图」，只能靠重试次数猜测何时回落 unknown；
     * 猜早了正常卡图会被 unknown 永久占位，猜晚了缺失卡要灰好几种帧才显 unknown。
     */
    public Bitmap getCardBitmapSync(long code) {
        if (code <= 0) return null;
        String key = "card_" + code;
        Bitmap cached = bitmapCache.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        Bitmap bmp = decodeCardBitmap(code);
        if (bmp != null) {
            bitmapCache.put(key, bmp);
            Runnable cb = onCardLoadedListener;
            if (cb != null) cb.run();
        }
        return bmp;
    }

    /** 卡图解码：直接走 ImageLoader 全源字节（与 bindImage 同源），ARGB_8888 + 256px 降采样 */
    private Bitmap decodeCardBitmap(long code) {
        byte[] data;
        try {
            data = ImageLoader.findCardImageData(code);
        } catch (Throwable t) {
            return null;
        }
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            opts.inSampleSize = sampleSizeFor(opts.outWidth);
            opts.inJustDecodeBounds = false;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return ensureCardAspect(BitmapFactory.decodeByteArray(data, 0, data.length, opts));
        } catch (Throwable t) {
            Log.e(TAG, "decode card failed: " + code, t);
            return null;
        }
    }

    private int sampleSizeFor(int srcWidth) {
        int sample = 1;
        while (srcWidth / (sample * 2) >= CARD_DECODE_MAX_W) sample *= 2;
        return sample;
    }

    /** 非标准比例图源（方形纯画图等）中心裁剪为 177:254，保证贴到卡面不扭曲 */
    private Bitmap ensureCardAspect(Bitmap bmp) {
        if (bmp == null) return null;
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 0 || h <= 0) return bmp;
        if (Math.abs(w - h * CARD_ASPECT) / (h * CARD_ASPECT) < 0.02f) return bmp;
        int tw = w;
        int th = Math.round(w / CARD_ASPECT);
        if (th > h) {
            th = h;
            tw = Math.round(h * CARD_ASPECT);
        }
        if (tw <= 0 || th <= 0 || tw > w || th > h) return bmp;
        Bitmap cropped = Bitmap.createBitmap(bmp, (w - tw) / 2, (h - th) / 2, tw, th);
        if (cropped != bmp) bmp.recycle();
        return cropped;
    }

    public Bitmap loadBitmapScaled(String relativePath, int targetWidth, int targetHeight) {
        File file = new File(textureBasePath, relativePath);
        if (!file.exists()) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);

            int sampleSize = 1;
            while (opts.outWidth / sampleSize > targetWidth * 2
                    && opts.outHeight / sampleSize > targetHeight * 2) {
                sampleSize *= 2;
            }

            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sampleSize;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap raw = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (raw != null && (raw.getWidth() != targetWidth || raw.getHeight() != targetHeight)) {
                Bitmap scaled = Bitmap.createScaledBitmap(raw, targetWidth, targetHeight, true);
                if (scaled != raw) raw.recycle();
                return scaled;
            }
            return raw;
        } catch (Exception e) {
            Log.e(TAG, "Failed to load scaled texture: " + relativePath, e);
        }
        return null;
    }

    public void clearCache() {
        bitmapCache.evictAll();
    }

    public void release() {
        clearCache();
        for (Bitmap bmp : permanentCache.values()) {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
        permanentCache.clear();
        for (Bitmap bmp : emoticonCache.values()) {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
        emoticonCache.clear();
    }
}
