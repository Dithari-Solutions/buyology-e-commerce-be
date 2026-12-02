package com.buyology.ecommerce.common.utils;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

/** Image bytes for the upload tests, including the hostile ones. Built here so none are checked in. */
public final class ImageFixtures {

    private static final byte GRAYSCALE = 0;
    private static final byte RGB = 2;

    private ImageFixtures() {
    }

    /** A real image, encoded by ImageIO: "png" or "jpeg". */
    public static byte[] encoded(String format, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        return encode(image, format);
    }

    public static byte[] encode(BufferedImage image, String format) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, format, out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * A valid PNG header declaring any size, with a stub of image data behind it: well under 100
     * bytes. Grayscale, so that 30000x30000 is one 900 MB array ImageIO really tries to allocate; in
     * RGB that much overflows an int and is refused before it can do any harm.
     */
    public static byte[] pngDeclaring(int width, int height) {
        ByteArrayOutputStream out = pngStart(width, height, GRAYSCALE);
        chunk(out, "IDAT", deflate(new byte[16]));
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    /** A complete, decodable, all-black RGB PNG of any size. Tiny on disk, huge once decoded. */
    public static byte[] flatPng(int width, int height) {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressed)) {
            byte[] row = new byte[1 + width * 3];
            for (int y = 0; y < height; y++) {
                deflater.write(row);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ByteArrayOutputStream out = pngStart(width, height, RGB);
        chunk(out, "IDAT", compressed.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    /**
     * A baseline TIFF of any size in about 200 bytes, with one strip covering the whole image, which
     * makes the reader's unit of decoding the image. The strip's data stops short, as a bomb's would.
     */
    public static byte[] oneStripTiff(int width, int height, int bitsPerSample, int samplesPerPixel) {
        int entries = 9;
        int bitsAt = 8 + 2 + entries * 12 + 4;
        int stripAt = bitsAt + samplesPerPixel * 2;
        int stripBytes = 64;
        ByteBuffer tiff = ByteBuffer.allocate(stripAt + stripBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        tiff.putShort((short) entries);
        tiffLong(tiff, 256, width);
        tiffLong(tiff, 257, height);
        tiff.putShort((short) 258).putShort((short) 3).putInt(samplesPerPixel).putInt(bitsAt);
        tiffShort(tiff, 259, 1); // no compression
        tiffShort(tiff, 262, 2); // RGB
        tiffLong(tiff, 273, stripAt);
        tiffShort(tiff, 277, samplesPerPixel);
        tiffLong(tiff, 278, height); // rows per strip: all of them
        tiffLong(tiff, 279, stripBytes);
        tiff.putInt(0);
        for (int i = 0; i < samplesPerPixel; i++) {
            tiff.putShort((short) bitsPerSample);
        }
        return tiff.array();
    }

    private static void tiffLong(ByteBuffer tiff, int tag, int value) {
        tiff.putShort((short) tag).putShort((short) 4).putInt(1).putInt(value);
    }

    private static void tiffShort(ByteBuffer tiff, int tag, int value) {
        tiff.putShort((short) tag).putShort((short) 3).putInt(1).putShort((short) value).putShort((short) 0);
    }

    /** A real progressive JPEG, as encoders write them: ten scans for a colour image. */
    public static byte[] progressiveJpeg(BufferedImage image) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /**
     * A progressive JPEG with its size rewritten and its second scan repeated. A scan costs the sender a
     * few dozen bytes, and each one is a full pass over the image for the decoder.
     */
    public static byte[] progressiveJpegOf(int edge, int repeatedScans) {
        byte[] jpeg = progressiveJpeg(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB));
        List<Integer> scans = new ArrayList<>();
        for (int i = 0; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF) {
                int marker = jpeg[i + 1] & 0xFF;
                if (marker == 0xC2) { // start of a progressive frame: precision, height, width
                    ByteBuffer.wrap(jpeg, i + 5, 4).putShort((short) edge).putShort((short) edge);
                } else if (marker == 0xDA) { // start of a scan
                    scans.add(i);
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, scans.get(1));
        for (int i = 0; i < repeatedScans; i++) {
            out.write(jpeg, scans.get(1), scans.get(2) - scans.get(1));
        }
        out.write(0xFF);
        out.write(0xD9); // end of image
        return out.toByteArray();
    }

    /** An ISO-BMFF file start: the ftyp box that HEIC, HEIF, AVIF and MP4 all open with. */
    public static byte[] isoFile(String majorBrand, String... compatibleBrands) {
        ByteBuffer box = ByteBuffer.allocate(16 + 4 * compatibleBrands.length);
        box.putInt(box.capacity());
        box.put("ftyp".getBytes(StandardCharsets.ISO_8859_1));
        box.put(majorBrand.getBytes(StandardCharsets.ISO_8859_1));
        box.putInt(0);
        for (String brand : compatibleBrands) {
            box.put(brand.getBytes(StandardCharsets.ISO_8859_1));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(box.array());
        out.writeBytes(new byte[64]);
        return out.toByteArray();
    }

    /** The first bytes of a lossless WebP declaring any size. */
    public static byte[] webpDeclaring(int width, int height) {
        int size = (width - 1) | ((height - 1) << 14);
        // Zero padding after the size: the plugin's bit reader fills itself eight bytes at a time.
        ByteBuffer webp = ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        webp.put("RIFF".getBytes(StandardCharsets.ISO_8859_1)).putInt(56);
        webp.put("WEBP".getBytes(StandardCharsets.ISO_8859_1));
        webp.put("VP8L".getBytes(StandardCharsets.ISO_8859_1)).putInt(44);
        webp.put((byte) 0x2F).putInt(size);
        return webp.array();
    }

    private static ByteArrayOutputStream pngStart(int width, int height, byte colourType) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        chunk(out, "IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put((byte) 8).put(colourType).put((byte) 0).put((byte) 0).put((byte) 0).array());
        return out;
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] name = type.getBytes(StandardCharsets.ISO_8859_1);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
        out.writeBytes(name);
        out.writeBytes(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    private static byte[] deflate(byte[] data) {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressed)) {
            deflater.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return compressed.toByteArray();
    }
}
