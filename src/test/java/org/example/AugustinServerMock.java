package org.example;

import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

/** Fournit au tutoriel le dossier de mondes absent du serveur simulé. */
public final class AugustinServerMock extends ServerMock {
    private final File worldContainer;

    private AugustinServerMock(File worldContainer) {
        this.worldContainer = worldContainer;
    }

    public static ServerMock mock() {
        try {
            File directory = Files.createTempDirectory("augustin-mondes-").toFile();
            directory.deleteOnExit();
            return MockBukkit.mock(new AugustinServerMock(directory));
        } catch (IOException failure) {
            throw new UncheckedIOException("Impossible de préparer les mondes du test.", failure);
        }
    }

    @Override
    public File getWorldContainer() {
        return worldContainer;
    }
}
