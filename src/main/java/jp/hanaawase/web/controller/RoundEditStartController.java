package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.FormStore;
import jp.hanaawase.web.application.InputModels.Screen;
import jp.hanaawase.web.application.InputModels.Target;
import jp.hanaawase.web.application.RoundEditStartService;
import jp.hanaawase.web.application.UpdateCoordinator.Version;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;

import static jp.hanaawase.web.application.UpdateCoordinator.caller;

@Controller
@RequestMapping("/games/{id}")
public class RoundEditStartController {
    private static final Set<String> FIELDS = Set.of("formId", "bootId", "generation", "revision",
            "playerAId", "playerBId", "playerCId", "_csrf");
    private final RoundEditStartService edits;

    public RoundEditStartController(RoundEditStartService edits) { this.edits = edits; }

    @GetMapping("/edit-rounds")
    public ModelAndView choices(HttpSession session, @PathVariable long id) throws Exception {
        if (id < 1) return WebExceptionHandler.errorView(400);
        var choices = edits.choices(caller(session), id);
        return new ModelAndView("edit-rounds", "summary", choices.summary())
                .addObject("back", "/drafts/" + choices.originId() + "/a");
    }

    @GetMapping("/rounds/{number}/edit")
    public ModelAndView confirm(HttpSession session, @PathVariable long id, @PathVariable int number,
            @RequestParam(defaultValue = "") String from) throws Exception {
        if (id < 1 || number < 1 || number > 12 || (!from.isEmpty() && !from.equals("input")))
            return WebExceptionHandler.errorView(400);
        var board = edits.board(caller(session), id, number, from.equals("input"));
        return new ModelAndView("edit-members", "board", board)
                .addObject("entry", board.entry()).addObject("back", RoundCommitController.editPath(board.back()));
    }

    @PostMapping(value = "/rounds/{number}/edit", consumes = "application/x-www-form-urlencoded")
    public ModelAndView start(HttpSession session, HttpServletRequest request, @PathVariable long id,
            @PathVariable int number, @RequestParam MultiValueMap<String, String> fields) throws Exception {
        if (request.getQueryString() != null || !FIELDS.containsAll(fields.keySet())
                || FIELDS.stream().filter(key -> !key.equals("_csrf"))
                    .anyMatch(key -> !fields.containsKey(key) || fields.get(key).size() != 1))
            return WebExceptionHandler.errorView(400);
        FormStore.Form form;
        try {
            form = new FormStore.Form(UUID.fromString(fields.getFirst("formId")), FormStore.Kind.CONFIRMATION,
                    Target.round(id, number), new Version(UUID.fromString(fields.getFirst("bootId")),
                    Long.parseLong(fields.getFirst("generation")), Long.parseLong(fields.getFirst("revision"))));
        } catch (IllegalArgumentException malformed) {
            return WebExceptionHandler.errorView(400);
        }
        var ids = CardInputController.playerIds(fields);
        var result = edits.start(caller(session), id, number, form, ids);
        if (result.draftId() != null) return GameSetupController.redirect("/drafts/" + result.draftId() + "/a");
        var page = confirm(session, id, number, result.source() == Screen.S02 ? "input" : "");
        page.setStatus(HttpStatus.BAD_REQUEST);
        return page.addObject("submitted", ids);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ModelAndView refused(ResponseStatusException failure) {
        var page = WebExceptionHandler.errorView(failure.getStatusCode().value()).addObject("cardInputError", true);
        if (failure.getReason() != null) page.addObject("errorMessage", failure.getReason());
        else if (failure.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE)
            page.addObject("errorMessage", "試合と担当者を確認できません。修正を開始していません。");
        return page;
    }
}
