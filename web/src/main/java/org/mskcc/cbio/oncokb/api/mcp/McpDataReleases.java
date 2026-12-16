package org.mskcc.cbio.oncokb.api.mcp;

import org.mskcc.cbio.oncokb.apiModels.download.DownloadAvailability;
import org.mskcc.cbio.oncokb.util.CacheUtils;
import org.mskcc.cbio.oncokb.util.GitHubUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Checks a well-formed gene-list {@code version} against the releases that exist, so that made-up
 * versions do not each spend the GitHub rate limit shared by the whole deployment.
 * <p>
 * Core's own release list ({@link CacheUtils#getDownloadAvailabilities}) is only good for saying
 * yes. It is filled at startup and on a full cache reset, never on a timer, so it misses releases
 * published since; it leaves out any release whose directory could not be read at that moment; it is
 * empty when GitHub was down or no token is set; and its flags describe the {@code .txt} files, not
 * the {@code .json} files the gene-list tools read. So a version it does not have is looked up in a
 * list of release names read from GitHub, at most once every {@value #LIST_MINUTES} minutes (two API
 * calls, whatever number of versions is asked for). The outcomes are:
 * <ul>
 *     <li>in core's list, in a list read earlier, or already cached in memory: allowed;</li>
 *     <li>not in a list read within the last {@value #LIST_MINUTES} minutes: "unknown release". A
 *     release published after that read is refused until the next one;</li>
 *     <li>the list could not be read: refused with a "could not be checked, try again" error, not
 *     reported as nonexistent, and the read is retried after {@value #RETRY_MINUTES} minute. The
 *     list and the release files come from the same repository with the same token, so when one
 *     cannot be read the other normally cannot either;</li>
 *     <li>a release that exists but that GitHub recently said lacks the requested file: refused
 *     until {@link GitHubUtils#isKnownMissing} forgets it. This covers a bounded set (existing
 *     releases times two files); on its own it could not stop made-up versions, because each new
 *     one would still be looked up once.</li>
 * </ul>
 * Used by the MCP tools only; the REST endpoints accept the versions they always did.
 */
class McpDataReleases {
    static final long LIST_MINUTES = 5;
    static final long RETRY_MINUTES = 1;
    private static final Logger LOG = LoggerFactory.getLogger(McpDataReleases.class);

    /** Where the release information comes from; replaced in tests. */
    interface Source {
        Set<String> cachedReleases();

        Set<String> listReleases() throws Exception;

        boolean isFileCached(String version, String fileName);

        boolean isFileMissing(String version, String fileName);
    }

    private final Source source;
    private final LongSupplier nanoTime;
    /** The last list read successfully; kept when a later read fails. */
    private volatile Set<String> listed = Collections.emptySet();
    private boolean attempted;
    private boolean lastReadFailed;
    private long lastAttempt;

    McpDataReleases() {
        this(new CoreSource(), System::nanoTime);
    }

    McpDataReleases(Source source, LongSupplier nanoTime) {
        this.source = source;
        this.nanoTime = nanoTime;
    }

    /**
     * Returns normally when the release file may be fetched.
     *
     * @param version a version that already matches {@link McpToolRegistry#DATA_RELEASE_VERSION}
     * @throws McpToolException if the release or its file does not exist, or cannot be checked now
     */
    void check(String version, String fileName) throws McpToolException {
        if (source.isFileCached(version, fileName)) {
            return;
        }
        if (!isKnown(version)) {
            boolean listIsCurrent = refresh();
            if (!isKnown(version)) {
                if (!listIsCurrent) {
                    throw new McpToolException("Data release '" + version + "' could not be checked because the list of releases is unavailable right now, "
                        + "so it was not looked up; it may still exist. Try again in a few minutes, or omit version for the currently loaded data.");
                }
                throw new McpToolException("Unknown data release '" + version + "'."
                    + (isKnown("v" + version) ? " Release names start with v: use 'v" + version + "'." : "")
                    + " Omit version for the currently loaded data.");
            }
        }
        if (source.isFileMissing(version, fileName)) {
            throw new McpToolException("Data release '" + version + "' does not include this gene list. "
                + "Try a later release, or omit version for the currently loaded data.");
        }
    }

    private boolean isKnown(String version) {
        return listed.contains(version) || source.cachedReleases().contains(version);
    }

    /**
     * Reads the release list if the last read is too old. One thread reads while others wait for
     * its outcome, so a burst of unknown versions costs one read.
     *
     * @return whether {@link #listed} is the outcome of a recent, successful read
     */
    private synchronized boolean refresh() {
        long now = nanoTime.getAsLong();
        long keepFor = TimeUnit.MINUTES.toNanos(lastReadFailed ? RETRY_MINUTES : LIST_MINUTES);
        if (!attempted || now - lastAttempt >= keepFor) {
            try {
                Set<String> names = source.listReleases();
                // An empty list cannot be right, so it must not be used to refuse versions.
                lastReadFailed = names == null || names.isEmpty();
                if (!lastReadFailed) {
                    listed = Collections.unmodifiableSet(new HashSet<>(names));
                }
            } catch (Exception e) {
                lastReadFailed = true;
                LOG.warn("The list of data releases could not be read from GitHub: {}", e.toString());
            }
            attempted = true;
            // Timed from the end of the read, which may have taken until its timeout.
            lastAttempt = nanoTime.getAsLong();
        }
        return !lastReadFailed;
    }

    private static final class CoreSource implements Source {
        @Override
        public Set<String> cachedReleases() {
            Set<String> names = new HashSet<>();
            List<DownloadAvailability> releases = CacheUtils.getDownloadAvailabilities();
            if (releases != null) {
                for (DownloadAvailability release : releases) {
                    names.add(release.getVersion());
                }
            }
            return names;
        }

        @Override
        public Set<String> listReleases() throws Exception {
            return GitHubUtils.getReleaseNames();
        }

        @Override
        public boolean isFileCached(String version, String fileName) {
            return GitHubUtils.isArchivedDataCached(version, fileName);
        }

        @Override
        public boolean isFileMissing(String version, String fileName) {
            return GitHubUtils.isKnownMissing(version, fileName);
        }
    }
}
