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
    public record Board(DraftView draft, UpdateView operation, String page, String dealer,
            List<Membership> seats, String gameStatus, int savedRounds, List<Month> months,
            List<Integer> selected, List<Integer> unavailable, boolean needsApproval) { }
    private record Table(CardMaster master, List<Membership> seats, String status, int savedRounds) { }
    public record Result(String destination, String error) { }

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
        return guard.withDatabase(db -> {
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
            if (!CardSelection.canOpen(input, page)) throw new UpdateRejectedException(STALE);
            var table = load(db, draft.data());
            boolean a = page.equals("a");
            var selected = page.equals("c") ? CardSelection.complement(table.master(), input)
                    : CardSelection.displayed(input, a);
            List<Integer> unavailable = page.equals("b") ? input.aCardIds() : List.of();
            var counts = CardSelection.counts(table.master(), selected);
            var locked = CardSelection.counts(table.master(), unavailable);
            var cards = table.master().cards();
            var months = new ArrayList<Month>();
            for (int month = 1; month <= 12; month++) {
                months.add(new Month(month, cards.subList(4 * (month - 1), 4 * month), counts[month], 4 - locked[month]));
            }
            String dealer = List.of("A", "B", "C").get(DealerRotation.seatNo(draft.data().roundNo()) - 1);
            return new Board(draft, op, page, dealer, table.seats(), table.status(), table.savedRounds(),
                    List.copyOf(months), selected, unavailable, a && input.pendingACardIds() != null
                    && CardSelection.hasDependentInput(input));
        });
    }

    public Result select(Caller caller, FormStore.Form form, String from, String to, List<String> ids) throws Exception {
        boolean a = from.equals("a");
        if (form.kind() != FormStore.Kind.DRAFT || !(a || from.equals("b"))
                || !(to.equals("setup") || (a ? to.equals("b") : to.equals("a") || to.equals("c"))))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return guard.withUpdateDatabase(db -> {
            // Complete read-only checks and close the connection before any draft mutation.
            var changes = new CardSelection.Change[1];
            return service.submit(caller, form, Action.UPDATE_INPUT, null, new byte[0], () -> {
                var entry = service.drafts().find(form.id());
                var input = entry.data.input();
                if (entry.mode == Mode.EDIT && to.equals("setup")) throw new UpdateRejectedException(EDIT_BLOCKED);
                if (!input.participantsConfirmed()) throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                if (!CardSelection.canOpen(input, from)) throw new UpdateRejectedException(STALE);
                var table = load(db, entry.data);
                changes[0] = CardSelection.select(table.master(), input, a, to, ids);
            }, command -> {
                var change = changes[0];
                if (change.error() == null) service.drafts().retainInput(command.update(), form.id(), change.input());
                boolean success = to.equals(change.destination());
                return new Completion<>(success ? CompletionKind.SUCCESS : CompletionKind.INPUT_INVALID,
                        new Result(change.destination(), change.error()));
            }).value();
        });
    }
}
