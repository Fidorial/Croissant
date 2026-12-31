package fr.fidorial.forkpatcher;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskContainer;

/// Adds the tasks that keep a fork of Fidorial as patches.
public abstract class ForkPatcherPlugin implements Plugin<Project> {

    @Override
    public void apply(final Project project) {
        final TaskContainer tasks = project.getTasks();
        tasks.withType(ForkTask.class).configureEach(task -> {
            task.setGroup("fork");
            task.getForkDirectory().set(project.getLayout().getProjectDirectory());
        });
        tasks.register("applyPatches", ApplyPatchesTask.class,
                task -> task.setDescription("Creates fidorial/: the sources of Fidorial, with the patches of the fork applied."));
        tasks.register("rebuildPatches", RebuildPatchesTask.class,
                task -> task.setDescription("Saves the changes made in fidorial/ as patches."));
        tasks.register("updateFidorial", UpdateFidorialTask.class,
                task -> task.setDescription("Moves the fork to the latest version of Fidorial, or to another one."));
        tasks.register("continueUpdate", ContinueUpdateTask.class,
                task -> task.setDescription("Goes on with an update once its conflicts are solved."));
        tasks.register("abortUpdate", AbortUpdateTask.class,
                task -> task.setDescription("Gives up an update that stopped on conflicts."));
    }
}
