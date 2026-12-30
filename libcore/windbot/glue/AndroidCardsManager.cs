// AndroidCardsManager.cs — 替换上游 YGOSharp.OCGWrapper/CardsManager.cs（与 NamedCardsManager 共享同一份卡表，修复 Card.Get 空表隐患）
namespace YGOSharp.OCGWrapper
{
    internal static class CardsManager
    {
        internal static Card GetCard(int id)
        {
            return NamedCardsManager.GetCard(id);
        }
    }
}
