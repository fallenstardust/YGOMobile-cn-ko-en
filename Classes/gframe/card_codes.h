#ifndef CARD_CODES_H
#define CARD_CODES_H

#include <cstdint>
#include <string>
#include <vector>

namespace ygo {

/**
 * 先行卡转为正式卡后的两个卡号：先行号与正式号，是同一张卡。对照表与规则在 Java 一侧（DuelCodes，与新游戏 UI 共用）。
 */
class CardCodes {
public:
	/** 卡库加载完之后调用 */
	static void Load();
	/** 本机认识的卡号：本机有这张卡就原样保留，没有才换成它的另一个卡号 */
	static uint32_t Known(uint32_t code);
	/** 同一张卡的、本机有的另一个卡号，没有则为 0 */
	static uint32_t Other(uint32_t code);
	/** 先行卡的正式卡也在本机时为正式号，否则为 code 本身 */
	static uint32_t OfficialHere(uint32_t code);
	/** 正式卡在本机有的先行卡 */
	static const std::vector<uint32_t>& TemporaryHere(uint32_t official);

	/** 收到的对局消息：本机没有的卡号就地换成同一张卡在本机有的那个，对手的卡才能显示（Java 的 HostCodes.fromServer） */
	static void FromServer(unsigned char* message, size_t len);

	/** 要发给该服务器的卡组 */
	static std::vector<int> Deck(const std::string& server, const std::vector<int>& deck);
	/** 服务器不认识卡组中的 code：应重发的卡组，空为没有可换的 */
	static std::vector<int> DeckRefused(uint32_t code);

	/** 玩家取消了准备 */
	static void NotReady();

	/** 一局开始或结束 */
	static void NewDuel();
	/** 玩家宣言了这张卡：要发出的卡号 */
	static int Declare(int code);
	/** 宣言被拒绝（MSG_RETRY）：0 为由玩家重选，WAIT 为稍后由 TimerConfirmed 给出，其他为要改发的卡号 */
	static int DeclareRefused(bool timed);
	/** 收到宣言卡片的询问（不含消息类型），返回值同上 */
	static int DeclareAsked(const unsigned char* question, size_t len, bool timed);
	/** 收到聊天：srvpro 以提示加重发询问表示拒绝 */
	static void Chat(const wchar_t* message);
	/** 即将发出应答 */
	static void Answering();
	/** 已向服务器确认计时：现在要发的卡号，没有则为 0 */
	static int TimerConfirmed();
	/** 决斗继续进行：最近一次宣言已被收下 */
	static void WentOn();

	// 本机做主机时：对局里每张卡只有一个卡号，只在收发时翻译（Java 的 HostCodes，两种界面的主机共用）

	/** 客户端提交的卡组就地换成对局里的卡号。返回 DuelPlayer::card_codes */
	static std::vector<int> FromClient(uint32_t deck[], size_t count);
	/** 客户端宣言的卡（应答的前四字节）换成对局里的卡号 */
	static void DeclaredByClient(unsigned char* response);
	/** 发给客户端的一个包的内容，空为不必翻译 */
	static std::vector<unsigned char> ToClient(const std::vector<int>& card_codes, unsigned char proto, const unsigned char* payload, size_t len);

	static constexpr int WAIT = -1;
};

}

#endif //CARD_CODES_H
