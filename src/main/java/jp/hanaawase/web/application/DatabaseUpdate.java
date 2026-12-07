package jp.hanaawase.web.application;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import jp.hanaawase.persistence.SqliteDatabase;

/** One synchronous call's dependencies. Never retained in an operation record. */
public record DatabaseUpdate<T>(UpdateCoordinator.AdmissionCheck admission, BooleanSupplier validInput,
        JdbcUpdateTransaction transaction, SqliteDatabase.Work<T> work,
        Function<T, OperationStore.Result> result,
        BiConsumer<UpdateCoordinator.AcceptedUpdate, T> reflect) {
    public DatabaseUpdate {
        Objects.requireNonNull(admission);
        Objects.requireNonNull(validInput);
        Objects.requireNonNull(transaction);
        Objects.requireNonNull(work);
        Objects.requireNonNull(result);
        Objects.requireNonNull(reflect);
    }
}
