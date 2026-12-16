package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.InputModels.Target;
import jp.hanaawase.web.application.InputModels.ReturnContext;
import jp.hanaawase.web.application.InputModels.Screen;
import jp.hanaawase.web.application.EditCommitService;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.RoundCommitService;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.web.application.UpdateRejectedException;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;

import static jp.hanaawase.web.application.UpdateCoordinator.caller;

@Controller
public class RoundCommitController {
    private static final Set<String> FIELDS = Set.of("bootId", "generation", "revision", "gameId",
            "roundNo", "operationToken", "inquiryId", "_csrf");
    private final ReadinessGuard guard;
    private final RoundCommitService commits;
    private final EditCommitService edits;
    private final RoundDraftService drafts;

    public RoundCommitController(ReadinessGuard guard, RoundCommitService commits, EditCommitService edits, RoundDraftService drafts) {
        this.guard = guard;
        this.commits = commits;
        this.edits = edits;
        this.drafts = drafts;
    }

    @PostMapping(value = "/drafts/{id}/commit", consumes = "application/x-www-form-urlencoded")
    public ModelAndView commit(HttpSession session, HttpServletRequest request, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        if (request.getQueryString() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        // Extra business fields (e.g. an altered hand) must not collapse into an identical replay.
        boolean edit = fields.containsKey("saveEdit");
        var allowed = new java.util.HashSet<>(FIELDS);
        if (edit) {
            if (!"yes".equals(fields.getFirst("saveEdit"))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            allowed.add("saveEdit");
            if (fields.containsKey("discard")) allowed.add("discard");
        }
        if (!allowed.containsAll(fields.keySet())) throw new UpdateRejectedException(UpdateRejectedException.Reason.STALE);
        var form = CardInputController.form(id, fields, allowed);
        UUID inquiry;
        try { inquiry = UUID.fromString(fields.getFirst("inquiryId")); }
        catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }

        OperationStore.Status status;
        try {
            if (edit) {
                var result = guard.withUpdateDatabase(db -> edits.commit(caller(session), db, form,
                        fields.getFirst("operationToken"), inquiry, fields.getFirst("discard")));
                if (result.vanished() != null) {
                    var back = result.vanished();
                    return error(409, inquiry, "E08 対象回戦が削除されたため修正を中止しました。最新の状態を確認してください。")
                            .addObject("editReturn", back.screen() == Screen.S02 ? editPath(back)
                                    : "/games/" + back.gameId() + "/history");
                }
                status = result.status();
            } else {
                status = guard.withUpdateDatabase(db -> commits.commit(caller(session), db, form,
                        fields.getFirst("operationToken"), inquiry));
            }
        } catch (RuntimeException failure) {
            if (guard.recoveryRequired()) {
                var record = drafts.status(caller(session), inquiry);
                String reason = switch (record.state()) {
                    case COMMITTED -> "DBへの保存成功後、入力状態への反映を確認できません。";
                    case UNKNOWN -> "保存結果不明です。";
                    default -> "操作状況を確認してください。";
                };
                return error(409, inquiry, "E09 " + reason + "更新を停止しました。再送せず、復旧手順を確認してください。");
            }
            if (failure instanceof UpdateRejectedException rejected) {
                if (rejected.reasonCode() == UpdateRejectedException.Reason.STALE)
                    return (edit ? editConflict(form.target(), id) : conflict(guard, form.target(), id))
                            .addObject("inquiryId", inquiry);
                return error(409, inquiry, rejected.getReason());
            }
            if (failure instanceof ResponseStatusException invalid && invalid.getStatusCode() == HttpStatus.BAD_REQUEST)
                return error(400, inquiry, invalid.getReason()).addObject("inputRetry", "/drafts/" + id + "/a");
            throw failure;
        }
        if (status.state() == OperationStore.State.COMMITTED) {
            var destination = status.result().destination();
            return GameSetupController.redirect(edit ? savedEditPath(destination, drafts.view(caller(session)))
                    : resultPath(destination.gameId(), destination.roundNo()));
        }
        if (status.state() == OperationStore.State.ROLLED_BACK)
            return error(503, inquiry, "E07 保存を取り消し、入力を保持しました。最新の画面で保存対象を確認してください。")
                    .addObject("inputRetry", "/drafts/" + id + "/confirm");
        return error(503, inquiry, "DB更新の開始前に拒否されました。最新の画面で入力を確認してください。")
                .addObject("inputRetry", "/drafts/" + id + "/confirm");
    }

    private static ModelAndView error(int code, UUID inquiry, String message) {
        return WebExceptionHandler.errorView(code).addObject("errorMessage", message).addObject("inquiryId", inquiry);
    }

    static String resultPath(long gameId, int roundNo) {
        return "/games/" + gameId + "/rounds/" + roundNo;
    }

    static String resultPath(Target round) {
        var parts = round.id().split(":");
        return resultPath(Long.parseLong(parts[0]), Integer.parseInt(parts[1]));
    }

    static String savedEditPath(ReturnContext back, RoundDraftService.View view) {
        // A later switch or another edit can make the original input inaccessible.
        // A replay or inquiry may show the saved result but must never recreate that input.
        if (back.screen() == Screen.S02 && back.originDraftId() != null) {
            var fresh = view.inputs().fresh();
            if (fresh == null || !back.originDraftId().equals(fresh.id()) || view.inputs().edit() != null)
                return historyDetail(back);
        }
        return editPath(back);
    }

    static String editPath(ReturnContext back) {
        if (back.screen() == Screen.S02) {
            // After approved discard, resumption requires an explicit POST and participant confirmation.
            return back.originDraftId() == null ? "/games?history=" + back.gameId() + "#game-" + back.gameId()
                    : "/drafts/" + back.originDraftId() + "/a";
        }
        return historyDetail(back);
    }

    private static String historyDetail(ReturnContext back) {
        return "/games/" + back.gameId() + "/history"
                + (back.roundNo() == null ? "" : "?round=" + back.roundNo() + "#round-" + back.roundNo());
    }

    static ModelAndView editConflict(Target target, UUID draftId) {
        return WebExceptionHandler.errorView(409)
                .addObject("errorMessage", "E08 修正対象または入力の状態が変わりました。上書きせず、履歴と入力を確認してください。")
                .addObject("gameRetry", "/games/" + target.id().split(":")[0] + "/history")
                .addObject("inputRetry", "/drafts/" + draftId + "/a");
    }

    /** Read only after rejection. Never use the current row to infer the outcome of this POST. */
    static ModelAndView conflict(ReadinessGuard guard, Target target, UUID draftId) throws Exception {
        var error = WebExceptionHandler.errorView(409).addObject("currentRound", resultPath(target));
        var parts = target.id().split(":");
        try {
            guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, c ->
                    GameService.round(c, Long.parseLong(parts[0]), Integer.parseInt(parts[1]))));
            if (!guard.inProgress() && !guard.recoveryRequired())
                return error.addObject("errorMessage", "E08 この回戦は保存済みです。上書きせず、保存済み結果を確認してください。");
        } catch (IllegalArgumentException | IOException | SQLException | IllegalStateException unavailable) {
            // A missing or unreadable result is not evidence of success.
        }
        return error.addObject("errorMessage", "E08 入力または試合の状態が変わりました。最新の入力、保存済み回戦と次の番号を確認してください。")
                .addObject("inputRetry", "/drafts/" + draftId + "/a");
    }

    /** S06 reads one SQLite snapshot, independently of the original form or draft. */
    @GetMapping("/games/{gameId}/rounds/{roundNo}")
    public ModelAndView result(HttpSession session, @PathVariable("gameId") String id,
            @PathVariable("roundNo") String number) throws Exception {
        long gameId;
        int roundNo;
        try {
            gameId = Long.parseLong(id);
            roundNo = Integer.parseInt(number);
        } catch (NumberFormatException invalid) {
            return WebExceptionHandler.errorView(400);
        }
        if (gameId < 1 || roundNo < 1 || roundNo > 12
                || !Long.toString(gameId).equals(id) || !Integer.toString(roundNo).equals(number))
            return WebExceptionHandler.errorView(400);
        try {
            var view = drafts.view(caller(session));
            var page = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, c -> {
                var game = GameService.game(c, gameId);
                var round = GameService.round(c, game, roundNo);
                return new ModelAndView("saved-round", "round", round)
                        .addObject("totalRounds", game.totalRounds())
                        .addObject("dealer", round.dealer())
                        .addObject("nextDealer", game.nextDealer())
                        .addObject("nextDealerName", GameResultsController.confirmedDealerName(game, view))
                        .addObject("scoreTotal", round.results().stream().mapToInt(p -> p.score().roundScore()).sum());
            }));
            // A visible row alone cannot resolve a pending or uncertain save.
            return page.addObject("op", view.operation()).addObject("editing", view.inputs().edit() != null)
                    .addObject("processing", guard.inProgress())
                    .addObject("stopped", guard.recoveryRequired());
        } catch (IllegalArgumentException missing) {
            return WebExceptionHandler.errorView(404);
        } catch (IOException | SQLException | IllegalStateException failure) {
            return WebExceptionHandler.errorView(503)
                    .addObject("errorMessage", "回戦の結果を取得できません。保存操作は繰り返さず、表示だけを再取得してください。")
                    .addObject("resultRetry", resultPath(gameId, roundNo));
        }
    }
}
