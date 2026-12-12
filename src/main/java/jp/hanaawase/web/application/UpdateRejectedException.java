package jp.hanaawase.web.application;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Fixed messages only. No caller, form content, cookie, or internal exception details. */
public final class UpdateRejectedException extends ResponseStatusException {
    public enum Reason {
        BUSY("別の更新処理を実行中です"),
        NO_OWNER("操作セッションを開始してください"),
        OTHER_OWNER("他の操作セッションが使用中です"),
        ALREADY_OWNED("操作セッションは開始済みです"),
        EXPIRED("操作セッションの有効期限が切れました。未保存の入力は失われました。保存済みの試合から再開してください。"),
        STALE("古い画面からの操作です。最新の画面を開いてください"),
        END_BLOCKED("現在の操作を完了または取り消してから終了してください"),
        EDIT_BLOCKED("修正を完了または取り消してから操作してください"),
        PARTICIPANTS_REQUIRED("A・B・Cの担当者3人を確認してから取り札を入力してください。"),
        SLOT_OCCUPIED("入力枠は既に使用中です"),
        APPROVAL_REQUIRED("未保存入力の破棄を確認してください"),
        INVALID_TOKEN("操作を受け付けられません。最新の画面を確認してください"),
        RECOVERY_REQUIRED("更新を停止しています。サーバーを再起動してください");

        private final String message;

        Reason(String message) { this.message = message; }
    }

    private final Reason reasonCode;

    public UpdateRejectedException(Reason reason) {
        super(HttpStatus.CONFLICT, reason.message);
        reasonCode = reason;
    }

    public Reason reasonCode() { return reasonCode; }
}
