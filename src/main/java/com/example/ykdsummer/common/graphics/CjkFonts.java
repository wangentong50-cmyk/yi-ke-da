package com.example.ykdsummer.common.graphics;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads a bundled CJK sans-serif font so rendered wardrobe/outfit boards never
 * produce tofu boxes in minimal Linux containers without system Chinese fonts.
 */
public final class CjkFonts {
    private static final Logger log = LoggerFactory.getLogger(CjkFonts.class);
    private static final String BUNDLED_FONT_RESOURCE = "org/dromara/pdf/pdfbox/ttf/HarmonyOS_Sans_SC_Regular.ttf";
    private static final String CJK_PROBE = "搭配上衣下装外套连身装鞋单品衣橱预览第页左上右下";
    private static final List<String> PREFERRED_SYSTEM_FAMILIES = List.of(
            "PingFang SC",
            "Noto Sans CJK SC",
            "Noto Sans SC",
            "Source Han Sans SC",
            "Microsoft YaHei",
            "Microsoft YaHei UI",
            "WenQuanYi Micro Hei",
            "WenQuanYi Zen Hei",
            "SimHei",
            "Hiragino Sans GB",
            "Heiti SC",
            "STHeiti"
    );
    private static final Font BASE_FONT = resolveBaseFont();

    private CjkFonts() { }

    /** Returns a CJK-capable sans-serif font in the requested AWT style and point size. */
    public static Font sans(int style, float size) {
        return BASE_FONT.deriveFont(style, size);
    }

    /** Enables smooth text antialiasing on rendered boards and annotated images. */
    public static void enableTextAntialiasing(Graphics2D graphics) {
        if (graphics == null) return;
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    static boolean supportsCjk(Font font) {
        return font != null && font.canDisplayUpTo(CJK_PROBE) == -1;
    }

    private static Font resolveBaseFont() {
        Font bundled = loadBundledFont();
        if (supportsCjk(bundled)) return bundled;
        Font system = findSystemCjkFont();
        if (supportsCjk(system)) return system;
        return new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    }

    private static Font loadBundledFont() {
        for (ClassLoader loader : new ClassLoader[]{CjkFonts.class.getClassLoader(), Thread.currentThread().getContextClassLoader()}) {
            if (loader == null) continue;
            try (InputStream stream = loader.getResourceAsStream(BUNDLED_FONT_RESOURCE)) {
                if (stream == null) continue;
                Font font = Font.createFont(Font.TRUETYPE_FONT, stream);
                if (supportsCjk(font)) return font;
            } catch (FontFormatException | IOException | RuntimeException exception) {
                log.warn("Failed to load bundled CJK font {}", BUNDLED_FONT_RESOURCE, exception);
            }
        }
        return null;
    }

    private static Font findSystemCjkFont() {
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            Set<String> available = Set.of(env.getAvailableFontFamilyNames(Locale.ROOT));
            for (String family : PREFERRED_SYSTEM_FAMILIES) {
                if (!available.contains(family)) continue;
                Font candidate = new Font(family, Font.PLAIN, 12);
                if (supportsCjk(candidate)) return candidate;
            }
            for (Font candidate : env.getAllFonts()) {
                if (supportsCjk(candidate)) return candidate.deriveFont(Font.PLAIN, 12f);
            }
        } catch (RuntimeException exception) {
            log.warn("Failed to inspect system CJK fonts", exception);
        }
        return null;
    }
}
