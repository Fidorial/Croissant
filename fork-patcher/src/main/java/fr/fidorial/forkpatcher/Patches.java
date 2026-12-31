package fr.fidorial.forkpatcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;

/// The directory holding what a fork changes in Fidorial.
///
/// @param root the directory
record Patches(Path root) {

    private static final String SUFFIX = ".patch";
    private static final String NEXT_FILE = "\ndiff --git ";
    private static final String DELETED = "\ndeleted file mode ";
    private static final String FIRST_CHANGE = "\n@@ ";

    /// {@return where the changes to the files of Fidorial are, one patch per file, under the path of the file}
    Path files() {
        return root.resolve("files");
    }

    /// {@return where the files the fork adds are, as they are, under their own path}
    Path added() {
        return root.resolve("added");
    }

    /// {@return where the commits made on top of the above are, one patch per commit}
    Path features() {
        return root.resolve("features");
    }

    /// What a file patch does.
    ///
    /// @param path    the file of Fidorial it is about
    /// @param content the patch
    record FilePatch(String path, byte[] content) {

        /// {@return whether the fork deletes the file: git cannot apply such a patch, which leaves out what the file held}
        boolean deletes() {
            final String text = new String(content, StandardCharsets.ISO_8859_1);
            return text.contains(DELETED) && !text.contains(FIRST_CHANGE);
        }
    }

    List<FilePatch> filePatches() {
        return list(files(), SUFFIX).entrySet().stream()
                .map(patch -> {
                    final String name = patch.getKey();
                    return new FilePatch(name.substring(0, name.length() - SUFFIX.length()), read(patch.getValue()));
                })
                .toList();
    }

    /// {@return the files the fork adds, by their path in Fidorial}
    TreeMap<String, Path> addedFiles() {
        return list(added(), "");
    }

    /// {@return the patches of the commits, in the order to apply them}
    List<Path> featurePatches() {
        return List.copyOf(list(features(), SUFFIX).values());
    }

    /// Writes one patch per file.
    ///
    /// @param diff  the changes of all the files, as written by `git diff`
    /// @param paths the files, in the order of the changes
    void writeFilePatches(final byte[] diff, final List<String> paths) {
        // one byte is one char, whatever the encoding of the files
        final String text = new String(diff, StandardCharsets.ISO_8859_1);
        int start = 0;
        for (final String path : paths) {
            final int next = text.indexOf(NEXT_FILE, start);
            final int end = next < 0 ? text.length() : next + 1;
            final Path patch = files().resolve(path + SUFFIX);
            try {
                Files.createDirectories(patch.getParent());
                Files.write(patch, text.substring(start, end).getBytes(StandardCharsets.ISO_8859_1));
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            start = end;
        }
    }

    /// Makes this directory hold the same patches as another one. Files that do not change are left alone.
    ///
    /// @param other the patches to take
    void replaceWith(final Patches other) {
        replace(files(), other.files());
        replace(added(), other.added());
        replace(features(), other.features());
    }

    private static void replace(final Path directory, final Path other) {
        final TreeMap<String, Path> before = list(directory, "");
        final TreeMap<String, Path> after = list(other, "");
        try {
            for (final var file : before.entrySet()) {
                if (!after.containsKey(file.getKey())) {
                    Files.delete(file.getValue());
                    deleteEmptyParents(file.getValue().getParent(), directory);
                }
            }
            for (final var file : after.entrySet()) {
                final Path target = directory.resolve(file.getKey());
                if (!Files.exists(target) || Files.mismatch(file.getValue(), target) >= 0) {
                    copy(file.getValue(), target);
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteEmptyParents(final Path directory, final Path last) throws IOException {
        Path current = directory;
        while (current.startsWith(last)) {
            try (final Stream<Path> content = Files.list(current)) {
                if (content.findAny().isPresent()) {
                    return;
                }
            }
            Files.delete(current);
            current = current.getParent();
        }
    }

    static void copy(final Path file, final Path target) throws IOException {
        Files.createDirectories(target.getParent());
        // the attributes tell whether the file can be run
        Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES,
                LinkOption.NOFOLLOW_LINKS);
    }

    /// {@return a value that changes with any of the patches}
    String fingerprint() {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
        for (final Path directory : List.of(files(), added(), features())) {
            list(directory, "").forEach((name, file) -> {
                final byte[] content = read(file);
                digest.update((directory.getFileName() + "/" + name + "\0" + content.length + "\0")
                        .getBytes(StandardCharsets.UTF_8));
                digest.update(content);
            });
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /// {@return the size of the fork, in words}
    String describe() {
        return count(filePatches().size(), "file patch", "file patches") + ", "
                + count(addedFiles().size(), "added file", "added files") + " and "
                + count(featurePatches().size(), "feature patch", "feature patches");
    }

    private static String count(final int number, final String one, final String many) {
        return number + " " + (number == 1 ? one : many);
    }

    static byte[] concatenate(final List<FilePatch> patches) {
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        patches.forEach(patch -> all.writeBytes(patch.content()));
        return all.toByteArray();
    }

    static void deleteRecursively(final Path directory) {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (final Stream<Path> content = Files.walk(directory)) {
            for (final Path path : content.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// {@return the files of a directory by their path in it, written with slashes and in the same order everywhere}
    private static TreeMap<String, Path> list(final Path directory, final String suffix) {
        final TreeMap<String, Path> files = new TreeMap<>();
        if (!Files.isDirectory(directory)) {
            return files;
        }
        try (final Stream<Path> content = Files.walk(directory)) {
            content.filter(file -> !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS))
                    .forEach(file -> {
                        final String name = directory.relativize(file).toString().replace('\\', '/');
                        if (name.endsWith(suffix)) {
                            files.put(name, file);
                        }
                    });
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    private static byte[] read(final Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
