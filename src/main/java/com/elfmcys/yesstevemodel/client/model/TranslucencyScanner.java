package com.elfmcys.yesstevemodel.client.model;

import com.elfmcys.yesstevemodel.core.format.RawYsmModel;

import java.awt.image.BufferedImage;

/**
 * 贴图半透明扫描器，检测每个面的 UV 覆盖区域是否存在透明/半透明像素
 * <p>
 * 结果用于渲染方式的选择与面的剔除优化
 */
class TranslucencyScanner {
    static final int FLAG_VISIBLE = 1;
    static final int FLAG_HAS_HOLE = 2;
    static final int FLAG_TRANSLUCENT = 4;

    private static final int TILE_SIZE = 8;

    private final AlphaIndex[] indexes;
    private final boolean[] results;

    TranslucencyScanner(BufferedImage[] images, int expectedCount) {
        this.indexes = new AlphaIndex[images.length];
        for (int i = 0; i < images.length; i++) {
            if (images[i] != null) {
                this.indexes[i] = new AlphaIndex(images[i]);
            }
        }
        this.results = new boolean[Math.max(expectedCount, indexes.length)];
    }

    private TranslucencyScanner(AlphaIndex[] indexes, int expectedCount) {
        this.indexes = indexes;
        this.results = new boolean[Math.max(expectedCount, indexes.length)];
    }

    TranslucencyScanner fork(int expectedCount) {
        return new TranslucencyScanner(indexes, expectedCount);
    }

    boolean[] getResults() {
        return results;
    }

    int scan(RawYsmModel.RawFace face) {
        float minU = face.u[0], maxU = face.u[0];
        float minV = face.v[0], maxV = face.v[0];
        for (int i = 1; i < 4; i++) {
            minU = Math.min(minU, face.u[i]);
            maxU = Math.max(maxU, face.u[i]);
            minV = Math.min(minV, face.v[i]);
            maxV = Math.max(maxV, face.v[i]);
        }

        boolean hasValidImage = false;
        boolean hasVisible = false;
        boolean hasHole = false;
        boolean hasTranslucent = false;

        for (int i = 0; i < indexes.length; i++) {
            AlphaIndex index = indexes[i];
            if (index == null) {
                continue;
            }
            hasValidImage = true;

            int imgW = index.width;
            int imgH = index.height;

            int startX = (int) Math.floor(minU * imgW + 0.01f);
            int endX = (int) Math.floor(maxU * imgW - 0.01f);
            if (endX < startX) {
                endX = startX;
            }
            int startY = (int) Math.floor(minV * imgH + 0.01f);
            int endY = (int) Math.floor(maxV * imgH - 0.01f);
            if (endY < startY) {
                endY = startY;
            }

            startX = Math.max(0, Math.min(startX, imgW - 1));
            endX = Math.max(0, Math.min(endX, imgW - 1));
            startY = Math.max(0, Math.min(startY, imgH - 1));
            endY = Math.max(0, Math.min(endY, imgH - 1));

            int flags = index.query(startX, endX, startY, endY);
            hasVisible |= (flags & FLAG_VISIBLE) != 0;
            hasHole |= (flags & FLAG_HAS_HOLE) != 0;
            hasTranslucent |= (flags & FLAG_TRANSLUCENT) != 0;

            if (hasTranslucent) {
                results[i] = true;
            }
        }

        if (!hasValidImage) {
            return FLAG_VISIBLE;
        }

        int mask = 0;
        if (hasVisible) {
            mask |= FLAG_VISIBLE;
        }
        if (hasHole) {
            mask |= FLAG_HAS_HOLE;
        }
        if (hasTranslucent) {
            mask |= FLAG_TRANSLUCENT;
        }
        return mask;
    }

    private static final class AlphaIndex {
        private final int width;
        private final int height;
        private final byte[] pixelFlags;
        private final int tileColumns;
        private final int prefixStride;
        private final int[] visiblePrefix;
        private final int[] holePrefix;
        private final int[] translucentPrefix;

        AlphaIndex(BufferedImage image) {
            this.width = image.getWidth();
            this.height = image.getHeight();
            this.pixelFlags = new byte[width * height];
            this.tileColumns = (width + TILE_SIZE - 1) / TILE_SIZE;
            int tileRows = (height + TILE_SIZE - 1) / TILE_SIZE;
            this.prefixStride = tileColumns + 1;

            byte[] tileFlags = new byte[tileColumns * tileRows];
            int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
            for (int y = 0; y < height; y++) {
                int tileRowOffset = (y / TILE_SIZE) * tileColumns;
                int pixelRowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    byte flags = (byte) flagsForAlpha((pixels[pixelRowOffset + x] >>> 24) & 0xFF);
                    pixelFlags[pixelRowOffset + x] = flags;
                    tileFlags[tileRowOffset + x / TILE_SIZE] |= flags;
                }
            }

            int prefixSize = prefixStride * (tileRows + 1);
            this.visiblePrefix = new int[prefixSize];
            this.holePrefix = new int[prefixSize];
            this.translucentPrefix = new int[prefixSize];

            for (int tileY = 0; tileY < tileRows; tileY++) {
                int visibleCount = 0;
                int holeCount = 0;
                int translucentCount = 0;
                int tileRowOffset = tileY * tileColumns;
                int prefixRowOffset = (tileY + 1) * prefixStride;
                int previousPrefixRowOffset = tileY * prefixStride;

                for (int tileX = 0; tileX < tileColumns; tileX++) {
                    int flags = tileFlags[tileRowOffset + tileX];
                    if ((flags & FLAG_VISIBLE) != 0) {
                        visibleCount++;
                    }
                    if ((flags & FLAG_HAS_HOLE) != 0) {
                        holeCount++;
                    }
                    if ((flags & FLAG_TRANSLUCENT) != 0) {
                        translucentCount++;
                    }

                    int prefixIndex = prefixRowOffset + tileX + 1;
                    visiblePrefix[prefixIndex] = visiblePrefix[previousPrefixRowOffset + tileX + 1] + visibleCount;
                    holePrefix[prefixIndex] = holePrefix[previousPrefixRowOffset + tileX + 1] + holeCount;
                    translucentPrefix[prefixIndex] = translucentPrefix[previousPrefixRowOffset + tileX + 1] + translucentCount;
                }
            }
        }

        int query(int startX, int endX, int startY, int endY) {
            int fullStartX = ((startX + TILE_SIZE - 1) / TILE_SIZE) * TILE_SIZE;
            int fullEndX = ((endX + 1) / TILE_SIZE) * TILE_SIZE;
            int fullStartY = ((startY + TILE_SIZE - 1) / TILE_SIZE) * TILE_SIZE;
            int fullEndY = ((endY + 1) / TILE_SIZE) * TILE_SIZE;

            if (fullStartX >= fullEndX || fullStartY >= fullEndY) {
                return scanPixels(startX, endX, startY, endY, 0);
            }

            int flags = queryFullTiles(fullStartX / TILE_SIZE, fullEndX / TILE_SIZE, fullStartY / TILE_SIZE, fullEndY / TILE_SIZE);
            if (flags == FLAG_VISIBLE + FLAG_HAS_HOLE + FLAG_TRANSLUCENT) {
                return flags;
            }
            flags = scanPixels(startX, endX, startY, fullStartY - 1, flags);
            if (flags == FLAG_VISIBLE + FLAG_HAS_HOLE + FLAG_TRANSLUCENT) {
                return flags;
            }
            flags = scanPixels(startX, endX, fullEndY, endY, flags);
            if (flags == FLAG_VISIBLE + FLAG_HAS_HOLE + FLAG_TRANSLUCENT) {
                return flags;
            }
            flags = scanPixels(startX, fullStartX - 1, fullStartY, fullEndY - 1, flags);
            if (flags == FLAG_VISIBLE + FLAG_HAS_HOLE + FLAG_TRANSLUCENT) {
                return flags;
            }
            return scanPixels(fullEndX, endX, fullStartY, fullEndY - 1, flags);
        }

        private int queryFullTiles(int startTileX, int endTileX, int startTileY, int endTileY) {
            int flags = 0;
            if (prefixCount(visiblePrefix, startTileX, endTileX, startTileY, endTileY) > 0) {
                flags |= FLAG_VISIBLE;
            }
            if (prefixCount(holePrefix, startTileX, endTileX, startTileY, endTileY) > 0) {
                flags |= FLAG_HAS_HOLE;
            }
            if (prefixCount(translucentPrefix, startTileX, endTileX, startTileY, endTileY) > 0) {
                flags |= FLAG_TRANSLUCENT;
            }
            return flags;
        }

        private int prefixCount(int[] prefix, int startTileX, int endTileX, int startTileY, int endTileY) {
            int topLeft = startTileY * prefixStride + startTileX;
            int topRight = startTileY * prefixStride + endTileX;
            int bottomLeft = endTileY * prefixStride + startTileX;
            int bottomRight = endTileY * prefixStride + endTileX;
            return prefix[bottomRight] - prefix[topRight] - prefix[bottomLeft] + prefix[topLeft];
        }

        private int scanPixels(int startX, int endX, int startY, int endY, int flags) {
            if (startX > endX || startY > endY) {
                return flags;
            }
            for (int y = startY; y <= endY; y++) {
                int rowOffset = y * width;
                for (int x = startX; x <= endX; x++) {
                    flags |= pixelFlags[rowOffset + x];
                    if (flags == FLAG_VISIBLE + FLAG_HAS_HOLE + FLAG_TRANSLUCENT) {
                        return flags;
                    }
                }
            }
            return flags;
        }

        private static int flagsForAlpha(int alpha) {
            if (alpha == 0) {
                return FLAG_HAS_HOLE;
            }
            if (alpha == 255) {
                return FLAG_VISIBLE;
            }
            return FLAG_VISIBLE | FLAG_HAS_HOLE | FLAG_TRANSLUCENT;
        }
    }
}
