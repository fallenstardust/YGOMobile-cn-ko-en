// This file is part of the "Irrlicht Engine".
// For conditions of distribution and use, see copyright notice in irrlicht.h

#ifndef __IRR_ANDROID_TOOLS_H__
#define __IRR_ANDROID_TOOLS_H__

#include <irrlicht.h>
#include <android_native_app_glue.h>
#include <signal.h>
#include <vector>
#include <android/log.h>
#include <Android/CIrrDeviceAndroid.h>

#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, "ygomobile-native", __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, "ygomobile-native", __VA_ARGS__))

namespace irr {
namespace android {

class InitOptions {
public:
	InitOptions(void* data);
	inline irr::io::path getWorkDir() {
		return m_work_dir;
	}
	inline irr::io::path* getDBFiles() {
		return m_db_files;
	}
	inline irr::io::path* getArchiveFiles() {
		return m_archive_files;
	}
	inline int getArgc() {
		return m_argc;
	}
	inline irr::io::path* getArgv() {
		return m_argv;
	}
	inline int getDbCount() {
		return cdb_count;
	}
	inline int getArchiveCount() {
		return zip_count;
	}
	inline int getOpenglVersion() {
		return m_opengles_version;
	}
	inline int getCardQualityOp() {
		return m_card_quality;
	}
	inline bool isFontAntiAliasEnabled() {
		return m_font_aa_enabled;
	}
	inline bool isPendulumScaleEnabled() {
		return m_ps_enabled;
	}
	inline bool isReadExpansionsEnabled() const {
		return m_read_expansions;
	}
	// 主资料文件 asset 直读路径（带 "asset:" 前缀，Java NativeInitOptions 同序写入）：
	// native 侧统一 stripAsset 后交给 IFileSystem::createAndOpenFile / AAssetManager_open
	inline const irr::io::path& getFontPath() const { return m_font_path; }
	inline const irr::io::path& getStringsConfPath() const { return m_strings_conf_path; }
	inline const irr::io::path& getBotConfPath() const { return m_bot_conf_path; }
	// 内置禁限卡表在 assets 内的路径（不分语言，恒为 asset:data/conf/lflist.conf）
	inline const irr::io::path& getLflistConfPath() const { return m_lflist_conf_path; }
	// 当前资料语言残局目录在 assets 内的前缀（带 asset: 前缀，
	// 中文 asset:data/single、其他 asset:en/data/single）
	inline const irr::io::path& getSingleAssetPrefix() const { return m_single_asset_prefix; }
	~InitOptions()
    {
		if(m_db_files != NULL){
			delete[] m_db_files;
		}
		m_db_files = NULL;
		if(m_archive_files != NULL){
			delete[] m_archive_files;
		}
		m_archive_files = NULL;
		if(m_argv != NULL){
			delete[] m_argv;
		}
		m_argv = NULL;
    }
private:
	irr::io::path m_work_dir;
    irr::io::path* m_db_files;
    irr::io::path* m_archive_files;
	irr::io::path* m_argv;
	int m_argc;
    int m_opengles_version;
    int m_card_quality;
	int cdb_count;
	int zip_count;
    bool m_font_aa_enabled;
    bool m_ps_enabled;
	bool m_read_expansions = true;
	irr::io::path m_font_path;
	irr::io::path m_strings_conf_path;
	irr::io::path m_bot_conf_path;
	irr::io::path m_lflist_conf_path;
	irr::io::path m_single_asset_prefix;
};

static unsigned char signed_buff[16] = { 0x30, 0x82, 0x2, 0x41, 0x30, 0x82, 0x1,
		0xAA, 0xA0, 0x3, 0x2, 0x1, 0x2, 0x2, 0x4, 0x53 };

struct SDisplayMetrics {
	irr::s32 widthPixels;
	irr::s32 heightPixels;
	irr::f32 density;
	irr::s32 densityDpi;
	irr::f32 scaledDensity;
	irr::f32 xdpi;
	irr::f32 ydpi;
};
/* jni utils*/
// Access SDisplayMetrics
extern float getScreenWidth(ANDROID_APP app);

extern float getScreenHeight(ANDROID_APP app);

extern void OnShareFile(ANDROID_APP app, const char* _type, const char* name);

// Get SDCard path.
extern irr::io::path getExternalStorageDir(ANDROID_APP app);

// Get SDCard path.
extern irr::io::path getExternalFilesDir(ANDROID_APP app);

// Get cache path.
extern irr::io::path getCacheDir(ANDROID_APP app);

// Get database path.
extern irr::io::path getDBDir(ANDROID_APP app);

// Get global resource path
extern irr::io::path getResourcePath(ANDROID_APP app);

// Get card image path.
extern irr::io::path getCardImagePath(ANDROID_APP app);

//Toggle IME using global window token.
extern void toggleGlobalIME(ANDROID_APP app, bool pShow);

//Toggle IME using android UI trick.
extern void toggleIME(ANDROID_APP app, bool pShow, const char* hint);

//Init Java Irrlicht world.
extern core::position2di initJavaBridge(ANDROID_APP app, void* handle);

//Cause a haptic feedback.
extern void perfromHapticFeedback(ANDROID_APP app);

//perform trick
extern bool perfromTrick(ANDROID_APP app);

//toogle overlay view
extern void toggleOverlayView(ANDROID_APP app, bool pShow);

//Retrive customized resource directory()
extern irr::io::path getCoreConfigVersion(ANDROID_APP app);

//Retrive opengl version.
extern int getOpenglVersion(ANDROID_APP app);

//Retrive init options
extern InitOptions* getInitOptions(ANDROID_APP app);

//Retrive card quality settings.
extern int getCardQuality(ANDROID_APP app);

//Retrive local ip address(mostly for wifi only);
extern int getLocalAddr(ANDROID_APP app);

extern float getXScale(ANDROID_APP app);

extern float getYScale(ANDROID_APP app);

//Retrive font path.
extern irr::io::path getFontPath(ANDROID_APP app);

//Retrive last limit name.
extern irr::io::path getLastLimit(ANDROID_APP app);
extern irr::io::path getLastGenesysLimit(ANDROID_APP app);

//Retrive last deck name.
extern irr::io::path getLastDeck(ANDROID_APP app);

//Retrive last catagory name.
extern irr::io::path getLastCategory(ANDROID_APP app);

extern int getIntSetting(ANDROID_APP app, const char* key,int defvalue);

extern irr::io::path getSetting(ANDROID_APP app, const char* key);

//save last limit name.
extern void setLastLimit(ANDROID_APP app, const char* limitname);
extern void setLastGenesysLimit(ANDROID_APP app, const char* limitname);
//用户主动选表：统一写入表名、锁定标记与 N/A 记账
extern void selectLimitList(ANDROID_APP app, const char* limitname, bool genesys, bool locked);

//save last deck name.
extern void setLastDeck(ANDROID_APP app, const char* deckname);

//save last category name.
extern void setLastCategory(ANDROID_APP app, const char* catename);

extern void saveIntSetting(ANDROID_APP app, const char* key, int value);

extern void saveSetting(ANDROID_APP app, const char* key, const char* value);

//Pre-release and official card codes, see ClassicCodes.java.
extern std::vector<int> cardCodes(ANDROID_APP app, const char* request, const char* server, const std::vector<int>& values);

//Retrive font antialias options
extern bool getFontAntiAlias(ANDROID_APP app);

//Show Android compat gui;
extern void showAndroidComboBoxCompat(ANDROID_APP app, bool pShow,
		char** pContents, int count, int mode = 0);

/* android  event handlers*/
extern void process_input(ANDROID_APP app,
		struct android_poll_source* source);

extern s32 handleInput(ANDROID_APP app, AInputEvent* androidEvent);

extern void onGameExit(ANDROID_APP app);

extern void runWindbot(ANDROID_APP app, const char* args);

extern void deleteDeckSync(ANDROID_APP app, const char* deck_path);

extern void syncMoveDeck(ANDROID_APP app, const char* old_deck_path, const char* new_deck_path);

extern void syncRenameDeck(ANDROID_APP app, const char* deck_path, const char* new_deck_name);

extern void deleteCategoryDecksSync(ANDROID_APP app, const char* category_name);

extern void renameCategoryDecksSync(ANDROID_APP app, const char* old_category_name, const char* new_category_name);

extern void syncSaveDeck(ANDROID_APP app, const char* deck_path);

extern void requestNewDeckIdAndSync(ANDROID_APP app, const char* deck_path);

} // namespace android
} // namespace irr

#endif // __IRR_ANDROID_TOOLS_H__
