using System;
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

        // Android 不跑 windbot 自带的 Server.cs（csproj 已排除），但上游 GameBehavior.OnChat
        // 会判 Program.ServerMode 来决定是否写聊天日志；这里保留同名字段，默认 false，
        // JNI 入口如需自己控制可在启动前赋值，与上游 Program.cs 里的同名字段签名一致
        internal static bool ServerMode;

        // Android 资源根目录；为空时按桌面端相对路径查找
        internal static string AssetPath;

        public static void InitDatas(string databasePath)
        {
            DecksManager.Init();
            string absolutePath = Path.GetFullPath(databasePath);
            if (!File.Exists(absolutePath))
            {
                Logger.WriteErrorLine("Can't find cards database file.", null);
                throw new FileNotFoundException("Can't find cards database file: " + absolutePath);
            }
            NamedCardsManager.Init(absolutePath);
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

        public static FileStream ReadFile(string directory, string filename, string extension, bool allowPath = false)
        {
            if (string.IsNullOrWhiteSpace(filename) || (!allowPath && filename.IndexOfAny(new[] { '/', '\\', ':' }) >= 0))
                throw new FileNotFoundException("Invalid file name in " + directory + ".", filename);

            string name = filename.EndsWith("." + extension, StringComparison.OrdinalIgnoreCase)
                ? filename : filename + "." + extension;

            // Java 侧的人机卡组等 assets 虚拟路径（/assets/data/...）：经 AssetManager 直读 APK assets
            if (allowPath && AndroidAssets.IsVirtualPath(name))
            {
                if (!AndroidAssets.IsReady)
                    throw new FileNotFoundException("AssetManager not initialized for " + name, name);
                return AndroidAssets.OpenVirtualPath(name);
            }

            // 自选牌组可能来自 Java 传入的绝对路径，也可能是 menu_handler 传入的相对路径（如 ./deck/分类/卡组.ydk），后者以资源根目录为准。
            if (allowPath && Path.IsPathRooted(name))
                return File.OpenRead(name);

            if (allowPath && (name.Contains('/') || name.Contains('\\')))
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
