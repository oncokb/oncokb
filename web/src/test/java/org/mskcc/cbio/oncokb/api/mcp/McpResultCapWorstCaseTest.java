package org.mskcc.cbio.oncokb.api.mcp;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Worst cases for {@link McpResultCap}: many large values of the same size, where every step has to
 * break a tie and one cut is never enough. Each payload must come back within the cap, as valid
 * JSON, the same every time, and saying it was cut.
 */
public class McpResultCapWorstCaseTest {
    private static final int DEFAULT_CAP = McpSettings.DEFAULT_MAX_RESULT_BYTES - McpToolResult.TEXT_RESERVE_BYTES;
    // Generous for a slow CI machine; the point is that the work does not grow without bound.
    private static final long TIMEOUT_MS = 30_000;

    private final ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, true);

    @Test(timeout = TIMEOUT_MS)
    public void manyEqualStringsInAnObject() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 3000; i++) {
            payload.put("field" + i, repeat('x', 300));
        }
        assertCapped(payload, DEFAULT_CAP);
    }

    @Test(timeout = TIMEOUT_MS)
    public void equalStringsThatCanAllBeShortenedAreKeptNotOmitted() throws Exception {
        ObjectNode payload = mapper.createObjectNode().put("oncogenic", "Oncogenic");
        for (int i = 0; i < 100; i++) {
            payload.put("field" + i, repeat('x', 10_000));
        }
        ObjectNode cut = assertCapped(payload, DEFAULT_CAP);
        assertEquals("small values survive", "Oncogenic", cut.path("oncogenic").asText());
        assertTrue("later fields are still there", cut.has("field99"));
    }

    @Test(timeout = TIMEOUT_MS)
    public void manyEqualArraysOfEqualStrings() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 200; i++) {
            ArrayNode list = payload.putArray("list" + i);
            for (int j = 0; j < 20; j++) {
                list.add(repeat('y', 500));
            }
        }
        assertCapped(payload, DEFAULT_CAP);
    }

    @Test(timeout = TIMEOUT_MS)
    public void oneArrayOfManyEqualLargeObjects() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        ArrayNode items = payload.putArray("items");
        for (int i = 0; i < 2000; i++) {
            items.addObject().put("text", repeat('z', 1000)).putArray("more").add(repeat('z', 1000));
        }
        ObjectNode cut = assertCapped(payload, DEFAULT_CAP);
        int kept = cut.get("items").size();
        assertTrue("kept " + kept, kept > 0);
        assertEquals(2000, cut.at("/truncation/cuts/~1items/originalCount").asInt());
        assertEquals(kept, cut.at("/truncation/cuts/~1items/returnedCount").asInt());
        // Only as much as needed is removed: one more ~2 KB element would not have fitted.
        assertTrue(McpResultCap.size(mapper, cut) > DEFAULT_CAP - 3 * 1024);
    }

    @Test(timeout = TIMEOUT_MS)
    public void theSmallestCapIsHonouredToo() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 500; i++) {
            payload.put("field" + i, repeat('x', 2000));
        }
        assertCapped(payload, McpResultCap.MIN_PAYLOAD_BYTES);
    }

    @Test(timeout = TIMEOUT_MS)
    public void equalStringsThatGrowWhenEscaped() throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        for (int i = 0; i < 50; i++) {
            payload.put("q" + i, repeat('"', 4000));
            payload.put("u" + i, repeat('\u0001', 1000));
            payload.put("e" + i, repeat('\u00e9', 4000));
        }
        assertCapped(payload, DEFAULT_CAP);
    }

    /**
     * One long string under a long path. Recording the cut takes more bytes than a short path does;
     * a string cannot be cut twice, so not allowing for that omitted the whole answer.
     */
    @Test(timeout = TIMEOUT_MS)
    public void oneLongStringUnderALongPathIsShortenedNotOmitted() throws Exception {
        ObjectNode payload = mapper.createObjectNode().put("oncogenic", "Oncogenic");
        payload.putObject("mutationEffect").putObject("aRatherLongIntermediateFieldName").put("description", repeat('d', 60_000));
        ObjectNode cut = assertCapped(payload, DEFAULT_CAP);
        assertEquals("Oncogenic", cut.path("oncogenic").asText());
        String description = cut.at("/mutationEffect/aRatherLongIntermediateFieldName/description").asText();
        assertTrue(description.endsWith(McpResultCap.STRING_MARKER));
        assertTrue("kept " + description.length(), description.length() > DEFAULT_CAP - 2048);
    }

    private ObjectNode assertCapped(ObjectNode payload, int cap) throws Exception {
        McpProvenance.apply(payload, "v1");
        int original = McpResultCap.size(mapper, payload);
        assertTrue(original > cap);

        long start = System.nanoTime();
        ObjectNode cut = McpResultCap.apply(mapper, payload.deepCopy(), cap, McpCompaction::reconcile);
        System.out.println("cap: " + original + " -> " + McpResultCap.size(mapper, cut) + " bytes, " + cut.size() + " fields, "
            + (System.nanoTime() - start) / 1_000_000 + " ms");

        byte[] json = mapper.writeValueAsBytes(cut);
        assertTrue(json.length + " > " + cap, json.length <= cap);
        assertEquals("valid JSON that reads back as the same tree", cut, mapper.readTree(json));
        JsonNode note = cut.get(McpResultCap.FIELD);
        assertTrue(note.get("truncated").asBoolean());
        assertEquals(original, note.get("originalBytes").asInt());
        assertFalse(note.get("message").asText().isEmpty());
        assertEquals("v1", cut.at("/provenance/dataVersion").asText());
        byte[] again = mapper.writeValueAsBytes(McpResultCap.apply(mapper, payload.deepCopy(), cap, McpCompaction::reconcile));
        assertTrue("deterministic", Arrays.equals(json, again));

        // The text a client may see on its own says so too.
        String text = McpToolResult.success(mapper, cut, cap + McpToolResult.TEXT_RESERVE_BYTES, new McpCutAdvice(true)).at("/content/0/text").asText();
        assertTrue(text, text.contains("size limit"));
        return cut;
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
