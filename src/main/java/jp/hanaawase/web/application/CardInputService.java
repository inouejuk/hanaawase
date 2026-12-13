package jp.hanaawase.web.application;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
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
            List<Hand> hands, Impact impact, OperationTokens.Issued confirmation) {
        public String confirmToken() { return confirmation.value(); }
        public String pendingError() { return draft.data().input().pendingAError(); }
    }
    private record Table(CardMaster master, List<Membership> seats, String status, int savedRounds) { }
    public record Result(String destination, String error, Version dialogVersion) { }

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
                var seats = game.participants().stream()
                        .filter(p -> ids.get(p.seatNo() - 1) == p.playerId()).toList();
                if (game.totalRounds() != seed.totalRounds() || seats.size() != 3 || ids.stream().distinct().count() != 3)
                    throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                return new Table(SqliteDatabase.loadMaster(connection), seats,
                        game.status(), game.confirmedRoundCount());
            });
        } catch (SQLException | IOException | IllegalArgumentException | IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "試合と札を取得できません。再取得してください。");
        }
        for (Card card : table.master().cards()) {
            if (!images.computeIfAbsent(card.imagePath(), this::readable)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "E06 " + card.month() + "月 " + card.name() + "（札ID " + card.id()
                        + "）の画像が欠落または破損しています。配布版を再取得して起動し直してください。");
            }
        }
        return table;
    }

    public Board board(Caller caller, UUID id, String page) throws Exception {
        return board(caller, id, page, null, null);
    }

    public Board board(Caller caller, UUID id, String page, Long revision, Long generation) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var view = service.view(caller);
            var op = view.operation();
            if (op.recoveryRequired()) throw new UpdateRejectedException(RECOVERY_REQUIRED);
            if (op.inProgress()) throw new UpdateRejectedException(BUSY);
            if (op.ownership() == UpdateView.Ownership.EXPIRED) throw new UpdateRejectedException(EXPIRED);
            var edit = view.inputs().edit();
            var draft = edit == null ? view.inputs().fresh() : edit;
            if (draft == null || !draft.id().equals(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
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
            var selected = c || review ? CardSelection.complement(master, input) : CardSelection.displayed(input, a);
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
            String dealer = List.of("A", "B", "C").get(DealerRotation.seatNo(draft.data().roundNo()) - 1);
            return new Board(draft, op, page, dealer, table.seats(), table.status(), table.savedRounds(),
                    months, selected, unavailable, a && input.pendingACardIds() != null
                    && input.pendingAError() == null && CardSelection.hasDependentInput(input),
                    List.copyOf(hands), impact, confirmation);
        });
    }

    private static List<Card> cards(CardMaster master, List<Integer> ids) {
        return master.cards().stream().filter(card -> ids.contains(card.id())).toList();
    }

    private static List<Month> months(CardMaster master, List<Integer> selected,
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
        boolean a = from.equals("a");
        if (!(a || from.equals("b"))
                || !(to.equals("setup") || (a ? to.equals("b") : to.equals("a") || to.equals("c"))))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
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
                if (entry.mode == Mode.EDIT && to.equals("setup")) throw new UpdateRejectedException(EDIT_BLOCKED);
                if (!input.participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                if (!CardSelection.canOpen(input, from)) throw new UpdateRejectedException(STALE);
                var master = load(db, entry.data).master();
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
