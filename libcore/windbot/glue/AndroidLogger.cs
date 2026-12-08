using System;
using System.Runtime.InteropServices;

namespace WindBot
{
    /// <summary>
    /// Android 版 Logger：替代标准库 Logger.cs。
    /// 标准库实现会设置桌面 Console 颜色（Android/Unix 下不受支持），
    /// 这里统一输出到 logcat（tag "WindBot"），API 与上游保持一致。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    public static class Logger
    {
        private static readonly object _syncRoot = new object();

        // 每个机器人实例由独立线程驱动，日志上下文必须按线程隔离（与上游一致）
        [ThreadStatic]
        private static Func<string> _contextProvider;

        private const string LogTag = "WindBot";
        private const int LogPriorityDebug = 3;
        private const int LogPriorityInfo = 4;
        private const int LogPriorityError = 6;

        [DllImport("liblog.so", EntryPoint = "__android_log_write", CallingConvention = CallingConvention.Cdecl)]
        private static extern int AndroidLogWrite(int priority, string tag, string text);

        public static void SetContext(Func<string> contextProvider)
        {
            _contextProvider = contextProvider;
        }

        public static void ClearContext()
        {
            _contextProvider = null;
        }

        private static string FormatMessage(string message)
        {
            return "[" + DateTime.Now.ToString("yy-MM-dd HH:mm:ss") + "] " + message;
        }

        private static void WriteAndroid(int priority, string message)
        {
            AndroidLogWrite(priority, LogTag, message);
        }

        public static void WriteLine(string message)
        {
            lock (_syncRoot)
                WriteAndroid(LogPriorityInfo, FormatMessage(message));
        }

        public static void DebugWriteLine(string message, bool printStackTrace = false)
        {
#if DEBUG
            lock (_syncRoot)
            {
                WriteAndroid(LogPriorityDebug, FormatMessage(message));
                if (printStackTrace)
                    WriteAndroid(LogPriorityDebug, new System.Diagnostics.StackTrace(1, true).ToString());
            }
#endif
        }

        public static void WriteErrorLine(string message)
        {
            WriteErrorLine(message, null, new System.Diagnostics.StackTrace(1, true).ToString());
        }

        public static void WriteErrorLine(string message, Exception exception)
        {
            WriteErrorLine(message, exception, null);
        }

        private static void WriteErrorLine(string message, Exception exception, string callStack)
        {
            lock (_syncRoot)
            {
                string context = _contextProvider?.Invoke();
                WriteAndroid(LogPriorityError, FormatMessage(message));
                if (!string.IsNullOrEmpty(context))
                    WriteAndroid(LogPriorityError, "Context: " + context);
                if (exception != null)
                    WriteAndroid(LogPriorityError, exception.ToString());
                else if (!string.IsNullOrEmpty(callStack))
                {
                    WriteAndroid(LogPriorityError, "Call stack:");
                    WriteAndroid(LogPriorityError, callStack);
                }
            }
        }
    }
}
