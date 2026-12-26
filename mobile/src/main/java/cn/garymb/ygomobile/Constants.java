package cn.garymb.ygomobile;

import android.os.Environment;
import android.view.Gravity;

import cn.garymb.ygomobile.lite.BuildConfig;

public interface Constants {
    boolean DEBUG = BuildConfig.DEBUG;
    int PRO_VERSION = BuildConfig.PRO_VERSION;
    String PREF_START = "game_pref_";
    String PREF_LAST_GENESYS_MODE = "pref_last_genesys_mode";
    int PREF_DEF_LAST_GENESYS_MODE = 0;//0代表传统禁限模式，1代表Genesys模式
    String PREF_LAST_LIMIT = "pref_last_limit";
    String PREF_DEF_LAST_LIMIT = "";
    String PREF_LAST_GENESYS_LIMIT = "pref_last_genesys_limit";
    String PREF_DEF_LAST_GENESYS_LIMIT = "";
    /**
     * 用户把哪个模式的禁卡表选成了 N/A（0=没选过/选了真实表，1=常规，2=GeneSys）。
     * lastlimit 与 C++ 共用、会被对端回写，这份记录才能保住“选了N/A就一直不适用禁限”的意图，
     * 读写见 AppsSettings(Base) 的 isBanListChosenNa / setBanListChosenNa
     */
    String PREF_BANLIST_NA_CHOICE = "banlist_na_choice";
    String PREF_LAST_DECK_PATH = "pref_last_deck_path";
    String PREF_LAST_YDK = "pref_last_ydk";
    String PREF_DEF_LAST_YDK = "new";
    String PREF_LAST_CATEGORY = "pref_last_category";
    String PREF_DEF_LAST_CATEGORY = "newcate";
    String PREF_GAME_PATH = "pref_key_game_res_path";
    String PREF_DEF_GAME_DIR = "ygocore";

    String PREF_GAME_VERSION = "game_version";

    String PREF_IMAGE_QUALITY = "pref_key_game_image_quality";
    int PREF_DEF_IMAGE_QUALITY = 1;
    String PREF_DATA_LANGUAGE = "pref_key_game_data_language";
    // 仅提供中文资料，默认固定为中文（0），不再按系统语言回退到其他语言资源
    int PREF_DEF_DATA_LANGUAGE = 0;
    String PREF_KEY_WORDS_SPLIT = "pref_key_words_split";
    int PREF_DEF_KEY_WORDS_SPLIT = 1;
    String PREF_GAME_FONT = "pref_key_game_font_name";
    String PREF_USE_EXTRA_CARD_CARDS = "settings_game_diy_card_db";
    boolean PREF_DEF_USE_EXTRA_CARD_CARDS = true;
    String PREF_FONT_ANTIALIAS = "pref_key_game_font_antialias";
    boolean PREF_DEF_FONT_ANTIALIAS = true;
    String PREF_OPENGL_VERSION = "pref_key_game_ogles_config";
    int PREF_DEF_OPENGL_VERSION = 2;
    String PREF_PENDULUM_SCALE = "pref_key_game_lab_pendulum_scale";
    boolean PREF_DEF_PENDULUM_SCALE = true;
    String PREF_START_SERVICEDUELASSISTANT = "pref_key_start_serviceduelassistant";
    boolean PREF_DEF_START_SERVICEDUELASSISTANT = false;
    String PREF_LOCK_SCREEN = "pref_key_game_screen_orientation";
    boolean PREF_DEF_LOCK_SCREEN = false;
    /**
     * 游戏竖屏锁定：开启时游戏锁定竖屏（SENSOR_PORTRAIT）。与 {@link #PREF_LOCK_SCREEN}
     * 互斥，由设置弹窗保证两者不会同时开启
     */
    String PREF_LOCK_PORTRAIT = "pref_key_game_portrait_orientation";
    boolean PREF_DEF_LOCK_PORTRAIT = false;
    String PREF_IMMERSIVE_MODE = "pref_key_immersive_mode";
    boolean PREF_DEF_IMMERSIVE_MODE = false;
    String PREF_SENSOR_REFRESH = "pref_key_sensor_refresh";
    boolean PREF_DEF_SENSOR_REFRESH = true;

    String PREF_NATIVE_GAME_MODE = "pref_key_native_game_mode";
    // 默认使用原生 ygui 对局界面，可在设置里关闭切回经典界面
    boolean PREF_DEF_NATIVE_GAME_MODE = true;
    /** 应用内更新：默认开；关掉时发现新版本仍跳转浏览器下载（未授予"安装未知应用"时，
     *  发现新版本仍弹"应用内更新 / 官网下载"选择窗，点"应用内更新"再引导授权） */
    String PREF_SELF_UPDATE = "pref_key_self_update";
    boolean PREF_DEF_SELF_UPDATE = true;
    /** 应用内更新：去系统设置授权"安装未知应用"了，回到首页时按授权结果打开开关（进程被结束过也认得） */
    String PREF_SELF_UPDATE_PENDING_OPT_IN = "pref_key_self_update_pending_opt_in";
    /** 应用内更新：点了"安装"但系统里撤销了"安装未知应用"，记下待安装版本，补完授权回到首页立即接着安装 */
    String PREF_SELF_UPDATE_PENDING_INSTALL = "pref_key_self_update_pending_install";

    String PREF_CHANGE_LOG = "pref_key_change_log";
    String PREF_CHECK_UPDATE = "pref_key_about_check_update";
    String PREF_RESET_GAME_RES = "pref_key_reset_game_res";
    String PREF_USER_PRIVACY_POLICY = "pref_user_privacy_policy";
    String PREF_JOIN_QQ = "pref_key_join_qq";
    String PREF_DEL_EX = "pref_key_settings_delete_ex";
    String PREF_LAST_ROOM_LIST = "pref_key_lastroom_list";
    String PERF_TEST_REPLACE_KERNEL = "pref_key_test_replace_kernel";
    int LAST_ROOM_MAX = 10;
    /***
     * 卡组编辑，长按删除对话框
     */
    String PREF_DECK_DELETE_DILAOG = "pref_key_deck_delete_dialog";
    boolean PREF_DEF_DECK_DELETE_DILAOG = false;

    /***
     * 搜索结果列的展现模式（0=列表，1=宫格），按用户规格三页各存各的开关：
     * 决斗内卡组编辑器、卡查页、卡组编辑页互不影响，缺省 0 走原来的行列表
     */
    String PREF_DECK_EDITOR_RESULT_GRID = "pref_key_deck_editor_result_grid";
    String PREF_CARD_SEARCH_RESULT_GRID = "pref_key_card_search_result_grid";
    String PREF_DECK_MANAGE_RESULT_GRID = "pref_key_deck_manage_result_grid";
    int PREF_DEF_RESULT_GRID = 0;
    /**
     * 决斗内「关键词卡片列表」弹窗自己的展现开关（用户新规格：与上面三页各存一份，互不影响）
     * 与该页宫格列数（一行 3 张）
     */
    String PREF_KEYWORD_DIALOG_RESULT_GRID = "pref_key_keyword_card_result_grid";
    int KEYWORD_DIALOG_RESULT_GRID_SPAN = 3;

    String SETTINGS_COVER = "settings_game_diy_card_cover";
    String SETTINGS_AVATAR = "settings_game_avatar";
    String SETTINGS_CARD_BG = "settings_game_diy_card_bg";
    String ASSETS_EN = "en/";
    String ASSETS_KOR = "kor/";
    String ASSETS_ES = "es/";
    String ASSETS_JP = "jp/";
    String ASSETS_PT = "pt/";
    String ASSETS_PATH = "data/";
    String ASSETS_CONF_PATH = ASSETS_PATH + "conf/";
    String ASSET_SERVER_LIST = "serverlist.xml";
    String ASSET_LIMIT_PNG = ASSETS_PATH + "textures/icon_lim.png";
    String ASSET_CARDTYPE_PNG = ASSETS_PATH + "textures/cardtype.png";
    String ASSET_ATTR_RACE = ASSETS_PATH + "textures/extra/attribute_race/";
    String ASSET_COVER = ASSETS_PATH + "textures/extra/covers/";
    String DEFAULT_FONT_NAME = "ygo.ttf";
    String DATABASE_NAME = "cards.cdb";
    String BOT_CONF = "bot.conf";
    String WINDBOT_PATH = "windbot";
    String WINDBOT_DECK_PATH = "Decks";
    /** assets 内人机资源根目录（Decks/Dialogs 由 libwindbot.so 与 Java 消费端直读，不再复制到 files/ygocore） */
    String ASSET_WINDBOT_PATH = ASSETS_PATH + WINDBOT_PATH + "/";
    /** assets 内人机卡组目录（data/windbot/Decks） */
    String ASSET_WINDBOT_DECK_PATH = ASSET_WINDBOT_PATH + WINDBOT_DECK_PATH;
    String FONT_DIRECTORY = "fonts";
    String CORE_STRING_PATH = "strings.conf";
    String CORE_LIMIT_PATH = "lflist.conf";
    String CORE_GENESYS_LIMIT_PATH = "genesys_official_lflist.conf";
    String CORE_CUSTOM_LIMIT_PATH = "expansions/lflist.conf";
    String CORE_CUSTOM_STRING_PATH = "pre-strings.conf";
    String CORE_SYSTEM_PATH = "system.conf";
    String CORE_BOT_CONF_PATH = "bot.conf";
    String CORE_SOUND_PATH = "sound";
    String CORE_SKIN_PATH = "textures";
    String CORE_SKIN_PENDULUM_PATH = CORE_SKIN_PATH + "/extra";
    String CORE_AVATAR_PATH = CORE_SKIN_PATH + "/extra/avatars";
    String CORE_COVER_PATH = CORE_SKIN_PATH + "/extra/covers";
    String CORE_BG_PATH = CORE_SKIN_PATH + "/extra/bgs";
    String CORE_DECK_PATH = "deck";
    String CORE_PACK_PATH = "pack";
    /**
     * 卡包展示目录在 APK assets 内的路径（中文包与开包图不区分语言，一律 data/pack），
     * Java UI 侧直接列该目录下的 *.ydk，不再拷贝到 files/ygocore/pack
     */
    String ASSET_PACK_PATH = ASSETS_PATH + CORE_PACK_PATH;
    /**
     * 卡包发售日期总表（来自 ygopro-card-list 的 pack.db.sql）的 asset 文件名，实际 asset 路径为
     * {@link #ASSETS_PATH} + 本名。每行 {@code INSERT INTO pack VALUES(卡密,'包号','包名','稀有度','yyyy-MM-dd');}
     * 提供每张卡的最初发售日期，比 pack 目录下 {@code xxxx-misc.ydk} 只知年份更精确。
     */
    String CORE_PACK_RELEASE_SQL = "pack.db.sql";
    String CORE_EXPANSIONS = "expansions";
    String CORE_SINGLE_PATH = "single";
    String CORE_IMAGE_PATH = "pics";
    String MOBILE_LOG = "log";
    String MOBILE_DECK_SHARE = "deckShare";
    String CORE_EXPANSIONS_IMAGE_PATH = "expansions/pics";
    String CORE_IMAGE_FIELD_PATH = "field";
    String CORE_SCRIPT_PATH = "script";
    /**
     * 旧版“卡包物化 cdb”落地目录名（位于 expansions/ 下）：包内 *.cdb 现由两套 C++
     * 直接从 zip/ypk 档案里读（gframe LoadDB + sqlite3_deserialize；薄 JNI 引擎同构），
     * 本目录不再生产，只用于 NativeScriptBootstrap 首次升级时回收历史残留
     */
    String CORE_PACK_CDB_DIR = "cdb";
    String CORE_REPLAY_PATH = "replay";
    String CORE_SCRIPTS_ZIP = "scripts.zip";
    String CORE_PICS_ZIP = "pics.zip";
    /**
     * native 档案挂载列表的 asset 标记前缀："asset:" 后接 assets 内相对路径（如
     * "asset:data/pics.zip"）。主资源 pics.zip / scripts.zip 改为直接读 APK assets，
     * gframe（game.cpp）对带该前缀的条目经 irrlicht AndroidAssetFileArchive 打开后按
     * ZIP 挂载；仍排在卡包档案之后，优先级顺序不变。<br>
     * 本次改造起，主 cards.cdb / strings.conf / bot.conf / ygo.ttf 的 native 侧路径
     * 也统一使用该前缀，native 在 IFileSystem::createAndOpenFile / AAssetManager_open
     * 之前剥前缀，Java 端按当前资料语言拼 "<lang>/data/..." 传入
     */
    String ASSET_ARCHIVE_PREFIX = "asset:";
    /** 默认字体 asset 路径（不分语言），与 copyFilesFromAssets(getDatapath(FONT_DIRECTORY), ...) 落地的源保持一致 */
    String ASSET_FONT_PATH = ASSET_ARCHIVE_PREFIX + ASSETS_PATH + FONT_DIRECTORY + "/" + DEFAULT_FONT_NAME;
    String CORE_SKIN_COVER = "cover.jpg";
    String CORE_SKIN_COVER2 = "cover2.jpg";
    String CORE_SKIN_BG = "bg.jpg";
    String CORE_SKIN_BG_MENU = "bg_menu.jpg";
    String CORE_SKIN_BG_DECK = "bg_deck.jpg";
    String CORE_SKIN_AVATAR_ME = "me.jpg";
    String CORE_SKIN_AVATAR_OPPONENT = "opponent.jpg";
    String UNKNOWN_IMAGE = "unknown.jpg";
    String YDK_FILE_EX = ".ydk";
    String YRP_FILE_EX = ".yrp";
    String YPK_FILE_EX = ".ypk";
    /** 增量升级包（手机端用本应用打开导入） */
    String YMP_FILE_EX = ".ymp";
    String LUA_FILE_EX = ".lua";
    int[] CORE_SKIN_BG_SIZE = new int[]{1920, 1080};

    int[] CORE_SKIN_CARD_MINI_SIZE = new int[]{44, 64};
    int[] CORE_SKIN_CARD_SMALL_SIZE = new int[]{177, 254};
    //原图
    int[] CORE_SKIN_CARD_MIDDLE_SIZE = new int[]{397, 578};

    int[] CORE_SKIN_CARD_COVER_SIZE = new int[]{200, 290};
    int[] CORE_SKIN_AVATAR_SIZE = new int[]{128, 128};
    int CARD_MAX_COUNT = 3;
    String[] IMAGE_EX = new String[]{".jpg", ".png"};

    String[] FILE_IMAGE_EX = new String[]{".bmp", ".jpg", ".png", ".gif"};

    String PREF_FONT_SIZE = "pref_settings_font_size";
    int DEF_PREF_FONT_SIZE = 14;

    String PREF_NOTCH_HEIGHT = "pref_notch_height";
    int DEF_PREF_NOTCH_HEIGHT = 0;

    String PREF_ONLY_GAME = "pref_settings_only_game";
    boolean DEF_PREF_ONLY_GAME = false;

    String PREF_READ_EX = "pref_settings_read_ex";
    boolean DEF_PREF_READ_EX = true;

    String PREF_KEEP_SCALE = "pref_settings_keep_scale";
    boolean DEF_PREF_KEEP_SCALE = false;

    //dp单位，游戏高度减少，留空白
    String PREF_WINDOW_TOP_BOTTOM = "pref_settings_window_top_bottom";
    int DEF_PREF_WINDOW_TOP_BOTTOM = 0;

    /*** 资源检查的并行路数（上限见 ResCheckTask.RES_CHECK_MAX_THREADS，共 9 个并行单元）：
     * 存储快的机器可多路重叠 IO，老机/eMMC 上多路可能反而抢带宽，故留成可调参数
     */
    String PREF_RES_CHECK_THREADS = "pref_settings_res_check_threads";
    int DEF_PREF_RES_CHECK_THREADS = 4;

    int REQUEST_CUT_IMG = 0x1000 + 0x10;
    int REQUEST_CHOOSE_FILE = 0x1000 + 0x20;
    int REQUEST_CHOOSE_IMG = 0x1000 + 0x21;
    int REQUEST_CHOOSE_FOLDER = 0x1000 + 0x22;
    int REQUEST_SETTINGS_CODE = 0x1000 + 0x23;

    int UNSORT_TIMES = 0x80;

    int CARD_RESULT_GRAVITY = Gravity.LEFT;
    int CARD_SEARCH_GRAVITY = Gravity.RIGHT;

    int DIALOG_POPUP_WIDTH_DP = 420;
    int DIALOG_POPUP_HEIGHT_DP = 280;

    /**
     * 弹窗尺寸竖屏自适应：宽度超出屏幕宽度时限制为屏幕宽度，高度按原宽高比等比缩小；
     * 横屏（宽度未超屏）时原样返回，各 Dialog 的 PopupWindow 与 DraggablePopupHelper 共用返回值
     * @return int[]{调整后宽, 调整后高}
     */
    static int[] fitPopupSizeToScreen(android.content.Context context, int width, int height) {
        int maxWidth = context.getResources().getDisplayMetrics().widthPixels;
        if (width > maxWidth && width > 0 && height > 0) {
            height = (int) ((long) height * maxWidth / width);
            width = maxWidth;
        }
        return new int[]{width, height};
    }

    int DEFAULT_CARD_COUNT = 500;
    int DECK_WIDTH_MAX_COUNT = 15;
    int DECK_WIDTH_COUNT = 10;
    int DECK_MAIN_MAX = 60;
    int DECK_EXTRA_MAX = 15;
    int DECK_SIDE_MAX = 15;
    int DECK_EXTRA_COUNT = (DECK_SIDE_MAX / DECK_WIDTH_COUNT * DECK_WIDTH_COUNT < DECK_SIDE_MAX) ? DECK_WIDTH_COUNT * 2 : DECK_WIDTH_COUNT;
    int DECK_SIDE_COUNT = DECK_EXTRA_COUNT;
    /** 卡组管理页搜索结果宫格的固定列数 */
    int DECK_MANAGE_RESULT_GRID_SPAN = 5;
    String URL_HELP = "https://ygom.top/tutorial.html";
    String URL_DONATE = "https://ifdian.net/a/ygomobile";
    String URL_MASTER_RULE_CN = "https://ocg-rule.readthedocs.io/";
    String WIKI_SEARCH_URL = "https://ygocdb.com/card/";
    String URL_YGO233_ADVANCE = "https://ygo233.com/pre";
    String URL_YGO233_DATAVER = "https://ygo233.com/pre/dataver";
    String URL_YGO233_FILE = "https://ygo233.com/pre/download-ygomobile";
    String URL_HOME_VERSION = "https://ygom.top/ver_code.json";
    String URL_BILIBILI_DYNAMIC = "https://m.bilibili.com/space/16033444/";
    String URL_HOME_VERSION_ALT = "https://sapi.moecube.com:444/cdn/ygom-site/ver_code.json";
    String URL_CARD_IMAGE_DOWNLOAD_LINK = "https://sapi.moecube.com:444/cdn/ygomobile-images/";
    String URL_GENESYS_LFLIST_DOWNLOAD_LINK = "https://sapi.moecube.com:444/cdn/ygopro-genesys/lflist.conf";
    String URL_CN_DATAVER = "https://sapi.moecube.com:444/cdn/ygopro-super-pre/data/version.txt";
    String URL_PRE_CARD = "https://sapi.moecube.com:444/cdn/ygopro-super-pre/data/test-release.json";
    String URL_SUPERPRE_CN_FILE = "https://sapi.moecube.com:444/cdn/ygopro-super-pre/archive/ygopro-super-pre.ypk";
    //内容为当前版本带版本号的完整包地址（如 ygopro-super-pre-29.33.ypk），增量更新从中取版本号
    String URL_SUPERPRE_LATEST_TAG = "https://sapi.moecube.com:444/cdn/ygopro-super-pre/data/latest-tag.txt";
    //MyCard 发布接口，与 MyCard 客户端相同：checksums/<app>/<版本>、update/<app>/<版本>
    String URL_MYCARD_RELEASE_API = "https://sapi.moecube.com:444/release/update/";
    int PORT_Mycard_Super_Pre_Server = 888;
    String URL_Mycard_Super_Pre_Server = "mygo.superpre.pro";
    String URL_Mycard_Super_Pre_Server_2 = "mygo2.superpre.pro";
    String PlayerName = "Knight of Hanoi";

    String SERVER_FILE = "server_list.xml";
    String SHARE_FILE = ".share_deck.png";

    //原目录文件路径
    String ORI_DECK = Environment.getExternalStorageDirectory() + "/" + Constants.PREF_DEF_GAME_DIR + "/" + Constants.CORE_DECK_PATH;
    String ORI_REPLAY = Environment.getExternalStorageDirectory() + "/" + Constants.PREF_DEF_GAME_DIR + "/" + Constants.CORE_REPLAY_PATH;
    String ORI_PICS = Environment.getExternalStorageDirectory() + "/" + Constants.PREF_DEF_GAME_DIR + "/" + Constants.CORE_IMAGE_PATH;
    String ORI_EXPANSIONS = Environment.getExternalStorageDirectory() + "/" + Constants.PREF_DEF_GAME_DIR + "/" + Constants.CORE_EXPANSIONS;
    /**
     * 外部存储根目录下的日志目录（{@code /sdcard/ygocore/log}）：已授予外部存储读取权限时，
     * 错误退出形成的崩溃日志优先落这里，便于不经应用直接用文件管理器取日志
     */
    String ORI_LOG = Environment.getExternalStorageDirectory() + "/" + Constants.PREF_DEF_GAME_DIR + "/" + Constants.MOBILE_LOG;

    long LOG_TIME = 2 * 1000;
    /***
     * 如果是双击显示，则单击拖拽
     */
    boolean DECK_SINGLE_PRESS_DRAG = true;

    /***
     * 卡组区「按住进批量勾选」的长按门槛（ms）：沿用旧版 500ms 的手感（一度拉长到 900ms，按下去要等
     * 一下才进多选，太迟）。决斗内卡组编辑器（DeckBatchSelectionManager）与卡组管理页
     * （DeckItemTouchHelper / DeckBatchEditController）共用本值：两处所有长按链都按它结算
     * （GestureDetector 与 View 内建长按的固定 500ms 只吞事件，不作为生效判据）。
     * 门槛压到 500ms 的代价是「按住准备拖动」时手指还没移动就先进了多选，故两处入口都配了
     * 「起拖否决长按」的仲裁：按住期间位移超阈值即作废长按计时，本次手势刚进多选、手指随即真拖
     * 起来的当场退出多选并接回单卡拖拽。调手感只改这里
     */
    long LONG_PRESS_DRAG = 500;
    /***
     * adb shell am start -n cn.garymb.ygomobile/cn.garymb.ygomobile.ui.home.MainActivity -a ygomobile.intent.action.DECK --es android.intent.extra.TEXT 青眼白龙.ydk
     * <p>
     * adb shell am start -n cn.garymb.ygomobile/cn.garymb.ygomobile.ui.home.MainActivity -a ygomobile.intent.action.DECK --es android.intent.extra.TEXT /sdcard/ygocore/deck/青眼白龙.ydk
     */
    String ACTION_OPEN_DECK = "ygomobile.intent.action.DECK";
    /***
     * Intent intent1=new Intent("ygomobile.intent.action.GAME");
     * intent1.putExtra("host", "127.0.0.1");
     * intent1.putExtra("port", 233);
     * intent1.putExtra("user", "player");
     * intent1.putExtra("room", "room$123");
     * intent1.setPackage("cn.garymb.ygomobile");
     * startActivity(intent1);
     */
    String ACTION_OPEN_GAME = "ygomobile.intent.action.GAME";
    /***
     * 用于应用间分享ygo资源（cdb、lflist、strings、pics、scripts）
     * <p>
     * Intent intent = new Intent("ygomobile.intent.action.SHARE_RESOURCE");
     * intent.putExtra("resources", new int[]{Constants.RESOURCE_CDB, Constants.RESOURCE_PICS});
     * intent.setPackage("cn.garymb.ygomobile");
     * startActivityForResult(intent, REQUEST_CODE);
     * <p>
     * 返回结果：
     * ARG_RESOURCE_URIS - Bundle, 包含各资源文件对应的Uri
     * ARG_VERSION_CODE - int, 分享方应用版本号
     * ARG_PACKAGE_NAME - String, 分享方包名
     * <p>
     * 当前支持的资源类型最大值可通过 application meta-data 查询：
     * ApplicationInfo info = getPackageManager().getApplicationInfo("cn.garymb.ygomobile", PackageManager.GET_META_DATA);
     * int maxType = info.metaData.getInt("ygomobile.intent.MAX_RESOURCE_TYPE");
     */
    String ACTION_SHARE_RESOURCE = "ygomobile.intent.action.SHARE_RESOURCE";
    String ARG_RESOURCES = "resources";
    String ARG_RESOURCE_URIS = "resource_uris";
    String ARG_VERSION_CODE = "version_code";
    String ARG_PACKAGE_NAME = "package_name";

    //资源类型常量
    int RESOURCE_CDB = 0;
    int RESOURCE_LFLIST = 1;
    int RESOURCE_STRINGS = 2;
    int RESOURCE_PICS = 3;
    int RESOURCE_SCRIPTS = 4;

    /***
     * 用于从其他应用接收并保存卡组文件
     * <p>
     * ClipData clipData = ClipData.newRawUri("deck", deckUri);
     * Intent intent = new Intent("ygomobile.intent.action.SAVE_DECK");
     * intent.putExtra("deck_name", "青眼白龙");
     * intent.setClipData(clipData);
     * intent.setPackage("cn.garymb.ygomobile");
     * startActivity(intent);
     */
    String ACTION_SAVE_DECK = "ygomobile.intent.action.SAVE_DECK";
    String ARG_DECK_NAME = "deck_name";

    /***
     * 从其他应用接收并安装主题资源（textures目录下的素材），安装形式通过 {@link #ARG_THEME_TYPE} 区分：
     * <p>
     * 1. 主题包(zip，{@link #THEME_TYPE_ZIP})：ClipData 中传入一个 zip 的 Uri，
     *    zip 最外层目录为 textures，解压后直接覆盖资源目录下 textures 内的同名文件。
     *    <br/>{@code intent.putExtra(Constants.ARG_THEME_NAME, "主题名");  // 可选，缺省"未知主题"}
     * <p>
     * 2. 多文件({@link #THEME_TYPE_FILES})：ClipData 中按顺序传入多个文件 Uri，
     *    并通过 String[] 传每个文件在 textures 内的相对路径(含文件名)，如 "bg.jpg" 或 "/extra/tsettings.png"，
     *    前导 "/" 有无均可，空目录即 textures 根目录。
     *    <br/>{@code intent.putExtra(Constants.ARG_THEME_FILE_PATHS, new String[]{"bg.jpg", "/extra/tsettings.png"});}
     */
    String ACTION_SAVE_THEME = "ygomobile.intent.action.SAVE_THEME";
    /**
     * 主题包名字，仅安装zip时使用
     */
    String ARG_THEME_NAME = "theme_name";
    /**
     * 主题安装类型
     */
    String ARG_THEME_TYPE = "theme_type";
    /**
     * zip主题包，最外层目录为textures
     */
    int THEME_TYPE_ZIP = 0;
    /**
     * textures文件夹里面的具体文件
     */
    int THEME_TYPE_FILES = 1;
    /**
     * 主题文件相对路径列表
     * 多文件模式下，每个元素是 textures 内的相对路径(含文件名)，如 "bg.jpg" 或 "/extra/tsettings.png"
     */
    String ARG_THEME_FILE_PATH_LIST = "theme_file_path_list";
    String DEFAULT_THEME_NAME = "未知主题";

    String ACTION_RELOAD = "ygomobile.intent.action.RELOAD";
    /** 经典界面对局页面（{@code :game} 进程）开/关时发给主进程，只发给本应用（见 DuelPresence） */
    String ACTION_GAME_DUEL = "ygomobile.intent.action.GAME_DUEL";
    /** 应用内更新：取消下载（通知上的"取消"按钮、对话框里的取消，经下载服务处理） */
    String ACTION_SELF_UPDATE_CANCEL = "ygomobile.intent.action.SELF_UPDATE_CANCEL";
    String IMAGE_URL = "https://github.com/fallenstardust/YGOMobile-pics/master/pics/%s.jpg";
    String IMAGE_FIELD_URL = "https://github.com/fallenstardust/YGOMobile-pics/master/pics/field/%s.jpg";
    String IMAGE_URL_EX = ".jpg";
    String IMAGE_FIELD_URL_EX = ".png";
    /**
     * https://m.ygomobile.com/deck?ydk=卡组名&main=124563789,12456487&extra=123,145&side=4564,4546
     * ygomobile://m.ygomobile.com/deck?ydk=卡组名&main=124563789,12456487&extra=123,145&side=4564,4546
     * <p>
     * https://m.ygomobile.com/game?host=127.0.0.1&port=233&user=player&room=1235$123
     * ygomobile://m.ygomobile.com/game?host=127.0.0.1&port=233&user=player&room=1235$123
     */
    String PATH_DECK = "/deck";
    String SCHEME_HTTP = "http";
    String SCHEME_HTTPS = "https";
    String SCHEME_APP = "http";
    String URI_HOST = "deck.ourygo.top";
    String URI_DECK = "deck";
    String URI_ROOM = "room";

    String QUERY_YDK = "ydk";
    String QUERY_NAME = "name";
    /**
     * 打开卡组的路径，参数可以是以下两种形式:
     * <br/>1、青眼白龙.ydk
     * <br/> 2、/sdcard/ygocore/deck/青眼白龙.ydk
     */
    String ARG_OPEN_DECK_PATH = "openDeckPath";
    String PATH_ROOM = "/room";
    String QUERY_HOST = "host";
    String QUERY_PORT = "port";
    String QUERY_USER = "user";
    String QUERY_ROOM = "room";

    //额外的cdb
    boolean NETWORK_IMAGE = false;
    boolean SHOW_MYCARD = true;

    //打开ydk，是否复制到文件夹
    boolean COPY_YDK_FILE = false;

    String TAG = "ygo-java";

    String DEF_ENCODING = "utf-8";
    String QUERY_VERSION = "v";
    String QUERY_YGO_TYPE="ygotype";

    //禁限角标高度占卡图高度的比例，调大此值角标变大（原1/4即0.25f）
    float CARD_LIMIT_OVERLAY_RATIO = 0.3f;
    //角标数字字号占角标边长的比例（常规/三位数大数值）
    float CARD_LIMIT_NUM_TEXT_RATIO = 0.6f;
    float CARD_LIMIT_NUM_TEXT_RATIO_SMALL = 0.45f;

    public final String officialExCardPackageName = "ygopro-super-pre";//官方扩展卡包ypk文件的名称
    public final String mercuryExCardPackageName = "ygo233.com-pre-release";//23333扩展卡包ypk文件的名称
    public final String cacheExCardPackageName = "内测先行卡";//临时扩展卡包ypk文件的名称
}
