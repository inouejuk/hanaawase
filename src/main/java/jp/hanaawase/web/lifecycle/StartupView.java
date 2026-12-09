package jp.hanaawase.web.lifecycle;

import java.nio.file.Path;
import java.util.UUID;

/** Allowlisted S00 presentation only: no raw exception, SQL, temporary path or registry evidence. */
public record StartupView(String state, String label, String title, String message, String guidance,
                          String target, String operationId, boolean ready, boolean recoveryRequired) {
    private static final String PRESERVE = "アプリ本体と関連ツールの終了を確認し、元の保存データ・関連ファイル・管理情報・ログを保全してください。";
    private static final String GUIDE = "利用ガイド「DBの手動バックアップと復元」の復旧手順を確認してください。";
    public static StartupView of(ApplicationLifecycle lifecycle, ReadinessGuard guard) {
        boolean ready = guard.isReady();
        var phase = lifecycle.startupPhase();
        var decision = lifecycle.startupDecision();
        var status = lifecycle.internalUsageStatus();
        var record = decision == null || decision.registry() == null ? null : decision.registry().record();
        boolean interrupted = record != null && (record.state() == DatabaseUsageRecord.State.FAILED
                || record.state() == DatabaseUsageRecord.State.INITIALIZING);
        Path target = decision == null ? null : decision.target();
        if (target == null && interrupted) target = Path.of(record.history().getLast().targetDatabase());
        UUID operation = status != null && status.request() != null ? status.request().operationId()
                : interrupted ? record.operationId() : null;
        String title, message, guidance;
        String label = switch (phase) {
            case STARTING -> "起動準備中";
            case INITIALIZING -> "初期化中";
            case VALIDATING -> "検証中";
            case READY -> "利用準備完了";
            case FAILED -> "安全のため停止中";
        };
        if (lifecycle.state() == ApplicationLifecycle.State.STOPPING || lifecycle.state() == ApplicationLifecycle.State.CLOSED) {
            title = "アプリ本体を終了しています";
            message = "実行中の処理と接続の終了を待っています。";
            guidance = "アプリ本体の終了を確認するまで、別のアプリで保存データを更新しないでください。";
        } else if (ready) {
            title = "保存データの利用準備が完了しました";
            message = "このPCの保存データと利用管理情報の確認が完了しました。";
            guidance = guard.recoveryRequired()
                    ? "直前の更新結果を確定できないため、更新を停止しています。再送せず操作状況を確認し、アプリ本体の終了・再起動後に保存済みの内容を確認してください。"
                    : "Webのプレイヤー管理・試合操作の画面は、まだ利用できません。";
        } else if (phase == DatabaseUsagePreparation.State.STARTING) {
            title = "起動準備中です"; message = "保存先と利用履歴、安全な利用条件を確認しています。";
            guidance = "処理が終わるまで試合操作はできません。状態の確認で起動処理を繰り返すことはありません。";
        } else if (phase == DatabaseUsagePreparation.State.INITIALIZING) {
            boolean explicit = decision != null && decision.candidate() == DatabaseStartupDecision.Candidate.EXPLICIT_CREATION;
            title = explicit ? "新しい保存データを作成しています" : "初回の準備をしています";
            message = "48枚の札と保存先を準備し、公開前の確認を行っています。";
            guidance = "完了するまで試合操作はできません。保存データや管理情報を移動・変更しないでください。";
        } else if (phase == DatabaseUsagePreparation.State.VALIDATING) {
            title = "このPCの保存データを確認しています";
            message = "保存データの版・構造・札・保存済みの内容と利用管理情報を確認しています。";
            guidance = "確認が終わるまで試合操作はできません。画面の再読み込みで処理を繰り返すことはありません。";
        } else {
            title = "起動できませんでした";
            message = "保存データの利用条件を確認できないため、通常操作を停止しています。";
            guidance = PRESERVE + GUIDE;
            var preparation = status == null ? null : status.preparation();
            if (lifecycle.state() == ApplicationLifecycle.State.CLOSE_UNCONFIRMED
                    || lifecycle.cause() == jp.hanaawase.persistence.DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED
                    || preparation != null && !preparation.connectionsClosed()) {
                title = "保存データへの接続の終了を確認できません";
                message = "安全のため、保存データの排他を保持して停止しています。";
                guidance = "アプリ本体と関連する接続の終了を確認してください。終了確認前にロックファイルを削除したり、別の処理で保存データを変更したりしないでください。";
            } else if (decision != null && decision.reason() != DatabaseStartupDecision.Reason.NONE) {
                switch (decision.reason()) {
                    case INVALID_HOME, INVALID_CONFIGURATION, INVALID_PATH -> {
                        title = "保存先の設定を確認してください";
                        message = "起動時の保存先または利用領域の設定が正しくありません。"; target = null;
                        guidance = "起動引数・利用領域の設定を確認し、アプリ本体を終了してから起動し直してください。";
                    }
                    case LIFECYCLE_CONFLICT -> {
                        title = "別のアプリまたは管理処理が利用中です";
                        message = "この利用領域の起動に必要な管理記録用ロックを取得できません。";
                        target = lifecycle.lifecycleLockPath();
                        guidance = "別のWebアプリまたは管理処理の終了を確認してから起動し直してください。ブラウザを閉じるだけでは終了しません。ロックファイルを削除しないでください。";
                    }
                    case DATABASE_CONFLICT -> {
                        title = "保存データが別の処理で利用中です"; message = "保存データ用のロックを取得できません。";
                        guidance = "この保存データを使用するCLI等の終了後に起動し直してください。ロックファイルを削除したり、別の保存先へ自動的に切り替えたりしないでください。";
                    }
                    case ACCESS_UNAVAILABLE, LOCK_UNAVAILABLE -> {
                        title = "起動に必要な領域へアクセスできません";
                        message = decision.stage() == DatabaseStartupDecision.Stage.LIFECYCLE_LOCK
                                ? "管理記録用ロックを確保できません。" : "保存先・管理情報の読取り、または保存データ用ロックの確保に失敗しました。";
                        if (decision.stage() == DatabaseStartupDecision.Stage.LIFECYCLE_LOCK) target = lifecycle.lifecycleLockPath();
                        guidance = "対象の権限と他の処理による利用を確認し、アプリ本体の終了後に起動し直してください。ロックファイルを削除しないでください。";
                    }
                    case USED_DATABASE_MISSING -> {
                        title = "以前使用した保存データが見つかりません";
                        message = "利用履歴にある保存先にデータがありません。空の保存データは作成していません。";
                        guidance = PRESERVE + "元の保存先を確認してください。正常なバックアップがあれば、未使用の別パスへ復元し、ガイドに従って専用コマンドで正式登録します。";
                    }
                    case CREATION_NOT_REQUESTED -> {
                        title = "指定した保存先にデータがありません";
                        message = "手動指定した保存先にデータがなく、新規作成の条件を確認できません。";
                        guidance = "起動時に指定した保存先と既存データの配置を確認してください。この画面から新規作成は実行できません。";
                    }
                    case REGISTRY_UNAVAILABLE -> {
                        boolean inaccessible = decision.registry() != null && decision.registry().kind() == DatabaseUsageRegistry.Kind.ACCESS_UNAVAILABLE;
                        title = inaccessible ? "利用管理情報にアクセスできません" : "利用管理情報を確認できません";
                        message = inaccessible ? "利用履歴を読み取れないため、保存データの利用を停止しています。" : "管理情報が破損・非対応等のため、利用履歴を確定できません。";
                        if (inaccessible) guidance = "利用領域の権限と他の処理による利用を確認してください。管理情報を削除・編集せず、アプリ本体を終了してから起動し直してください。";
                        else guidance = PRESERVE + "正式DBが正常で保存資料から履歴が確定できる場合は、利用ガイドの管理記録修復手順を使用してください。";
                    }
                    case HISTORY_UNKNOWN -> { title = "保存データの利用履歴を確認できません"; message = "未利用と確認できない記録や残存資料があるため、初回作成を行わず停止しています。"; }
                    case INCOMPLETE_OPERATION -> {
                        boolean failed = decision.registry() != null && decision.registry().record() != null
                                && decision.registry().record().state() == DatabaseUsageRecord.State.FAILED;
                        title = failed ? "前回の準備に失敗した記録があります" : "前回の準備が中断された可能性があります";
                        message = "元の処理記録と保存データの照合が必要です。自動的に作り直したり、通常利用したりしません。";
                        guidance = PRESERVE + "処理番号と対象を照合してください。未公開の新規初期化で保存データがない場合は初期化再試行、正常な正式DBがある場合は管理記録修復の手順を確認してください。" + GUIDE;
                    }
                    case DATABASE_INVALID -> {
                        boolean unsupported = decision.category() == DatabaseStartupDecision.Category.UNSUPPORTED_DATABASE;
                        title = unsupported ? "この保存データは現在のアプリでは使用できません" : "保存データを正常に読み込めません";
                        message = unsupported ? "版・構造・札の定義が対応条件を満たしていません。変換や初期化は行いません。" : "保存データの整合性を確認できません。元のファイルを保持して停止しています。";
                        guidance = PRESERVE + "同じ対象の検証済み現行版バックアップがある場合は、利用ガイドの別パスへの復元・正式登録手順を確認してください。";
                    }
                    case DATABASE_UNVERIFIABLE -> { title = "保存データの検証を完了できません"; message = "読取りや関連ファイルの状態等により検証できません。破損と断定せず保全して停止しています。"; }
                    case STATE_CHANGED -> { title = "確認中に保存先または利用情報が変化しました"; message = "起動時の条件が一致しないため、作成・利用を停止しています。"; }
                    case EXISTING_CREATION_TARGET -> { title = "存在する保存データには新規作成を実行できません"; message = "指定されたデータを上書きせずに停止しています。"; guidance = "保存先と新規作成の起動引数を確認してください。既存データを削除せず、正しい設定で起動し直してください。"; }
                    default -> { }
                }
            } else if (status != null && (status.startSave() != null && status.startSave().outcome() != DatabaseUsageRegistry.Outcome.SAVED
                    || status.successSave() != null && status.successSave().outcome() != DatabaseUsageRegistry.Outcome.SAVED)) {
                title = "利用管理情報の保存を確認できません";
                message = "保存データの準備を正式な利用許可として扱わず、管理情報とデータを保全して停止しています。";
                guidance = PRESERVE + "利用ガイドの管理記録修復手順で、正式DBと元の処理記録を照合してください。";
            } else if (preparation != null && preparation.outcome() == DatabasePreparation.Outcome.PUBLICATION_UNCONFIRMED) {
                title = "保存データの配置結果を確認できません";
                message = "配置が成功したかを推測せず、正式対象と一時データを保全して停止しています。";
            } else if (preparation != null && preparation.published() && preparation.outcome() != DatabasePreparation.Outcome.PREPARED) {
                title = "配置後の保存データを確認できません";
                message = "配置済みのデータを削除せず、検証が完了するまで利用を停止しています。";
            }
        }
        return new StartupView(phase.name(), label, title, message, guidance, target == null ? null : target.toString(),
                operation == null ? null : operation.toString(), ready, guard.recoveryRequired());
    }
}
