package com.watchreader.fanqie;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.watchreader.fanqie.ReaderPlugin.*;

/** Reuse only a completed, verified TXT from the same account. IDs, not titles, identify chapters. */
final class DownloadedChapters {
    final int prefix;
    private final Map<String, ChapterInfo> existing = new HashMap<>();
    private final Map<String, long[]> bodies = new HashMap<>();

    DownloadedChapters(File file, BookInfo original, List<ChapterInfo> saved, List<ChapterInfo> latest)
            throws IOException {
        Set<String> requested = new HashSet<>();
        for (ChapterInfo c : latest) {
            if (c.id.isEmpty() || !requested.add(c.id)) throw new IOException("番茄目录包含重复或空章节编号");
        }
        for (ChapterInfo c : saved) {
            if (!requested.contains(c.id) || existing.put(c.id, c) != null)
                throw new IOException("番茄目录缺少本地章节，已保留原书");
        }
        int count = 0;
        while (count < saved.size() && saved.get(count).id.equals(latest.get(count).id)) count++;
        prefix = count;
        if (count == saved.size()) return; // Append only. Copy the whole original without parsing it.
        // An insertion or reorder needs the byte ranges of existing paragraphs.
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(file), 65536)) {
            long pos = expect(in, header(original));
            for (int i = 0; i < saved.size(); i++) {
                ChapterInfo c = saved.get(i);
                pos += expect(in, heading(c, i));
                long start = pos;
                boolean atLineStart = false;
                while (true) {
                    int ch = in.read();
                    if (ch < 0 || (atLineStart && ch == '\n')) {
                        if ((ch < 0) != (i + 1 == saved.size()) || pos <= start || !atLineStart)
                            throw invalid();
                        bodies.put(c.id, new long[] {start, pos - start});
                        if (ch >= 0) pos++;
                        break;
                    }
                    pos++;
                    atLineStart = ch == '\n';
                }
            }
        }
    }

    static String header(BookInfo book) {
        return book.title + "\n" + (book.author.isEmpty() ? "" : book.author + "\n");
    }

    static String heading(ChapterInfo c, int i) {
        return (c.title.isEmpty() ? "第" + (i + 1) + "章" : c.title) + "\n\n";
    }

    private static int expect(InputStream in, String s) throws IOException {
        byte[] text = s.getBytes(StandardCharsets.UTF_8);
        for (byte b : text) if (in.read() != (b & 255)) throw invalid();
        return text.length;
    }

    private static IOException invalid() { return new IOException("番茄本地章节与目录不匹配，已保留原书"); }

    boolean contains(String id) { return existing.containsKey(id); }
    boolean appendOnly() { return prefix == existing.size(); }
    ChapterInfo retained(ChapterInfo chapter) { return existing.getOrDefault(chapter.id, chapter); }

    void copyBody(RandomAccessFile from, RandomAccessFile to, String id, byte[] buf) throws IOException {
        long[] range = bodies.get(id);
        if (range == null) throw invalid();
        copy(from, to, range[0], range[1], buf);
    }

    static void copy(RandomAccessFile from, RandomAccessFile to, long offset, long size, byte[] buf) throws IOException {
        from.seek(offset);
        while (size > 0) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = (int) Math.min(buf.length, size);
            from.readFully(buf, 0, n);
            to.write(buf, 0, n);
            size -= n;
        }
    }
}
