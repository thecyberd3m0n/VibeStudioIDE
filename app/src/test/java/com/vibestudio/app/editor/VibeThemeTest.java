package com.vibestudio.app.editor;

import com.termux.terminal.TerminalColorScheme;
import com.termux.terminal.TextStyle;

import org.eclipse.tm4e.core.registry.IThemeSource;
import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel;

public class VibeThemeTest {

    @Test
    public void testVibeStudioTextMateThemeLoadsCleanly() throws Exception {
        File themeFile = new File("src/main/assets/textmate/themes/vibestudio.json");
        if (!themeFile.exists()) {
            themeFile = new File("app/src/main/assets/textmate/themes/vibestudio.json");
        }
        Assert.assertTrue("vibestudio.json asset must exist", themeFile.exists());

        try (InputStream in = new FileInputStream(themeFile)) {
            IThemeSource source = IThemeSource.fromInputStream(in, "vibestudio.json", StandardCharsets.UTF_8);
            ThemeModel model = new ThemeModel(source, "vibestudio");
            model.setDark(true);
            model.load();

            Assert.assertTrue(model.isLoaded());
            Assert.assertTrue(model.isDark());
            Assert.assertEquals("vibestudio", model.getName());

            List<String> colorMap = model.getTheme().getColorMap();
            Assert.assertTrue("Theme colorMap should contain VibeStudio purple #A374FF",
                    containsIgnoreCase(colorMap, "#A374FF"));
            Assert.assertTrue("Theme colorMap should contain VibeStudio teal #34E5C0",
                    containsIgnoreCase(colorMap, "#34E5C0"));
            Assert.assertTrue("Theme colorMap should contain VibeStudio amber #F5C76B",
                    containsIgnoreCase(colorMap, "#F5C76B"));
            Assert.assertTrue("Theme colorMap should contain VibeStudio red #F87171",
                    containsIgnoreCase(colorMap, "#F87171"));
            Assert.assertTrue("Theme colorMap should contain VibeStudio primary text #E6EAF2",
                    containsIgnoreCase(colorMap, "#E6EAF2"));
        }
    }

    @Test
    public void testTerminalColorSchemeUsesVibeStudioPalette() {
        TerminalColorScheme scheme = new TerminalColorScheme();
        Assert.assertEquals(0xFFE6EAF2, scheme.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND]);
        Assert.assertEquals(0xFF0B0C0F, scheme.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        Assert.assertEquals(0xFF34E5C0, scheme.mDefaultColors[TextStyle.COLOR_INDEX_CURSOR]);
        Assert.assertEquals(0xFFF87171, scheme.mDefaultColors[1]); // red
        Assert.assertEquals(0xFF34E5C0, scheme.mDefaultColors[2]); // green / teal
        Assert.assertEquals(0xFFF5C76B, scheme.mDefaultColors[3]); // yellow / amber
        Assert.assertEquals(0xFFA374FF, scheme.mDefaultColors[5]); // magenta / purple
    }

    private static boolean containsIgnoreCase(List<String> list, String expected) {
        for (String item : list) {
            if (expected.equalsIgnoreCase(item)) {
                return true;
            }
        }
        return false;
    }
}
