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

        public static void InitAndroid(string assetPath, string databasePath, string confPath)
        {
            lock (_syncRoot)
            {
                // 标准库仅在部分路径读取 Config（如 UsePreErrataEffects），这里按无参数初始化，
                // 与 libWindBot 行为一致（bot.conf 的 Key=Value 参数不进入 Config，避免重复键冲突）
                Config.Load(new string[0]);

                Program.Rand = new Random();
                Program.ServerMode = false;
                Program.AssetPath = assetPath;
                Program.InitDatas(databasePath);
                ReadBots(confPath);
            }
            Logger.WriteLine("WindBot Android initialized. Assets=" + assetPath
                + ", Database=" + databasePath + ", BotConf=" + confPath);
        }

        public static void RunAndroid(string arg)
        {
            IList<string> args = ParseArgs(arg);

            // bot.conf 中形如 "Random=AI_LV5" 的条目：追加该分类下随机机器人的命令行参数
            Match match = Regex.Match(arg, "Random=(\\w+)");
            if (match.Success)
            {
                string command = GetRandomBot(match.Groups[1].Value);
                if (!string.IsNullOrEmpty(command))
                {
                    foreach (string param in ParseArgs(command))
                        args.Add(param);
                }
            }

            WindBotInfo info = new WindBotInfo();
            foreach (string param in args)
            {
                int position = param.IndexOf('=');
                if (position <= 0)
                    continue;
                string key = param.Substring(0, position);
                string value = param.Substring(position + 1).Replace("'", "");
                if (key == "Name")
                    info.Name = value;
                else if (key == "Deck")
                    info.Deck = value;
                else if (key == "DeckFile")
                    info.DeckFile = value;
                else if (key == "Dialog")
                    info.Dialog = value;
                else if (key == "Port")
                    info.Port = int.Parse(value);
                else if (key == "Hand")
                    info.Hand = int.Parse(value);
                else if (key == "Host")
                    info.Host = value;
                else if (key == "HostInfo")
                    info.HostInfo = value;
            }

            Logger.WriteLine("Starting WindBot: Name=" + info.Name
                + ", Deck=" + (info.Deck ?? "<random>")
                + ", DeckFile=" + (info.DeckFile ?? "<none>")
                + ", Dialog=" + info.Dialog
                + ", Host=" + info.Host + ":" + info.Port
                + ", Hand=" + info.Hand);
            Logger.WriteLine("Arguments: " + arg);

            Thread workThread = new Thread(new ParameterizedThreadStart(Program.Run));
            workThread.Name = "WindBot-" + info.Name;
            workThread.Start(info);
        }

        /// <summary>按空格拆分参数，保留单引号包裹的片段（与 libWindBot 相同的正则）。</summary>
        private static IList<string> ParseArgs(string arg)
        {
            return Regex.Split(arg, @"(?<=^[^']*(?:'[^']*'[^']*)*) (?=(?:[^']*'[^']*')*[^']*$)").ToList();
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
