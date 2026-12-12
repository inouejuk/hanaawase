package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpSession;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.CardInputService;
import jp.hanaawase.web.application.FormStore;
import jp.hanaawase.web.application.UpdateCoordinator;
import jp.hanaawase.web.application.UpdateRejectedException;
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
    private final CardInputService input;

    public CardInputController(CardInputService input) { this.input = input; }

    @GetMapping("/{page:a|b|c}")
    public ModelAndView show(HttpSession session, @PathVariable UUID id, @PathVariable String page,
            @RequestParam(required = false) Long revision) throws Exception {
        var board = input.board(caller(session), id, page);
        if (revision != null && revision != board.draft().revision())
            return GameSetupController.redirect("/drafts/" + id + "/" + page);
        return new ModelAndView("first-round").addObject("board", board).addObject("draft", board.draft())
                .addObject("editing", board.draft().mode() == Mode.EDIT)
                .addObject("oddMonths", board.months().stream().filter(CardInputService.Month::odd).toList());
    }

    @PostMapping(value = "/selection", consumes = "application/x-www-form-urlencoded")
    public ModelAndView select(HttpSession session, @PathVariable UUID id,
            @RequestParam MultiValueMap<String, String> fields) throws Exception {
        var raw = fields.get("cardIds");
        // Unchecked boxes are absent from HTML forms. The leading marker distinguishes zero from a missing field.
        if (!FIELDS.containsAll(fields.keySet()) || raw == null || !"present".equals(raw.getFirst())
                || FIELDS.stream().filter(key -> !key.equals("cardIds") && !key.equals("_csrf"))
                .anyMatch(key -> !fields.containsKey(key) || fields.get(key).size() != 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        FormStore.Form form;
        try {
            var version = new UpdateCoordinator.Version(UUID.fromString(fields.getFirst("bootId")),
                    Long.parseLong(fields.getFirst("generation")), Long.parseLong(fields.getFirst("revision")));
            var target = Target.round(Long.parseLong(fields.getFirst("gameId")), Integer.parseInt(fields.getFirst("roundNo")));
            form = new FormStore.Form(id, FormStore.Kind.DRAFT, target, version);
        } catch (IllegalArgumentException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String from = fields.getFirst("from");
        var result = input.select(caller(session), form, from, fields.getFirst("to"), raw.subList(1, raw.size()));
        if (result.error() != null) return WebExceptionHandler.errorView(400)
                .addObject("errorMessage", from.toUpperCase() + "の取り札 " + result.error())
                .addObject("inputRetry", "/drafts/" + id + "/" + from);
        return GameSetupController.redirect(result.destination().equals("setup") ? "/"
                : "/drafts/" + id + "/" + result.destination());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ModelAndView refused(ResponseStatusException failure, jakarta.servlet.http.HttpServletRequest request) {
        var path = request.getServletPath();
        String retry = path.substring(0, path.lastIndexOf('/') + 1) + "a";
        var error = WebExceptionHandler.errorView(failure.getStatusCode().value()).addObject("cardInputError", true);
        if (failure instanceof UpdateRejectedException rejected) {
            error.addObject("errorMessage", rejected.getReason());
            if (rejected.reasonCode() == UpdateRejectedException.Reason.STALE)
                error.addObject("inputRetry", retry);
        } else if (failure.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE) {
            error.addObject("errorMessage", failure.getReason()).addObject("inputRetry", retry);
        }
        return error;
    }
}
