package fr.fidorial.forkpatcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// A fork of Fidorial kept as patches.
///
/// The repository of the fork holds `patches/`. The sources are in `fidorial/`, a git repository of its
/// own that is never committed: the history of Fidorial up to the commit the patches are made on, which the tag
/// {@value #BASE} marks, then the changes of the fork.
///
/// <pre>
/// commits of Fidorial ── fidorialRef ── file patches ── feature 1 ── feature 2
///                        (tag fidorial)  patches/files   patches/features
///                                        patches/added
/// </pre>
///
/// An update moves the commits of the fork on top of a newer Fidorial with `git rebase`. Unlike patches applied
/// to files that changed since, it knows the three versions of each file and follows those that were renamed.
public final class Fork {

    /// The first commit of the fork, when it changes, adds or deletes files outside of its features.
    static final String FILE_PATCHES = "Fork: file patches";

    private static final String BASE = "fidorial";
    private static final String BRANCH = "fork";
    private static final String DISCARDED = "discarded";
    private static final String REMOTE = "upstream";
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{7,40}");

    private final Path sources;
    private final Path workDirectory;
    private final Path gitDirectory;
    private final Git git;
    private final Patches patches;
    private final ForkProperties properties;
    private final ForkState state;
    private final Consumer<String> log;

    /// @param directory the directory of the repository of the fork
    /// @param log       told what is done
    public Fork(final Path directory, final Consumer<String> log) {
        this.sources = directory.resolve("fidorial");
        this.workDirectory = directory.resolve("build").resolve("fork-patcher");
        this.gitDirectory = sources.resolve(".git");
        this.git = new Git(gitDirectory, sources);
        this.patches = new Patches(directory.resolve("patches"));
        this.properties = new ForkProperties(directory.resolve("gradle.properties"));
        this.state = new ForkState(gitDirectory.resolve("fork-patcher.properties"));
        this.log = log;
    }

    /// Makes `fidorial/` hold Fidorial with the patches of the fork applied. It is left as it was when a patch does
    /// not apply.
    ///
    /// @param discard whether to drop the changes that are not saved in `patches/` instead of refusing
    public void applyPatches(final boolean discard) {
        final boolean created = !isCreated();
        if (!apply(discard)) {
            log.accept("fidorial/ is up to date: " + describe());
        } else if (created) {
            log.accept("Open fidorial/ in your IDE, or build it: cd fidorial && ./gradlew build");
        }
    }

    /// {@return whether there was something to apply}
    private boolean apply(final boolean discard) {
        final String ref = properties.ref();
        if (!isCreated()) {
            create();
        }
        requireNoGitOperation();
        if (!discard) {
            requireBranch();
        }
        if (hasUnsavedChanges()) {
            if (!discard) {
                throw new ForkException("""
                        fidorial/ holds changes that are not saved in patches/ yet.
                        Save them:   ./gradlew rebuildPatches
                        Or drop them: ./gradlew applyPatches --discard""");
            }
            keepAside();
        } else if (state.knows(patches)) {
            if (ref.equals(base())) {
                return false;
            }
            moveTo(new ForkState.Update(ref, properties.branch())); // fidorialRef was changed by hand
            return true;
        }
        download(ref);
        final String commit = assemble(ref, patches);
        git.run("checkout", "--quiet", "--force", "-B", BRANCH, commit);
        git.run("clean", "--quiet", "--force", "-d"); // but what Fidorial ignores: builds and test servers
        git.run("tag", "--force", BASE, ref);
        state.saved(commit, patches);
        log.accept("fidorial/ is ready: " + describe());
        return true;
    }

    /// Makes `patches/` hold what `fidorial/` changes: a feature patch for each commit, a file patch for the
    /// rest, committed or not.
    ///
    /// @param overwrite whether to replace patches that changed since they were applied instead of refusing
    public void rebuildPatches(final boolean overwrite) {
        if (!isCreated()) {
            throw new ForkException("There is nothing to save, fidorial/ does not exist yet: run ./gradlew applyPatches");
        }
        requireNoGitOperation();
        requireBranch();
        if (!overwrite && !state.knows(patches)) {
            throw new ForkException("""
                    patches/ changed since it was applied, by a git pull or by hand: saving now would lose these changes.
                    When fidorial/ holds nothing new, take them in: ./gradlew applyPatches
                    Otherwise, replace them, then see what they were with "git diff patches":
                      ./gradlew rebuildPatches --overwrite""");
        }
        commitChanges();
        save();
        log.accept("patches/ is saved: " + patches.describe());
    }

    /// Moves the fork to another version of Fidorial, then saves its patches.
    ///
    /// @param to a branch, which is followed from then on, a tag or a commit; nothing for the latest commit of the
    ///           branch already followed
    public void update(final Optional<String> to) {
        apply(false);
        fetch();
        final ForkState.Update update = find(to);
        if (to.isEmpty() && isAncestor(update.target(), base())) {
            log.accept("The fork already has the latest commit of " + update.branch());
            return;
        }
        moveTo(update);
    }

    /// Goes on with an update whose conflicts were solved.
    public void continueUpdate() {
        requireUpdate();
        if (isRebasing()) {
            final Set<String> unsolved = withConflictMarkers(git.names("diff", "--name-only", "-z", "HEAD"));
            if (!unsolved.isEmpty()) {
                throw new ForkException("There are still conflict markers (<<<<<<<, =======, >>>>>>>) in:\n"
                        + indent(unsolved));
            }
            git.run("add", "--all");
            afterRebase(git.attempt("rebase", "--continue"));
        } else {
            afterUpdate(); // the conflicts were solved with git or from an IDE
        }
    }

    /// Gives up an update, leaving the fork as it was.
    public void abortUpdate() {
        requireUpdate();
        if (isRebasing()) {
            git.run("rebase", "--abort");
        }
        state.updateEnded();
        properties.save(base(), properties.branch()); // fidorialRef may have been changed by hand
        log.accept("The update was given up. The fork is still on Fidorial " + abbreviate(base()));
    }

    private boolean isCreated() {
        return Files.isDirectory(gitDirectory);
    }

    private void create() {
        final String repository = properties.repository();
        try {
            Files.createDirectories(sources);
            try (final Stream<Path> content = Files.list(sources)) {
                if (content.findAny().isPresent()) {
                    throw new ForkException("fidorial/ was not made by applyPatches, and would be overwritten: "
                            + "move it somewhere else");
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        git.run("init", "--quiet", "--template=", "--initial-branch=" + BRANCH);
        git.run("config", "core.longpaths", "true"); // Windows refuses the longest packages otherwise
        git.run("config", "merge.directoryRenames", "false"); // a class the fork adds stays in the package it names
        git.run("remote", "add", REMOTE, repository);
    }

    private void fetch() {
        final String repository = properties.repository();
        log.accept("Downloading Fidorial from " + repository);
        git.run("config", "remote." + REMOTE + ".url", repository);
        final Git.Result result = git.attemptOnNetwork("fetch", "--quiet", "--no-tags", "--prune", REMOTE,
                "+refs/heads/*:refs/remotes/" + REMOTE + "/*");
        if (!result.succeeded()) {
            throw new ForkException("Could not download Fidorial from " + repository + ":\n" + result.messages());
        }
    }

    private void download(final String commit) {
        if (exists(commit)) {
            return;
        }
        fetch();
        if (!exists(commit)) {
            git.attemptOnNetwork("fetch", "--quiet", "--no-tags", REMOTE, commit); // out of the branches: a pull request
        }
        if (!exists(commit)) {
            throw new ForkException("Fidorial has no commit " + commit + ": check fidorialRef in gradle.properties");
        }
    }

    private ForkState.Update find(final Optional<String> to) {
        final String branch = to.orElseGet(properties::branch);
        final Optional<String> latest = commit("refs/remotes/" + REMOTE + "/" + branch);
        if (latest.isPresent()) {
            return new ForkState.Update(latest.get(), branch);
        }
        if (to.isPresent()) {
            final String name = to.get();
            Optional<String> commit = HASH.matcher(name).matches() ? commit(name) : Optional.empty();
            if (commit.isEmpty() && git.attemptOnNetwork("fetch", "--quiet", "--no-tags", REMOTE,
                    name.length() == 40 ? name : "refs/tags/" + name).succeeded()) {
                commit = commit("FETCH_HEAD");
            }
            if (commit.isPresent()) {
                return new ForkState.Update(commit.get(), properties.branch());
            }
        }
        throw new ForkException("Fidorial has no " + (to.isPresent() ? "branch, tag or commit " : "branch ") + branch
                + ". Its branches are:\n"
                + indent(git.run("for-each-ref", "--sort=-committerdate", "--format=%(refname:lstrip=3)",
                "refs/remotes/" + REMOTE).lines().toList())
                + "\nPick one with: ./gradlew updateFidorial --to=<branch>");
    }

    private void moveTo(final ForkState.Update update) {
        final String base = base();
        log.accept("Moving the fork from Fidorial " + abbreviate(base) + " to " + abbreviate(update.target()));
        download(update.target());
        state.updateStarted(update);
        afterRebase(git.attempt("rebase", "--onto", update.target(), base));
    }

    private void afterRebase(final Git.Result result) {
        if (isRebasing()) {
            throw stopped(result);
        }
        if (!result.succeeded()) {
            state.updateEnded();
            throw new ForkException("git could not move the fork:\n" + result.messages());
        }
        afterUpdate();
    }

    private void afterUpdate() {
        final String before = markedBase();
        final String after = base();
        if (after.equals(before) && !isMovedTo(state.update().orElseThrow().target(), before)) {
            state.updateEnded();
            throw new ForkException("The update was given up with git. The fork is still on Fidorial " + abbreviate(before));
        }
        commitChanges();
        save();
        final String further = git.run("rev-list", "--count", before + ".." + after);
        log.accept("The fork is now on Fidorial " + abbreviate(after) + " (" + (further.equals("0")
                ? git.run("rev-list", "--count", after + ".." + before) + " commits back"
                : further + " commits further") + "), with " + patches.describe());
        final String repository = properties.repository().replaceFirst("\\.git$", "");
        if (repository.startsWith("https://github.com/")) {
            log.accept("What changed: " + repository + "/compare/" + abbreviate(before) + "..." + abbreviate(after));
        }
        log.accept("Build it, then commit gradle.properties and patches/");
    }

    private ForkException stopped(final Git.Result result) {
        final List<String> files = git.names("status", "--porcelain=v2", "-z").stream()
                .filter(line -> line.startsWith("u "))
                .map(line -> line.split(" ", 11))
                .map(fields -> fields[10] + " (" + switch (fields[1]) {
                    case "UU" -> "changed on both sides";
                    case "AA" -> "added on both sides";
                    case "DU" -> "deleted by Fidorial, changed by the fork: delete it or keep it";
                    case "UD" -> "changed by Fidorial, deleted by the fork: delete it or keep it";
                    default -> "moved on both sides: keep it in one place";
                } + ")")
                .toList();
        final String next = """
                then run:
                  ./gradlew continueUpdate
                Or go back to the previous version:
                  ./gradlew abortUpdate""";
        if (files.isEmpty()) {
            return new ForkException("git stopped in the middle of the update:\n" + indent(result.messages().lines().toList())
                    + "\nSettle this in fidorial/, " + next);
        }
        return new ForkException("""
                Fidorial and the fork changed the same code, in "%s". Nothing is lost, the update waits in fidorial/ for:
                %s
                In these files, the new code of Fidorial is between <<<<<<< and =======, the one of the fork between
                ======= and >>>>>>>. Keep what is needed from both and remove these three lines, %s"""
                .formatted(git.run("log", "-1", "--format=%s", "REBASE_HEAD"), indent(files), next));
    }

    /// Builds the commits that patches describe, away from the sources the user works on.
    ///
    /// @param base the commit of Fidorial to apply them to
    /// @param from the patches
    /// @return the last commit
    private String assemble(final String base, final Patches from) {
        return inTemporaryTree(base, (tree, directory) -> {
            applyFilePatches(tree, from, base);
            addFiles(tree, directory, from);
            if (!tree.attempt("diff", "--cached", "--quiet").succeeded()) {
                tree.run("checkout", "--quiet", "--detach", commitFilePatches(tree.run("write-tree"), base));
            }
            for (final Path feature : from.featurePatches()) {
                final Git.Result result = tree.attempt("am", "--quiet", "--3way", "--keep-non-patch", "--keep-cr",
                        "--whitespace=nowarn", "--committer-date-is-author-date", feature.toString());
                if (!result.succeeded()) {
                    throw doesNotApply("patches/features/" + feature.getFileName(), base, result);
                }
            }
            return tree.run("rev-parse", "HEAD");
        });
    }

    private void applyFilePatches(final Git tree, final Patches from, final String base) {
        final Map<Boolean, List<Patches.FilePatch>> byDeletion = from.filePatches().stream()
                .collect(Collectors.partitioningBy(Patches.FilePatch::deletes));
        final byte[] changes = Patches.concatenate(byDeletion.get(false));
        if (changes.length > 0 && !tree.attempt(changes, "apply", "--index", "--whitespace=nowarn", "-").succeeded()) {
            // made on another version of Fidorial: each patch names the version of the file it changes, to merge from
            final Git.Result result = tree.attempt(changes, "apply", "--3way", "--whitespace=nowarn", "-");
            if (!result.succeeded()) {
                throw doesNotApply("A patch of patches/files", base, result);
            }
        }
        final List<String> deleted = byDeletion.get(true).stream().map(Patches.FilePatch::path).toList();
        if (!deleted.isEmpty()) {
            tree.feed(join(deleted), "rm", "--quiet", "--ignore-unmatch", "--pathspec-from-file=-", "--pathspec-file-nul");
        }
    }

    private static void addFiles(final Git tree, final Path directory, final Patches from) {
        final Map<String, Path> added = from.addedFiles();
        if (added.isEmpty()) {
            return;
        }
        added.forEach((path, file) -> {
            final Path target = directory.resolve(path);
            if (Files.exists(target)) {
                throw new ForkException("patches/added/" + path + " would replace a file Fidorial has too. "
                        + "Rename yours, or delete it and change the one of Fidorial");
            }
            try {
                Patches.copy(file, target);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        // even the files Fidorial ignores: the fork chose to have them
        tree.feed(join(added.keySet()), "add", "--force", "--pathspec-from-file=-", "--pathspec-file-nul");
    }

    private ForkException doesNotApply(final String patch, final String base, final Git.Result result) {
        return new ForkException("""
                %s does not apply to Fidorial %s, so fidorial/ was left as it was:
                %s
                
                If fidorialRef was changed by hand, put the previous one back and run
                  ./gradlew updateFidorial --to=%s
                which lets you solve the conflicts. If patches/ was changed by hand, put it back and make the change in
                fidorial/ instead. If patches/ comes from the merge of a branch made on an older Fidorial, update that
                branch first, then merge it again.""".formatted(patch, abbreviate(base), result.messages(), base));
    }

    /// Commits what the user changed since the last commit along with the file patches, below the features.
    private void commitChanges() {
        if (git.run("status", "--porcelain").isEmpty()) {
            return;
        }
        final String base = base();
        final String top = git.run("rev-parse", "HEAD");
        final String filePatches = filePatches(base).orElse(base);
        git.run("add", "--all");
        final String tree = git.run("write-tree");
        final Optional<String> commit = top.equals(filePatches)
                ? Optional.of(commitFilePatches(tree, base))
                : commitBelowFeatures(git.run("commit-tree", tree, "-p", top, "-m", "Changes to save"), base, filePatches, top);
        if (commit.isEmpty()) {
            git.run("reset", "--quiet");
            throw new ForkException("""
                    Some of your changes are about code that a feature brings, so they cannot go in the file patches.
                    In fidorial/, commit them, either as a new feature:
                      git add --all && git commit
                    or in the feature they belong to, whose hash "git log %1$s.." tells:
                      git add --all && git commit --fixup <hash> && git rebase -i --autosquash %1$s
                    then run ./gradlew rebuildPatches again.""".formatted(BASE));
        }
        git.run("reset", "--quiet", "--soft", commit.get()); // the same sources: no file is written
    }

    private Optional<String> commitBelowFeatures(final String changes, final String base, final String filePatches,
                                                 final String top) {
        return inTemporaryTree(filePatches, (tree, directory) -> {
            if (!tree.attempt("cherry-pick", "--no-commit", changes).succeeded()) {
                return Optional.empty();
            }
            final String below = commitFilePatches(tree.run("write-tree"), base);
            tree.run("checkout", "--quiet", "--force", "--detach", top);
            if (!tree.attempt("rebase", "--onto", below, filePatches).succeeded()) {
                return Optional.empty();
            }
            final String commit = tree.run("rev-parse", "HEAD");
            return haveSameSources(commit, changes) ? Optional.of(commit) : Optional.empty();
        });
    }

    /// {@return a commit of the file patches, always the same for the same sources; the one of Fidorial when there is
    /// nothing to change}
    private String commitFilePatches(final String tree, final String base) {
        if (tree.equals(git.run("rev-parse", base + "^{tree}"))) {
            return base;
        }
        final String date = git.run("log", "-1", "--format=%cI", base);
        return git.with(Map.of("GIT_AUTHOR_DATE", date, "GIT_COMMITTER_DATE", date))
                .run("commit-tree", tree, "-p", base, "-m", FILE_PATCHES);
    }

    private Optional<String> filePatches(final String base) {
        return git.run("log", "--reverse", "--format=%H%s", base + "..HEAD").lines()
                .findFirst()
                .filter(commit -> commit.substring(40).equals(FILE_PATCHES))
                .map(commit -> commit.substring(0, 40));
    }

    /// Writes the commits of the fork in `patches/` and the version of Fidorial they are made on in
    /// `gradle.properties`, once sure that applying them gives the same sources back.
    private void save() {
        final String base = base();
        if (state.update().isEmpty() && !base.equals(markedBase())) {
            log.accept("fidorial/ was moved to Fidorial " + abbreviate(base) + " with git: the fork follows");
        } else if (state.update().isEmpty() && !properties.isOn(base)) {
            log.accept("fidorialRef was changed by hand, while fidorial/ is still on " + abbreviate(base) + ": it is put back. "
                    + "To move to another version: ./gradlew updateFidorial --to=<branch, tag or commit>");
        }
        final String top = git.run("rev-parse", "HEAD");
        if (!git.run("rev-list", "--merges", "--max-count=1", base + ".." + top).isEmpty()) {
            throw new ForkException("fidorial/ has a merge commit, which no patch can hold: "
                    + "use git rebase or git cherry-pick instead of git merge");
        }
        final Set<String> unsolved = withConflictMarkers(git.names("diff", "--name-only", "--no-renames",
                "--diff-filter=d", "-z", base, top));
        if (!unsolved.isEmpty()) {
            throw new ForkException("There are conflict markers (<<<<<<<, =======, >>>>>>>) left in:\n" + indent(unsolved));
        }
        final Patches rebuilt = new Patches(workDirectory.resolve("patches"));
        Patches.deleteRecursively(rebuilt.root());
        final Optional<String> filePatches = filePatches(base);
        filePatches.ifPresent(commit -> writeFilePatches(base, commit, rebuilt));
        git.run("format-patch", "--quiet", "--zero-commit", "--full-index", "--no-signature", "--no-stat", "--no-numbered",
                "--output-directory", rebuilt.features().toString(), filePatches.orElse(base) + ".." + top);
        final List<String> lost = git.names("diff", "--name-only", "--no-renames", "-z", assemble(base, rebuilt), top);
        if (!lost.isEmpty()) {
            throw new ForkException("patches/ was left as it was: patches cannot hold what was done to\n" + indent(lost));
        }
        patches.replaceWith(rebuilt);
        Patches.deleteRecursively(rebuilt.root());
        properties.save(base, state.update().map(ForkState.Update::branch).orElseGet(properties::branch));
        git.run("tag", "--force", BASE, base);
        state.updateEnded();
        state.saved(top, patches);
    }

    private void writeFilePatches(final String base, final String commit, final Patches to) {
        to.writeFilePatches(diff(base, commit, "M", "--binary"), changed(base, commit, "M"));
        to.writeFilePatches(diff(base, commit, "D", "--irreversible-delete"), changed(base, commit, "D"));
        final List<String> added = changed(base, commit, "A");
        if (!added.isEmpty()) {
            final Git index = git.with(Map.of("GIT_INDEX_FILE", gitDirectory.resolve("fork-patcher-index").toString()));
            index.run("read-tree", commit);
            // git cuts the prefix at slashes to make the missing directories, on Windows too
            index.feed(join(added), "checkout-index", "--force", "-z", "--stdin",
                    "--prefix=" + to.added().toString().replace('\\', '/') + "/");
        }
    }

    private byte[] diff(final String base, final String commit, final String kind, final String option) {
        return git.feed(new byte[0], "diff", "--full-index", "--no-renames", "--diff-filter=" + kind, option, base, commit);
    }

    private List<String> changed(final String base, final String commit, final String kind) {
        return git.names("diff", "--name-only", "-z", "--no-renames", "--diff-filter=" + kind, base, commit);
    }

    private <T> T inTemporaryTree(final String commit, final TreeAction<T> action) {
        final Path directory = workDirectory.resolve("fidorial");
        removeTemporaryTree(directory);
        git.run("worktree", "add", "--quiet", "--detach", directory.toString(), commit);
        try {
            // such a tree holds a .git file naming the directory git keeps for it
            final String link = Files.readString(directory.resolve(".git")).strip();
            return action.run(new Git(directory.resolve(link.substring("gitdir: ".length())), directory), directory);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            try {
                removeTemporaryTree(directory);
            } catch (final UncheckedIOException e) {
                log.accept("Could not delete " + directory + ", the next task will: " + e.getMessage());
            }
        }
    }

    private void removeTemporaryTree(final Path directory) {
        Patches.deleteRecursively(directory);
        git.run("worktree", "prune");
    }

    @FunctionalInterface
    private interface TreeAction<T> {
        T run(Git tree, Path directory);
    }

    private void requireNoGitOperation() {
        if (state.update().isPresent() && !isRebasing() && base().equals(markedBase())) {
            state.updateEnded(); // given up with git
        }
        if (state.update().isPresent() && isRebasing()) {
            throw new ForkException("""
                    An update is waiting for its conflicts to be solved in fidorial/.
                    Once solved: ./gradlew continueUpdate
                    To give up:  ./gradlew abortUpdate""");
        }
        if (isRebasing() || Stream.of("CHERRY_PICK_HEAD", "REVERT_HEAD", "MERGE_HEAD")
                .anyMatch(name -> Files.exists(gitDirectory.resolve(name)))) {
            throw new ForkException("fidorial/ is in the middle of a git rebase, cherry-pick, revert or merge: "
                    + "finish it, or give it up, first");
        }
    }

    private void requireBranch() {
        if (!git.attempt("symbolic-ref", "--quiet", "HEAD").text().equals("refs/heads/" + BRANCH)) {
            throw new ForkException("""
                    fidorial/ is not on its branch "%1$s", which the patches are made from. Go back to it:
                      cd fidorial && git checkout %1$s
                    To take commits from another branch, use git cherry-pick once there.""".formatted(BRANCH));
        }
    }

    private void requireUpdate() {
        if (!isCreated() || state.update().isEmpty()) {
            throw new ForkException("No update is waiting. To start one: ./gradlew updateFidorial");
        }
    }

    private boolean isRebasing() {
        return Files.exists(gitDirectory.resolve("rebase-merge")) || Files.exists(gitDirectory.resolve("rebase-apply"));
    }

    private boolean hasUnsavedChanges() {
        return commit("HEAD").filter(head -> !state.isSaved(head) || !git.run("status", "--porcelain").isEmpty()).isPresent();
    }

    private void keepAside() {
        git.run("add", "--all");
        final String commit = git.run("commit-tree", git.run("write-tree"), "-p", "HEAD", "-m", "Discarded changes");
        git.run("tag", "--force", DISCARDED, commit);
        log.accept("The changes that were not saved are dropped. The tag " + DISCARDED + " of fidorial/ still has them");
    }

    private Set<String> withConflictMarkers(final List<String> files) {
        return files.stream()
                .filter(file -> {
                    final Path path = sources.resolve(file);
                    try {
                        return Files.isRegularFile(path) && hasConflictMarkers(Files.readAllBytes(path));
                    } catch (final IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean hasConflictMarkers(final byte[] content) {
        final String text = "\n" + new String(content, StandardCharsets.ISO_8859_1);
        return text.contains("\n<<<<<<< ") || text.contains("\n>>>>>>> ");
    }

    private String describe() {
        return "Fidorial " + abbreviate(base()) + " with " + patches.describe();
    }

    /// {@return the commit of Fidorial the changes of the fork are made on: the target of an update as soon as git is done
    /// with it, whoever told git to go on, or the one the user moved the fork to with git}
    private String base() {
        final String marked = markedBase();
        return Stream.concat(state.update().map(ForkState.Update::target).stream(), latestOfFidorial().stream())
                .filter(commit -> isMovedTo(commit, marked))
                .findFirst()
                .orElse(marked);
    }

    /// {@return the latest commit of the branches of Fidorial that the fork contains}
    private Optional<String> latestOfFidorial() {
        final List<String> command = new ArrayList<>(List.of("merge-base", "HEAD"));
        command.addAll(git.run("for-each-ref", "--format=%(refname)", "refs/remotes/" + REMOTE).lines().toList());
        final Git.Result result = git.attempt(command.toArray(String[]::new));
        return result.succeeded() ? Optional.of(result.text()) : Optional.empty();
    }

    private boolean isMovedTo(final String target, final String from) {
        // an update can go back in time, to a version the previous one contains
        return isAncestor(target, "HEAD") && (!isAncestor(from, "HEAD") || isAncestor(from, target));
    }

    private String markedBase() {
        return git.run("rev-parse", "refs/tags/" + BASE + "^{commit}");
    }

    private Optional<String> commit(final String name) {
        final Git.Result result = git.attempt("rev-parse", "--verify", "--quiet", name + "^{commit}");
        return result.succeeded() ? Optional.of(result.text()) : Optional.empty();
    }

    private boolean exists(final String commit) {
        return git.attempt("cat-file", "-e", commit + "^{commit}").succeeded();
    }

    private boolean isAncestor(final String commit, final String of) {
        return git.attempt("merge-base", "--is-ancestor", commit, of).succeeded();
    }

    private boolean haveSameSources(final String commit, final String other) {
        return git.attempt("diff", "--quiet", commit, other).succeeded();
    }

    private static String abbreviate(final String commit) {
        return commit.substring(0, 10);
    }

    private static String indent(final Iterable<String> lines) {
        return "  " + String.join("\n  ", lines);
    }

    private static byte[] join(final Iterable<String> names) {
        return String.join("\0", names).getBytes(StandardCharsets.UTF_8);
    }
}
