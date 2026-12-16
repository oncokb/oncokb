package org.mskcc.cbio.oncokb.api.mcp;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Which gene-list versions are looked up in GitHub, and how many list reads that takes. */
public class McpDataReleasesTest {
    private static final String FILE = "cancerGeneList.json";

    private final FakeSource source = new FakeSource();
    private long now = 0;
    private final McpDataReleases releases = new McpDataReleases(source, () -> now);

    @Test
    public void aReleaseInCoresListNeedsNoGitHubCall() throws Exception {
        releases.check("v4.25", FILE);
        releases.check("v4.30_patch_1", FILE);
        assertEquals(0, source.reads);
    }

    @Test
    public void aReleaseMissingFromCoresListIsFoundInTheGitHubList() throws Exception {
        // Published after startup, or left out because its directory could not be read then.
        source.listed = set("v4.25", "v7.9");
        releases.check("v7.9", FILE);
        releases.check("v7.9", FILE);
        assertEquals(1, source.reads);
    }

    @Test
    public void anyNumberOfMadeUpVersionsCostsOneListRead() {
        source.listed = set("v4.25");
        for (int i = 0; i < 500; i++) {
            assertRefused("v9." + i, "Unknown data release 'v9." + i + "'.");
        }
        assertEquals(1, source.reads);
        pass(McpDataReleases.LIST_MINUTES);
        assertRefused("v9.1", "Unknown data release");
        assertEquals(2, source.reads);
    }

    @Test
    public void aNewReleaseIsAcceptedAfterTheNextRead() throws Exception {
        source.listed = set("v4.25");
        assertRefused("v7.9", "Unknown data release");
        source.listed = set("v4.25", "v7.9");
        assertRefused("v7.9", "Unknown data release");
        pass(McpDataReleases.LIST_MINUTES);
        releases.check("v7.9", FILE);
    }

    @Test
    public void anUnavailableListIsNotReportedAsANonexistentRelease() throws Exception {
        source.failure = new IOException("rate limited");
        for (int i = 0; i < 50; i++) {
            assertRefused("v7." + i, "could not be checked");
        }
        assertEquals("a failing list is not hammered", 1, source.reads);
        releases.check("v4.25", FILE);

        // Not remembered as missing: it works as soon as the list can be read.
        source.failure = null;
        source.listed = set("v7.9");
        pass(McpDataReleases.RETRY_MINUTES);
        releases.check("v7.9", FILE);
        assertEquals(2, source.reads);
    }

    @Test
    public void releasesListedEarlierStayAllowedWhenGitHubGoesDown() throws Exception {
        source.listed = set("v7.9");
        releases.check("v7.9", FILE);
        source.failure = new IOException("down");
        pass(McpDataReleases.LIST_MINUTES);
        assertRefused("v8.0", "could not be checked");
        releases.check("v7.9", FILE);
    }

    @Test
    public void anEmptyListRefusesNothingAsUnknown() {
        source.listed = set();
        assertRefused("v7.9", "could not be checked");
    }

    @Test
    public void aFileAlreadyInMemoryIsAlwaysAllowed() throws Exception {
        source.failure = new IOException("down");
        source.cachedFile = "v7.9/" + FILE;
        releases.check("v7.9", FILE);
        assertEquals(0, source.reads);
    }

    @Test
    public void aReleaseWithoutTheFileIsRefusedOnlyForThatFile() throws Exception {
        source.missingFile = "v4.25/" + FILE;
        assertRefused("v4.25", "does not include this gene list");
        releases.check("v4.25", "allCuratedGenes.json");
    }

    @Test
    public void aMissingLeadingVIsPointedOut() {
        source.listed = set("v4.25");
        assertRefused("4.25", "use 'v4.25'");
    }

    private void pass(long minutes) {
        now += TimeUnit.MINUTES.toNanos(minutes);
    }

    private void assertRefused(String version, String message) {
        try {
            releases.check(version, FILE);
            fail("expected " + version + " to be refused");
        } catch (McpToolException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(message));
        }
    }

    private static Set<String> set(String... names) {
        return new HashSet<>(Arrays.asList(names));
    }

    private static final class FakeSource implements McpDataReleases.Source {
        private Set<String> listed = set();
        private IOException failure;
        private String cachedFile;
        private String missingFile;
        private int reads;

        @Override
        public Set<String> cachedReleases() {
            return set("v4.25", "v4.30_patch_1");
        }

        @Override
        public Set<String> listReleases() throws IOException {
            reads++;
            if (failure != null) {
                throw failure;
            }
            return listed;
        }

        @Override
        public boolean isFileCached(String version, String fileName) {
            return (version + "/" + fileName).equals(cachedFile);
        }

        @Override
        public boolean isFileMissing(String version, String fileName) {
            return (version + "/" + fileName).equals(missingFile);
        }
    }
}
