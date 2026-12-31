package fr.fidorial.forkpatcher;

import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/// Goes on with an update once its conflicts are solved.
@UntrackedTask(because = "git tells what changed")
public abstract class ContinueUpdateTask extends ForkTask {

    @TaskAction
    public void continueUpdate() {
        fork().continueUpdate();
    }
}
