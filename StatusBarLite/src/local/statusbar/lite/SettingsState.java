// SPDX-License-Identifier: AGPL-3.0-or-later
package local.statusbar.lite;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Main-thread model: committed state is updated only after the active backend acknowledges it. */
final class SettingsState<T> {
    record Write<T>(T backend, Policy.Config config, boolean reset) {}

    private final Map<T, Policy.Config> candidates = new LinkedHashMap<>();
    private final String session = java.util.UUID.randomUUID().toString();
    private T active;
    private Write<T> pending;
    private long confirmedWrite;
    private Policy.Config confirmed = new Policy.Config(false, 38, false, Set.of());

    boolean connect(T backend, Policy.Config snapshot) {
        candidates.putIfAbsent(backend, snapshot);
        if (active != null) return false;
        active = backend;
        confirmed = candidates.get(active);
        return true;
    }

    boolean disconnect(T backend) {
        candidates.remove(backend);
        if (active == null || !active.equals(backend)) return false;
        pending = null;
        active = candidates.isEmpty() ? null : candidates.keySet().iterator().next();
        if (active != null) confirmed = candidates.get(active);
        return true;
    }

    Write<T> begin(Policy.Config config, boolean reset) {
        if (active == null || pending != null) return null;
        pending = new Write<>(active, config, reset);
        return pending;
    }

    boolean complete(Write<T> write, boolean committed) {
        if (write == null || pending != write) return false;
        pending = null;
        if (committed) {
            confirmed = write.config();
            candidates.put(active, confirmed);
            confirmedWrite++;
        }
        return true;
    }

    boolean connected() { return active != null; }
    boolean busy() { return pending != null; }
    Policy.Config confirmed() { return confirmed; }
    long confirmedWrite() { return confirmedWrite; }
    String session() { return session; }

    boolean canRestoreDraft(String savedSession, long savedConfirmedWrite) {
        return !session.equals(savedSession) || savedConfirmedWrite >= confirmedWrite;
    }
}
