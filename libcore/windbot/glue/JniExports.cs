using System;
using System.Runtime.InteropServices;
using System.Text;
using YGOSharp.OCGWrapper;

namespace WindBot
{
    // JNI 入口：供 cn.garymb.ygomobile.windbot.WindBotNative 调用；字符串以 UTF-8+NUL 传入，卡表快照原样读取不裁剪尾部 0。
    internal static unsafe class JniExports
    {
        private const string JavaPrefix = "Java_cn_garymb_ygomobile_windbot_WindBotNative_";

        [UnmanagedCallersOnly(EntryPoint = JavaPrefix + "initAndroid0")]
        public static int InitAndroid0(IntPtr env, IntPtr clazz, IntPtr assetPath, IntPtr confPath,
            IntPtr assetManager)
        {
            try
            {
                return AndroidEntry.InitAndroid(env, assetManager,
                    Jni.ReadUtf8(env, assetPath),
                    Jni.ReadUtf8(env, confPath));
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("JNI WindBot.initAndroid failed", ex);
                return 1;
            }
        }

        [UnmanagedCallersOnly(EntryPoint = JavaPrefix + "updateCards0")]
        public static int UpdateCards0(IntPtr env, IntPtr clazz, IntPtr data)
        {
            try
            {
                byte[] snapshot = Jni.ReadBytes(env, data);
                if (snapshot == null)
                    return 1;
                return AndroidEntry.UpdateCards(snapshot);
            }
            catch (Exception ex)
            {
                Logger.WriteErrorLine("JNI WindBot.updateCards failed", ex);
                return 1;
            }
        }

        [UnmanagedCallersOnly(EntryPoint = JavaPrefix + "getCardGeneration0")]
        public static int GetCardGeneration0(IntPtr env, IntPtr clazz)
        {
            return NamedCardsManager.GetAppliedGeneration();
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

    // 最小 JNI 辅助：只读取 jbyte[]，函数表索引取自 NDK jni.h 的 JNINativeInterface（含 reserved0-3，r29）。
    internal static unsafe class Jni
    {
        private const int IndexExceptionClear = 17;
        private const int IndexGetArrayLength = 171;
        private const int IndexGetByteArrayRegion = 200;
        private const int IndexExceptionCheck = 228;

        public static string ReadUtf8(IntPtr env, IntPtr javaBytes)
        {
            byte[] buffer = ReadBytes(env, javaBytes);
            if (buffer == null)
                return null;
            int end = buffer.Length;
            while (end > 0 && buffer[end - 1] == 0)
                end--;
            return Encoding.UTF8.GetString(buffer, 0, end);
        }

        public static byte[] ReadBytes(IntPtr env, IntPtr javaBytes)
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
                return Array.Empty<byte>();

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
            return buffer;
        }
    }
}
