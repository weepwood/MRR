package com.zjcxph.imgapi.service.impl;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MigrationTempFilesTest {
    @TempDir Path root;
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
