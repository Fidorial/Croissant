package fr.fidorial.forkpatcher;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.UntrackedTask;

/// A task on the patches of a fork.
@UntrackedTask(because = "git tells what changed")
public abstract class ForkTask extends DefaultTask {

    /// {@return the directory of the repository of the fork}
    @Internal
    public abstract DirectoryProperty getForkDirectory();

    /// {@return the fork, which tells the console what it does}
    final Fork fork() {
        return new Fork(getForkDirectory().get().getAsFile().toPath(), getLogger()::lifecycle);
    }
}
