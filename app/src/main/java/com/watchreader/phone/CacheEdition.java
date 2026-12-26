package com.watchreader.phone;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

/** Index only successfully imported text. Old chapters survive eviction from the source cache. */
final class CacheEdition implements Closeable {
    private static final int MAGIC = 0x524e4301;
    private static final int LIMIT = 10000;
    private static final long MAX_BYTES = 128L << 20;
    private static final byte[] BREAK = {'\n', '\n'};
    private final File file, index, next;
    private final List<Entry> rows = new ArrayList<>();
    private final Set<String> sources = new HashSet<>();
    private final Set<Long> ids = new HashSet<>();
    private final int previous;
    private final byte[] buffer = new byte[65536];
    private File spool;
    private RandomAccessFile fresh;
    private long total;

    private static final class Entry {
        final String source;
        final long id, offset;
        final Integer order;
        final int length;
        final boolean added;
        Entry(String source, long id, Integer order, long offset, int length, boolean added) {
            this.source = source;
            this.id = id;
            this.order = order;
            this.offset = offset;
            this.length = length;
            this.added = added;
        }
    }

    CacheEdition(File file) throws IOException {
        this.file = file;
        index = new File(file.getPath() + ".chapters");
        next = new File(index.getPath() + ".next");
        if (file.exists()) {
            // A process may have exited between the two atomic renames.
            long checksum = checksum(file);
            if (matches(next, checksum)) move(next, index);
            if (!matches(index, checksum)) throw new IOException("本地书籍或索引已改变，已保留原文件");
            try (DataInputStream in = open(index)) {
                in.readInt();
                in.readLong();
                in.readLong();
                int count = in.readInt();
                if (count <= 0 || count > LIMIT) throw new IOException("章节数异常");
                for (int i = 0; i < count; i++) {
                    String name = in.readUTF();
                    long id = in.readLong();
                    Integer order = in.readBoolean() ? in.readInt() : null;
                    int length = in.readInt();
                    if (!sources.add(name) || (id > 0 && !ids.add(id)) || length <= 0)
                        throw new IOException("章节索引异常");
                    if (i != 0) total += BREAK.length;
                    rows.add(new Entry(name, id, order, total, length, false));
                    total += length;
                }
                if (total != file.length() || in.read() != -1) throw new IOException("章节索引不完整");
            }
        }
        previous = rows.size();
    }

    private static DataInputStream open(File path) throws IOException {
        return new DataInputStream(new BufferedInputStream(new FileInputStream(path)));
    }

    private long checksum(File src) throws IOException {
        if (src.length() > MAX_BYTES) throw new IOException("文件过大");
        CRC32 crc = new CRC32();
        try (InputStream in = new FileInputStream(src)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                check();
                crc.update(buffer, 0, n);
            }
        }
        return crc.getValue();
    }

    private boolean matches(File path, long checksum) throws IOException {
        if (!path.isFile() || path.length() < 24 || path.length() > 1024 * 1024) return false;
        try (DataInputStream in = open(path)) {
            return in.readInt() == MAGIC && in.readLong() == file.length() && in.readLong() == checksum;
        }
    }

    boolean imported(String source) { return sources.contains(source); }
    boolean hasChapter(long id) { return id > 0 && ids.contains(id); }
    int count() { return rows.size(); }
    int added() { return rows.size() - previous; }
    boolean ordered() {
        Set<Integer> orders = new HashSet<>();
        for (Entry row : rows) if (row.order == null || !orders.add(row.order)) return false;
        return true;
    }

    void add(String source, long id, Integer order, byte[] block) throws IOException {
        check();
        if (imported(source) || hasChapter(id)) return;
        if (rows.size() >= LIMIT || block.length == 0) throw new IOException("章节数量或内容异常");
        total += block.length + (rows.isEmpty() ? 0 : BREAK.length);
        if (total > MAX_BYTES) throw new IOException("书籍过大");
        if (fresh == null) {
            spool = File.createTempFile(".chapters-", ".part", file.getParentFile());
            fresh = new RandomAccessFile(spool, "rw");
        }
        rows.add(new Entry(source, id, order, fresh.getFilePointer(), block.length, true));
        fresh.write(block);
        sources.add(source);
        if (id > 0) ids.add(id);
    }

    void commit() throws IOException {
        check();
        if (added() == 0) return;
        if (total <= 512) throw new IOException("正文过短");
        rows.sort(Comparator.comparing(row -> row.order, Comparator.nullsLast(Integer::compareTo)));
        File temp = File.createTempFile(".edition-", ".part", file.getParentFile());
        CRC32 crc = new CRC32();
        boolean published = false;
        try {
            try (RandomAccessFile old = previous == 0 ? null : new RandomAccessFile(file, "r");
                 OutputStream out = new BufferedOutputStream(new CheckedOutputStream(new FileOutputStream(temp), crc))) {
                boolean first = true;
                for (Entry row : rows) {
                    if (!first) out.write(BREAK);
                    first = false;
                    RandomAccessFile input = row.added ? fresh : old;
                    input.seek(row.offset);
                    for (int left = row.length; left > 0;) {
                        check();
                        int n = Math.min(buffer.length, left);
                        input.readFully(buffer, 0, n);
                        out.write(buffer, 0, n);
                        left -= n;
                    }
                }
            }
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(next)))) {
                out.writeInt(MAGIC);
                out.writeLong(total);
                out.writeLong(crc.getValue());
                out.writeInt(rows.size());
                for (Entry row : rows) {
                    out.writeUTF(row.source);
                    out.writeLong(row.id);
                    out.writeBoolean(row.order != null);
                    if (row.order != null) out.writeInt(row.order);
                    out.writeInt(row.length);
                }
            }
            check();
            if (previous == 0 && file.exists()) throw new IOException("文件已存在");
            move(temp, file);
            published = true;
            move(next, index);
        } finally {
            temp.delete();
            if (!published) next.delete();
        }
    }

    private static void move(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static void check() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
    @Override public void close() throws IOException {
        try { if (fresh != null) fresh.close(); }
        finally { if (spool != null) spool.delete(); }
    }
}
