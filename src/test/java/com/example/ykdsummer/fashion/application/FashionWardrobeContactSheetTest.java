package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class FashionWardrobeContactSheetTest {

    @Test
    void composesSeveralWardrobeImagesIntoOnePreview() throws IOException {
        byte[] result = FashionWardrobeContactSheet.composePage(List.of(image(Color.BLUE), image(Color.RED)), 2);

        BufferedImage sheet = ImageIO.read(new ByteArrayInputStream(result));
        assertThat(result).isNotEmpty();
        assertThat(sheet).isNotNull();
        assertThat(sheet.getWidth()).isGreaterThan(700);
        assertThat(sheet.getHeight()).isGreaterThan(900);
        assertThat(darkTextPixels(sheet, 12, 16, 280, 52)).isGreaterThan(60);
        assertThat(regionMismatchCount(sheet, 20, 64, 120, 28, 392, 64)).isGreaterThan(30);
    }

    private static int darkTextPixels(BufferedImage image, int minX, int minY, int maxX, int maxY) {
        int count = 0;
        for (int y = minY; y < maxY; y++) {
            for (int x = minX; x < maxX; x++) {
                Color color = new Color(image.getRGB(x, y));
                if (color.getRed() < 160 && color.getGreen() < 160 && color.getBlue() < 160) count++;
            }
        }
        return count;
    }

    private static int regionMismatchCount(BufferedImage image, int x1, int y1, int width, int height, int x2, int y2) {
        int diff = 0;
        for (int dy = 0; dy < height; dy++) {
            for (int dx = 0; dx < width; dx++) {
                if (image.getRGB(x1 + dx, y1 + dy) != image.getRGB(x2 + dx, y2 + dy)) diff++;
            }
        }
        return diff;
    }

    private static byte[] image(Color color) throws IOException {
        BufferedImage image = new BufferedImage(80, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        } finally {
            graphics.dispose();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }
}
