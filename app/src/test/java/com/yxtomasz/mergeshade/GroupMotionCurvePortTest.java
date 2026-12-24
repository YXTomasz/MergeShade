package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Differential test: each fixture row is the output of the official
 * GroupExpandingEvent/CollapseEvent companion invoked read-only on the device.
 * Our local pure implementation receives exactly the same index,total,property
 * and sample-time inputs and must produce the same IEEE-754 float bits.
 */
public class GroupMotionCurvePortTest {
    private static final String FIXTURE = "/group_curve_native_matrix.txt";

    @Test
    public void localCurvesMatchNativeInputOutputMatrix() throws Exception {
        int rows = 0;
        int nonNullCurves = 0;
        int sampledValues = 0;
        try (InputStream in = getClass().getResourceAsStream(FIXTURE)) {
            if (in == null) throw new AssertionError("missing fixture " + FIXTURE);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.US_ASCII));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                rows++;
                Map<String, String> fields = parse(line);
                boolean expand = "EXPAND".equals(fields.get("event"));
                GroupMotionCurvePort.Property property = property(fields.get("prop"));
                int total = Integer.parseInt(fields.get("total"));
                int index = Integer.parseInt(fields.get("index"));
                GroupMotionCurvePort.Curve local = expand
                        ? GroupMotionCurvePort.expand(property, index, total)
                        : GroupMotionCurvePort.collapse(property, index, total);
                String context = line.substring(0, Math.min(line.length(), 80));
                if (fields.containsKey("null")) {
                    assertEquals("native null mismatch " + context, null, local);
                    continue;
                }
                if (local == null) throw new AssertionError("local null, native curve: " + context);
                nonNullCurves++;
                begin(context);
                assertEquals("r bits " + context, hexFloat(fields.get("r")),
                        bits(local.r));
                assertEquals("w bits " + context, hexFloat(fields.get("w")),
                        bits(local.w));
                assertEquals("c2 bits " + context, hexFloat(fields.get("c2")),
                        bits(local.c2));
                String[] values = fields.get("f").split(",");
                assertEquals("sample count " + context, 17, values.length);
                for (int i = 0; i < values.length; i++) {
                    float t = (float) i / 16.0f;
                    int nativeBits = hexFloat(values[i]);
                    int localBits = bits(local.getInterpolation(t));
                    if (nativeBits != localBits) {
                        throw new AssertionError("f[" + i + "] " + context
                                + " native=0x" + Integer.toHexString(nativeBits)
                                + " local=0x" + Integer.toHexString(localBits)
                                + " delta=" + (Float.intBitsToFloat(localBits)
                                - Float.intBitsToFloat(nativeBits)));
                    }
                    sampledValues++;
                }
            }
        }
        assertEquals("native matrix inputs", 360, rows);
        assertEquals("native non-null curves", 272, nonNullCurves);
        assertEquals("sampled float outputs", 4624, sampledValues);
    }

    @Test
    public void scaleIndexZeroRemainsUnselectedForExpansion() {
        assertEquals(null, GroupMotionCurvePort.expand(
                GroupMotionCurvePort.Property.SCALE_X, 0, 3));
        assertEquals(null, GroupMotionCurvePort.expand(
                GroupMotionCurvePort.Property.SCALE_Y, 0, 3));
    }

    @Test
    public void translationZUsesFallbackRatherThanAGroupCurve() {
        assertEquals(null, GroupMotionCurvePort.expand(
                GroupMotionCurvePort.Property.OTHER, 1, 3));
        assertEquals(null, GroupMotionCurvePort.collapse(
                GroupMotionCurvePort.Property.OTHER, 2, 3));
    }

    private static void begin(String context) {
        // Keeps per-field assertions readable in Gradle/JUnit output.
        if (context == null) throw new AssertionError("missing context");
    }

    private static Map<String, String> parse(String line) {
        Map<String, String> result = new HashMap<>();
        for (String token : line.split(" ")) {
            int split = token.indexOf('=');
            if (split > 0) result.put(token.substring(0, split), token.substring(split + 1));
        }
        return result;
    }

    private static GroupMotionCurvePort.Property property(String nativeName) {
        if ("TRANSLATION_Z".equals(nativeName)) return GroupMotionCurvePort.Property.OTHER;
        return GroupMotionCurvePort.Property.valueOf(nativeName);
    }

    private static int bits(float value) {
        return Float.floatToRawIntBits(value);
    }

    private static int hexFloat(String hex) {
        return (int) Long.parseLong(hex, 16);
    }
}
