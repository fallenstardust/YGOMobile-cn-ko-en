using System;
using System.Collections.Generic;
using System.IO;
using System.Threading;
using WindBot.Game;
using WindBot.Game.AI;
using YGOSharp.OCGWrapper;

namespace WindBot
{
    /// <summary>
    /// Android 版 Program：替代标准库 Program.cs（桌面命令行与 HttpListener 服务端入口不参与 Android 构建）。
    /// 保持与上游一致的 Program.Rand / ReadFile / InitDatas / Run 语义，
    /// 仅资源查找增加 Android 资源根（与 libWindBot 的 AssetPath 行为一致）。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    public class Program
    {
        private static int _randomSeed = Environment.TickCount;
        private static readonly ThreadLocal<Random> _random = new ThreadLocal<Random>(
            () => new Random(Interlocked.Increment(ref _randomSeed)));

        internal static Random Rand => _random.Value;

        // Android 资源根目录；为空时按桌面端相对路径查找
        internal static string AssetPath;

        /// <summary>
        /// 初始化卡片数据库。
        /// <param name="databasePaths"/>
        /// 接受分号（;）分隔的多个 cdb 绝对路径列表，按数组顺序低→高优先级加载（后入库同 ID 覆盖先入库）。
        /// 单个文件路径也可（只有一个元素的列表）保持与旧接口兼容。
        /// </summary>
        public static void InitDatas(string databasePaths)
        {
            DecksManager.Init();
            // 按分号分割并解析为绝对路径；过滤不存在的文件
            var validPaths = new List<string>();
            foreach (string raw in databasePaths.Split(';', StringSplitOptions.RemoveEmptyEntries))
            {
                string trimmed = raw.Trim();
                if (trimmed.Length == 0) continue;
                string absolute = Path.GetFullPath(trimmed);
                if (File.Exists(absolute))
                    validPaths.Add(absolute);
                else
                    // 不用 DebugWriteLine（整体 #if DEBUG，Release AOT 包里为空）：跳过了哪个 cdb 必须可见
                    Logger.WriteLine("InitDatas: skip missing cdb " + absolute);
            }
            if (validPaths.Count == 0)
            {
                Logger.WriteErrorLine("Can't find any cards database file in: " + databasePaths, null);
                throw new FileNotFoundException("Can't find any cards database file: " + databasePaths);
            }
            NamedCardsManager.Init(validPaths.ToArray());
        }

        /// <summary>单个机器人实例的主循环（行为与上游 Program.Run 一致）。</summary>
        internal static void Run(object o)
        {
            GameClient client = null;
            try
            {
                WindBotInfo Info = (WindBotInfo)o;
                client = new GameClient(Info);
                Logger.SetContext(client.GetLogContext);
                client.Start();
                Logger.DebugWriteLine(client.Username + " started.");
                while (client.Connection.IsConnected)
                {
                    try
                    {
                        client.Tick();
                        Thread.Sleep(30);
                    }
                    catch (Exception ex)
                    {
                        Logger.WriteErrorLine("Tick Error", ex);
                    }
                }
                Logger.DebugWriteLine(client.Username + " end.");
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("Run Error", ex);
            }
            finally
            {
                Logger.ClearContext();
            }
        }

        public static Stream ReadFile(string directory, string filename, string extension, bool allowPath = false)
        {
            if (string.IsNullOrWhiteSpace(filename))
                throw new FileNotFoundException("Invalid file name in " + directory + ".", filename);

            // 与上游 Program.ResolveFilePath 一致：allowPath=false 时拒绝带路径分隔符或盘符的
            // 文件名（上游有意限制；自选卡组等显式路径由 Deck.Load(..., allowPath: DeckFile != null) 传入）
            bool hasSeparator = filename.IndexOfAny(new[] { '/', '\\' }) >= 0;
            if (!allowPath && (hasSeparator || filename.Contains(":")))
                throw new FileNotFoundException("Invalid file name in " + directory + ".", filename);

            string name = filename.EndsWith("." + extension, StringComparison.OrdinalIgnoreCase)
                ? filename : filename + "." + extension;

            // Java/C++ 侧的人机卡组等 assets 虚拟路径（/assets/data/...）：经 AssetManager 直读 APK assets
            //（仅 allowPath=true 的显式路径调用可达此处，已由上方上游限制拦住三参带路径调用）
            if (AndroidAssets.IsVirtualPath(name))
            {
                if (!AndroidAssets.IsReady)
                    throw new FileNotFoundException("AssetManager not initialized for " + name, name);
                return AndroidAssets.OpenVirtualPath(name);
            }

            // 显式授权的路径：绝对路径直开，相对路径以资源根目录为准
            if (allowPath && Path.IsPathRooted(name))
                return File.OpenRead(name);

            if (allowPath && hasSeparator)
            {
                string relativePath = name.Replace('\\', Path.DirectorySeparatorChar);
                return File.OpenRead(Path.Combine(AssetPath ?? string.Empty, relativePath));
            }

            // 人机卡组与对话（Decks/Dialogs）默认直读 APK assets（data/windbot/<directory>/<name>），
            // 不再依赖 files/ygocore/windbot 下的本地副本；未提供 AssetManager 时退回旧文件系统查找
            if (AndroidAssets.IsReady)
                return AndroidAssets.OpenWindbotFile(directory, name);

            string folder = string.IsNullOrEmpty(AssetPath) ? directory : Path.Combine(AssetPath, "windbot", directory);
            return File.OpenRead(Path.Combine(folder, name));
        }
    }
}
