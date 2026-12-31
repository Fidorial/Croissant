package fr.fidorial.forkpatcher;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

/// Makes `fidorial/` hold Fidorial with the patches of the fork applied.
@UntrackedTask(because = "git tells what changed")
public abstract class ApplyPatchesTask extends ForkTask {

    @Internal
    @Option(option = "discard", description = "Drops the changes of fidorial/ that are not saved in patches/")
    public abstract Property<Boolean> getDiscard();

    @TaskAction
    public void apply() {
        fork().applyPatches(getDiscard().getOrElse(false));
    }
}
