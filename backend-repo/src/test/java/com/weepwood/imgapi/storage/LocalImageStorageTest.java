package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalImageStorageTest {

    @TempDir
    Path tempDir;

    @Test
    void opensFileAndReturnsSizeInsideConfiguredRoot() throws Exception {
        ImageProperties properties = new ImageProperties();
        properties.setBasePath(tempDir.toString());
        LocalImageStorage storage = new LocalImageStorage(properties);
        PathDO image = image("25.03.15", "605746", "00789508", "page-1.jpg");

        Path file = tempDir.resolve("25.03/25.03.15/605746-00789508/page-1.jpg");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "image", StandardCharsets.UTF_8);

        assertThat(storage.size(image)).isEqualTo(5L);
        try (var input = storage.open(image)) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("image");
        }
    }

    @Test
    void rejectsPathTraversalInFilename() {
        ImageProperties properties = new ImageProperties();
        properties.setBasePath(tempDir.toString());
        LocalImageStorage storage = new LocalImageStorage(properties);
        PathDO image = image("25.03.15", "605746", "00789508", "../secret.txt");

        assertThatThrownBy(() -> storage.resolve(image))
                .isInstanceOf(InvalidImagePathException.class)
                .hasMessageContaining("非法路径字符");
    }

    @Test
    void rejectsWindowsReservedCharacters() {
        ImageProperties properties = new ImageProperties();
        properties.setBasePath(tempDir.toString());
        LocalImageStorage storage = new LocalImageStorage(properties);

        assertThatThrownBy(() -> storage.resolve(
                image("25.03.15", "605746", "00789508", "page:1.jpg")))
                .isInstanceOf(InvalidImagePathException.class);
    }

    @Test
    void rejectsMissingBasePath() {
        LocalImageStorage storage = new LocalImageStorage(new ImageProperties());

        assertThatThrownBy(() -> storage.resolve(image("25.03.15", "605746", "00789508", "page.jpg")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("image.basePath");
    }

    private PathDO image(String folder, String brxh, String bah, String filename) {
        return new PathDO(folder, filename, brxh, bah);
    }
}
