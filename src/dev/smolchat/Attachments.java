package dev.smolchat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Xml;

import com.googlecode.tesseract.android.TessBaseAPI;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class Attachments {
    private static final int CHAR_LIMIT = 3200;
    private static final int FILE_LIMIT = 24 * 1024 * 1024;
    private final Context context;

    Attachments(Context context) {
        this.context = context.getApplicationContext();
    }

    String read(Uri uri, String name, String mime) throws Exception {
        String lower = name.toLowerCase(Locale.ROOT);
        String text;
        if ("application/pdf".equals(mime) || lower.endsWith(".pdf")) {
            text = pdf(uri);
        } else if (lower.endsWith(".docx") ||
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document".equals(mime)) {
            text = docx(readBytes(uri, FILE_LIMIT, true));
        } else if ((mime != null && mime.startsWith("text/")) || lower.matches(".*\\.(txt|md|csv)$")) {
            text = new String(readBytes(uri, 16384, false), StandardCharsets.UTF_8);
        } else {
            throw new IOException("Choose a PDF, DOCX, text file, or image.");
        }
        text = text.replace("\u0000", "").trim();
        if (text.isEmpty()) throw new IOException("No readable text found.");
        return text.length() > CHAR_LIMIT ? text.substring(0, CHAR_LIMIT) + "\n[Excerpt ends]" : text;
    }

    static boolean isImage(String name, String mime) {
        return (mime != null && mime.startsWith("image/")) ||
            name.toLowerCase(Locale.ROOT).matches(".*\\.(png|jpg|jpeg|webp|heic|heif|avif|bmp|gif|dng)$");
    }

    Photo readPhoto(Uri uri) throws IOException {
        Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), uri),
            (decoder, info, source) -> {
                int width = info.getSize().getWidth();
                int height = info.getSize().getHeight();
                double scale = Math.min(1, 2400.0 / Math.max(width, height));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                decoder.setTargetSize(Math.max(1, (int)(width * scale)), Math.max(1, (int)(height * scale)));
            });
        try {
            String text = "";
            String warning = null;
            try {
                text = ocr(bitmap).trim();
            } catch (IOException | RuntimeException | LinkageError error) {
                warning = "Text recognition could not run on this image.";
            }
            double scale = Math.min(1, 1056.0 / Math.max(bitmap.getWidth(), bitmap.getHeight()));
            Bitmap resized = scale < 1 ? Bitmap.createScaledBitmap(bitmap, Math.max(1, (int)(bitmap.getWidth() * scale)),
                Math.max(1, (int)(bitmap.getHeight() * scale)), true) : bitmap;
            try (ByteArrayOutputStream jpeg = new ByteArrayOutputStream()) {
                if (!resized.compress(Bitmap.CompressFormat.JPEG, 90, jpeg)) throw new IOException("Could not prepare the image.");
                if (text.length() > CHAR_LIMIT) text = text.substring(0, CHAR_LIMIT) + "\n[Excerpt ends]";
                return new Photo(jpeg.toByteArray(), text, warning);
            } finally {
                if (resized != bitmap) resized.recycle();
            }
        } finally {
            bitmap.recycle();
        }
    }

    static final class Photo {
        final byte[] jpeg;
        final String text;
        final String warning;

        Photo(byte[] jpeg, String text, String warning) {
            this.jpeg = jpeg;
            this.text = text;
            this.warning = warning;
        }
    }

    private String pdf(Uri uri) throws Exception {
        byte[] bytes = readBytes(uri, FILE_LIMIT, true);
        PDFBoxResourceLoader.init(context);
        String text = "";
        try (PDDocument doc = PDDocument.load(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setEndPage(8);
            text = stripper.getText(doc);
        } catch (IOException ignored) {
            // Android's PDF renderer can still handle some PDFs with broken text layers.
        }
        if (!text.trim().isEmpty()) return text;
        File file = File.createTempFile("attachment", ".pdf", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            }
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(fd)) {
                StringBuilder pages = new StringBuilder();
                for (int i = 0; i < Math.min(renderer.getPageCount(), 3) && pages.length() < CHAR_LIMIT; i++) {
                    try (PdfRenderer.Page page = renderer.openPage(i)) {
                        double scale = 1800.0 / Math.max(page.getWidth(), page.getHeight());
                        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, (int)(page.getWidth() * scale)),
                            Math.max(1, (int)(page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                        try {
                            new Canvas(bitmap).drawColor(Color.WHITE);
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            pages.append(ocr(bitmap)).append('\n');
                        } finally {
                            bitmap.recycle();
                        }
                    }
                }
                return pages.toString();
            }
        } finally {
            file.delete();
        }
    }

    private byte[] readBytes(Uri uri, int limit, boolean rejectLarger) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("Could not open the attachment.");
            byte[] buffer = new byte[8192];
            while (output.size() < limit) {
                int count = input.read(buffer, 0, Math.min(buffer.length, limit - output.size()));
                if (count == -1) return output.toByteArray();
                output.write(buffer, 0, count);
            }
            if (rejectLarger && input.read() != -1) throw new IOException("Choose a document under 24 MB.");
            return output.toByteArray();
        }
    }

    private String docx(byte[] data) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!"word/document.xml".equals(entry.getName())) continue;
                ByteArrayOutputStream xml = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    if (xml.size() + count > 4 * 1024 * 1024) throw new IOException("This DOCX is too large.");
                    xml.write(buffer, 0, count);
                }
                XmlPullParser parser = Xml.newPullParser();
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
                parser.setInput(new java.io.ByteArrayInputStream(xml.toByteArray()), null);
                StringBuilder text = new StringBuilder();
                for (int event = parser.next(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                    if (event == XmlPullParser.START_TAG && "t".equals(parser.getName())) text.append(parser.nextText());
                    if (event == XmlPullParser.END_TAG && "p".equals(parser.getName())) text.append('\n');
                    if (text.length() > CHAR_LIMIT) break;
                }
                return text.toString();
            }
        }
        throw new IOException("Could not find the DOCX document text.");
    }

    private String ocr(Bitmap bitmap) throws IOException {
        File dir = new File(context.getFilesDir(), "tessdata");
        File data = new File(dir, "eng.traineddata");
        if (!data.isFile()) {
            if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Could not prepare OCR storage.");
            File temp = new File(dir, "eng.tmp");
            try (InputStream input = context.getAssets().open("tessdata/eng.traineddata");
                 FileOutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            if (!temp.renameTo(data)) throw new IOException("Could not finish OCR setup.");
        }
        TessBaseAPI api = new TessBaseAPI();
        try {
            if (!api.init(context.getFilesDir().getAbsolutePath(), "eng",
                    TessBaseAPI.OEM_LSTM_ONLY)) throw new IOException("Could not start English OCR.");
            api.setImage(bitmap);
            String text = api.getUTF8Text();
            return text == null ? "" : text;
        } finally {
            api.recycle();
        }
    }
}
