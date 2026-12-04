package app.stillframe.android;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class PhotoFiles {
    private static final int MAX_LONG_EDGE = 2560;

    private PhotoFiles() {}

    static Bitmap decode(ContentResolver resolver, Uri uri, int longEdge) throws IOException {
        return decode(ImageDecoder.createSource(resolver, uri), longEdge);
    }

    static Bitmap decode(File file, int longEdge) throws IOException {
        return decode(ImageDecoder.createSource(file), longEdge);
    }

    private static Bitmap decode(ImageDecoder.Source source, int longEdge) throws IOException {
        return ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            int longest = Math.max(width, height);
            if (longest > longEdge) {
                double scale = (double) longEdge / longest;
                decoder.setTargetSize(Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)));
            }
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    static void writeJpeg(ContentResolver resolver, Uri uri, File destination) throws IOException {
        Bitmap original = decode(resolver, uri, MAX_LONG_EDGE);
        Bitmap output = original;
        try {
            if (original.hasAlpha()) {
                output = Bitmap.createBitmap(original.getWidth(), original.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(output);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(original, 0, 0, null);
            }
            try (FileOutputStream stream = new FileOutputStream(destination)) {
                if (!output.compress(Bitmap.CompressFormat.JPEG, 91, stream)) {
                    throw new IOException("Could not convert photo to JPEG");
                }
            }
        } finally {
            if (output != original) output.recycle();
            original.recycle();
        }
    }
}
