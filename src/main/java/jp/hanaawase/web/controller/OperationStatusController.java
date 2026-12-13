package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import jp.hanaawase.web.application.InputModels.Action;
import jp.hanaawase.web.application.InputModels.Subject;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.web.application.UpdateCoordinator;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.servlet.ModelAndView;

/** Manual read-only inquiry. It never creates a session, form, token, or DB connection. */
@Controller
public class OperationStatusController {
    private final RoundDraftService service;

    public OperationStatusController(RoundDraftService service) { this.service = service; }

    @GetMapping({"/operations/{id}/status", "/operations/{id}/recovery"})
    public ModelAndView status(@PathVariable UUID id, HttpServletRequest request) {
        var session = request.getSession(false);
        var status = session == null ? new OperationStore.Status(id, OperationStore.State.RECORD_UNKNOWN, null, null, null, false)
                : service.status(UpdateCoordinator.caller(session), id);
        String label = switch (status.state()) {
            case UNACCEPTED -> "発行済み・未受付";
            case REJECTED_BEFORE_EXECUTION -> "実行前の拒否";
            case IN_PROGRESS -> "処理中";
            case COMMITTED -> "保存成功";
            case ROLLED_BACK -> "失敗確定";
            case UNKNOWN -> "結果不明";
            case RECORD_UNKNOWN -> "操作記録を確認できない";
        };
        String guidance = switch (status.state()) {
            case UNACCEPTED -> "まだ受け付けられていません。この表示だけでは再送できません。未受付の要求を明示的に取り消してから、最新の画面を確認してください。";
            case REJECTED_BEFORE_EXECUTION -> "DB更新の開始前に拒否されました。入力内容と最新の画面を確認してください。使用済みの操作は再送できません。";
            case IN_PROGRESS -> "再送・別の更新・取消をせず、必要な場合だけ手動で状況を再確認してください。";
            case COMMITTED -> "保存済みの結果を確認してください。表示に失敗した場合は表示だけを再取得し、DB更新を繰り返さないでください。";
            case ROLLED_BACK -> "rollbackと処理の終了を確認しました。入力は保持しています。最新の対象・基準を確認した新しい画面と新しい操作トークンでのみ、明示的にやり直してください。";
            case UNKNOWN -> "成否を確認できません。再送せず、サーバーの終了・再起動後に保存済みデータを確認してください。";
            case RECORD_UNKNOWN -> "未実行や失敗を意味しません。旧要求を再送せず、現在の保存済みデータを確認し、必要に応じてサーバーを再起動してください。";
        };
        var view = new ModelAndView("operation-status");
        if (status.action() == Action.SAVE_NEW && status.target().subject() == Subject.ROUND) {
            if (status.state() == OperationStore.State.COMMITTED) {
                var saved = status.result().destination();
                view.addObject("savedRound", RoundCommitController.resultPath(saved.gameId(), saved.roundNo()));
            } else if (status.state() == OperationStore.State.UNKNOWN) {
                // The server-held target is available even if no result was recorded.
                var target = status.target().id().split(":");
                view.addObject("currentRound", RoundCommitController.resultPath(
                        Long.parseLong(target[0]), Integer.parseInt(target[1])));
            }
        }
        if (session != null && status.result() != null && status.action() == Action.START_GAME
                && !status.recoveryRequired()) {
            var fresh = service.view(UpdateCoordinator.caller(session)).inputs().fresh();
            if (fresh != null && Long.toString(fresh.data().gameId()).equals(status.result().id()))
                view.addObject("resultDraft", fresh.id());
        }
        view.addObject("operation", status);
        view.addObject("statusLabel", label);
        view.addObject("guidance", guidance);
        return view;
    }
}
