package com.weepwood.imgapi.integration.database;

/** Runner supplies the canonical directory after verifying the newly initialized cluster. */
final class SyntheticPostgresLab {
    private SyntheticPostgresLab() {}

    static boolean matches(String directory) {
        return directory != null && directory.matches("/.+/mrr-it-[A-Za-z0-9_-]+/data")
                && directory.equals(System.getenv("MRR_TEST_POSTGRES_DATA"));
    }
}
