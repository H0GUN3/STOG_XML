package com.stog.app.trip;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/** Foreground-only copy and sampled preview of one user-selected document. */
final class CoverInput {
    /** Bound on the temporary private copy of the pick; the uploaded JPEG is far smaller. */
    static final long MAX_SOURCE_BYTES = 40L * 1024L * 1024L;
    record Prepared(File file, String mediaType, String sha256, Bitmap preview) {}

    private CoverInput() { }

    interface OrientationReader { int orientation(File file) throws IOException; }
    private static final OrientationReader EXIF_ORIENTATION = file -> { try (FileInputStream input = new FileInputStream(file)) { return new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL); } };

    static Prepared copyAndPreview(ContentResolver resolver, Uri uri, String mediaType, File directory) throws IOException { return copyAndPreview(resolver, uri, mediaType, directory, EXIF_ORIENTATION); }
    /** Previews the pick as selected and uploads one upright JPEG frame (the path posts use), so multi-frame, rotated, or oversized camera files are accepted. */
    static Prepared copyAndPreview(ContentResolver resolver, Uri uri, String mediaType, File directory, OrientationReader orientationReader) throws IOException {
        if (mediaType == null || !mediaType.startsWith("image/")) throw new IOException("Unsupported image type");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Private directory unavailable");
        File source = new File(directory, "cover-" + UUID.randomUUID());
        File upload = null; Bitmap preview = null;
        try {
            try (InputStream input = resolver.openInputStream(uri); FileOutputStream output = new FileOutputStream(source)) {
                if (input == null) throw new IOException("Selected document unavailable");
                byte[] buffer = new byte[8192]; long total = 0;
                for (int read; (read = input.read(buffer)) != -1;) {
                    total += read;
                    if (total > MAX_SOURCE_BYTES) throw new IOException("Cover exceeds limit");
                    output.write(buffer, 0, read);
                }
                if (total == 0) throw new IOException("Empty cover");
            }
            preview = sampledPreview(source, orientationReader);
            if (preview == null) throw new IOException("Image cannot be decoded");
            upload = com.stog.app.social.ImageInput.jpegForUpload(resolver, Uri.fromFile(source), directory);
            return new Prepared(upload, "image/jpeg", sha256(upload), preview);
        } catch (IOException | RuntimeException exception) {
            if (preview != null && !preview.isRecycled()) preview.recycle();
            if (upload != null) upload.delete();
            throw exception;
        } finally { source.delete(); }
    }

    private static String sha256(File file) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException exception) { throw new IOException(exception); }
        try (FileInputStream input = new FileInputStream(file)) { byte[] buffer = new byte[8192]; for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read); }
        return hex(digest.digest());
    }

    private static Bitmap sampledPreview(File file, OrientationReader orientationReader) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        if (bounds.outWidth < 1 || bounds.outHeight < 1) return null;
        int sample = 1;
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2;
        BitmapFactory.Options decode = new BitmapFactory.Options(); decode.inSampleSize = sample; decode.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), decode);
        if (bitmap == null) return null;
        try {
            return com.stog.app.social.ImageInput.applyOrientation(bitmap, orientationReader.orientation(file));
        } catch (IOException | RuntimeException exception) {
            if (!bitmap.isRecycled()) bitmap.recycle();
            throw exception;
        }
    }

    private static String hex(byte[] value) { StringBuilder text = new StringBuilder(value.length * 2); for (byte item : value) text.append(String.format(java.util.Locale.ROOT, "%02x", item)); return text.toString(); }
}
