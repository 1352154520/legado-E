package me.ag2s.base;

import android.os.ParcelFileDescriptor;
import java.io.*;

public class PfdHelper {
    public static boolean shortReads = true;
    public static void seek(ParcelFileDescriptor p, long pos) throws IOException { p.file.seek(pos); }
    public static long length(ParcelFileDescriptor p) throws IOException { return p.file.length(); }
    public static int skipBytes(ParcelFileDescriptor p, int n) throws IOException { return p.file.skipBytes(n); }
    public static int read(ParcelFileDescriptor p) throws IOException { return p.file.read(); }
    // Deliberately return short reads, as a document provider is allowed to do.
    public static int read(ParcelFileDescriptor p, byte[] b, int off, int n) throws IOException {
        return p.file.read(b, off, shortReads ? Math.min(n, 3) : n);
    }
    public static void readFully(ParcelFileDescriptor p, byte[] b) throws IOException { p.file.readFully(b); }
    public static void readFully(ParcelFileDescriptor p, byte[] b, int off, int n) throws IOException {
        p.file.readFully(b, off, n);
    }
}
