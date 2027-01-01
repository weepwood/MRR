package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.storage.NginxArchiveImageSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class MigrationTempFilesTest {
    @TempDir Path root;
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"removed", "shortened"})
    void finalFileMustStillExistAndMatchTheDigestLengthAfterResponseClose(String change) throws Exception {
        Path directory = root.resolve("private");
        var nginx = mock(NginxArchiveImageSource.class);
        var resolver = new NginxOnlyMigrationSourceResolver(mock(ImageStorage.class), new ImageProperties(), nginx);
        Scan scan = new Scan();
        scan.setId(719);
        scan.setFilename("fixture.bmp");
        var changed = new java.util.concurrent.atomic.AtomicBoolean();
        when(nginx.open(any())).thenReturn(new ByteArrayInputStream(new byte[]{66, 77, 1}) {
            @Override public void close() throws IOException {
                Path path;
                try (var listing = Files.list(directory)) {
                    path = listing.findFirst().orElseThrow();
                }
                if ("removed".equals(change)) Files.delete(path);
                else Files.write(path, new byte[]{66, 77}, StandardOpenOption.TRUNCATE_EXISTING);
                changed.set(true);
            }
        });
        try (var temporary = mockStatic(MigrationTempFiles.class, CALLS_REAL_METHODS)) {
            temporary.when(MigrationTempFiles::directory).thenReturn(directory);
            assertThatThrownBy(() -> { try (var unexpected = resolver.resolve(scan)) { } })
                    .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class,
                            error -> assertThat(error.isPermanent()).isFalse());
        }
        assertThat(changed).isTrue();
        assertThat(directory).isEmptyDirectory();
    }

    @Test
    void responseCloseFailureLeavesNoPartialFileOrFallbackRead() throws Exception {
        Path directory = root.resolve("private");
        var storage = mock(ImageStorage.class);
        var nginx = mock(NginxArchiveImageSource.class);
        var resolver = new NginxOnlyMigrationSourceResolver(storage, new ImageProperties(), nginx);
        Scan scan = new Scan();
        scan.setId(719);
        scan.setFilename("fixture.bmp");
        when(nginx.open(any())).thenReturn(new ByteArrayInputStream(new byte[]{66, 77, 1}) {
            @Override public void close() throws IOException { throw new IOException("close interrupted"); }
        });
        try (var temporary = mockStatic(MigrationTempFiles.class, CALLS_REAL_METHODS)) {
            temporary.when(MigrationTempFiles::directory).thenReturn(directory);
            assertThatThrownBy(() -> resolver.resolve(scan))
                    .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class,
                            error -> assertThat(error.isPermanent()).isFalse());
        }
        verifyNoInteractions(storage);
        assertThat(directory).isEmptyDirectory();
    }

    @Test
    void restartRemovesOnlyStaleMigrationArtifacts() throws Exception {
        Path directory = root.resolve("private");
        MigrationTempFiles.ensure(directory);
        Path old = Files.createFile(directory.resolve("scan-71-1.png"));
        Path recent = Files.createFile(directory.resolve("scan-71-2.png"));
        Path unrelated = Files.createFile(directory.resolve("notes.png"));
        Path folder = Files.createDirectory(directory.resolve("scan-71-3.jpg"));
        var stale = java.nio.file.attribute.FileTime.fromMillis(1);
        for (Path path : java.util.List.of(old, unrelated, folder)) Files.setLastModifiedTime(path, stale);
        try (var temporary = mockStatic(MigrationTempFiles.class, CALLS_REAL_METHODS)) {
            temporary.when(MigrationTempFiles::directory).thenReturn(directory);
            var resolver = new MigrationSourceResolver(mock(ImageStorage.class), new ImageProperties());
            resolver.cleanupStaleTemporaryFiles();
            resolver.cleanupStaleTemporaryFiles();
        }
        assertThat(old).doesNotExist();
        assertThat(recent).isRegularFile();
        assertThat(unrelated).isRegularFile();
        assertThat(folder).isDirectory();
    }

    @Test void privateDirectoryAndFilesAreOwnerOnly()throws Exception{
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Path dir=root.resolve("private");
        Path file=MigrationTempFiles.create(dir,"scan-1-",".jpg");
        assertThat(Files.getPosixFilePermissions(dir)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(file.getParent()).isEqualTo(dir);
    }
    @Test void refusesExistingBroadPermissionsAndSymlinkWithoutChangingTarget()throws Exception{
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Path open=Files.createDirectory(root.resolve("open"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
        // Explicit chmod: the process umask may narrow mkdir permissions.
        Files.setPosixFilePermissions(open,PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThat(Files.getPosixFilePermissions(open)).isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThatThrownBy(()->MigrationTempFiles.create(open,"scan-1-",".jpg")).isInstanceOf(MigrationTempFiles.UnsafeDirectory.class);
        assertThat(Files.getPosixFilePermissions(open)).isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"));
        Path link=Files.createSymbolicLink(root.resolve("link"),open);
        assertThatThrownBy(()->MigrationTempFiles.create(link,"scan-1-",".jpg")).isInstanceOf(MigrationTempFiles.UnsafeDirectory.class);
        try(var files=Files.list(open)){assertThat(files.count()).isZero();}
    }
}
