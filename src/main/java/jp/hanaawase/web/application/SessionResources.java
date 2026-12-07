package jp.hanaawase.web.application;

/**
 * Work C supplies NEW/EDIT/form/token checks and in-memory cleanup here.
 * Invoked only under the coordinator lock; must not update the database.
 * No session resources exist yet, so the default implementation has nothing to clear.
 */
public interface SessionResources {
    enum EndReason { EXPLICIT, EXPIRED }

    SessionResources NONE = new SessionResources() {
        @Override public void checkEndAllowed() { }
        @Override public void clear(EndReason reason) { }
    };

    /** Reject before mutation if EDIT or missing D04 approval prevents explicit end. */
    void checkEndAllowed();

    /** Expiry bypasses explicit-end confirmation, but never runs during execution/recovery. */
    void clear(EndReason reason);
}
