package com.example.ykdsummer.common.graphics;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import org.junit.jupiter.api.Test;

class CjkFontsTest {
    @Test
    void bundledChineseFontRendersBoardAndPreviewLabelsWithoutMissingGlyphs() {
        String sample = "搭配 上衣 下装 外套 连身装 鞋 单品 衣橱预览 - 第 5 页 左上 右上 左下 右下";
        Font bold = CjkFonts.sans(Font.BOLD, 28f);
        Font plain = CjkFonts.sans(Font.PLAIN, 20f);

        assertThat(bold.getFamily()).contains("HarmonyOS Sans SC");
        assertThat(bold.canDisplayUpTo(sample)).isEqualTo(-1);
        assertThat(plain.canDisplayUpTo(sample)).isEqualTo(-1);

        FontRenderContext context = new FontRenderContext(null, true, true);
        assertAllGlyphsPresent(bold, context, "搭配 5");
        assertAllGlyphsPresent(plain, context, "外套下装上衣");
        assertThat(glyphCodes(plain, context, "外套"))
                .isNotEqualTo(glyphCodes(plain, context, "下装"));
    }

    private static void assertAllGlyphsPresent(Font font, FontRenderContext context, String text) {
        int missing = font.getMissingGlyphCode();
        for (int code : glyphCodes(font, context, text)) {
            assertThat(code).isNotEqualTo(missing);
        }
    }

    private static int[] glyphCodes(Font font, FontRenderContext context, String text) {
        GlyphVector vector = font.createGlyphVector(context, text);
        return vector.getGlyphCodes(0, vector.getNumGlyphs(), null);
    }
}
