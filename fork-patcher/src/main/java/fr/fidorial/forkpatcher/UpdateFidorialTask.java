package fr.fidorial.forkpatcher;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.api.tasks.options.Option;

import java.util.Optional;

/// Moves the fork to another version of Fidorial.
@UntrackedTask(because = "git tells what changed")
public abstract class UpdateFidorialTask extends ForkTask {

    @Internal
    @Option(option = "to", description = "The branch to follow from now on, or a tag or a commit to go to. "
            + "By default, the latest commit of the branch already followed")
    public abstract Property<String> getTo();

    @TaskAction
    public void update() {
        fork().update(Optional.ofNullable(getTo().getOrNull()));
    }
}
