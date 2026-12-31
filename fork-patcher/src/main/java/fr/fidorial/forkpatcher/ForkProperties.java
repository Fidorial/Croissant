package fr.fidorial.forkpatcher;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The version of Fidorial the fork is made on, as told by its `gradle.properties`.
///
/// The file is read when a task runs instead of through Gradle, since an update changes it on the way.
final class ForkProperties {

    static final String REPOSITORY = "fidorialRepository";
    static final String BRANCH = "fidorialBranch";
    static final String REF = "fidorialRef";

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    private final Path file;

    ForkProperties(final Path file) {
        this.file = file;
    }

    /// {@return the address Fidorial is downloaded from}
    String repository() {
        return required(REPOSITORY);
    }

    /// {@return the branch of Fidorial updates come from}
    String branch() {
        return required(BRANCH);
    }

    /// {@return the commit of Fidorial the patches are made on}
    String ref() {
        final String ref = required(REF);
        if (!COMMIT.matcher(ref).matches()) {
            throw new ForkException(REF + " in gradle.properties must be the full hash of a commit, not '" + ref
                    + "'. To move to a branch, a tag or another commit: ./gradlew updateFidorial --to=" + ref);
        }
        return ref;
    }

    /// {@return whether the file names a commit as the one the patches are made on}
    ///
    /// @param commit the commit
    boolean isOn(final String commit) {
        return commit.equals(required(REF));
    }

    /// Writes the version of Fidorial, leaving the rest of the file as it is.
    ///
    /// @param ref    the commit the patches are made on
    /// @param branch the branch updates come from
    void save(final String ref, final String branch) {
        try {
            final String before = Files.readString(file);
            final String after = replace(replace(before, REF, ref), BRANCH, branch);
            if (!after.equals(before)) {
                Files.writeString(file, after);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String replace(final String text, final String key, final String value) {
        final Matcher line = Pattern.compile("(?m)^([ \\t]*" + key + "[ \\t]*[=:][ \\t]*).*$").matcher(text);
        return line.replaceFirst(match -> Matcher.quoteReplacement(match.group(1) + value));
    }

    private String required(final String key) {
        final Properties properties = new Properties();
        try {
            properties.load(new StringReader(Files.readString(file)));
        } catch (final IOException e) {
            throw new ForkException("Could not read " + file, e);
        }
        final String value = properties.getProperty(key, "").strip();
        if (value.isEmpty()) {
            throw new ForkException(key + " is missing from gradle.properties");
        }
        return value;
    }
}
