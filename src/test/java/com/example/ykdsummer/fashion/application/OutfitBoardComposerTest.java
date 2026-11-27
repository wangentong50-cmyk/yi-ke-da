package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;

class OutfitBoardComposerTest {
    static java.util.stream.Stream<String> upperCategories() {
        return java.util.stream.Stream.concat(WardrobeSearchCriteria.categories("TOP").stream(),
                WardrobeSearchCriteria.categories("OUTERWEAR").stream()).distinct().sorted();
    }

    @ParameterizedTest
    @MethodSource("upperCategories")
    void everyUpperCategoryIsAbovePantsEvenWhenPantsAreTheFirstAnchor(String category) throws Exception {
        BufferedImage board = ImageIO.read(new ByteArrayInputStream(OutfitBoardComposer.compose(List.of(
                new OutfitBoardComposer.Source("BOTTOM", solid(Color.BLUE, 180, 320)),
                new OutfitBoardComposer.Source(category, solid(Color.RED, 260, 180))), 1)));
        assertThat(new Color(board.getRGB(500, 350))).isEqualTo(Color.RED);
        assertThat(new Color(board.getRGB(500, 900))).isEqualTo(Color.BLUE);
    }

    static java.util.stream.Stream<String> lowerCategories() {
        return java.util.stream.Stream.concat(WardrobeSearchCriteria.categories("BOTTOM").stream(),
                java.util.stream.Stream.of("PANTS", "BOTTOMS", " jeans ")).distinct().sorted();
    }

    @ParameterizedTest
    @MethodSource("lowerCategories")
    void everyLowerCategoryStaysBelowAHoodie(String category) throws Exception {
        BufferedImage board = ImageIO.read(new ByteArrayInputStream(OutfitBoardComposer.compose(List.of(
                new OutfitBoardComposer.Source(category, solid(Color.BLUE, 180, 320)),
                new OutfitBoardComposer.Source(" hoodie ", solid(Color.RED, 260, 180))), 1)));
        assertThat(new Color(board.getRGB(500, 350))).isEqualTo(Color.RED);
        assertThat(new Color(board.getRGB(500, 900))).isEqualTo(Color.BLUE);
    }

    @Test void threeGarmentsAndUnknownItemsKeepTheirOwnPixelsInWearOrder() throws Exception {
        BufferedImage board = ImageIO.read(new ByteArrayInputStream(OutfitBoardComposer.compose(List.of(
                new OutfitBoardComposer.Source("UNKNOWN", solid(Color.YELLOW, 200, 200)),
                new OutfitBoardComposer.Source("BOTTOM", solid(Color.BLUE, 200, 200)),
                new OutfitBoardComposer.Source("OUTERWEAR", solid(Color.GREEN, 200, 200)),
                new OutfitBoardComposer.Source("TOP", solid(Color.RED, 200, 200))), 1)));
        assertThat(new Color(board.getRGB(500, 200))).isEqualTo(Color.RED);
        assertThat(new Color(board.getRGB(500, 500))).isEqualTo(Color.GREEN);
        assertThat(new Color(board.getRGB(500, 780))).isEqualTo(Color.BLUE);
        assertThat(new Color(board.getRGB(500, 1020))).isEqualTo(Color.YELLOW);
    }

    @Test
    void composesAStableNonBlankBoardFromRealGarmentPixels() throws Exception {
        byte[] result = OutfitBoardComposer.compose(List.of(
                new OutfitBoardComposer.Source("TOP", solid(Color.RED, 260, 180)),
                new OutfitBoardComposer.Source("BOTTOM", solid(Color.BLUE, 180, 320))), 2);

        BufferedImage board = ImageIO.read(new ByteArrayInputStream(result));

        assertThat(board).isNotNull();
        assertThat(board.getWidth()).isEqualTo(900);
        assertThat(board.getHeight()).isEqualTo(1200);
        assertThat(countPixels(board, color -> color.getRed() > 180 && color.getGreen() < 120)).isPositive();
        assertThat(countPixels(board, color -> color.getBlue() > 180 && color.getGreen() < 160)).isPositive();
    }

    private static byte[] solid(Color color, int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private static int countPixels(
            BufferedImage image,
            java.util.function.Predicate<Color> predicate
    ) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y += 4) {
            for (int x = 0; x < image.getWidth(); x += 4) {
                if (predicate.test(new Color(image.getRGB(x, y)))) count++;
            }
        }
        return count;
    }
}
