package jp.hanaawase.web.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import jp.hanaawase.web.application.InputModels.Action;
import jp.hanaawase.web.application.InputModels.Subject;
import jp.hanaawase.web.application.OperationStore;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.web.application.SubstitutionService;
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
        var inquiry = session == null ? null : service.inquiry(UpdateCoordinator.caller(session), id);
        var status = inquiry == null ? new OperationStore.Status(id, OperationStore.State.RECORD_UNKNOWN, null, null, null, false, null)
                : inquiry.status();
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
            case RECORD_UNKNOWN -> "操作記録を確認できません。未保存とは限りません。旧要求を再送せず、現在の保存済みデータを確認し、必要に応じてサーバーを再起動してください。";
        };
        var view = new ModelAndView("operation-status");
        if ((status.action() == Action.SAVE_NEW || status.action() == Action.SAVE_EDIT)
                && status.target().subject() == Subject.ROUND) {
            var state = inquiry.view();
            boolean edit = status.action() == Action.SAVE_EDIT;
            var draft = edit ? state.inputs().edit() : state.inputs().fresh();
            boolean sameDraft = draft != null && draft.id().equals(status.form().id()) && draft.data().target().equals(status.target());
            if (status.state() == OperationStore.State.COMMITTED) {
                if (state.operation().inProgress() && !status.recoveryRequired()) {
                    label = "処理中";
                    guidance = "DBへの保存を確認しました。更新処理が終了するまで再送せず、手動で状況を再確認してください。";
                } else {
                    var saved = status.result().destination();
                    if (edit) {
                        if (!status.recoveryRequired())
                            view.addObject("editReturn", RoundCommitController.savedEditPath(saved, state));
                        else view.addObject("currentRound", "/games/" + saved.gameId() + "/history");
                    } else view.addObject("savedRound", RoundCommitController.resultPath(saved.gameId(), saved.roundNo()));
                    if (status.recoveryRequired()) {
                        label = "保存成功・更新停止";
                        guidance = "DBへの保存は成功しました。入力状態への反映は再実行せず、記録の参照と再起動だけを行ってください。";
                    }
                }
            } else if (status.state() == OperationStore.State.UNKNOWN) {
                view.addObject("currentRound", RoundCommitController.resultPath(status.target()));
            } else if (status.state() == OperationStore.State.ROLLED_BACK
                    || status.state() == OperationStore.State.REJECTED_BEFORE_EXECUTION) {
                if (edit && !sameDraft) {
                    guidance = "この修正は保存されず、元の修正入力は終了しています。試合履歴で現在の内容を確認してください。";
                    view.addObject("currentRound", "/games/" + status.target().id().split(":")[0] + "/history");
                }
                if (!state.operation().inProgress() && !state.operation().recoveryRequired()
                        && (edit || state.inputs().edit() == null) && sameDraft)
                    view.addObject("retryDraft", draft.id());
            }
        }
        if (status.action() == Action.DELETE_ROUND) {
            var target = status.target().id().split(":");
            view.addObject("deleteGame", target[0]);
            if (status.state() == OperationStore.State.COMMITTED) {
                if (status.recoveryRequired()) {
                    label = "削除成功・更新停止";
                    guidance = "DBからの削除は成功しました。入力への反映を繰り返さず、履歴を確認して再起動してください。";
                } else if (inquiry.view().operation().inProgress()) {
                    label = "処理中";
                    guidance = "削除処理が終了するまで再送せず、手動で状況を再確認してください。";
                } else {
                    label = "削除成功";
                    guidance = "試合" + target[0] + "の第" + target[1] + "回戦を削除しました。履歴で現在の未登録回戦を確認してください。";
                }
            }
        }
        if (status.action() == Action.SUBSTITUTE) {
            var state = inquiry.view();
            var fresh = state.inputs().fresh();
            view.addObject("substitutionGame", status.target().id().split(":")[0]);
            if (status.state() == OperationStore.State.COMMITTED) {
                var back = status.result().destination();
                if (status.recoveryRequired()) {
                    label = "保存成功・更新停止";
                    guidance = "DB処理は成功しました。予定担当者への反映は繰り返さず、再起動して所属と実担当履歴を確認してください。";
                } else if (state.operation().inProgress()) {
                    label = "処理中";
                    guidance = "処理が終了するまで再送せず、手動で状況を再確認してください。";
                } else {
                    guidance = SubstitutionService.message(status);
                    if (fresh != null && state.inputs().edit() == null && fresh.id().equals(back.originDraftId()))
                        view.addObject("substitutionDraft", fresh.id());
                }
            } else if (status.state() == OperationStore.State.ROLLED_BACK && GameSetupController.writable(state)
                    && fresh != null && fresh.data().target().equals(status.target())) {
                view.addObject("substitutionDraft", fresh.id());
            }
        }
        if (session != null && status.result() != null && status.action() == Action.START_GAME
                && !status.recoveryRequired()) {
            var fresh = inquiry.view().inputs().fresh();
            if (fresh != null && Long.toString(fresh.data().gameId()).equals(status.result().id()))
                view.addObject("resultDraft", fresh.id());
        }
        view.addObject("operation", status);
        view.addObject("statusLabel", label);
        view.addObject("guidance", guidance);
        return view;
    }
}
