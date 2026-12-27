package dev.aurelia.builder;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight, bounded, GZIP-aware pure-Java binary NBT reader.
 * Enforces a hard decompressed byte limit ({@value #MAX_DECOMPRESSED_BYTES} bytes) and nesting depth
 * limit ({@value #MAX_DEPTH}) to stay safe against malformed/malicious uploads without external dependencies.
 */
public final class PureNbtReader {

    public static final int MAX_DECOMPRESSED_BYTES = 32 * 1024 * 1024;
    public static final int MAX_DEPTH = 64;
    private static final int MAX_LIST_ELEMENTS = 4_000_000;
    private static final int MAX_ARRAY_BYTES = 16 * 1024 * 1024;

    public static final int TAG_END = 0;
    public static final int TAG_BYTE = 1;
    public static final int TAG_SHORT = 2;
    public static final int TAG_INT = 3;
    public static final int TAG_LONG = 4;
    public static final int TAG_FLOAT = 5;
    public static final int TAG_DOUBLE = 6;
    public static final int TAG_BYTE_ARRAY = 7;
    public static final int TAG_STRING = 8;
    public static final int TAG_LIST = 9;
    public static final int TAG_COMPOUND = 10;
    public static final int TAG_INT_ARRAY = 11;
    public static final int TAG_LONG_ARRAY = 12;

    private PureNbtReader() {
    }

    public static NbtCompound read(byte[] data) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("Empty NBT input");
        }
        try (InputStream raw = new ByteArrayInputStream(data)) {
            return read(raw);
        }
    }

    public static NbtCompound read(InputStream input) throws IOException {
        BufferedInputStream buffered = new BufferedInputStream(input);
        buffered.mark(2);
        int b0 = buffered.read();
        int b1 = buffered.read();
        buffered.reset();

        InputStream stream = (b0 == 0x1F && b1 == 0x8B)
                ? new GZIPInputStream(buffered)
                : buffered;

        try (BoundedInputStream bounded = new BoundedInputStream(stream, MAX_DECOMPRESSED_BYTES);
             DataInputStream in = new DataInputStream(bounded)) {
            int rootType = in.readUnsignedByte();
            if (rootType != TAG_COMPOUND) {
                throw new IOException("Expected root TAG_Compound (10), got tag type " + rootType);
            }
            // Root name (unused, may be empty)
            readString(in);
            return readCompound(in, 0);
        }
    }

    private static Object readPayload(DataInputStream in, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("NBT nesting depth exceeded limit " + MAX_DEPTH);
        }
        return switch (type) {
            case TAG_BYTE -> in.readByte();
            case TAG_SHORT -> in.readShort();
            case TAG_INT -> in.readInt();
            case TAG_LONG -> in.readLong();
            case TAG_FLOAT -> in.readFloat();
            case TAG_DOUBLE -> in.readDouble();
            case TAG_BYTE_ARRAY -> readByteArray(in);
            case TAG_STRING -> readString(in);
            case TAG_LIST -> readList(in, depth + 1);
            case TAG_COMPOUND -> readCompound(in, depth + 1);
            case TAG_INT_ARRAY -> readIntArray(in);
            case TAG_LONG_ARRAY -> readLongArray(in);
            default -> throw new IOException("Unknown NBT tag type: " + type);
        };
    }

    private static NbtCompound readCompound(DataInputStream in, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("NBT nesting depth exceeded limit " + MAX_DEPTH);
        }
        Map<String, Object> entries = new LinkedHashMap<>();
        while (true) {
            int type = in.readUnsignedByte();
            if (type == TAG_END) {
                break;
            }
            String name = readString(in);
            Object payload = readPayload(in, type, depth);
            entries.put(name, payload);
        }
        return new NbtCompound(entries);
    }

    private static List<Object> readList(DataInputStream in, int depth) throws IOException {
        int elemType = in.readUnsignedByte();
        int len = in.readInt();
        if (len < 0 || len > MAX_LIST_ELEMENTS) {
            throw new IOException("Invalid NBT list length: " + len);
        }
        List<Object> list = new ArrayList<>(Math.min(len, 1024));
        if (elemType == TAG_END && len > 0) {
            throw new IOException("Non-empty NBT list with TAG_End elements");
        }
        for (int i = 0; i < len; i++) {
            list.add(readPayload(in, elemType, depth));
        }
        return list;
    }

    private static byte[] readByteArray(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > MAX_ARRAY_BYTES) {
            throw new IOException("Invalid NBT byte array length: " + len);
        }
        byte[] arr = new byte[len];
        in.readFully(arr);
        return arr;
    }

    private static int[] readIntArray(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || (long) len * 4L > MAX_ARRAY_BYTES) {
            throw new IOException("Invalid NBT int array length: " + len);
        }
        int[] arr = new int[len];
        for (int i = 0; i < len; i++) {
            arr[i] = in.readInt();
        }
        return arr;
    }

    private static long[] readLongArray(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || (long) len * 8L > MAX_ARRAY_BYTES) {
            throw new IOException("Invalid NBT long array length: " + len);
        }
        long[] arr = new long[len];
        for (int i = 0; i < len; i++) {
            arr[i] = in.readLong();
        }
        return arr;
    }

    private static String readString(DataInputStream in) throws IOException {
        int byteLen = in.readUnsignedShort();
        byte[] raw = new byte[byteLen];
        in.readFully(raw);
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static final class BoundedInputStream extends InputStream {
        private final InputStream delegate;
        private final long maxBytes;
        private long readBytes = 0;

        BoundedInputStream(InputStream delegate, long maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        private void count(long n) throws IOException {
            if (n > 0) {
                readBytes += n;
                if (readBytes > maxBytes) {
                    throw new IOException("NBT decompressed stream exceeded limit " + maxBytes + " bytes");
                }
            }
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    public static final class NbtCompound {
        private final Map<String, Object> entries;

        public NbtCompound(Map<String, Object> entries) {
            this.entries = entries;
        }

        public boolean contains(String key) {
            return entries.containsKey(key);
        }

        public Object get(String key) {
            return entries.get(key);
        }

        public Map<String, Object> entries() {
            return entries;
        }

        public NbtCompound getCompound(String key) {
            Object v = entries.get(key);
            return v instanceof NbtCompound c ? c : null;
        }

        @SuppressWarnings("unchecked")
        public List<Object> getList(String key) {
            Object v = entries.get(key);
            return v instanceof List<?> l ? (List<Object>) l : List.of();
        }

        public String getString(String key, String fallback) {
            Object v = entries.get(key);
            return v instanceof String s ? s : fallback;
        }

        public int getInt(String key, int fallback) {
            Object v = entries.get(key);
            return v instanceof Number n ? n.intValue() : fallback;
        }

        public short getShort(String key, short fallback) {
            Object v = entries.get(key);
            return v instanceof Number n ? n.shortValue() : fallback;
        }

        public long getLong(String key, long fallback) {
            Object v = entries.get(key);
            return v instanceof Number n ? n.longValue() : fallback;
        }

        public byte[] getByteArray(String key) {
            Object v = entries.get(key);
            return v instanceof byte[] arr ? arr : new byte[0];
        }

        public int[] getIntArray(String key) {
            Object v = entries.get(key);
            return v instanceof int[] arr ? arr : new int[0];
        }

        public long[] getLongArray(String key) {
            Object v = entries.get(key);
            return v instanceof long[] arr ? arr : new long[0];
        }

        public NbtCompound requireCompound(String key) throws IOException {
            NbtCompound c = getCompound(key);
            if (c == null) {
                throw new EOFException("Missing required NBT compound key: " + key);
            }
            return c;
        }
    }
}
