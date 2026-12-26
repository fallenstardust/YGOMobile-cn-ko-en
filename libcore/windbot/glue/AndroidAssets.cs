using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace WindBot
{
    /// <summary>
    /// Android APK assets 直读层：通过 NDK libandroid 的 AAssetManager 读取
    /// assets 内的人机卡组（data/windbot/Decks）与对话（data/windbot/Dialogs），
    /// 不再依赖 files/ygocore/windbot 下的本地副本。
    /// <para>
    /// 上游 Program.ReadFile 已返回普通 Stream，读出资产字节后直接包装为只读 MemoryStream
    /// 交付，不再需要 memfd_create / 临时文件等 FileStream 构造手段。
    /// </para>
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    internal static unsafe class AndroidAssets
    {
        /// <summary>assets 内人机资源的相对目录</summary>
        private const string WindbotAssetDir = "data/windbot";

        /// <summary>Java 侧 DeckUtil.ASSET_PATH_PREFIX 的同值约定：/assets/ + assets 相对路径</summary>
        private const string VirtualPrefix = "/assets/";

        /// <summary>AASSET_MODE_BUFFER：允许一次性读完整份资产</summary>
        private const int AAssetModeBuffer = 3;

        private static IntPtr _manager;

        [DllImport("libandroid.so", EntryPoint = "AAssetManager_fromJava")]
        private static extern IntPtr FromJava(IntPtr env, IntPtr assetManager);

        [DllImport("libandroid.so", EntryPoint = "AAssetManager_open")]
        private static extern IntPtr OpenAsset(IntPtr mgr, byte* filename, int mode);

        [DllImport("libandroid.so", EntryPoint = "AAsset_getLength64")]
        private static extern long GetLength64(IntPtr asset);

        [DllImport("libandroid.so", EntryPoint = "AAsset_read")]
        private static extern int ReadAsset(IntPtr asset, byte* buffer, nuint count);

        [DllImport("libandroid.so", EntryPoint = "AAsset_close")]
        private static extern void CloseAsset(IntPtr asset);

        /// <summary>初始化并保存进程级 AAssetManager（由 AndroidEntry.InitAndroid 调用）。</summary>
        public static void Init(IntPtr env, IntPtr assetManager)
        {
            _manager = IntPtr.Zero;
            if (env == IntPtr.Zero || assetManager == IntPtr.Zero)
            {
                Logger.WriteLine("AndroidAssets: AssetManager unavailable, fallback to filesystem.");
                return;
            }
            try
            {
                _manager = FromJava(env, assetManager);
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("AndroidAssets: AAssetManager_fromJava failed", ex);
            }
            Logger.WriteLine(_manager != IntPtr.Zero
                ? "AndroidAssets: AssetManager ready, reading assets/" + WindbotAssetDir
                : "AndroidAssets: AAssetManager_fromJava returned null, fallback to filesystem.");
        }

        public static bool IsReady => _manager != IntPtr.Zero;

        /// <summary>是否为 Java 侧传入的 assets 虚拟路径（如 /assets/data/windbot/Decks/AI_BlueEyes.ydk）</summary>
        public static bool IsVirtualPath(string path)
        {
            return path != null && path.StartsWith(VirtualPrefix, StringComparison.Ordinal);
        }

        /// <summary>读取 assets/data/windbot/&lt;directory&gt;/&lt;filename&gt;</summary>
        public static Stream OpenWindbotFile(string directory, string filename)
        {
            return OpenAssetAsStream(WindbotAssetDir + "/" + directory + "/" + filename);
        }

        /// <summary>读取 Java 虚拟路径对应的 assets 文件</summary>
        public static Stream OpenVirtualPath(string virtualPath)
        {
            return OpenAssetAsStream(virtualPath.Substring(VirtualPrefix.Length));
        }

        private static Stream OpenAssetAsStream(string assetPath)
        {
            byte[] data = ReadAllBytes(assetPath);
            return new MemoryStream(data, writable: false);
        }

        private static byte[] ReadAllBytes(string assetPath)
        {
            if (_manager == IntPtr.Zero)
                throw new IOException("AssetManager unavailable: " + assetPath);

            byte[] nameBytes = Encoding.UTF8.GetBytes(assetPath + "\0");
            IntPtr asset;
            fixed (byte* namePtr = nameBytes)
            {
                asset = OpenAsset(_manager, namePtr, AAssetModeBuffer);
            }
            if (asset == IntPtr.Zero)
                throw new FileNotFoundException("Asset not found: " + assetPath, assetPath);

            try
            {
                long length = GetLength64(asset);
                if (length < 0)
                    throw new IOException("AAsset_getLength64 failed: " + assetPath);
                if (length > int.MaxValue)
                    throw new IOException("Asset too large: " + assetPath);

                byte[] data = new byte[(int)length];
                int offset = 0;
                fixed (byte* dataPtr = data)
                {
                    while (offset < data.Length)
                    {
                        int read = ReadAsset(asset, dataPtr + offset, (nuint)(data.Length - offset));
                        if (read < 0)
                            throw new IOException("AAsset_read failed: " + assetPath);
                        if (read == 0)
                            break;
                        offset += read;
                    }
                }
                if (offset != data.Length)
                    throw new IOException("AAsset_read truncated: " + assetPath);
                return data;
            }
            finally
            {
                CloseAsset(asset);
            }
        }
    }
}
