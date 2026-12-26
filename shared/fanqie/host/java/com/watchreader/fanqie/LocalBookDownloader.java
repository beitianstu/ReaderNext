package com.watchreader.fanqie;

import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.*;
import static com.watchreader.fanqie.ReaderPlugin.*;

/** Host-owned resumable TXT download. Partial data never appears as a completed library book. */
public final class LocalBookDownloader {
    public interface Progress {void update(int done,int total);}
    public static final int DEFAULT_THREADS=3,MAX_THREADS=64;
    private final File books,work;private final int threads;
    public LocalBookDownloader(File books,File work){this(books,work,DEFAULT_THREADS);}
    public LocalBookDownloader(File books,File work,int threads){if(threads<1||threads>MAX_THREADS)throw new IllegalArgumentException("Download threads must be 1–64");this.books=books;this.work=work;this.threads=threads;}
    private static String hex(byte[] data)throws Exception{byte[] hash=MessageDigest.getInstance("SHA-256").digest(data);StringBuilder s=new StringBuilder();for(byte b:hash)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
    private static String prefix(List<ChapterInfo> chapters,int count)throws Exception{StringBuilder s=new StringBuilder();for(int i=0;i<count;i++){ChapterInfo c=chapters.get(i);s.append(c.id).append('|').append(c.version).append('|').append(c.title).append('\n');}return hex(s.toString().getBytes(StandardCharsets.UTF_8));}
    public File download(String scope,BookInfo book,List<ChapterInfo> chapters,ReaderPlugin source,BooleanSupplier cancelled,Progress progress)throws Exception {
        return download(scope,book,chapters,source,cancelled,progress,null);
    }
    public File download(String scope,BookInfo book,List<ChapterInfo> chapters,ReaderPlugin source,
                         BooleanSupplier cancelled,Progress progress,File previous)throws Exception {
        if (!book.id.matches("[0-9]+") || chapters.isEmpty()) throw new IOException("下载目录无效或没有章节");
        if ((!books.isDirectory() && !books.mkdirs()) || (!work.isDirectory() && !work.mkdirs()))
            throw new IOException("下载目录无法创建");
        String name=book.title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").trim();if(name.isEmpty())name="番茄小说";if(name.length()>60)name=name.substring(0,60);
        File result = previous == null ? new File(books, name+"_"+book.id+".txt") : previous;
        if (!result.getCanonicalFile().getParentFile().equals(books.getCanonicalFile()))
            throw new IOException("番茄本地书籍路径无效");
        if (cancelled.getAsBoolean()) return null;
        DownloadedNovel saved = null;
        if (result.exists()) {
            if (!new File(books, result.getName()+".fanqie.json").isFile())
                throw new IOException("番茄本地同名文件没有来源记录，已保留原文件");
            saved = DownloadedNovel.load(result, scope, source);
            if (!saved.info.id.equals(book.id)) throw new IOException("番茄书籍编号不一致，已保留原文件");
        }
        BookInfo original = saved == null ? book : saved.info;
        DownloadedChapters reuse = new DownloadedChapters(result, original,
                saved == null ? Collections.emptyList() : saved.chapters, chapters);
        if (cancelled.getAsBoolean()) return null;
        if (reuse.prefix == chapters.size()) {
            progress.update(chapters.size(),chapters.size());
            return result;
        }
        // Keep local chapter versions associated with the actual bytes we are reusing.
        List<ChapterInfo> combined = new ArrayList<>(chapters.size());
        for (ChapterInfo c : chapters) combined.add(reuse.retained(c));
        String job = hex((scope+":"+book.id).getBytes(StandardCharsets.UTF_8)).substring(0,32);
        File part = new File(work,job+".part");
        AtomicFile state = new AtomicFile(new File(work,job+".json"));
        int done = 0;
        long checkpoint = 0;
        try (InputStream input = state.openRead()) {
            JSONObject journal = new JSONObject(new String(PluginWire.readLimited(input,65536),StandardCharsets.UTF_8));
            int count = journal.optInt("done",-1);
            long offset = journal.optLong("offset",-1);
            if (count > 0 && count <= combined.size() && offset > 0 && offset <= part.length()
                    && prefix(combined,count).equals(journal.optString("prefix"))
                    && journal.optString("header",DownloadedChapters.header(original)).equals(DownloadedChapters.header(original))) {
                done = count;
                checkpoint = offset;
            }
        } catch (Exception ignored) { }
        Map<Integer,Future<ChapterContent>> pending = new LinkedHashMap<>();
        ExecutorService fetchers = Executors.newFixedThreadPool(Math.min(threads,combined.size()), task -> {
            Thread thread = new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "ReaderNext-download");
            thread.setDaemon(true);
            return thread;
        });
        byte[] buffer = new byte[65536];
        try (RandomAccessFile old = saved == null ? null : new RandomAccessFile(result,"r");
             RandomAccessFile output = new RandomAccessFile(part,"rw")) {
            output.setLength(checkpoint);
            output.seek(checkpoint);
            if (reuse.appendOnly() && done < reuse.prefix) {
                output.setLength(0);
                DownloadedChapters.copy(old,output,0,old.length(),buffer);
                done = reuse.prefix;
            }
            progress.update(done,combined.size());
            int next = done;
            for (int i = done; i < combined.size(); i++) {
                if (cancelled.getAsBoolean()) return null;
                while (next < combined.size() && pending.size() < threads) {
                    ChapterInfo following = combined.get(next);
                    if (!reuse.contains(following.id))
                        pending.put(next,fetchers.submit(() -> source.chapter(book.id,following)));
                    next++;
                }
                ChapterInfo chapter = combined.get(i);
                String start = (i == 0 ? DownloadedChapters.header(original) : "\n") + DownloadedChapters.heading(chapter,i);
                output.write(start.getBytes(StandardCharsets.UTF_8));
                if (reuse.contains(chapter.id)) {
                    reuse.copyBody(old,output,chapter.id,buffer);
                } else {
                    ChapterContent content;
                    while (true) {
                        if (cancelled.getAsBoolean()) return null;
                        try { content = pending.get(i).get(150,TimeUnit.MILLISECONDS); break; }
                        catch (TimeoutException waiting) { }
                        catch (ExecutionException failed) {
                            Throwable cause = failed.getCause();
                            if (cause instanceof Exception) throw (Exception)cause;
                            throw new IOException("下载章节失败",cause);
                        }
                    }
                    pending.remove(i);
                    if (cancelled.getAsBoolean()) return null;
                    if (content == null || !book.id.equals(content.bookId) || !chapter.id.equals(content.itemId)
                            || content.paragraphs.isEmpty()) throw new IOException("下载章节数据不完整，已保留进度");
                    StringBuilder text = new StringBuilder();
                    for (Paragraph p : content.paragraphs) text.append("　　").append(p.text).append('\n');
                    byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
                    if (output.length()+bytes.length > 128L*1024*1024 || work.getUsableSpace() < bytes.length+1024L*1024)
                        throw new IOException("下载空间不足或书籍超过128MB，请释放空间后重试");
                    output.write(bytes);
                    output.getFD().sync();
                    JSONObject entry = new JSONObject().put("done",i+1).put("offset",output.getFilePointer())
                            .put("prefix",prefix(combined,i+1)).put("header",DownloadedChapters.header(original));
                    FileOutputStream journal = state.startWrite();
                    try {
                        journal.write(entry.toString().getBytes(StandardCharsets.UTF_8));
                        state.finishWrite(journal);
                    } catch (Exception e) { state.failWrite(journal); throw e; }
                }
                if (output.length() > 128L*1024*1024) throw new IOException("下载书籍超过128MB");
                if (!reuse.contains(chapter.id) || i % 100 == 0 || i+1 == combined.size())
                    progress.update(i+1,combined.size());
            }
            output.getFD().sync();
        } finally {
            for (Future<ChapterContent> task : pending.values()) task.cancel(true);
            fetchers.shutdownNow();
        }
        if (cancelled.getAsBoolean()) return null;
        Files.move(part.toPath(),result.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        DownloadedNovel.save(result,scope,original,combined);
        state.delete();
        return result;
    }
}
