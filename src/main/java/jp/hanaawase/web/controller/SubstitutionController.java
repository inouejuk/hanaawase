package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.SubstitutionService;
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
@RequestMapping("/drafts/{id}/substitute")
public class SubstitutionController {
    private static final Set<String> FIELDS = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "operationToken", "inquiryId", "seatNo", "playerId", "approved", "_csrf");
    private final ReadinessGuard guard;
    private final SubstitutionService service;

    public SubstitutionController(ReadinessGuard guard, SubstitutionService service) {
        this.guard = guard;
        this.service = service;
    }

    @GetMapping
    public ModelAndView show(HttpSession session, @PathVariable UUID id,
            @RequestParam(defaultValue = "1") int seatNo) throws Exception {
        try {
            var board = guard.withUpdateDatabase(db -> service.board(caller(session), db, id, seatNo));
            return new ModelAndView("substitute", "board", board).addObject("draft", board.draft());
        } catch (UpdateRejectedException refused) {
            return error(409, id, null, refused.reasonCode() == UpdateRejectedException.Reason.STALE
                    ? "E08 試合または入力の状態が変わりました。保存済み回戦と次の番号を確認してください。"
                    : refused.getReason());
        } catch (ResponseStatusException unavailable) {
            if (unavailable.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE || unavailable.getReason() == null)
                throw unavailable;
            return error(503, id, null, unavailable.getReason());
        }
    }

    @PostMapping(consumes = "application/x-www-form-urlencoded")
    public ModelAndView change(HttpSession session, HttpServletRequest request, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        if (request.getQueryString() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var form = CardInputController.form(id, fields, FIELDS);
        UUID inquiry;
        SubstitutionService.Choice choice;
        try {
            inquiry = UUID.fromString(fields.getFirst("inquiryId"));
            var approval = fields.getFirst("approved");
            choice = new SubstitutionService.Choice(Integer.parseInt(fields.getFirst("seatNo")),
                    Long.parseLong(fields.getFirst("playerId")), Boolean.parseBoolean(approval));
            if (!Boolean.toString(choice.approved()).equals(approval)
                    || !Integer.toString(choice.seatNo()).equals(fields.getFirst("seatNo"))
                    || !Long.toString(choice.playerId()).equals(fields.getFirst("playerId")))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            return error(400, id, null, "交代する枠と登録番号を確認してください。");
        }

        OperationStore.Status status;
        try {
            status = guard.withUpdateDatabase(db -> service.change(caller(session), db, form,
                    fields.getFirst("operationToken"), inquiry, choice));
        } catch (RuntimeException failure) {
            if (guard.recoveryRequired())
                return error(409, id, inquiry, "E09 更新を停止しました。再送せず、操作状況と復旧手順を確認してください。");
            if (failure instanceof UpdateRejectedException rejected) {
                String message = switch (rejected.reasonCode()) {
                    case STALE, INVALID_TOKEN -> "E19 入力が更新されています。最新状態を確認してください。"
                            + "試合に変更がある場合は、保存済み回戦と次の番号も確認してください。";
                    default -> rejected.getReason();
                };
                return error(409, id, inquiry, message);
            }
            if (failure instanceof ResponseStatusException invalid && invalid.getStatusCode() == HttpStatus.BAD_REQUEST)
                return error(400, id, inquiry, invalid.getReason());
            throw failure;
        }
        if (status.state() == OperationStore.State.COMMITTED)
            return GameSetupController.redirect("/drafts/" + status.result().destination().originDraftId() + "/a");
        return error(503, id, inquiry, status.state() == OperationStore.State.ROLLED_BACK
                ? "E07 交代を取り消し、元の担当者と入力を保持しました。"
                : "DB更新の開始前に拒否されました。最新の入力を確認してください。");
    }

    private ModelAndView error(int code, UUID id, UUID inquiry, String message) {
        var page = WebExceptionHandler.errorView(code).addObject("errorMessage", message).addObject("inquiryId", inquiry);
        if (!guard.recoveryRequired() && !guard.inProgress()) page.addObject("inputRetry", "/drafts/" + id + "/a");
        return page;
    }
}
