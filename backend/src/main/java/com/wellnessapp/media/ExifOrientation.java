package com.wellnessapp.media;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.awt.image.BufferedImage;
import java.awt.geom.AffineTransform;

/** Reads only bounded JPEG APP1 metadata. Decoding and output allocation have separate limits. */
final class ExifOrientation {
    static int read(Path source) throws IOException {
        try (var input = new DataInputStream(Files.newInputStream(source))) {
            if (input.readUnsignedShort() != 0xffd8) return 1;
            while (true) {
                if (input.readUnsignedByte() != 0xff) return 1;
                int marker; do { marker = input.readUnsignedByte(); } while (marker == 0xff);
                if (marker == 0xda || marker == 0xd9) return 1;
                if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd8)) continue;
                int length = input.readUnsignedShort()-2;
                if (length < 0) return 1;
                if (marker == 0xe1) {
                    byte[] bytes = input.readNBytes(length);
                    if (bytes.length != length) return 1;
                    if (length > 14 && bytes[0]=='E' && bytes[1]=='x' && bytes[2]=='i' && bytes[3]=='f' && bytes[4]==0 && bytes[5]==0) {
                        var tiff = ByteBuffer.wrap(bytes,6,length-6).slice();
                        if (tiff.get(0)=='I' && tiff.get(1)=='I') tiff.order(ByteOrder.LITTLE_ENDIAN);
                        else if (tiff.get(0)=='M' && tiff.get(1)=='M') tiff.order(ByteOrder.BIG_ENDIAN);
                        else return 1;
                        if (tiff.getShort(2)!=42) return 1;
                        long offset = Integer.toUnsignedLong(tiff.getInt(4));
                        if (offset > tiff.limit()-2) return 1;
                        int entries = Short.toUnsignedInt(tiff.getShort((int)offset));
                        for (int i=0;i<entries;i++) {
                            long entry=offset+2L+12L*i;
                            if (entry > tiff.limit()-12) return 1;
                            int start=(int)entry;
                            if (Short.toUnsignedInt(tiff.getShort(start))==0x0112 && tiff.getShort(start+2)==3 && tiff.getInt(start+4)==1) {
                                int value=Short.toUnsignedInt(tiff.getShort(start+8));return value>=1 && value<=8 ? value : 1;
                            }
                        }
                    }
                } else input.skipNBytes(length);
            }
        } catch (EOFException error) { return 1; }
    }
    static BufferedImage apply(BufferedImage source, int orientation) {
        if (orientation==1) return source;
        int w=source.getWidth(),h=source.getHeight();
        var output = new BufferedImage(orientation>=5?h:w,orientation>=5?w:h,BufferedImage.TYPE_INT_RGB);
        AffineTransform transform = switch(orientation) {
            case 2 -> new AffineTransform(-1,0,0,1,w,0);
            case 3 -> new AffineTransform(-1,0,0,-1,w,h);
            case 4 -> new AffineTransform(1,0,0,-1,0,h);
            case 5 -> new AffineTransform(0,1,1,0,0,0);
            case 6 -> new AffineTransform(0,1,-1,0,h,0);
            case 7 -> new AffineTransform(0,-1,-1,0,h,w);
            case 8 -> new AffineTransform(0,-1,1,0,0,w);
            default -> new AffineTransform();
        };
        var graphics=output.createGraphics();
        try { graphics.drawImage(source,transform,null); } finally { graphics.dispose(); source.flush(); }
        return output;
    }
}
