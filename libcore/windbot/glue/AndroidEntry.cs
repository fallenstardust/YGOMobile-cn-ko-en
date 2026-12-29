using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using WindBot.Game;
using WindBot.Game.AI;
using YGOSharp.OCGWrapper;

namespace WindBot
{
    /// <summary>
    /// Android 宿主入口（属于 YGOMobile，不属于 windbot 标准库）。
    /// 行为对齐 mercury233/libWindBot 的 Embeddinator 包装层：
    /// InitAndroid 初始化牌组注册表、卡片数据库与 bot.conf，
    /// RunAndroid 解析 YGOMobile 传入的 Key=Value 参数（支持 Random=flag）后拉起机器人线程。
    /// 由 JNI 导出调用，Java 侧见 cn.garymb.ygomobile.windbot.WindBotNative。
    /// </summary>
    public static class AndroidEntry
    {
        private sealed class BotEntry
        {
            public string Name;
            public string Command;
            public string Description;
            public string[] Flags;
        }

        private static readonly object _syncRoot = new object();
        private static readonly List<BotEntry> _bots = new List<BotEntry>();
        private static int _activeBots;

        /// <summary>返回 0 成功，2 有 bot 线程运行中跳过本次重初始化。</summary>
        public static int InitAndroid(IntPtr env, IntPtr assetManager, string assetPath, string databasePath,
            string confPath)
        {
            lock (_syncRoot)
            {
                // Program.InitDatas 会原地重建 DecksManager 注册表，bot 运行期间重入会产生竞态
                if (_activeBots > 0)
                {
                    Logger.WriteLine("Skip WindBot reinit: " + _activeBots + " bot thread(s) running");
                    return 2;
                }
                // Config 静态类已设置默认值，Android 端不使用 useExternalSettings 故无需初始化。
                // 如将来需修改部分默认配置，可直接在此设置 `Config.<property> = <value>`。
                Program.AssetPath = assetPath;
                AndroidAssets.Init(env, assetManager);
                Program.InitDatas(databasePath);
                ReadBots(confPath);
            }
            Logger.WriteLine("WindBot Android initialized. Assets=" + assetPath
                + ", AssetManager=" + AndroidAssets.IsReady
                + ", Database=" + databasePath + ", BotConf=" + confPath);
            return 0;
        }

        public static void RunAndroid(string arg)
        {
            var options = ParseArgs(arg);

            // bot.conf 中形如 "Random=AI_LV5" 的条目，昵称、卡组和对话以随机选中的机器人为准，其余参数优先保留宿主的设置。
            string flag;
            if (options.TryGetValue("Random", out flag))
            {
                options.Remove("Random");
                string command = GetRandomBot(flag);
                if (!string.IsNullOrEmpty(command))
                {
                    foreach (var pair in ParseArgs(command))
                    {
                        if (!options.ContainsKey(pair.Key) || options.Comparer.Equals(pair.Key, "Name")
                            || options.Comparer.Equals(pair.Key, "Deck") || options.Comparer.Equals(pair.Key, "Dialog"))
                            options[pair.Key] = pair.Value;
                    }
                }
            }

            WindBotInfo info = new WindBotInfo();
            string value;
            if (options.TryGetValue("Name", out value))
                info.Name = value;
            if (options.TryGetValue("Deck", out value))
                info.Deck = value;
            if (options.TryGetValue("DeckFile", out value))
                info.DeckFile = value;
            if (options.TryGetValue("Dialog", out value))
                info.Dialog = value;
            if (options.TryGetValue("Port", out value))
                info.Port = int.Parse(value);
            if (options.TryGetValue("Hand", out value))
                info.Hand = int.Parse(value);
            if (options.TryGetValue("Host", out value))
                info.Host = value;
            if (options.TryGetValue("HostInfo", out value))
                info.HostInfo = value;

            Logger.WriteLine("Starting WindBot: Name=" + info.Name
                + ", Deck=" + (info.Deck ?? "<random>")
                + ", DeckFile=" + (info.DeckFile ?? "<none>")
                + ", Dialog=" + info.Dialog
                + ", Host=" + info.Host + ":" + info.Port
                + ", Hand=" + info.Hand);
            Logger.WriteLine("Arguments: " + arg);

            lock (_syncRoot)
            {
                _activeBots++;
                Thread workThread = new Thread(new ParameterizedThreadStart(RunBotSafe));
                workThread.Name = "WindBot-" + info.Name;
                try
                {
                    workThread.Start(info);
                }
                catch
                {
                    _activeBots--;
                    throw;
                }
            }
        }

        private static void RunBotSafe(object o)
        {
            try
            {
                Program.Run(o);
            }
            finally
            {
                lock (_syncRoot)
                {
                    _activeBots--;
                }
            }
        }

        /// <summary>按空白拆分 Key=Value 参数，保留单引号或双引号包裹的参数值中的空格。</summary>
        private static Dictionary<string, string> ParseArgs(string command)
        {
            var options = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            // 脆弱的约定：YGOPro 和 YGOMobile 将 DeckFile 放在最后用单引号包裹，文件名中的单引号未转义，只有末尾的单引号才是结束引号。
            const string deckFile = @"(?<key>DeckFile)='(?<value>.*\.ydk)'$";
            const string option = @"(?<key>\w+)=(?:'(?<value>[^""]*?)'|""(?<value>[^""]*)""|(?<value>(?!')[^\s""]*))";
            const string pattern = @"\G\s*(?:" + deckFile + "|" + option + @")(?=\s|$)";
            command = command.Trim();
            int offset = 0;
            foreach (Match match in Regex.Matches(command, pattern, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
            {
                options[match.Groups["key"].Value] = match.Groups["value"].Value;
                offset += match.Length;
            }
            if (offset != command.Length)
                throw new ArgumentException("Invalid bot options at offset " + offset);
            return options;
        }

        /// <summary>
        /// 读取 bot.conf：以 '!' 开头的行为机器人名，随后依次为命令行、描述、flags（空格分隔）。
        /// </summary>
        private static void ReadBots(string confPath)
        {
            _bots.Clear();
            if (string.IsNullOrEmpty(confPath) || !File.Exists(confPath))
            {
                Logger.WriteLine("BotConf not found, Random= entries disabled: " + confPath);
                return;
            }

            using (StreamReader reader = new StreamReader(confPath))
            {
                while (!reader.EndOfStream)
                {
                    string line = reader.ReadLine();
                    if (line == null)
                        break;
                    line = line.Trim();
                    if (line.Length == 0 || line[0] != '!')
                        continue;

                    BotEntry bot = new BotEntry();
                    bot.Name = line;
                    string command = reader.ReadLine();
                    string description = reader.ReadLine();
                    string flags = reader.ReadLine();
                    if (command == null || description == null || flags == null)
                        break;
                    bot.Command = command.Trim();
                    bot.Description = description.Trim();
                    bot.Flags = flags.Trim().Split(' ');
                    _bots.Add(bot);
                }
            }
            Logger.WriteLine("BotConf loaded: " + _bots.Count + " entries from " + confPath);
        }

        private static string GetRandomBot(string flag)
        {
            List<BotEntry> foundBots;
            lock (_syncRoot)
            {
                foundBots = _bots.Where(bot => bot.Flags.Contains(flag)).ToList();
            }
            if (foundBots.Count == 0)
            {
                Logger.WriteLine("Random=" + flag + " matched no bot.conf entry");
                return "";
            }
            BotEntry bot = foundBots[Program.Rand.Next(foundBots.Count)];
            return bot.Command;
        }
    }
}
