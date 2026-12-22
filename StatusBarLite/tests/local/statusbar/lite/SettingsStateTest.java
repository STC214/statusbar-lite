package local.statusbar.lite;

import java.util.Set;

public final class SettingsStateTest {
    private static int cases;

    private static void check(boolean passed, String name) {
        if (!passed) throw new AssertionError(name);
        System.out.println("PASS " + name);
        cases++;
    }

    public static void main(String[] args) {
        var defaults = new Policy.Config(false, 38, false, Set.of());
        var draft = new Policy.Config(true, 40, true, Set.of("vpn"));
        var fallback = new Policy.Config(false, 42, true, Set.of("bluetooth"));
        var state = new SettingsState<String>();
        check(state.begin(draft, false) == null, "offline save is not started");
        check(state.connect("first", defaults), "initial service connects");
        var write = state.begin(draft, false);
        check(state.busy() && state.begin(draft, false) == null, "repeated save is coalesced while busy");
        check(state.complete(write, false) && state.confirmed().equals(defaults) && state.confirmedWrite() == 0,
            "failed write does not publish optimistic preferences");
        write = state.begin(draft, false);
        check(!state.connect("second", fallback) && state.busy(), "additional service does not steal pending write");
        check(state.disconnect("first") && state.connected() && state.confirmed().equals(fallback) && !state.busy(),
            "active death falls back to live service and cancels pending write");
        check(!state.complete(write, true) && state.confirmed().equals(fallback), "stale completion cannot overwrite fallback");
        check(!state.disconnect("first") && state.connected(), "stale death does not disconnect current service");
        String savedSession = state.session();
        long savedRevision = state.confirmedWrite();
        var failedReset = state.begin(defaults, true);
        check(state.complete(failedReset, false) && state.canRestoreDraft(savedSession, savedRevision),
            "recreated screen preserves unsaved draft after a failed reset");
        var reset = state.begin(defaults, true);
        check(state.canRestoreDraft(savedSession, savedRevision),
            "recreated screen keeps draft while reset is awaiting acknowledgment");
        check(state.complete(reset, true) && state.confirmed().equals(defaults) && state.confirmedWrite() == 1,
            "acknowledged reset loads defaults");
        check(!state.canRestoreDraft(savedSession, savedRevision),
            "recreated screen rejects draft captured before acknowledged reset");
        check(state.canRestoreDraft(savedSession, state.confirmedWrite()),
            "draft edited after acknowledgment survives a later recreation");
        check(new SettingsState<String>().canRestoreDraft(savedSession, savedRevision),
            "process death retains unsaved draft when prior acknowledgment is not known");
        check(!state.complete(reset, true) && state.confirmedWrite() == 1, "duplicate completion ignored");
        check(state.disconnect("second") && !state.connected() && state.confirmed().equals(defaults),
            "last service death retains last confirmed settings");
        System.out.println("Verified " + cases + " settings lifecycle scenarios.");
    }
}
