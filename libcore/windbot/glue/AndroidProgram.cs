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
        internal static Random Rand;
        internal static bool ServerMode;
        // Android 资源根目录；为空时按桌面端相对路径查找
        internal static string AssetPath;

        public static void InitDatas(string databasePath)
        {
            Rand = new Random();
            DecksManager.Init();
            string absolutePath = Path.GetFullPath(databasePath);
            if (!File.Exists(absolutePath))
                // 与上游相同的兜底顺序（windbot 放在 ygopro / ygopro2 子目录时）
                absolutePath = Path.GetFullPath("../" + databasePath);
            if (!File.Exists(absolutePath))
                absolutePath = Path.GetFullPath("../cdb/" + databasePath);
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

        public static FileStream ReadFile(string directory, string filename, string extension)
        {
            string tryfilename = filename + "." + extension;
            if (!string.IsNullOrEmpty(AssetPath))
            {
                // Android：资源布局为 <资源根>/windbot/<目录>/<文件>，与 libWindBot 的 AssetPath 行为一致
                string assetPath = Path.Combine(AssetPath, "windbot", directory, tryfilename);
                if (!File.Exists(assetPath))
                    assetPath = filename;
                if (!File.Exists(assetPath))
                    assetPath = Path.Combine(AssetPath, filename);
                if (!File.Exists(assetPath))
                    assetPath = Path.Combine(AssetPath, "deck", filename);
                if (!File.Exists(assetPath))
                    assetPath = Path.Combine(AssetPath, tryfilename);
                if (!File.Exists(assetPath))
                    assetPath = Path.Combine(AssetPath, "deck", tryfilename);
                return new FileStream(assetPath, FileMode.Open, FileAccess.Read);
            }
            string fullpath = Path.Combine(directory, tryfilename);
            if (!File.Exists(fullpath))
                fullpath = filename;
            if (!File.Exists(fullpath))
                fullpath = Path.Combine("../", filename);
            if (!File.Exists(fullpath))
                fullpath = Path.Combine("../deck/", filename);
            if (!File.Exists(fullpath))
                fullpath = Path.Combine("../", tryfilename);
            if (!File.Exists(fullpath))
                fullpath = Path.Combine("../deck/", tryfilename);
            return new FileStream(fullpath, FileMode.Open, FileAccess.Read);
        }
    }
}
