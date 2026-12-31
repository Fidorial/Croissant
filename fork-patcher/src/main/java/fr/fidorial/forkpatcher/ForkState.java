package fr.fidorial.forkpatcher;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/// What is remembered of `fidorial/` from one task to the next, in its `.git` directory.
final class ForkState {

    private static final String SAVED = "saved";
    private static final String PATCHES = "patches";
    private static final String TARGET = "update.target";
    private static final String BRANCH = "update.branch";

    private final Path file;

    ForkState(final Path file) {
        this.file = file;
    }

    /// An update that stopped on conflicts.
    ///
    /// @param target the commit of Fidorial it goes to
    /// @param branch the branch to follow once done
    record Update(String target, String branch) {
    }

    /// {@return whether a commit is the one {@code patches/} describes}
    ///
    /// @param commit a commit of `fidorial/`
    boolean isSaved(final String commit) {
        return commit.equals(read().getProperty(SAVED));
    }

    /// {@return whether {@code patches/} is as the last task left it, unlike after a {@code git pull}}
    ///
    /// @param patches the patches of the fork
    boolean knows(final Patches patches) {
        return patches.fingerprint().equals(read().getProperty(PATCHES));
    }

    /// {@return the update that waits for its conflicts to be solved}
    Optional<Update> update() {
        final Properties properties = read();
        final String target = properties.getProperty(TARGET);
        return target == null ? Optional.empty() : Optional.of(new Update(target, properties.getProperty(BRANCH)));
    }

    void saved(final String commit, final Patches patches) {
        final Properties properties = read();
        properties.setProperty(SAVED, commit);
        properties.setProperty(PATCHES, patches.fingerprint());
        write(properties);
    }

    void updateStarted(final Update update) {
        final Properties properties = read();
        properties.setProperty(TARGET, update.target());
        properties.setProperty(BRANCH, update.branch());
        write(properties);
    }

    void updateEnded() {
        final Properties properties = read();
        properties.remove(TARGET);
        properties.remove(BRANCH);
        write(properties);
    }

    private Properties read() {
        final Properties properties = new Properties();
        if (Files.exists(file)) {
            try (final Reader reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return properties;
    }

    private void write(final Properties properties) {
        try (final Writer writer = Files.newBufferedWriter(file)) {
            properties.store(writer, null);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
