using System;
using System.Runtime.InteropServices;
using System.Text;

namespace WindBot
{
    /// <summary>
    /// JNI 入口：由 cn.garymb.ygomobile.windbot.WindBotNative 的 native 方法调用。
    /// 参数统一用 UTF-8 字节数组传递（Java 侧追加 NUL），避免 JNI Modified UTF-8 对
    /// 非 BMP 字符（如 emoji 卡组名）的编码差异。
    /// 该文件属于 YGOMobile，不属于 windbot 标准库。
    /// </summary>
    internal static unsafe class JniExports
    {
        private const string JavaPrefix = "Java_cn_garymb_ygomobile_windbot_WindBotNative_";

        [UnmanagedCallersOnly(EntryPoint = JavaPrefix + "initAndroid0")]
        public static int InitAndroid0(IntPtr env, IntPtr clazz, IntPtr assetPath, IntPtr databasePath, IntPtr confPath,
            IntPtr cacheDir, IntPtr assetManager)
        {
            try
            {
                AndroidEntry.InitAndroid(env, assetManager,
                    Jni.ReadUtf8(env, assetPath),
                    Jni.ReadUtf8(env, databasePath),
                    Jni.ReadUtf8(env, confPath),
                    Jni.ReadUtf8(env, cacheDir));
                return 0;
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("JNI WindBot.initAndroid failed", ex);
                return 1;
            }
        }

        [UnmanagedCallersOnly(EntryPoint = JavaPrefix + "runAndroid0")]
        public static void RunAndroid0(IntPtr env, IntPtr clazz, IntPtr args)
        {
            try
            {
                AndroidEntry.RunAndroid(Jni.ReadUtf8(env, args));
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("JNI WindBot.runAndroid failed", ex);
            }
        }
    }

    /// <summary>
    /// 最小 JNI 辅助：只读取 jbyte[]，函数表索引取自 NDK jni.h 的 JNINativeInterface。
    /// </summary>
    internal static unsafe class Jni
    {
        // JNINativeInterface 函数指针表索引（含 reserved0-3，NDK r29 jni.h）
        private const int IndexExceptionClear = 17;
        private const int IndexGetArrayLength = 171;
        private const int IndexGetByteArrayRegion = 200;
        private const int IndexExceptionCheck = 228;

        public static string ReadUtf8(IntPtr env, IntPtr javaBytes)
        {
            if (env == IntPtr.Zero || javaBytes == IntPtr.Zero)
                return null;

            nint* table = *(nint**)env;
            var exceptionCheck = (delegate* unmanaged<IntPtr, byte>)table[IndexExceptionCheck];
            if (exceptionCheck(env) != 0)
                return null;

            var getArrayLength = (delegate* unmanaged<IntPtr, IntPtr, int>)table[IndexGetArrayLength];
            int length = getArrayLength(env, javaBytes);
            if (length <= 0)
                return string.Empty;

            byte[] buffer = new byte[length];
            fixed (byte* bufferPtr = buffer)
            {
                var getByteArrayRegion =
                    (delegate* unmanaged<IntPtr, IntPtr, int, int, byte*, void>)table[IndexGetByteArrayRegion];
                getByteArrayRegion(env, javaBytes, 0, length, bufferPtr);
            }

            if (exceptionCheck(env) != 0)
            {
                var exceptionClear = (delegate* unmanaged<IntPtr, void>)table[IndexExceptionClear];
                exceptionClear(env);
                return null;
            }

            int end = length;
            while (end > 0 && buffer[end - 1] == 0)
                end--;
            return Encoding.UTF8.GetString(buffer, 0, end);
        }
    }
}
