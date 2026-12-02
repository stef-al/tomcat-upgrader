package io.github.tomcatupgrader.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * What a run replaces in place. The previous state is kept aside until the run is complete ({@link #commit}) and put
 * back if the run fails ({@link #rollback}), so that a failed run leaves everything as it was.
 */
public final class Replacements {

    /** A step of a commit or a rollback. */
    @FunctionalInterface
    public interface Step {
        void run() throws IOException;
    }

    private final Deque<Step> undo = new ArrayDeque<>();
    private final List<Step> done = new ArrayList<>();
    private final List<Step> finish = new ArrayList<>();

    /**
     * Moves {@code entry} (a file or a directory) to {@code backup} before the run writes a new one in its place. The
     * new one is removed and the previous one put back on rollback; the previous one is removed on commit.
     */
    public void setAside(Path entry, Path backup) throws IOException {
        Files.createDirectories(backup.getParent());
        Files.move(entry, backup, StandardCopyOption.ATOMIC_MOVE);
        undo.push(() -> {
            FileUtil.deleteTree(entry);
            Files.move(backup, entry, StandardCopyOption.ATOMIC_MOVE);
        });
        done.add(() -> FileUtil.deleteTree(backup));
    }

    /** {@code entry} did not exist before the run: it is removed on rollback. */
    public void created(Path entry) {
        undo.push(() -> FileUtil.deleteTree(entry));
    }

    /** {@code file} is about to be written: its previous content, or its absence, comes back on rollback. */
    public void writing(Path file) throws IOException {
        byte[] before = Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        undo.push(() -> {
            if (before == null) {
                Files.deleteIfExists(file);
            } else {
                Files.write(file, before);
            }
        });
    }

    /** A step to take on rollback, before the steps registered earlier. */
    public void onRollback(Step step) {
        undo.push(step);
    }

    /** A step to take on commit, after the steps registered earlier. */
    public void onCommit(Step step) {
        done.add(step);
    }

    /** A step to take after the commit or the rollback, such as releasing a lock. */
    public void onFinish(Step step) {
        finish.add(step);
    }

    private void finish() {
        for (Step step : finish) {
            try {
                step.run();
            } catch (IOException | RuntimeException e) {
                Log.warn("Could not finish the run: %s", e.getMessage());
            }
        }
        finish.clear();
    }

    /** The run is complete: removes what it replaced. A step that fails is reported, the others still run. */
    public void commit() {
        for (Step step : done) {
            try {
                step.run();
            } catch (IOException | RuntimeException e) {
                Log.warn("Could not remove what the run replaced: %s", e.getMessage());
            }
        }
        done.clear();
        undo.clear();
        finish();
    }

    /** The run failed: undoes its replacements, the latest first. A step that fails is reported, the others still run. */
    public void rollback() {
        while (!undo.isEmpty()) {
            try {
                undo.pop().run();
            } catch (IOException | RuntimeException e) {
                Log.error("Could not put back what the run replaced: %s", e.getMessage());
            }
        }
        done.clear();
        finish();
    }
}
