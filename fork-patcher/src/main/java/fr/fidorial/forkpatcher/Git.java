package fr.fidorial.forkpatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Runs git on one repository, which is always named: the sources of Fidorial live inside the repository of the fork,
/// and git would otherwise fall back on that one, with the work of the user in it, were the inner one missing.
final class Git {

    private static final byte[] NO_INPUT = new byte[0];

    /// The variables that point git to another repository, set for instance while a hook runs.
    private static final Set<String> LOCATIONS = Set.of("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_PREFIX",
            "GIT_COMMON_DIR", "GIT_NAMESPACE", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES");

    private final Path gitDirectory;
    private final Path workTree;
    private final Map<String, String> variables;

    Git(final Path gitDirectory, final Path workTree) {
        this(gitDirectory, workTree, Map.of());
    }

    private Git(final Path gitDirectory, final Path workTree, final Map<String, String> variables) {
        this.gitDirectory = gitDirectory;
        this.workTree = workTree;
        this.variables = variables;
    }

    /// What a git command answered.
    ///
    /// @param exitCode`0` when it succeeded
    /// @param output   what it wrote, as bytes since a patch holds files of any encoding
    /// @param messages what it told the user
    record Result(int exitCode, byte[] output, String messages) {

        boolean succeeded() {
            return exitCode == 0;
        }

        String text() {
            return new String(output, StandardCharsets.UTF_8).strip();
        }

        /// {@return the names git wrote with {@code -z}, each followed by a zero byte}
        List<String> names() {
            final String text = new String(output, StandardCharsets.UTF_8);
            return text.isEmpty() ? List.of() : List.of(text.split("\0"));
        }
    }

    /// {@return this git, run with more environment variables}
    ///
    /// @param more the variables to add
    Git with(final Map<String, String> more) {
        final Map<String, String> merged = new HashMap<>(variables);
        merged.putAll(more);
        return new Git(gitDirectory, workTree, merged);
    }

    /// Runs git and fails when it does.
    ///
    /// @param arguments the command and its arguments
    /// @return what it wrote, without the line break at the end
    String run(final String... arguments) {
        return check(attempt(NO_INPUT, arguments), arguments).text();
    }

    /// Runs git and fails when it does.
    ///
    /// @param arguments a command writing names separated by zero bytes, and its arguments
    /// @return the names
    List<String> names(final String... arguments) {
        return check(attempt(NO_INPUT, arguments), arguments).names();
    }

    /// Runs git and fails when it does.
    ///
    /// @param input     what git reads
    /// @param arguments the command and its arguments
    /// @return what it wrote
    byte[] feed(final byte[] input, final String... arguments) {
        return check(attempt(input, arguments), arguments).output();
    }

    Result attempt(final String... arguments) {
        return attempt(NO_INPUT, arguments);
    }

    /// Runs git without the settings of the user nor of the machine: signed commits, hooks, diff options or line ending
    /// conversions would give other patches from one machine to another.
    Result attempt(final byte[] input, final String... arguments) {
        return execute(input, environment -> {
            environment.keySet().removeIf(name -> name.startsWith("GIT_"));
            environment.put("GIT_CONFIG_NOSYSTEM", "1");
            environment.put("GIT_CONFIG_GLOBAL", gitDirectory.resolve("no-user-config").toString());
            environment.put("GIT_LITERAL_PATHSPECS", "1");
            environment.put("GIT_EDITOR", ":"); // keeps the messages of the commits as they are
            environment.put("LC_ALL", "C");
            for (final String role : List.of("AUTHOR", "COMMITTER")) {
                environment.put("GIT_" + role + "_NAME", "fork-patcher");
                environment.put("GIT_" + role + "_EMAIL", "fork-patcher@localhost");
            }
            environment.putAll(variables);
        }, arguments);
    }

    /// Runs git with the settings of the user, which may hold the proxy or the credentials the network asks for.
    Result attemptOnNetwork(final String... arguments) {
        return execute(NO_INPUT, environment -> {
            environment.keySet().removeAll(LOCATIONS);
            environment.put("GIT_TERMINAL_PROMPT", "0"); // nobody can answer Gradle
        }, arguments);
    }

    private Result check(final Result result, final String... arguments) {
        if (!result.succeeded()) {
            throw new ForkException("git " + String.join(" ", arguments) + " failed in " + workTree + ":\n"
                    + result.messages());
        }
        return result;
    }

    private Result execute(final byte[] input, final Environment settings, final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git", "--git-dir=" + gitDirectory, "--work-tree=" + workTree));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(command).directory(workTree.toFile());
        settings.applyTo(builder.environment());
        final Process process;
        try {
            process = builder.start();
        } catch (final IOException e) {
            throw new ForkException("Could not run git. Is it installed? See https://git-scm.com/downloads", e);
        }
        // the three streams are served at once: git stops on a full pipe
        final ByteArrayOutputStream messages = new ByteArrayOutputStream();
        final Thread listener = start(() -> process.getErrorStream().transferTo(messages));
        final Thread writer = start(() -> {
            try (final OutputStream stdin = process.getOutputStream()) {
                stdin.write(input);
            }
        });
        try {
            final byte[] output = process.getInputStream().readAllBytes();
            final int exitCode = process.waitFor();
            writer.join();
            listener.join();
            return new Result(exitCode, output, messages.toString(StandardCharsets.UTF_8).strip());
        } catch (final IOException e) {
            throw new ForkException("Could not read the answer of git", e);
        } catch (final InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new ForkException("Interrupted while git was running", e);
        }
    }

    private static Thread start(final StreamAction action) {
        final Thread thread = new Thread(() -> {
            try {
                action.run();
            } catch (final IOException gitEnded) {
                // git ended before it read everything: its exit code tells why
            }
        }, "fork-patcher-git");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @FunctionalInterface
    private interface StreamAction {
        void run() throws IOException;
    }

    @FunctionalInterface
    private interface Environment {
        void applyTo(Map<String, String> variables);
    }
}
