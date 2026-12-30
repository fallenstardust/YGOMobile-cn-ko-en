// AndroidNamedCardsManager.cs — 替换上游 YGOSharp.OCGWrapper/NamedCardsManager.cs
// 卡表由 Java 读库编码快照推送（格式见 ocgcore/CardSnapshot.java），完整构建新字典后原子替换引用并做代次防旧盖新。
using System;
using System.Buffers.Binary;
using System.Collections.Generic;
using System.Data;
using System.Linq;
using System.Text;
using System.Threading;

namespace YGOSharp.OCGWrapper
{
    public static class NamedCardsManager
    {
        private const uint Magic = 0x44434759;
        private const int Version = 1;
        private const int HeaderSize = 28;
        private const int RecordSize = 64;
        // IDataRecord 列 0..9 对应的快照记录内字节偏移（列 3 为 64 位 setcode 单独读取）
        private static readonly int[] Int32Offsets = { 0, 4, 8, -1, 12, 24, 28, 32, 36, 40 };

        private static volatile Dictionary<int, NamedCard> _cards;
        private static int _appliedGeneration;

        internal static NamedCard GetCard(int id)
        {
            return _cards != null && _cards.TryGetValue(id, out NamedCard card) ? card : null;
        }

        public static IList<NamedCard> GetAllCards()
        {
            return _cards?.Values.ToList() ?? new List<NamedCard>();
        }

        public static int GetAppliedGeneration()
        {
            return Volatile.Read(ref _appliedGeneration);
        }

        // 解析 Java 卡快照并原子换表；格式损坏抛异常且不影响当前在用的卡表，旧代次直接忽略
        public static void UpdateFromSnapshot(byte[] data)
        {
            if (data == null || data.Length < HeaderSize)
                throw new ArgumentException("Snapshot is too small.", nameof(data));
            if (BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(0, 4)) != Magic)
                throw new ArgumentException("Snapshot magic mismatch.", nameof(data));
            ushort version = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(4, 2));
            ushort headerSize = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(6, 2));
            uint generation = BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(8, 4));
            uint count = BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(12, 4));
            uint recordSize = BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(16, 4));
            uint poolOffset = BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(20, 4));
            uint poolBytes = BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(24, 4));
            if (version != Version || headerSize != HeaderSize || recordSize != RecordSize)
                throw new ArgumentException("Unsupported snapshot version/layout.", nameof(data));
            if (count == 0 || count > 1000000
                || (ulong)poolOffset != HeaderSize + (ulong)count * RecordSize
                || (ulong)poolOffset + poolBytes > (ulong)data.Length)
                throw new ArgumentException("Invalid snapshot bounds.", nameof(data));

            var next = new Dictionary<int, NamedCard>((int)count);
            for (uint i = 0; i < count; i++)
            {
                int recordOffset = HeaderSize + (int)i * RecordSize;
                uint nameOff = ReadUInt32(data, recordOffset + 48);
                uint nameLen = ReadUInt32(data, recordOffset + 52);
                uint descOff = ReadUInt32(data, recordOffset + 56);
                uint descLen = ReadUInt32(data, recordOffset + 60);
                if ((ulong)nameOff + nameLen > poolBytes || (ulong)descOff + descLen > poolBytes)
                    throw new ArgumentException("Snapshot string offset out of pool.", nameof(data));

                string name = Encoding.UTF8.GetString(data, (int)poolOffset + (int)nameOff, (int)nameLen);
                string desc = Encoding.UTF8.GetString(data, (int)poolOffset + (int)descOff, (int)descLen);
                var card = new NamedCard(new SnapshotRecord(data, recordOffset, name, desc));
                next[card.Id] = card;
            }

            lock (_syncRoot)
            {
                if (generation <= (uint)Volatile.Read(ref _appliedGeneration))
                    return;
                _cards = next;
                Volatile.Write(ref _appliedGeneration, unchecked((int)generation));
            }
        }

        private static readonly object _syncRoot = new object();

        private static uint ReadUInt32(byte[] data, int offset)
        {
            return BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(offset, 4));
        }

        // 把一条 64B 记录适配成上游 NamedCard/Cards 构造器读取的 12 列 IDataRecord
        private sealed class SnapshotRecord : IDataRecord
        {
            private readonly int[] _values;
            private readonly long _setcode;
            private readonly string _name;
            private readonly string _desc;

            internal SnapshotRecord(byte[] data, int offset, string name, string desc)
            {
                _values = new int[10];
                for (int col = 0; col < _values.Length; col++)
                {
                    int off = Int32Offsets[col];
                    if (off >= 0)
                        _values[col] = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(offset + off, 4));
                }
                _setcode = BinaryPrimitives.ReadInt64LittleEndian(data.AsSpan(offset + 16, 8));
                _name = name;
                _desc = desc;
            }

            public int FieldCount => 12;
            public int Depth => 0;
            public bool IsClosed => false;
            public int RecordsAffected => 0;
            public object this[int i] => GetValue(i);
            public object this[string name] => throw new NotSupportedException();

            public int GetInt32(int i) => _values[i];
            public long GetInt64(int i) => i == 3 ? _setcode : _values[i];
            public string GetString(int i) => i == 10 ? _name : _desc;
            public object GetValue(int i) => i == 3 ? _setcode : (i >= 0 && i < 10 ? _values[i] : (object)GetString(i));
            public int GetValues(object[] values)
            {
                int n = Math.Min(values.Length, FieldCount);
                for (int i = 0; i < n; i++)
                    values[i] = GetValue(i);
                return n;
            }

            public bool IsDBNull(int i) => false;
            public bool GetBoolean(int i) => GetInt32(i) != 0;
            public byte GetByte(int i) => (byte)GetInt32(i);
            public char GetChar(int i) => (char)GetInt32(i);
            public short GetInt16(int i) => (short)GetInt32(i);
            public float GetFloat(int i) => GetInt32(i);
            public double GetDouble(int i) => GetInt64(i);
            public decimal GetDecimal(int i) => GetInt32(i);
            public DateTime GetDateTime(int i) => throw new NotSupportedException();
            public Guid GetGuid(int i) => throw new NotSupportedException();
            public Type GetFieldType(int i) => i == 3 ? typeof(long) : (i >= 10 ? typeof(string) : typeof(int));
            public string GetDataTypeName(int i) => GetFieldType(i).Name;
            public string GetName(int i) => i.ToString();
            public int GetOrdinal(string name) => throw new NotSupportedException();
            public long GetBytes(int i, long fieldOffset, byte[] buffer, int bufferOffset, int length) => throw new NotSupportedException();
            public long GetChars(int i, long fieldOffset, char[] buffer, int bufferOffset, int length) => throw new NotSupportedException();
            public IDataReader GetData(int i) => throw new NotSupportedException();
            public bool NextResult() => false;
            public bool Read() => false;
        }
    }
}
