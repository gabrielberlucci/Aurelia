package dev.aurelia.player;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityValidationTest {

    @Test
    void validatesUsernameLengthAndAllowedCharacters() {
        assertEquals("Muse", IdentityValidator.validateUsername("Muse"));
        assertEquals("Muse_01", IdentityValidator.validateUsername("  Muse_01  "));
        assertEquals("Abcdefghijklmnop", IdentityValidator.validateUsername("Abcdefghijklmnop"));

        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateUsername(null));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateUsername("ab"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateUsername("A".repeat(17)));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateUsername("Muse-Bot"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateUsername("Muse Bot"));
    }

    @Test
    void validatesSkinModelEnum() {
        assertEquals("slim", IdentityValidator.validateModel("slim"));
        assertEquals("slim", IdentityValidator.validateModel("SLIM"));
        assertEquals("classic", IdentityValidator.validateModel(" Classic "));

        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateModel(null));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateModel("wide"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateModel(""));
    }

    @Test
    void validates64x64PngBase64AndDataUriPrefix() {
        byte[] validPng = minimalPngHeader(64, 64, 0);
        String rawBase64 = Base64.getEncoder().encodeToString(validPng);

        IdentityValidator.ValidatedPng decoded = IdentityValidator.validatePngBase64(rawBase64);
        assertArrayEquals(validPng, decoded.bytes());
        assertEquals(rawBase64, decoded.canonicalBase64());

        IdentityValidator.ValidatedPng fromDataUri = IdentityValidator.validatePngBase64(
                "data:image/png;base64," + rawBase64
        );
        assertArrayEquals(validPng, fromDataUri.bytes());
    }

    @Test
    void rejectsInvalidDimensionsMagicHeaderOrOversizedPng() {
        byte[] wrongSize64x32 = minimalPngHeader(64, 32, 0);
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBytes(wrongSize64x32));

        byte[] wrongSize128x128 = minimalPngHeader(128, 128, 0);
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBytes(wrongSize128x128));

        byte[] badMagic = minimalPngHeader(64, 64, 0);
        badMagic[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBytes(badMagic));

        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBytes(new byte[]{1, 2, 3}));

        byte[] oversized = minimalPngHeader(64, 64, IdentityValidator.MAX_PNG_BYTES);
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBytes(oversized));

        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validatePngBase64("not!!valid!!base64"));
    }

    @Test
    void validatesUrlMojangUsernameAndPatchMutualExclusion() {
        assertEquals("https://example.com/skin.png", IdentityValidator.validateSkinUrl("https://example.com/skin.png"));
        assertEquals("http://localhost:8080/muse.png", IdentityValidator.validateSkinUrl("http://localhost:8080/muse.png"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateSkinUrl("file:///etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateSkinUrl("javascript:alert(1)"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateSkinUrl("https:///no-host.png"));

        assertEquals("Alex", IdentityValidator.validateMojangUsername("Alex"));
        assertThrows(IllegalArgumentException.class, () -> IdentityValidator.validateMojangUsername("x"));

        // Reject empty patch
        assertThrows(IllegalArgumentException.class, () ->
                IdentityValidator.validatePatch(null, null, null, null, null, false));

        // Reject multiple simultaneous skin sources
        assertThrows(IllegalArgumentException.class, () ->
                IdentityValidator.validatePatch(
                        "Muse",
                        "slim",
                        null,
                        "https://example.com/skin.png",
                        "Alex",
                        false
                ));

        // Valid combined username + png_base64 + slim patch
        String validB64 = Base64.getEncoder().encodeToString(minimalPngHeader(64, 64, 0));
        IdentityValidator.ValidatedPatch patch = IdentityValidator.validatePatch(
                "Muse_AI",
                "slim",
                validB64,
                null,
                null,
                false
        );
        assertEquals("Muse_AI", patch.username().orElseThrow());
        assertEquals("slim", patch.model().orElseThrow());
        assertEquals(IdentityValidator.SOURCE_PNG_BASE64, patch.skinSource().orElseThrow());
        assertTrue(patch.pngBytes().length >= 33);
    }

    private static byte[] minimalPngHeader(int width, int height, int extraTrailingBytes) {
        ByteBuffer buf = ByteBuffer.allocate(33 + extraTrailingBytes);
        buf.put(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        buf.putInt(13); // IHDR length
        buf.put(new byte[]{'I', 'H', 'D', 'R'});
        buf.putInt(width);
        buf.putInt(height);
        buf.put((byte) 8); // bit depth
        buf.put((byte) 6); // color type RGBA
        buf.put((byte) 0); // compression
        buf.put((byte) 0); // filter
        buf.put((byte) 0); // interlace
        buf.putInt(0);     // dummy CRC
        return buf.array();
    }
}
