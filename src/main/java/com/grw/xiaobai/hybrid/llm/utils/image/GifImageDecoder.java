package com.grw.xiaobai.hybrid.llm.utils.image;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/**
 * 极简 GIF 首帧解码器：JDK 8 GIFImageReader 遇到部分 GIF 的 LZW 流会抛
 * ArrayIndexOutOfBoundsException: 4096，这里作为缩略图生成的兜底。
 */
public final class GifImageDecoder {
    private static final int MAX_PIXELS = 16_000_000;
    private static final int MAX_LZW_CODES = 4096;

    private GifImageDecoder() {
    }

    public static BufferedImage decodeFirstFrame(File file) throws IOException {
        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length < 13 || data[0] != 'G' || data[1] != 'I' || data[2] != 'F'
                || data[3] != '8' || (data[4] != '7' && data[4] != '9') || data[5] != 'a') {
            throw new IOException("Not a GIF file");
        }
        int pos = 6;
        int screenWidth = u16(data, pos);
        pos += 2;
        int screenHeight = u16(data, pos);
        pos += 2;
        int packed = u8(data, pos++);
        int bgIndex = u8(data, pos++);
        pos++; // aspect ratio
        if (screenWidth <= 0 || screenHeight <= 0 || (long) screenWidth * screenHeight > MAX_PIXELS) {
            throw new IOException("Invalid GIF screen size");
        }
        int[] globalPalette = null;
        if ((packed & 0x80) != 0) {
            int paletteSize = 2 << (packed & 0x07);
            globalPalette = readPalette(data, pos, paletteSize);
            pos += paletteSize * 3;
        }
        int transparencyIndex = -1;
        while (pos < data.length) {
            int marker = u8(data, pos++);
            if (marker == 0x3B) {
                break;
            }
            if (marker == 0x21) {
                if (pos >= data.length) {
                    throw new IOException("Truncated GIF extension");
                }
                int label = u8(data, pos++);
                if (pos >= data.length) {
                    throw new IOException("Truncated GIF extension block");
                }
                int blockSize = u8(data, pos++);
                if (label == 0xF9 && blockSize >= 4) {
                    int gcePacked = u8(data, pos);
                    int tIndex = u8(data, pos + 3);
                    transparencyIndex = (gcePacked & 0x01) != 0 ? tIndex : -1;
                }
                if (blockSize > 0) {
                    pos += blockSize;
                    pos = skipSubBlocks(data, pos);
                }
            } else if (marker == 0x2C) {
                if (pos + 9 > data.length) {
                    throw new IOException("Truncated GIF image descriptor");
                }
                int left = u16(data, pos);
                pos += 2;
                int top = u16(data, pos);
                pos += 2;
                int width = u16(data, pos);
                pos += 2;
                int height = u16(data, pos);
                pos += 2;
                int imgPacked = u8(data, pos++);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new IOException("Invalid GIF frame size");
                }
                int[] palette = globalPalette;
                if ((imgPacked & 0x80) != 0) {
                    int paletteSize = 2 << (imgPacked & 0x07);
                    palette = readPalette(data, pos, paletteSize);
                    pos += paletteSize * 3;
                }
                if (palette == null) {
                    throw new IOException("GIF missing color table");
                }
                if (pos >= data.length) {
                    throw new IOException("Truncated GIF image data");
                }
                int minCodeSize = u8(data, pos++);
                if (minCodeSize < 2 || minCodeSize > 8) {
                    throw new IOException("Invalid GIF LZW min code size");
                }
                byte[] compressed = readSubBlocks(data, pos);
                int[] indices = decodeLzw(compressed, minCodeSize, width * height);
                return renderFrame(screenWidth, screenHeight, left, top, width, height,
                        (imgPacked & 0x40) != 0, palette, bgIndex, transparencyIndex, indices);
            } else {
                throw new IOException("Unexpected GIF block marker: " + marker);
            }
        }
        throw new IOException("GIF has no image frame");
    }

    private static BufferedImage renderFrame(int screenWidth, int screenHeight, int left, int top,
                                             int width, int height, boolean interlaced, int[] palette,
                                             int bgIndex, int transparencyIndex, int[] indices) {
        boolean transparent = transparencyIndex >= 0 && transparencyIndex < palette.length;
        int[] raster = new int[screenWidth * screenHeight];
        if (!transparent) {
            int bgColor = (bgIndex >= 0 && bgIndex < palette.length) ? palette[bgIndex] : 0;
            for (int i = 0; i < raster.length; i++) {
                raster[i] = bgColor;
            }
        }
        int srcRow = 0;
        if (!interlaced) {
            for (int y = 0; y < height && srcRow < height; y++) {
                writeRow(raster, screenWidth, left, top + y, width, indices, srcRow * width,
                        palette, transparencyIndex);
                srcRow++;
            }
        } else {
            int[] starts = {0, 4, 2, 1};
            int[] steps = {8, 8, 4, 2};
            for (int pass = 0; pass < starts.length && srcRow < height; pass++) {
                for (int y = starts[pass]; y < height && srcRow < height; y += steps[pass]) {
                    writeRow(raster, screenWidth, left, top + y, width, indices, srcRow * width,
                            palette, transparencyIndex);
                    srcRow++;
                }
            }
        }
        BufferedImage image = new BufferedImage(screenWidth, screenHeight,
                transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, screenWidth, screenHeight, raster, 0, screenWidth);
        return image;
    }

    private static void writeRow(int[] raster, int screenWidth, int left, int y, int width,
                                 int[] indices, int srcOffset, int[] palette, int transparencyIndex) {
        if (y < 0 || y * screenWidth >= raster.length) {
            return;
        }
        for (int x = 0; x < width; x++) {
            int px = left + x;
            if (px < 0 || px >= screenWidth) {
                continue;
            }
            int index = indices[srcOffset + x];
            if (index >= palette.length || index == transparencyIndex) {
                continue;
            }
            raster[y * screenWidth + px] = 0xFF000000 | palette[index];
        }
    }

    private static int[] decodeLzw(byte[] packed, int minCodeSize, int expectedPixels) throws IOException {
        int clearCode = 1 << minCodeSize;
        int endCode = clearCode + 1;
        int codeSize = minCodeSize + 1;
        int nextCode = endCode + 1;
        int[] prefix = new int[MAX_LZW_CODES];
        int[] suffix = new int[MAX_LZW_CODES];
        int[] stack = new int[MAX_LZW_CODES + 1];
        int[] output = new int[expectedPixels];
        int outPos = 0;
        int prevCode = -1;
        int firstChar = 0;
        long bitPos = 0;
        long totalBits = (long) packed.length * 8L;
        while (bitPos + codeSize <= totalBits && outPos < expectedPixels) {
            int code = readCode(packed, bitPos, codeSize);
            bitPos += codeSize;
            if (code == clearCode) {
                codeSize = minCodeSize + 1;
                nextCode = endCode + 1;
                prevCode = -1;
                continue;
            }
            if (code == endCode) {
                break;
            }
            int inCode = code;
            int stackSize = 0;
            if (code == nextCode) {
                if (prevCode < 0) {
                    throw new IOException("Invalid GIF LZW stream");
                }
                stack[stackSize++] = firstChar;
                code = prevCode;
            } else if (code > nextCode) {
                throw new IOException("Invalid GIF LZW code: " + code);
            }
            while (code >= clearCode) {
                if (code >= MAX_LZW_CODES || stackSize >= stack.length) {
                    throw new IOException("Invalid GIF LZW dictionary");
                }
                stack[stackSize++] = suffix[code];
                code = prefix[code];
            }
            firstChar = code;
            stack[stackSize++] = firstChar;
            while (stackSize > 0 && outPos < expectedPixels) {
                output[outPos++] = stack[--stackSize];
            }
            if (prevCode >= 0 && nextCode < MAX_LZW_CODES) {
                prefix[nextCode] = prevCode;
                suffix[nextCode] = firstChar;
                nextCode++;
                if (nextCode == (1 << codeSize) && codeSize < 12) {
                    codeSize++;
                }
            }
            prevCode = inCode;
        }
        if (outPos == 0) {
            throw new IOException("GIF frame decoded no pixels");
        }
        return output;
    }

    private static int readCode(byte[] data, long bitPos, int codeSize) {
        long bytePos = bitPos >>> 3;
        int bitOffset = (int) (bitPos & 7);
        int value = 0;
        int bitsRead = 0;
        while (bitsRead < codeSize) {
            int b = data[(int) bytePos] & 0xFF;
            int take = Math.min(8 - bitOffset, codeSize - bitsRead);
            int chunk = (b >> bitOffset) & ((1 << take) - 1);
            value |= chunk << bitsRead;
            bitsRead += take;
            bitOffset = 0;
            bytePos++;
        }
        return value;
    }

    private static int[] readPalette(byte[] data, int pos, int size) throws IOException {
        if (pos + size * 3 > data.length) {
            throw new IOException("Truncated GIF color table");
        }
        int[] palette = new int[size];
        for (int i = 0; i < size; i++) {
            int r = u8(data, pos++);
            int g = u8(data, pos++);
            int b = u8(data, pos++);
            palette[i] = (r << 16) | (g << 8) | b;
        }
        return palette;
    }

    private static byte[] readSubBlocks(byte[] data, int pos) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        while (true) {
            if (pos >= data.length) {
                throw new IOException("Truncated GIF sub-block");
            }
            int len = u8(data, pos++);
            if (len == 0) {
                break;
            }
            if (pos + len > data.length) {
                throw new IOException("Truncated GIF sub-block");
            }
            out.write(data, pos, len);
            pos += len;
        }
        return out.toByteArray();
    }

    private static int skipSubBlocks(byte[] data, int pos) throws IOException {
        while (true) {
            if (pos >= data.length) {
                throw new IOException("Truncated GIF sub-block");
            }
            int len = u8(data, pos++);
            if (len == 0) {
                return pos;
            }
            pos += len;
            if (pos > data.length) {
                throw new IOException("Truncated GIF sub-block");
            }
        }
    }

    private static int u8(byte[] data, int pos) {
        return data[pos] & 0xFF;
    }

    private static int u16(byte[] data, int pos) {
        return (data[pos] & 0xFF) | ((data[pos + 1] & 0xFF) << 8);
    }
}
