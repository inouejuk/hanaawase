package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.FormStore;
import jp.hanaawase.web.application.InputModels.Target;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.RoundDeleteService;
import jp.hanaawase.web.application.UpdateCoordinator.Version;
import jp.hanaawase.web.application.UpdateRejectedException;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;

import static jp.hanaawase.web.application.UpdateCoordinator.caller;

@Controller
@RequestMapping("/games/{id}/rounds/{number}")
public class RoundDeleteController {
    private static final Set<String> FIELDS = Set.of("formId", "bootId", "generation", "revision",
            "operationToken", "inquiryId", "confirmed", "discard", "_csrf");
    private final RoundDeleteService deletions;
    private final ReadinessGuard guard;

    public RoundDeleteController(RoundDeleteService deletions, ReadinessGuard guard) {
        this.deletions = deletions;
        this.guard = guard;
    }

    @GetMapping("/delete-confirmation")
    public ModelAndView confirm(HttpSession session, @PathVariable long id, @PathVariable int number) throws Exception {
        if (id <= 0 || number < 1 || number > 12) return WebExceptionHandler.errorView(400);
        var review = guard.withUpdateDatabase(db -> deletions.review(caller(session), db, id, number));
        return new ModelAndView("delete-round", "review", review);
    }

    // Reject explicitly before the generic /games/** fallback can redirect to startup.
    @GetMapping("/delete")
    public ResponseEntity<Void> rejectGet() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.POST).build();
    }

    @PostMapping(value = "/delete", consumes = "application/x-www-form-urlencoded")
    public ModelAndView delete(HttpSession session, HttpServletRequest request,
            @PathVariable long id, @PathVariable int number, @RequestParam UUID formId,
            @RequestParam UUID bootId, @RequestParam long generation, @RequestParam long revision,
            @RequestParam String operationToken, @RequestParam UUID inquiryId,
            @RequestParam(required = false) String discard) throws Exception {
        if (request.getQueryString() != null || id <= 0 || number < 1 || number > 12
                || !"yes".equals(request.getParameter("confirmed"))
                || request.getParameterMap().entrySet().stream().anyMatch(e ->
                        !FIELDS.contains(e.getKey()) || e.getValue().length != 1))
            return WebExceptionHandler.errorView(400);
        var form = new FormStore.Form(formId, FormStore.Kind.CONFIRMATION, Target.round(id, number),
                new Version(bootId, generation, revision));
        String history = "/games/" + id + "/history";
        OperationStore.Status status;
        try {
            status = guard.withUpdateDatabase(db ->
                    deletions.delete(caller(session), db, form, operationToken, inquiryId, discard));
        } catch (RuntimeException failure) {
            if (guard.recoveryRequired())
                return error(409, history, inquiryId, "E09 削除処理の結果または入力状態への反映を確認できません。"
                        + "更新を停止しました。再送せず、操作状況と復旧手順を確認してください。");
            if (failure instanceof UpdateRejectedException rejected)
                return error(409, history, inquiryId, rejected.getReason());
            throw failure;
        }
        if (status.state() == OperationStore.State.COMMITTED) return GameSetupController.redirect(history);
        if (status.state() == OperationStore.State.ROLLED_BACK)
            return error(503, history, inquiryId, "E07 削除を取り消し、入力を保持しました。最新の履歴で対象を確認してください。");
        return error(503, history, inquiryId, "削除の開始前に拒否されました。最新の履歴で対象を確認してください。");
    }

    private static ModelAndView error(int code, String history, UUID inquiry, String message) {
        return WebExceptionHandler.errorView(code).addObject("errorMessage", message)
                .addObject("gameRetry", history).addObject("inquiryId", inquiry);
    }
}
