package jp.hanaawase.web.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import jp.hanaawase.web.application.UpdateCoordinator.AcceptedUpdate;
import jp.hanaawase.web.application.UpdateCoordinator.Preparation;
import jp.hanaawase.web.application.UpdateCoordinator.Version;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.INVALID_TOKEN;

/** Unaccepted whitelist only. Accepted DB receipts belong to OperationStore. */
public final class OperationTokens {
    private record Key(UUID formId, Action action, Target target) { }
    private record Pending(Key key, FormStore.Entry form, Issued issued, UUID owner, String discardApproval) { }
    static final class Validated {
        private final Pending pending;
        private Validated(Pending pending) { this.pending = pending; }
    }

    /** Hidden POST field only. Never use value() as a URL, status identifier, or log argument. */
    public static final class Issued {
        private final String value;
        private final UUID inquiryId;
        private final FormStore.Form form;
        private final Action action;
        private Issued(String value, UUID inquiryId, FormStore.Form form, Action action) {
            this.value = value; this.inquiryId = inquiryId; this.form = form; this.action = action;
        }
        public String value() { return value; }
        public UUID inquiryId() { return inquiryId; }
        public FormStore.Form form() { return form; }
        public Action action() { return action; }
        @Override public String toString() { return "OperationToken[redacted]"; }
    }

    /** No input lists, draft body, baseSnapshot, or DB outcome. Not retained by this registry. */
    public record Receipt(Issued token, String requestFingerprint) {
        @Override public String toString() { return "AcceptedToken[redacted]"; }
    }

    /** Missing status is not evidence that a request was never executed. */
    public record UnacceptedStatus(UUID inquiryId, UUID formId) { }
    private final UpdateCoordinator control;
    private final SecureRandom random = new SecureRandom();
    private final Map<Key, Pending> pending = new HashMap<>();

    OperationTokens(UpdateCoordinator control) { this.control = control; }

    Issued issue(Preparation context, FormStore.Entry form, Action action) {
        return issue(context, form, action, null);
    }

    Issued issue(Preparation context, FormStore.Entry form, Action action, String discardApproval) {
        context.checkCoordinator(control);
        Version version = context.version(form.revision());
        Key key = new Key(form.id(), action, form.target());
        Pending existing = pending.get(key);
        if (existing != null && existing.issued().form().version().equals(version)) {
            if (!Objects.equals(discardApproval, existing.discardApproval())) throw new UpdateRejectedException(INVALID_TOKEN);
            return existing.issued();
        }
        // A refreshed D05 may replace a stale form after an external change with no local POST.
        if (action == Action.DELETE_ROUND)
            pending.keySet().removeIf(k -> k.action() == action && k.target().equals(form.target()));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        var view = new FormStore.Form(form.id(), form.kind(), form.target(), version);
        var issued = new Issued(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), UUID.randomUUID(), view, action);
        pending.put(key, new Pending(key, form, issued, context.leaseId(), discardApproval));
        return issued;
    }

    Issued pendingInquiry(UUID inquiryId) {
        return pendingById(inquiryId).issued();
    }

    String pendingApproval(UUID inquiryId, String token) {
        Pending found = pendingById(inquiryId);
        if (!found.issued().value().equals(token)) throw new UpdateRejectedException(INVALID_TOKEN);
        return found.discardApproval();
    }

    private Pending pendingById(UUID inquiryId) {
        control.checkLocked();
        return pending.values().stream().filter(p -> p.issued().inquiryId().equals(inquiryId))
                .findFirst().orElseThrow(() -> new UpdateRejectedException(INVALID_TOKEN));
    }

    Validated validate(FormStore.Entry form, Action action, Target target, Version expected, String value) {
        control.checkLocked();
        Pending found = pending.get(new Key(form.id(), action, target));
        if (value == null || found == null || !found.issued().value().equals(value)
                || !found.issued().form().version().equals(expected)
                || !control.isCurrent(form.revision(), expected)) throw new UpdateRejectedException(INVALID_TOKEN);
        return new Validated(found);
    }

    Receipt consume(AcceptedUpdate update, Validated validated, byte[] canonicalRequest) {
        return consumeFingerprint(update, validated, fingerprint(canonicalRequest));
    }

    Receipt consumeFingerprint(AcceptedUpdate update, Validated validated, String fingerprint) {
        Pending found = remove(update, validated);
        return new Receipt(found.issued(), fingerprint);
    }

    void invalidate(AcceptedUpdate update, Validated validated) { remove(update, validated); }

    private Pending remove(AcceptedUpdate update, Validated validated) {
        update.checkCoordinator(control);
        Pending found = validated.pending;
        update.checkTarget(found.form().revision());
        if (pending.get(found.key()) != found || !found.owner().equals(update.leaseId())
                || !found.issued().form().version().equals(update.previousOrCurrent(found.form().revision()))) {
            throw new UpdateRejectedException(INVALID_TOKEN);
        }
        pending.remove(found.key());
        return found;
    }

    void prune() {
        control.checkLocked();
        pending.values().removeIf(value -> !control.isCurrent(value.form().revision(), value.issued().form().version()));
    }

    List<UnacceptedStatus> statuses() {
        control.checkLocked();
        return pending.values().stream().map(value -> new UnacceptedStatus(value.issued().inquiryId(), value.key().formId())).toList();
    }

    void clearForSession() { control.checkLocked(); pending.clear(); }

    static String fingerprint(byte[] canonical) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
}
