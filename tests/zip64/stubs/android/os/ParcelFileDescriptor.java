package android.os;

import java.io.*;

/** Host-only descriptor adapter. Production AndroidZipFile is compiled unchanged. */
public class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY = 0x10000000;
    public final RandomAccessFile file;
    public ParcelFileDescriptor(File file) throws IOException { this.file = new RandomAccessFile(file, "r"); }
    public static ParcelFileDescriptor open(File file, int mode) throws IOException {
        return new ParcelFileDescriptor(file);
    }
    public void close() throws IOException { file.close(); }
}
