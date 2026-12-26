using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Reflection;
using System.Text;

namespace System.Web.Script.Serialization
{
    /// <summary>
    /// Android 版 System.Web.Script.Serialization 兼容层。
    /// windbot 标准库的 DuelLogger / DuelLogWriter 使用了 .NET Framework 专有的
    /// JavaScriptSerializer 与 JavaScriptConverter；.NET 10（NativeAOT）没有 System.Web.Extensions，
    /// 这里只实现结构化日志实际用到的序列化子集，避免修改 windbot 标准库。
    /// 该文件属于 YGOMobile 的 Android 覆盖层，不属于 windbot 标准库。
    /// </summary>
    public abstract class JavaScriptConverter
    {
        public abstract IEnumerable<Type> SupportedTypes { get; }

        public abstract object Deserialize(IDictionary<string, object> dictionary, Type type, JavaScriptSerializer serializer);

        public abstract IDictionary<string, object> Serialize(object obj, JavaScriptSerializer serializer);
    }

    public class JavaScriptSerializer
    {
        private readonly List<JavaScriptConverter> converters = new List<JavaScriptConverter>();
        private readonly Dictionary<Type, JavaScriptConverter> converterCache = new Dictionary<Type, JavaScriptConverter>();

        // 与 .NET Framework 默认值保持一致
        public int MaxJsonLength { get; set; } = 2097152;

        public int RecursionLimit { get; set; } = 100;

        public void RegisterConverters(IEnumerable<JavaScriptConverter> converters)
        {
            if (converters == null)
                throw new ArgumentNullException(nameof(converters));
            foreach (JavaScriptConverter converter in converters)
            {
                if (converter != null)
                    this.converters.Add(converter);
            }
            converterCache.Clear();
        }

        public string Serialize(object obj)
        {
            var builder = new StringBuilder();
            Serialize(obj, builder);
            return builder.ToString();
        }

        public void Serialize(object obj, StringBuilder output)
        {
            if (output == null)
                throw new ArgumentNullException(nameof(output));
            // 只统计本次写入的长度：DuelLogWriter 会把短片段反复追加到同一个 StringBuilder，
            // 总长度由它自己的 Finish() 按 MaxJsonLength 校验。
            int start = output.Length;
            WriteValue(obj, output, 0, new HashSet<object>(ReferenceEqualityComparer.Instance));
            if (output.Length - start > MaxJsonLength)
                throw new ArgumentException("The JSON data exceeds MaxJsonLength.");
        }

        private void WriteValue(object value, StringBuilder output, int depth, HashSet<object> visiting)
        {
            if (value == null)
            {
                output.Append("null");
                return;
            }
            if (depth > RecursionLimit)
                throw new ArgumentException("RecursionLimit exceeded while serializing JSON.");

            Type type = value.GetType();

            if (type == typeof(string))
            {
                WriteString((string)value, output);
                return;
            }
            if (type == typeof(char))
            {
                WriteString(value.ToString(), output);
                return;
            }
            if (value is bool)
            {
                output.Append((bool)value ? "true" : "false");
                return;
            }
            if (type.IsEnum)
            {
                // JavaScriptSerializer 把枚举序列化为底层整数
                object raw = Convert.ChangeType(value, Enum.GetUnderlyingType(type), CultureInfo.InvariantCulture);
                output.Append(Convert.ToString(raw, CultureInfo.InvariantCulture));
                return;
            }
            if (IsNumber(value))
            {
                WriteNumber(value, output);
                return;
            }

            JavaScriptConverter converter = ResolveConverter(type);
            if (converter != null)
            {
                WriteValue(converter.Serialize(value, this), output, depth + 1, visiting);
                return;
            }

            // 值类型不可能形成环，只跟踪引用类型
            bool track = !type.IsValueType;
            if (track && !visiting.Add(value))
                throw new ArgumentException("A circular reference was detected while serializing an object of type '" + type.FullName + "'.");
            try
            {
                var objectDictionary = value as IDictionary<string, object>;
                if (objectDictionary != null)
                {
                    WriteStringDictionary(objectDictionary, output, depth, visiting);
                    return;
                }
                var dictionary = value as IDictionary;
                if (dictionary != null)
                {
                    WriteDictionary(dictionary, output, depth, visiting);
                    return;
                }
                var enumerable = value as IEnumerable;
                if (enumerable != null)
                {
                    WriteArray(enumerable, output, depth, visiting);
                    return;
                }
                WriteObject(value, type, output, depth, visiting);
            }
            finally
            {
                if (track)
                    visiting.Remove(value);
            }
        }

        private JavaScriptConverter ResolveConverter(Type type)
        {
            JavaScriptConverter converter;
            if (converterCache.TryGetValue(type, out converter))
                return converter;
            converter = null;
            for (int i = 0; i < converters.Count && converter == null; i++)
            {
                IEnumerable<Type> supportedTypes = converters[i].SupportedTypes;
                if (supportedTypes == null)
                    continue;
                foreach (Type supported in supportedTypes)
                {
                    if (supported != null && supported.IsAssignableFrom(type))
                    {
                        converter = converters[i];
                        break;
                    }
                }
            }
            converterCache[type] = converter;
            return converter;
        }

        private void WriteStringDictionary(IDictionary<string, object> dictionary, StringBuilder output, int depth, HashSet<object> visiting)
        {
            output.Append('{');
            bool first = true;
            foreach (KeyValuePair<string, object> entry in dictionary)
            {
                if (!first) output.Append(',');
                first = false;
                WriteString(entry.Key ?? string.Empty, output);
                output.Append(':');
                WriteValue(entry.Value, output, depth + 1, visiting);
            }
            output.Append('}');
        }

        private void WriteDictionary(IDictionary dictionary, StringBuilder output, int depth, HashSet<object> visiting)
        {
            output.Append('{');
            bool first = true;
            foreach (DictionaryEntry entry in dictionary)
            {
                if (!first) output.Append(',');
                first = false;
                string key = entry.Key == null ? string.Empty : Convert.ToString(entry.Key, CultureInfo.InvariantCulture);
                WriteString(key, output);
                output.Append(':');
                WriteValue(entry.Value, output, depth + 1, visiting);
            }
            output.Append('}');
        }

        private void WriteArray(IEnumerable enumerable, StringBuilder output, int depth, HashSet<object> visiting)
        {
            output.Append('[');
            bool first = true;
            foreach (object item in enumerable)
            {
                if (!first) output.Append(',');
                first = false;
                WriteValue(item, output, depth + 1, visiting);
            }
            output.Append(']');
        }

        private void WriteObject(object value, Type type, StringBuilder output, int depth, HashSet<object> visiting)
        {
            output.Append('{');
            PropertyInfo[] properties = type.GetProperties(BindingFlags.Instance | BindingFlags.Public);
            bool first = true;
            for (int i = 0; i < properties.Length; i++)
            {
                PropertyInfo property = properties[i];
                if (!property.CanRead || property.GetIndexParameters().Length != 0)
                    continue;
                if (!first) output.Append(',');
                first = false;
                WriteString(property.Name, output);
                output.Append(':');
                object propertyValue;
                try
                {
                    propertyValue = property.GetValue(value, null);
                }
                catch (Exception)
                {
                    // 单个属性读取失败不废掉整局日志
                    propertyValue = null;
                }
                WriteValue(propertyValue, output, depth + 1, visiting);
            }
            output.Append('}');
        }

        private static bool IsNumber(object value)
        {
            return value is int || value is long || value is uint || value is ulong
                || value is short || value is ushort || value is byte || value is sbyte
                || value is float || value is double || value is decimal;
        }

        private static void WriteNumber(object value, StringBuilder output)
        {
            if (value is float)
                output.Append(((float)value).ToString("R", CultureInfo.InvariantCulture));
            else if (value is double)
                output.Append(((double)value).ToString("R", CultureInfo.InvariantCulture));
            else if (value is decimal)
                output.Append(((decimal)value).ToString(CultureInfo.InvariantCulture));
            else
                output.Append(((IFormattable)value).ToString(null, CultureInfo.InvariantCulture));
        }

        private static void WriteString(string value, StringBuilder output)
        {
            output.Append('"');
            for (int i = 0; i < value.Length; i++)
            {
                char c = value[i];
                switch (c)
                {
                    case '"': output.Append("\\\""); break;
                    case '\\': output.Append("\\\\"); break;
                    case '\b': output.Append("\\b"); break;
                    case '\f': output.Append("\\f"); break;
                    case '\n': output.Append("\\n"); break;
                    case '\r': output.Append("\\r"); break;
                    case '\t': output.Append("\\t"); break;
                    default:
                        if (c < ' ')
                        {
                            output.Append("\\u");
                            output.Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                        }
                        else
                        {
                            output.Append(c);
                        }
                        break;
                }
            }
            output.Append('"');
        }
    }
}
