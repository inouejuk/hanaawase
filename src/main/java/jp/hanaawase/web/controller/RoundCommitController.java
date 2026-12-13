package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.RoundCommitService;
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

    public RoundCommitController(ReadinessGuard guard, RoundCommitService commits) {
        this.guard = guard;
        this.commits = commits;
    }

    @PostMapping(value = "/drafts/{id}/commit", consumes = "application/x-www-form-urlencoded")
    public ModelAndView commit(HttpSession session, HttpServletRequest request, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        if (request.getQueryString() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        // Extra business fields (e.g. an altered hand) must not collapse into an identical replay.
        if (!FIELDS.containsAll(fields.keySet())) throw new UpdateRejectedException(UpdateRejectedException.Reason.STALE);
        var form = CardInputController.form(id, fields, FIELDS);
        UUID inquiry;
        try { inquiry = UUID.fromString(fields.getFirst("inquiryId")); }
        catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }

        OperationStore.Status status;
        try {
            status = guard.withUpdateDatabase(db -> commits.commit(caller(session), db, form,
                    fields.getFirst("operationToken"), inquiry));
        } catch (RuntimeException failure) {
            if (guard.recoveryRequired())
                return error(409, inquiry, "E09 更新を停止しました。再送せず、操作状況を確認してサーバーを再起動してください。");
            if (failure instanceof UpdateRejectedException rejected) {
                if (rejected.reasonCode() == UpdateRejectedException.Reason.STALE)
                    return error(409, inquiry, "E08 入力または試合の状態が変わりました。最新の入力、保存済み回戦と次の番号を確認してください。");
                return error(409, inquiry, rejected.getReason());
            }
            if (failure instanceof ResponseStatusException invalid && invalid.getStatusCode() == HttpStatus.BAD_REQUEST)
                return error(400, inquiry, invalid.getReason());
            throw failure;
        }
        if (status.state() == OperationStore.State.COMMITTED) {
            var destination = status.result().destination();
            return GameSetupController.redirect(resultPath(destination.gameId(), destination.roundNo()));
        }
        if (status.state() == OperationStore.State.ROLLED_BACK)
            return error(503, inquiry, "E07 保存を取り消し、入力を保持しました。最新の画面で保存対象を確認してください。");
        return error(503, inquiry, "DB更新の開始前に拒否されました。最新の画面で入力を確認してください。");
    }

    private static ModelAndView error(int code, UUID inquiry, String message) {
        return WebExceptionHandler.errorView(code).addObject("errorMessage", message).addObject("inquiryId", inquiry);
    }

    static String resultPath(long gameId, int roundNo) {
        return "/games/" + gameId + "/rounds/" + roundNo;
    }

    /** Minimal saved-result destination. No draft, token preparation or session needed. */
    @GetMapping("/games/{gameId}/rounds/{roundNo}")
    public ModelAndView result(@PathVariable long gameId, @PathVariable int roundNo) throws Exception {
        if (gameId < 1 || roundNo < 1 || roundNo > 12) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            var round = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                    c -> GameService.round(c, gameId, roundNo)));
            return new ModelAndView("saved-round", "round", round);
        } catch (IllegalArgumentException missing) {
            return WebExceptionHandler.errorView(404);
        } catch (IOException | SQLException | IllegalStateException failure) {
            return WebExceptionHandler.errorView(503)
                    .addObject("errorMessage", "回戦の結果を取得できません。保存操作は繰り返さず、表示だけを再取得してください。")
                    .addObject("resultRetry", resultPath(gameId, roundNo));
        }
    }
}
