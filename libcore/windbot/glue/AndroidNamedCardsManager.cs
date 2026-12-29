// AndroidNamedCardsManager.cs — 替换上游 YGOSharp.OCGWrapper/NamedCardsManager.cs
// 由 WindBot.Android.csproj Exclude 上游文件，本文件经 glue/**/*.cs 通配符自动包含。
//
// 改动要点：
//   1. Init(string[]) 按数组顺序依次加载各 cdb；后入库同 ID 卡片覆盖先入库，
//      使扩展卡包/本地主库无需在 Java 层预先合并即可生效。
//   2. LEFT JOIN 替代 INNER JOIN：datas 有行但 texts 无对应行时卡片不丢失。
//   3. 全部数值列 COALESCE(..., 0)、文本列 COALESCE(..., '')：
//      规避 Mono.Data.Sqlite 强类型 GetInt32/GetString 遇 NULL 直接抛异常。
//   4. 使用索引器赋值 _cards[id] = card 代替 Dictionary.Add，
//      允许多库顺序覆盖而不抛"重复键"异常。
//   5. 单个库先读入局部字典，完整成功后才合并；全部库完成后一次性替换 _cards，
//      读取中途失败不留部分覆盖，重初始化也不影响运行中 bot 读旧表。
//   6. 主键列名回退：极旧 schema 的扩展库用 datas._id 而非 datas.id（与 Java 侧
//      CardManager.readAllCards 同一回退口径），首选 id 报错时改读 _id，
//      避免整包被静默跳过导致该包卡片在 Deck.Load 里丢卡。
using System;
using System.Collections.Generic;
using System.Data;
using System.IO;
using System.Linq;
using Mono.Data.Sqlite;

namespace YGOSharp.OCGWrapper
{
    /// <summary>
    /// Android 版 NamedCardsManager：支持按优先级顺序加载多个 cdb 文件，
    /// 后入库同 ID 卡片覆盖先入库，无需 Java 侧预先合并。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    public static class NamedCardsManager
    {
        private static volatile Dictionary<int, NamedCard> _cards;

        /// <summary>加载单个 cdb，保持与上游接口兼容。</summary>
        public static void Init(string databaseFullPath)
        {
            Init(new[] { databaseFullPath });
        }

        /// <summary>
        /// 按数组顺序依次加载各 cdb，优先级低→高（后入库覆盖先入库）。
        /// 不存在的路径自动跳过；若所有路径均无效则抛出异常。
        /// </summary>
        public static void Init(string[] databaseFullPaths)
        {
            var cards = new Dictionary<int, NamedCard>();
            bool anyLoaded = false;
            foreach (string path in databaseFullPaths)
            {
                if (string.IsNullOrEmpty(path) || !File.Exists(path)) continue;
                try
                {
                    var dbCards = new Dictionary<int, NamedCard>();
                    LoadFromDatabase(path, dbCards);
                    foreach (var kv in dbCards)
                        cards[kv.Key] = kv.Value;
                    anyLoaded = true;
                }
                catch (Exception ex)
                {
                    WindBot.Logger.WriteErrorLine(
                        "NamedCardsManager: skip cdb '" + Path.GetFileName(path) + "'", ex);
                }
            }
            if (!anyLoaded)
                throw new Exception(
                    "Could not initialize the cards database: no valid file found.");
            _cards = cards;
        }

        internal static NamedCard GetCard(int id)
        {
            return _cards != null && _cards.TryGetValue(id, out NamedCard card) ? card : null;
        }

        public static IList<NamedCard> GetAllCards()
        {
            return _cards?.Values.ToList() ?? new List<NamedCard>();
        }

        /// <summary>
        /// 打开单个 cdb，用 LEFT JOIN + COALESCE 读取全部卡片并写入给定字典（仅完整读完返回，
        /// 异常时由上层丢弃整个字典，不留部分行）。
        /// 主键列名在 cdb 之间不统一（新库 datas.id，更旧的扩展库 datas._id），
        /// 按 id 读取抛异常且尚未读到任何行时改用 _id 重试。
        /// </summary>
        private static void LoadFromDatabase(string databaseFullPath, Dictionary<int, NamedCard> target)
        {
            using (SqliteConnection connection = CardsManager.CreateConnection(databaseFullPath))
            {
                connection.Open();
                int rows = 0;
                int loaded;
                try
                {
                    loaded = ReadAll(connection, "id", target, ref rows);
                }
                catch (Exception ex)
                {
                    // 已在飞行中读过行就不重试，交给上层按"坏库跳过"处理，避免双读
                    if (rows > 0)
                        throw;
                    WindBot.Logger.WriteLine("NamedCardsManager: '" + Path.GetFileName(databaseFullPath)
                        + "' 无 datas.id，按 _id 重试：" + ex.Message);
                    target.Clear();
                    loaded = ReadAll(connection, "_id", target, ref rows);
                }
                // 用 WriteLine 而非 DebugWriteLine：后者整体 #if DEBUG，Release 的 AOT 包里是空方法，
                // 而每库入库条数正是定位“扩展卡缺失”到底断在哪个库的关键线索
                WindBot.Logger.WriteLine("NamedCardsManager: '" + Path.GetFileName(databaseFullPath)
                    + "' 入库 " + loaded + " 张");
            }
        }

        /// <summary>按给定主键列名读完整张 datas 并写入字典；rows 同步跟踪已入库行数，
        /// 供调用方区分"列不存在"与"读到一半失败"。</summary>
        private static int ReadAll(SqliteConnection connection, string idColumn,
            Dictionary<int, NamedCard> target, ref int rows)
        {
            rows = 0;
            using (IDbCommand command = new SqliteCommand(BuildSelect(idColumn), connection))
            {
                using (IDataReader reader = command.ExecuteReader())
                {
                    while (reader.Read())
                    {
                        LoadCard(reader, target);
                        rows++;
                    }
                }
            }
            return rows;
        }

        /// <summary>
        /// 拼查询：12 列顺序与上游 NamedCard(IDataRecord) 的取值一致，只把主键列名换成
        /// id 或 _id；texts 表与 datas 表同主键列名（与 CardManager.readAllCards 的 _id 分支一致）。
        /// </summary>
        private static string BuildSelect(string idColumn)
        {
            return "SELECT COALESCE(datas." + idColumn + ", 0),"
                + " COALESCE(datas.ot, 0),"
                + " COALESCE(datas.alias, 0),"
                + " COALESCE(datas.setcode, 0),"
                + " COALESCE(datas.type, 0),"
                + " COALESCE(datas.level, 0),"
                + " COALESCE(datas.race, 0),"
                + " COALESCE(datas.attribute, 0),"
                + " COALESCE(datas.atk, 0),"
                + " COALESCE(datas.def, 0),"
                + " COALESCE(texts.name, ''),"
                + " COALESCE(texts.\"desc\", '')"
                + " FROM datas"
                + " LEFT JOIN texts ON datas." + idColumn + " = texts." + idColumn
                + " WHERE datas." + idColumn + " IS NOT NULL";
        }

        /// <summary>
        /// 从当前行构造 NamedCard 并以索引器写入字典（同 ID 覆盖，不抛重复键异常）。
        /// </summary>
        private static void LoadCard(IDataRecord reader, Dictionary<int, NamedCard> target)
        {
            NamedCard card = new NamedCard(reader);
            target[card.Id] = card;
        }
    }
}
