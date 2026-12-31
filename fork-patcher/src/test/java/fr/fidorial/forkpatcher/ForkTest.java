package fr.fidorial.forkpatcher;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForkTest {

    private static final String SERVER = "server/src/main/java/Server.java";
    private static final String WORLD = "server/src/main/java/World.java";

    @TempDir
    private Path temporary;

    private Repository upstream;
    private String first;
    private Repository repository;
    private Repository sources;
    private final List<String> log = new ArrayList<>();

    @BeforeEach
    void createRepositories() {
        upstream = Repository.create(temporary.resolve("Fidorial"));
        upstream.write(".gitattributes", "* text=auto eol=lf\n*.bat text eol=crlf\n*.png binary\n")
                .write(".gitignore", "build/\nrun/\n*.log\n")
                .write(SERVER, lines("server"))
                .write(WORLD, lines("world"))
                .write("server/src/main/java/Unused.java", lines("unused"))
                .write("run.bat", "@echo off\r\necho one\r\necho two\r\n")
                .write("logo.png", new byte[]{0, 1, 2, 3, (byte) 200, 0, 10, 13, 10});
        first = upstream.commit("First");
        repository = createFork(temporary.resolve("My Fork"));
        sources = new Repository(repository.directory().resolve("fidorial"));
    }

    private Repository createFork(final Path directory) {
        final Repository fork = Repository.create(directory);
        fork.write(".gitignore", "/fidorial/\nbuild/\n").write("gradle.properties", """
                # a comment
                fidorialRef = %s
                fidorialBranch = dev/1
                fidorialRepository = %s
                
                org.gradle.caching = true
                """.formatted(first, upstream.directory()));
        fork.commit("Create the fork");
        return fork;
    }

    private static String lines(final String name) {
        return IntStream.rangeClosed(1, 40).mapToObj(line -> name + " line " + line + "\n").collect(joining());
    }

    private Fork fork() {
        return new Fork(repository.directory(), log::add);
    }

    /// What someone else gets from the repository of the fork.
    private Repository cloneAndApply(final String name) {
        repository.git("add", "--all");
        repository.run("commit", "--quiet", "--message", "Save");
        final Path directory = temporary.resolve(name);
        repository.git("clone", "--quiet", repository.directory().toString(), directory.toString());
        new Fork(directory, log::add).applyPatches(false);
        return new Repository(directory.resolve("fidorial"));
    }

    private static String fail(final Runnable action) {
        return assertThrows(ForkException.class, action::run).getMessage();
    }

    private List<String> patchFiles() {
        return files(repository.directory().resolve("patches"));
    }

    private static List<String> files(final Path directory) {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (final Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> directory.relativize(file).toString().replace('\\', '/')).sorted().toList();
        } catch (final IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void savesEveryKindOfChange() throws IOException {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "server line 3, déjà changed\n")
                .replace(SERVER, "server line 30\n", "")
                .replace("run.bat", "echo two\r\n", "echo two\r\necho three\r\n")
                .write("logo.png", new byte[]{0, 9, 8, 7, (byte) 255, 0, 13, 10})
                .write("server/src/main/java/fork/Added one.java", "class Added {\n    // é\n}\n")
                .write("server/src/main/java/fork/run.sh", "#!/bin/sh\n");
        Files.delete(sources.directory().resolve("server/src/main/java/Unused.java"));
        assertTrue(sources.directory().resolve("server/src/main/java/fork/run.sh").toFile().setExecutable(true));
        fork().rebuildPatches(false);

        sources.replace(SERVER, "server line 20\n", "server line 20, of a feature\n")
                .write("server/src/main/java/fork/Feature.java", "class Feature {\n}\n")
                .commit("[ci-skip] Fonctionnalité: one\n\nWith a body\n---\nand a line that looks like a separator");
        sources.git("mv", WORLD, "server/src/main/java/Monde.java");
        sources.replace("server/src/main/java/Monde.java", "world line 7\n", "monde line 7\n").commit("Rename a file");
        fork().rebuildPatches(false);

        assertEquals(List.of(
                "added/server/src/main/java/fork/Added one.java",
                "added/server/src/main/java/fork/run.sh",
                "features/0001-ci-skip-Fonctionnalit-one.patch",
                "features/0002-Rename-a-file.patch",
                "files/logo.png.patch",
                "files/run.bat.patch",
                "files/server/src/main/java/Server.java.patch",
                "files/server/src/main/java/Unused.java.patch"
        ), patchFiles());
        assertEquals("class Added {\n    // é\n}\n", repository.read("patches/added/server/src/main/java/fork/Added one.java"));
        assertFalse(repository.read("patches/files/server/src/main/java/Unused.java.patch").contains("unused line"),
                "the patch of a deleted file does not need what it held");

        final Repository other = cloneAndApply("Other");
        assertEquals(sources.sources(), other.sources());
        assertEquals("[ci-skip] Fonctionnalité: one", other.git("log", "-1", "--format=%s", "HEAD~1"));
        assertEquals("Élodie Dupont", other.git("log", "-1", "--format=%an"));
        assertTrue(Files.isExecutable(other.directory().resolve("server/src/main/java/fork/run.sh")));
        assertTrue(other.read("run.bat").endsWith("echo two\r\necho three\r\n"));
        assertEquals("", other.git("status", "--porcelain"));
    }

    @Test
    void savingTwiceChangesNothing() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "changed\n");
        fork().rebuildPatches(false);
        sources.replace(WORLD, "world line 3\n", "changed\n").commit("Feature");
        fork().rebuildPatches(false);
        repository.commit("Save");
        final String head = sources.head();

        fork().rebuildPatches(false);
        fork().applyPatches(false);

        assertEquals("", repository.git("status", "--porcelain"));
        assertEquals(head, sources.head());
    }

    @Test
    void uncommittedChangesGoInTheFilePatchesEvenBelowFeatures() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 20\n", "feature\n").commit("Feature");
        sources.replace(SERVER, "server line 3\n", "changed\n").write("New.java", "new\n");
        final String patched = sources.read(SERVER);
        fork().rebuildPatches(false);

        assertEquals("Feature\n" + Fork.FILE_PATCHES, sources.git("log", "--format=%s", "fidorial.."));
        assertEquals(patched, sources.read(SERVER));
        assertTrue(repository.read("patches/files/" + SERVER + ".patch").contains("+changed"));
        assertFalse(repository.read("patches/files/" + SERVER + ".patch").contains("+feature"));
        assertTrue(repository.has("patches/added/New.java"));
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void changesToTheCodeOfAFeatureAreRefusedAndKept() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 20\n", "feature\n").commit("Feature");
        fork().rebuildPatches(false);
        sources.replace(SERVER, "feature\n", "better feature\n");

        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("code that a feature brings"));
        assertTrue(sources.read(SERVER).contains("better feature\n"));
        assertEquals("M " + SERVER, sources.git("status", "--porcelain"));

        // what the message tells to do
        sources.git("add", "--all");
        sources.git("commit", "--quiet", "--fixup", "HEAD");
        sources.git("-c", "sequence.editor=:", "rebase", "--quiet", "-i", "--autosquash", "fidorial");
        fork().rebuildPatches(false);
        assertEquals(List.of("features/0001-Feature.patch"), patchFiles());
        assertTrue(repository.read("patches/features/0001-Feature.patch").contains("+better feature"));
    }

    @Test
    void anUpdateFollowsRenamedFiles() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "changed\n").write("server/src/main/java/Mine.java", "mine\n");
        fork().rebuildPatches(false);
        upstream.git("mv", "server/src/main/java", "server/src/main/moved");
        upstream.replace("server/src/main/moved/Server.java", "server line 35\n", "new line 35\n");
        final String second = upstream.commit("Move everything");

        fork().update(Optional.empty());

        final String server = sources.read("server/src/main/moved/Server.java");
        assertTrue(server.contains("changed\n") && server.contains("new line 35\n"));
        assertEquals(List.of("added/server/src/main/java/Mine.java", "files/server/src/main/moved/Server.java.patch"),
                patchFiles());
        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + second + "\n"));
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void anUpdateWaitsForConflictsToBeSolved() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        sources.replace(WORLD, "world line 3\n", "feature\n").commit("Feature");
        fork().rebuildPatches(false);
        repository.commit("Save");
        upstream.replace(SERVER, "server line 3\n", "theirs\n").replace(WORLD, "world line 3\n", "theirs\n");
        final String second = upstream.commit("Second");

        final String message = fail(() -> fork().update(Optional.empty()));
        assertTrue(message.contains(SERVER + " (changed on both sides)"), message);
        assertTrue(message.contains(Fork.FILE_PATCHES), message);
        assertEquals("", repository.git("status", "--porcelain"), "nothing changes until the end");
        assertTrue(fail(() -> fork().continueUpdate()).contains(SERVER));
        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("continueUpdate"));
        assertTrue(fail(() -> fork().applyPatches(true)).contains("continueUpdate"));

        solve(SERVER, "both\n");
        assertTrue(fail(() -> fork().continueUpdate()).contains("\"Feature\""));
        solve(WORLD, "both\n");
        fork().continueUpdate();

        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + second + "\n"));
        assertTrue(sources.read(SERVER).contains("server line 2\nboth\nserver line 4\n"));
        assertTrue(repository.read("patches/features/0001-Feature.patch").contains("-theirs\n+both\n"));
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    private void solve(final String file, final String solution) {
        sources.write(file, sources.read(file).replaceAll("(?s)<<<<<<< .*?>>>>>>> [^\n]*\n", solution));
    }

    @Test
    void conflictsCanBeSolvedWithGit() {
        prepareConflict();
        solve(SERVER, "both\n");
        sources.git("add", "--all");
        sources.git("rebase", "--continue");

        fork().rebuildPatches(false);

        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + upstream.head() + "\n"));
        assertTrue(repository.read("patches/files/" + SERVER + ".patch").contains("-theirs\n+both\n"));
    }

    @Test
    void anUpdateCanBeGivenUp() {
        prepareConflict();
        fork().abortUpdate();

        assertEquals("", repository.git("status", "--porcelain"));
        assertTrue(sources.read(SERVER).contains("mine\n"));
        fork().applyPatches(false);
        fork().rebuildPatches(false);
        assertEquals("", repository.git("status", "--porcelain"));
        assertTrue(fail(() -> fork().continueUpdate()).contains("No update is waiting"));
    }

    @Test
    void anUpdateCanBeGivenUpWithGit() {
        prepareConflict();
        sources.git("rebase", "--abort");

        assertTrue(fail(() -> fork().continueUpdate()).contains("given up with git"));
        fork().rebuildPatches(false);
        assertEquals("", repository.git("status", "--porcelain"));
    }

    private void prepareConflict() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        repository.commit("Save");
        upstream.replace(SERVER, "server line 3\n", "theirs\n").commit("Second");
        fail(() -> fork().update(Optional.empty()));
    }

    @Test
    void aFileDeletedByFidorialIsAConflict() throws IOException {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n").replace(WORLD, "world line 3\n", "mine\n");
        fork().rebuildPatches(false);
        Files.delete(upstream.directory().resolve(SERVER));
        upstream.commit("Second");

        assertTrue(fail(() -> fork().update(Optional.empty())).contains(SERVER + " (deleted by Fidorial, changed by the fork"));
        Files.delete(sources.directory().resolve(SERVER));
        fork().continueUpdate();

        assertEquals(List.of("files/" + WORLD + ".patch"), patchFiles());
    }

    @Test
    void changesFidorialTookInLeaveThePatches() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "fixed\n");
        fork().rebuildPatches(false);
        sources.replace(WORLD, "world line 3\n", "fixed\n").commit("Fix the world");
        fork().rebuildPatches(false);
        upstream.replace(SERVER, "server line 3\n", "fixed\n").replace(WORLD, "world line 3\n", "fixed\n").commit("Take the fixes in");

        fork().update(Optional.empty());

        assertEquals(upstream.sources(), sources.sources());
        assertEquals("", sources.git("log", "--format=%s", "fidorial.."));
        assertEquals(List.of(), patchFiles());
        sources.replace(SERVER, "server line 8\n", "mine again\n");
        fork().rebuildPatches(false);
        assertEquals(List.of("files/" + SERVER + ".patch"), patchFiles());
    }

    @Test
    void refusesToLoseChangesThatAreNotSaved() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n").write("New.java", "new\n").write("run/world.dat", "world\n");

        assertTrue(fail(() -> fork().applyPatches(false)).contains("rebuildPatches"));
        assertTrue(fail(() -> fork().update(Optional.empty())).contains("rebuildPatches"));
        assertTrue(sources.read(SERVER).contains("mine\n"));

        fork().applyPatches(true);
        assertFalse(sources.read(SERVER).contains("mine\n"));
        assertFalse(sources.has("New.java"));
        assertTrue(sources.has("run/world.dat"), "what Fidorial ignores, such as a test server, is left alone");
        assertTrue(sources.git("show", "discarded:" + SERVER).contains("mine\n"));
        assertEquals("new", sources.git("show", "discarded:New.java"));
    }

    @Test
    void refusesToLoseACommitThatIsNotSaved() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n").commit("Feature");
        assertTrue(fail(() -> fork().applyPatches(false)).contains("rebuildPatches"));
        assertEquals("Feature", sources.git("log", "-1", "--format=%s"));
    }

    @Test
    void refusesToOverwritePatchesThatChangedSince() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        repository.write("patches/added/Pulled.java", "pulled\n");

        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("--overwrite"));
        assertTrue(repository.has("patches/added/Pulled.java"));
        fork().rebuildPatches(true);
        assertEquals(List.of("files/" + SERVER + ".patch"), patchFiles());
    }

    @Test
    void takesInThePatchesOfOthers() {
        fork().applyPatches(false);
        repository.write("patches/added/Pulled.java", "pulled\n");
        fork().applyPatches(false);
        assertEquals("pulled\n", sources.read("Pulled.java"));
        assertEquals("", sources.git("status", "--porcelain"));
    }

    @Test
    void aVersionChangedByHandIsAnUpdate() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        upstream.git("mv", SERVER, "Server.java");
        final String second = upstream.commit("Second");
        repository.replace("gradle.properties", first, second);

        fork().applyPatches(false);

        assertTrue(sources.read("Server.java").contains("mine\n"));
        assertEquals(List.of("files/Server.java.patch"), patchFiles());
    }

    @Test
    void savingPutsAVersionChangedByHandBack() {
        fork().applyPatches(false);
        final String second = upstream.replace(WORLD, "world line 3\n", "theirs\n").commit("Second");
        repository.replace("gradle.properties", first, second);
        sources.replace(SERVER, "server line 3\n", "mine\n");

        fork().rebuildPatches(false);

        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + first + "\n"));
        assertTrue(log.stream().anyMatch(line -> line.contains("it is put back")), log.toString());
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void patchesMergeWithAnotherVersionInAFreshClone() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        // too far from the lines the patch names for a plain patch
        upstream.replace(SERVER, "server line 5\n", "theirs\n");
        final String second = upstream.commit("Second");
        repository.replace("gradle.properties", first, second);

        final Repository other = cloneAndApply("Other");

        assertTrue(other.read(SERVER).contains("mine\nserver line 4\ntheirs\n"));
    }

    @Test
    void aPatchThatDoesNotApplyLeavesTheSourcesAsTheyWere() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        final String head = sources.head();
        repository.replace("patches/files/" + SERVER + ".patch", "-server line 3\n", "-another line\n");

        assertTrue(fail(() -> fork().applyPatches(false)).contains("does not apply"));
        assertEquals(head, sources.head());
        assertEquals("", sources.git("status", "--porcelain"));
        assertFalse(repository.has("build/fork-patcher/fidorial"));
    }

    @Test
    void anAddedFileNeverReplacesOneOfFidorial() {
        fork().applyPatches(false);
        sources.write("New.java", "mine\n");
        fork().rebuildPatches(false);
        repository.commit("Save");
        final String second = upstream.write("New.java", "theirs\n").commit("Second");

        assertTrue(fail(() -> fork().update(Optional.empty())).contains("New.java (added on both sides)"));
        fork().abortUpdate();

        repository.replace("gradle.properties", first, second);
        assertTrue(fail(() -> cloneAndApply("Other")).contains("patches/added/New.java would replace a file Fidorial has too"));
    }

    @Test
    void goesToAnotherBranchThenFollowsIt() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        upstream.git("checkout", "--quiet", "-b", "dev/2");
        final String second = upstream.replace(WORLD, "world line 3\n", "theirs\n").commit("Second");
        upstream.git("tag", "dev-2.0-build.1+0.1.0");
        final String third = upstream.replace(WORLD, "world line 5\n", "theirs\n").commit("Third");

        fork().update(Optional.empty());
        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + first + "\n"), "dev/1 did not move");

        final String message = fail(() -> fork().update(Optional.of("dev/3")));
        assertTrue(message.contains("no branch, tag or commit dev/3") && message.contains("  dev/2\n  dev/1\n"), message);

        fork().update(Optional.of("dev-2.0-build.1+0.1.0"));
        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + second + "\nfidorialBranch = dev/1\n"));

        fork().update(Optional.of("dev/2"));
        assertEquals("""
                # a comment
                fidorialRef = %s
                fidorialBranch = dev/2
                fidorialRepository = %s
                
                org.gradle.caching = true
                """.formatted(third, upstream.directory()), repository.read("gradle.properties"));

        fork().update(Optional.of(first.substring(0, 12)));
        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + first + "\n"), "an update can go back");
        assertTrue(log.stream().anyMatch(line -> line.contains("(2 commits back)")), log.toString());
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void anUpdateBackInTimeCanBeGivenUp() {
        upstream.replace(SERVER, "server line 3\n", "theirs\n");
        final String second = upstream.commit("Second");
        repository.replace("gradle.properties", first, second);
        fork().applyPatches(false);
        sources.replace(SERVER, "theirs\n", "mine\n");
        fork().rebuildPatches(false);
        repository.commit("Save");

        fail(() -> fork().update(Optional.of(first)));
        sources.git("rebase", "--abort");
        fork().rebuildPatches(false);

        assertEquals("", repository.git("status", "--porcelain"));
    }

    @Test
    void lookingAtAnotherVersionNeverChangesThePatches() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        repository.commit("Save");
        upstream.replace(WORLD, "world line 3\n", "theirs\n").commit("Second");
        sources.git("fetch", "--quiet", "upstream");
        sources.git("checkout", "--quiet", "upstream/dev/1");

        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("git checkout fork"));
        assertTrue(fail(() -> fork().applyPatches(false)).contains("git checkout fork"));
        assertTrue(fail(() -> fork().update(Optional.empty())).contains("git checkout fork"));

        sources.git("checkout", "--quiet", "fork");
        fork().rebuildPatches(false);
        assertEquals("", repository.git("status", "--porcelain"));
    }

    @Test
    void anUpdateMadeWithGitIsTakenIn() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        sources.replace(WORLD, "world line 3\n", "feature\n").commit("Feature");
        fork().rebuildPatches(false);
        upstream.replace(SERVER, "server line 30\n", "theirs\n").commit("Second");
        final String third = upstream.replace(WORLD, "world line 30\n", "theirs\n").commit("Third");
        sources.git("fetch", "--quiet", "upstream");
        sources.git("rebase", "--quiet", "upstream/dev/1");

        assertTrue(fail(() -> fork().applyPatches(false)).contains("rebuildPatches"));
        fork().rebuildPatches(false);

        assertEquals(List.of("features/0001-Feature.patch", "files/" + SERVER + ".patch"), patchFiles());
        assertTrue(repository.read("gradle.properties").contains("fidorialRef = " + third + "\n"));
        assertTrue(log.stream().anyMatch(line -> line.contains("with git: the fork follows")), log.toString());
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void droppingEverythingLeavesNoPatch() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n").write("New.java", "new\n");
        fork().rebuildPatches(false);
        sources.git("reset", "--quiet", "--hard", "fidorial");
        fork().rebuildPatches(false);
        assertEquals(List.of(), patchFiles());
    }

    @Test
    void aForkMayOnlyAddFiles() {
        fork().applyPatches(false);
        sources.write("server/src/main/java/fork/New.java", "new\n");
        fork().rebuildPatches(false);
        assertEquals(List.of("added/server/src/main/java/fork/New.java"), patchFiles());
        assertEquals(sources.sources(), cloneAndApply("Other").sources());
    }

    @Test
    void aDeletedPatchIsDroppedFromTheSources() throws IOException {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "one\n").commit("One");
        sources.replace(SERVER, "server line 30\n", "two\n").commit("Two");
        fork().rebuildPatches(false);
        Files.delete(repository.directory().resolve("patches/features/0001-One.patch"));

        fork().applyPatches(false);

        assertEquals("Two", sources.git("log", "--format=%s", "fidorial.."));
        assertFalse(sources.read(SERVER).contains("one\n"));
        fork().rebuildPatches(false);
        assertEquals(List.of("features/0001-Two.patch"), patchFiles());
    }

    @Test
    void refusesWhatPatchesCannotHold() {
        fork().applyPatches(false);
        sources.git("checkout", "--quiet", "-b", "side");
        sources.replace(SERVER, "server line 3\n", "mine\n").commit("Side");
        sources.git("checkout", "--quiet", "fork");
        sources.git("merge", "--quiet", "--no-ff", "--message", "Merge", "side");
        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("merge commit"));

        sources.git("reset", "--quiet", "--hard", "fidorial");
        sources.replace(SERVER, "server line 3\n", "<<<<<<< HEAD\nmine\n=======\ntheirs\n>>>>>>> side\n");
        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("conflict markers"));

        sources.git("reset", "--quiet", "--hard", "fidorial");
        Repository.create(sources.directory().resolve("library")).write("file.txt", "one\n").commit("One");
        assertTrue(fail(() -> fork().rebuildPatches(false)).contains("cannot hold what was done to\n  library"));
        assertFalse(repository.has("patches"));
    }

    @Test
    void neverTouchesTheRepositoryOfTheFork() {
        fork().applyPatches(false);
        repository.write("work.txt", "not committed\n");
        final String head = repository.head();
        Patches.deleteRecursively(sources.directory().resolve(".git"));

        assertTrue(fail(() -> fork().applyPatches(true)).contains("was not made by applyPatches"));
        assertTrue(fail(() -> fork().rebuildPatches(true)).contains("does not exist yet"));

        assertEquals(head, repository.head());
        assertEquals("not committed\n", repository.read("work.txt"));
        assertTrue(sources.has(SERVER));
    }

    @Test
    void theVersionMustBeACommit() {
        repository.replace("gradle.properties", first, "dev/1");
        assertTrue(fail(() -> fork().applyPatches(false)).contains("--to=dev/1"));
        repository.replace("gradle.properties", "dev/1\nfidorialBranch", "0123456789012345678901234567890123456789\nfidorialBranch");
        assertTrue(fail(() -> fork().applyPatches(false)).contains("no commit 0123456789"));
    }

    @Test
    void theSameForkGivesTheSameCommitsEverywhere() {
        fork().applyPatches(false);
        sources.replace(SERVER, "server line 3\n", "mine\n");
        fork().rebuildPatches(false);
        sources.replace(WORLD, "world line 3\n", "mine\n").commit("Feature");
        fork().rebuildPatches(false);
        assertEquals(cloneAndApply("One").head(), cloneAndApply("Two").head());
        assertNotEquals(first, sources.head());
    }
}
