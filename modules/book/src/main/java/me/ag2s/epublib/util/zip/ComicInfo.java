package me.ag2s.epublib.util.zip;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.TreeMap;

/** Optional ComicInfo metadata. Actual image entries remain authoritative for page count. */
public final class ComicInfo {
    public String title = "";
    public String writer = "";
    public String summary = "";
    public final TreeMap<Integer, String> bookmarks = new TreeMap<>();
    // Omnibus archives often include a Page element for every image.
    private static final int MAX_BYTES = 16 * 1024 * 1024;

    public static ComicInfo read(InputStream input, int pageCount) throws Exception {
        ComicInfo info = new ComicInfo();
        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XmlPullParser parser = factory.newPullParser();
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        }
        // Metadata is small. Refuse excessive input without materializing it in memory.
        InputStream limited = new FilterInputStream(input) {
            int count;
            private void consumed(int n) throws IOException {
                if (n > 0 && (count += n) > MAX_BYTES) throw new IOException("ComicInfo.xml is too large");
            }
            public int read() throws IOException {
                int n = super.read(); consumed(n < 0 ? 0 : 1); return n;
            }
            public int read(byte[] b, int off, int len) throws IOException {
                int n = in.read(b, off, len); consumed(n); return n;
            }
        };
        parser.setInput(limited, null);
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.getEventType() != XmlPullParser.START_TAG) continue;
            String name = parser.getName();
            if (parser.getDepth() == 2) {
                if ("Title".equals(name)) info.title = parser.nextText().trim();
                else if ("Writer".equals(name)) info.writer = parser.nextText().trim();
                else if ("Summary".equals(name)) info.summary = parser.nextText().trim();
            }
            if ("Page".equals(name) && parser.getDepth() == 3) {
                String bookmark = parser.getAttributeValue(null, "Bookmark");
                String image = parser.getAttributeValue(null, "Image");
                if (bookmark == null || bookmark.trim().isEmpty() || image == null) continue;
                try {
                    int index = Integer.parseInt(image);
                    if (index >= 0 && index < pageCount) info.bookmarks.putIfAbsent(index, bookmark.trim());
                } catch (NumberFormatException ignored) { }
            }
        }
        return info;
    }
}
