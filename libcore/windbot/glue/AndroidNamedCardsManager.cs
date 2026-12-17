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
//   5. 单个扩展库加载失败只跳过该库并输出日志，不阻断其余来源初始化。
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
        private static Dictionary<int, NamedCard> _cards;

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
            _cards = new Dictionary<int, NamedCard>();
            bool anyLoaded = false;
            foreach (string path in databaseFullPaths)
            {
                if (string.IsNullOrEmpty(path) || !File.Exists(path)) continue;
                try
                {
                    LoadFromDatabase(path);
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
        /// 打开单个 cdb，用 LEFT JOIN + COALESCE 读取全部卡片并覆盖写入 _cards 字典。
        /// </summary>
        private static void LoadFromDatabase(string databaseFullPath)
        {
            using (SqliteConnection connection = CardsManager.CreateConnection(databaseFullPath))
            {
                connection.Open();
                using (IDbCommand command = new SqliteCommand(
                    "SELECT COALESCE(datas.id, 0),"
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
                    + " LEFT JOIN texts ON datas.id = texts.id"
                    + " WHERE datas.id IS NOT NULL",
                    connection))
                {
                    using (IDataReader reader = command.ExecuteReader())
                    {
                        while (reader.Read())
                            LoadCard(reader);
                    }
                }
            }
        }

        /// <summary>
        /// 从当前行构造 NamedCard 并以索引器写入字典（同 ID 覆盖，不抛重复键异常）。
        /// </summary>
        private static void LoadCard(IDataRecord reader)
        {
            NamedCard card = new NamedCard(reader);
            _cards[card.Id] = card;
        }
    }
}
