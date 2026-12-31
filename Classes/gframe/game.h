#ifndef GAME_H
#define GAME_H

#include "config.h"
#include "mysignal.h"
#include "client_field.h"
#include "deck_con.h"
#include "menu_handler.h"
#include <ctime>
#include <unordered_map>
#include <vector>
#include <list>
#include <mutex>
#include <functional>
#include <irrlicht.h>
#include "sound_manager.h"

namespace irr {
	namespace gui {
		class CGUITTFont;
	}
}

namespace ygo {

constexpr int DEFAULT_DUEL_RULE = CURRENT_RULE;
constexpr int CONFIG_LINE_SIZE = 1024;

constexpr int GAME_WINDOW_WIDTH = 1024;
constexpr int GAME_WINDOW_HEIGHT = 640;
constexpr int CARD_IMG_WIDTH = 200;
constexpr int CARD_IMG_HEIGHT = 290;
constexpr int CARD_THUMB_WIDTH = 44;
constexpr int CARD_THUMB_HEIGHT = 64;

template<size_t N>
bool IsExtension(const wchar_t* filename, const wchar_t(&extension)[N]) {
	auto flen = std::wcslen(filename);
	constexpr size_t elen = N - 1;
	if (!elen || flen < elen)
		return false;
	return !mywcsncasecmp(filename + (flen - elen), extension, elen);
}

template<size_t N>
bool IsExtension(const char* filename, const char(&extension)[N]) {
	auto flen = std::strlen(filename);
	constexpr size_t elen = N - 1;
	if (!elen || flen < elen)
		return false;
	return !mystrncasecmp(filename + (flen - elen), extension, elen);
}

struct Config {
	bool use_d3d{ false };
	bool use_image_scale_multi_thread{ false };
	bool use_image_load_background_thread{ false };
	unsigned short antialias{ 2 };
	unsigned int enable_log{ 0x3 };
	unsigned short serverport{ 7911 };
	unsigned char textfontsize{ 18 };
	wchar_t lasthost[100]{};
	wchar_t lastport[10]{};
	wchar_t nickname[20]{ L"YGOMobile_User" };
	wchar_t gamename[20]{ L"YGOMobile_Game" };
	wchar_t roompass[20]{};
	//path
    wchar_t last_limit_list_name[256]{};
    wchar_t last_genesys_limit_list_name[256]{};
	wchar_t lastcategory[256]{};
	wchar_t lastdeck[256]{};
	char textfont[256]{};
	char numfont[256]{};
	wchar_t bot_deck_path[256]{};
	//settings
	int chkMAutoPos{ 0 };
	int chkSTAutoPos{ 0 };
	int chkRandomPos{ 0 };
	int chkAutoChain{ 0 };
	int chkWaitChain{ 0 };
	int chkDefaultShowChain{ 0 };
	int chkIgnore1{ 0 };
	int chkIgnore2{ 0 };
	int use_lflist{ 1 };
	int lflist_locked{ 0 };
	int default_lflist{ 0 };
	int default_rule{ DEFAULT_DUEL_RULE };
	int hide_setname{ 0 };
	int hide_hint_button{ 0 };
	int control_mode{ 0 };
	int draw_field_spell{ 1 };
	int separate_clear_button{ 1 };
	int auto_search_limit{ -1 };
	int search_multiple_keywords{ 1 };
	int chkIgnoreDeckChanges{ 0 };
	int defaultOT{ 1 };
	int enable_bot_mode{ 0 };
	int bot_room_public{ 0 };
	int quick_animation{ 0 };
	int auto_save_replay{ 0 };
	int draw_single_chain{ 0 };
	int solid_selection_line{ 0 };
	int hide_player_name{ 0 };
	int prefer_expansion_script{ 1 };
	int enable_genesys_mode{ 0 };
    int use_genesys_lflist{ 0 };
	int genesys_lflist_locked{ 0 };
	int default_genesys_lflist{ 0 };
	//sound
	bool enable_sound{ true };
	bool enable_music{ true };
	double sound_volume{ 0.5 };
	double music_volume{ 0.5 };
	double music_mode;
};

struct DuelInfo {
	bool isStarted{ false };
	bool isInDuel{ false };
	bool isFinished{false};
	bool isReplay{ false };
	bool isReplaySkiping{ false };
	bool isFirst{ false };
	bool isTag{ false };
	bool isSingleMode{ false };
	bool is_shuffling{ false };
	bool tag_player[2]{};
	bool isReplaySwapped{ false };
	int lp[2]{};
	int start_lp{ 0 };
	int duel_rule{ 0 };
	int turn{ 0 };
	short curMsg{ 0 };
	wchar_t hostname[20]{};
	wchar_t clientname[20]{};
	wchar_t hostname_tag[20]{};
	wchar_t clientname_tag[20]{};
	wchar_t strLP[2][16]{};
	std::wstring vic_string;
	unsigned char player_type{ 0 };
	unsigned char time_player{ 0 };
	unsigned short time_limit{ 0 };
	unsigned short time_left[2]{};

	void Clear();

	int card_count[2];
	int total_attack[2];
	wchar_t str_time_left[2][16];
	irr::video::SColor time_color[2];
	wchar_t str_card_count[2][16];
	wchar_t str_total_attack[2][16];
	irr::video::SColor card_count_color[2];
	irr::video::SColor total_attack_color[2];
};

struct BotInfo {
	wchar_t name[256]{};
	wchar_t command[256]{};
	wchar_t desc[256]{};
	bool support_master_rule_3{ false };
	bool support_new_master_rule{ false };
	bool support_master_rule_2020{ false };
	bool select_deckfile{ false };
};

struct FadingUnit {
	bool signalAction{};
	bool isFadein{};
	int fadingFrame{};
	int autoFadeoutFrame{};
	irr::gui::IGUIElement* guiFading{};
	irr::core::recti fadingSize;
	irr::core::vector2di fadingUL;
	irr::core::vector2di fadingLR;
	irr::core::vector2di fadingDiff;
};

class Game:irr::IProcessEventReceiver{

public:
	bool Initialize(ANDROID_APP app, irr::android::InitOptions *options);
	void MainLoop();
	void BuildProjectionMatrix(irr::core::matrix4& mProjection, irr::f32 left, irr::f32 right, irr::f32 bottom, irr::f32 top, irr::f32 znear, irr::f32 zfar);
	void FixFontGlitch();
	irr::core::dimension2d<irr::u32> GetGUIFontDimension(const wchar_t* text) const;
	irr::s32 GetGUIFontKerningHeight() const;
	void InitStaticText(irr::gui::IGUIStaticText* pControl, irr::u32 cWidth, irr::u32 cHeight, irr::gui::CGUITTFont* font, const wchar_t* text);
	std::wstring SetStaticText(irr::gui::IGUIStaticText* pControl, irr::u32 cWidth, irr::gui::CGUITTFont* font, const wchar_t* text, irr::u32 pos = 0);
	void LoadExpansions();
	void RefreshCategoryDeck(irr::gui::IGUIComboBox* cbCategory, irr::gui::IGUIComboBox* cbDeck, bool selectlastused = true);
	void RefreshDeck(irr::gui::IGUIComboBox* cbCategory, irr::gui::IGUIComboBox* cbDeck);
	void RefreshDeck(const wchar_t* deckpath, const std::function<void(const wchar_t*)>& additem);
	void RefreshReplay();
	void RefreshSingleplay();
	void RefreshBot();
	void Draw2DImageQuad(irr::video::IVideoDriver* driver, irr::video::ITexture* texture, const irr::core::recti& sourceRect,
						 const irr::core::vector2di corner[4], bool useAlphaChannel = true, irr::video::SColor color = 0xffffffff);
	void DrawSelectionLine(irr::video::S3DVertex* vec, bool stipple, irr::video::SColor color);
	void DrawSelectionLine(irr::gui::IGUIElement* element, int width, irr::video::SColor color);
	void DrawBackGround();
	void DrawLinkedZones(ClientCard* pcard, ClientCard* fcard = 0);
	void CheckMutual(ClientCard* pcard, int mark);
	void DrawCards();
	void DrawCard(ClientCard* pcard);
	void DrawMisc();
	void DrawStatus(ClientCard* pcard, int x1, int y1, int x2, int y2);
	void DrawGUI(); // called from MainLoop with gMutex held
	void DrawSpec();
	void DrawBackImage(irr::video::ITexture* texture);
	void ShowElement(irr::gui::IGUIElement* element, int autoframe = 0); // caller must hold gMutex
	void HideElement(irr::gui::IGUIElement* element, bool set_action = false); // caller must hold gMutex
	void PopupElement(irr::gui::IGUIElement* element, int hideframe = 0); // caller must hold gMutex
	void SetImageButtonDrawing(irr::gui::IGUIElement* element, bool draw = true);
	void WaitFrameSignal(int frame);
	void DrawThumb(const CardDataC* cp, irr::core::vector2di pos, const LFList* lflist, bool drag = false);
	void DrawDeckBd();
	void LoadConfig();
	void SaveConfig();
	void ShowCardInfo(int code, bool resize = false);
	void ClearCardInfo(int player = 0);
	void AddLog(const wchar_t* msg, int param = 0);
	void AddChatMsg(const wchar_t* msg, int player, bool play_sound = false);
	void ClearChatMsg();
	void AddDebugMsg(const char* msgbuf);
	void ErrorLog(const char* msgbuf);
	void ClearTextures(); // caller must hold gMutex
	void CloseGameButtons();
	void CloseGameWindow();
	void CloseDuelWindow();
	void stopBGM();
	void playBGM();
	void RefreshTimeDisplay();
	void SetCardS3DVertex();
	void DrawSelField(int player, int loc, size_t seq, irr::video::ITexture* texture, bool reverse = false, bool spin = false);
	void addMessageBox(const wchar_t* caption, const wchar_t* text);
	void initUtils(){}
	void OnGameClose();
	void ChangeToIGUIImageWindow(irr::gui::IGUIWindow* window, irr::gui::IGUIImage** pWindowBackground, irr::video::ITexture* image);
	void ChangeToIGUIImageButton(irr::gui::IGUIButton* button, irr::video::ITexture* image, irr::video::ITexture* pressedImage, irr::gui::CGUITTFont* font=0);
	// 表情显示方法
    void ShowEmoticon(const std::wstring& emoticonCode, bool isFromMe);
    void DrawEmoticon();
    void DrawBubbleHeptagonBorder(const irr::core::recti& rect, irr::video::SColor color, int borderWidth) const;
    virtual std::wstring OnReceiveChatMessage(const std::wstring& msg, bool isFromMe);
    virtual std::wstring AppendCardNames(const std::wstring& msg);

	int LocalPlayer(int player) const;
	int OppositePlayer(int player);
	int ChatLocalPlayer(int player);
	const wchar_t* LocalName(int local_player);

	bool HasFocus(irr::gui::EGUI_ELEMENT_TYPE type) const {
		irr::gui::IGUIElement* focus = env->getFocus();
		return focus && focus->hasType(type);
	}

	void TrimText(irr::gui::IGUIElement* editbox) const {
		irr::core::stringw text(editbox->getText());
		text.trim();
		editbox->setText(text.c_str());
	}
	void ResizeChatInputWindow();
	void ResizePosSelectButtons();
	void ResizeCardSelectButtons(irr::gui::IGUIWindow* window, irr::gui::IGUIImage* bgWindow, irr::gui::IGUIStaticText** labels, irr::gui::IGUIButton** images,
		irr::gui::IGUIScrollBar* scrollbar, irr::gui::IGUIButton* buttonOK, const std::vector<ClientCard*>& cards);
	irr::core::recti Resize(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
	irr::core::recti Resize(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2, irr::s32 dx, irr::s32 dy, irr::s32 dx2, irr::s32 dy2);
	irr::core::vector2di Resize(irr::s32 x, irr::s32 y);
	irr::core::vector2di ResizeReverse(irr::s32 x, irr::s32 y);
	irr::core::recti ResizePhaseHint(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2, irr::s32 width);
	irr::core::recti ResizeWin(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
	irr::core::recti ResizeCardImgWin(irr::s32 x, irr::s32 y, irr::s32 mx, irr::s32 my);
	irr::core::recti ResizeCardHint(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
	irr::core::vector2di ResizeCardHint(irr::s32 x, irr::s32 y);
	irr::core::recti ResizeCardMid(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2, irr::s32 midx, irr::s32 midy);
	irr::core::vector2di ResizeCardMid(irr::s32 x, irr::s32 y, irr::s32 midx, irr::s32 midy);
	irr::core::recti ResizeFit(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
    irr::core::recti Resize_Y(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
    irr::core::recti Resize_X_Y(irr::s32 x, irr::s32 y, irr::s32 x2, irr::s32 y2);
    irr::core::vector2di Resize_Y(irr::s32 x, irr::s32 y);

	static bool SpawnAsync(const std::wstring& exePath, const std::vector<std::wstring>& args);
    template<typename T>
    static std::vector<T> TokenizeString(T input, const T& token);
	template<typename T>
	static void DrawShadowText(irr::gui::CGUITTFont* font, const T& text, const irr::core::rect<irr::s32>& position, const irr::core::rect<irr::s32>& padding,
		irr::video::SColor color = 0xffffffff, irr::video::SColor shadowcolor = 0xff000000, bool hcenter = false, bool vcenter = false, const irr::core::rect<irr::s32>* clip = nullptr);
    template<typename T>
    static void DrawBoldText(irr::gui::CGUITTFont* font, const T& text, const irr::core::rect<irr::s32>& position,
		irr::video::SColor color = 0xffffffff, irr::video::SColor shadowcolor = 0xff000000, bool hcenter = false, bool vcenter = false);

	std::unique_ptr<SoundManager> soundManager;
	std::mutex gMutex;
	Signal frameSignal;
	Signal actionSignal;
	Signal replaySignal;
	Signal singleSignal;
	Signal closeSignal;
	Signal closeDoneSignal;
	Config gameConf;
	DuelInfo dInfo;

	std::list<FadingUnit> fadingList;
	std::vector<int> logParam;
	std::wstring chatMsg[8];
	std::vector<BotInfo> botInfo;

	int hideChatTimer{};
	bool hideChat{};
	int chatTiming[8]{};
	int chatType[8]{};
	unsigned short linePattern{ 0 };
	unsigned short stippleMask{ 0x0f0f };
	int waitFrame{};
	int signalFrame{};
	int actionParam{};
	int showingcode{};
	const wchar_t* showingtext{};
	int showcard{};
	int showcardcode{};
	int showcarddif{};
	int showcardp{};
	int is_attacking{};
	int attack_sv{};
	irr::core::vector3df atk_r;
	irr::core::vector3df atk_t;
	float atkdy{};
	int lpframe{};
	int lpd{};
	int lpplayer{};
	irr::u32 lpccolor{};
	std::wstring lpcstring;
	bool always_chain{};
	bool ignore_chain{};
	bool chain_when_avail{};

	bool is_building{};
	bool is_siding{};
	bool exit_on_return{ false };
	bool bot_mode{ false };
	std::wstring pending_bot_executable;
	std::vector<std::wstring> pending_bot_args;

	irr::core::dimension2d<irr::u32> window_size;
	float xScale{ 1.0f };
	float yScale{ 1.0f };

	ClientField dField;
	DeckBuilder deckBuilder;
	MenuHandler menuHandler;
	irr::IrrlichtDevice* device{};
	irr::video::IVideoDriver* driver{};
	irr::scene::ISceneManager* smgr{};
	irr::scene::ICameraSceneNode* camera{};
	std::vector<Utils::IrrArchiveHelper> archives;
	//GUI
	irr::gui::IGUIEnvironment* env{};
	irr::gui::CGUITTFont* guiFont{};
	irr::gui::CGUITTFont* textFont{};
	irr::gui::CGUITTFont* numFont{};
	irr::gui::CGUITTFont* adFont{};
	irr::gui::CGUITTFont* lpcFont{};
	irr::gui::CGUITTFont* titleFont{};
	irr::gui::CGUITTFont* miniFont{};
	irr::gui::CGUITTFont* icFont{};
	// textures must be added in the main thread which handle OpenGL context,
	// {card_code, rotated} written in network thread, loaded in main thread's DrawGUI
	std::unordered_map<irr::gui::IGUIButton*, std::pair<int, bool>> btnImagePending;
	// persistent tracking for image refresh on resize:
	// {card_code, rotated} for buttons showing a card image from GetTextureButton
	std::unordered_map<irr::gui::IGUIButton*, std::pair<int, bool>> btnCardImgInfo;
	// {cover_idx, rotated} for buttons showing a facedown card (cover) image
	std::unordered_map<irr::gui::IGUIButton*, std::pair<int, bool>> btnFacedownImgInfo;
	//card image
	irr::gui::IGUIStaticText* wCardImg{};
	irr::gui::IGUIImage* imgCard{};
	//imageButtons pallet
	irr::gui::IGUIWindow* wPallet;
	//Logs
	irr::gui::IGUIButton* imgLog;
	irr::gui::IGUIWindow* wLogs;
	irr::gui::IGUIImage* bgLogs;
	irr::gui::IGUIListBox* lstLog;
	irr::gui::IGUIButton* btnClearLog;//
	irr::gui::IGUIButton* btnCloseLog;//
	//imageButton BGM
	irr::gui::IGUIButton* imgVol;
    //imageButton Quick Animation
    irr::gui::IGUIButton* imgQuickAnimation;
	//imageButton Chatting
    irr::gui::IGUIButton* imgChat;
    irr::gui::IGUIButton* imgEmoticon;
	//Settings
	irr::gui::IGUIButton* imgSettings;
	irr::gui::IGUIWindow* wSettings;
	irr::gui::IGUIImage* bgSettings;
	irr::gui::IGUIButton* btnCloseSettings;//
	//hint text
	irr::gui::IGUIStaticText* stHintMsg{};
	irr::gui::IGUIStaticText* stTip{};
	irr::gui::IGUIStaticText* stCardListTip{};
	//infos
	irr::gui::IGUIWindow* wInfos;
	irr::gui::IGUIImage* bgInfos;
	irr::gui::IGUIStaticText* stName{};
	irr::gui::IGUIStaticText* stInfo{};
	irr::gui::IGUIStaticText* stDataInfo{};
	irr::gui::IGUIStaticText* stSetName{};
	irr::gui::IGUIStaticText* stText{};
	irr::gui::IGUIScrollBar* scrCardText{};
	irr::gui::IGUICheckBox* chkMAutoPos{};
	irr::gui::IGUICheckBox* chkSTAutoPos{};
	irr::gui::IGUICheckBox* chkRandomPos{};
	irr::gui::IGUICheckBox* chkAutoChain{};
	irr::gui::IGUICheckBox* chkWaitChain{};
	irr::gui::IGUICheckBox* chkDefaultShowChain{};
	irr::gui::IGUICheckBox* chkQuickAnimation{};
	irr::gui::IGUICheckBox* chkAutoSaveReplay{};
	irr::gui::IGUICheckBox* chkDrawSingleChain{};
	irr::gui::IGUICheckBox* chkHidePlayerName{};
	irr::gui::IGUIElement* elmTabSystemLast{};
	irr::gui::IGUIScrollBar* scrTabSystem{};
	
	irr::gui::IGUICheckBox* chkIgnoreDeckChanges{};
	irr::gui::IGUICheckBox* chkAutoSearch{};
	irr::gui::IGUICheckBox* chkMultiKeywords{};
	irr::gui::IGUICheckBox* chkPreferExpansionScript{};
	
	irr::gui::IGUICheckBox* chkLFlist{};
	irr::gui::IGUIComboBox* cbLFlist{};
	irr::gui::IGUICheckBox* chkDrawFieldSpell;
	irr::gui::IGUICheckBox* chkEnableGenesysMode;
    irr::gui::IGUICheckBox* chkGenesysLFlist;
	irr::gui::IGUIComboBox* cbGenesysLFlist;
	//sound
	irr::gui::IGUICheckBox* chkEnableSound{};
	irr::gui::IGUICheckBox* chkEnableMusic{};
	irr::gui::IGUIScrollBar* scrSoundVolume{};
	irr::gui::IGUIScrollBar* scrMusicVolume{};
	irr::gui::IGUICheckBox* chkMusicMode{};
	//main menu
	irr::gui::IGUIWindow* wMainMenu{};
	irr::gui::IGUIButton* btnLanMode{};
	irr::gui::IGUIButton* btnSingleMode{};
	irr::gui::IGUIButton* btnReplayMode{};
	irr::gui::IGUIButton* btnTestMode{};
	irr::gui::IGUIButton* btnDeckEdit{};
	irr::gui::IGUIButton* btnSettings;
	irr::gui::IGUIButton* btnModeExit{};
	//lan
	irr::gui::IGUIWindow* wLanWindow{};
	irr::gui::IGUIImage* bgLanWindow;
	irr::gui::IGUIEditBox* ebNickName{};
	irr::gui::IGUIListBox* lstHostList{};
	irr::gui::IGUIButton* btnLanRefresh{};
	irr::gui::IGUIEditBox* ebJoinHost{};
	irr::gui::IGUIEditBox* ebJoinPort{};
	irr::gui::IGUIEditBox* ebJoinPass{};
	irr::gui::IGUIButton* btnJoinHost{};
	irr::gui::IGUIButton* btnJoinCancel{};
	irr::gui::IGUIButton* btnCreateHost{};
	//create host
	irr::gui::IGUIWindow* wCreateHost{};
	irr::gui::IGUIImage* bgCreateHost;
	irr::gui::IGUIComboBox* cbHostLFlist{};
	irr::gui::IGUIComboBox* cbHostGenesysLFlist;
	irr::gui::IGUIComboBox* cbMatchMode{};
	irr::gui::IGUIComboBox* cbRule{};
	irr::gui::IGUIEditBox* ebTimeLimit{};
	irr::gui::IGUIEditBox* ebStartLP{};
	irr::gui::IGUIEditBox* ebStartHand{};
	irr::gui::IGUIEditBox* ebDrawCount{};
	irr::gui::IGUIEditBox* ebServerName{};
	irr::gui::IGUIEditBox* ebServerPass{};
	irr::gui::IGUIComboBox* cbDuelRule{};
	irr::gui::IGUICheckBox* chkNoCheckDeck{};
	irr::gui::IGUICheckBox* chkNoShuffleDeck{};
	irr::gui::IGUIButton* btnHostConfirm{};
	irr::gui::IGUIButton* btnHostCancel{};
	//host panel
	irr::gui::IGUIWindow* wHostPrepare{};
	irr::gui::IGUIImage* bgHostPrepare;
	irr::gui::IGUIButton* btnHostPrepDuelist{};
	irr::gui::IGUIButton* btnHostPrepOB{};
	irr::gui::IGUIStaticText* stHostPrepDuelist[4]{};
	irr::gui::IGUICheckBox* chkHostPrepReady[4]{};
	irr::gui::IGUIButton* btnHostPrepKick[4]{};
	irr::gui::IGUIComboBox* cbCategorySelect{};
	irr::gui::IGUIComboBox* cbDeckSelect{};
	irr::gui::IGUIStaticText* stHostPrepRule{};
	irr::gui::IGUIStaticText* stHostPrepOB{};
	irr::gui::IGUIButton* btnHostPrepReady{};
	irr::gui::IGUIButton* btnHostPrepNotReady{};
	irr::gui::IGUIButton* btnHostPrepStart{};
	irr::gui::IGUIButton* btnHostPrepCancel{};
	irr::gui::IGUIButton* btnHostDeckSelect;
	//replay
	irr::gui::IGUIWindow* wReplay{};
	irr::gui::IGUIImage* bgReplay;
	irr::gui::IGUIListBox* lstReplayList{};
	irr::gui::IGUIStaticText* stReplayInfo{};
	irr::gui::IGUIButton* btnLoadReplay{};
	irr::gui::IGUIButton* btnDeleteReplay{};
	irr::gui::IGUIButton* btnRenameReplay{};
	irr::gui::IGUIButton* btnReplayCancel{};
	irr::gui::IGUIButton* btnExportDeck{};
	irr::gui::IGUIButton* btnShareReplay;
	irr::gui::IGUIEditBox* ebRepStartTurn{};
	//single play
	irr::gui::IGUIWindow* wSinglePlay{};
	irr::gui::IGUIImage* bgSinglePlay;
	//TEST BOT MODE
	irr::gui::IGUIListBox* lstBotList{};
	irr::gui::IGUIStaticText* stBotInfo{};
	irr::gui::IGUIButton* btnStartBot{};
	irr::gui::IGUIButton* btnBotCancel{};
	irr::gui::IGUIComboBox* cbBotDeckCategory{};
	irr::gui::IGUIComboBox* cbBotDeck{};
    irr::gui::IGUIButton* btnBotDeckSelect;//
	irr::gui::IGUIComboBox* cbBotRule{};
	irr::gui::IGUICheckBox* chkBotHand{};
	irr::gui::IGUICheckBox* chkBotNoCheckDeck{};
	irr::gui::IGUICheckBox* chkBotNoShuffleDeck{};
	irr::gui::IGUIListBox* lstSinglePlayList{};
	irr::gui::IGUIStaticText* stSinglePlayInfo{};
	irr::gui::IGUICheckBox* chkSinglePlayReturnDeckTop{};
	irr::gui::IGUIButton* btnLoadSinglePlay{};
	irr::gui::IGUIButton* btnSinglePlayCancel{};
	//hand
	irr::gui::IGUIWindow* wHand{};
	irr::gui::IGUIButton* btnHand[3]{};
	//
	irr::gui::IGUIWindow* wFTSelect{};
	irr::gui::IGUIImage* bgFTSelect;
	irr::gui::IGUIButton* btnFirst{};
	irr::gui::IGUIButton* btnSecond{};
	//message
	irr::gui::IGUIWindow* wMessage{};
	irr::gui::IGUIImage* bgMessage;
	irr::gui::IGUIStaticText* stMessage{};
	irr::gui::IGUIButton* btnMsgOK{};
	//system message
	irr::gui::IGUIWindow* wSysMessage;
	irr::gui::IGUIImage* bgSysMessage;
	irr::gui::IGUIStaticText* stSysMessage;
	irr::gui::IGUIButton* btnSysMsgOK;
	//auto close message
	irr::gui::IGUIWindow* wACMessage{};
	irr::gui::IGUIStaticText* stACMessage{};
	//yes/no
	irr::gui::IGUIWindow* wQuery{};
	irr::gui::IGUIImage* bgQuery;
	irr::gui::IGUIStaticText* stQMessage{};
	irr::gui::IGUIButton* btnYes{};
	irr::gui::IGUIButton* btnNo{};
	//surrender yes/no
	irr::gui::IGUIWindow* wSurrender{};
	irr::gui::IGUIImage* bgSurrender;
	irr::gui::IGUIStaticText* stSurrenderMessage{};
	irr::gui::IGUIButton* btnSurrenderYes{};
	irr::gui::IGUIButton* btnSurrenderNo{};
	//options
	irr::gui::IGUIWindow* wOptions{};
	irr::gui::IGUIImage* bgOptions;
	irr::gui::IGUIStaticText* stOptions{};
	irr::gui::IGUIButton* btnOptionp{};
	irr::gui::IGUIButton* btnOptionn{};
	irr::gui::IGUIButton* btnOptionOK{};
	irr::gui::IGUIButton* btnOption[5]{};
	irr::gui::IGUIScrollBar* scrOption{};
	//pos selection
	irr::gui::IGUIWindow* wPosSelect{};
	irr::gui::IGUIImage* bgPosSelect;
	irr::gui::IGUIButton* btnPSAU{};
	irr::gui::IGUIButton* btnPSAD{};
	irr::gui::IGUIButton* btnPSDU{};
	irr::gui::IGUIButton* btnPSDD{};
	//card selection
	irr::gui::IGUIWindow* wCardSelect{};
	irr::gui::IGUIImage* bgCardSelect;
	irr::gui::IGUIStaticText* stCardSelect;
	irr::gui::IGUIButton* btnCardSelect[5]{};
	irr::gui::IGUIStaticText *stCardPos[5]{};
	irr::gui::IGUIScrollBar *scrCardList{};
	irr::gui::IGUIButton* btnSelectOK{};
	//card display
	irr::gui::IGUIWindow* wCardDisplay{};
	irr::gui::IGUIImage* bgCardDisplay;
	irr::gui::IGUIStaticText* stCardDisplay;
	irr::gui::IGUIButton* btnCardDisplay[5]{};
	irr::gui::IGUIStaticText *stDisplayPos[5]{};
	irr::gui::IGUIScrollBar *scrDisplayList{};
	irr::gui::IGUIButton* btnDisplayOK{};
	//announce number
	irr::gui::IGUIWindow* wANNumber{};
	irr::gui::IGUIImage* bgANNumber;
	irr::gui::IGUIStaticText* stANNumber;
	irr::gui::IGUIComboBox* cbANNumber{};
	irr::gui::IGUIButton* btnANNumber[12]{};
	irr::gui::IGUIButton* btnANNumberOK{};
	//announce card
	irr::gui::IGUIWindow* wANCard{};
	irr::gui::IGUIImage* bgANCard;
	irr::gui::IGUIStaticText* stANCard;
	irr::gui::IGUIEditBox* ebANCard{};
	irr::gui::IGUIListBox* lstANCard{};
	irr::gui::IGUIButton* btnANCardOK{};
	//announce attribute
	irr::gui::IGUIWindow* wANAttribute{};
	irr::gui::IGUIImage* bgANAttribute;
	irr::gui::IGUIStaticText* stANAttribute;
	irr::gui::IGUICheckBox* chkAttribute[ATTRIBUTES_COUNT]{};
	//announce race
	irr::gui::IGUIWindow* wANRace{};
	irr::gui::IGUIImage* bgANRace;
	irr::gui::IGUIStaticText* stANRace;
	irr::gui::IGUICheckBox* chkRace[RACES_COUNT]{};
	//cmd menu
	irr::gui::IGUIWindow* wCmdMenu{};
	irr::gui::IGUIButton* btnActivate{};
	irr::gui::IGUIButton* btnSummon{};
	irr::gui::IGUIButton* btnSPSummon{};
	irr::gui::IGUIButton* btnMSet{};
	irr::gui::IGUIButton* btnSSet{};
	irr::gui::IGUIButton* btnRepos{};
	irr::gui::IGUIButton* btnAttack{};
	irr::gui::IGUIButton* btnShowList{};
	irr::gui::IGUIButton* btnOperation{};
	irr::gui::IGUIButton* btnReset{};
	irr::gui::IGUIButton* btnShuffle{};
	//chat window
	irr::gui::IGUIWindow* wChat{};
	irr::gui::IGUIListBox* lstChatLog{};
	irr::gui::IGUIEditBox* ebChatInput{};
	irr::gui::IGUICheckBox* chkIgnore1{};
	irr::gui::IGUICheckBox* chkIgnore2{};
    irr::gui::IGUIWindow* wEmoticon;
    irr::gui::IGUIButton* btnEmoticon[16];
	//phase button
	irr::gui::IGUIStaticText* wPhase{};
	irr::gui::IGUIButton* btnPhaseStatus{};
	irr::gui::IGUIButton* btnBP{};
	irr::gui::IGUIButton* btnM2{};
	irr::gui::IGUIButton* btnEP{};
	//deck edit
	irr::gui::IGUIWindow* wDeckEdit;
	irr::gui::IGUIImage* bgDeckEdit;
	irr::gui::IGUIComboBox* cbDBCategory{};
	irr::gui::IGUIComboBox* cbDBDecks{};
	irr::gui::IGUIButton* btnManageDeck{};
	irr::gui::IGUIButton* btnClearDeck{};
	irr::gui::IGUIButton* btnSortDeck{};
	irr::gui::IGUIButton* btnShuffleDeck{};
	irr::gui::IGUIButton* btnSaveDeck{};
	irr::gui::IGUIButton* btnDeleteDeck{};
	irr::gui::IGUIButton* btnSaveDeckAs{};
	irr::gui::IGUIButton* btnSideOK{};
	irr::gui::IGUIButton* btnSideShuffle{};
	irr::gui::IGUIButton* btnSideSort{};
	irr::gui::IGUIButton* btnSideReload{};
	irr::gui::IGUIEditBox* ebDeckname{};
	irr::gui::IGUIStaticText* stDBCategory{};
	irr::gui::IGUIStaticText* stDeck{};
	irr::gui::IGUIStaticText* stCategory{};
	irr::gui::IGUIStaticText* stLimit{};
	irr::gui::IGUIStaticText* stAttribute{};
	irr::gui::IGUIStaticText* stRace{};
	irr::gui::IGUIStaticText* stAttack{};
	irr::gui::IGUIStaticText* stDefense{};
	irr::gui::IGUIStaticText* stStar{};
	irr::gui::IGUIStaticText* stSearch{};
	irr::gui::IGUIStaticText* stScale{};
	//deck manage
	irr::gui::IGUIWindow* wDeckManage{};
	irr::gui::IGUIImage* bgDeckManage;
	irr::gui::IGUIListBox* lstCategories{};
	irr::gui::IGUIListBox* lstDecks{};
	irr::gui::IGUIButton* btnNewCategory{};
	irr::gui::IGUIButton* btnRenameCategory{};
	irr::gui::IGUIButton* btnDeleteCategory{};
	irr::gui::IGUIButton* btnNewDeck{};
	irr::gui::IGUIButton* btnRenameDeck{};
	irr::gui::IGUIButton* btnDMDeleteDeck{};
	irr::gui::IGUIButton* btnMoveDeck{};
	irr::gui::IGUIButton* btnCopyDeck{};
	irr::gui::IGUIButton* btnCloseDM;
	irr::gui::IGUIWindow* wDMQuery;
	irr::gui::IGUIImage* bgDMQuery;
	irr::gui::IGUIStaticText* stDMMessage{};
	irr::gui::IGUIStaticText* stDMMessage2{};
	irr::gui::IGUIEditBox* ebDMName{};
	irr::gui::IGUIComboBox* cbDMCategory{};
	irr::gui::IGUIButton* btnDMOK{};
	irr::gui::IGUIButton* btnDMCancel{};
	irr::gui::IGUIScrollBar* scrPackCards{};
	//filter
	irr::gui::IGUIWindow* wFilter;
	irr::gui::IGUIImage* bgFilter;
	irr::gui::IGUIScrollBar* scrFilter{};
	irr::gui::IGUIComboBox* cbCardType{};
	irr::gui::IGUIComboBox* cbCardType2{};
	irr::gui::IGUIComboBox* cbRace{};
	irr::gui::IGUIComboBox* cbAttribute{};
	irr::gui::IGUIComboBox* cbLimit{};
	irr::gui::IGUIEditBox* ebStar{};
	irr::gui::IGUIEditBox* ebScale{};
	irr::gui::IGUIEditBox* ebAttack{};
	irr::gui::IGUIEditBox* ebDefense{};
	irr::gui::IGUIEditBox* ebCardName{};
	irr::gui::IGUIButton* btnEffectFilter{};
	irr::gui::IGUIButton* btnStartFilter{};
	irr::gui::IGUIButton* btnClearFilter{};
	irr::gui::IGUIWindow* wCategories{};
	irr::gui::IGUIImage* bgCategories;
	irr::gui::IGUICheckBox* chkCategory[32]{};
	irr::gui::IGUIButton* btnCategoryOK{};
	irr::gui::IGUIButton* btnMarksFilter{};
	irr::gui::IGUIWindow* wLinkMarks{};
	irr::gui::IGUIImage* bgLinkMarks;
	irr::gui::IGUIButton* btnMark[8]{};
	irr::gui::IGUIButton* btnMarksOK{};
	//sort type
	irr::gui::IGUIStaticText* wSort{};
	irr::gui::IGUIComboBox* cbSortType{};
	//replay save
	irr::gui::IGUIWindow* wReplaySave{};
	irr::gui::IGUIImage* bgReplaySave;
	irr::gui::IGUIEditBox* ebRSName{};
	irr::gui::IGUIButton* btnRSYes{};
	irr::gui::IGUIButton* btnRSNo{};
	//replay control
	irr::gui::IGUIWindow* wReplayControl;
	irr::gui::IGUIButton* btnReplayStart{};
	irr::gui::IGUIButton* btnReplayPause{};
	irr::gui::IGUIButton* btnReplayStep{};
	irr::gui::IGUIButton* btnReplayUndo{};
	irr::gui::IGUIButton* btnReplayExit{};
	irr::gui::IGUIButton* btnReplaySwap{};
	//surrender/leave
	irr::gui::IGUIButton* btnLeaveGame{};
	//swap
	irr::gui::IGUIButton* btnSpectatorSwap{};
	//chain control
	irr::gui::IGUIButton* btnChainIgnore{};
	irr::gui::IGUIButton* btnChainAlways{};
	irr::gui::IGUIButton* btnChainWhenAvail{};
	//cancel or finish
	irr::gui::IGUIButton* btnCancelOrFinish{};
	//big picture
	irr::gui::IGUIWindow* wBigCard{};
	irr::gui::IGUIImage* imgBigCard{};
	irr::gui::IGUIButton* btnBigCardOriginalSize{};
	irr::gui::IGUIButton* btnBigCardZoomIn{};
	irr::gui::IGUIButton* btnBigCardZoomOut{};
	irr::gui::IGUIButton* btnBigCardClose{};
	// 是否读取 expansions/ 扩展资源（扩展开关），Initialize 时从 InitOptions 写入
	bool readExpansions = true;
#ifdef _IRR_ANDROID_PLATFORM_
	ANDROID_APP appMain;
	int glversion;
	bool isPSEnabled;
	bool isNPOTSupported;
	irr::s32 ogles2Solid;
	irr::s32 ogles2TrasparentAlpha;
	irr::s32 ogles2BlendTexture;
	irr::android::CustomShaderConstantSetCallBack customShadersCallback;
	Signal externalSignal;
	// 主资料文件 asset 直读路径（已剥去 "asset:" 前缀， irrlicht IFileSystem::createAndOpenFile
	// 命中 AndroidAssetFileArchive 即可拿到）：Initialize 时从 InitOptions 写入，
	// LoadConfig / RefreshBot 等处直接取用，不再从 files/ygocore 读本地副本
	irr::io::path fontAssetPath;
	irr::io::path botConfAssetPath;
	// 当前资料语言残局目录在 assets 内的前缀（已剥 asset:，中文 data/single、其他 en/data/single）：
	// RefreshSingleplay 列目录与 ScriptReaderEx 中 ./single/* 回退一律取该前缀
	irr::io::path singleAssetPrefix;
	static void onHandleAndroidCommand(ANDROID_APP app, int32_t cmd);
#endif
	void setPositionFix(irr::core::position2di fix){
		InputFix = fix;
	}
	float optX(float x) {
		float x2 = x - InputFix.X;
		if (x2 < 0) {
			return 0;
		}
		return x2;
	}

	float optY(float y) {
		float y2 = y - InputFix.Y;
		if (y2 < 0) {
			return 0;
		}
		return y2;
	}
    void process(irr::SEvent &event);
private:
	irr::core::position2di InputFix;
    // 表情显示相关
    bool showingEmoticon = false;          // 是否正在显示表情

    bool isMyEmoticon = false;             // 是否是自己的表情
    std::wstring currentEmoticonCode;      // 当前显示的表情代码

};

extern Game* mainGame;
template<typename T>
inline std::vector<T> Game::TokenizeString(T input, const T & token) {
	std::vector<T> res;
	std::size_t pos;
	while((pos = input.find(token)) != T::npos) {
		if(pos != 0)
			res.push_back(input.substr(0, pos));
		input = input.substr(pos + 1);
	}
	if(input.size())
		res.push_back(input);
	return res;
}

}

#define SIZE_QUERY_BUFFER	0x4000

#define CARD_IMG_WIDTH		200
#define CARD_IMG_HEIGHT		287
#define CARD_THUMB_WIDTH	45
#define CARD_THUMB_HEIGHT	64

#define UEVENT_EXIT			0x1
#define UEVENT_TOWINDOW		0x2

#define COMMAND_ACTIVATE	0x0001
#define COMMAND_SUMMON		0x0002
#define COMMAND_SPSUMMON	0x0004
#define COMMAND_MSET		0x0008
#define COMMAND_SSET		0x0010
#define COMMAND_REPOS		0x0020
#define COMMAND_ATTACK		0x0040
#define COMMAND_LIST		0x0080
#define COMMAND_OPERATION	0x0100
#define COMMAND_RESET		0x0200

#define POSITION_HINT		0x8000

#define BUTTON_LAN_MODE				100
#define BUTTON_SINGLE_MODE			101
#define BUTTON_REPLAY_MODE			102
#define BUTTON_TEST_MODE			103
#define BUTTON_DECK_EDIT			104
#define BUTTON_MODE_EXIT			105
#define LISTBOX_LAN_HOST			110
#define BUTTON_JOIN_HOST			111
#define BUTTON_JOIN_CANCEL			112
#define BUTTON_CREATE_HOST			113
#define BUTTON_HOST_CONFIRM			114
#define BUTTON_HOST_CANCEL			115
#define BUTTON_LAN_REFRESH			116
#define BUTTON_HP_DUELIST			120
#define BUTTON_HP_OBSERVER			121
#define BUTTON_HP_START				122
#define BUTTON_HP_CANCEL			123
#define BUTTON_HP_KICK				124
#define CHECKBOX_HP_READY			125
#define BUTTON_HP_READY				126
#define BUTTON_HP_NOTREADY			127
#define COMBOBOX_HP_CATEGORY		128
#define BUTTON_HP_DECK_SELECT		129
#define LISTBOX_REPLAY_LIST			130
#define BUTTON_LOAD_REPLAY			131
#define BUTTON_CANCEL_REPLAY		132
#define BUTTON_DELETE_REPLAY		133
#define BUTTON_RENAME_REPLAY		134
#define BUTTON_EXPORT_DECK			135
#define BUTTON_SHARE_REPLAY         136
#define BUTTON_REPLAY_START			140
#define BUTTON_REPLAY_PAUSE			141
#define BUTTON_REPLAY_STEP			142
#define BUTTON_REPLAY_UNDO			143
#define BUTTON_REPLAY_EXIT			144
#define BUTTON_REPLAY_SWAP			145
#define BUTTON_REPLAY_SAVE			146
#define BUTTON_REPLAY_CANCEL		147
#define LISTBOX_SINGLEPLAY_LIST		150
#define BUTTON_LOAD_SINGLEPLAY		151
#define BUTTON_CANCEL_SINGLEPLAY	152
#define LISTBOX_BOT_LIST			153
#define BUTTON_BOT_START			154
#define COMBOBOX_BOT_RULE			155
#define COMBOBOX_BOT_DECKCATEGORY	156
#define BUTTON_BOT_DECK_SELECT		157
#define EDITBOX_CHAT				199

#define BUTTON_MSG_OK				200
#define BUTTON_YES					201
#define BUTTON_NO					202
#define BUTTON_SYS_MSG_OK			203
#define BUTTON_HAND1				205
#define BUTTON_HAND2				206
#define BUTTON_HAND3				207
#define BUTTON_FIRST				208
#define BUTTON_SECOND				209
#define BUTTON_POS_AU				210
#define BUTTON_POS_AD				211
#define BUTTON_POS_DU				212
#define BUTTON_POS_DD				213
#define BUTTON_OPTION_PREV			220
#define BUTTON_OPTION_NEXT			221
#define BUTTON_OPTION_OK			222
#define BUTTON_OPTION_0				223
#define BUTTON_OPTION_1				224
#define BUTTON_OPTION_2				225
#define BUTTON_OPTION_3				226
#define BUTTON_OPTION_4				227
#define SCROLL_OPTION_SELECT		228
#define BUTTON_CARD_0				230
#define BUTTON_CARD_1				231
#define BUTTON_CARD_2				232
#define BUTTON_CARD_3				233
#define BUTTON_CARD_4				234
#define SCROLL_CARD_SELECT			235
#define BUTTON_CARD_SEL_OK			236
#define TEXT_CARD_LIST_TIP			237
#define BUTTON_CMD_ACTIVATE			240
#define BUTTON_CMD_SUMMON			241
#define BUTTON_CMD_SPSUMMON			242
#define BUTTON_CMD_MSET				243
#define BUTTON_CMD_SSET				244
#define BUTTON_CMD_REPOS			245
#define BUTTON_CMD_ATTACK			246
#define BUTTON_CMD_SHOWLIST			247
#define BUTTON_CMD_SHUFFLE			248
#define BUTTON_CMD_RESET			249
#define BUTTON_ANNUMBER_OK			250
#define BUTTON_ANCARD_OK			251
#define EDITBOX_ANCARD				252
#define LISTBOX_ANCARD				253
#define CHECK_ATTRIBUTE				254
#define CHECK_RACE					255
#define BUTTON_BP					260
#define BUTTON_M2					261
#define BUTTON_EP					262
#define BUTTON_LEAVE_GAME			263
#define BUTTON_CHAIN_IGNORE			264
#define BUTTON_CHAIN_ALWAYS			265
#define BUTTON_CHAIN_WHENAVAIL		266
#define BUTTON_CANCEL_OR_FINISH		267
#define BUTTON_PHASE				268
#define BUTTON_ANNUMBER_1			270
#define BUTTON_ANNUMBER_2			271
#define BUTTON_ANNUMBER_3			272
#define BUTTON_ANNUMBER_4			273
#define BUTTON_ANNUMBER_5			274
#define BUTTON_ANNUMBER_6			275
#define BUTTON_ANNUMBER_7			276
#define BUTTON_ANNUMBER_8			277
#define BUTTON_ANNUMBER_9			278
#define BUTTON_ANNUMBER_10			279
#define BUTTON_ANNUMBER_11			280
#define BUTTON_ANNUMBER_12			281
#define BUTTON_DISPLAY_0			290
#define BUTTON_DISPLAY_1			291
#define BUTTON_DISPLAY_2			292
#define BUTTON_DISPLAY_3			293
#define BUTTON_DISPLAY_4			294
#define SCROLL_CARD_DISPLAY			295
#define BUTTON_CARD_DISP_OK			296
#define BUTTON_SURRENDER_YES		297
#define BUTTON_SURRENDER_NO			298

#define BUTTON_MANAGE_DECK			300
#define COMBOBOX_DBCATEGORY			301
#define COMBOBOX_DBDECKS			302
#define BUTTON_CLEAR_DECK			303
#define BUTTON_SAVE_DECK			304
#define BUTTON_SAVE_DECK_AS			305
#define BUTTON_DELETE_DECK			306
#define BUTTON_SIDE_RELOAD			307
#define BUTTON_SORT_DECK			308
#define BUTTON_SIDE_OK				309
#define BUTTON_SHUFFLE_DECK			310
#define COMBOBOX_MAINTYPE			311
#define COMBOBOX_SECONDTYPE			312
#define BUTTON_EFFECT_FILTER		313
#define BUTTON_START_FILTER			314
#define SCROLL_FILTER				315
#define EDITBOX_KEYWORD				316
#define BUTTON_CLEAR_FILTER			317
#define COMBOBOX_ATTRIBUTE			318
#define COMBOBOX_RACE				319
#define COMBOBOX_LIMIT				320
#define BUTTON_CATEGORY_OK			321
#define BUTTON_MARKS_FILTER			322
#define BUTTON_MARKERS_OK			323
#define COMBOBOX_SORTTYPE			324
#define EDITBOX_INPUTS				325
#define WINDOW_DECK_MANAGE			330
#define BUTTON_NEW_CATEGORY			331
#define BUTTON_RENAME_CATEGORY		332
#define BUTTON_DELETE_CATEGORY		333
#define BUTTON_NEW_DECK				334
#define BUTTON_RENAME_DECK			335
#define BUTTON_DELETE_DECK_DM		336
#define BUTTON_MOVE_DECK			337
#define BUTTON_COPY_DECK			338
#define LISTBOX_CATEGORIES			339
#define LISTBOX_DECKS				340
#define BUTTON_DM_OK				341
#define BUTTON_DM_CANCEL			342
#define BUTTON_CLOSE_DECKMANAGER	343
#define COMBOBOX_LFLIST				349
#define COMBOBOX_GENESYS_LFLIST		398//genesys禁卡表下拉菜单

#define BUTTON_CLEAR_LOG			350
#define LISTBOX_LOG					351
#define SCROLL_CARDTEXT				352
#define BUTTON_CLOSE_SETTINGS		353
#define BUTTON_CLOSE_LOG            354
#define CHECKBOX_AUTO_SEARCH		360
#define CHECKBOX_ENABLE_SOUND		361
#define CHECKBOX_ENABLE_MUSIC		362
#define SCROLL_VOLUME				363
#define CHECKBOX_DISABLE_CHAT		364
#define BUTTON_SETTINGS				365
#define BUTTON_BGM					366
#define BUTTON_SHOW_LOG				367
#define CHECKBOX_DRAW_FIELD_SPELL	368
#define CHECKBOX_QUICK_ANIMATION	369
#define BUTTON_CHATTING             370
#define SCROLL_SETTINGS			    371
#define CHECKBOX_MULTI_KEYWORDS		372
//#define CHECKBOX_PREFER_EXPANSION	373
#define CHECKBOX_DRAW_SINGLE_CHAIN	374
#define CHECKBOX_LFLIST				375
#define CHECKBOX_GENESYS_LFLIST		399//genesys禁卡表勾选
#define CHECKBOX_HIDE_PLAYER_NAME	376
#define BUTTON_QUICK_ANIMIATION	    379
#define BUTTON_BIG_CARD_CLOSE		380
#define BUTTON_BIG_CARD_ZOOM_IN		381
#define BUTTON_BIG_CARD_ZOOM_OUT	382
#define BUTTON_BIG_CARD_ORIG_SIZE	383
#define CHECKBOX_ENABLE_GENESYS_MODE    398//启用genesys模式
#define CHECKBOX_GENESYS_LFLIST		399//genesys禁卡表勾选
#define BUTTON_EMOTICON             999
#define BUTTON_EMOTICON_0           1000
#define BUTTON_EMOTICON_1           1001
#define BUTTON_EMOTICON_2           1002
#define BUTTON_EMOTICON_3           1003
#define BUTTON_EMOTICON_4           1004
#define BUTTON_EMOTICON_5           1005
#define BUTTON_EMOTICON_6           1006
#define BUTTON_EMOTICON_7           1007
#define BUTTON_EMOTICON_8           1008
#define BUTTON_EMOTICON_9           1009
#define BUTTON_EMOTICON_10          1010
#define BUTTON_EMOTICON_11          1011
#define BUTTON_EMOTICON_12          1012
#define BUTTON_EMOTICON_13          1013
#define BUTTON_EMOTICON_14          1014
#define BUTTON_EMOTICON_15          1015
#define AVAIL_OCG					0x1
#define AVAIL_TCG					0x2
#define AVAIL_CUSTOM				0x4
#define AVAIL_SC					0x8
#define AVAIL_OCGTCG				(AVAIL_OCG|AVAIL_TCG)

#define MAX_LAYER_COUNT	6

#ifdef _IRR_ANDROID_PLATFORM_
#define GUI_INFO_FPS 1000
#define LOG_TAG "ygopro-gframe"
#define ALOGV(...) __android_log_print(ANDROID_LOG_VERBOSE, LOG_TAG ,__VA_ARGS__)
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG ,__VA_ARGS__)
#define ALOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG ,__VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG ,__VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG ,__VA_ARGS__)
#endif
#endif // GAME_H
