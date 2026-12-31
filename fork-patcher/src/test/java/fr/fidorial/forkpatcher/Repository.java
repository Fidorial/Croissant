package fr.fidorial.forkpatcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// A git repository used as a developer would, with the `git` command.
record Repository(Path directory) {

    static Repository create(final Path directory) {
        try {
            Files.createDirectories(directory);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        final Repository repository = new Repository(directory);
        repository.git("init", "--quiet", "--initial-branch=dev/1");
        return repository;
    }

    String git(final String... arguments) {
        final Outcome outcome = run(arguments);
        if (outcome.exitCode() != 0) {
            throw new AssertionError("git " + String.join(" ", arguments) + "\n" + outcome.output());
        }
        return outcome.output();
    }

    record Outcome(int exitCode, String output) {
    }

    Outcome run(final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().putAll(Map.of(
                "GIT_CONFIG_GLOBAL", "/dev/null",
                "GIT_EDITOR", ":",
                "GIT_AUTHOR_NAME", "Élodie Dupont",
                "GIT_AUTHOR_EMAIL", "elodie@example.org",
                "GIT_COMMITTER_NAME", "Élodie Dupont",
                "GIT_COMMITTER_EMAIL", "elodie@example.org"));
        try {
            final Process process = builder.start();
            final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return new Outcome(process.waitFor(), output);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    Repository write(final String path, final String content) {
        return write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    Repository write(final String path, final byte[] content) {
        try {
            final Path file = directory.resolve(path);
            Files.createDirectories(file.getParent());
            Files.write(file, content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    String read(final String path) {
        try {
            return Files.readString(directory.resolve(path));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Repository replace(final String path, final String text, final String replacement) {
        final String content = read(path);
        if (!content.contains(text)) {
            throw new AssertionError(path + " does not hold " + text + ":\n" + content);
        }
        return write(path, content.replace(text, replacement));
    }

    boolean has(final String path) {
        return Files.exists(directory.resolve(path));
    }

    String commit(final String message) {
        git("add", "--all");
        git("commit", "--quiet", "--message", message);
        return head();
    }

    String head() {
        return git("rev-parse", "HEAD");
    }

    /// {@return a value that tells all the files and what they hold}
    String sources() {
        return git("rev-parse", "HEAD^{tree}");
    }
}
