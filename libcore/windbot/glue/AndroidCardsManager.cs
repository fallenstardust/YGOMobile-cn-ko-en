// AndroidCardsManager.cs — 替换上游 YGOSharp.OCGWrapper/CardsManager.cs（与 NamedCardsManager 共享同一份卡表，修复 Card.Get 空表隐患）
using Mono.Data.Sqlite;

namespace YGOSharp.OCGWrapper
{
    internal static class CardsManager
    {
        internal static SqliteConnection CreateConnection(string databaseFullPath)
        {
            // 与上游一致：自带驱动把未加引号的逗号/分号/等号当分隔符
            if (databaseFullPath.Contains("\""))
                throw new System.ArgumentException("Double quotes are not supported in database paths.", nameof(databaseFullPath));
            return new SqliteConnection("Data Source=\"" + databaseFullPath + "\";FailIfMissing=True");
        }

        internal static Card GetCard(int id)
        {
            return NamedCardsManager.GetCard(id);
        }
    }
}
