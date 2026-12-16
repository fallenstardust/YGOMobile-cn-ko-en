using System.Collections;
using System.Collections.Generic;

namespace System.Configuration
{
    /// <summary>
    /// Android NativeAOT 下不存在 .NET Framework 的 System.Configuration 程序集，
    /// 但上游 windbot/Config.cs 的 Priority 3 分支需要 `ConfigurationManager.AppSettings`
    /// 来读 WindBot.exe.config。APK 里根本没有这类文件，本 shim 把 AppSettings 实现成
    /// 一个永远为空的集合即可让上游源码在 Android 侧继续按原样编译：
    ///   foreach (string key in ConfigurationManager.AppSettings) { ... }
    ///   _fields.Add(..., ConfigurationManager.AppSettings[key]);
    /// 与 AndroidProgram 里 ServerMode 字段同一思路：Android 覆盖层不动 windbot 源码
    /// 也能通过编译，且语义与桌面版“没 exe.config 时 for 循环不进入”一致。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    internal static class ConfigurationManager
    {
        public static AppSettingsSection AppSettings { get; } = AppSettingsSection.Empty;
    }

    /// <summary>
    /// 空 AppSettings：枚举返回零个 string，索引器恒返回 null；上游 Config.Load 的
    /// Priority 3 for 循环不会进入 body，与桌面版“没有 exe.config 时行为一致”
    /// </summary>
    internal sealed class AppSettingsSection : IEnumerable<string>
    {
        internal static readonly AppSettingsSection Empty = new AppSettingsSection();
        private AppSettingsSection() { }

        public string this[string key] => null;

        public IEnumerator<string> GetEnumerator() => ((IEnumerable<string>)new string[0]).GetEnumerator();

        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    }
}
