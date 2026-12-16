package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.UUID;
import jp.hanaawase.persistence.GameService.PlayerSummary;
import jp.hanaawase.web.application.*;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.RedirectView;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.caller;

@Controller
public class GameSetupController {
    private final RoundDraftService drafts;
    private final ReadinessGuard guard;
    private final GameSetupService games;

    public GameSetupController(RoundDraftService drafts, ReadinessGuard guard, GameSetupService games) {
        this.drafts = drafts;
        this.guard = guard;
        this.games = games;
    }

    static ModelAndView redirect(String path) {
        var view = new RedirectView(path);
        view.setExposeModelAttributes(false);
        view.setStatusCode(HttpStatus.SEE_OTHER);
        return new ModelAndView(view);
    }

    static boolean writable(RoundDraftService.View view) {
        var op = view.operation();
        return op.ownership() == UpdateView.Ownership.OWNER && !op.inProgress()
                && !op.recoveryRequired() && view.inputs().edit() == null;
    }

    @GetMapping("/")
    public ModelAndView index(HttpSession session, @RequestParam(defaultValue="false") boolean includeInactive,
            @RequestParam(defaultValue="false") boolean listOnly) throws Exception {
        var owner = caller(session);
        List<PlayerSummary> rows;
        try {
            rows = games.players(includeInactive);
        } catch (java.sql.SQLException | java.io.IOException failure) {
            return WebExceptionHandler.errorView(503)
                    .addObject("errorMessage", "プレイヤー一覧を取得できませんでした。")
                    .addObject("listRetry", includeInactive ? "/?includeInactive=true" : "/");
        }
        var latest = drafts.latest(owner);
        var view = latest.view();
        if (!listOnly && writable(view) && view.inputs().setup() == null) {
            guard.withUpdateDatabase(db -> drafts.prepareSetup(owner));
            latest = drafts.latest(owner);
            view = latest.view();
        }
        var page = new ModelAndView(listOnly ? "setup :: players" : "setup");
        page.addObject("players", rows);
        page.addObject("includeInactive", includeInactive);
        page.addObject("op", view.operation());
        if (!listOnly) {
            var last = latest.status();
            if (last != null) {
                switch (last.action()) {
                    case SAVE_NEW, SAVE_EDIT -> page.addObject("roundInquiry", last.inquiryId());
                    case SUBSTITUTE -> page.addObject("substitutionInquiry", last.inquiryId());
                    case DELETE_ROUND -> page.addObject("deleteInquiry", last.inquiryId());
                    case REGISTER_PLAYER, RENAME_PLAYER, DEACTIVATE_PLAYER, START_GAME ->
                            page.addObject("setupInquiry", last.inquiryId());
                }
            }
        }
        page.addObject("writable", writable(view));
        page.addObject("setup", view.inputs().setup());
        page.addObject("fresh", view.inputs().fresh());
        page.addObject("edit", view.inputs().edit());
        return page;
    }

    @PostMapping("/session/start")
    public ModelAndView startSession(HttpSession session) throws Exception {
        guard.withUpdateDatabase(db -> drafts.coordinator().start(caller(session)));
        return redirect("/");
    }

    @PostMapping("/operations/{id}/cancel-unaccepted")
    public ModelAndView cancel(HttpSession session, @PathVariable UUID id) throws Exception {
        try {
            var draftId = guard.withUpdateDatabase(db -> drafts.cancelInquiry(caller(session), id));
            return redirect(draftId == null ? "/" : "/drafts/" + draftId + "/a");
        } catch (UpdateRejectedException refused) {
            return WebExceptionHandler.errorView(409).addObject("inquiryId", id)
                    .addObject("errorMessage", "取消を受け付けられません。再送せず、操作状況を確認してください。");
        }
    }

    @PostMapping("/session/end")
    public ModelAndView endSession(HttpSession session, @RequestParam UUID bootId, @RequestParam long generation,
            @RequestParam UUID id, @RequestParam long revision, @RequestParam(required=false) Long gameId,
            @RequestParam(required=false) Integer roundNo,
            @RequestParam(defaultValue="false") boolean approved) throws Exception {
        if ((gameId == null) != (roundNo == null) || roundNo != null && (roundNo < 1 || roundNo > 12 || gameId <= 0))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (gameId != null && !approved) throw new UpdateRejectedException(UpdateRejectedException.Reason.APPROVAL_REQUIRED);
        var version = new UpdateCoordinator.Version(bootId, generation, revision);
        var form = gameId == null ? new FormStore.Form(id, FormStore.Kind.SETUP, Target.setup(id), version)
                : new FormStore.Form(id, FormStore.Kind.DRAFT, Target.round(gameId, roundNo), version);
        guard.withUpdateDatabase(db -> drafts.end(caller(session), form, approved));
        return redirect("/");
    }

    public record SetupPost(UUID setupId, UUID bootId, long generation, long revision, List<Long> selected, int totalRounds) {
        UpdateCoordinator.Version version() { return new UpdateCoordinator.Version(bootId, generation, revision); }
        GameSetupInput input() { return GameSetupService.selection(selected, totalRounds); }
    }

    @PostMapping("/session/setup")
    public ModelAndView confirm(HttpSession session, @ModelAttribute SetupPost post, @RequestParam String command,
            @RequestParam(defaultValue="false") boolean includeInactive) throws Exception {
        var owner = caller(session);
        var input = post.input();
        var rows = games.players(true);
        var parts = command.split("/", -1);
        Action action = switch (parts[0]) {
            case "register" -> Action.REGISTER_PLAYER;
            case "rename" -> Action.RENAME_PLAYER;
            case "deactivate" -> Action.DEACTIVATE_PLAYER;
            case "start" -> Action.START_GAME;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
        boolean individual = action == Action.RENAME_PLAYER || action == Action.DEACTIVATE_PLAYER;
        if (post.setupId() == null || parts.length != (individual ? 2 : 1))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        PlayerSummary person = individual ? rows.stream().filter(row -> Long.toString(row.player().playerId()).equals(parts[1]))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)) : null;
        var target = individual ? Target.player(person.player().playerId()) : Target.setup(post.setupId());
        var setup = new FormStore.Form(post.setupId(), FormStore.Kind.SETUP, Target.setup(post.setupId()), post.version());
        var issued = guard.withUpdateDatabase(db -> drafts.prepareSetupCommand(owner, setup, input, action, target));
        var fresh = drafts.view(owner).inputs().fresh();
        return confirmation(post.setupId(), input, issued, person, fresh, includeInactive, rows);
    }

    private ModelAndView confirmation(UUID setupId, GameSetupInput input, OperationTokens.Issued issued,
            PlayerSummary person, DraftView fresh, boolean includeInactive, List<PlayerSummary> rows) {
        var page = new ModelAndView("setup-confirm");
        String path = switch (issued.action()) {
            case REGISTER_PLAYER -> "/players";
            case RENAME_PLAYER -> "/players/" + person.player().playerId() + "/rename";
            case DEACTIVATE_PLAYER -> "/players/" + person.player().playerId() + "/deactivate";
            case START_GAME -> "/games";
            default -> throw new IllegalStateException();
        };
        page.addObject("action", issued.action().name());
        page.addObject("path", path);
        page.addObject("issued", issued);
        page.addObject("setupId", setupId);
        page.addObject("input", input);
        page.addObject("person", person);
        page.addObject("name", person == null ? "" : person.player().name());
        page.addObject("names", input.selectedPlayerIds().stream().map(id -> rows.stream()
                .filter(p -> p.player().playerId() == id).findFirst().map(p -> p.player().name() + "（#" + id + "）")
                .orElse("使用不可（#" + id + "）")).toList());
        page.addObject("fresh", fresh);
        page.addObject("includeInactive", includeInactive);
        return page;
    }

    @PostMapping({"/players", "/players/{id}/rename", "/players/{id}/deactivate", "/games"})
    public ModelAndView execute(HttpSession session, jakarta.servlet.http.HttpServletRequest request,
            @ModelAttribute SetupPost post, @PathVariable(required=false) Long id,
            @RequestParam UUID formId, @RequestParam(required=false) UUID inquiryId, @RequestParam String operationToken, @RequestParam(defaultValue="") String name,
            @RequestParam(required=false) UUID previousId, @RequestParam(required=false) Long previousRevision,
            @RequestParam(defaultValue="false") boolean approved, @RequestParam(defaultValue="false") boolean includeInactive) throws Exception {
        var path = request.getServletPath();
        Action action = id == null ? (path.equals("/games") ? Action.START_GAME : Action.REGISTER_PLAYER)
                : (path.endsWith("/rename") ? Action.RENAME_PLAYER : Action.DEACTIVATE_PLAYER);
        if (post.setupId() == null || (id != null && id <= 0) || (previousId == null) != (previousRevision == null))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var target = id == null ? Target.setup(post.setupId()) : Target.player(id);
        var form = new FormStore.Form(formId, id == null ? FormStore.Kind.SETUP : FormStore.Kind.CONFIRMATION, target, post.version());
        var previous = previousId == null ? null : new DraftRef(previousId, previousRevision);
        var owner = caller(session);
        var input = post.input();
        GameSetupService.Reply reply;
        try {
            reply = games.execute(owner, new GameSetupService.Request(post.setupId(), form, action, operationToken,
                    input, name, previous, approved));
        } catch (RuntimeException failure) {
            if (inquiryId == null || !guard.recoveryRequired()) throw failure;
            var error = WebExceptionHandler.errorView(409);
            error.addObject("errorMessage", "更新を停止しました。再送せず、操作状況を確認してください。");
            error.addObject("inquiryId", inquiryId);
            return error;
        }
        if (reply.operation().state() == OperationStore.State.COMMITTED) {
            if (action == Action.START_GAME) {
                var draft = drafts.view(owner).inputs().fresh();
                if (draft == null || draft.data().gameId() != reply.operation().result().destination().gameId())
                    return redirect("/operations/" + reply.operation().inquiryId() + "/status");
                return redirect("/drafts/" + draft.id() + "/a");
            }
            return redirect(includeInactive ? "/?includeInactive=true" : "/");
        }
        // A known rejection or rollback may be corrected. Never renew a stale request after another POST.
        var version = new UpdateCoordinator.Version(post.bootId(), post.generation() + 1, post.revision() + 1);
        var retry = new FormStore.Form(formId, form.kind(), target, version);
        var rows = games.players(true);
        if (reply.http() == HttpStatus.NOT_FOUND && id != null && rows.stream().noneMatch(row -> row.player().playerId() == id))
            return WebExceptionHandler.errorView(404);
        var person = id == null ? null : rows.stream().filter(row -> row.player().playerId() == id).findFirst().orElseThrow();
        var token = guard.withUpdateDatabase(db -> drafts.issue(owner, retry, action));
        var page = confirmation(post.setupId(), input, token, person, drafts.view(owner).inputs().fresh(), includeInactive, rows);
        page.addObject("name", name);
        page.addObject("message", reply.message());
        page.addObject("previousInquiry", reply.operation().inquiryId());
        page.setStatus(reply.http());
        return page;
    }

    @GetMapping("/players/{id}/stats")
    public ModelAndView stats(HttpSession session, @PathVariable String id,
            @RequestParam(defaultValue="false") boolean includeInactive,
            @RequestParam(required=false) Long game, @RequestParam(required=false) Integer round,
            @RequestParam(defaultValue="history") String page) throws Exception {
        long playerId;
        try { playerId = Long.parseLong(id); }
        catch (NumberFormatException invalid) { return WebExceptionHandler.errorView(400); }
        if (playerId < 1 || !Long.toString(playerId).equals(id)
                || !List.of("summary", "final", "history").contains(page)
                || game == null && (round != null || !page.equals("history"))
                || game != null && game < 1
                || round != null && (!page.equals("history") || round < 1 || round > 12))
            return WebExceptionHandler.errorView(400);

        String back = includeInactive ? "/?includeInactive=true" : "/";
        String label = "プレイヤー一覧へ戻る";
        String query = includeInactive ? "?includeInactive=true" : "";
        if (game != null) {
            back = "/games/" + game + "/" + page + (round == null ? "" : "?round=" + round + "#round-" + round);
            label = switch (page) {
                case "summary" -> "累計得点へ戻る";
                case "final" -> "最終結果へ戻る";
                default -> "試合履歴へ戻る";
            };
            query = "?game=" + game + "&page=" + page + (round == null ? "" : "&round=" + round);
        }
        PlayerHistory history;
        try {
            history = games.playerHistory(playerId);
        } catch (IllegalArgumentException missing) {
            return WebExceptionHandler.errorView(404);
        } catch (java.sql.SQLException | java.io.IOException | IllegalStateException failed) {
            return WebExceptionHandler.errorView(503)
                    .addObject("errorMessage", "個人成績を確認できません。保存操作は繰り返さず、表示だけを再取得してください。")
                    .addObject("statsRetry", "/players/" + playerId + "/stats" + query);
        }
        if (game != null && history.games().stream().noneMatch(entry -> entry.game().gameId() == game
                && (round == null || round <= entry.game().totalRounds()))) return WebExceptionHandler.errorView(400);

        var latest = drafts.latest(caller(session));
        var view = latest.view();
        var op = view.operation();
        var result = new ModelAndView("player-stats", "record", history)
                .addObject("back", back).addObject("backLabel", label)
                .addObject("op", op).addObject("editing", view.inputs().edit() != null)
                .addObject("processing", op.inProgress()).addObject("stopped", op.recoveryRequired());
        if ((op.inProgress() || op.recoveryRequired()) && latest.status() != null)
            result.addObject("inquiryId", latest.status().inquiryId());
        return result;
    }

}
