package org.mskcc.cbio.oncokb.util;

import com.google.common.cache.Cache;
import org.junit.Test;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.HttpException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The bounded (version, file name) cache in front of GitHub for archived release files. */
public class GitHubUtilsArchivedDataCacheTest {
    private final List<String> fetched = new ArrayList<>();

    private GitHubUtils.DataFetcher fetcher() {
        return (version, fileName) -> {
            fetched.add(version + "/" + fileName);
            return "content of " + version + "/" + fileName;
        };
    }

    @Test
    public void repeatCallsAreServedFromTheCache() throws Exception {
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(16L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        for (int i = 0; i < 5; i++) {
            assertEquals("content of v4.25/cancer_gene_list.json",
                GitHubUtils.getOncoKBData("v4.25", "cancer_gene_list.json", cache, fetcher()));
        }
        assertEquals(1, fetched.size());
    }

    @Test
    public void versionAndFileNameAreBothPartOfTheKey() throws Exception {
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(16L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        GitHubUtils.getOncoKBData("v4.25", "cancer_gene_list.json", cache, fetcher());
        GitHubUtils.getOncoKBData("v4.25", "all_curated_genes.json", cache, fetcher());
        GitHubUtils.getOncoKBData("v4.24", "cancer_gene_list.json", cache, fetcher());
        GitHubUtils.getOncoKBData("v4.25", "cancer_gene_list.json", cache, fetcher());
        GitHubUtils.getOncoKBData("v4.25", "all_curated_genes.json", cache, fetcher());
        assertEquals(3, fetched.size());
    }

    @Test
    public void failuresAreNotCached() throws Exception {
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(16L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        final int[] calls = {0};
        GitHubUtils.DataFetcher failing = (version, fileName) -> {
            calls[0]++;
            throw new HttpClientErrorException(HttpStatus.NOT_FOUND);
        };
        for (int i = 0; i < 2; i++) {
            try {
                GitHubUtils.getOncoKBData("v99.0", "cancer_gene_list.json", cache, failing);
                fail("expected 404");
            } catch (HttpClientErrorException expected) {
                assertEquals(HttpStatus.NOT_FOUND, expected.getStatusCode());
            }
        }
        GitHubUtils.DataFetcher ioFailure = (version, fileName) -> {
            calls[0]++;
            throw new IOException("GitHub unavailable");
        };
        try {
            GitHubUtils.getOncoKBData("v4.25", "cancer_gene_list.json", cache, ioFailure);
            fail("expected IOException");
        } catch (IOException expected) {
            // expected
        }
        assertEquals(3, calls[0]);
        assertEquals(0, cache.size());
        assertEquals("content of v4.25/cancer_gene_list.json",
            GitHubUtils.getOncoKBData("v4.25", "cancer_gene_list.json", cache, fetcher()));
    }

    @Test
    public void onlyADefiniteNotFoundIsRecordedAsMissing() {
        GitHubUtils.recordIfMissing("v98.1", "cancerGeneList.json", new IOException("API rate limit reached"));
        GitHubUtils.recordIfMissing("v98.1", "cancerGeneList.json", new HttpException(403, "Forbidden", "url", new IOException()));
        GitHubUtils.recordIfMissing("v98.1", "cancerGeneList.json", new java.net.SocketTimeoutException());
        GitHubUtils.recordIfMissing("v98.1", "cancerGeneList.json", new IllegalStateException("unexpected"));
        assertFalse(GitHubUtils.isKnownMissing("v98.1", "cancerGeneList.json"));

        GitHubUtils.recordIfMissing("v98.1", "cancerGeneList.json", new GHFileNotFoundException("404"));
        assertTrue(GitHubUtils.isKnownMissing("v98.1", "cancerGeneList.json"));
        assertFalse("per file", GitHubUtils.isKnownMissing("v98.1", "allCuratedGenes.json"));
        assertFalse(GitHubUtils.isArchivedDataCached("v98.1", "cancerGeneList.json"));
    }

    /** getOncoKBData, which REST uses, keeps asking GitHub about a file recorded as missing. */
    @Test
    public void aMissingRecordDoesNotChangeWhatIsFetched() throws Exception {
        GitHubUtils.recordIfMissing("v98.2", "cancerGeneList.json", new GHFileNotFoundException("404"));
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(16L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        assertEquals("content of v98.2/cancerGeneList.json", GitHubUtils.getOncoKBData("v98.2", "cancerGeneList.json", cache, fetcher()));
    }

    @Test
    public void emptyFilesStillCountAgainstTheBound() throws Exception {
        // Each entry weighs at least ARCHIVED_DATA_MIN_ENTRY_WEIGHT, so 3 of them fit in 3x that.
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(3L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        GitHubUtils.DataFetcher empty = (version, fileName) -> "";
        for (int i = 0; i < 50; i++) {
            GitHubUtils.getOncoKBData("v4." + i, "cancer_gene_list.json", cache, empty);
        }
        assertTrue("cached " + cache.size(), cache.size() <= 3);
        assertTrue(cache.size() >= 1);
    }

    @Test
    public void cacheIsBoundedByContentSize() throws Exception {
        // Each value is below the minimum entry weight, so 2.5x that holds at most two of them.
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(5L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT / 2);
        for (int i = 0; i < 20; i++) {
            GitHubUtils.getOncoKBData("v4." + i, "cancer_gene_list.json", cache, fetcher());
        }
        assertTrue("cached " + cache.size(), cache.size() <= 2);
        assertTrue(GitHubUtils.ARCHIVED_DATA_CACHE_MAX_CHARS > 0);
    }

    @Test
    public void nullKeysBypassTheCache() throws Exception {
        Cache<List<String>, String> cache = GitHubUtils.newArchivedDataCache(16L * GitHubUtils.ARCHIVED_DATA_MIN_ENTRY_WEIGHT);
        GitHubUtils.getOncoKBData(null, "cancer_gene_list.json", cache, fetcher());
        GitHubUtils.getOncoKBData(null, "cancer_gene_list.json", cache, fetcher());
        assertEquals(2, fetched.size());
        assertEquals(0, cache.size());
        assertNull(cache.getIfPresent(java.util.Arrays.asList("v4.25", "x")));
    }
}
