package jp.hanaawase.web.application;

/**
 * Input-resource checks, in-memory cleanup, and immutable publication callbacks.
 * Invoked only under the coordinator lock; must not update the database.
 * Standalone coordinators without input resources can use NONE.
 */
public interface SessionResources {
    enum EndReason { EXPLICIT, EXPIRED }
    interface ReadSnapshot { }
    ReadSnapshot EMPTY_SNAPSHOT = new ReadSnapshot() { };

    SessionResources NONE = new SessionResources() {
        @Override public void checkEndAllowed() { }
        @Override public void clear(EndReason reason) { }
    };

    /** Reject before mutation if EDIT or missing D04 approval prevents explicit end. */
    void checkEndAllowed();

    /** Expiry bypasses explicit-end confirmation, but never runs during execution/recovery. */
    void clear(EndReason reason);

    /** Required accepted records must be intact before any further mutation. */
    default void checkIntegrity() { }

    /** Publish all input resources together after a completed update; never publish working data. */
    default void publish() { }

    /** Immutable resource view captured together with coordinator metadata. Never mutates state. */
    default ReadSnapshot snapshot() { return EMPTY_SNAPSHOT; }
}
