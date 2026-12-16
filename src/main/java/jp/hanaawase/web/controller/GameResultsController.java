package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.Membership;
import jp.hanaawase.persistence.GameModels.RoundView;
import jp.hanaawase.persistence.GameModels.Standing;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.*;
import jp.hanaawase.web.application.InputModels.Action;
import jp.hanaawase.web.application.InputModels.DraftRef;
import jp.hanaawase.web.application.InputModels.Target;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;

import static jp.hanaawase.web.application.UpdateCoordinator.caller;

/** S07–S10. Result and list reads never create or switch drafts. */
@Controller
public class GameResultsController {
    private final ReadinessGuard guard;

    private final RoundDraftService rounds;
    private final GameResumeService resume;

    public GameResultsController(ReadinessGuard guard, RoundDraftService rounds, GameResumeService resume) {
        this.guard = guard;
        this.rounds = rounds;
        this.resume = resume;
    }

    public record Row(Game game, FormStore.Form form) { }

    @GetMapping("/games")
    public ModelAndView list(HttpSession session, @RequestParam(defaultValue="") String from,
            @RequestParam(required=false) Long history, @RequestParam(required=false) Integer round) throws Exception {
        var owner = caller(session);
        var latest = rounds.latest(owner);
        var view = latest.view();
        List<Game> games;
        var unavailable = new ArrayList<Long>();
        try {
            games = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, c -> {
                var available = new ArrayList<Game>();
                for (long id : GameService.gameIds(c)) {
                    try {
                        available.add(GameService.game(c, id));
                    } catch (IllegalArgumentException | IllegalStateException inconsistent) {
                        // A bad game must not hide other saved games. Connection and SQL failures still fail the list.
                        unavailable.add(id);
                    }
                }
                return available;
            }));
        } catch (IOException | SQLException | IllegalArgumentException | IllegalStateException failure) {
            return WebExceptionHandler.errorView(503).addObject("errorMessage", "試合一覧を取得できません。")
                    .addObject("listRetry", "/games");
        }
        var forms = GameSetupController.writable(view) ? resume.forms(owner, view, games, true)
                : Map.<Long, FormStore.Form>of();
        String back = "/";
        if ("input".equals(from) && GameSetupController.writable(view) && view.inputs().fresh() != null)
            back = inputPath(view);
        if (history != null && games.stream().anyMatch(g -> g.gameId() == history)) {
            back = "/games/" + history + "/history";
            if (round != null && round > 0 && games.stream().anyMatch(g -> g.gameId() == history && round <= g.totalRounds()))
                back += "?round=" + round + "#round-" + round;
        }
        var page = navigation(new ModelAndView("game-list"), view);
        var last = latest.status();
        if (last != null && last.action() == Action.SAVE_EDIT && last.state() == OperationStore.State.COMMITTED
                && GameSetupController.writable(view) && view.inputs().fresh() == null) {
            var destination = last.result().destination();
            if (destination.screen() == InputModels.Screen.S02 && destination.originDraftId() == null)
                page.addObject("discarded", destination);
        }
        return page
                .addObject("unavailable", unavailable)
                .addObject("games", games.stream().map(g -> new Row(g, forms.get(g.gameId()))).toList())
                .addObject("back", back);
    }

    private static String inputPath(RoundDraftService.View view) {
        var fresh = view.inputs().fresh();
        return "/drafts/" + fresh.id() + (fresh.data().input().participantsConfirmed() ? "/a" : "/participants");
    }

    static String confirmedDealerName(Game game, RoundDraftService.View view) {
        var next = game.nextDealer();
        var fresh = view.inputs().fresh();
        if (next == null || fresh == null || view.operation().inProgress() || view.operation().recoveryRequired())
            return null;
        var data = fresh.data();
        if (data.gameId() != game.gameId() || data.roundNo() != next.roundNo()
                || !data.input().participantsConfirmed()) return null;
        long player = data.input().playersBySeat().get(next.seatNo() - 1);
        return game.participants().stream().filter(m -> m.seatNo() == next.seatNo() && m.playerId() == player)
                .map(Membership::nameAtGame).findFirst().orElse(null);
    }

    private static ModelAndView navigation(ModelAndView page, RoundDraftService.View view) {
        boolean writable = GameSetupController.writable(view);
        var fresh = writable ? view.inputs().fresh() : null;
        return page.addObject("fresh", fresh).addObject("op", view.operation())
                .addObject("writable", writable)
                .addObject("editing", view.inputs().edit() != null)
                .addObject("inputPath", fresh == null ? null : inputPath(view))
                .addObject("processing", view.operation().inProgress())
                .addObject("stopped", view.operation().recoveryRequired());
    }

    private static final Set<String> FIELDS = Set.of("formId", "bootId", "generation", "revision", "roundNo",
            "previousId", "previousRevision", "approved", "_csrf");

    @PostMapping(value="/games/{id}/{action:resume|drafts}", consumes="application/x-www-form-urlencoded")
    public ModelAndView open(HttpSession session, HttpServletRequest request, @PathVariable long id,
            @PathVariable String action, @RequestParam int roundNo, @RequestParam UUID formId,
            @RequestParam UUID bootId, @RequestParam long generation, @RequestParam long revision,
            @RequestParam(required=false) UUID previousId, @RequestParam(required=false) Long previousRevision,
            @RequestParam(defaultValue="false") boolean approved) throws Exception {
        if (request.getQueryString() != null || id <= 0 || roundNo < 1 || roundNo > 12
                || (previousId == null) != (previousRevision == null)
                || request.getParameterMap().entrySet().stream().anyMatch(e ->
                    !FIELDS.contains(e.getKey()) || e.getValue().length != 1))
            return WebExceptionHandler.errorView(400);
        var form = new FormStore.Form(formId, FormStore.Kind.CONFIRMATION, Target.round(id, roundNo),
                new UpdateCoordinator.Version(bootId, generation, revision));
        var previous = previousId == null ? null : new DraftRef(previousId, previousRevision);
        GameResumeService.Destination destination;
        try {
            destination = resume.open(caller(session), id, roundNo, action.equals("resume"), form, previous, approved);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() != 503) throw failure;
            return WebExceptionHandler.errorView(503).addObject("errorMessage",
                    "試合" + id + "の入力を準備できませんでした。試合を切り替えていません。起動状態と試合一覧を確認してください。");
        }
        if (destination == null) return GameSetupController.redirect("/games/" + id + "/final");
        return GameSetupController.redirect("/drafts/" + destination.draftId()
                + (destination.confirmed() ? "/a" : "/participants"));
    }

    @GetMapping("/games/{id}/{page:summary|final|history}")
    public ModelAndView results(HttpSession session, @PathVariable String id, @PathVariable String page,
            @RequestParam(required=false) Integer round) throws Exception {
        var owner = caller(session);
        var latest = rounds.latest(owner);
        var view = latest.view();
        long gameId;
        try {
            gameId = Long.parseLong(id);
        } catch (NumberFormatException invalid) {
            return WebExceptionHandler.errorView(400);
        }
        if (gameId < 1 || !Long.toString(gameId).equals(id)) return WebExceptionHandler.errorView(400);

        GameService.History history;
        try {
            history = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                    c -> GameService.history(c, gameId)));
        } catch (IllegalArgumentException missing) {
            return WebExceptionHandler.errorView(404);
        } catch (IOException | SQLException | IllegalStateException failure) {
            return WebExceptionHandler.errorView(503)
                    .addObject("errorMessage", "試合番号 " + gameId + " の保存内容を確認できません。保存操作は繰り返さず、表示だけを再取得してください。")
                    .addObject("gameRetry", "/games/" + gameId + "/" + page + (round == null ? "" : "?round=" + round));
        }

        var summary = history.summary();
        var game = summary.game();
        if (page.equals("final") && game.nextRoundNo() != null)
            return GameSetupController.redirect("/games/" + gameId + "/summary");

        var members = game.participants().stream().collect(Collectors.toMap(Membership::playerId, m -> m));
        var title = switch (page) {
            case "final" -> "最終結果";
            case "history" -> "試合履歴";
            default -> "累計得点";
        };
        var result = navigation(new ModelAndView("game-results", "summary", summary), view);
        if (page.equals("history")) {
            var last = latest.status();
            if (last != null && last.action() == Action.DELETE_ROUND && last.state() == OperationStore.State.COMMITTED
                    && !view.operation().inProgress() && !view.operation().recoveryRequired()
                    && last.result().destination().gameId() == gameId && game.nextRoundNo() != null) {
                int deleted = last.result().destination().roundNo();
                if (summary.rounds().stream().noneMatch(r -> r.roundNo() == deleted)) {
                    result.addObject("deletedRound", deleted);
                    if (GameSetupController.writable(view) && view.inputs().fresh() == null)
                        result.addObject("resumeForm", resume.forms(owner, view, List.of(game), true).get(gameId));
                }
            }
            Integer selected = round;
            if (selected == null && last != null && last.state() == OperationStore.State.COMMITTED
                    && (last.action() == Action.SAVE_NEW || last.action() == Action.SAVE_EDIT)
                    && !view.operation().inProgress() && !view.operation().recoveryRequired()
                    && last.result().destination().gameId() == gameId)
                selected = last.result().destination().roundNo();
            if (selected != null) {
                int number = selected;
                if (number < 1 || number > game.totalRounds()) return WebExceptionHandler.errorView(400);
                result.addObject("selectedRound", summary.rounds().stream()
                        .filter(r -> r.roundNo() == number).findFirst().orElse(null));
            }
        }
        if (page.equals("summary") && game.nextRoundNo() != null && GameSetupController.writable(view))
            result.addObject("nextForm", resume.forms(owner, view, List.of(game), false).get(gameId));
        return result
                .addObject("title", title)
                .addObject("page", page)
                .addObject("game", game)
                .addObject("nextDealer", game.nextDealer())
                .addObject("nextDealerName", confirmedDealerName(game, view))
                .addObject("rankings", rankings(summary))
                .addObject("winners", summary.winningSeats().stream().map(GameResultsController::seat)
                        .collect(Collectors.joining("・")))
                .addObject("members", members)
                .addObject("rows", rows(history));
    }

    public record Ranking(String seat, Standing standing, List<Assignment> assignments, boolean changed) { }
    public record Assignment(Membership member, List<Integer> numbers) { }
    public record RoundRow(int number, RoundView round, List<Standing> standings, boolean gap) { }

    private static List<RoundRow> rows(GameService.History history) {
        var summary = history.summary();
        var rounds = summary.rounds().stream().collect(Collectors.toMap(RoundView::roundNo, r -> r));
        int last = summary.rounds().isEmpty() ? 0 : summary.rounds().getLast().roundNo();
        var rows = new ArrayList<RoundRow>();
        for (int n = 1; n <= summary.game().totalRounds(); n++) {
            var round = rounds.get(n);
            rows.add(new RoundRow(n, round, history.standingsByRound().get(n), round == null && n < last));
        }
        return rows;
    }

    private static String seat(int number) {
        return "ABC".substring(number - 1, number);
    }

    private static List<Ranking> rankings(Summary summary) {
        // Membership alone is not an appearance. Keep even members with no saved rounds.
        Map<Long, List<Integer>> played = new HashMap<>();
        for (var round : summary.rounds()) {
            for (var player : round.results())
                played.computeIfAbsent(player.playerId(), key -> new ArrayList<>()).add(round.roundNo());
        }
        return summary.standings().stream()
                .sorted(Comparator.comparing(Standing::rank, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(Standing::seatNo))
                .map(s -> new Ranking(seat(s.seatNo()), s,
                        summary.game().participants().stream().filter(p -> p.seatNo() == s.seatNo())
                                .map(p -> new Assignment(p, played.getOrDefault(p.playerId(), List.of()))).toList(),
                        summary.changes().stream().anyMatch(change -> change.seatNo() == s.seatNo())))
                .toList();
    }
}
