package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import jp.hanaawase.persistence.GameModels.Membership;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** S12. The controller supplies the database within ReadinessGuard.withUpdateDatabase. */
@Service
public class SubstitutionService {
    private final RoundDraftService rounds;

    public SubstitutionService(RoundDraftService rounds) { this.rounds = rounds; }

    public record Candidate(long playerId, String name, String currentName, boolean member) { }
    public record Board(DraftView draft, UpdateView operation, int seatNo, List<Membership> assigned,
            List<Candidate> candidates, boolean needsApproval, OperationTokens.Issued token) {
        public Membership current() { return assigned.get(seatNo - 1); }
        public String seat() { return "ABC".substring(seatNo - 1, seatNo); }
    }
    public record Choice(int seatNo, long playerId, boolean approved) {
        public Choice {
            if (seatNo < 1 || seatNo > 3 || playerId <= 0) throw new IllegalArgumentException("Invalid choice");
        }
    }

    private static void requireConfirmedNew(DraftView draft) {
        if (draft == null) throw new UpdateRejectedException(STALE);
        if (draft.mode() != Mode.NEW) throw new UpdateRejectedException(EDIT_BLOCKED);
        if (!draft.data().input().participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
    }

    public Board board(Caller caller, ValidatedDatabase db, UUID id, int seatNo) {
        if (seatNo < 1 || seatNo > 3) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var view = rounds.view(caller);
        var draft = CardInputService.activeDraft(view, id);
        requireConfirmedNew(draft);
        var seed = draft.data();
        var op = view.operation();
        record Options(List<Membership> assigned, List<Candidate> candidates) { }
        Options options;
        try {
            options = new SqliteDatabase(db).transaction(false, c -> {
                var game = GameService.requireNewRoundTarget(c, seed.gameId(), seed.roundNo(),
                        seed.totalRounds(), seed.baseSnapshot().fingerprint());
                var assigned = CardInputService.assigned(game.participants(), seed.input().playersBySeat());
                if (assigned.size() != 3) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                var members = game.participants().stream().collect(Collectors.toMap(Membership::playerId, p -> p));
                var candidates = new ArrayList<Candidate>();
                for (var player : GameService.players(c, true)) {
                    var member = members.get(player.playerId());
                    if (member != null && member.seatNo() != seatNo) continue;
                    candidates.add(new Candidate(player.playerId(), member == null ? player.name() : member.nameAtGame(),
                            player.name(), member != null));
                }
                return new Options(assigned, List.copyOf(candidates));
            });
        } catch (ConcurrentModificationException stale) {
            throw new UpdateRejectedException(STALE);
        } catch (SQLException | IOException | IllegalStateException | IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "試合と交代候補を取得できません。");
        }
        var form = new FormStore.Form(id, FormStore.Kind.DRAFT, seed.target(),
                new UpdateCoordinator.Version(op.bootId(), op.generation(), draft.revision()));
        return new Board(draft, op, seatNo, options.assigned(), options.candidates(),
                needsApproval(seed.input(), seatNo), rounds.issue(caller, form, Action.SUBSTITUTE));
    }

    // D04 protects applied and pending cards, including validated zero-card hands.
    static boolean needsApproval(Input input, int seat) {
        return switch (seat) {
            case 1 -> input.stage() != Stage.NEW || !input.aCardIds().isEmpty() || input.pendingACardIds() != null;
            case 2 -> CardSelection.hasDependentInput(input);
            case 3 -> input.stage() == Stage.C_CONFIRMED;
            default -> throw new IllegalArgumentException("Invalid seat");
        };
    }

    static Input replace(Input old, Choice choice) {
        int seat = choice.seatNo();
        if (old.playersBySeat().get(seat - 1) == choice.playerId()) return old;
        if (needsApproval(old, seat) && !choice.approved()) throw new UpdateRejectedException(APPROVAL_REQUIRED);
        var players = new ArrayList<>(old.playersBySeat());
        players.set(seat - 1, choice.playerId());
        // A's next validation still checks overlaps with the retained B selection.
        var stage = switch (seat) {
            case 1 -> Stage.NEW;
            case 2 -> old.stage() == Stage.NEW ? Stage.NEW : Stage.A_VALID;
            default -> old.stage() == Stage.C_CONFIRMED ? Stage.B_VALID : old.stage();
        };
        return new Input(players, seat == 1 ? List.of() : old.aCardIds(), seat == 2 ? List.of() : old.bCardIds(),
                seat == 1 ? null : old.pendingACardIds(), seat == 2 ? null : old.pendingBCardIds(),
                stage, null, true, seat == 1 ? null : old.pendingAError());
    }

    public OperationStore.Status change(Caller caller, ValidatedDatabase db, FormStore.Form form,
            String token, UUID inquiry, Choice choice) {
        byte[] content = (inquiry + ":" + choice.seatNo() + ":" + choice.playerId() + ":" + choice.approved())
                .getBytes(StandardCharsets.US_ASCII);
        var admitted = new DraftView[1];
        var replacement = new Input[1];
        var rejection = new ResponseStatusException[1];
        var plan = new DatabaseUpdate<BaseSnapshot>(() -> {
            rounds.checkInquiry(inquiry, token);
            var draft = rounds.drafts().newView();
            requireConfirmedNew(draft);
            if (form.kind() != FormStore.Kind.DRAFT || !draft.id().equals(form.id())
                    || !draft.data().target().equals(form.target()) || draft.revision() != form.version().revision())
                throw new UpdateRejectedException(STALE);
            admitted[0] = draft;
            replacement[0] = replace(draft.data().input(), choice);
        }, () -> true, new JdbcUpdateTransaction(rounds.coordinator(), db), c -> {
            var seed = admitted[0].data();
            try {
                return new BaseSnapshot(GameService.registerSubstitute(c, seed.gameId(), seed.roundNo(),
                        seed.totalRounds(), seed.baseSnapshot().fingerprint(), seed.input().playersBySeat(),
                        choice.seatNo(), choice.playerId()));
            } catch (ConcurrentModificationException conflict) {
                rejection[0] = new UpdateRejectedException(STALE);
                throw conflict;
            } catch (IllegalArgumentException invalid) {
                rejection[0] = new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "E05 登録番号 " + choice.playerId() + " は " + "ABC".charAt(choice.seatNo() - 1)
                        + "枠に選べません。人物の有効状態と所属を確認してください。");
                throw invalid;
            }
        }, snapshot -> {
            var seed = admitted[0].data();
            // A no-op identifies just the unchanged round. A change identifies its seat and member.
            String result = seed.target().id();
            if (!replacement[0].equals(seed.input())) result += ":" + choice.seatNo() + ":" + choice.playerId();
            return new OperationStore.Result(result, new ReturnContext(Screen.S02, form.id(), seed.gameId(), seed.roundNo(), 0));
        }, (update, snapshot) -> {
            if (!replacement[0].equals(admitted[0].data().input())) {
                rounds.drafts().applyNextBase(update, new DraftRef(form.id(), admitted[0].revision()), snapshot);
                rounds.drafts().retainInput(update, form.id(), replacement[0]);
            }
        });
        var status = rounds.updateDatabase(caller, form, Action.SUBSTITUTE, token, content, plan);
        if (status.state() == OperationStore.State.ROLLED_BACK && rejection[0] != null) throw rejection[0];
        return status;
    }

    public static String message(OperationStore.Status status) {
        return status.result().id().equals(status.target().id()) ? "変更なし。現在の担当者と入力を保持しました。"
                : "交代予定。出場は次の回戦の確定時に記録されます。";
    }
}
