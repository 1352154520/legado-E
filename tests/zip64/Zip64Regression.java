import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import me.ag2s.epublib.util.zip.AndroidZipFile;
import me.ag2s.epublib.util.zip.AndroidZipEntry;
import me.ag2s.epublib.epub.EpubReader;
import me.ag2s.epublib.domain.EpubBook;
import me.ag2s.epublib.domain.LazyResource;
import me.ag2s.epublib.util.zip.ComicInfo;

/** Run with -Xmx128m: large archives must never be materialized in heap. */
public class Zip64Regression {
    static int checks;
    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    static void le(RandomAccessFile f, long value, int bytes) throws IOException {
        for (int i = 0; i < bytes; i++) { f.write((int) value & 255); value >>>= 8; }
    }
    static void header(RandomAccessFile f, byte[] name, byte[] data) throws IOException {
        CRC32 crc = new CRC32(); crc.update(data);
        le(f, 0x04034b50, 4); le(f, 45, 2); le(f, 0x800, 2); le(f, 0, 2);
        le(f, 0, 4); le(f, crc.getValue(), 4); le(f, data.length, 4); le(f, data.length, 4);
        le(f, name.length, 2); le(f, 0, 2); f.write(name); f.write(data);
    }
    static void central(RandomAccessFile f, byte[] name, byte[] data, long offset, boolean zip64) throws IOException {
        CRC32 crc = new CRC32(); crc.update(data);
        le(f, 0x02014b50, 4); le(f, 45, 2); le(f, 45, 2); le(f, 0x800, 2);
        le(f, 0, 2); le(f, 0, 4); le(f, crc.getValue(), 4);
        le(f, data.length, 4); le(f, data.length, 4); le(f, name.length, 2);
        le(f, zip64 ? 12 : 0, 2); le(f, 0, 2); le(f, 0, 2); le(f, 0, 2); le(f, 0, 4);
        le(f, zip64 ? 0xffffffffL : offset, 4); f.write(name);
        if (zip64) { le(f, 1, 2); le(f, 8, 2); le(f, offset, 8); }
    }
    static void end(RandomAccessFile f, long start, long size, long count, boolean zip64) throws IOException {
        if (zip64) {
            long record = f.getFilePointer();
            le(f, 0x06064b50, 4); le(f, 44, 8); le(f, 45, 2); le(f, 45, 2);
            le(f, 0, 4); le(f, 0, 4); le(f, count, 8); le(f, count, 8);
            le(f, size, 8); le(f, start, 8);
            le(f, 0x07064b50, 4); le(f, 0, 4); le(f, record, 8); le(f, 1, 4);
        }
        le(f, 0x06054b50, 4); le(f, 0, 2); le(f, 0, 2);
        le(f, zip64 ? 65535 : count, 2); le(f, zip64 ? 65535 : count, 2);
        le(f, zip64 ? 0xffffffffL : size, 4); le(f, zip64 ? 0xffffffffL : start, 4);
        le(f, 0, 2);
    }
    static void readAndClose(Path file, String name, byte[] expected) throws Exception {
        AndroidZipFile zip = new AndroidZipFile(file.toFile());
        try {
            AndroidZipEntry entry = zip.getEntry(name);
            check(entry != null, "missing " + name);
            try (InputStream in = zip.getInputStream(entry)) {
                check(Arrays.equals(expected, in.readAllBytes()), "wrong payload/short read at " + name);
                check(in.read(new byte[0]) == 0, "zero-length read at EOF");
            }
        } finally { zip.close(); }
    }
    static void epub(Path dir, byte[] image) throws Exception {
        Path path = dir.resolve("large.epub");
        try (var ignored = Files.newByteChannel(path, EnumSet.of(StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, StandardOpenOption.SPARSE))) {}
        Map<String, byte[]> resources = new LinkedHashMap<>();
        resources.put("mimetype", "application/epub+zip".getBytes("UTF-8"));
        resources.put("META-INF/container.xml", ("<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>").getBytes("UTF-8"));
        resources.put("OEBPS/content.opf", ("<?xml version=\"1.0\"?><package version=\"2.0\" unique-identifier=\"id\" xmlns=\"http://www.idpf.org/2007/opf\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>ZIP64 Comic</dc:title><dc:creator>鲜漫文化 x 猪画</dc:creator><dc:language>zh</dc:language><dc:identifier id=\"id\">zip64-test</dc:identifier></metadata><manifest><item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/><item id=\"page\" href=\"page.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"image\" href=\"001.jpg\" media-type=\"image/jpeg\"/></manifest><spine toc=\"ncx\"><itemref idref=\"page\"/></spine></package>").getBytes("UTF-8"));
        resources.put("OEBPS/toc.ncx", ("<?xml version=\"1.0\"?><ncx version=\"2005-1\" xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><head/><docTitle><text>ZIP64 Comic</text></docTitle><navMap><navPoint id=\"page\" playOrder=\"1\"><navLabel><text>Page 1</text></navLabel><content src=\"page.xhtml\"/></navPoint></navMap></ncx>").getBytes("UTF-8"));
        resources.put("OEBPS/page.xhtml", ("<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Page 1</title></head><body><img src=\"001.jpg\"/></body></html>").getBytes("UTF-8"));
        resources.put("OEBPS/001.jpg", image);
        Map<String, Long> offsets = new LinkedHashMap<>();
        try (RandomAccessFile f = new RandomAccessFile(path.toFile(), "rw")) {
            for (var resource : resources.entrySet()) {
                if (resource.getKey().endsWith(".jpg")) f.seek(10L << 30);
                offsets.put(resource.getKey(), f.getFilePointer());
                header(f, resource.getKey().getBytes("UTF-8"), resource.getValue());
            }
            long start = f.getFilePointer();
            for (var resource : resources.entrySet()) {
                long offset = offsets.get(resource.getKey());
                central(f, resource.getKey().getBytes("UTF-8"), resource.getValue(), offset, offset > 0xffffffffL);
            }
            long size = f.getFilePointer() - start; end(f, start, size, resources.size(), true);
        }
        AndroidZipFile zip = new AndroidZipFile(path.toFile());
        try {
            EpubBook book = new EpubReader().readEpubLazy(zip, "UTF-8");
            check("ZIP64 Comic".equals(book.getMetadata().getFirstTitle()), "EPUB metadata");
            check("鲜漫文化 x 猪画".equals(book.getMetadata().getAuthors().get(0).getDisplayName()), "EPUB author order");
            check(book.getSpine().getSpineReferences().size() == 1, "EPUB spine");
            var resource = book.getResources().getByHref("OEBPS/001.jpg");
            check(resource instanceof LazyResource && !((LazyResource) resource).isInitialized(),
                    "image remains lazy after import: " + resource + "; hrefs=" + book.getResources().getResourceMap().keySet());
            try (InputStream input = resource.getInputStream()) {
                check(Arrays.equals(image, input.readAllBytes()), "EPUB image at 10 GiB offset");
            }
            check(!((LazyResource) resource).isInitialized(), "streamed image not retained in heap");
        } finally { zip.close(); }
    }
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            me.ag2s.base.PfdHelper.shortReads = false;
            actualFiles(args);
            return;
        }
        Path dir = Files.createTempDirectory("legado-zip64-");
        try {
            byte[] payload = new byte[50000]; new Random(4).nextBytes(payload);
            // Ordinary stored + deflated EPUB-like resources and UTF-8 filenames.
            Path regular = dir.resolve("regular.epub");
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(regular))) {
                out.setComment("EOCD lookalike PK\u0005\u0006 in a valid comment");
                for (String name : List.of("图像/001.jpg", "chapter.xhtml")) {
                    out.putNextEntry(new ZipEntry(name)); out.write(payload); out.closeEntry();
                }
            }
            readAndClose(regular, "图像/001.jpg", payload);
            readAndClose(regular, "chapter.xhtml", payload);
            Path legacy = dir.resolve("legacy.cbz");
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(legacy),
                    java.nio.charset.Charset.forName("CP437"))) {
                out.putNextEntry(new ZipEntry("é.jpg")); out.write(payload); out.closeEntry();
            }
            readAndClose(legacy, "é.jpg", payload);
            // A 10 GiB logical file, with real headers and image bytes beyond 2/4/10 GiB.
            // SPARSE avoids allocating or writing 10 GiB of fixture data.
            Path large = dir.resolve("large.cbz");
            try (var ignored = Files.newByteChannel(large, EnumSet.of(StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, StandardOpenOption.SPARSE))) {}
            long[] offsets = { (1L << 31) + 37, (1L << 32) + 37, 10L * 1024 * 1024 * 1024 + 37 };
            try (RandomAccessFile f = new RandomAccessFile(large.toFile(), "rw")) {
                for (int i = 0; i < offsets.length; i++) {
                    f.seek(offsets[i]); header(f, (i + ".jpg").getBytes("UTF-8"), payload);
                }
                long start = f.getFilePointer();
                for (int i = 0; i < offsets.length; i++)
                    central(f, (i + ".jpg").getBytes("UTF-8"), payload, offsets[i], offsets[i] > 0xffffffffL);
                long size = f.getFilePointer() - start; end(f, start, size, offsets.length, true);
            }
            check(Files.size(large) > 10L * 1024 * 1024 * 1024, "10 GiB fixture");
            for (int i = 0; i < offsets.length; i++) readAndClose(large, i + ".jpg", payload);
            // Old EPUB writers sometimes omit the UTF-8 flag, despite UTF-8 names.
            Path noFlag = dir.resolve("no-flag.epub");
            byte[] unicodeName = "图像.jpg".getBytes("UTF-8");
            try (RandomAccessFile f = new RandomAccessFile(noFlag.toFile(), "rw")) {
                header(f, unicodeName, payload);
                long start = f.getFilePointer(); central(f, unicodeName, payload, 0, false);
                long size = f.getFilePointer() - start; end(f, start, size, 1, false);
                f.seek(6); le(f, 0, 2); f.seek(start + 8); le(f, 0, 2);
            }
            readAndClose(noFlag, "图像.jpg", payload);
            // ZIP64 entry count, not only byte offsets.
            Path many = dir.resolve("many.cbz");
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(many))) {
                for (int i = 0; i < 65536; i++) {
                    ZipEntry e = new ZipEntry(i + ".jpg"); e.setMethod(ZipEntry.STORED);
                    e.setSize(0); e.setCompressedSize(0); e.setCrc(0);
                    out.putNextEntry(e); out.closeEntry();
                }
            }
            AndroidZipFile zip = new AndroidZipFile(many.toFile());
            try { check(zip.size() == 65536, "ZIP64 entry count"); }
            finally { zip.close(); }
            readAndClose(many, "65535.jpg", new byte[0]);
            // Reject an unresolved ZIP64 sentinel instead of indexing a partial directory.
            Path missing = dir.resolve("missing-locator.cbz"); Files.copy(noFlag, missing);
            try (RandomAccessFile f = new RandomAccessFile(missing.toFile(), "rw")) {
                f.seek(f.length() - 6); le(f, 0xffffffffL, 4);
            }
            zip = new AndroidZipFile(missing.toFile());
            try { check(zip.entries() == null && zip.size() == 0, "missing ZIP64 locator"); }
            finally { zip.close(); }
            AndroidZipEntry e = new AndroidZipEntry("huge", 4);
            e.setSize(10L << 30); e.setCompressedSize(5L << 30);
            check(e.getSize() == 10L << 30 && e.getCompressedSize() == 5L << 30, "64-bit sizes");
            epub(dir, payload);
            String metadata = "<ComicInfo><Title>Sample</Title><PageCount>999</PageCount><Pages>"
                    + "<Page Image=\"0\" Bookmark=\"Cover\"/><Page Image=\"1\" Bookmark=\"Chapter 1\"/>"
                    + "<Page Image=\"27\" Bookmark=\"Chapter 2\"/><Page Image=\"-1\" Bookmark=\"Bad\"/>"
                    + "<Page Image=\"999\" Bookmark=\"Bad\"/></Pages></ComicInfo>";
            ComicInfo info = ComicInfo.read(new ByteArrayInputStream(metadata.getBytes("UTF-8")), 52);
            check(info.title.equals("Sample") && info.bookmarks.size() == 3, "ComicInfo ignores invalid page indexes");
            check(info.bookmarks.higherKey(1) - 1 == 26, "ComicInfo chapter page count");

            // A complete series can list tens of thousands of images before its final bookmark.
            StringBuilder omnibus = new StringBuilder("<ComicInfo><Pages>");
            for (int i = 0; i < 70528; i++) {
                omnibus.append("<Page Image=\"").append(i)
                        .append("\" ImageSize=\"124567\" ImageWidth=\"800\" ImageHeight=\"1200\"");
                if (i == 1 || i == 70400) omnibus.append(" Bookmark=\"Chapter ").append(i).append("\"");
                omnibus.append("/>");
            }
            omnibus.append("</Pages></ComicInfo>");
            byte[] omnibusBytes = omnibus.toString().getBytes("UTF-8");
            check(omnibusBytes.length > 2 * 1024 * 1024, "large ComicInfo regression fixture");
            ComicInfo full = ComicInfo.read(new ByteArrayInputStream(omnibusBytes), 70528);
            check(full.bookmarks.size() == 2 && "Chapter 70400".equals(full.bookmarks.get(70400)),
                    "large ComicInfo retains bookmarks near the end");
            // Corrupt files must fail without scanning gigabytes or exposing partial indexes.
            Path corrupt = dir.resolve("corrupt.cbz"); Files.write(corrupt, new byte[100]);
            zip = new AndroidZipFile(corrupt.toFile());
            try { check(zip.entries() == null && zip.entries() == null, "corrupt directory"); }
            finally { zip.close(); }
            System.out.println("PASS: " + checks + " assertions; 10 GiB ZIP64, 2/4 GiB offsets, 65536 entries, UTF-8, deflate, short reads, corrupt ZIP; heap 128 MiB");
        } finally {
            try (var files = Files.list(dir)) {
                for (Path file : files.toList()) Files.delete(file);
            }
            Files.delete(dir);
        }
    }

    static void actualFiles(String[] paths) throws Exception {
        for (String path : paths) {
            AndroidZipFile zip = new AndroidZipFile(new File(path));
            try (java.util.zip.ZipFile reference = new java.util.zip.ZipFile(path)) {
                List<String> images = new ArrayList<>();
                var entries = zip.entries(); check(entries != null, "actual ZIP directory");
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|png|webp|gif|bmp|avif)$")) images.add(name);
                }
                Collections.sort(images);
                check(images.size() == 70528, "actual image count");
                for (String name : List.of(images.get(0), images.get(images.size() / 2), images.get(images.size() - 1))) {
                    try (InputStream actual = zip.getInputStream(zip.getEntry(name));
                         InputStream expected = reference.getInputStream(reference.getEntry(name))) {
                        check(Arrays.equals(actual.readAllBytes(), expected.readAllBytes()), "actual image bytes: " + name);
                    }
                }
                if (path.toLowerCase(Locale.ROOT).endsWith(".cbz")) {
                    ComicInfo info;
                    try (InputStream input = zip.getInputStream(zip.getEntry("ComicInfo.xml"))) {
                        info = ComicInfo.read(input, images.size());
                    }
                    check(info.bookmarks.size() == 460, "cover plus 459 chapter bookmarks");
                    check("第1话".equals(info.bookmarks.get(1)), "first chapter bookmark");
                    check(info.bookmarks.higherKey(1) - 1 == 26, "first chapter has 26 pages");
                    System.out.println("CBZ PASS: " + images.size() + " pages, " + info.bookmarks.size() + " bookmarks, chapter 1 = 26 pages");
                } else {
                    EpubBook book = new EpubReader().readEpubLazy(zip, "UTF-8");
                    var cover = book.getCoverImage();
                    check(cover != null, "EPUB3 cover-image discovered");
                    check("OEBPS/images/cover.jpg".equals(cover.getHref()), "actual cover href");
                    try (InputStream actual = cover.getInputStream();
                         InputStream expected = reference.getInputStream(reference.getEntry(cover.getHref()))) {
                        byte[] data = actual.readAllBytes();
                        check(Arrays.equals(data, expected.readAllBytes()), "actual EPUB cover bytes");
                        check(javax.imageio.ImageIO.read(new ByteArrayInputStream(data)) != null, "actual cover decodes");
                    }
                    check(book.getSpine().size() == 460, "EPUB cover plus 459 chapters");
                    System.out.println("EPUB PASS: " + images.size() + " images, " + book.getSpine().size() + " spine entries, cover=" + cover.getHref());
                }
            } finally { zip.close(); }
        }
        System.out.println("PASS: " + checks + " assertions against user archives (read-only)");
    }
}
