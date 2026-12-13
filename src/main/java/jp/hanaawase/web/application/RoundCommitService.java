package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.UUID;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** NEW only. The caller supplies the database within ReadinessGuard.withUpdateDatabase. */
@Service
public class RoundCommitService {
    private final RoundDraftService service;

    public RoundCommitService(RoundDraftService service) {
        this.service = service;
    }

    private static DraftView confirmed(DraftView draft, FormStore.Form form) {
        if (form.kind() != FormStore.Kind.DRAFT || draft == null || draft.mode() != Mode.NEW
                || !draft.id().equals(form.id()) || !draft.data().target().equals(form.target())
                || draft.revision() != form.version().revision())
            throw new UpdateRejectedException(STALE);
        var input = draft.data().input();
        if (!input.participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
        if (!CardSelection.canOpen(input, "confirm", draft.revision())) throw new UpdateRejectedException(STALE);
        return draft;
    }

    /** Read without renewing the lease. issue rechecks ownership, action and the entire version under lock. */
    public OperationTokens.Issued issue(Caller caller, ValidatedDatabase db, FormStore.Form form) {
        var view = service.view(caller);
        var op = view.operation();
        if (op.recoveryRequired()) throw new UpdateRejectedException(RECOVERY_REQUIRED);
        if (op.inProgress()) throw new UpdateRejectedException(BUSY);
        if (op.ownership() == UpdateView.Ownership.EXPIRED) throw new UpdateRejectedException(EXPIRED);
        if (view.inputs().edit() != null) throw new UpdateRejectedException(EDIT_BLOCKED);
        var seed = confirmed(view.inputs().fresh(), form).data();
        try {
            new SqliteDatabase(db).transaction(false, c -> GameService.requireNewRoundTarget(c,
                    seed.gameId(), seed.roundNo(), seed.totalRounds(), seed.baseSnapshot().fingerprint()));
        } catch (ConcurrentModificationException conflict) {
            throw new UpdateRejectedException(STALE);
        } catch (IOException | SQLException | IllegalStateException | IllegalArgumentException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "保存対象の試合を確認できません。");
        }
        return service.issue(caller, form, Action.SAVE_NEW);
    }

    public OperationStore.Status commit(Caller caller, ValidatedDatabase db, FormStore.Form form,
            String token, UUID inquiryId) {
        // The form (including original version and target) and action are compared by OperationStore.
        // The only additional request field is the inquiry ID. No cards or scores come from the client.
        byte[] content = inquiryId.toString().getBytes(StandardCharsets.US_ASCII);
        var admitted = new DraftView[1];
        var rejection = new ResponseStatusException[1];
        var plan = new DatabaseUpdate<Summary>(() -> {
            service.checkInquiry(inquiryId, token);
            admitted[0] = confirmed(service.drafts().newView(), form);
        }, () -> true, new JdbcUpdateTransaction(service.coordinator(), db), connection -> {
            try {
                return NewRoundSave.save(connection, admitted[0]);
            } catch (UpdateRejectedException conflict) {
                rejection[0] = conflict;
                throw conflict;
            } catch (IllegalArgumentException invalid) {
                rejection[0] = new ResponseStatusException(HttpStatus.BAD_REQUEST, "担当者と取り札を確認してください。");
                throw invalid;
            }
        }, summary -> {
            var seed = admitted[0].data();
            return new OperationStore.Result(seed.target().id(),
                    new ReturnContext(Screen.S06, null, seed.gameId(), seed.roundNo(), 0));
        }, (update, summary) -> service.drafts().releaseSaved(update, admitted[0].id()));
        var status = service.updateDatabase(caller, form, Action.SAVE_NEW, token, content, plan);
        // A business rejection must never mask uncertainty about rollback or connection cleanup.
        if (status.state() == OperationStore.State.ROLLED_BACK && rejection[0] != null) throw rejection[0];
        return status;
    }
}
