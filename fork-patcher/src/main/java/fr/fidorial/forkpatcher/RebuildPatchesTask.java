package fr.fidorial.forkpatcher;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/// Saves the changes of `fidorial/` in `patches/`.
@UntrackedTask(because = "git tells what changed")
public abstract class RebuildPatchesTask extends ForkTask {

    @Internal
    @Option(option = "overwrite", description = "Replaces the patches even if they changed since they were applied")
    public abstract Property<Boolean> getOverwrite();

    @TaskAction
    public void rebuild() {
        fork().rebuildPatches(getOverwrite().getOrElse(false));
    }
}
