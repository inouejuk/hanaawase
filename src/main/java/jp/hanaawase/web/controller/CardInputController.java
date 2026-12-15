package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.CardInputService;
import jp.hanaawase.web.application.EditCommitService;
import jp.hanaawase.web.application.FormStore;
import jp.hanaawase.web.application.RoundCommitService;
import jp.hanaawase.web.application.UpdateCoordinator;
import jp.hanaawase.web.application.UpdateRejectedException;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.caller;

@Controller
@RequestMapping("/drafts/{id}")
public class CardInputController {
    private static final Set<String> FIELDS = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "from", "to", "cardIds", "_csrf");
    private static final Set<String> APPROVAL = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "from", "to", "cardIds", "approval", "_csrf");
    private static final Set<String> CONFIRM = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "confirmed", "operationToken", "_csrf");
    private static final Set<String> PARTICIPANTS = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "playerAId", "playerBId", "playerCId", "_csrf");
    private static final Set<String> CANCEL = Set.of("bootId", "generation", "revision", "gameId", "roundNo",
            "confirmed", "_csrf");
    private final CardInputService input;
    private final RoundCommitService commits;
    private final EditCommitService edits;
    private final ReadinessGuard guard;

    public CardInputController(CardInputService input, RoundCommitService commits, EditCommitService edits, ReadinessGuard guard) {
        this.input = input;
        this.commits = commits;
        this.edits = edits;
        this.guard = guard;
    }

    @GetMapping("/participants")
    public ModelAndView participants(HttpSession session, @PathVariable UUID id) throws Exception {
        var board = input.participants(caller(session), id);
        return new ModelAndView("participants").addObject("board", board).addObject("draft", board.draft());
    }

    @PostMapping(value = "/participants", consumes = "application/x-www-form-urlencoded")
    public ModelAndView participants(HttpSession session, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        var form = form(id, fields, PARTICIPANTS);
        var ids = playerIds(fields);
        if (input.confirmParticipants(caller(session), form, ids))
            return GameSetupController.redirect("/drafts/" + id + "/a");
        var page = participants(session, id).addObject("submitted", ids);
        page.setStatus(HttpStatus.BAD_REQUEST);
        return page;
    }

    static List<Long> playerIds(MultiValueMap<String, String> fields) {
        return List.of("playerAId", "playerBId", "playerCId").stream().map(key -> {
            var raw = fields.getFirst(key);
            try {
                long value = Long.parseLong(raw);
                if (value > 0 && Long.toString(value).equals(raw)) return value;
            } catch (NumberFormatException invalid) {
                // Redisplay the other choices. No database ID can represent a blank selection.
            }
            return 0L;
        }).toList();
    }

    @PostMapping(value = "/cancel-edit", consumes = "application/x-www-form-urlencoded")
    public ModelAndView cancelEdit(HttpSession session, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        var form = form(id, fields, CANCEL);
        if (!"yes".equals(fields.getFirst("confirmed"))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var back = input.cancelEdit(caller(session), form);
        return GameSetupController.redirect(RoundCommitController.editPath(back));
    }

    @GetMapping("/{page:a|b|c|confirm}")
    public ModelAndView show(HttpSession session, @PathVariable UUID id, @PathVariable String page,
            @RequestParam(required = false) Long revision, @RequestParam(required = false) Long generation) throws Exception {
        var owner = caller(session);
        var board = input.board(owner, id, page, revision, generation);
        if (revision != null && revision != board.draft().revision())
            return GameSetupController.redirect("/drafts/" + id + "/" + page);
        var view = screen(board);
        var draft = board.draft();
        if (page.equals("confirm")) {
            // Issue against exactly the hands being rendered, even if another tab just edited them.
            var op = board.operation();
            var form = new FormStore.Form(draft.id(), FormStore.Kind.DRAFT, draft.data().target(),
                    new UpdateCoordinator.Version(op.bootId(), op.generation(), draft.revision()));
            try {
                if (draft.mode() == Mode.EDIT) {
                    var review = guard.withUpdateDatabase(db -> edits.issue(owner, db, form));
                    view.addObject("commitToken", review.token()).addObject("discard", review.discard());
                } else {
                    view.addObject("commitToken", guard.withUpdateDatabase(db -> commits.issue(owner, db, form)));
                }
            } catch (UpdateRejectedException rejected) {
                if (rejected.reasonCode() != UpdateRejectedException.Reason.STALE) throw rejected;
                if (draft.mode() == Mode.EDIT) return RoundCommitController.editConflict(form.target(), id);
                return RoundCommitController.conflict(guard, form.target(), id);
            }
        }
        return view;
    }

    private static ModelAndView screen(CardInputService.Board board) {
        return new ModelAndView("first-round").addObject("board", board).addObject("draft", board.draft())
                .addObject("editing", board.draft().mode() == Mode.EDIT)
                .addObject("oddMonths", board.months().stream().filter(CardInputService.Month::odd).toList());
    }

    @PostMapping(value = "/selection", consumes = "application/x-www-form-urlencoded")
    public ModelAndView select(HttpSession session, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        var raw = fields.get("cardIds");
        boolean approve = "approve".equals(fields.getFirst("to"));
        var form = form(id, fields, approve ? APPROVAL : FIELDS);
        String from = fields.getFirst("from");
        // Unchecked boxes are absent from HTML forms. The leading marker distinguishes zero from a missing field.
        if (raw == null || !"present".equals(raw.getFirst()) || approve && (!from.equals("a") || raw.size() != 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var owner = caller(session);
        var result = approve ? input.approve(owner, form, fields.getFirst("approval"))
                : input.select(owner, form, from, fields.getFirst("to"), raw.subList(1, raw.size()));
        if (result.error() != null) {
            if (from.equals("a")) {
                var view = screen(input.board(owner, id, "a"));
                view.setStatus(HttpStatus.BAD_REQUEST);
                return view;
            }
            return WebExceptionHandler.errorView(400).addObject("errorMessage", "Bの取り札 " + result.error())
                    .addObject("inputRetry", "/drafts/" + id + "/b");
        }
        if (result.destination().equals("setup")) return GameSetupController.redirect("/");
        if (result.destination().equals("games")) return GameSetupController.redirect("/games?from=input");
        if (result.destination().equals("edit-rounds"))
            return GameSetupController.redirect("/games/" + Long.parseLong(fields.getFirst("gameId")) + "/edit-rounds");
        if (result.destination().equals("history")) {
            long gameId = Long.parseLong(fields.getFirst("gameId"));
            return GameSetupController.redirect("/games/" + gameId + "/history?from=input");
        }
        var dialog = result.dialogVersion();
        String query = dialog == null ? "" : "?revision=" + dialog.revision() + "&generation=" + dialog.generation();
        return GameSetupController.redirect("/drafts/" + id + "/" + result.destination() + query);
    }

    @PostMapping(value = "/confirm-c", consumes = "application/x-www-form-urlencoded")
    public ModelAndView confirmC(HttpSession session, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        var form = form(id, fields, CONFIRM);
        if (!"yes".equals(fields.getFirst("confirmed"))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var result = input.confirmC(caller(session), form, fields.getFirst("operationToken"));
        return GameSetupController.redirect("/drafts/" + id + "/" + result.destination());
    }

    static FormStore.Form form(UUID id, MultiValueMap<String, String> fields, Set<String> allowed) {
        if (!allowed.containsAll(fields.keySet()) || allowed.stream()
                .filter(key -> !key.equals("cardIds") && !key.equals("_csrf"))
                .anyMatch(key -> !fields.containsKey(key) || fields.get(key).size() != 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            var version = new UpdateCoordinator.Version(UUID.fromString(fields.getFirst("bootId")),
                    Long.parseLong(fields.getFirst("generation")), Long.parseLong(fields.getFirst("revision")));
            var target = Target.round(Long.parseLong(fields.getFirst("gameId")), Integer.parseInt(fields.getFirst("roundNo")));
            return new FormStore.Form(id, FormStore.Kind.DRAFT, target, version);
        } catch (IllegalArgumentException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ModelAndView refused(ResponseStatusException failure, jakarta.servlet.http.HttpServletRequest request) {
        var path = request.getServletPath();
        String retry = path.endsWith("/participants") ? path : path.substring(0, path.lastIndexOf('/') + 1) + "a";
        var error = WebExceptionHandler.errorView(failure.getStatusCode().value()).addObject("cardInputError", true);
        if (failure instanceof UpdateRejectedException rejected) {
            error.addObject("errorMessage", rejected.getReason());
            if (rejected.reasonCode() == UpdateRejectedException.Reason.STALE
                    || rejected.reasonCode() == UpdateRejectedException.Reason.INVALID_TOKEN)
                error.addObject("inputRetry", retry);
        } else if (failure.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE
                || (failure.getStatusCode() == HttpStatus.BAD_REQUEST && failure.getReason() != null)) {
            error.addObject("errorMessage", failure.getReason()).addObject("inputRetry", retry);
        }
        return error;
    }
}
