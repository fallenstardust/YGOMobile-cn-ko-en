#include <algorithm>
#include <atomic>
#include <cstring>
#include <unordered_map>
#include <unordered_set>
#include "card_codes.h"
#include "data_manager.h"
#include "game.h"
#include "network.h"
#include <android/android_tools.h>

namespace ygo {

namespace {
	std::unordered_map<uint32_t, uint32_t> official;                  // 先行号 -> 正式号
	std::unordered_map<uint32_t, std::vector<uint32_t>> temporary;    // 正式号 -> 本机有的先行号（升序）
	std::unordered_set<uint32_t> foreign;                             // 本机没有、但有它的另一个卡号的
	// 从宣言发出到决斗继续为止；其余时候不必询问 Java
	std::atomic<bool> declaring{ false };

	// 对照表为空时关闭（编译开关 PRERELEASE_BOTH_CODES，见 mobile/build.gradle）：所有卡号原样进出，不询问 Java
	bool enabled = false;

	std::vector<int> Ask(const char* request, const std::vector<int>& values = {}, const char* server = "") {
		if(!enabled)
			return {};
		return irr::android::cardCodes(mainGame->appMain, request, server, values);
	}
	int AskOne(const char* request, const std::vector<int>& values, int failed) {
		auto result = Ask(request, values);
		return result.empty() ? failed : result[0];
	}
	bool Here(uint32_t code) {
		auto& datas = dataManager.GetDataTable();
		return datas.find(code) != datas.end();
	}
	uint32_t OfficialOf(uint32_t code) {
		auto it = official.find(code);
		return it == official.end() ? code : it->second;
	}
}

void CardCodes::Load() {
	official.clear();
	temporary.clear();
	foreign.clear();
	enabled = true;
	auto table = Ask("table");
	enabled = !table.empty();
	std::vector<int> here;
	for(size_t i = 0; i + 1 < table.size(); i += 2) {
		official[table[i]] = table[i + 1];
		if(Here(table[i])) {
			here.push_back(table[i]);
			temporary[table[i + 1]].push_back(table[i]);
		}
		if(Here(table[i + 1]))
			here.push_back(table[i + 1]);
	}
	for(auto& entry : temporary)
		std::sort(entry.second.begin(), entry.second.end());
	for(size_t i = 0; i < table.size(); ++i) {
		if(Known(table[i]) != (uint32_t)table[i])
			foreign.insert(table[i]);
	}
	Ask("here", here);
}
void CardCodes::FromServer(unsigned char* message, size_t len) {
	if(foreign.empty() || len < 5)
		return;
	auto value = [message](size_t at) {
		uint32_t v;
		std::memcpy(&v, message + at, sizeof(v));
		return v;
	};
	// 选择卡片的提示可能是卡号本身，也可能是某张卡的文本（卡号 * 16 + 第几条）：有那张卡就是文本
	if(message[0] == MSG_HINT && message[1] == HINT_SELECTMSG && len >= 7 && Here(value(3) >> 4))
		return;
	// 几乎所有消息里都没有：先粗略找一遍，不必每条都询问 Java
	bool found = false;
	for(size_t at = 1; at + 4 <= len && !found; ++at)
		found = foreign.count(value(at) & 0x7fffffff) || foreign.count(value(at) >> 4);
	if(!found)
		return;
	auto known = Ask("fromServer", std::vector<int>(message, message + len));
	if(known.size() == len)
		std::copy(known.begin(), known.end(), message);
}
uint32_t CardCodes::Known(uint32_t code) {
	if(Here(code))
		return code;
	auto other = Other(code);
	return other ? other : code;
}
uint32_t CardCodes::Other(uint32_t code) {
	auto o = OfficialOf(code);
	if(o != code && Here(o))
		return o;
	for(auto t : TemporaryHere(o)) {
		if(t != code)
			return t;
	}
	return 0;
}
uint32_t CardCodes::OfficialHere(uint32_t code) {
	auto o = OfficialOf(code);
	return Here(o) ? o : code;
}
std::vector<int> CardCodes::FromClient(uint32_t deck[], size_t count) {
	std::vector<int> sent(deck, deck + count);
	auto in_duel = Ask("inDuel", sent);
	if(in_duel.size() != count)
		return {};
	std::copy(in_duel.begin(), in_duel.end(), deck);
	return Ask("sentAs", sent);
}
void CardCodes::DeclaredByClient(unsigned char* response) {
	int32_t code;
	std::memcpy(&code, response, sizeof(code));
	code = AskOne("inDuel", { code }, code);
	std::memcpy(response, &code, sizeof(code));
}
std::vector<unsigned char> CardCodes::ToClient(const std::vector<int>& card_codes, unsigned char proto, const unsigned char* payload, size_t len) {
	// 多数客户端没有要翻译的；宣言的询问对所有客户端都要列上另一个卡号
	bool asks_card = proto == STOC_GAME_MSG && len > 0 && payload[0] == MSG_ANNOUNCE_CARD;
	if(!enabled || !(asks_card || (!card_codes.empty() && (proto == STOC_GAME_MSG || proto == STOC_ERROR_MSG))))
		return {};
	std::vector<int> values{ proto, (int)card_codes.size() };
	values.insert(values.end(), card_codes.begin(), card_codes.end());
	values.insert(values.end(), payload, payload + len);
	auto result = Ask("toClient", values);
	return std::vector<unsigned char>(result.begin(), result.end());
}
const std::vector<uint32_t>& CardCodes::TemporaryHere(uint32_t code) {
	static const std::vector<uint32_t> none;
	auto it = temporary.find(code);
	return it == temporary.end() ? none : it->second;
}
std::vector<int> CardCodes::Deck(const std::string& server, const std::vector<int>& deck) {
	auto result = Ask("deck", deck, server.c_str());
	return result.size() == deck.size() ? result : deck;
}
std::vector<int> CardCodes::DeckRefused(uint32_t code) {
	return Ask("deckRefused", { (int)code });
}
void CardCodes::NotReady() {
	Ask("notReady");
}
void CardCodes::NewDuel() {
	declaring = false;
	Ask("newDuel");
}
int CardCodes::Declare(int code) {
	declaring = true;
	return AskOne("declare", { code }, code);
}
int CardCodes::DeclareRefused(bool timed) {
	return declaring ? AskOne("declareRefused", { timed }, 0) : 0;
}
int CardCodes::DeclareAsked(const unsigned char* question, size_t len, bool timed) {
	std::vector<int> values{ timed };
	values.insert(values.end(), question, question + len);
	return AskOne("declareAsked", values, 0);
}
void CardCodes::Chat(const wchar_t* message) {
	if(!declaring)
		return;
	std::vector<int> values;
	for(; *message; ++message)
		values.push_back(*message);
	Ask("chat", values);
}
void CardCodes::Answering() {
	if(declaring)
		Ask("answering");
}
int CardCodes::TimerConfirmed() {
	return declaring ? AskOne("timerConfirmed", {}, 0) : 0;
}
void CardCodes::WentOn() {
	if(declaring) {
		declaring = false;
		Ask("wentOn");
	}
}

}
