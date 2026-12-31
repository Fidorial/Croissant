package fr.fidorial.forkpatcher;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/// Gives up an update that stopped on conflicts.
@UntrackedTask(because = "git tells what changed")
public abstract class AbortUpdateTask extends ForkTask {

    @TaskAction
    public void abortUpdate() {
        fork().abortUpdate();
    }
}
