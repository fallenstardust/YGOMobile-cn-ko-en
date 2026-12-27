/*
 * ygo_engine_jni.cpp
 *
 * 薄 JNI 决斗引擎封装：仅暴露 ocgcore（ocgapi.h）的干净 C 接口子集给 Java，
 * 不链接 irrlicht / freetype / openal / openssl / libevent 等渲染或网络库。
 * 自带：
 *   - 卡片数据读取（sqlite3 直读，逻辑对齐 data_manager.cpp::ReadDB；装载次序按优先级
 *     从低到高、后加载覆盖：Java 传入的主库等“主资源 cdb” → <root>/expansions 卡包
 *     zip/ypk 内 *.cdb（按包名字典序升序，靠后的包覆盖靠前的包；根目录旧包不再识别）→
 *     <root>/expansions 散 cdb（最高），净效果对齐 game.cpp 先 LoadDB(mDbList) 后 LoadExpansions()）
 *   - Lua 脚本读取（统一优先级高→低：ES expansions 散文件 ＞ EZ 卡包档案 ＞ RS 资源目录
 *     散文件 ＞ A assets 主资源 ＞ RZ 资源目录 zip）：卡片脚本先查
 *     <root>/expansions/script/，再按包名字典序**降序**就地查各卡包 zip/ypk 里 script
 *     目录下的 lua（靠后的包优先），再查 <root>/script/ 主散目录，再查 APK
 *     assets/data/scripts.zip（经 JNI 传入的 AssetManager 直读），最后回落本地
 *     <root>/scripts.zip；非卡片脚本（single/ 等）按 expansions 散文件 ＞ 资源目录散文件
 *     ＞ assets 顺序。所有档案都只扫中央目录建索引 + pread/AAsset/inflate 就地取，
 *     不需要任何落地解压。
 * 决斗消息循环由 Java 侧（ServerDuel）驱动，本层只做无状态转发。
 */
#include <jni.h>
#include <cstdio>
#include <cstring>
#include <cstdint>
#include <algorithm>
#include <cctype>
#include <dirent.h>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>
#include <android/log.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <signal.h>
#include <unwind.h>
#include <time.h>
#include <errno.h>
#include <sys/syscall.h>

#include "ocgapi.h"
#include "card_data.h"
#include "common.h"
#include "sqlite3.h"

#define ENGINE_TAG "YgoEngineJNI"

namespace {

// 卡片数据表：code -> card_data（对齐 data_manager 的 _datas，仅保留引擎所需字段）
std::unordered_map<uint32_t, card_data> g_cardData;
// 资源根目录（含 script/、single/、expansions/），不带结尾斜杠
std::string g_rootPath;
// 脚本读取缓冲（脚本一般 < 数百 KB）
unsigned char g_scriptBuffer[0x100000]{};

constexpr int CARD_ARTWORK_VERSIONS_OFFSET = 20;
constexpr uint32_t RULE_CODE_SPECIAL_ID = 5405695u;
// ZIP 各结构体签名（小端），只用于 scripts.zip 直读索引
constexpr uint32_t EOCD_SIG = 0x06054b50u;         // 末尾目录结束记录
constexpr uint32_t EOCD64_SIG = 0x06064b50u;       // zip64 目录结束记录
constexpr uint32_t EOCD64_LOC_SIG = 0x07064b50u;   // zip64 目录结束定位记录
constexpr uint32_t CD_SIG = 0x02014b50u;           // 中央目录条目
constexpr uint32_t LF_SIG = 0x04034b50u;           // 本地文件头
constexpr uint16_t ZIP_STORED = 0;
constexpr uint16_t ZIP_DEFLATED = 8;
// APK assets 内的主脚本档案（scripts.zip 主源）：由 JNI 传入的 AssetManager 直读；
// asset 不可用时回落本地 g_scriptsZipPath（<root>/scripts.zip）
constexpr const char* SCRIPTS_ZIP_ASSET = "data/scripts.zip";
AAssetManager* g_assetManager = nullptr;
// 当前资料语言残局目录在 assets 内的前缀（不带 asset: 前缀，中文 data/single、
// 其他 en/data/single）：engineScriptReader 处理 ./single/* 时优先拼该前缀走 AAsset
std::string g_singleAssetPrefix;

inline uint16_t rd16(const unsigned char* p) {
    return static_cast<uint16_t>(p[0] | (p[1] << 8));
}

inline uint32_t rd32(const unsigned char* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8)
           | (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

inline uint64_t rd64(const unsigned char* p) {
    return static_cast<uint64_t>(rd32(p)) | (static_cast<uint64_t>(rd32(p + 4)) << 32);
}

const char SELECT_STMT[] =
    "SELECT datas.id, datas.alias, datas.setcode, datas.type, datas.atk, datas.def,"
    " datas.level, datas.race, datas.attribute FROM datas";

inline bool is_alternative(uint32_t code, uint32_t alias) {
    return alias && (alias < code + CARD_ARTWORK_VERSIONS_OFFSET)
           && (code < alias + CARD_ARTWORK_VERSIONS_OFFSET);
}

// 把一个已打开的 sqlite 句子里的 datas 表读进 g_cardData（对齐 ReadDB 的主循环）；
// 后加载者覆盖先前同 code 项，调用方按优先级从低到高排列（主库在前、卡包与散 cdb
// 在后，扩展覆盖主库——对齐 game.cpp 先 LoadDB(mDbList) 后 LoadExpansions() 的净效果）
bool readDbRows(sqlite3* db) {
    sqlite3_stmt* stmt = nullptr;
    if (sqlite3_prepare_v2(db, SELECT_STMT, -1, &stmt, nullptr) != SQLITE_OK) {
        sqlite3_finalize(stmt);
        return false;
    }
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        uint32_t code = static_cast<uint32_t>(sqlite3_column_int64(stmt, 0));
        card_data cd;
        cd.code = code;
        cd.alias = static_cast<uint32_t>(sqlite3_column_int(stmt, 1));
        uint64_t setcode = static_cast<uint64_t>(sqlite3_column_int64(stmt, 2));
        write_setcode(cd.setcode, setcode);
        cd.type = static_cast<uint32_t>(sqlite3_column_int64(stmt, 3));
        cd.attack = sqlite3_column_int(stmt, 4);
        cd.defense = sqlite3_column_int(stmt, 5);
        if (cd.type & TYPE_LINK) {
            cd.link_marker = static_cast<uint32_t>(cd.defense);
            cd.defense = 0;
        }
        uint32_t level = static_cast<uint32_t>(sqlite3_column_int64(stmt, 6));
        cd.level = level & 0xff;
        cd.lscale = (level >> 24) & 0xff;
        cd.rscale = (level >> 16) & 0xff;
        cd.race = static_cast<uint32_t>(sqlite3_column_int64(stmt, 7));
        cd.attribute = static_cast<uint32_t>(sqlite3_column_int64(stmt, 8));
        // rule_code（对齐 ReadDB）
        if (cd.code == RULE_CODE_SPECIAL_ID) {
            cd.rule_code = cd.alias;
            cd.alias = 0;
        } else if (cd.alias && !(cd.type & TYPE_TOKEN) && !is_alternative(cd.code, cd.alias)) {
            cd.rule_code = cd.alias;
            cd.alias = 0;
        }
        g_cardData[code] = cd;
    }
    sqlite3_finalize(stmt);
    return true;
}

// 从一个实体 cdb 文件读入 g_cardData
bool loadCdb(const char* file) {
    sqlite3* db = nullptr;
    if (sqlite3_open_v2(file, &db, SQLITE_OPEN_READONLY, nullptr) != SQLITE_OK) {
        if (db) sqlite3_close(db);
        return false;
    }
    const bool ok = readDbRows(db);
    sqlite3_close(db);
    return ok;
}

/**
 * 从 APK assets 直读主 cards.cdb（用户确认：主库不再落地 files/ygocore，native 两侧同口径）：
 * asset 内 SQLite 不能直接当作文件开，先把 asset 全量读到 sqlite3_malloc64 的缓冲区，再走
 * sqlite3_deserialize(FREEONCLOSE | READONLY) 内存库，与 data_manager.cpp::LoadDB 完全同构。
 * asset 里 SQLite 一般已被 aapt 存为 stored（未压缩）且 AAsset 支持一次性读取；
 * AASSET_MODE_BUFFER 下可直接拿到只读指针，避免一次拷贝
 */
bool loadCdbFromAsset(const char* assetPath) {
    if (g_assetManager == nullptr || assetPath == nullptr || assetPath[0] == '\0')
        return false;
    AAsset* asset = AAssetManager_open(g_assetManager, assetPath, AASSET_MODE_BUFFER);
    if (asset == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, ENGINE_TAG,
                "open asset cdb failed: %s", assetPath);
        return false;
    }
    const off_t sz = AAsset_getLength(asset);
    if (sz <= 0) {
        AAsset_close(asset);
        return false;
    }
    sqlite3* db = nullptr;
    if (sqlite3_open(":memory:", &db) != SQLITE_OK) {
        if (db) sqlite3_close(db);
        AAsset_close(asset);
        return false;
    }
    // sqlite3_deserialize 会接管 buffer（FREEONCLOSE），这里直接从 asset 拷一份可写内存
    unsigned char* buffer = static_cast<unsigned char*>(
            sqlite3_malloc64(static_cast<sqlite3_int64>(sz)));
    if (buffer == nullptr) {
        sqlite3_close(db);
        AAsset_close(asset);
        return false;
    }
    const int got = AAsset_read(asset, buffer, static_cast<size_t>(sz));
    AAsset_close(asset);
    if (got != static_cast<int>(sz)) {
        sqlite3_free(buffer);
        sqlite3_close(db);
        return false;
    }
    // 与 data_manager.cpp 一致：WAL 头回写为 rollback-journal，避免只读内存库报 WAL
    if (sz >= 20 && buffer[18] == 0x02) {
        buffer[18] = 0x01;
        buffer[19] = 0x01;
    }
    const int rc = sqlite3_deserialize(
            db, nullptr, buffer,
            static_cast<sqlite3_int64>(sz), static_cast<sqlite3_int64>(sz),
            SQLITE_DESERIALIZE_FREEONCLOSE | SQLITE_DESERIALIZE_READONLY);
    if (rc != SQLITE_OK) {
        sqlite3_close(db);
        return false;
    }
    const bool ok = readDbRows(db);
    sqlite3_close(db);
    return ok;
}

// 统一入口：带 "asset:" 前缀的 cdb 走 AAssetManager + sqlite3_deserialize，其余走实体文件
bool loadCdbAny(const char* path) {
    if (path == nullptr || path[0] == '\0')
        return false;
    if (std::strncmp(path, "asset:", 6) == 0)
        return loadCdbFromAsset(path + 6);
    return loadCdb(path);
}

// 第二轮：为仍带 alias 的卡继承原始卡的 rule_code（对齐 ReadDB 收尾循环）
void resolveRuleCodes() {
    for (auto& entry : g_cardData) {
        card_data& cd = entry.second;
        if (cd.rule_code || !cd.alias || (cd.type & TYPE_TOKEN))
            continue;
        auto it = g_cardData.find(cd.alias);
        if (it == g_cardData.end())
            continue;
        cd.rule_code = it->second.rule_code;
    }
}

// —— ocgcore 回调：卡片读取 ——
uint32_t engineCardReader(uint32_t code, card_data* data) {
    auto it = g_cardData.find(code);
    if (it == g_cardData.end()) {
        data->clear();
        return 0;
    }
    std::memcpy(data, &it->second, sizeof(card_data));
    return 1;
}

// ZIP 条目的定位信息（数据偏移、压缩/原始长度、方法）
struct ZipEntryRef {
    uint64_t dataOffset = 0;
    uint32_t compSize = 0;
    uint32_t rawSize = 0;
    uint16_t method = 0;
};

// 连续 pread 满 n 字节；截断或出错返回 false
bool preadAll(int fd, void* buf, size_t n, off_t off) {
    unsigned char* p = static_cast<unsigned char*>(buf);
    while (n > 0) {
        const ssize_t got = ::pread(fd, p, n, off);
        if (got <= 0)
            return false;
        p += got;
        off += got;
        n -= static_cast<size_t>(got);
    }
    return true;
}

// 条目名归一：反斜杠转正斜杠、去掉开头的 "./"（打包工具两种布局都见过）
std::string normalizeEntryName(std::string name) {
    for (char& c : name) {
        if (c == '\\')
            c = '/';
    }
    while (name.compare(0, 2, "./") == 0)
        name.erase(0, 2);
    return name;
}

// 大小写不敏感后缀比较（卡包与卡密扩展名在设备上大小写不一）
bool endsWithI(const std::string& s, const char* suffix) {
    const size_t n = std::strlen(suffix);
    if (s.size() < n)
        return false;
    for (size_t i = 0; i < n; ++i) {
        if (std::tolower(static_cast<unsigned char>(s[s.size() - n + i]))
                != std::tolower(static_cast<unsigned char>(suffix[i])))
            return false;
    }
    return true;
}

std::string lowerCopy(const std::string& s) {
    std::string out(s);
    for (char& c : out)
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return out;
}

// 档案内路径里是否存在名为 script 的目录段（兼容 script/、Script/、./script/、任意前缀 script/）
bool hasScriptDir(const std::string& path) {
    const std::string lower = lowerCopy(path);
    size_t p = 0;
    while ((p = lower.find("script/", p)) != std::string::npos) {
        if (p == 0 || lower[p - 1] == '/')
            return true;
        p += 7;
    }
    return false;
}

/**
 * ZIP 档案直读（主脚本档案 scripts.zip 与各卡包 zip/ypk 共用；ypk 只是换了扩展名的 zip）：
 * 扫一遍中央目录建索引，之后 *.lua 与 *.cdb 都用 pread 就地取（stored 直接拷贝，
 * deflate 走 zlib raw inflate），全程不落盘解压。索引只收决斗用得上的两类条目：
 * .lua（按“档案内全路径 / script 下裸名 / 顶层裸名”三种键）与 .cdb（按中央目录序列表）。
 * 档案是唯一事实源：开局、撒回重建、旧格式回放与 MSG_RETRY 重派都经同一个 reader  入口，
 * 脚本与卡数据不可能分叉。
 */
class ZipArchive {
public:
    ZipArchive() = default;
    ~ZipArchive() { reset(); }
    ZipArchive(const ZipArchive&) = delete;
    ZipArchive& operator=(const ZipArchive&) = delete;

    /**
     * 按 size+mtime 自查后保证索引就绪：档案换了（升级覆盖、首装时拷贝晚于引擎 init）就
     * 重建；档案还不存在则清空索引，让读取回落到实体目录。不缓存“失败”，代价只是一次
     * stat（微秒级）。已用 asset 直读主档案时不再切回本地副本。
     */
    void ensureOpen(const std::string& path) {
        if (m_asset != nullptr)
            return;
        struct stat st{};
        if (path.empty() || ::stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) {
            reset();
            return;
        }
        if (m_fd >= 0 && m_path == path && m_size == st.st_size && m_mtime == st.st_mtime)
            return;
        reset();
        const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0)
            return;
        m_fd = fd;
        if (buildIndex(st.st_size)) {
            m_path = path;
            m_size = st.st_size;
            m_mtime = st.st_mtime;
            __android_log_print(ANDROID_LOG_INFO, ENGINE_TAG, "档案索引 lua %zu 条、cdb %zu 条：%s",
                                m_index.size(), m_cdbs.size(), path.c_str());
            return;
        }
        reset();
    }

    /**
     * 打开 APK assets 内的 ZIP 档案（主脚本 data/scripts.zip）并建索引：经 JNI 传入的
     * AssetManager 用 AAssetManager_open(AASSET_MODE_RANDOM) 直读（APK 中 zip 为
     * noCompress stored 资产，AAsset_seek 支持随机读，与本地 fd 的 pread 等价）。
     * 成功后不再读本地副本；失败则保持未打开，由调用方回落本地 <root>/scripts.zip。
     */
    void ensureOpenAsset(const char* assetPath) {
        if (m_asset != nullptr || m_assetTried)
            return;     // 已打开复用；进程内 APK asset 不可变，失败也只试一次
        m_assetTried = true;
        if (g_assetManager == nullptr || assetPath == nullptr || assetPath[0] == '\0')
            return;
        AAsset* asset = AAssetManager_open(g_assetManager, assetPath, AASSET_MODE_RANDOM);
        if (asset == nullptr)
            return;
        const off_t size = AAsset_getLength(asset);
        if (size <= 0) {
            AAsset_close(asset);
            return;
        }
        reset();        // 若之前开过本地副本，先释放（asset 为主源）
        m_asset = asset;
        m_path = assetPath;
        m_size = size;
        m_mtime = 0;
        if (buildIndex(size)) {
            __android_log_print(ANDROID_LOG_INFO, ENGINE_TAG,
                                "asset 档案索引 lua %zu 条、cdb %zu 条：%s",
                                m_index.size(), m_cdbs.size(), assetPath);
            return;
        }
        reset();
    }

    bool isOpen() const { return m_fd >= 0 || m_asset != nullptr; }

    const std::vector<std::pair<std::string, ZipEntryRef>>& cdbs() const { return m_cdbs; }

    /**
     * 查卡片脚本 cXXX.lua：先按档案内全路径键 "script/cXXX.lua"（对齐 irrlicht 以
     * ignorePaths=false 挂载时的逐字匹配），再按裸名键（顶层散 lua 与老式无目录段打包）。
     */
    const ZipEntryRef* findScript(const std::string& bareName) const {
        auto it = m_index.find("script/" + bareName);
        if (it != m_index.end())
            return &it->second;
        it = m_index.find(bareName);
        return it == m_index.end() ? nullptr : &it->second;
    }

    /** 就地解出条目到 out（容量 cap），返回字节数；失败返回 -1（调用方回落实体目录） */
    int read(const ZipEntryRef& ref, unsigned char* out, size_t cap) const {
        if (!isOpen() || ref.rawSize >= cap)
            return -1;
        if (ref.method == ZIP_STORED) {
            // stored：档案里就是原始字节，一次 pread/AAsset 读搞定，连 inflate 都没有
            return readAt(out, ref.compSize, ref.dataOffset)
                    ? static_cast<int>(ref.compSize) : -1;
        }
        if (ref.method != ZIP_DEFLATED)
            return -1;
        std::vector<unsigned char> comp(ref.compSize);
        if (!readAt(comp.data(), comp.size(), ref.dataOffset))
            return -1;
        z_stream zs{};
        if (inflateInit2(&zs, -MAX_WBITS) != Z_OK)    // raw deflate（zip 条目无 zlib 头）
            return -1;
        zs.next_in = comp.data();
        zs.avail_in = static_cast<uInt>(comp.size());
        zs.next_out = out;
        zs.avail_out = static_cast<uInt>(cap);
        const int ret = inflate(&zs, Z_FINISH);
        const int got = static_cast<int>(zs.total_out);
        inflateEnd(&zs);
        return ret == Z_STREAM_END ? got : -1;
    }

private:
    /** 从档案绝对偏移 off 读满 n 字节：文件 fd 走 pread，asset 走 seek+分块 read */
    bool readAt(void* buf, size_t n, uint64_t off) const {
        unsigned char* p = static_cast<unsigned char*>(buf);
        if (m_asset != nullptr) {
            if (off > static_cast<uint64_t>(m_size))
                return false;
            if (AAsset_seek(m_asset, static_cast<off_t>(off), SEEK_SET) < 0)
                return false;
            while (n > 0) {
                const size_t chunk = n > 0x10000u ? 0x10000u : n;
                const int got = AAsset_read(m_asset, p, chunk);
                if (got <= 0)
                    return false;
                p += got;
                n -= static_cast<size_t>(got);
            }
            return true;
        }
        return m_fd >= 0 && preadAll(m_fd, p, n, static_cast<off_t>(off));
    }

    void reset() {
        if (m_fd >= 0)
            ::close(m_fd);
        m_fd = -1;
        if (m_asset != nullptr)
            AAsset_close(m_asset);
        m_asset = nullptr;
        m_path.clear();
        m_size = 0;
        m_mtime = 0;
        m_index.clear();
        m_cdbs.clear();
    }

    /**
     * 解析 EOCD（含 zip64 入口）与中央目录，只把 .lua 进 m_index、.cdb 进 m_cdbs。
     * 条目名布局全兼容：裸文件名、script/ 前缀、./script/ 前缀；pics/ 与 pack/ 等其
     * 它条目不进决斗索引（卡图由 Java 侧查包，卡组列表另有入口）。
     */
    bool buildIndex(off_t size) {
        const size_t tailLen = size < 0x11000 ? static_cast<size_t>(size) : 0x11000u;
        std::vector<unsigned char> tail(tailLen);
        if (!readAt(tail.data(), tailLen, static_cast<uint64_t>(size - static_cast<off_t>(tailLen))))
            return false;
        const unsigned char* eocd = nullptr;
        for (size_t i = tail.size(); i >= 22; --i) {
            const unsigned char* p = tail.data() + (i - 22);
            if (rd32(p) == EOCD_SIG) {
                eocd = p;
                break;
            }
        }
        if (eocd == nullptr)
            return false;
        uint64_t entries = rd16(eocd + 10);
        uint64_t cdSize = rd32(eocd + 12);
        uint64_t cdOffset = rd32(eocd + 16);
        if (entries == 0xFFFF || cdSize == 0xFFFFFFFFu || cdOffset == 0xFFFFFFFFu) {
            // zip64：EOCD 前 20 字节的 locator 指到 zip64 EOCD 记录
            if (cdOffset < 20)
                return false;
            unsigned char loc[20];
            if (!readAt(loc, sizeof loc, cdOffset - 20))
                return false;
            if (rd32(loc) != EOCD64_LOC_SIG)
                return false;
            const uint64_t z64Off = rd64(loc + 8);
            unsigned char z64[56];
            if (!readAt(z64, sizeof z64, z64Off))
                return false;
            if (rd32(z64) != EOCD64_SIG)
                return false;
            entries = rd64(z64 + 32);
            cdSize = rd64(z64 + 40);
            cdOffset = rd64(z64 + 48);
        }
        if (entries == 0 || cdSize == 0
                || cdOffset + cdSize > static_cast<uint64_t>(size))
            return false;
        std::vector<unsigned char> cd(static_cast<size_t>(cdSize));
        if (!readAt(cd.data(), cd.size(), cdOffset))
            return false;
        size_t pos = 0;
        for (uint64_t i = 0; i < entries; ++i) {
            //中央目录里碰到意外结构时“用已解出的部分”而不是整体作废：打包工具
            //写错条目数、或夹了不支持的扩展都不应该让整本档案失效
            if (pos + 46 > cd.size() || rd32(cd.data() + pos) != CD_SIG)
                break;
            const unsigned char* h = cd.data() + pos;
            const uint16_t method = rd16(h + 10);
            const uint32_t compSize = rd32(h + 20);
            const uint32_t rawSize = rd32(h + 24);
            const uint16_t nameLen = rd16(h + 28);
            const uint16_t extraLen = rd16(h + 30);
            const uint16_t commentLen = rd16(h + 32);
            const uint32_t localOff = rd32(h + 42);
            if (pos + 46u + nameLen > cd.size())
                break;
            std::string name(reinterpret_cast<const char*>(h + 46), nameLen);
            pos += 46u + nameLen + extraLen + commentLen;
            name = normalizeEntryName(name);
            if (name.empty() || name.back() == '/')
                continue;     // 目录条目
            const size_t slash = name.rfind('/');
            const std::string bare = slash == std::string::npos
                    ? name : name.substr(slash + 1);
            if (bare.empty() || bare == ".gitignore" || bare == ".gitattributes"
                    || bare == "desktop.ini" || bare == "Thumbs.db")
                continue;
            const bool luaEntry = endsWithI(bare, ".lua");
            const bool cdbEntry = endsWithI(bare, ".cdb");
            if (!luaEntry && !cdbEntry)
                continue;     // 卡图/卡组/conf 等不进决斗索引
            if (method != ZIP_STORED && method != ZIP_DEFLATED)
                continue;     // 不支持的方法：交给实体目录兜底
            unsigned char lh[30];
            if (!readAt(lh, sizeof lh, localOff)
                    || rd32(lh) != LF_SIG)
                continue;
            // 数据起点按本地头的 name/extra 长度算（流式打包时两者可与中央目录不同）
            const uint64_t dataOff = static_cast<uint64_t>(localOff) + 30
                    + rd16(lh + 26) + rd16(lh + 28);
            if (dataOff + compSize > static_cast<uint64_t>(size))
                continue;
            ZipEntryRef ref;
            ref.dataOffset = dataOff;
            ref.compSize = compSize;
            ref.rawSize = rawSize;
            ref.method = method;
            if (cdbEntry) {
                // cdb 按中央目录序列表保留（一个包可能多个 cdb 目录/文件），由调用方按序加载
                m_cdbs.emplace_back(name, ref);
                continue;
            }
            m_index[name] = ref;                        // 档案内全路径键
            const bool underScript = hasScriptDir(name);
            if (slash == std::string::npos || underScript)
                m_index.emplace(bare, ref);             // 裸名键：已有则不覆盖
            if (underScript)
                m_index["script/" + bare] = ref;
        }
        return !m_index.empty() || !m_cdbs.empty();
    }

    int m_fd = -1;
    AAsset* m_asset = nullptr;
    /** asset 主档案是否已尝试打开（同进程只试一次，失败后不再反复 AAssetManager_open） */
    bool m_assetTried = false;
    std::string m_path;
    off_t m_size = 0;
    time_t m_mtime = 0;
    std::unordered_map<std::string, ZipEntryRef> m_index;
    std::vector<std::pair<std::string, ZipEntryRef>> m_cdbs;
};

ZipArchive g_scriptsZip;
// 本地 <root>/scripts.zip（最低优先级 RZ）：仅当 assets 主脚本档案不可用或未收录该脚本时兜底
ZipArchive g_scriptsZipLocal;
std::string g_scriptsZipPath;
// g_scriptBuffer 与档案索引是共享资源：多个决斗/回放线程同时读脚本时整体串行
std::mutex g_scriptMutex;

/**
 * 卡包档案登记表（仅 expansions/ 下的 zip/ypk；根目录旧包不再识别，与 Java/gframe/WindBot
 * 统一为 expansions/ 单一用户扩展目录）：不再解压物化任何 lua/cdb，全部按中央目录索引就地读。
 * 列表按包名字典序**升序**保存：
 *  - 脚本查询反向遍历（靠后的包优先，对齐 irrlicht “倒序挂载、先挂载者优先”）；
 *  - cdb 顺序加载（后加载覆盖同名卡，净效果同样是靠后的包优先）。
 */
struct PackArchive {
    std::string path;
    std::unique_ptr<ZipArchive> zip;
};
std::vector<PackArchive> g_packs;
bool g_packsScanned = false;
time_t g_packsStamp = 0;
// 用户“读取扩展卡包”开关：false 时完全不扫卡包、不读包内 cdb 与 expansions 散 cdb
bool g_readExpansions = true;

time_t dirStamp(const std::string& dir) {
    struct stat st{};
    return ::stat(dir.c_str(), &st) == 0 ? st.st_mtime : 0;
}

// 收集目录下的卡包档案：只认 zip/ypk，并排除主资源档案 pics.zip / scripts.zip（另有专档入口）
void collectPacksIn(const std::string& dir, std::vector<std::string>& out) {
    DIR* d = ::opendir(dir.c_str());
    if (d == nullptr)
        return;
    struct dirent* de;
    while ((de = ::readdir(d)) != nullptr) {
        const std::string name = de->d_name;
        if (name[0] == '.' || name.size() < 5)
            continue;                       // 隐藏/临时档案
        if (!endsWithI(name, ".zip") && !endsWithI(name, ".ypk"))
            continue;
        const std::string lower = lowerCopy(name);
        if (lower == "pics.zip" || lower == "scripts.zip")
            continue;                       // 主资源档案走自己的通道，不能当卡包抢主线脚本
        const std::string full = dir + "/" + name;
        struct stat st{};
        if (::stat(full.c_str(), &st) == 0 && S_ISREG(st.st_mode))
            out.push_back(full);
    }
    ::closedir(d);
}

/**
 * 重扫卡包清单（仅 expansions/）。force=false 用于脚本读取路径：只看目录 mtime（一次 stat），
 * 档案被新增/删除才重扫；单个包被就地覆写则由 ZipArchive::ensureOpen 的 size+mtime
 * 自查兜住。force=true 用于 init/reloadCards：包集与包内容都可能刚变，重建列表。
 */
void ensurePacksScanned(bool force) {
    if (!g_readExpansions) {
        g_packs.clear();
        g_packsScanned = true;
        g_packsStamp = 0;
        return;
    }
    const std::string expansionsDir = g_rootPath + "/expansions";
    const time_t stamp = dirStamp(expansionsDir);
    if (!force && g_packsScanned && stamp == g_packsStamp)
        return;
    g_packsScanned = true;
    g_packsStamp = stamp;
    std::vector<std::string> paths;
    collectPacksIn(expansionsDir, paths);
    std::sort(paths.begin(), paths.end(), [](const std::string& a, const std::string& b) {
        const std::string na = lowerCopy(a.substr(a.rfind('/') + 1));
        const std::string nb = lowerCopy(b.substr(b.rfind('/') + 1));
        return na != nb ? na < nb : lowerCopy(a) < lowerCopy(b);
    });
    g_packs.clear();
    for (const auto& p : paths) {
        PackArchive pack;
        pack.path = p;
        g_packs.push_back(std::move(pack));
    }
}

// 懒开档案并按 size+mtime 保证索引就绪；不可用（被删/损坏）返回 nullptr
ZipArchive* packZip(PackArchive& pack) {
    if (pack.zip == nullptr)
        pack.zip = std::make_unique<ZipArchive>();
    pack.zip->ensureOpen(pack.path);
    return pack.zip->isOpen() ? pack.zip.get() : nullptr;
}

// 卡包档案里查卡片脚本：包名字典序降序遍历，靠后的包优先
const ZipEntryRef* findPackScript(const std::string& bareName, ZipArchive** owner) {
    for (size_t i = g_packs.size(); i-- > 0; ) {
        ZipArchive* zip = packZip(g_packs[i]);
        if (zip == nullptr)
            continue;
        const ZipEntryRef* ref = zip->findScript(bareName);
        if (ref != nullptr) {
            *owner = zip;
            return ref;
        }
    }
    return nullptr;
}

/**
 * 从档案条目就地读 cdb：整段解进 sqlite 堆缓冲后 sqlite3_deserialize 成只读内存库，
 * 逐步对齐 data_manager.cpp::LoadDB（含强制 rollback-journal 的头 18/19 字节改写），
 * 因此不需要把包里的 cdb 解压落地成实体文件。缓冲由 sqlite3_free 分配：成功时交
 * FREEONCLOSE 释放，失败时自行释放（deserialize 失败路径除外）。
 */
bool loadCdbFromEntry(const ZipArchive& zip, const ZipEntryRef& ref) {
    if (ref.rawSize == 0 || ref.rawSize > 0x20000000u)    // 上限 512MB：异常条目直接跳过
        return false;
    unsigned char* buf = static_cast<unsigned char*>(sqlite3_malloc64(ref.rawSize + 1));
    if (buf == nullptr)
        return false;
    const int n = zip.read(ref, buf, static_cast<size_t>(ref.rawSize) + 1);
    if (n <= 0) {
        sqlite3_free(buf);
        return false;
    }
    if (n >= 20 && buf[18] == 0x02) {   // WAL 强制改成 rollback-journal（对齐 LoadDB）
        buf[18] = 0x01;
        buf[19] = 0x01;
    }
    sqlite3* db = nullptr;
    if (sqlite3_open(":memory:", &db) != SQLITE_OK) {
        sqlite3_free(buf);
        if (db) sqlite3_close(db);
        return false;
    }
    if (sqlite3_deserialize(db, nullptr, buf, n, n,
            SQLITE_DESERIALIZE_FREEONCLOSE | SQLITE_DESERIALIZE_READONLY) != SQLITE_OK) {
        sqlite3_close(db);   // FREEONCLOSE 已接管该缓冲，不能再自行 free
        return false;
    }
    const bool ok = readDbRows(db);
    sqlite3_close(db);
    return ok;
}

// 卡包档案内 cdb：按包名字典序升序加载（靠后的包后加载、覆盖同名卡）
size_t loadPackCdbs() {
    ensurePacksScanned(true);
    size_t loaded = 0;
    for (auto& pack : g_packs) {
        ZipArchive* zip = packZip(pack);
        if (zip == nullptr)
            continue;
        for (const auto& cdb : zip->cdbs())
            if (loadCdbFromEntry(*zip, cdb.second))
                ++loaded;
    }
    return loaded;
}

// <root>/expansions/*.cdb 散文件：调试/覆写用的最高优先级档，按名升序后加载者覆盖
size_t loadLooseExpansionCdbs() {
    if (!g_readExpansions)
        return 0;
    const std::string dir = g_rootPath + "/expansions";
    std::vector<std::string> files;
    DIR* d = ::opendir(dir.c_str());
    if (d == nullptr)
        return 0;
    struct dirent* de;
    while ((de = ::readdir(d)) != nullptr) {
        const std::string name = de->d_name;
        if (name[0] == '.' || !endsWithI(name, ".cdb"))
            continue;
        const std::string full = dir + "/" + name;
        struct stat st{};
        if (::stat(full.c_str(), &st) == 0 && S_ISREG(st.st_mode))
            files.push_back(full);
    }
    ::closedir(d);
    std::sort(files.begin(), files.end(), [](const std::string& a, const std::string& b) {
        return lowerCopy(a) < lowerCopy(b);
    });
    size_t loaded = 0;
    for (const auto& f : files)
        if (loadCdb(f.c_str()))
            ++loaded;
    return loaded;
}

// 扩展卡数据装载（低→高：卡包档案 cdb → expansions 散 cdb），均在主库之后调用；
// g_packs 与脚本读取共用，故与 engineScriptReader 同一把锁串行
void loadExpansionCardData() {
    std::lock_guard<std::mutex> guard(g_scriptMutex);
    const size_t packs = g_packs.size();
    const size_t fromPacks = loadPackCdbs();
    const size_t loose = loadLooseExpansionCdbs();
    __android_log_print(ANDROID_LOG_INFO, ENGINE_TAG,
                        "扩展卡数据直读档案（readExpansions=%d）：卡包 %zu 个（包内 cdb %zu 本）、"
                        "expansions 散 cdb %zu 本",
                        g_readExpansions ? 1 : 0, packs, fromPacks, loose);
}

// 读实体文件到共享脚本缓冲；容量不足（异常大的脚本）视为失败
bool readFileInto(const char* path, int* slen) {
    FILE* fp = std::fopen(path, "rb");
    if (fp == nullptr)
        return false;
    const size_t len = std::fread(g_scriptBuffer, 1, sizeof g_scriptBuffer, fp);
    std::fclose(fp);
    if (len >= sizeof g_scriptBuffer)
        return false;
    *slen = static_cast<int>(len);
    return true;
}

/**
 * 从 APK assets 读文件到共享脚本缓冲（残局 lua 等新 UI 直读 asset 时使用），
 * 与 readFileInto 同构：AAssetManager 未注入 / asset 不存在 / 尺寸超过 g_scriptBuffer
 * 都视为失败，返回 false 让调用方回落实体目录
 */
bool readAssetFileInto(const char* assetPath, int* slen) {
    if (g_assetManager == nullptr || assetPath == nullptr || assetPath[0] == '\0')
        return false;
    AAsset* asset = AAssetManager_open(g_assetManager, assetPath, AASSET_MODE_BUFFER);
    if (asset == nullptr)
        return false;
    const off_t sz = AAsset_getLength(asset);
    if (sz <= 0 || static_cast<size_t>(sz) >= sizeof g_scriptBuffer) {
        AAsset_close(asset);
        return false;
    }
    const int got = AAsset_read(asset, g_scriptBuffer, static_cast<size_t>(sz));
    AAsset_close(asset);
    if (got != static_cast<int>(sz))
        return false;
    *slen = got;
    return true;
}

// ===== 各脚本来源层封装（engineScriptReader 按统一优先级顺序调用，改顺序只改调用） =====
// ES：卡片脚本 expansions/script 散文件
bool readCardScriptFromExpansionLoose(const std::string& rel, int* slen) {
    char full[1024];
    std::snprintf(full, sizeof full, "%s/expansions/%s", g_rootPath.c_str(), rel.c_str());
    return readFileInto(full, slen);
}
// EZ：卡包 zip/ypk 档案内 script/*.lua（包名字典序降序，靠后的包优先）
uint8_t* readCardScriptFromPackArchives(const std::string& bare, int* slen) {
    ensurePacksScanned(false);
    ZipArchive* owner = nullptr;
    const ZipEntryRef* ref = findPackScript(bare, &owner);
    if (ref == nullptr)
        return nullptr;
    const int n = owner->read(*ref, g_scriptBuffer, sizeof g_scriptBuffer);
    if (n < 0)
        return nullptr;
    *slen = n;
    return g_scriptBuffer;
}
// RS：卡片脚本主散目录 <root>/script/
bool readCardScriptFromMainLoose(const std::string& rel, int* slen) {
    char full[1024];
    std::snprintf(full, sizeof full, "%s/%s", g_rootPath.c_str(), rel.c_str());
    return readFileInto(full, slen);
}
// A：assets 主脚本档案 data/scripts.zip
uint8_t* readCardScriptFromAssetsZip(const std::string& bare, int* slen) {
    g_scriptsZip.ensureOpenAsset(SCRIPTS_ZIP_ASSET);
    const ZipEntryRef* ref = g_scriptsZip.findScript(bare);
    if (ref == nullptr)
        return nullptr;
    const int n = g_scriptsZip.read(*ref, g_scriptBuffer, sizeof g_scriptBuffer);
    if (n < 0)
        return nullptr;
    *slen = n;
    return g_scriptBuffer;
}
// RZ：本地 <root>/scripts.zip
uint8_t* readCardScriptFromLocalZip(const std::string& bare, int* slen) {
    g_scriptsZipLocal.ensureOpen(g_scriptsZipPath);
    const ZipEntryRef* ref = g_scriptsZipLocal.findScript(bare);
    if (ref == nullptr)
        return nullptr;
    const int n = g_scriptsZipLocal.read(*ref, g_scriptBuffer, sizeof g_scriptBuffer);
    if (n < 0)
        return nullptr;
    *slen = n;
    return g_scriptBuffer;
}
// ES：非卡片脚本 expansions 散文件
bool readNonCardScriptFromExpansionLoose(const std::string& rel, int* slen) {
    char full[1024];
    std::snprintf(full, sizeof full, "%s/expansions/%s", g_rootPath.c_str(), rel.c_str());
    return readFileInto(full, slen);
}
// RS：非卡片脚本主散目录 <root>/<rel>
bool readNonCardScriptFromMainLoose(const std::string& rel, int* slen) {
    char full[1024];
    std::snprintf(full, sizeof full, "%s/%s", g_rootPath.c_str(), rel.c_str());
    return readFileInto(full, slen);
}
// A：残局脚本 assets 当前资料语言目录（g_singleAssetPrefix + xxx.lua）
bool readSingleScriptFromAssets(const std::string& rel, int* slen) {
    if (g_singleAssetPrefix.empty() || g_assetManager == nullptr)
        return false;
    std::string assetPath = g_singleAssetPrefix;
    assetPath += '/';
    assetPath.append(rel, 7, std::string::npos); // 接上 xxx.lua
    return readAssetFileInto(assetPath.c_str(), slen);
}

// 把 "./script/c1.lua" / "./single/x.lua" 解析为可读来源。
// 各来源已封装为独立方法，统一优先级由下方调用顺序决定（高→低）：
// 卡片脚本 ES ＞ EZ ＞ RS ＞ A ＞ RZ；非卡片脚本 ES ＞ RS ＞ A。
uint8_t* engineScriptReader(const char* scriptPath, int* slen) {
    if (!scriptPath || g_rootPath.empty())
        return nullptr;
    const char* relPtr = scriptPath;
    if (relPtr[0] == '.' && relPtr[1] == '/')
        relPtr += 2;
    const std::string rel(relPtr);
    const bool cardScript = rel.compare(0, 7, "script/") == 0;
    const bool singleScript = !cardScript && rel.compare(0, 7, "single/") == 0;
    // g_scriptBuffer 与各档案索引都是共享资源，多个决斗/回放线程同时读时整体串行
    std::lock_guard<std::mutex> guard(g_scriptMutex);
    if (cardScript) {
        const std::string bare(rel.substr(7));
        // 统一优先级顺序：改以下调用顺序即可（当前 ES ＞ EZ ＞ RS ＞ A ＞ RZ）
        if (readCardScriptFromExpansionLoose(rel, slen))
            return g_scriptBuffer;
        if (uint8_t* data = readCardScriptFromPackArchives(bare, slen))
            return data;
        if (readCardScriptFromMainLoose(rel, slen))
            return g_scriptBuffer;
        if (uint8_t* data = readCardScriptFromAssetsZip(bare, slen))
            return data;
        if (uint8_t* data = readCardScriptFromLocalZip(bare, slen))
            return data;
        return nullptr;
    }
    // 非卡片脚本（残局 ./single/ 等）：统一优先级顺序，改以下调用顺序即可
    if (readNonCardScriptFromExpansionLoose(rel, slen))
        return g_scriptBuffer;
    if (readNonCardScriptFromMainLoose(rel, slen))
        return g_scriptBuffer;
    if (singleScript && readSingleScriptFromAssets(rel, slen))
        return g_scriptBuffer;
    return nullptr;
}

// 引擎脚本日志（对齐 gframe single_duel.cpp::MessageHandler → Game::AddDebugMsg）：
// ocgcore 在 process() 内部通过 set_message_handler 上报脚本错误/日志，日志内容不在
// get_message 的消息流里，只能在本回调里 get_log_message 取出。本层按线程累积，Java 在
// 同一次 process() 之后调 nativePollEngineLog 拉走（process 与拉取同为驱动线程，
// thread_local 即可，无需加锁）；多条以 '\0' 分隔（C 串本身不可能含 NUL，不会歧义）。
thread_local std::string g_pendingEngineLog;

uint32_t engineMessageHandler(intptr_t pduel, uint32_t /*type*/) {
    if (pduel != 0) {
        char buf[1024];
        buf[0] = 0;
        get_log_message(pduel, buf);
        if (buf[0] != 0) {
            if (!g_pendingEngineLog.empty())
                g_pendingEngineLog += '\0';
            g_pendingEngineLog += buf;
        }
    }
    return 0;
}

// ==================== 原生崩溃捕获（信号处理器） ====================
// 决斗引擎（ocgcore/lua/sqlite）在 native 层崩溃（SIGSEGV/SIGABRT 等）不会产生 Java
// 未捕获异常，CrashHandler 的全局处理器完全收不到，表现为“闪退但没有错误日志、也没有
// 软件错误退出提示”。本段给进程装一组信号处理器：崩溃时按 Java 侧传入的日志候选目录
// 落盘一份 native-crash 日志（信号/故障地址/调用栈），并尽力回调 Java 侧
// CrashHandler.onNativeCrash() 弹“软件错误退出”，随后恢复默认处理重新抛出原信号，
// 进程照常退出（系统 tombstone 行为不变）。
JavaVM* g_crashVm = nullptr;
jclass g_crashHandlerClass = nullptr;
jmethodID g_onNativeCrashMethod = nullptr;
/** Java 侧 CrashHandler 的日志候选目录（最多 4 个，逐级尝试写入） */
char g_crashLogDirs[4][512];
int g_crashLogDirCount = 0;
/** 防重入：处理器内部再崩时直接按默认动作退出，避免无限递归 */
volatile sig_atomic_t g_inCrashHandler = 0;
/** 备用信号栈：栈溢出型 SIGSEGV 也能进处理器 */
char g_crashAltStack[64 * 1024];

const char* crashSignalName(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV";
        case SIGABRT: return "SIGABRT";
        case SIGBUS: return "SIGBUS";
        case SIGFPE: return "SIGFPE";
        case SIGILL: return "SIGILL";
        default: return "UNKNOWN";
    }
}

// 信号处理器里只用固定缓冲区拼接，不走 printf/stdio（避免分配与锁）
int appendText(char* buf, int pos, int cap, const char* text) {
    if (text == nullptr) return pos;
    while (*text != 0 && pos < cap - 1) {
        buf[pos++] = *text++;
    }
    buf[pos] = 0;
    return pos;
}

int appendInt(char* buf, int pos, int cap, long value) {
    char tmp[24];
    int n = 0;
    bool negative = value < 0;
    unsigned long v = negative ? static_cast<unsigned long>(-value) : static_cast<unsigned long>(value);
    if (v == 0) tmp[n++] = '0';
    while (v > 0 && n < static_cast<int>(sizeof tmp)) {
        tmp[n++] = static_cast<char>('0' + v % 10);
        v /= 10;
    }
    if (negative && pos < cap - 1) buf[pos++] = '-';
    while (n > 0 && pos < cap - 1) buf[pos++] = tmp[--n];
    buf[pos] = 0;
    return pos;
}

int appendHex(char* buf, int pos, int cap, uintptr_t value) {
    char tmp[2 * sizeof(uintptr_t)];
    int n = 0;
    if (value == 0) tmp[n++] = '0';
    while (value > 0 && n < static_cast<int>(sizeof tmp)) {
        int d = static_cast<int>(value & 0xF);
        tmp[n++] = static_cast<char>(d < 10 ? '0' + d : 'a' + d - 10);
        value >>= 4;
    }
    if (pos < cap - 2) {
        buf[pos++] = '0';
        buf[pos++] = 'x';
    }
    while (n > 0 && pos < cap - 1) buf[pos++] = tmp[--n];
    buf[pos] = 0;
    return pos;
}

struct CrashUnwindState {
    uintptr_t* frames;
    int count;
    int max;
};

_Unwind_Reason_Code crashUnwindCallback(struct _Unwind_Context* context, void* arg) {
    CrashUnwindState* state = static_cast<CrashUnwindState*>(arg);
    uintptr_t ip = static_cast<uintptr_t>(_Unwind_GetIP(context));
    if (ip != 0 && state->count < state->max) {
        state->frames[state->count++] = ip;
    }
    return state->count >= state->max ? _URC_END_OF_STACK : _URC_NO_REASON;
}

/** 尽力回调 Java 侧弹“软件错误退出”（只对已附着线程：决斗引擎的 process/query 都在 Java 线程上） */
void notifyJavaNativeCrash() {
    if (g_crashVm == nullptr || g_crashHandlerClass == nullptr
            || g_onNativeCrashMethod == nullptr) {
        return;
    }
    JNIEnv* env = nullptr;
    if (g_crashVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK
            || env == nullptr) {
        // 未附着线程（引擎自建 native 线程）在信号处理器里 Attach 需要分配线程状态，
        // 不安全：放弃回调，日志已落盘
        return;
    }
    env->CallStaticVoidMethod(g_crashHandlerClass, g_onNativeCrashMethod);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void crashSignalHandler(int sig, siginfo_t* info, void* /*context*/) {
    if (g_inCrashHandler) {
        signal(sig, SIG_DFL);
        raise(sig);
        return;
    }
    g_inCrashHandler = 1;
    int savedErrno = errno;
    // 先恢复默认处理：后续写日志/回调里万一再崩按默认动作退出而不递归
    struct sigaction defaultAction;
    memset(&defaultAction, 0, sizeof defaultAction);
    defaultAction.sa_handler = SIG_DFL;
    sigemptyset(&defaultAction.sa_mask);
    sigaction(sig, &defaultAction, nullptr);

    static char log[8192];
    int pos = 0;
    time_t now = time(nullptr);
    struct tm tmNow;
    bool hasTime = localtime_r(&now, &tmNow) != nullptr;
    if (hasTime) {
        char timeText[32];
        if (strftime(timeText, sizeof timeText, "%Y-%m-%d %H:%M:%S", &tmNow) > 0) {
            pos = appendText(log, pos, sizeof log, "time=");
            pos = appendText(log, pos, sizeof log, timeText);
            pos = appendText(log, pos, sizeof log, "\n");
        }
    }
    pos = appendText(log, pos, sizeof log, "signal=");
    pos = appendText(log, pos, sizeof log, crashSignalName(sig));
    pos = appendText(log, pos, sizeof log, "(");
    pos = appendInt(log, pos, sizeof log, sig);
    pos = appendText(log, pos, sizeof log, ")\nthread=");
    pos = appendInt(log, pos, sizeof log, static_cast<long>(syscall(__NR_gettid)));
    if (info != nullptr && (sig == SIGSEGV || sig == SIGBUS)) {
        pos = appendText(log, pos, sizeof log, "\nfaultAddr=");
        pos = appendHex(log, pos, sizeof log, reinterpret_cast<uintptr_t>(info->si_addr));
    }
    pos = appendText(log, pos, sizeof log, "\nbacktrace:\n");
    uintptr_t frames[32];
    CrashUnwindState state{frames, 0, 32};
    _Unwind_Backtrace(crashUnwindCallback, &state);
    for (int i = 0; i < state.count && pos < static_cast<int>(sizeof log) - 32; ++i) {
        pos = appendText(log, pos, sizeof log, "  #");
        pos = appendInt(log, pos, sizeof log, i);
        pos = appendText(log, pos, sizeof log, " ");
        pos = appendHex(log, pos, sizeof log, state.frames[i]);
        pos = appendText(log, pos, sizeof log, "\n");
    }
    pos = appendText(log, pos, sizeof log, "\n");
    __android_log_print(ANDROID_LOG_ERROR, "YGOMobile-Native", "%s", log);

    // 逐候选目录落盘（与 CrashHandler 同目录口径；目录已由 Java 侧建好，这里再兜一次）
    char nameBuf[32];
    int nameLen = 0;
    if (hasTime) {
        nameLen = static_cast<int>(strftime(nameBuf, sizeof nameBuf, "%Y%m%d-%H%M%S", &tmNow));
    }
    if (nameLen <= 0) {
        nameLen = 0;
        nameLen = appendText(nameBuf, nameLen, sizeof nameBuf, "pid");
        nameLen = appendInt(nameBuf, nameLen, sizeof nameBuf, static_cast<long>(getpid()));
        nameLen = appendText(nameBuf, nameLen, sizeof nameBuf, "-");
        nameLen = appendInt(nameBuf, nameLen, sizeof nameBuf,
                            static_cast<long>(syscall(__NR_gettid)));
    }
    for (int d = 0; d < g_crashLogDirCount; ++d) {
        mkdir(g_crashLogDirs[d], 0777);
        char path[640];
        int p = 0;
        p = appendText(path, p, sizeof path, g_crashLogDirs[d]);
        p = appendText(path, p, sizeof path, "/native-crash-");
        p = appendText(path, p, sizeof path, nameBuf);
        p = appendText(path, p, sizeof path, ".log");
        int fd = open(path, O_WRONLY | O_CREAT | O_APPEND, 0666);
        if (fd >= 0) {
            ssize_t ignored = write(fd, log, pos);
            (void)ignored;
            close(fd);
            break;
        }
    }

    // 弹“软件错误退出”并留出 toast 上屏时间（与 CrashHandler 全局路径的 1s 一致），
    // 然后恢复默认动作重新抛出原信号，进程照常退出（系统 tombstone 行为不变）
    notifyJavaNativeCrash();
    usleep(1200 * 1000);
    errno = savedErrno;
    raise(sig);
    _exit(10);
}

/** 安装信号处理器（Java 侧只需调一次；重复调用覆盖同一组处理器） */
void installNativeCrashHandler(JNIEnv* env, jobjectArray logDirs) {
    if (env == nullptr) return;
    if (g_crashVm == nullptr) {
        env->GetJavaVM(&g_crashVm);
    }
    // 只取一次类/方法引用（全局引用，信号处理器里零查找）
    if (g_crashHandlerClass == nullptr) {
        jclass cls = env->FindClass("cn/garymb/ygomobile/utils/CrashHandler");
        if (cls != nullptr) {
            jmethodID mid = env->GetStaticMethodID(cls, "onNativeCrash", "()V");
            if (mid != nullptr) {
                g_crashHandlerClass = static_cast<jclass>(env->NewGlobalRef(cls));
                g_onNativeCrashMethod = mid;
            }
            env->DeleteLocalRef(cls);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    g_crashLogDirCount = 0;
    jsize n = logDirs ? env->GetArrayLength(logDirs) : 0;
    for (jsize i = 0; i < n && g_crashLogDirCount < 4; ++i) {
        auto pathStr = (jstring)env->GetObjectArrayElement(logDirs, i);
        if (pathStr == nullptr) continue;
        const char* path = env->GetStringUTFChars(pathStr, nullptr);
        if (path != nullptr) {
            char* dst = g_crashLogDirs[g_crashLogDirCount];
            int j = 0;
            while (path[j] != 0 && j < 511) {
                dst[j] = path[j];
                ++j;
            }
            dst[j] = 0;
            if (j > 0) ++g_crashLogDirCount;
            env->ReleaseStringUTFChars(pathStr, path);
        }
        env->DeleteLocalRef(pathStr);
    }
    // 备用信号栈：栈溢出型崩溃也能进处理器
    static bool altStackInstalled = false;
    if (!altStackInstalled) {
        stack_t ss;
        ss.ss_sp = g_crashAltStack;
        ss.ss_size = sizeof g_crashAltStack;
        ss.ss_flags = 0;
        if (sigaltstack(&ss, nullptr) == 0) {
            altStackInstalled = true;
        }
    }
    static const int kSignals[] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL};
    struct sigaction action;
    memset(&action, 0, sizeof action);
    action.sa_sigaction = crashSignalHandler;
    sigemptyset(&action.sa_mask);
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    for (int sig : kSignals) {
        sigaction(sig, &action, nullptr);
    }
}

} // namespace

extern "C" {

/*
 * class     cn.garymb.ygomobile.engine.OcgDuelEngine
 * 安装原生崩溃信号处理器：logDirs 为 Java 侧 CrashHandler 的日志候选目录（逐级尝试）。
 */
JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeInstallCrashHandler(JNIEnv* env,
                                                                       jclass /*clazz*/,
                                                                       jobjectArray logDirs) {
    installNativeCrashHandler(env, logDirs);
}

/* 传入 APK AssetManager：主脚本档案改直读 assets/data/scripts.zip（不依赖本地副本） */
JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeSetAssetManager(JNIEnv* env, jclass /*clazz*/,
                                                                    jobject assetManager) {
    g_assetManager = assetManager != nullptr
            ? AAssetManager_fromJava(env, assetManager) : nullptr;
}

/*
 * class     cn.garymb.ygomobile.engine.OcgDuelEngine
 * 告知当前资料语言的残局 asset 前缀（中文 data/single、其他 en/data/single），
 * engineScriptReader 处理 ./single 下文件时先拼该前缀走 AAsset，未命中再回落实体目录；
 * 传 null / 空串时 g_singleAssetPrefix 置空，行为退回旧版只看 <root>/single
 */
JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeSetSingleAssetPrefix(JNIEnv* env,
                                                                         jclass /*clazz*/,
                                                                         jstring prefix) {
    if (prefix == nullptr) {
        g_singleAssetPrefix.clear();
        return;
    }
    const char* p = env->GetStringUTFChars(prefix, nullptr);
    g_singleAssetPrefix = p ? p : "";
    if (p) env->ReleaseStringUTFChars(prefix, p);
    // Java 传 "asset:data/single" 形式时剥前缀，与 gframe 侧保持同一约定
    if (g_singleAssetPrefix.size() > 6 && g_singleAssetPrefix.compare(0, 6, "asset:") == 0) {
        g_singleAssetPrefix.erase(0, 6);
    }
    __android_log_print(ANDROID_LOG_INFO, ENGINE_TAG,
                        "single asset prefix: %s", g_singleAssetPrefix.c_str());
}

/*
 * class     cn.garymb.ygomobile.engine.OcgDuelEngine
 * 初始化引擎：装载卡片数据并挂上脚本/卡片读取回调。
 * rootPath 为资源根目录（其下含 single/、scripts.zip、可选 expansions/ 与卡包 zip/ypk）；
 * cdbPaths 只传“主资源档”（主 cards.cdb 等）且按优先级从低到高；扩展卡数据（卡包档案内
 * cdb 与 expansions 散 cdb）由本层自己扫档案就地加载，均在 cdbPaths 之后装载，因此
 * 卡包/散 cdb 优先级恒高于主库（对齐 game.cpp 先 LoadDB(mDbList) 后 LoadExpansions()）。
 * readExpansions=false 时一律不碰卡包档案与 expansions 扩展档。
 */
JNIEXPORT jboolean JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeInit(JNIEnv* env, jclass /*clazz*/,
                                                         jstring rootPath, jobjectArray cdbPaths,
                                                         jboolean readExpansions) {
    if (rootPath == nullptr)
        return JNI_FALSE;
    g_readExpansions = readExpansions != JNI_FALSE;
    const char* rp = env->GetStringUTFChars(rootPath, nullptr);
    g_rootPath = rp ? rp : "";
    if (rp) env->ReleaseStringUTFChars(rootPath, rp);
    // 主脚本档案本地兜底路径（asset 不可用时回落）；主源为 assets/data/scripts.zip，
    // 索引由首次读脚本时懒建（ensureOpen/ensureOpenAsset 自查），拷贝晚于本次 init 也不会错过新档案
    g_scriptsZipPath = g_rootPath.empty() ? std::string() : g_rootPath + "/scripts.zip";

    g_cardData.clear();
    jsize n = cdbPaths ? env->GetArrayLength(cdbPaths) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto pathStr = (jstring) env->GetObjectArrayElement(cdbPaths, i);
        const char* path = env->GetStringUTFChars(pathStr, nullptr);
        if (path) {
            loadCdbAny(path);
            env->ReleaseStringUTFChars(pathStr, path);
        }
        env->DeleteLocalRef(pathStr);
    }
    // 扩展卡数据：卡包 zip/ypk 档案内 cdb → expansions 散 cdb（均不解压落地）
    loadExpansionCardData();
    resolveRuleCodes();
    if (g_cardData.empty())
        return JNI_FALSE;

    set_script_reader(engineScriptReader);
    set_card_reader(engineCardReader);
    set_message_handler(engineMessageHandler);
    return JNI_TRUE;
}

/* 重新装载卡片数据（卡组编辑/卡包增删变更后调用），沿用已设置的 rootPath；
 * 本入口会强制重扫卡包档案，因此包的新增/删除/覆写无需重启应用即可生效 */
JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeReloadCards(JNIEnv* env, jclass /*clazz*/,
                                                                 jobjectArray cdbPaths,
                                                                 jboolean readExpansions) {
    g_readExpansions = readExpansions != JNI_FALSE;
    g_cardData.clear();
    jsize n = cdbPaths ? env->GetArrayLength(cdbPaths) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto pathStr = (jstring) env->GetObjectArrayElement(cdbPaths, i);
        const char* path = env->GetStringUTFChars(pathStr, nullptr);
        if (path) {
            loadCdbAny(path);
            env->ReleaseStringUTFChars(pathStr, path);
        }
        env->DeleteLocalRef(pathStr);
    }
    loadExpansionCardData();
    resolveRuleCodes();
}

JNIEXPORT jlong JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeCreateDuelV2(JNIEnv* env, jclass /*clazz*/,
                                                                  jintArray seedSequence) {
    uint32_t seq[SEED_COUNT]{};
    jsize len = seedSequence ? env->GetArrayLength(seedSequence) : 0;
    if (len > SEED_COUNT) len = SEED_COUNT;
    if (len > 0) {
        jint* body = env->GetIntArrayElements(seedSequence, nullptr);
        for (jsize i = 0; i < len; ++i)
            seq[i] = static_cast<uint32_t>(body[i]);
        env->ReleaseIntArrayElements(seedSequence, body, JNI_ABORT);
    }
    return static_cast<jlong>(create_duel_v2(seq));
}

JNIEXPORT jlong JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeCreateDuel(JNIEnv* /*env*/, jclass /*clazz*/,
                                                                jint seed) {
    return static_cast<jlong>(create_duel(static_cast<uint_fast32_t>(seed)));
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeSetPlayerInfo(JNIEnv* /*env*/, jclass /*clazz*/,
                                                                   jlong duel, jint playerid,
                                                                   jint lp, jint startCount,
                                                                   jint drawCount) {
    set_player_info(duel, playerid, lp, startCount, drawCount);
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeNewCard(JNIEnv* /*env*/, jclass /*clazz*/,
                                                            jlong duel, jint code, jint owner,
                                                            jint controller, jint location,
                                                            jint sequence, jint position) {
    new_card(duel, static_cast<uint32_t>(code), static_cast<uint8_t>(owner),
             static_cast<uint8_t>(controller), static_cast<uint8_t>(location),
             static_cast<uint8_t>(sequence), static_cast<uint8_t>(position));
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeNewTagCard(JNIEnv* /*env*/, jclass /*clazz*/,
                                                                jlong duel, jint code, jint owner,
                                                                jint location) {
    new_tag_card(duel, static_cast<uint32_t>(code), static_cast<uint8_t>(owner),
                 static_cast<uint8_t>(location));
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeStartDuel(JNIEnv* /*env*/, jclass /*clazz*/,
                                                              jlong duel, jint options) {
    start_duel(duel, static_cast<uint32_t>(options));
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeEndDuel(JNIEnv* /*env*/, jclass /*clazz*/,
                                                            jlong duel) {
    end_duel(duel);
}

JNIEXPORT jint JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeProcess(JNIEnv* /*env*/, jclass /*clazz*/,
                                                            jlong duel) {
    return static_cast<jint>(process(duel));
}

/* 取出一条引擎消息；无消息返回长度为 0 的数组 */
JNIEXPORT jbyteArray JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeGetMessage(JNIEnv* env, jclass /*clazz*/,
                                                               jlong duel) {
    static thread_local unsigned char buf[0x20000];
    int32_t len = get_message(duel, buf);
    if (len <= 0)
        len = 0;
    jbyteArray arr = env->NewByteArray(len);
    if (arr && len > 0)
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(buf));
    return arr;
}

/* 拉取本线程自上次调用以来累积的脚本日志（UTF-8，多条以 '\0' 分隔）；无则返回空数组。
 * 与 process() 同线程调用：日志由 engineMessageHandler 在 process 内部产生。 */
JNIEXPORT jbyteArray JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativePollEngineLog(JNIEnv* env, jclass /*clazz*/) {
    const jsize len = static_cast<jsize>(g_pendingEngineLog.size());
    jbyteArray arr = env->NewByteArray(len);
    if (arr != nullptr && len > 0) {
        env->SetByteArrayRegion(arr, 0, len,
                                reinterpret_cast<const jbyte*>(g_pendingEngineLog.data()));
    }
    g_pendingEngineLog.clear();
    return arr;
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeSetResponseI(JNIEnv* /*env*/, jclass /*clazz*/,
                                                                  jlong duel, jint value) {
    set_responsei(duel, value);
}

JNIEXPORT void JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeSetResponseB(JNIEnv* env, jclass /*clazz*/,
                                                                 jlong duel, jbyteArray resp) {
    if (resp == nullptr)
        return;
    jsize len = env->GetArrayLength(resp);
    std::vector<uint8_t> tmp(len > 0 ? len : 1, 0);
    env->GetByteArrayRegion(resp, 0, len, reinterpret_cast<jbyte*>(tmp.data()));
    set_responseb(duel, tmp.data());
}

JNIEXPORT jint JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeQueryFieldCount(JNIEnv* /*env*/, jclass /*clazz*/,
                                                                    jlong duel, jint player,
                                                                    jint location) {
    return query_field_count(duel, static_cast<uint8_t>(player), static_cast<uint8_t>(location));
}

JNIEXPORT jbyteArray JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeQueryFieldCard(JNIEnv* env, jclass /*clazz*/,
                                                                    jlong duel, jint player,
                                                                    jint location, jint flag,
                                                                    jint useCache) {
    static thread_local unsigned char buf[0x20000];
    int32_t len = query_field_card(duel, static_cast<uint8_t>(player), static_cast<uint8_t>(location),
                                   static_cast<uint32_t>(flag), buf, static_cast<int>(useCache));
    if (len < 0) len = 0;
    if (len > (int)sizeof buf) len = (int)sizeof buf;
    jbyteArray arr = env->NewByteArray(len);
    if (arr && len > 0)
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(buf));
    return arr;
}

JNIEXPORT jbyteArray JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeQueryCard(JNIEnv* env, jclass /*clazz*/,
                                                              jlong duel, jint player, jint location,
                                                              jint sequence, jint flag, jint useCache) {
    static thread_local unsigned char buf[0x10000];
    int32_t len = query_card(duel, static_cast<uint8_t>(player), static_cast<uint8_t>(location),
                             static_cast<uint8_t>(sequence), static_cast<uint32_t>(flag), buf, static_cast<int>(useCache));
    if (len < 0) len = 0;
    if (len > (int)sizeof buf) len = (int)sizeof buf;
    jbyteArray arr = env->NewByteArray(len);
    if (arr && len > 0)
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(buf));
    return arr;
}

JNIEXPORT jbyteArray JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativeQueryFieldInfo(JNIEnv* env, jclass /*clazz*/,
                                                                    jlong duel) {
    static thread_local unsigned char buf[0x10000];
    int32_t len = query_field_info(duel, buf);
    if (len < 0) len = 0;
    if (len > (int)sizeof buf) len = (int)sizeof buf;
    jbyteArray arr = env->NewByteArray(len);
    if (arr && len > 0)
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(buf));
    return arr;
}

/* 残局模式：预加载指定脚本（如 "./single/xxx.lua"），返回是否成功 */
JNIEXPORT jint JNICALL
Java_cn_garymb_ygomobile_engine_OcgDuelEngine_nativePreloadScript(JNIEnv* env, jclass /*clazz*/,
                                                                   jlong duel, jstring scriptName) {
    if (scriptName == nullptr)
        return 0;
    const char* name = env->GetStringUTFChars(scriptName, nullptr);
    int32_t res = name ? preload_script(duel, name) : 0;
    if (name) env->ReleaseStringUTFChars(scriptName, name);
    return res;
}

} // extern "C"
