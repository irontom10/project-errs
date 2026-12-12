package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import java.util.HashSet;
import net.errs.internal.system.ShopPreferences;
import org.junit.jupiter.api.Test;

class EngineCompanyPreferencesTest {
    @Test
    void allNineTabsHaveUniqueKeys() {
        assertEquals(9, ShopPreferences.TABS.size());
        var keys = new HashSet<String>();
        for (var tab : ShopPreferences.TABS)
            for (var f : tab.fields()) assertTrue(keys.add(f.key()), f.key());
    }

    @Test
    void taxPercentConvertsWithoutFloatingPoint() {
        var prefs = ShopPreferences.validate(ShopPreferences.tab("company"),
                Map.of("salesTaxRate", "8.000", "laborRateA", "165.00"));
        assertEquals("0.08", ShopPreferences.taxFraction(prefs));
        assertEquals("165.00", prefs.get("laborRateA"));
        assertEquals("", ShopPreferences.taxFraction(Map.of()));
        assertThrows(ErrsException.Validation.class, () ->
                ShopPreferences.validate(ShopPreferences.tab("company"),
                        Map.of("salesTaxRate", "101")));
        assertThrows(ErrsException.Validation.class, () ->
                ShopPreferences.validate(ShopPreferences.tab("company"),
                        Map.of("laborRateA", "-1")));
    }

    @Test
    void tabSaveCannotOverwriteOtherTabOrLogo() {
        var prefs = ShopPreferences.validate(ShopPreferences.tab("estimate"),
                Map.of("estimatePolicy", "Line one\nLine two",
                       "invoicePolicy", "not submitted", "logoData", "not a logo"));
        assertEquals(Map.of("estimatePolicy", "Line one\nLine two"), prefs);
        assertThrows(ErrsException.Validation.class, () ->
                ShopPreferences.validate(ShopPreferences.tab("defaults"),
                        Map.of("taxLabor", "unexpected")));
        assertThrows(ErrsException.Validation.class, () ->
                ShopPreferences.tab("unknown"));
    }

    @Test
    void logoValidationRejectsNonImageAndNormalizesPng() throws Exception {
        assertThrows(ErrsException.Validation.class,
                () -> ShopPreferences.normalizeLogo("<svg/>".getBytes()));
        var image = new java.awt.image.BufferedImage(2, 2,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var stream = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "PNG", stream);
        byte[] png = java.util.Base64.getDecoder().decode(
                ShopPreferences.normalizeLogo(stream.toByteArray()));
        assertEquals(2, javax.imageio.ImageIO.read(
                new java.io.ByteArrayInputStream(png)).getWidth());
    }
}
