

package me.ag2s.epublib.util.zip;

import static me.ag2s.base.PfdHelper.seek;

import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;

import java.io.BufferedInputStream;
import java.io.DataInput;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipOutputStream;

import me.ag2s.base.PfdHelper;

/**
 * This class represents a Zip archive.  You can ask for the contained
 * entries, or get an input stream for a file entry.  The entry is
 * automatically decompressed.
 * <p>
 * This class is thread safe:  You can open input streams for arbitrary
 * entries in different threads.
 *
 * @author Jochen Hoenicke
 * @author Artur Biesiadowski
 */
public class AndroidZipFile implements ZipConstants {

    /**
     * Mode flag to open a zip file for reading.
     */
    public static final int OPEN_READ = 0x1;

    /**
     * Mode flag to delete a zip file after reading.
     */
    public static final int OPEN_DELETE = 0x4;

    // Name of this zip file.
    private final String name;

    // File from which zip entries are read.
    //private final RandomAccessFile raf;

    private final ParcelFileDescriptor pfd;

    // The entries of this zip file when initialized and not yet closed.
    private HashMap<String, AndroidZipEntry> entries;

    private boolean closed = false;

    /**
     * Opens a Zip file with the given name for reading.
     *
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the file doesn't contain a valid zip
     *                      archive.
     */
    public AndroidZipFile(@NonNull ParcelFileDescriptor pfd, String name) throws ZipException, IOException {
        this.pfd = pfd;
        this.name = name;
    }

    /**
     * Opens a Zip file reading the given File.
     *
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the file doesn't contain a valid zip
     *                      archive.
     */
    public AndroidZipFile(File file) throws ZipException, IOException {
        this.pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        this.name = file.getPath();
    }

    /**
     * Opens a Zip file reading the given File in the given mode.
     * <p>
     * If the OPEN_DELETE mode is specified, the zip file will be deleted at
     * some time moment after it is opened. It will be deleted before the zip
     * file is closed or the Virtual Machine exits.
     * <p>
     * The contents of the zip file will be accessible until it is closed.
     * <p>
     * The OPEN_DELETE mode is currently unimplemented in this library
     *
     * @param mode Must be one of OPEN_READ or OPEN_READ | OPEN_DELETE
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the file doesn't contain a valid zip
     *                      archive.
     * @since JDK1.3
     */
//    public AndroidZipFile(File file, int mode) throws ZipException, IOException {
//        if ((mode & OPEN_DELETE) != 0) {
//            throw new IllegalArgumentException
//                    ("OPEN_DELETE mode not supported yet in net.sf.jazzlib.AndroidZipFile");
//        }
//        this.raf = new RandomAccessFile(file, "r");
//        this.name = file.getPath();
//    }

    /**
     * Read an unsigned short in little endian byte order from the given
     * DataInput stream using the given byte buffer.
     *
     * @param di DataInput stream to read from.
     * @param b  the byte buffer to read in (must be at least 2 bytes long).
     * @return The value read.
     * @throws IOException  if a i/o error occured.
     * @throws EOFException if the file ends prematurely
     */
    private final int readLeShort(DataInput di, byte[] b) throws IOException {
        di.readFully(b, 0, 2);
        return (b[0] & 0xff) | (b[1] & 0xff) << 8;
    }

    private final int readLeShort(ParcelFileDescriptor pfd, byte[] b) throws IOException {
        PfdHelper.readFully(pfd, b, 0, 2);//di.readFully(b, 0, 2);
        return (b[0] & 0xff) | (b[1] & 0xff) << 8;
    }

    /**
     * Read an int in little endian byte order from the given
     * DataInput stream using the given byte buffer.
     *
     * @param di DataInput stream to read from.
     * @param b  the byte buffer to read in (must be at least 4 bytes long).
     * @return The value read.
     * @throws IOException  if a i/o error occured.
     * @throws EOFException if the file ends prematurely
     */
    private final int readLeInt(DataInput di, byte[] b) throws IOException {
        di.readFully(b, 0, 4);
        return ((b[0] & 0xff) | (b[1] & 0xff) << 8)
                | ((b[2] & 0xff) | (b[3] & 0xff) << 8) << 16;
    }

    private final int readLeInt(ParcelFileDescriptor pfd, byte[] b) throws IOException {
        PfdHelper.readFully(pfd, b, 0, 4);//di.readFully(b, 0, 4);
        return ((b[0] & 0xff) | (b[1] & 0xff) << 8)
                | ((b[2] & 0xff) | (b[3] & 0xff) << 8) << 16;
    }


    /**
     * Read an unsigned short in little endian byte order from the given
     * byte buffer at the given offset.
     *
     * @param b   the byte array to read from.
     * @param off the offset to read from.
     * @return The value read.
     */
    private final int readLeShort(byte[] b, int off) {
        return (b[off] & 0xff) | (b[off + 1] & 0xff) << 8;
    }

    /**
     * Read an int in little endian byte order from the given
     * byte buffer at the given offset.
     *
     * @param b   the byte array to read from.
     * @param off the offset to read from.
     * @return The value read.
     */
    private final int readLeInt(byte[] b, int off) {
        return ((b[off] & 0xff) | (b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) | (b[off + 3] & 0xff) << 8) << 16;
    }


    /**
     * Read the central directory of a zip file and fill the entries
     * array.  This is called exactly once when first needed. It is called
     * while holding the lock on <code>raf</code>.
     *
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the central directory is malformed
     */
    private static long uint(byte[] b, int off) {
        return ((long) b[off] & 255) | (((long) b[off + 1] & 255) << 8)
                | (((long) b[off + 2] & 255) << 16) | (((long) b[off + 3] & 255) << 24);
    }

    private static long zip64(byte[] b, int off) throws IOException {
        if (off < 0 || off + 8 > b.length || b[off + 7] < 0)
            throw new ZipException("Invalid ZIP64 value");
        return uint(b, off) | (uint(b, off + 4) << 32);
    }

    private static String entryName(byte[] bytes, int flags) throws IOException {
        // EPUB requires UTF-8, including books whose writers omit the ZIP UTF-8 flag.
        // Preserve that compatibility while accepting legacy CP437 CBZ filenames.
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            if ((flags & 0x800) != 0) throw new ZipException("Invalid UTF-8 ZIP filename");
            return new String(bytes, java.nio.charset.Charset.forName("CP437"));
        }
    }

    private void readEntries() throws ZipException, IOException {
        long length = PfdHelper.length(pfd);
        if (length < ENDHDR) throw new ZipException("Truncated ZIP: " + name);
        // EOCD can only occur within the final 65535-byte comment plus its header.
        // A bounded read avoids scanning a corrupt 10 GB file one syscall at a time.
        byte[] tail = new byte[(int) Math.min(length, ENDHDR + 65535L)];
        long tailOffset = length - tail.length;
        seek(pfd, tailOffset);
        PfdHelper.readFully(pfd, tail);
        int end = tail.length - ENDHDR;
        while (end >= 0 && (readLeInt(tail, end) != ENDSIG
                || end + ENDHDR + readLeShort(tail, end + 20) != tail.length)) end--;
        if (end < 0) throw new ZipException("Central directory not found: " + name);
        if (readLeShort(tail, end + 4) != 0 || readLeShort(tail, end + 6) != 0)
            throw new ZipException("Split ZIP archives are not supported");
        long count = readLeShort(tail, end + 10);
        long centralSize = uint(tail, end + 12);
        long centralOffset = uint(tail, end + 16);
        long directoryEnd = tailOffset + end;
        // ZIP64 locator immediately precedes EOCD (also accept forced ZIP64).
        if (directoryEnd >= 20) {
            byte[] locator = new byte[20];
            seek(pfd, directoryEnd - 20);
            PfdHelper.readFully(pfd, locator);
            if (readLeInt(locator, 0) == 0x07064b50) {
                if (uint(locator, 4) != 0 || uint(locator, 16) != 1)
                    throw new ZipException("Split ZIP64 archives are not supported");
                long recordOffset = zip64(locator, 8);
                if (recordOffset > directoryEnd - 76)
                    throw new ZipException("Invalid ZIP64 directory offset");
                byte[] record = new byte[56];
                seek(pfd, recordOffset);
                PfdHelper.readFully(pfd, record);
                if (readLeInt(record, 0) != 0x06064b50 || zip64(record, 4) < 44
                        || uint(record, 16) != 0 || uint(record, 20) != 0
                        || zip64(record, 24) != zip64(record, 32))
                    throw new ZipException("Invalid ZIP64 directory");
                count = zip64(record, 32);
                centralSize = zip64(record, 40);
                centralOffset = zip64(record, 48);
                directoryEnd = recordOffset;
            } else if (count == 65535 || centralOffset == 0xffffffffL
                    || centralSize == 0xffffffffL) {
                throw new ZipException("Missing ZIP64 locator");
            }
        }
        if (centralOffset > directoryEnd || centralSize > directoryEnd - centralOffset
                || count > centralSize / CENHDR || count > Integer.MAX_VALUE)
            throw new ZipException("Invalid central directory bounds");
        long centralEnd = centralOffset + centralSize;
        HashMap<String, AndroidZipEntry> parsed = new HashMap<>();
        seek(pfd, centralOffset);
        long position = centralOffset;
        byte[] header = new byte[CENHDR];
        for (long i = 0; i < count; i++) {
            if (position > centralEnd - CENHDR) throw new EOFException(name);
            PfdHelper.readFully(pfd, header);
            if (readLeInt(header, 0) != CENSIG)
                throw new ZipException("Wrong Central Directory signature: " + name);
            int nameLen = readLeShort(header, CENNAM);
            int extraLen = readLeShort(header, CENEXT);
            int commentLen = readLeShort(header, CENCOM);
            position += CENHDR + nameLen + extraLen + commentLen;
            if (position > centralEnd) throw new EOFException(name);
            byte[] filename = new byte[nameLen];
            PfdHelper.readFully(pfd, filename);
            int flags = readLeShort(header, 8);
            String entryName = entryName(filename, flags);
            byte[] extra = new byte[extraLen];
            PfdHelper.readFully(pfd, extra);
            long size = uint(header, CENLEN);
            long compressed = uint(header, CENSIZ);
            long offset = uint(header, CENOFF);
            long disk = readLeShort(header, 34);
            if (size == 0xffffffffL || compressed == 0xffffffffL
                    || offset == 0xffffffffL || disk == 65535) {
                boolean found = false;
                for (int at = 0; at + 4 <= extra.length;) {
                    int id = readLeShort(extra, at);
                    int bytes = readLeShort(extra, at + 2);
                    int data = at + 4;
                    if (bytes > extra.length - data) throw new ZipException("Invalid ZIP extra field");
                    if (id == 1) {
                        int required = (size == 0xffffffffL ? 8 : 0)
                                + (compressed == 0xffffffffL ? 8 : 0)
                                + (offset == 0xffffffffL ? 8 : 0) + (disk == 65535 ? 4 : 0);
                        if (bytes < required) throw new ZipException("Truncated ZIP64 extra field");
                        if (size == 0xffffffffL) { size = zip64(extra, data); data += 8; }
                        if (compressed == 0xffffffffL) { compressed = zip64(extra, data); data += 8; }
                        if (offset == 0xffffffffL) { offset = zip64(extra, data); data += 8; }
                        if (disk == 65535) disk = uint(extra, data);
                        found = true;
                        break;
                    }
                    at = data + bytes;
                }
                if (!found) throw new ZipException("Missing ZIP64 extra field");
            }
            if (disk != 0 || offset > centralOffset || compressed > centralOffset - offset)
                throw new ZipException("Invalid ZIP entry bounds");
            AndroidZipEntry entry = new AndroidZipEntry(entryName, nameLen);
            entry.flags = flags;
            entry.offset = offset;
            entry.setMethod(readLeShort(header, CENHOW));
            entry.setCrc(uint(header, CENCRC));
            entry.setSize(size);
            entry.setCompressedSize(compressed);
            entry.setExtra(extra);
            entry.setDOSTime(readLeInt(header, CENTIM));
            if (PfdHelper.skipBytes(pfd, commentLen) != commentLen) throw new EOFException(name);
            parsed.put(entryName, entry);
        }
        // Publish only a fully parsed directory; failures must not leave a partial index.
        entries = parsed;
    }
    /**
     * Closes the AndroidZipFile.  This also closes all input streams given by
     * this class.  After this is called, no further method should be
     * called.
     *
     * @throws IOException if a i/o error occured.
     */
    public void close() throws IOException {
        synchronized (pfd) {
            closed = true;
            entries = null;
            pfd.close();
        }
    }

    /**
     * Calls the <code>close()</code> method when this AndroidZipFile has not yet
     * been explicitly closed.
     */
    protected void finalize() throws IOException {
        if (!closed && pfd != null) close();
    }

    /**
     * Returns an enumeration of all Zip entries in this Zip file.
     */
    public Enumeration<AndroidZipEntry> entries() {
        try {
            return new ZipEntryEnumeration(getEntries().values().iterator());
        } catch (IOException ioe) {
            return null;
        }
    }

    /**
     * Checks that the AndroidZipFile is still open and reads entries when necessary.
     *
     * @throws IllegalStateException when the AndroidZipFile has already been closed.
     * @throws java,                 IOEexception          when the entries could not be read.
     */
    private HashMap<String, AndroidZipEntry> getEntries() throws IOException {
        synchronized (pfd) {
            if (closed)
                throw new IllegalStateException("AndroidZipFile has closed: " + name);

            if (entries == null)
                readEntries();

            return entries;
        }
    }

    /**
     * Searches for a zip entry in this archive with the given name.
     *
     * @param name name. May contain directory components separated by
     *             slashes ('/').
     * @return the zip entry, or null if no entry with that name exists.
     */
    public AndroidZipEntry getEntry(String name) {
        try {
            HashMap<String, AndroidZipEntry> entries = getEntries();
            AndroidZipEntry entry = entries.get(name);
            return entry != null ? (AndroidZipEntry) entry.clone() : null;
        } catch (IOException ioe) {
            return null;
        }
    }


    //access should be protected by synchronized(raf)
    private final byte[] locBuf = new byte[LOCHDR];

    /**
     * Checks, if the local header of the entry at index i matches the
     * central directory, and returns the offset to the data.
     *
     * @param entry to check.
     * @return the start offset of the (compressed) data.
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the local header doesn't match the
     *                      central directory header
     */
    private long checkLocalHeader(AndroidZipEntry entry) throws IOException {
        synchronized (pfd) {
            if ((entry.flags & 1) != 0) throw new ZipException("Encrypted ZIP is not supported");
            seek(pfd, entry.offset);
            PfdHelper.readFully(pfd, locBuf);

            if (readLeInt(locBuf, 0) != LOCSIG)
                throw new ZipException("Wrong Local header signature: " + name);

            if (entry.getMethod() != readLeShort(locBuf, LOCHOW))
                throw new ZipException("Compression method mismatch: " + name);

            if (entry.getNameLen() != readLeShort(locBuf, LOCNAM))
                throw new ZipException("file name length mismatch: " + name);

            int extraLen = entry.getNameLen() + readLeShort(locBuf, LOCEXT);
            long start = entry.offset + LOCHDR + extraLen;
            long length = PfdHelper.length(pfd);
            if (start > length || entry.getCompressedSize() > length - start)
                throw new ZipException("Truncated ZIP entry");
            return start;
        }
    }

    /**
     * Creates an input stream reading the given zip entry as
     * uncompressed data.  Normally zip entry should be an entry
     * returned by getEntry() or entries().
     *
     * @param entry the entry to create an InputStream for.
     * @return the input stream.
     * @throws IOException  if a i/o error occured.
     * @throws ZipException if the Zip archive is malformed.
     */
    public InputStream getInputStream(AndroidZipEntry entry) throws IOException {
        HashMap<String, AndroidZipEntry> entries = getEntries();
        String name = entry.getName();
        AndroidZipEntry zipEntry = entries.get(name);
        if (zipEntry == null)
            throw new NoSuchElementException(name);

        long start = checkLocalHeader(zipEntry);
        int method = zipEntry.getMethod();
        InputStream is = new BufferedInputStream(new PartialInputStream
                (pfd, start, zipEntry.getCompressedSize()));
        switch (method) {
            case ZipOutputStream.STORED:
                return is;
            case ZipOutputStream.DEFLATED:
                return new InflaterInputStream(is, new Inflater(true));
            default:
                throw new ZipException("Unknown compression method " + method);
        }
    }

    /**
     * Returns the (path) name of this zip file.
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the number of entries in this zip file.
     */
    public int size() {
        try {
            return getEntries().size();
        } catch (IOException ioe) {
            return 0;
        }
    }

    private static class ZipEntryEnumeration implements Enumeration<AndroidZipEntry> {
        private final Iterator<AndroidZipEntry> elements;

        public ZipEntryEnumeration(Iterator<AndroidZipEntry> elements) {
            this.elements = elements;
        }

        public boolean hasMoreElements() {
            return elements.hasNext();
        }

        public AndroidZipEntry nextElement() {
            /* We return a clone, just to be safe that the user doesn't
             * change the entry.
             */
            return (AndroidZipEntry) (elements.next()).clone();
        }
    }

    private static class PartialInputStream extends InputStream {
        private final ParcelFileDescriptor pfd;
        long filepos, end;

        public PartialInputStream(ParcelFileDescriptor pfd, long start, long len) {
            this.pfd = pfd;
            filepos = start;
            end = start + len;
        }

        public int available() {
            long amount = end - filepos;
            if (amount > Integer.MAX_VALUE)
                return Integer.MAX_VALUE;
            return (int) amount;
        }

        public int read() throws IOException {
            if (filepos == end)
                return -1;
            synchronized (pfd) {
                seek(pfd, filepos++);
                return PfdHelper.read(pfd);
            }
        }

        public int read(byte[] b, int off, int len) throws IOException {
            if (off < 0 || len < 0 || off > b.length - len)
                throw new IndexOutOfBoundsException();
            if (len == 0) return 0;
            if (filepos == end) return -1;
            if (len > end - filepos) {
                len = (int) (end - filepos);
                if (len == 0)
                    return -1;
            }
            synchronized (pfd) {
                seek(pfd, filepos);
                int count = PfdHelper.read(pfd, b, off, len);
                if (count > 0)
                    filepos += count;
                return count;
            }
        }

        public long skip(long amount) {
            if (amount < 0)
                throw new IllegalArgumentException();
            if (amount > end - filepos)
                amount = end - filepos;
            filepos += amount;
            return amount;
        }
    }
}
