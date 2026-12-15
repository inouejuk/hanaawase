package jp.hanaawase.web.application;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.Membership;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.rules.DealerRotation;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

@Service
public class CardInputService {
    private static final Set<String> NEW_NAVIGATION = Set.of("setup", "history", "games", "substitute", "edit-rounds");
    private final ReadinessGuard guard;
    private final RoundDraftService service;
    private final ResourceLoader resources;
    private final ConcurrentHashMap<String, Boolean> images = new ConcurrentHashMap<>();

    public CardInputService(ReadinessGuard guard, RoundDraftService service, ResourceLoader resources) {
        this.guard = guard;
        this.service = service;
        this.resources = resources;
    }

    public record Month(int number, List<Card> cards, int count, int available) {
        public boolean odd() { return count % 2 != 0; }
    }
    public record Hand(String seat, Membership player, List<Month> months, int total) { }
    public record Impact(List<Card> addedA, List<Card> removedA, List<Card> removedB, List<Card> keptB,
            int cTotal, OperationTokens.Issued token) {
        public String approval() { return token.value(); }
    }
    public record Board(DraftView draft, UpdateView operation, String page, String dealer,
            List<Membership> seats, String gameStatus, int savedRounds, List<Month> months,
            List<Integer> selected, List<Integer> unavailable, boolean needsApproval,
            List<Hand> hands, Impact impact, OperationTokens.Issued confirmation, String notice) {
        public String confirmToken() { return confirmation.value(); }
        public String pendingError() { return draft.data().input().pendingAError(); }
    }
    private record Table(CardMaster master, List<Membership> seats, Game game) { }
    public record Result(String destination, String error, Version dialogVersion) { }

    public record Participants(DraftView draft, UpdateView operation, String dealer,
            List<Membership> members, Set<Long> inactive) {
        public List<Membership> options(int seat) {
            return members.stream().filter(p -> p.seatNo() == seat).toList();
        }

        // A draft creator supplies the preceding round's candidates. With no earlier
        // round, a seat with multiple members always requires an explicit choice.
        public Long candidate(int seat) {
            var choices = options(seat);
            if (draft.data().roundNo() == 1)
                return choices.size() == 1 ? choices.getFirst().playerId() : null;
            return draft.data().input().playersBySeat().get(seat - 1);
        }
    }

    private static String dealer(Game game, int roundNo) {
        var next = game.nextDealer();
        // An EDIT targets its own saved round, independent of the next missing number.
        int seat = next != null && next.roundNo() == roundNo ? next.seatNo() : DealerRotation.seatNo(roundNo);
        return List.of("A", "B", "C").get(seat - 1);
    }

    private static void requireWaiting(Mode mode, Input input) {
        if (mode != Mode.NEW || input.participantsConfirmed() || input.stage() != Stage.NEW
                || !input.aCardIds().isEmpty() || !input.bCardIds().isEmpty()
                || input.pendingACardIds() != null || input.pendingBCardIds() != null)
            throw new UpdateRejectedException(STALE);
    }

    private static Game candidates(ValidatedDatabase db, DraftSeed seed, Set<Long> inactive) {
        try {
            return new SqliteDatabase(db).transaction(false, c -> {
                var game = GameService.game(c, seed.gameId());
                if (game.totalRounds() != seed.totalRounds() || game.nextRoundNo() == null
                        || game.nextRoundNo() != seed.roundNo()) throw new UpdateRejectedException(STALE);
                try (var query = c.prepareStatement("""
                        SELECT p.player_id, p.is_active FROM game_players gp
                        JOIN players p USING(player_id) WHERE gp.game_id=?
                        """)) {
                    query.setLong(1, game.gameId());
                    int count = 0;
                    try (var rows = query.executeQuery()) {
                        while (rows.next()) {
                            if (!rows.getBoolean(2)) inactive.add(rows.getLong(1));
                            count++;
                        }
                    }
                    if (count != game.participants().size()) throw new UpdateRejectedException(STALE);
                }
                return game;
            });
        } catch (SQLException | IOException | IllegalArgumentException | IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "試合と担当者を取得できません。");
        }
    }

    public Participants participants(Caller caller, UUID id) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var view = service.view(caller);
            var draft = activeDraft(view, id);
            requireWaiting(draft.mode(), draft.data().input());
            Set<Long> inactive = new HashSet<>();
            var game = candidates(db, draft.data(), inactive);
            return new Participants(draft, view.operation(), dealer(game, draft.data().roundNo()),
                    game.participants(), Set.copyOf(inactive));
        });
    }

    static List<Membership> assigned(List<Membership> members, List<Long> ids) {
        if (ids.size() != 3 || ids.stream().anyMatch(id -> id <= 0) || ids.stream().distinct().count() != 3)
            return List.of();
        return members.stream().filter(p -> ids.get(p.seatNo() - 1) == p.playerId()).toList();
    }

    public boolean confirmParticipants(Caller caller, FormStore.Form form, List<Long> ids) throws Exception {
        if (form.kind() != FormStore.Kind.DRAFT) throw new UpdateRejectedException(STALE);
        var selected = List.copyOf(ids);
        return guard.withUpdateDatabase(db -> {
            var drafts = service.drafts();
            var valid = new boolean[1];
            return service.submit(caller, form, Action.UPDATE_INPUT, null, new byte[0], () -> {
                var entry = drafts.find(form.id());
                requireWaiting(entry.mode, entry.data.input());
                var game = candidates(db, entry.data, new HashSet<>());
                valid[0] = assigned(game.participants(), selected).size() == 3;
            }, command -> {
                if (!valid[0]) return new Completion<>(CompletionKind.INPUT_INVALID, false);
                drafts.retainInput(command.update(), form.id(),
                        new Input(selected, List.of(), List.of(), null, Stage.NEW, null, true));
                return new Completion<>(CompletionKind.SUCCESS, true);
            }).value();
        });
    }

    public ReturnContext cancelEdit(Caller caller, FormStore.Form form) throws Exception {
        if (form.kind() != FormStore.Kind.DRAFT) throw new UpdateRejectedException(STALE);
        var drafts = service.drafts();
        return guard.withUpdateDatabase(db -> {
            // A late cancellation from another tab can only redisplay this exact edit's success.
            var latest = service.latest(caller);
            var last = latest.status();
            if (!latest.view().operation().inProgress() && last != null && last.action() == Action.SAVE_EDIT
                    && last.state() == OperationStore.State.COMMITTED && form.equals(last.form()))
                return last.result().destination();
            return service.submit(caller, form, Action.CANCEL_EDIT, null, new byte[0], () -> {
                    var entry = drafts.find(form.id());
                    var back = entry.data.returnContext();
                    if (back.screen() == Screen.S02) {
                        if (entry.origin == null || !entry.origin.draft().id().equals(back.originDraftId()))
                            throw new UpdateRejectedException(STALE);
                        drafts.validateNewReference(entry.origin.draft());
                    } else if (back.screen() != Screen.S10 || back.gameId() == null)
                        throw new UpdateRejectedException(STALE);
                }, command -> {
                    var back = drafts.find(form.id()).data.returnContext();
                    drafts.cancelEdit(command.update(), form.id());
                    return new Completion<>(CompletionKind.SUCCESS, back);
                }).value();
        });
    }

    // The distribution is immutable. Decode each master path once, before enabling input.
    private boolean readable(String path) {
        try (var bytes = resources.getResource("classpath:/static/img/" + path).getInputStream();
             var stream = new MemoryCacheImageInputStream(bytes)) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                reader.setInput(stream);
                return reader.getFormatName().equalsIgnoreCase("png") && reader.read(0) != null;
            } finally { reader.dispose(); }
        } catch (IOException | RuntimeException badImage) {
            return false;
        }
    }

    private Table load(ValidatedDatabase db, DraftSeed seed) {
        if (!seed.input().participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
        Table table;
        try {
            table = new SqliteDatabase(db).transaction(false, connection -> {
                var game = GameService.game(connection, seed.gameId());
                var ids = seed.input().playersBySeat();
                var seats = assigned(game.participants(), ids);
                if (game.totalRounds() != seed.totalRounds() || seats.size() != 3)
                    throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                return new Table(SqliteDatabase.loadMaster(connection), seats, game);
            });
        } catch (SQLException | IOException | IllegalArgumentException | IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "試合と札を取得できません。再取得してください。");
        }
        requireImages(table.master());
        return table;
    }

    void requireImages(CardMaster master) {
        for (Card card : master.cards()) {
            if (!images.computeIfAbsent(card.imagePath(), this::readable)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "E06 " + card.month() + "月 " + card.name() + "（札ID " + card.id()
                        + "）の画像が欠落または破損しています。配布版を再取得して起動し直してください。");
            }
        }
    }

    static DraftView activeDraft(RoundDraftService.View view, UUID id) {
        var op = view.operation();
        if (op.recoveryRequired()) throw new UpdateRejectedException(RECOVERY_REQUIRED);
        if (op.inProgress()) throw new UpdateRejectedException(BUSY);
        if (op.ownership() == UpdateView.Ownership.EXPIRED) throw new UpdateRejectedException(EXPIRED);
        var edit = view.inputs().edit();
        if (edit != null && view.inputs().fresh() != null && view.inputs().fresh().id().equals(id))
            throw new UpdateRejectedException(EDIT_BLOCKED);
        var draft = edit == null ? view.inputs().fresh() : edit;
        if (draft == null || !draft.id().equals(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return draft;
    }

    public Board board(Caller caller, UUID id, String page) throws Exception {
        return board(caller, id, page, null, null);
    }

    public Board board(Caller caller, UUID id, String page, Long revision, Long generation) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var latest = service.latest(caller);
            var view = latest.view();
            var op = view.operation();
            var draft = activeDraft(view, id);
            Input input = draft.data().input();
            if (!input.participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
            if (!CardSelection.canOpen(input, page, draft.revision())) throw new UpdateRejectedException(STALE);
            if (generation != null && (!page.equals("a") || generation != op.generation()
                    || revision == null || revision != draft.revision())) throw new UpdateRejectedException(STALE);
            var table = load(db, draft.data());
            var form = new FormStore.Form(id, FormStore.Kind.DRAFT, draft.data().target(),
                    new Version(op.bootId(), op.generation(), draft.revision()));
            var master = table.master();
            boolean a = page.equals("a");
            boolean c = page.equals("c");
            boolean review = page.equals("confirm");
            List<Integer> selected;
            try {
                selected = review ? CardSelection.confirmedRound(master, draft).capturedCards().get(2).cardIds()
                        : c ? CardSelection.complement(master, input) : CardSelection.displayed(input, a);
            } catch (IllegalArgumentException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取り札の割当を確認してください。");
            }
            if (a && input.pendingAError() != null) {
                // Render only checkable cards. The rejected sequence remains intact in the draft and error.
                var rejected = selected;
                selected = master.cards().stream().map(Card::id).filter(rejected::contains).toList();
            }
            List<Integer> unavailable = page.equals("b") ? input.aCardIds() : List.of();
            var months = months(master, selected, unavailable, c || review);
            var hands = new ArrayList<Hand>();
            if (review) {
                hands.add(new Hand("A", table.seats().get(0), months(master, input.aCardIds(), List.of(), true),
                        input.aCardIds().size()));
                hands.add(new Hand("B", table.seats().get(1), months(master, input.bCardIds(), List.of(), true),
                        input.bCardIds().size()));
            }
            if (c || review) hands.add(new Hand("C", table.seats().get(2), months, selected.size()));
            Impact impact = null;
            if (generation != null) {
                var effect = CardSelection.correction(master, input);
                impact = new Impact(cards(master, effect.addedA()), cards(master, effect.removedA()),
                        cards(master, effect.removedB()), cards(master, effect.updated().bCardIds()),
                        effect.remaining().size(), service.issue(caller, form, Action.UPDATE_INPUT));
            }
            var confirmation = c ? service.issue(caller, form, Action.UPDATE_INPUT) : null;
            String dealer = dealer(table.game(), draft.data().roundNo());
            var last = a && draft.mode() == Mode.NEW ? latest.status() : null;
            String notice = last != null && last.action() == Action.SUBSTITUTE && !last.recoveryRequired()
                    && last.state() == OperationStore.State.COMMITTED && id.equals(last.result().destination().originDraftId())
                    ? SubstitutionService.message(last) : null;
            if (last != null && last.action() == Action.SAVE_EDIT && last.state() == OperationStore.State.COMMITTED
                    && last.result().destination().screen() == Screen.S02
                    && id.equals(last.result().destination().originDraftId()))
                notice = "第" + last.result().destination().roundNo() + "回戦を更新しました。入力中の札と担当者を保持しています。";
            return new Board(draft, op, page, dealer, table.seats(), table.game().status(), table.game().confirmedRoundCount(),
                    months, selected, unavailable, a && input.pendingACardIds() != null
                    && input.pendingAError() == null && CardSelection.hasDependentInput(input),
                    List.copyOf(hands), impact, confirmation, notice);
        });
    }

    private static List<Card> cards(CardMaster master, List<Integer> ids) {
        return master.cards().stream().filter(card -> ids.contains(card.id())).toList();
    }

    static List<Month> months(CardMaster master, List<Integer> selected,
            List<Integer> unavailable, boolean handOnly) {
        var counts = CardSelection.counts(master, selected);
        var locked = CardSelection.counts(master, unavailable);
        var cards = master.cards();
        var months = new ArrayList<Month>();
        for (int month = 1; month <= 12; month++) {
            var row = cards.subList(4 * (month - 1), 4 * month);
            if (handOnly) row = row.stream().filter(card -> selected.contains(card.id())).toList();
            months.add(new Month(month, row, counts[month], 4 - locked[month]));
        }
        return List.copyOf(months);
    }

    public Result select(Caller caller, FormStore.Form form, String from, String to, List<String> ids) throws Exception {
        boolean allowed = switch (from) {
            case "a" -> to.equals("b") || NEW_NAVIGATION.contains(to);
            case "b" -> to.equals("a") || to.equals("c") || to.equals("setup");
            default -> false;
        };
        if (!allowed) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return update(caller, form, from, to, ids, null);
    }

    public Result approve(Caller caller, FormStore.Form form, String approval) throws Exception {
        if (approval == null) throw new UpdateRejectedException(INVALID_TOKEN);
        return update(caller, form, "a", "b", List.of(), approval);
    }

    public Result confirmC(Caller caller, FormStore.Form form, String token) throws Exception {
        if (token == null) throw new UpdateRejectedException(INVALID_TOKEN);
        return update(caller, form, "c", "confirm", List.of(), token);
    }

    private Result update(Caller caller, FormStore.Form form, String from, String to,
            List<String> ids, String token) throws Exception {
        if (form.kind() != FormStore.Kind.DRAFT) throw new UpdateRejectedException(STALE);
        return guard.withUpdateDatabase(db -> {
            // Complete read-only checks and close the connection before any draft mutation.
            var changes = new CardSelection.Change[1];
            return service.submit(caller, form, Action.UPDATE_INPUT, token, new byte[0], () -> {
                var entry = service.drafts().find(form.id());
                var input = entry.data.input();
                if (entry.mode == Mode.EDIT && NEW_NAVIGATION.contains(to)) throw new UpdateRejectedException(EDIT_BLOCKED);
                if (!input.participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                if (!CardSelection.canOpen(input, from)) throw new UpdateRejectedException(STALE);
                var table = load(db, entry.data);
                if ((to.equals("history") || to.equals("edit-rounds")) && table.game().confirmedRoundCount() == 0)
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "保存済み回戦がありません。");
                var master = table.master();
                if (from.equals("c")) {
                    CardSelection.complement(master, input);
                    changes[0] = new CardSelection.Change(input, to, null);
                } else if (token != null) {
                    // A pending edit and a confirmable C are mutually exclusive at any given version.
                    // Recompute from that immutable draft only. No client-supplied effect or IDs.
                    var effect = CardSelection.correction(master, input);
                    changes[0] = new CardSelection.Change(effect.updated(), to, null);
                } else {
                    changes[0] = CardSelection.select(master, input, from.equals("a"), to, ids);
                    if (changes[0].needsDialog()) CardSelection.correction(master, changes[0].input());
                }
            }, command -> {
                var change = changes[0];
                var drafts = service.drafts();
                Version version = command.update().version(drafts.find(form.id()).revision);
                var retained = change.retained();
                if (from.equals("c")) {
                    retained = new Input(retained.playersBySeat(), retained.aCardIds(), retained.bCardIds(),
                            null, Stage.C_CONFIRMED, version.revision(), true);
                }
                drafts.retainInput(command.update(), form.id(), retained);
                Version dialog = change.needsDialog() ? version : null;
                boolean success = dialog != null || to.equals(change.destination());
                return new Completion<>(success ? CompletionKind.SUCCESS : CompletionKind.INPUT_INVALID,
                        new Result(change.destination(), change.error(), dialog));
            }).value();
        });
    }
}
