using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;

namespace WindBot.Game.AI
{
    /// <summary>
    /// Android 版 DecksManager：替代标准库 Game/AI/DecksManager.cs。
    /// NativeAOT 下若对程序集内所有类型调用 GetCustomAttributes(false)，会实例化
    /// Mono.Data.Sqlite 类型上的设计器特性（ToolboxItemAttribute），其构造函数在
    /// AOT 配置下抛 NotSupportedException，导致初始化中断。
    /// 这里只对 Executor 子类读取 [Deck]，其余逻辑与上游一致。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    public static class DecksManager
    {
        private class DeckInstance
        {
            public string Deck { get; private set; }
            public Type Type { get; private set; }
            public string Level { get; private set; }

            public DeckInstance(string deck, Type type, string level)
            {
                Deck = deck;
                Type = type;
                Level = level;
            }
        }

        private static Dictionary<string, DeckInstance> _decks;
        private static List<DeckInstance> _list;
        private static Random _rand;

        // 与上游一致：供 Server 生成默认 bots.json 使用；Init 未调用时返回空集合
        internal static IEnumerable<string> NormalDeckNames =>
            _decks == null
                ? Enumerable.Empty<string>()
                : _decks.Where(pair => pair.Value.Level == "Normal").Select(pair => pair.Key);

        public static void Init()
        {
            _decks = new Dictionary<string, DeckInstance>();
            _rand = new Random();
            _list = new List<DeckInstance>();

            Assembly asm = Assembly.GetExecutingAssembly();
            Type[] types = asm.GetTypes();

            foreach (Type type in types)
            {
                // 只关心执行器类型：既缩小反射范围，也避免实例化其它类型上的设计器特性
                if (!typeof(Executor).IsAssignableFrom(type) || type.IsAbstract)
                    continue;

                try
                {
                    object[] attributes = type.GetCustomAttributes(typeof(DeckAttribute), false);
                    foreach (object attribute in attributes)
                    {
                        DeckAttribute deck = (DeckAttribute)attribute;
                        if (_decks.ContainsKey(deck.Name))
                        {
                            Logger.WriteErrorLine("DecksManager: duplicate deck name '" + deck.Name + "' on " + type.FullName, null);
                            continue;
                        }
                        _decks.Add(deck.Name, new DeckInstance(deck.File, type, deck.Level));
                    }
                }
                catch (Exception ex)
                {
                    Logger.WriteErrorLine("DecksManager: failed to read [Deck] on " + type.FullName, ex);
                }
            }

            _list.AddRange(_decks.Values);

            Logger.WriteLine("Decks initialized, " + _decks.Count + " found.");
        }

        public static Executor Instantiate(GameAI ai, Duel duel)
        {
            DeckInstance infos;

            string deck = ai.Game.Deck;

            if (deck != null && _decks.ContainsKey(deck))
                infos = _decks[deck];
            else
            {
                if (_list.Count == 0)
                    throw new Exception("No decks registered. DecksManager.Init may have failed, check logcat tag WindBot.");
                do
                {
                    infos = _list[_rand.Next(_list.Count)];
                }
                while (infos.Level != "Normal");
            }

            Executor executor = (Executor)Activator.CreateInstance(infos.Type, ai, duel);
            executor.Deck = infos.Deck;
            return executor;
        }

        public static bool HasDeck(string name)
        {
            return _decks.ContainsKey(name);
        }
    }
}
