using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace WindBot
{
    /// <summary>
    /// Android APK assets 直读层：通过 NDK libandroid 的 AAssetManager 读取
    /// assets 内的人机卡组（data/windbot/Decks）与对话（data/windbot/Dialogs），
    /// 不再依赖 files/ygocore/windbot 下的本地副本。
    /// <para>
    /// 标准库 Game/AI/Dialogs.cs 要求 Program.ReadFile 返回 FileStream，因此读出资产字节后
    /// 写入匿名文件描述符（API 30+ 用 memfd_create，更低版本退回 cache 目录中创建后立即 unlink 的
    /// 临时文件），再包装成只读 FileStream 交付。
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
        private static string _cacheDir;
        private static bool _memfdMissing;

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

        [DllImport("libc.so", EntryPoint = "memfd_create")]
        private static extern int MemfdCreate(byte* name, uint flags);

        [DllImport("libc.so", EntryPoint = "mkstemp")]
        private static extern int MkStemp(byte* template);

        [DllImport("libc.so", EntryPoint = "unlink")]
        private static extern int Unlink(byte* path);

        [DllImport("libc.so", EntryPoint = "write")]
        private static extern nint WriteFd(int fd, byte* buffer, nuint count);

        [DllImport("libc.so", EntryPoint = "lseek")]
        private static extern long LSeek(int fd, long offset, int whence);

        [DllImport("libc.so", EntryPoint = "close")]
        private static extern int CloseFd(int fd);

        /// <summary>初始化并保存进程级 AAssetManager（由 AndroidEntry.InitAndroid 调用）。</summary>
        public static void Init(IntPtr env, IntPtr assetManager, string cacheDir)
        {
            _cacheDir = cacheDir;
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
        public static FileStream OpenWindbotFile(string directory, string filename)
        {
            return OpenAssetAsFileStream(WindbotAssetDir + "/" + directory + "/" + filename);
        }

        /// <summary>读取 Java 虚拟路径对应的 assets 文件</summary>
        public static FileStream OpenVirtualPath(string virtualPath)
        {
            return OpenAssetAsFileStream(virtualPath.Substring(VirtualPrefix.Length));
        }

        private static FileStream OpenAssetAsFileStream(string assetPath)
        {
            byte[] data = ReadAllBytes(assetPath);
            return CreateAnonymousFileStream(data);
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

        private static FileStream CreateAnonymousFileStream(byte[] data)
        {
            int fd = CreateAnonymousFd();
            try
            {
                WriteAll(fd, data);
                if (LSeek(fd, 0, 0) < 0)
                    throw new IOException("lseek anonymous asset fd failed");
            }
            catch
            {
                CloseFd(fd);
                throw;
            }

            // 句柄所有权转移给 SafeFileHandle/FileStream，由流关闭时一并 close(fd)
            var handle = new SafeFileHandle((IntPtr)fd, ownsHandle: true);
            try
            {
                var stream = new FileStream(handle, FileAccess.Read, 4096, false);
                try
                {
                    stream.Seek(0, SeekOrigin.Begin);
                }
                catch
                {
                    stream.Dispose();
                    throw;
                }
                return stream;
            }
            catch
            {
                handle.Dispose();
                throw;
            }
        }

        private static void WriteAll(int fd, byte[] data)
        {
            int offset = 0;
            fixed (byte* ptr = data)
            {
                while (offset < data.Length)
                {
                    nint written = WriteFd(fd, ptr + offset, (nuint)(data.Length - offset));
                    if (written <= 0)
                        throw new IOException("write anonymous asset fd failed: " + written);
                    offset += (int)written;
                }
            }
        }

        private static int CreateAnonymousFd()
        {
            if (!_memfdMissing)
            {
                try
                {
                    byte[] name = Encoding.UTF8.GetBytes("windbot-asset\0");
                    fixed (byte* ptr = name)
                    {
                        int fd = MemfdCreate(ptr, 0);
                        if (fd >= 0)
                            return fd;
                    }
                }
                catch (Exception ex)
                {
                    // Android 10 以下 bionic 没有 memfd_create 符号（EntryPointNotFoundException），
                    // 之后统一退回 cache 目录中创建后立即 unlink 的匿名临时文件
                    _memfdMissing = true;
                    Logger.WriteLine("AndroidAssets: memfd_create unavailable (" + ex.GetType().Name
                        + "), fallback to unlinked temp file.");
                }
            }
            return CreateUnlinkedTempFd();
        }

        private static int CreateUnlinkedTempFd()
        {
            if (string.IsNullOrEmpty(_cacheDir))
                throw new IOException("cacheDir unavailable for windbot asset file");

            string templatePath = Path.Combine(_cacheDir, "wb_XXXXXX");
            byte[] bytes = Encoding.UTF8.GetBytes(templatePath + "\0");
            fixed (byte* ptr = bytes)
            {
                int fd = MkStemp(ptr);
                if (fd < 0)
                    throw new IOException("mkstemp failed for windbot asset file: " + templatePath);
                // 立即 unlink：进程异常退出也不会在 cache 目录留下临时文件
                Unlink(ptr);
                return fd;
            }
        }
    }
}
