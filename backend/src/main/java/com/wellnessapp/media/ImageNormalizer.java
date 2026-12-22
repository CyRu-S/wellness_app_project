package com.wellnessapp.media;

import com.wellnessapp.exception.BadRequestException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import javax.imageio.*;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.FileImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;

@Component
public class ImageNormalizer {
    private final MediaProperties settings;
    private final Semaphore slots = new Semaphore(1, true);
    public ImageNormalizer(MediaProperties settings) { this.settings = settings; }
    public Normalized normalize(MultipartFile upload) {
        if (upload == null || upload.isEmpty()) throw new BadRequestException("A photo is required");
        String type = upload.getContentType() == null ? "" : upload.getContentType().toLowerCase(Locale.ROOT);
        if (!Set.of("image/jpeg", "image/png", "image/webp").contains(type)) throw new BadRequestException("Use a JPEG, PNG, or WebP image");
        if (upload.getSize() > settings.getMaxImageBytes()) throw new BadRequestException("Photos must be 10 MB or smaller");
        try {
            if (!slots.tryAcquire(500, java.util.concurrent.TimeUnit.MILLISECONDS)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "Another photo is processing; retry shortly");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        }
        Path source = null, full = null, thumb = null;
        try {
            source = Files.createTempFile("mr-care-media-", ".upload");
            try (var input = upload.getInputStream(); var output = Files.newOutputStream(source)) {
                long remaining = settings.getMaxImageBytes();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer, 0, (int)Math.min(buffer.length, remaining + 1))) != -1) {
                    remaining -= count;
                    if (remaining < 0) throw new BadRequestException("Photos must be 10 MB or smaller");
                    output.write(buffer, 0, count);
                }
            }
            validateContainer(source, type);
            BufferedImage decoded;
            try (var input = new FileImageInputStream(source.toFile())) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new BadRequestException("The uploaded file is not a valid image");
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!((type.equals("image/jpeg") && (format.equals("jpeg") || format.equals("jpg")))
                            || (type.equals("image/png") && format.equals("png")) || (type.equals("image/webp") && format.equals("webp"))))
                        throw new BadRequestException("Image content does not match its type");
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width < 1 || height < 1 || width > settings.getMaxSourceDimension() || height > settings.getMaxSourceDimension()
                            || (long)width * height > settings.getMaxSourcePixels()) throw new BadRequestException("Photo dimensions are too large");
                    var parameters = reader.getDefaultReadParam();
                    int sample = Math.max(1, Math.max(width, height) / settings.getMaxDimension());
                    parameters.setSourceSubsampling(sample, sample, 0, 0);
                    decoded = reader.read(0, parameters);
                    if (decoded == null) throw new BadRequestException("The uploaded file is not a valid image");
                } finally { reader.dispose(); }
            }
            decoded = ExifOrientation.apply(decoded, type.equals("image/jpeg") ? ExifOrientation.read(source) : 1);
            try {
                full = Files.createTempFile("mr-care-media-", ".jpg");
                thumb = Files.createTempFile("mr-care-media-", ".jpg");
                jpeg(decoded, full, settings.getMaxDimension());
                jpeg(decoded, thumb, settings.getThumbnailDimension());
            } finally { decoded.flush(); }
            return new Normalized(full, thumb, Files.size(full), sha256(full), Files.size(thumb), sha256(thumb));
        } catch (BadRequestException | org.springframework.web.server.ResponseStatusException error) { delete(full); delete(thumb); throw error; }
        catch (IOException | RuntimeException error) { delete(full); delete(thumb); throw new BadRequestException("The uploaded file is not a valid image"); }
        finally { delete(source); slots.release(); }
    }
    private void validateContainer(Path source, String type) throws IOException {
        try (var file = new java.io.RandomAccessFile(source.toFile(),"r")) {
            long size=file.length();
            if (type.equals("image/jpeg")) {
                if (size<4 || file.readUnsignedShort()!=0xffd8) throw new BadRequestException("Invalid JPEG image");
                file.seek(size-2);
                if (file.readUnsignedShort()!=0xffd9) throw new BadRequestException("Incomplete JPEG image");
            } else if (type.equals("image/png")) {
                if (size<20 || file.readLong()!=0x89504e470d0a1a0aL) throw new BadRequestException("Invalid PNG image");
                file.seek(size-12);
                if (file.readInt()!=0 || file.readInt()!=0x49454e44 || file.readInt()!=0xae426082) throw new BadRequestException("Incomplete PNG image");
            } else {
                if (size<12 || file.readInt()!=0x52494646) throw new BadRequestException("Invalid WebP image");
                long declared=Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()))+8;
                if (declared!=size || file.readInt()!=0x57454250) throw new BadRequestException("Incomplete WebP image");
            }
        }
    }

    private void jpeg(BufferedImage source, Path output, int limit) throws IOException {
        double scale = Math.min(1, (double)limit / Math.max(source.getWidth(), source.getHeight()));
        var target = new BufferedImage(Math.max(1, (int)(source.getWidth()*scale)), Math.max(1, (int)(source.getHeight()*scale)), BufferedImage.TYPE_INT_RGB);
        var graphics = target.createGraphics();
        try {
            graphics.setColor(Color.WHITE); graphics.fillRect(0,0,target.getWidth(),target.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, target.getWidth(), target.getHeight(), null);
        } finally { graphics.dispose(); }
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var stream = new FileImageOutputStream(output.toFile())) {
            writer.setOutput(stream);
            var parameters = writer.getDefaultWriteParam();
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); parameters.setCompressionQuality(.85f);
            writer.write(null, new IIOImage(target, null, null), parameters);
        } finally { writer.dispose(); target.flush(); }
    }
    public static String sha256(Path file) throws IOException {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file)) { byte[] buffer = new byte[8192]; int count; while ((count=input.read(buffer))!=-1) hash.update(buffer,0,count); }
            return HexFormat.of().formatHex(hash.digest());
        } catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private static void delete(Path file) {
        if (file != null) try { Files.deleteIfExists(file); } catch (IOException error) { throw new IllegalStateException("Unable to remove temporary photo", error); }
    }
    public record Normalized(Path full, Path thumbnail, long size, String hash, long thumbnailSize, String thumbnailHash) implements AutoCloseable {
        @Override public void close() { try { delete(full); } finally { delete(thumbnail); } }
    }
}
