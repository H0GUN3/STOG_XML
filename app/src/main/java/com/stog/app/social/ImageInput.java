package com.stog.app.social;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/** Gallery pictures turned into upright JPEG files within the server's 2048 px / 4 MB image limits. Call off the main thread. */
public final class ImageInput {
    private static final int MAX_EDGE = 2048;
    private static final long MAX_BYTES = 4L * 1024L * 1024L;

    private ImageInput() { }

    public static File jpegForUpload(ContentResolver resolver, Uri uri, File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Private directory unavailable");
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) { if (input == null) throw new IOException("Selected image unavailable"); BitmapFactory.decodeStream(input, null, bounds); }
        if (bounds.outWidth < 1 || bounds.outHeight < 1) throw new IOException("Image cannot be decoded");
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= MAX_EDGE || bounds.outHeight / (sample * 2) >= MAX_EDGE) sample *= 2;
        BitmapFactory.Options decode = new BitmapFactory.Options(); decode.inSampleSize = sample;
        Bitmap bitmap;
        try (InputStream input = resolver.openInputStream(uri)) { bitmap = input == null ? null : BitmapFactory.decodeStream(input, null, decode); }
        if (bitmap == null) throw new IOException("Image cannot be decoded");
        int orientation;
        try (InputStream input = resolver.openInputStream(uri)) { orientation = input == null ? ExifInterface.ORIENTATION_NORMAL : new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL); }
        Bitmap upright = applyOrientation(bitmap, orientation);
        float scale = Math.min(1f, MAX_EDGE / (float) Math.max(upright.getWidth(), upright.getHeight()));
        Bitmap sized = scale < 1f ? Bitmap.createScaledBitmap(upright, Math.round(upright.getWidth() * scale), Math.round(upright.getHeight() * scale), true) : upright;
        if (sized != upright) upright.recycle();
        File target = new File(directory, "upload-" + UUID.randomUUID() + ".jpg");
        try {
            for (int quality = 88; ; quality -= 12) {
                try (FileOutputStream output = new FileOutputStream(target)) { sized.compress(Bitmap.CompressFormat.JPEG, quality, output); }
                if (target.length() <= MAX_BYTES) return target;
                if (quality <= 40) throw new IOException("Image too large");
            }
        } catch (IOException failure) {
            target.delete();
            throw failure;
        } finally { sized.recycle(); }
    }

    /** Returns the bitmap rotated/flipped per its EXIF orientation; the input is recycled when a new bitmap is made. */
    public static Bitmap applyOrientation(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1, 1);
            case ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1, -1);
            case ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90); matrix.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90);
            case ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90); matrix.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270);
            default -> { return bitmap; }
        }
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (rotated != bitmap) bitmap.recycle();
        return rotated;
    }
}
